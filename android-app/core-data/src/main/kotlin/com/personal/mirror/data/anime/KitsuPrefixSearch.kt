package com.personal.mirror.data.anime

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Keyless prefix search supplementing AniList's whole-word index.
 * Uses Kitsu's explicit `anilist/anime` mappings so returned items always preserve canonical
 * AniList IDs for playback, bookmarks, and watch history.
 */
class KitsuPrefixSearch(
    private val baseUrl: String = AnimeConfig.DEFAULT_KITSU_SEARCH_URL,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedResult(val items: List<SearchItem>, val untilMs: Long)

    private val cache = ConcurrentHashMap<String, CachedResult>()

    fun clearCache() {
        cache.clear()
    }

    suspend fun search(query: String): List<SearchItem> {
        val key = query.trim().lowercase(Locale.US)
        if (key.isEmpty()) return emptyList()
        val now = clockMs()
        cache[key]?.takeIf { now < it.untilMs }?.let { return it.items }

        val parsed = baseUrl.toHttpUrlOrNull()
            ?: throw IOException("Invalid Kitsu search URL: $baseUrl")
        val target = parsed.newBuilder()
            .setQueryParameter("filter[text]", query.trim())
            .setQueryParameter("page[limit]", "20")
            .setQueryParameter("include", "mappings")
            .build()
            .toString()

        val body = withTimeout(TIMEOUT_MS) {
            http.getText(target)
        }
        val root = JSONObject(body)
        val idsByMappingId = HashMap<String, String>()
        val included = root.optJSONArray("included")
        if (included != null) {
            for (i in 0 until included.length()) {
                val item = included.optJSONObject(i) ?: continue
                if (item.optString("type") != "mappings") continue
                val attrs = item.optJSONObject("attributes") ?: continue
                if (attrs.optString("externalSite") != "anilist/anime") continue
                val extId = attrs.optString("externalId").trim().toIntOrNull()
                if (extId != null && extId > 0) {
                    idsByMappingId[item.optString("id")] = extId.toString()
                }
            }
        }

        val items = mutableListOf<SearchItem>()
        val seenIds = HashSet<String>()
        val data = root.optJSONArray("data")
        if (data != null) {
            for (i in 0 until data.length()) {
                val entry = data.optJSONObject(i) ?: continue
                val attrs = entry.optJSONObject("attributes") ?: continue
                if (attrs.optBoolean("nsfw", false) || attrs.optString("ageRating") == "Rx") continue

                val mappingsData = entry.optJSONObject("relationships")
                    ?.optJSONObject("mappings")
                    ?.optJSONArray("data")
                    ?: continue
                var anilistId = ""
                for (j in 0 until mappingsData.length()) {
                    val mId = mappingsData.optJSONObject(j)?.optString("id").orEmpty()
                    val mapped = idsByMappingId[mId]
                    if (!mapped.isNullOrEmpty()) {
                        anilistId = mapped
                        break
                    }
                }
                if (anilistId.isEmpty() || !seenIds.add(anilistId)) continue

                val titlesObj = attrs.optJSONObject("titles")
                val name = titlesObj?.optString("en").orEmpty()
                    .ifBlank { attrs.optString("canonicalTitle") }
                val posterObj = attrs.optJSONObject("posterImage")
                val coverObj = attrs.optJSONObject("coverImage")
                val poster = AnimeParsing.firstValidHttpUrl(
                    posterObj?.let { AnimeParsing.looseString(it, "large") },
                    posterObj?.let { AnimeParsing.looseString(it, "medium") },
                    posterObj?.let { AnimeParsing.looseString(it, "original") },
                    posterObj?.let { AnimeParsing.looseString(it, "small") },
                    posterObj?.let { AnimeParsing.looseString(it, "tiny") },
                    coverObj?.let { AnimeParsing.looseString(it, "large") },
                    coverObj?.let { AnimeParsing.looseString(it, "original") },
                    coverObj?.let { AnimeParsing.looseString(it, "small") },
                    coverObj?.let { AnimeParsing.looseString(it, "tiny") },
                )
                items.add(
                    SearchItem(
                        id = anilistId,
                        ott = Ott.ANIME,
                        title = name,
                        poster = poster,
                        isPortrait = true,
                    ),
                )
            }
        }

        if (cache.size > MAX_CACHE_ENTRIES) {
            cache.clear()
        }
        cache[key] = CachedResult(items, clockMs() + CACHE_TTL_MS)
        return items
    }

    companion object {
        private const val TIMEOUT_MS = 8_000L
        private const val CACHE_TTL_MS = 10 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 500
    }
}
