package com.personal.mirror.data.anime

import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap

data class AniZipEpisodeInfo(
    val titles: Map<String, String>,
    val summary: String,
    val overview: String,
    val image: String,
    val lengthMinutes: Int,
    val episodeNumber: Int,
)

/**
 * Best-effort keyless episode metadata enrichment backed by `api.ani.zip/mappings`.
 * Failures or timeouts never block episode listing or playback.
 */
class AniZipEpisodeMetadata(
    private val baseUrl: String = AnimeConfig.DEFAULT_ANIZIP_EPISODES_URL,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedEpisodes(
        val items: Map<String, AniZipEpisodeInfo>,
        val untilMs: Long,
    )

    private val cache = ConcurrentHashMap<Int, CachedEpisodes>()

    fun clearCache() {
        cache.clear()
    }

    suspend fun get(anilistId: Int): Map<String, AniZipEpisodeInfo> {
        val now = clockMs()
        cache[anilistId]?.takeIf { now < it.untilMs }?.let { return it.items }

        val parsedUrl = baseUrl.toHttpUrlOrNull() ?: return emptyMap()
        val target = parsedUrl.newBuilder()
            .setQueryParameter("anilist_id", anilistId.toString())
            .build()
            .toString()

        var items: Map<String, AniZipEpisodeInfo> = emptyMap()
        var ttlMs = NEGATIVE_TTL_MS

        val body = withTimeoutOrNull(TIMEOUT_MS) {
            runCatching { http.getText(target, retryTransient = false) }.getOrNull()
        }
        if (!body.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(body)
                val mappedId = root.optJSONObject("mappings")?.optInt("anilist_id", 0) ?: 0
                if (mappedId == anilistId) {
                    val epsObj = root.optJSONObject("episodes")
                    if (epsObj != null) {
                        val map = LinkedHashMap<String, AniZipEpisodeInfo>()
                        val keys = epsObj.keys()
                        while (keys.hasNext()) {
                            val key = keys.next()
                            val epObj = epsObj.optJSONObject(key) ?: continue
                            val titlesObj = epObj.optJSONObject("title")
                            val titleMap = LinkedHashMap<String, String>()
                            if (titlesObj != null) {
                                val tKeys = titlesObj.keys()
                                while (tKeys.hasNext()) {
                                    val tk = tKeys.next()
                                    val tv = AnimeParsing.looseString(titlesObj, tk)
                                    if (tv.isNotEmpty()) titleMap[tk] = tv
                                }
                            }
                            map[key] = AniZipEpisodeInfo(
                                titles = titleMap,
                                summary = AnimeParsing.looseString(epObj, "summary"),
                                overview = AnimeParsing.looseString(epObj, "overview"),
                                image = AnimeParsing.looseString(epObj, "image"),
                                lengthMinutes = epObj.optInt("length", 0),
                                episodeNumber = epObj.optInt("episodeNumber", 0),
                            )
                        }
                        items = map
                        ttlMs = POSITIVE_TTL_MS
                    }
                }
            }
        }

        if (cache.size > MAX_CACHE_ENTRIES) {
            cache.clear()
        }
        cache[anilistId] = CachedEpisodes(items, clockMs() + ttlMs)
        return items
    }

    companion object {
        private const val TIMEOUT_MS = 5_000L
        private const val POSITIVE_TTL_MS = 30 * 60 * 1000L
        private const val NEGATIVE_TTL_MS = 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 1000
    }
}
