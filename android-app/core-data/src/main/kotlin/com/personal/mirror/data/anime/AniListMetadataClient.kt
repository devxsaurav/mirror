package com.personal.mirror.data.anime

import com.personal.mirror.data.api.CatalogRow
import com.personal.mirror.data.api.HeroSlide
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.PosterItem
import com.personal.mirror.data.api.SearchItem
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Keyless AniList GraphQL client providing canonical anime discovery, search, metadata,
 * released-episode counts, and direct TV/ONA prequel/sequel release chains.
 */
class AniListMetadataClient(
    private val endpointUrl: String = AnimeConfig.DEFAULT_ANILIST_URL,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedMedia(val media: AnimeMedia, val untilMs: Long)

    private val cache = ConcurrentHashMap<Int, CachedMedia>()

    fun clearCache() {
        cache.clear()
    }

    fun remember(items: List<AnimeMedia>) {
        if (cache.size > MAX_CACHE_ENTRIES) {
            cache.clear()
        }
        val until = clockMs() + CACHE_TTL_MS
        for (item in items) {
            if (item.id > 0) {
                cache[item.id] = CachedMedia(item, until)
            }
        }
    }

    suspend fun get(id: Int): AnimeMedia {
        val now = clockMs()
        cache[id]?.takeIf { now < it.untilMs }?.let { return it.media }

        val data = query(
            graphql = "query(\$id:Int!){Media(id:\$id,type:ANIME){$MEDIA_FIELDS}}",
            variables = JSONObject().put("id", id),
        )
        val mediaObj = data.optJSONObject("Media")
            ?: throw NetMirrorException.NotFound("Anime $id not found on AniList")
        val media = parseMedia(mediaObj)
        remember(listOf(media))
        return media
    }

    suspend fun search(queryText: String): List<SearchItem> {
        val trimmed = queryText.trim()
        if (trimmed.isEmpty()) return emptyList()
        val data = query(
            graphql = "query(\$q:String!){Page(page:1,perPage:30){media(search:\$q,type:ANIME,isAdult:false,sort:SEARCH_MATCH){$MEDIA_FIELDS}}}",
            variables = JSONObject().put("q", trimmed),
        )
        val list = parseMediaArray(data.optJSONObject("Page")?.optJSONArray("media"))
        remember(list)
        return list.map { v ->
            SearchItem(
                id = v.id.toString(),
                ott = Ott.ANIME,
                title = v.displayName(),
                poster = v.posterImage().ifBlank { v.validBannerImage() },
                isPortrait = true,
            )
        }
    }

    suspend fun home(): HomeFeed {
        val gql = buildString {
            append("query {")
            append("trending:Page(perPage:18){media(type:ANIME,isAdult:false,sort:TRENDING_DESC){").append(MEDIA_FIELDS).append("}} ")
            append("popular:Page(perPage:18){media(type:ANIME,isAdult:false,sort:POPULARITY_DESC){").append(MEDIA_FIELDS).append("}} ")
            append("airing:Page(perPage:18){media(type:ANIME,isAdult:false,status:RELEASING,sort:POPULARITY_DESC){").append(MEDIA_FIELDS).append("}}")
            append("}")
        }
        val data = query(graphql = gql, variables = null)
        val trending = parseMediaArray(data.optJSONObject("trending")?.optJSONArray("media"))
        val airing = parseMediaArray(data.optJSONObject("airing")?.optJSONArray("media"))
        val popular = parseMediaArray(data.optJSONObject("popular")?.optJSONArray("media"))

        val sections = listOf(
            "Trending anime" to trending,
            "Airing now" to airing,
            "All-time favourites" to popular,
        )

        val slider = mutableListOf<HeroSlide>()
        val rows = mutableListOf<CatalogRow>()

        sections.forEachIndexed { sectionIdx, (rowTitle, items) ->
            remember(items)
            if (items.isEmpty()) return@forEachIndexed
            val posters = items.mapIndexed { itemIdx, media ->
                if (sectionIdx == 0 && itemIdx < 5) {
                    slider.add(
                        HeroSlide(
                            id = media.id.toString(),
                            ott = Ott.ANIME,
                            img = media.heroImage(),
                            logo = "",
                            desc = AnimeParsing.plain(media.description),
                            rating = formatScore(media.averageScore),
                            title = media.displayName(),
                            format = media.format,
                            status = media.status,
                            episodeCount = media.airedEpisodes(),
                            genres = media.genres,
                        ),
                    )
                }
                PosterItem(
                    id = media.id.toString(),
                    ott = Ott.ANIME,
                    poster = media.posterImage().ifBlank { media.validBannerImage() },
                    title = media.displayName(),
                    rating = formatScore(media.averageScore),
                    format = media.format,
                    episodeCount = media.airedEpisodes(),
                    status = media.status,
                    genres = media.genres,
                )
            }
            rows.add(CatalogRow(title = rowTitle, isPortrait = true, items = posters))
        }

        return HomeFeed(ott = Ott.ANIME, slider = slider, rows = rows)
    }

    /**
     * Follows direct television/ONA `PREQUEL` and `SEQUEL` edges (up to 20 entries, 8s cap).
     * Films, specials, and spin-offs remain separate catalogue titles.
     */
    suspend fun releases(current: AnimeMedia): List<AnimeMedia> {
        if (!current.isSerialFormat()) return listOf(current)
        val items = mutableListOf(current)
        val seen = HashSet<Int>().apply { add(current.id) }
        withTimeoutOrNull(RELEASES_TIMEOUT_MS) {
            var idx = 0
            while (idx < items.size && items.size < MAX_RELEASES) {
                for (edge in items[idx].relations) {
                    if (
                        (edge.relationType != "PREQUEL" && edge.relationType != "SEQUEL") ||
                        edge.nodeType != "ANIME" ||
                        (edge.nodeFormat != "TV" && edge.nodeFormat != "TV_SHORT" && edge.nodeFormat != "ONA") ||
                        !seen.add(edge.nodeId)
                    ) {
                        continue
                    }
                    val next = runCatching { get(edge.nodeId) }.getOrNull()
                    if (next != null) {
                        items.add(next)
                    }
                    if (items.size >= MAX_RELEASES) break
                }
                idx++
            }
        }
        items.sortWith(
            Comparator { a, b ->
                val sa = a.startDate
                val sb = b.startDate
                when {
                    sa.year == 0 && sb.year == 0 -> a.id.compareTo(b.id)
                    sa.year == 0 -> 1
                    sb.year == 0 -> -1
                    sa.year != sb.year -> sa.year.compareTo(sb.year)
                    sa.month != sb.month -> sa.month.compareTo(sb.month)
                    sa.day != sb.day -> sa.day.compareTo(sb.day)
                    else -> a.id.compareTo(b.id)
                }
            },
        )
        return items
    }

    private suspend fun query(graphql: String, variables: JSONObject?): JSONObject {
        val payload = JSONObject().put("query", graphql)
        if (variables != null) {
            payload.put("variables", variables)
        }
        val body = http.postJson(endpointUrl, payload.toString())
        val envelope = JSONObject(body)
        val errors = envelope.optJSONArray("errors")
        if (errors != null && errors.length() > 0) {
            val msg = errors.optJSONObject(0)?.optString("message").orEmpty().ifBlank { "GraphQL error" }
            throw NetMirrorException.Upstream(502, "AniList: $msg")
        }
        val data = envelope.optJSONObject("data")
            ?: throw NetMirrorException.Upstream(502, "AniList returned no data")
        return data
    }

    companion object {
        private const val CACHE_TTL_MS = 5 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 1000
        private const val MAX_RELEASES = 20
        private const val RELEASES_TIMEOUT_MS = 8_000L

        const val MEDIA_FIELDS =
            "id idMal title { english romaji native } synonyms description(asHtml:false) " +
                "coverImage { extraLarge large medium } bannerImage format status episodes duration averageScore genres " +
                "startDate { year month day } " +
                "relations { edges { relationType node { id type format } } } " +
                "nextAiringEpisode { episode }"

        fun formatScore(score: Int): String {
            if (score <= 0) return ""
            return String.format(Locale.US, "%.1f / 10", score / 10.0)
        }

        internal fun parseMediaArray(arr: JSONArray?): List<AnimeMedia> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val media = parseMedia(obj)
                    if (media.id > 0) add(media)
                }
            }
        }

        internal fun parseMedia(obj: JSONObject): AnimeMedia {
            val titleObj = obj.optJSONObject("title")
            val coverObj = obj.optJSONObject("coverImage")
            val startObj = obj.optJSONObject("startDate")
            val nextObj = obj.optJSONObject("nextAiringEpisode")
            val synArr = obj.optJSONArray("synonyms")
            val synonyms = buildList {
                if (synArr != null) {
                    for (i in 0 until synArr.length()) {
                        val s = synArr.optString(i).trim()
                        if (s.isNotEmpty()) add(s)
                    }
                }
            }
            val edgesArr = obj.optJSONObject("relations")?.optJSONArray("edges")
            val relations = buildList {
                if (edgesArr != null) {
                    for (i in 0 until edgesArr.length()) {
                        val edge = edgesArr.optJSONObject(i) ?: continue
                        val node = edge.optJSONObject("node") ?: continue
                        val nodeId = node.optInt("id", 0)
                        if (nodeId > 0) {
                            add(
                                AnimeRelationEdge(
                                    relationType = edge.optString("relationType"),
                                    nodeId = nodeId,
                                    nodeType = node.optString("type"),
                                    nodeFormat = node.optString("format"),
                                ),
                            )
                        }
                    }
                }
            }
            val genresArr = obj.optJSONArray("genres")
            val genres = buildList {
                if (genresArr != null) {
                    for (i in 0 until genresArr.length()) {
                        val g = genresArr.optString(i).trim()
                        if (g.isNotEmpty()) add(g)
                    }
                }
            }
            return AnimeMedia(
                id = obj.optInt("id", 0),
                idMal = obj.optInt("idMal", 0),
                title = AnimeTitle(
                    english = AnimeParsing.looseString(titleObj ?: JSONObject(), "english"),
                    romaji = AnimeParsing.looseString(titleObj ?: JSONObject(), "romaji"),
                    nativeTitle = AnimeParsing.looseString(titleObj ?: JSONObject(), "native"),
                ),
                synonyms = synonyms,
                description = AnimeParsing.looseString(obj, "description"),
                coverImageLarge = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(coverObj ?: JSONObject(), "large")),
                coverImageExtraLarge = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(coverObj ?: JSONObject(), "extraLarge")),
                coverImageMedium = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(coverObj ?: JSONObject(), "medium")),
                bannerImage = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(obj, "bannerImage")),
                format = AnimeParsing.looseString(obj, "format"),
                status = AnimeParsing.looseString(obj, "status"),
                episodes = obj.optInt("episodes", 0),
                duration = obj.optInt("duration", 0),
                averageScore = obj.optInt("averageScore", 0),
                genres = genres,
                startDate = AnimeStartDate(
                    year = startObj?.optInt("year", 0) ?: 0,
                    month = startObj?.optInt("month", 0) ?: 0,
                    day = startObj?.optInt("day", 0) ?: 0,
                ),
                relations = relations,
                nextAiringEpisode = nextObj?.optInt("episode", 0)?.takeIf { it > 0 },
            )
        }
    }
}
