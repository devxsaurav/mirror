package com.personal.mirror.data.anime

import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class AniZipEpisodeInfo(
    val titles: Map<String, String>,
    val summary: String,
    val overview: String,
    val image: String,
    val lengthMinutes: Int,
    val episodeNumber: Int,
)

data class AniZipArtwork(
    val banner: String = "",
    val fanart: String = "",
    val poster: String = "",
)

data class AniZipMappings(
    val episodes: Map<String, AniZipEpisodeInfo> = emptyMap(),
    val artwork: AniZipArtwork = AniZipArtwork(),
)

/**
 * Best-effort keyless episode metadata and fallback artwork enrichment backed by `api.ani.zip/mappings`.
 * Failures or timeouts never block episode listing or playback.
 */
class AniZipEpisodeMetadata(
    private val baseUrl: String = AnimeConfig.DEFAULT_ANIZIP_EPISODES_URL,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedMappings(
        val value: AniZipMappings,
        val untilMs: Long,
    )

    private val cache = ConcurrentHashMap<Int, CachedMappings>()

    fun clearCache() {
        cache.clear()
    }

    suspend fun get(anilistId: Int): Map<String, AniZipEpisodeInfo> =
        getMappings(anilistId).episodes

    suspend fun getMappings(anilistId: Int): AniZipMappings {
        val now = clockMs()
        cache[anilistId]?.takeIf { now < it.untilMs }?.let { return it.value }

        val parsedUrl = baseUrl.toHttpUrlOrNull() ?: return AniZipMappings()
        val target = parsedUrl.newBuilder()
            .setQueryParameter("anilist_id", anilistId.toString())
            .build()
            .toString()

        var value = AniZipMappings()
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
                    val episodes = if (epsObj != null) {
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
                                image = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(epObj, "image")),
                                lengthMinutes = epObj.optInt("length", 0),
                                episodeNumber = epObj.optInt("episodeNumber", 0),
                            )
                        }
                        map
                    } else {
                        emptyMap()
                    }
                    val artwork = parseArtwork(root)
                    if (episodes.isNotEmpty() || artwork != AniZipArtwork()) {
                        value = AniZipMappings(episodes = episodes, artwork = artwork)
                        ttlMs = POSITIVE_TTL_MS
                    }
                }
            }
        }

        if (cache.size > MAX_CACHE_ENTRIES) {
            cache.clear()
        }
        cache[anilistId] = CachedMappings(value, clockMs() + ttlMs)
        return value
    }

    private fun parseArtwork(root: JSONObject): AniZipArtwork {
        val images = root.optJSONArray("images") ?: return AniZipArtwork()
        var banner = ""
        var fanart = ""
        var poster = ""
        for (i in 0 until images.length()) {
            val imgObj = images.optJSONObject(i) ?: continue
            val url = AnimeParsing.firstValidHttpUrl(AnimeParsing.looseString(imgObj, "url"))
            if (url.isEmpty()) continue
            when (AnimeParsing.looseString(imgObj, "coverType").lowercase(Locale.US)) {
                "banner" -> if (banner.isEmpty()) banner = url
                "fanart" -> if (fanart.isEmpty()) fanart = url
                "poster" -> if (poster.isEmpty()) poster = url
            }
        }
        return AniZipArtwork(banner = banner, fanart = fanart, poster = poster)
    }

    companion object {
        private const val TIMEOUT_MS = 5_000L
        private const val POSITIVE_TTL_MS = 30 * 60 * 1000L
        private const val NEGATIVE_TTL_MS = 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 1000
    }
}
