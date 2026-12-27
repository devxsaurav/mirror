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
    val manifests = ManifestCache()
    private data class Rate(val at: Long, val bytesPerSecond: Double, val samples: Int)
    private val throughput = LinkedHashMap<String, Rate>()
    private fun origin(url: String) = url.toHttpUrlOrNull()?.let { "${it.scheme}://${it.host}:${it.port}" }

    @Synchronized
    fun observe(url: String, bytes: Long, elapsedMs: Long) {
        if (bytes < 128 * 1024 || elapsedMs < 20) return
        val origin = origin(url) ?: return
        val now = System.nanoTime()
        val prev = throughput.remove(origin)?.takeIf { now - it.at < RATE_TTL_NS }
        val bps = bytes * 1000.0 / elapsedMs
        if (throughput.size >= 128) throughput.remove(throughput.keys.first())
        throughput[origin] = Rate(now, (prev?.bytesPerSecond ?: bps) * 0.75 + bps * 0.25, (prev?.samples ?: 0) + 1)
    }

    @Synchronized
    fun rate(url: String): Double? {
        val key = origin(url) ?: return null
        return throughput[key]?.takeIf { it.samples >= 3 && System.nanoTime() - it.at < RATE_TTL_NS }?.bytesPerSecond
    }
    fun cost(provider: AnimeProvider) = scores[provider.name] ?: 1000L

    fun record(name: String, elapsed: Long, success: Boolean) {
        val sample = if (success) elapsed.coerceIn(1, 5000) else 8000L
        scores.compute(name) { _, old -> ((old ?: 1000L) + sample) / 2 }
    }

    @Synchronized
    fun clear() {
        throughput.clear()
        cache.clear()
        scores.clear()
        manifests.clear()
    }

    fun evict(key: String) {
        cache.remove(key)
    }

    fun cached(key: String) = cache[key]?.takeIf { it.first > System.currentTimeMillis() }?.second

    fun save(key: String, stream: StreamInfo) {
        val until = freshUntil(stream.url, System.currentTimeMillis(), 120_000L) ?: return
        if (cache.size >= 32) cache.clear()
        cache[key] = until to stream
    }

    suspend fun height(stream: StreamInfo): Int {
        val hint = heightHint(stream)
        if (http == null || !(stream.mimeType.equals(AnimeParsing.MIME_HLS,true) ||
                stream.url.substringBefore('?').endsWith(".m3u8",true))) return hint
        val headers = stream.headers.toMutableMap()
        if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
        val text = manifests.probe(http, stream.url, headers, 650)
        return text?.let(::manifestHeight) ?: hint
    }

    companion object {
        private const val RATE_TTL_NS = 300_000_000_000L
        private val resolution = Regex("""(?i)\b(480|720|1080|1440|2160)p\b""")
        private val dimensions = Regex("""(?i)\bRESOLUTION=(\d+)x(\d+)""")

        const val PROBE_TIMEOUT_MS = 6_000L

        /** How long something fetched from [url] may be reused; null when it expires too soon. */
        fun freshUntil(url: String, now: Long, ttlMs: Long): Long? {
            val parsed = url.toHttpUrlOrNull() ?: return null
            val expires = listOf("exp", "expires", "expire").mapNotNull {
                parsed.queryParameter(it)?.toLongOrNull()
            }.minOrNull()?.let { if (it < 10000000000L) it * 1000 else it }
            return minOf(now + ttlMs, (expires ?: Long.MAX_VALUE) - 15_000).takeIf { it > now }
        }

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
