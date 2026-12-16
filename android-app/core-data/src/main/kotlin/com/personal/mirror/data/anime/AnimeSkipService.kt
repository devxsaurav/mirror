package com.personal.mirror.data.anime

import com.personal.mirror.data.api.SkipRange
import com.personal.mirror.data.api.SkipRanges
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs

/**
 * Parses optional provider-supplied intro/outro skip timestamps across all common shapes.
 * Malformed optional metadata must never reject a playable stream.
 */
object SkipFieldsParser {
    fun parse(obj: JSONObject?): SkipRanges {
        if (obj == null) return SkipRanges()
        var ranges = SkipRanges(
            intro = parseSkipRange(obj.opt("intro"), "provider"),
            outro = parseSkipRange(obj.opt("outro"), "provider"),
        )
        ranges = ranges.fill(
            SkipRanges(
                intro = parseSkipRange(obj.opt("intro_chapter"), "provider"),
                outro = parseSkipRange(obj.opt("outro_chapter"), "provider"),
            ),
        )
        ranges = ranges.fill(
            SkipRanges(
                intro = SkipRanges.secondsRange(
                    skipNumber(obj.opt("intro_start")),
                    skipNumber(obj.opt("intro_end")),
                    "provider",
                ),
                outro = SkipRanges.secondsRange(
                    skipNumber(obj.opt("outro_start")),
                    skipNumber(obj.opt("outro_end")),
                    "provider",
                ),
            ),
        )
        val nested = obj.optJSONObject("skip_data")
        if (nested != null) {
            ranges = ranges.fill(
                SkipRanges(
                    intro = parseSkipRange(nested.opt("intro"), "provider"),
                    outro = parseSkipRange(nested.opt("outro"), "provider"),
                ),
            )
        }
        return ranges
    }

    internal fun skipNumber(raw: Any?): Double = when (raw) {
        null, JSONObject.NULL -> Double.NaN
        is Number -> raw.toDouble()
        is String -> raw.trim().toDoubleOrNull() ?: Double.NaN
        else -> Double.NaN
    }

    internal fun parseSkipRange(raw: Any?, source: String): SkipRange? = when (raw) {
        is JSONArray -> {
            if (raw.length() == 2) {
                SkipRanges.secondsRange(skipNumber(raw.opt(0)), skipNumber(raw.opt(1)), source)
            } else {
                null
            }
        }
        is JSONObject -> {
            SkipRanges.secondsRange(skipNumber(raw.opt("start")), skipNumber(raw.opt("end")), source)
        }
        else -> null
    }
}

/**
 * Extracts explicit opening/ending cues from provider WebVTT chapter files.
 * Generic chapters and unknown formats are ignored rather than guessed.
 */
object ChapterVttParser {
    fun parse(text: String): SkipRanges {
        var intro: SkipRange? = null
        var outro: SkipRange? = null
        val normalized = text.replace("\r\n", "\n").replace('\r', '\n')
        for (block in normalized.split("\n\n")) {
            val lines = block.trim().split('\n')
            for (i in lines.indices) {
                val line = lines[i]
                if (!line.contains("-->") || i + 1 >= lines.size) continue
                val parts = line.split("-->", limit = 2)
                if (parts.size < 2) continue
                val endTokens = parts[1].trim().split(Regex("\\s+"))
                if (endTokens.isEmpty()) continue
                val startSec = parseChapterTime(parts[0].trim())
                val endSec = parseChapterTime(endTokens[0].trim())
                val range = SkipRanges.secondsRange(startSec, endSec, "chapters")
                when (lines[i + 1].trim().lowercase(Locale.US)) {
                    "intro", "opening", "op" -> if (intro == null) intro = range
                    "outro", "ending", "ending credits", "ed", "credits" -> if (outro == null) outro = range
                }
            }
        }
        return SkipRanges(intro = intro, outro = outro)
    }

    internal fun parseChapterTime(raw: String): Double {
        val parts = raw.split(':')
        if (parts.size != 2 && parts.size != 3) return Double.NaN
        var total = 0.0
        for (i in parts.indices) {
            val value = parts[i].trim().toDoubleOrNull() ?: return Double.NaN
            if (value < 0.0 || (i > 0 && value >= 60.0)) return Double.NaN
            total = total * 60.0 + value
        }
        return total
    }
}

/**
 * Keyless AniSkip v2 client (`api.aniskip.com/v2/skip-times`) with strict episode-duration
 * validation (2s tolerance so crowd-sourced timings are never stretched across cuts) and a
 * bounded in-memory cache.
 */
class AniSkipClient(
    private val baseUrl: String = AnimeConfig.DEFAULT_ANISKIP_URL,
    private val http: AnimeHttpClient,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private data class CachedSkip(val ranges: SkipRanges, val untilMs: Long)

    private val lock = Any()
    private val cache = LinkedHashMap<String, CachedSkip>()

    fun clearCache() {
        synchronized(lock) { cache.clear() }
    }

    suspend fun get(malId: Int, episode: Int, audio: String, durationMs: Long): SkipRanges {
        if (malId < 1 || episode < 1 || durationMs <= 0L) return SkipRanges()
        val key = "$malId:$episode:$audio:$durationMs"
        val now = clockMs()
        synchronized(lock) {
            cache[key]?.takeIf { now < it.untilMs }?.let { return it.ranges.forDuration(durationMs) }
        }

        val rootBase = baseUrl.ifBlank { AnimeConfig.DEFAULT_ANISKIP_URL }.trimEnd('/')
        val durationSec = durationMs / 1000.0
        val targetUrl = "$rootBase/$malId/$episode".toHttpUrlOrNull()?.newBuilder()
            ?.addQueryParameter("types[]", "op")
            ?.addQueryParameter("types[]", "ed")
            ?.addQueryParameter("episodeLength", String.format(Locale.US, "%.3f", durationSec))
            ?.build()
            ?.toString()
            ?: return SkipRanges()

        var ranges = SkipRanges()
        var ttlMs = ERROR_TTL_MS

        val body = withTimeoutOrNull(TIMEOUT_MS) {
            runCatching { http.getText(targetUrl, retryTransient = false) }.getOrNull()
        }
        if (!body.isNullOrBlank()) {
            runCatching {
                val root = JSONObject(body)
                ttlMs = MISS_TTL_MS
                if (root.optBoolean("found", false)) {
                    var intro: SkipRange? = null
                    var outro: SkipRange? = null
                    val results = root.optJSONArray("results")
                    if (results != null) {
                        for (i in 0 until results.length()) {
                            val item = results.optJSONObject(i) ?: continue
                            val itemLength = item.optDouble("episodeLength", Double.NaN)
                            if (itemLength.isNaN() || itemLength <= 0.0 || abs(itemLength - durationSec) > 2.0) {
                                continue
                            }
                            val interval = item.optJSONObject("interval") ?: continue
                            val start = interval.optDouble("startTime", Double.NaN)
                            val end = interval.optDouble("endTime", Double.NaN)
                            val parsed = SkipRanges.secondsRange(start, end, "aniskip") ?: continue
                            when (item.optString("skipType")) {
                                "op" -> if (intro == null) intro = parsed
                                "ed" -> if (outro == null) outro = parsed
                            }
                        }
                    }
                    ranges = SkipRanges(intro = intro, outro = outro).forDuration(durationMs)
                    if (ranges.intro != null || ranges.outro != null) {
                        ttlMs = HIT_TTL_MS
                    }
                }
            }
        }

        synchronized(lock) {
            if (cache.size >= MAX_CACHE_ENTRIES) {
                val oldestKey = cache.entries.minByOrNull { it.value.untilMs }?.key
                if (oldestKey != null) cache.remove(oldestKey)
            }
            cache[key] = CachedSkip(ranges, clockMs() + ttlMs)
        }
        return ranges
    }

    companion object {
        private const val TIMEOUT_MS = 3_000L
        private const val ERROR_TTL_MS = 60 * 1000L
        private const val MISS_TTL_MS = 10 * 60 * 1000L
        private const val HIT_TTL_MS = 24 * 60 * 60 * 1000L
        private const val MAX_CACHE_ENTRIES = 128
    }
}
