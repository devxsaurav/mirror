package com.personal.mirror.data.anime

import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.SkipRanges
import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Port of `projector-remote/internal/anime/reference_providers.go` and `reference_sites.go`.
 * Covers 9 direct keyless providers without requiring WebView/iframe embeds:
 * `anikoto`, `anibd`, `senshi`, `kaa`, `animedunya`, `anidbapp`, `animenosub`, `animeonsen`, `aniwaves`.
 */
class AnimeReferenceProvider(
    private val kind: String,
    private val baseUrl: String,
    private val http: AnimeHttpClient,
    private val secondaryUrl: String = "",
) : AnimeProvider {

    override val name: String get() = kind

    private data class AnimeOnsenSession(
        val token: String,
        val apiOrigin: String,
        val searchOrigin: String,
        val searchToken: String,
    )

    private val onsenMutex = Mutex()
    private var onsenSession: AnimeOnsenSession? = null

    override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo = when (kind) {
        KIND_ANIKOTO -> resolveAniKoto(media, episode, audio)
        KIND_ANIBD -> resolveAniBD(media, episode, audio)
        KIND_SENSHI -> resolveSenshi(media, episode, audio)
        KIND_KAA -> resolveKaa(media, episode, audio)
        KIND_ANIMEDUNYA -> resolveAnimeDunya(media, episode, audio)
        KIND_ANIDBAPP -> resolveAniDBApp(media, episode, audio)
        KIND_ANIMENOSUB -> resolveAnimeNoSub(media, episode, audio)
        KIND_ANIMEONSEN -> resolveAnimeOnsen(media, episode, audio)
        KIND_ANIWAVES -> resolveAniWaves(media, episode, audio)
        else -> throw NetMirrorException.SourceUnavailable("Unsupported anime provider: $kind")
    }

    /** Optional Senshi episode skip-times enrichment (`GET /episodes/<malId>`). */
    suspend fun fetchSenshiSkipRanges(malId: Int, episode: Int): SkipRanges {
        if (kind != KIND_SENSHI || malId < 1 || episode < 1) return SkipRanges()
        val body = runCatching {
            http.getText(AnimeParsing.endpoint(baseUrl, "/episodes/$malId"), retryTransient = false)
        }.getOrNull() ?: return SkipRanges()
        val arr = runCatching { JSONArray(body) }.getOrNull() ?: return SkipRanges()
        val target = episode.toString()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            if (AnimeParsing.looseString(item, "ep_id").ifBlank { AnimeParsing.looseString(item, "number") } == target) {
                return SkipFieldsParser.parse(item)
            }
        }
        return SkipRanges()
    }

    private suspend fun getJsonText(path: String, query: Map<String, String> = emptyMap()): String {
        val base = AnimeParsing.endpoint(baseUrl, path).toHttpUrlOrNull()
            ?: throw NetMirrorException.SourceUnavailable("$kind: invalid URL $baseUrl$path")
        val builder = base.newBuilder()
        for ((k, v) in query) {
            builder.setQueryParameter(k, v)
        }
        return http.getText(builder.build().toString())
    }

    private suspend fun ajaxResult(path: String, referer: String): Any {
        val headers = mapOf(
            "Referer" to referer,
            "X-Requested-With" to "XMLHttpRequest",
            "Accept" to "application/json, text/javascript, */*; q=0.01",
        )
        val body = http.getText(AnimeParsing.endpoint(baseUrl, path), headers = headers)
        val obj = JSONObject(body)
        if (!obj.has("result") || obj.isNull("result")) return obj
        return obj.get("result")
    }

    private suspend fun directOrEmbed(rawUrl: String, referer: String): StreamInfo? {
        if (!AnimeParsing.validHttpUrl(rawUrl)) return null
        if (AnimeParsing.isHlsUrl(rawUrl) || AnimeParsing.isMp4Url(rawUrl)) {
            return StreamInfo(
                url = rawUrl,
                referer = referer,
                mimeType = AnimeParsing.streamMime("", rawUrl),
                provider = name,
            )
        }
        val fragmentHls = AnimeParsing.decodeUrlFragmentHls(rawUrl)
        if (fragmentHls.isNotEmpty()) {
            return StreamInfo(
                url = fragmentHls,
                referer = referer,
                mimeType = AnimeParsing.MIME_HLS,
                provider = name,
            )
        }
        val page = runCatching {
            http.getText(rawUrl, headers = mapOf("Referer" to referer))
        }.getOrNull() ?: return null
        val hls = AnimeParsing.hlsFromHtml(page)
        if (AnimeParsing.validHttpUrl(hls)) {
            return StreamInfo(
                url = hls,
                referer = AnimeParsing.originOf(rawUrl),
                mimeType = AnimeParsing.MIME_HLS,
                provider = name,
            )
        }
        return null
    }

    // ---- 1. AniKoto (direct site ajax flow) ----

    private suspend fun resolveAniKoto(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val candidates = mutableListOf<AnimeParsing.TitleCandidate>()
        val seenQueries = HashSet<String>()
        for (query in media.allTitles().take(5)) {
            val key = AnimeParsing.normalized(query)
            if (key.isEmpty() || !seenQueries.add(key)) continue
            val page = runCatching {
                http.getText(
                    AnimeParsing.endpoint(baseUrl, "/filter?keyword=${AnimeParsing.urlEncode(query)}"),
                    headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"),
                )
            }.getOrNull() ?: continue
            for (anchor in ANCHOR_RE.findAll(page)) {
                val block = anchor.value
                val openTag = OPEN_ANCHOR_RE.find(block)?.value ?: continue
                if (!AnimeParsing.attr(openTag, "class").lowercase(Locale.US).contains("d-title")) continue
                val slug = AnimeParsing.capture("""/watch/([^/?#]+)""", AnimeParsing.attr(openTag, "href"))
                if (slug.isEmpty()) continue
                candidates.add(
                    AnimeParsing.TitleCandidate(
                        id = slug,
                        titles = listOf(AnimeParsing.plain(block), AnimeParsing.attr(openTag, "data-jp")),
                    ),
                )
            }
        }
        val slug = AnimeParsing.uniqueMatch(media, candidates)
        val showPage = http.getText(
            AnimeParsing.endpoint(baseUrl, "/watch/${AnimeParsing.pathSegmentEncode(slug)}"),
            headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"),
        )
        val showId = AnimeParsing.capture("""data-id=["'](\d+)["']""", showPage)
        if (showId.isEmpty()) throw NetMirrorException.SourceUnavailable("AniKoto: show ID missing")

        val epHtml = ajaxResult(
            "/ajax/episode/list/${AnimeParsing.pathSegmentEncode(showId)}",
            baseUrl.trimEnd('/') + "/watch/$slug",
        ) as? String ?: throw NetMirrorException.SourceUnavailable("AniKoto: invalid episode list")

        var epIds = ""
        var epMal = ""
        for (tag in EP_DATA_ID_RE.findAll(epHtml)) {
            val num = AnimeParsing.attr(tag.value, "data-num").toIntOrNull()
            if (num == ep) {
                epIds = AnimeParsing.attr(tag.value, "data-ids")
                epMal = AnimeParsing.attr(tag.value, "data-mal")
                break
            }
        }
        if (epIds.isEmpty()) throw NetMirrorException.SourceUnavailable("AniKoto: episode $ep unavailable")
        if (epMal.isNotEmpty() && media.idMal > 0 && epMal != media.idMal.toString()) {
            throw NetMirrorException.SourceUnavailable("AniKoto: MAL identity mismatch")
        }

        val serverHtml = ajaxResult(
            "/ajax/server/list?servers=${AnimeParsing.urlEncode(epIds)}",
            baseUrl.trimEnd('/') + "/",
        ) as? String ?: throw NetMirrorException.SourceUnavailable("AniKoto: invalid server list")

        val links = mutableListOf<String>()
        for (group in SERVER_DIV_UL_RE.findAll(serverHtml)) {
            val groupType = group.groupValues[1]
            if (groupType != audio && !(audio == AnimeCanonicalId.AUDIO_SUB && groupType == "hsub")) continue
            for (li in SERVER_LI_RE.findAll(group.value)) {
                val id = AnimeParsing.attr(li.value, "data-link-id")
                val label = AnimeParsing.plain(li.value).lowercase(Locale.US)
                if (id.isNotEmpty() && !label.contains("download") && !label.contains("kiwi")) {
                    links.add(id)
                }
            }
        }

        for (linkId in links) {
            val resolvedObj: JSONObject? = if (AnimeParsing.validHttpUrl(linkId)) {
                JSONObject().put("url", linkId)
            } else {
                val res = runCatching {
                    ajaxResult("/ajax/server?get=${AnimeParsing.urlEncode(linkId)}", baseUrl.trimEnd('/') + "/")
                }.getOrNull()
                when (res) {
                    is JSONObject -> res
                    is String -> runCatching { JSONObject(res) }.getOrNull()
                    else -> null
                }
            }
            val url = resolvedObj?.optString("url").orEmpty()
            val stream = directOrEmbed(url, baseUrl.trimEnd('/') + "/")
            if (stream != null) {
                return stream.copy(skipRanges = SkipFieldsParser.parse(resolvedObj))
            }
        }
        throw NetMirrorException.SourceUnavailable("AniKoto: no direct $audio HLS/MP4 source")
    }

    // ---- 2. AniBD ----

    private suspend fun resolveAniBD(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val groups = JSONArray(getJsonText("/api2.php", mapOf("epid" to media.id.toString())))
        val epText = ep.toString()
        for (i in 0 until groups.length()) {
            val group = groups.optJSONObject(i) ?: continue
            if (AnimeParsing.audioFromName(group.optString("server_name")) != audio) continue
            val dataArr = group.optJSONArray("server_data") ?: continue
            for (j in 0 until dataArr.length()) {
                val item = dataArr.optJSONObject(j) ?: continue
                val num = item.optString("name").ifBlank { item.optString("slug") }
                val link = item.optString("link")
                if (num != epText || link.isEmpty()) continue
                val playersText = runCatching { getJsonText("/apilink.php", mapOf("data" to link)) }.getOrNull()
                    ?: continue
                val players = runCatching { JSONArray(playersText) }.getOrNull() ?: continue
                for (k in 0 until players.length()) {
                    val player = players.optJSONObject(k) ?: continue
                    val playerLink = player.optString("link")
                    if (!AnimeParsing.validHttpUrl(playerLink)) continue
                    val ref = AnimeParsing.originOf(playerLink)
                    val page = runCatching { http.getText(playerLink, headers = mapOf("Referer" to ref)) }.getOrNull()
                        ?: continue
                    val rawHls = AnimeParsing.capture("""videoUrl\s*:\s*["']([^"']+)["']""", page, setOf(RegexOption.IGNORE_CASE))
                    val hls = AnimeParsing.absoluteUrl(ref, rawHls)
                    if (AnimeParsing.isHlsUrl(hls)) {
                        return StreamInfo(
                            url = hls,
                            referer = ref,
                            mimeType = AnimeParsing.MIME_HLS,
                            provider = name,
                        )
                    }
                }
            }
        }
        throw NetMirrorException.SourceUnavailable("AniBD: no direct $audio stream for episode $ep")
    }

    // ---- 3. Senshi ----

    private suspend fun resolveSenshi(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        if (media.idMal < 1) {
            throw NetMirrorException.SourceUnavailable("Senshi: AniList title has no MAL mapping")
        }
        val embeds = JSONArray(getJsonText("/episode-embeds/${media.idMal}/$ep"))
        val sourceBase = secondaryUrl.ifBlank { AnimeConfig.DEFAULT_SENSHI_SOURCES_URL }
        for (i in 0 until embeds.length()) {
            val embed = embeds.optJSONObject(i) ?: continue
            val status = embed.optString("status")
            val remoteId = embed.optString("remote_source_id")
            if (AnimeParsing.audioFromName(status) != audio || remoteId.isEmpty()) continue
            val sourcesText = runCatching {
                http.getText(AnimeParsing.endpoint(sourceBase, "/_v1/sources?id=${AnimeParsing.urlEncode(remoteId)}"))
            }.getOrNull() ?: continue
            val sources = runCatching { JSONArray(sourcesText) }.getOrNull() ?: continue
            for (j in 0 until sources.length()) {
                val entry = sources.optJSONObject(j) ?: continue
                val srcObj = entry.optJSONObject("source") ?: continue
                val srcUrl = srcObj.optString("src")
                val srcAudio = srcObj.optString("audio")
                if (!AnimeParsing.validHttpUrl(srcUrl)) continue
                if (srcAudio.isNotEmpty() && srcAudio != "both" && srcAudio != audio) continue
                val mime = AnimeParsing.streamMime("", srcUrl)
                if (mime.isEmpty()) continue
                val tracksArr = entry.optJSONArray("tracks")
                val subtitles = buildList {
                    if (tracksArr != null) {
                        for (t in 0 until tracksArr.length()) {
                            val track = tracksArr.optJSONObject(t) ?: continue
                            val subUrl = track.optString("vtt_url").ifBlank { track.optString("url") }
                            val label = track.optString("label")
                            if (AnimeParsing.validHttpUrl(subUrl) && !label.equals("chapter", ignoreCase = true)) {
                                add(
                                    ExternalSubtitleSpec(
                                        url = subUrl,
                                        label = label,
                                        language = AnimeParsing.languageCode(label),
                                        mimeType = "text/vtt",
                                        isDefault = track.optBoolean("default", false),
                                    ),
                                )
                            }
                        }
                    }
                }
                return StreamInfo(
                    url = srcUrl,
                    referer = baseUrl.trimEnd('/') + "/",
                    mimeType = mime,
                    subtitles = subtitles,
                    provider = name,
                )
            }
        }
        throw NetMirrorException.SourceUnavailable("Senshi: no direct $audio stream for episode $ep")
    }

    // ---- 4. KAA ----

    private suspend fun resolveKaa(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val titles = media.allTitles()
        val seenQueries = HashSet<String>()
        val seenSlugs = HashSet<String>()
        var bestSlug = ""
        var bestLocales = emptyList<String>()
        var bestScore = 0.0
        var secondScore = 0.0

        for (raw in titles.take(4)) {
            val cleaned = AnimeParsing.normalizeQuerySpaces(raw)
            val words = cleaned.split(Regex("\\s+")).filter { it.isNotEmpty() }
            val queryVariants = if (words.size > 3) {
                listOf(words.take(2).joinToString(" "), words.take(3).joinToString(" "))
            } else {
                listOf(cleaned)
            }
            for (query in queryVariants) {
                val key = AnimeParsing.normalized(query)
                if (query.length < 3 || !seenQueries.add(key)) continue
                val payload = JSONObject().put("page", 1).put("query", query).toString()
                val body = runCatching {
                    http.postJson(
                        AnimeParsing.endpoint(baseUrl, "/api/fsearch"),
                        payload,
                        headers = mapOf("Accept" to "application/json"),
                    )
                }.getOrNull() ?: continue
                val arr = runCatching { JSONObject(body).optJSONArray("result") }.getOrNull() ?: continue
                for (i in 0 until arr.length()) {
                    val c = arr.optJSONObject(i) ?: continue
                    val slug = c.optString("slug")
                    if (slug.isEmpty() || !seenSlugs.add(slug)) continue
                    val title = c.optString("title_en").ifBlank { c.optString("title") }
                    var score = AnimeParsing.diceScore(titles, title)
                    val year = c.optInt("year", 0)
                    if (media.startDate.year > 0 && year > 0) {
                        score = when (abs(media.startDate.year - year)) {
                            0 -> min(1.0, score * 1.2)
                            1 -> score * 0.8
                            else -> score * 0.5
                        }
                    }
                    val isMovie = c.optString("type").equals("movie", ignoreCase = true)
                    if ((media.format == "MOVIE") != isMovie) {
                        score *= 0.25
                    }
                    if (score > bestScore) {
                        secondScore = bestScore
                        bestScore = score
                        bestSlug = slug
                        bestLocales = jsonStringList(c.optJSONArray("locales"))
                    } else if (score > secondScore) {
                        secondScore = score
                    }
                }
            }
        }
        if (bestSlug.isEmpty() || bestScore < 0.6 || (secondScore > 0.0 && bestScore - secondScore < 0.08)) {
            throw NetMirrorException.SourceUnavailable("KAA: no unambiguous title match")
        }

        val info = JSONObject(getJsonText("/api/show/${AnimeParsing.pathSegmentEncode(bestSlug)}"))
        val infoLocales = jsonStringList(info.optJSONArray("locales"))
        if (audio == AnimeCanonicalId.AUDIO_DUB && "en-US" !in infoLocales && "en-US" !in bestLocales) {
            throw NetMirrorException.SourceUnavailable("KAA has no English dub")
        }

        val firstPage = JSONObject(
            getJsonText(
                "/api/show/${AnimeParsing.pathSegmentEncode(bestSlug)}/episodes",
                mapOf("ep" to "1", "lang" to "ja-JP"),
            ),
        )
        var episodeSlug = findKaaEpisodeSlug(firstPage.optJSONArray("result"), ep)
        if (episodeSlug.isEmpty()) {
            val pages = firstPage.optJSONArray("pages")
            if (pages != null) {
                for (i in 0 until pages.length()) {
                    val pageObj = pages.optJSONObject(i) ?: continue
                    val epsArr = pageObj.optJSONArray("eps") ?: continue
                    if (epsArr.length() == 0) continue
                    val firstEpNum = epsArr.optInt(0, 0)
                    if (firstEpNum < 1 || ep < firstEpNum) continue
                    val nextPageText = runCatching {
                        getJsonText(
                            "/api/show/${AnimeParsing.pathSegmentEncode(bestSlug)}/episodes",
                            mapOf("ep" to firstEpNum.toString(), "lang" to "ja-JP"),
                        )
                    }.getOrNull() ?: continue
                    episodeSlug = findKaaEpisodeSlug(JSONObject(nextPageText).optJSONArray("result"), ep)
                    if (episodeSlug.isNotEmpty()) break
                }
            }
        }
        if (episodeSlug.isEmpty() && info.optString("type").equals("movie", ignoreCase = true)) {
            val watchUri = info.optString("watch_uri")
            val match = Regex("""/ep-(\d+-[a-f0-9]+)$""").find(watchUri)
            if (match != null) episodeSlug = "ep-${match.groupValues[1]}"
        }
        if (episodeSlug.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("KAA: episode $ep unavailable")
        }

        val epObj = JSONObject(
            getJsonText("/api/show/${AnimeParsing.pathSegmentEncode(bestSlug)}/episode/${AnimeParsing.pathSegmentEncode(episodeSlug)}"),
        )
        val servers = epObj.optJSONArray("servers")
        if (servers != null) {
            for (i in 0 until servers.length()) {
                val srv = servers.optJSONObject(i) ?: continue
                val parsed = srv.optString("src").toHttpUrlOrNull() ?: continue
                val id = parsed.queryParameter("id").orEmpty()
                if (id.isEmpty()) continue
                val hls = "https://hls.krussdomi.com/manifest/${AnimeParsing.pathSegmentEncode(id)}/master.m3u8"
                return StreamInfo(
                    url = hls,
                    referer = "https://krussdomi.com/",
                    headers = mapOf("Referer" to "https://krussdomi.com/"),
                    mimeType = AnimeParsing.MIME_HLS,
                    provider = name,
                )
            }
        }
        throw NetMirrorException.SourceUnavailable("KAA: no direct stream for episode $ep")
    }

    private fun findKaaEpisodeSlug(arr: JSONArray?, ep: Int): String {
        if (arr == null) return ""
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val num = item.optInt("episode_number", 0)
            val slug = item.optString("slug")
            if (num == ep && slug.isNotEmpty()) {
                return "ep-$ep-$slug"
            }
        }
        return ""
    }

    // ---- 5. AnimeDunya ----

    private suspend fun resolveAnimeDunya(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        if (audio == AnimeCanonicalId.AUDIO_DUB) {
            throw NetMirrorException.SourceUnavailable("AnimeDunya only provides subtitled audio")
        }
        if (media.idMal < 1) {
            throw NetMirrorException.SourceUnavailable("AnimeDunya: AniList title has no MAL mapping")
        }
        val page = http.getText(
            AnimeParsing.endpoint(baseUrl, "/en/play/${media.idMal}/$ep"),
            headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"),
        )
        val embedded = AnimeParsing.parseEmbeddedObject(page, """\\?"stream\\?"\s*:\s*""")
            ?: throw NetMirrorException.SourceUnavailable("AnimeDunya: stream data missing")

        var sourceUrl = ""
        val subtitles = mutableListOf<ExternalSubtitleSpec>()
        val parsedObj = runCatching { JSONObject(embedded) }.getOrNull()
        if (parsedObj != null) {
            sourceUrl = parsedObj.optString("source")
            val subArr = parsedObj.optJSONArray("subtitles")
            if (subArr != null) {
                for (i in 0 until subArr.length()) {
                    val s = subArr.optJSONObject(i) ?: continue
                    val subUrl = s.optString("src").ifBlank { s.optString("url") }
                    if (!AnimeParsing.validHttpUrl(subUrl)) continue
                    subtitles.add(
                        ExternalSubtitleSpec(
                            url = subUrl,
                            label = s.optString("label"),
                            language = s.optString("srclang"),
                            mimeType = AnimeParsing.subtitleMimeFromUrl(subUrl),
                            isDefault = s.optBoolean("default", false),
                        ),
                    )
                }
            }
        }
        if (sourceUrl.isEmpty()) {
            sourceUrl = AnimeParsing.capture(""""source"\s*:\s*"([^"\\]+)""", page)
        }
        if (!AnimeParsing.isHlsUrl(sourceUrl) && !AnimeParsing.isMp4Url(sourceUrl)) {
            throw NetMirrorException.SourceUnavailable("AnimeDunya: no direct stream")
        }
        return StreamInfo(
            url = sourceUrl,
            referer = baseUrl.trimEnd('/') + "/",
            mimeType = AnimeParsing.streamMime("", sourceUrl),
            subtitles = subtitles,
            provider = name,
        )
    }

    // ---- 6. AniDB.app ----

    private suspend fun resolveAniDBApp(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val seenQueries = HashSet<String>()
        val candidateSlugs = LinkedHashSet<String>()
        for (title in media.allTitles()) {
            val words = title.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
            val prefix = words.take(4).joinToString(" ")
            for (query in listOf(title, prefix)) {
                val key = AnimeParsing.normalized(query)
                if (key.isEmpty() || !seenQueries.add(key)) continue
                val page = runCatching {
                    http.getText(
                        AnimeParsing.endpoint(baseUrl, "/search/suggestions?q=${AnimeParsing.urlEncode(query)}"),
                        headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/home"),
                    )
                }.getOrNull() ?: continue
                for (m in ANIDB_SUGGEST_RE.findAll(page)) {
                    var href = AnimeParsing.attr(m.value, "href")
                    href.toHttpUrlOrNull()?.encodedPath?.let { href = it }
                    val slug = AnimeParsing.capture("""^/anime/([^/?#]+)""", href)
                    if (slug.isNotEmpty()) candidateSlugs.add(slug)
                }
            }
        }

        var selectedSlug = ""
        for (slug in candidateSlugs) {
            val html = runCatching {
                http.getText(
                    AnimeParsing.endpoint(baseUrl, "/anime/${AnimeParsing.pathSegmentEncode(slug)}"),
                    headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/home"),
                )
            }.getOrNull() ?: continue
            val alId = AnimeParsing.capture("""https?://(?:www\.)?anilist\.co/anime/(\d+)""", html, setOf(RegexOption.IGNORE_CASE))
            val malId = AnimeParsing.capture("""https?://(?:www\.)?myanimelist\.net/anime/(\d+)""", html, setOf(RegexOption.IGNORE_CASE))
            val matched = alId == media.id.toString() ||
                (alId.isEmpty() && media.idMal > 0 && malId == media.idMal.toString())
            if (matched) {
                if (selectedSlug.isNotEmpty() && selectedSlug != slug) {
                    throw NetMirrorException.SourceUnavailable("AniDB.app: ambiguous external ID match")
                }
                selectedSlug = slug
            }
        }
        if (selectedSlug.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AniDB.app: no AniList/MAL identity match")
        }
        val siteId = AnimeParsing.capture("""-(\d+)$""", selectedSlug).toIntOrNull()
            ?: throw NetMirrorException.SourceUnavailable("AniDB.app: invalid site ID")

        val episodesObj = JSONObject(getJsonText("/api/frontend/anime/$siteId/episodes"))
            .optJSONObject("episodes")
            ?: throw NetMirrorException.SourceUnavailable("AniDB.app: episodes missing")
        val epKeys = buildSet {
            val iter = episodesObj.keys()
            while (iter.hasNext()) add(iter.next())
        }
        val sourceEpisode = resolveEpisodeOffset(epKeys, expected = media.airedEpisodes(), requested = ep)
        if (sourceEpisode < 1) {
            throw NetMirrorException.SourceUnavailable("AniDB.app: episode $ep unavailable")
        }
        val selectedEpId = episodesObj.optJSONObject(sourceEpisode.toString())?.optInt("id", 0) ?: 0
        if (selectedEpId < 1) {
            throw NetMirrorException.SourceUnavailable("AniDB.app: episode metadata missing")
        }

        val languagesArr = JSONObject(getJsonText("/api/frontend/episode/$selectedEpId/languages"))
            .optJSONArray("languages")
            ?: throw NetMirrorException.SourceUnavailable("AniDB.app: languages missing")
        val want = if (audio == AnimeCanonicalId.AUDIO_DUB) {
            setOf("dub", "eng", "en", "english")
        } else {
            setOf("sub", "jpn", "ja", "japanese")
        }
        for (i in 0 until languagesArr.length()) {
            val lang = languagesArr.optJSONObject(i) ?: continue
            val code = lang.optString("code").lowercase(Locale.US)
            val label = lang.optString("name").lowercase(Locale.US)
            val embedUrl = lang.optString("embed_url")
            if ((code !in want && label !in want) || !AnimeParsing.validHttpUrl(embedUrl)) continue
            val page = runCatching {
                http.getText(embedUrl, headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"))
            }.getOrNull() ?: continue
            val hls = AnimeParsing.hlsFromHtml(page)
            if (AnimeParsing.validHttpUrl(hls)) {
                return StreamInfo(
                    url = hls,
                    referer = AnimeParsing.originOf(embedUrl),
                    mimeType = AnimeParsing.MIME_HLS,
                    provider = name,
                )
            }
        }
        throw NetMirrorException.SourceUnavailable("AniDB.app: no direct $audio stream for episode $ep")
    }

    // ---- 7. AnimeNoSub ----

    private suspend fun resolveAnimeNoSub(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val matchedSlugs = LinkedHashSet<String>()
        for (query in media.allTitles().take(5)) {
            val form = "action=ts_ac_do_search&ts_ac_query=${AnimeParsing.urlEncode(query)}"
            val body = runCatching {
                http.postForm(
                    AnimeParsing.endpoint(baseUrl, "/wp-admin/admin-ajax.php"),
                    form,
                    baseUrl.trimEnd('/') + "/",
                )
            }.getOrNull() ?: continue
            val groups = runCatching { JSONObject(body).optJSONArray("anime") }.getOrNull() ?: continue
            for (i in 0 until groups.length()) {
                val all = groups.optJSONObject(i)?.optJSONArray("all") ?: continue
                for (j in 0 until all.length()) {
                    val item = all.optJSONObject(j) ?: continue
                    val slug = AnimeParsing.capture("""/anime/([^/?#]+)/?$""", item.optString("post_link"))
                    val title = item.optString("post_title")
                    if (slug.isNotEmpty() && AnimeParsing.normalized(title).isNotEmpty() && AnimeParsing.matches(media, title)) {
                        matchedSlugs.add(slug)
                    }
                }
            }
        }
        if (matchedSlugs.size != 1) {
            throw NetMirrorException.SourceUnavailable("AnimeNoSub: no unique exact title match")
        }
        val slug = matchedSlugs.first()
        val page = http.getText(
            AnimeParsing.endpoint(baseUrl, "/anime/${AnimeParsing.pathSegmentEncode(slug)}/"),
            headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"),
        )
        for (li in DATA_INDEX_LI_RE.findAll(page)) {
            val block = li.value
            val numText = AnimeParsing.plain(
                AnimeParsing.capture("""<div\s+class=["']epl-num["'][^>]*>([^<]+)""", block, IGNORECASE_DOTALL),
            )
            if (numText.toIntOrNull() != ep) continue
            val href = AnimeParsing.capture("""<a\s+href=["']([^"']+)""", block, IGNORECASE_DOTALL)
            val isDub = href.lowercase(Locale.US).contains("-dub")
            if ((audio == AnimeCanonicalId.AUDIO_DUB) != isDub) continue
            if (!AnimeParsing.validHttpUrl(href)) continue
            val epPage = runCatching {
                http.getText(href, headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"))
            }.getOrNull() ?: continue
            for (opt in OPTION_VALUE_RE.findAll(epPage)) {
                val decoded = AnimeParsing.base64DecodeString(opt.groupValues[1]) ?: continue
                val embed = AnimeParsing.capture("""src=["']([^"']+)""", decoded, IGNORECASE_DOTALL)
                if (!AnimeParsing.validHttpUrl(embed)) continue
                val streamPage = runCatching {
                    http.getText(embed, headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"))
                }.getOrNull() ?: continue
                val hls = AnimeParsing.hlsFromHtml(streamPage)
                if (AnimeParsing.validHttpUrl(hls)) {
                    return StreamInfo(
                        url = hls,
                        referer = AnimeParsing.originOf(embed),
                        mimeType = AnimeParsing.MIME_HLS,
                        provider = name,
                    )
                }
            }
        }
        throw NetMirrorException.SourceUnavailable("AnimeNoSub: direct $audio stream not found for episode $ep")
    }

    // ---- 8. AnimeOnsen ----

    private suspend fun resolveAnimeOnsen(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        if (audio != AnimeCanonicalId.AUDIO_SUB) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen only provides subtitled audio")
        }
        val session = getOnsenSession(force = false)
        val titles = media.allTitles()
        val seenQueries = HashSet<String>()
        val candidates = LinkedHashMap<String, JSONObject>()

        for (title in titles.take(8)) {
            val alt = AnimeParsing.normalizeQueryWordRuns(title).trim().replace(Regex("\\s+"), " ")
            for (q in listOf(title, alt)) {
                val key = AnimeParsing.normalized(q)
                if (key.isEmpty() || !seenQueries.add(key)) continue
                val body = JSONObject().put(
                    "queries",
                    JSONArray().put(
                        JSONObject()
                            .put("indexUid", "content")
                            .put("q", q)
                            .put("limit", 20),
                    ),
                ).toString()
                val resp = runCatching {
                    onsenRequest(
                        target = "${session.searchOrigin}/multi-search",
                        isSearch = true,
                        session = session,
                        body = body,
                    )
                }.getOrNull() ?: continue
                val results = resp.optJSONArray("results") ?: continue
                for (i in 0 until results.length()) {
                    val hits = results.optJSONObject(i)?.optJSONArray("hits") ?: continue
                    for (j in 0 until hits.length()) {
                        val hit = hits.optJSONObject(j) ?: continue
                        val id = AnimeParsing.looseString(hit, "content_id")
                        if (id.isNotEmpty()) candidates[id] = hit
                    }
                }
            }
        }

        data class Scored(val id: String, val score: Double)

        val valid = mutableListOf<Scored>()
        val activeSession = onsenSession ?: session
        for ((id, hit) in candidates) {
            val videoResp = runCatching {
                onsenRequest(
                    target = "${activeSession.apiOrigin}/v4/content/${AnimeParsing.pathSegmentEncode(id)}/video/1",
                    isSearch = false,
                    session = activeSession,
                    body = null,
                )
            }.getOrNull() ?: continue
            val meta = videoResp.optJSONObject("metadata") ?: continue
            val isMovie = meta.optBoolean("is_movie", false)
            if ((media.format == "MOVIE") != isMovie) continue
            val malId = meta.optInt("mal_id", 0)
            if (media.idMal > 0 && malId != media.idMal) continue
            val candidateTitle = hit.optString("content_title_en").ifBlank { hit.optString("content_title") }
            var score = AnimeParsing.diceScore(titles, candidateTitle)
            val totalEps = meta.optInt("total_episodes", 0)
            val aired = media.airedEpisodes()
            if (totalEps > 0 && aired > 1) {
                val ratio = minOf(totalEps, aired).toDouble() / maxOf(totalEps, aired).toDouble()
                score = score * 0.8 + ratio * 0.2
            }
            valid.add(Scored(id, score))
        }
        if (valid.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen: no identity-verified title match")
        }
        valid.sortByDescending { it.score }
        if (media.idMal == 0 && (valid[0].score < 0.82 || (valid.size > 1 && valid[0].score - valid[1].score < 0.08))) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen: ambiguous title match")
        }

        val currentSession = onsenSession ?: session
        val bestId = valid[0].id
        val episodesResp = onsenRequest(
            target = "${currentSession.apiOrigin}/v4/content/${AnimeParsing.pathSegmentEncode(bestId)}/episodes",
            isSearch = false,
            session = currentSession,
            body = null,
        )
        val epKey = ep.toString()
        if (!episodesResp.has(epKey)) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen: episode $ep unavailable")
        }
        val video = onsenRequest(
            target = "${currentSession.apiOrigin}/v4/content/${AnimeParsing.pathSegmentEncode(bestId)}/video/$epKey",
            isSearch = false,
            session = currentSession,
            body = null,
        )
        val uriObj = video.optJSONObject("uri")
            ?: throw NetMirrorException.SourceUnavailable("AnimeOnsen: missing stream URI")
        val streamUrl = uriObj.optString("stream")
        if (!AnimeParsing.isHlsUrl(streamUrl) && !AnimeParsing.isMp4Url(streamUrl)) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen: non-HLS/MP4 stream")
        }

        val metaObj = video.optJSONObject("metadata")
        var introRange = null as com.personal.mirror.data.api.SkipRange?
        val epSkipArr = metaObj?.optJSONArray("episode")
        if (epSkipArr != null) {
            for (i in 0 until epSkipArr.length()) {
                val item = epSkipArr.optJSONObject(i) ?: continue
                val parsed = SkipRanges.secondsRange(
                    SkipFieldsParser.skipNumber(item.opt("skipIntro_s")),
                    SkipFieldsParser.skipNumber(item.opt("skipIntro_e")),
                    "provider",
                )
                if (parsed != null) {
                    introRange = parsed
                    break
                }
            }
        }

        val uriSubs = uriObj.optJSONObject("subtitles")
        val metaSubs = metaObj?.optJSONObject("subtitles")
        val subtitles = buildList {
            if (uriSubs != null) {
                val keys = uriSubs.keys()
                while (keys.hasNext()) {
                    val code = keys.next()
                    val subUrl = uriSubs.optString(code)
                    if (!AnimeParsing.validHttpUrl(subUrl)) continue
                    val label = metaSubs?.optString(code).orEmpty().ifBlank { code }
                    add(
                        ExternalSubtitleSpec(
                            url = subUrl,
                            label = label,
                            language = code,
                            mimeType = "text/vtt",
                            isDefault = code == "en-US",
                        ),
                    )
                }
            }
        }

        val latestSession = onsenSession ?: currentSession
        return StreamInfo(
            url = streamUrl,
            referer = baseUrl.trimEnd('/') + "/",
            headers = mapOf("Authorization" to "Bearer ${latestSession.token}"),
            mimeType = AnimeParsing.streamMime("", streamUrl),
            subtitles = subtitles,
            skipRanges = SkipRanges(intro = introRange),
            provider = name,
        )
    }

    private suspend fun getOnsenSession(force: Boolean): AnimeOnsenSession = onsenMutex.withLock {
        if (!force) {
            onsenSession?.let { return it }
        }
        val resp = http.getResponse(baseUrl.trimEnd('/') + "/", retryTransient = false)
        val rawCookie = resp.cookies["ao.session"].orEmpty()
        if (rawCookie.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen session cookie missing")
        }
        val decodedBytes = AnimeParsing.base64DecodeBytes(AnimeParsing.urlDecode(rawCookie))
            ?: throw NetMirrorException.SourceUnavailable("AnimeOnsen session token invalid")
        if (decodedBytes.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen session token empty")
        }
        for (i in decodedBytes.indices) {
            decodedBytes[i] = (decodedBytes[i] + 1).toByte()
        }
        val token = decodedBytes.toString(Charsets.UTF_8)
        val apiOrigin = AnimeParsing.originWithoutSlash(AnimeParsing.metaContent(resp.body, "ao-api-origin"))
        val searchOrigin = AnimeParsing.originWithoutSlash(AnimeParsing.metaContent(resp.body, "ao-search-origin"))
        val searchToken = AnimeParsing.metaContent(resp.body, "ao-search-token")
        if (apiOrigin.isEmpty() || searchOrigin.isEmpty() || searchToken.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("AnimeOnsen session metadata missing")
        }
        val next = AnimeOnsenSession(
            token = token,
            apiOrigin = apiOrigin,
            searchOrigin = searchOrigin,
            searchToken = searchToken,
        )
        onsenSession = next
        next
    }

    private suspend fun onsenRequest(
        target: String,
        isSearch: Boolean,
        session: AnimeOnsenSession,
        body: String?,
    ): JSONObject {
        var current = session
        for (attempt in 0..1) {
            val authToken = if (isSearch) current.searchToken else current.token
            val headers = mapOf(
                "Authorization" to "Bearer $authToken",
                "Origin" to baseUrl.trimEnd('/'),
                "Referer" to baseUrl.trimEnd('/') + "/",
                "Accept" to "application/json, text/plain, */*",
            )
            val resp = http.requestRaw(
                method = if (body != null) "POST" else "GET",
                url = target,
                body = body,
                contentType = if (body != null) "application/json; charset=utf-8" else null,
                headers = headers,
            )
            if ((resp.code == 401 || resp.code == 403) && attempt == 0) {
                current = getOnsenSession(force = true)
                continue
            }
            if (resp.code !in 200..299) {
                throw NetMirrorException.Upstream(resp.code, "AnimeOnsen HTTP ${resp.code}")
            }
            return JSONObject(resp.body)
        }
        throw NetMirrorException.SourceUnavailable("AnimeOnsen authorization retry failed")
    }

    // ---- 9. AniWaves ----

    private suspend fun resolveAniWaves(media: AnimeMedia, ep: Int, audio: String): StreamInfo {
        val candidates = mutableListOf<AnimeParsing.TitleCandidate>()
        val seenQueries = HashSet<String>()
        for (query in media.allTitles().take(8)) {
            val key = AnimeParsing.normalized(query)
            if (key.isEmpty() || !seenQueries.add(key)) continue
            val page = runCatching {
                http.getText(
                    AnimeParsing.endpoint(baseUrl, "/filter?keyword=${AnimeParsing.urlEncode(query)}"),
                    headers = mapOf("Referer" to baseUrl.trimEnd('/') + "/"),
                )
            }.getOrNull() ?: continue
            for (anchor in ANCHOR_RE.findAll(page)) {
                val block = anchor.value
                val openTag = OPEN_ANCHOR_RE.find(block)?.value ?: continue
                if (!AnimeParsing.attr(openTag, "class").lowercase(Locale.US).contains("d-title")) continue
                val slug = AnimeParsing.capture("""/watch/([a-z0-9-]+)""", AnimeParsing.attr(openTag, "href"))
                if (slug.isEmpty() || AnimeParsing.capture("""-(\d+)$""", slug).isEmpty()) continue
                candidates.add(
                    AnimeParsing.TitleCandidate(
                        id = slug,
                        titles = listOf(AnimeParsing.plain(block), AnimeParsing.attr(openTag, "data-jp")),
                    ),
                )
            }
        }
        val slug = AnimeParsing.uniqueMatch(media, candidates)
        val siteId = AnimeParsing.capture("""-(\d+)$""", slug)
        val watchPath = "/watch/$slug"
        val epHtml = ajaxResult(
            "/ajax/episode/list/${AnimeParsing.pathSegmentEncode(siteId)}?vrf=",
            baseUrl.trimEnd('/') + watchPath,
        ) as? String ?: throw NetMirrorException.SourceUnavailable("AniWaves: invalid episode list")

        var epIds = ""
        var epSlug = ""
        for (tag in EP_DATA_NUM_RE.findAll(epHtml)) {
            val raw = tag.value
            if (AnimeParsing.attr(raw, "data-num") != ep.toString()) continue
            val ids = AnimeParsing.attr(raw, "data-ids")
            if (ids.isEmpty()) continue
            val matchesAudio = (audio == AnimeCanonicalId.AUDIO_SUB && AnimeParsing.attr(raw, "data-sub") == "1") ||
                (audio == AnimeCanonicalId.AUDIO_DUB && AnimeParsing.attr(raw, "data-dub") == "1")
            if (matchesAudio) {
                epIds = ids
                epSlug = AnimeParsing.attr(raw, "data-slug")
                break
            }
        }
        if (epIds.isEmpty()) throw NetMirrorException.SourceUnavailable("AniWaves: episode $ep unavailable")

        val referer = baseUrl.trimEnd('/') + "$watchPath/ep-$epSlug"
        val serversHtml = ajaxResult(
            "/ajax/server/list?servers=${AnimeParsing.urlEncode(siteId)}&eps=${AnimeParsing.urlEncode(epSlug)}",
            referer,
        ) as? String ?: throw NetMirrorException.SourceUnavailable("AniWaves: invalid servers")

        val markers = DATA_TYPE_DIV_RE.findAll(serversHtml).toList()
        for (i in markers.indices) {
            val groupAudio = markers[i].groupValues[1]
            if (groupAudio != audio) continue
            val start = markers[i].range.first
            val end = if (i + 1 < markers.size) markers[i + 1].range.first else serversHtml.length
            val section = serversHtml.substring(start, end)
            for (li in SERVER_LI_RE.findAll(section)) {
                val linkId = AnimeParsing.attr(li.value, "data-link-id")
                if (linkId.isEmpty()) continue
                val res = runCatching {
                    ajaxResult("/ajax/sources?id=${AnimeParsing.urlEncode(linkId)}&asi=0&autoPlay=0", referer)
                }.getOrNull()
                val sourceObj = when (res) {
                    is JSONObject -> res
                    is String -> runCatching { JSONObject(res) }.getOrNull()
                    else -> null
                } ?: continue
                val stream = directOrEmbed(sourceObj.optString("url"), referer)
                if (stream != null) {
                    return stream.copy(skipRanges = SkipFieldsParser.parse(sourceObj))
                }
            }
        }
        throw NetMirrorException.SourceUnavailable("AniWaves: no direct $audio HLS/MP4 source")
    }

    companion object {
        const val KIND_ANIKOTO = "anikoto"
        const val KIND_ANIBD = "anibd"
        const val KIND_SENSHI = "senshi"
        const val KIND_KAA = "kaa"
        const val KIND_ANIMEDUNYA = "animedunya"
        const val KIND_ANIDBAPP = "anidbapp"
        const val KIND_ANIMENOSUB = "animenosub"
        const val KIND_ANIMEONSEN = "animeonsen"
        const val KIND_ANIWAVES = "aniwaves"

        private val IGNORECASE_DOTALL = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
        private val ANCHOR_RE = Regex("""<a\b[^>]*>.*?</a>""", IGNORECASE_DOTALL)
        private val OPEN_ANCHOR_RE = Regex("""<a\b[^>]*>""", IGNORECASE_DOTALL)
        private val EP_DATA_ID_RE = Regex("""<a\b[^>]*data-id=["'][^"']*["'][^>]*>""", IGNORECASE_DOTALL)
        private val EP_DATA_NUM_RE = Regex("""<a\b[^>]*data-num=["'][^"']+["'][^>]*>""", IGNORECASE_DOTALL)
        private val SERVER_DIV_UL_RE = Regex("""<div\b[^>]*data-type=["']([^"']+)["'][^>]*>.*?</ul>\s*</div>""", IGNORECASE_DOTALL)
        private val DATA_TYPE_DIV_RE = Regex("""<div\b[^>]*data-type=["']([^"']+)["'][^>]*>""", IGNORECASE_DOTALL)
        private val SERVER_LI_RE = Regex("""<li\b[^>]*data-link-id=["'][^"']+["'][^>]*>.*?</li>""", IGNORECASE_DOTALL)
        private val ANIDB_SUGGEST_RE = Regex("""<a\b[^>]*data-search-item[^>]*>.*?</a>""", IGNORECASE_DOTALL)
        private val DATA_INDEX_LI_RE = Regex("""<li\b[^>]*data-index="\d+"[^>]*>.*?</li>""", IGNORECASE_DOTALL)
        private val OPTION_VALUE_RE = Regex("""<option\s+value=["']([A-Za-z0-9+/=]+)["'][^>]*>""", IGNORECASE_DOTALL)

        internal fun resolveEpisodeOffset(keys: Set<String>, expected: Int, requested: Int): Int {
            if (requested.toString() in keys) return requested
            if (expected < 1) return 0
            var minNum = 0
            var maxNum = 0
            for (raw in keys) {
                val n = raw.toIntOrNull() ?: continue
                if (n < 1) continue
                if (minNum == 0 || n < minNum) minNum = n
                if (n > maxNum) maxNum = n
            }
            if (minNum > 1 && maxNum - minNum + 1 >= expected) {
                val mapped = requested + minNum - 1
                if (mapped.toString() in keys) return mapped
            }
            return 0
        }

        private fun jsonStringList(arr: JSONArray?): List<String> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val s = arr.optString(i)
                    if (s.isNotEmpty()) add(s)
                }
            }
        }
    }
}
