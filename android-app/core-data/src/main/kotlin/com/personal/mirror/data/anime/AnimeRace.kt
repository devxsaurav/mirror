package com.personal.mirror.data.anime

import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.player.TrackLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.ConcurrentHashMap

internal class AnimeRace(private val http: AnimeHttpClient?) {
    private val scores = ConcurrentHashMap<String, Long>()
    private val cache = ConcurrentHashMap<String, Pair<Long, StreamInfo>>()
    fun cost(provider: AnimeProvider) = scores[provider.name] ?: 1000L

    fun record(name: String, elapsed: Long, success: Boolean) {
        val sample = if (success) elapsed.coerceIn(1, 5000) else 8000L
        scores.compute(name) { _, old -> ((old ?: 1000L) + sample) / 2 }
    }

    fun clear() {
        cache.clear()
        scores.clear()
    }

    fun cached(key: String) = cache[key]?.takeIf { it.first > System.currentTimeMillis() }?.second

    fun save(key: String, stream: StreamInfo) {
        val now = System.currentTimeMillis()
        val url = stream.url.toHttpUrlOrNull() ?: return
        val expires = listOf("exp", "expires", "expire").mapNotNull {
            url.queryParameter(it)?.toLongOrNull()
        }.minOrNull()?.let { if (it < 10000000000L) it * 1000 else it }
        val until = minOf(now + 120000, (expires ?: Long.MAX_VALUE) - 15000)
        if (until <= now) return
        if (cache.size >= 32) cache.clear()
        cache[key] = until to stream
    }

    suspend fun height(stream: StreamInfo): Int {
        val hint = heightHint(stream)
        if (http == null || !(stream.mimeType.equals(AnimeParsing.MIME_HLS,true) ||
                stream.url.substringBefore('?').endsWith(".m3u8",true))) return hint
        val headers = stream.headers.toMutableMap()
        if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
        return withTimeoutOrNull(650) {
            try {
                manifestHeight(http.getText(stream.url, headers, retryTransient = false))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) { null }
        } ?: hint
    }

    companion object {
        private val resolution = Regex("""(?i)\b(480|720|1080|1440|2160)p\b""")
        private val dimensions = Regex("""(?i)\bRESOLUTION=(\d+)x(\d+)""")

        private const val PROBE_TIMEOUT_MS = 6_000L

        suspend fun manifest(http: AnimeHttpClient, url: String, headers: Map<String, String>): String? =
            withTimeoutOrNull(PROBE_TIMEOUT_MS) {
                try {
                    http.getText(url, headers, retryTransient = false)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
            }

        /** Height stated by the source, or named in the URL. */
        fun heightHint(stream: StreamInfo): Int = stream.height.takeIf { it > 0 }
            ?: resolution.find(stream.url)?.groupValues?.get(1)?.toIntOrNull()
            ?: 0

        /** Quality tiers in a master playlist. Widescreen counts by width: 1920x816 is 1080p. */
        fun manifestHeights(text: String): List<Int> = text.lineSequence()
            .filter { it.startsWith("#EXT-X-STREAM-INF:") }
            .mapNotNull { dimensions.find(it)?.groupValues }
            .map { TrackLogic.effectiveQualityHeight(it[1].toInt(), it[2].toInt()) }
            .toList()

        fun manifestHeight(text: String): Int? = manifestHeights(text).maxOrNull()
    }
}
