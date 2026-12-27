package com.personal.mirror.player

import android.util.Log
import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Locale

data class ExternalSubtitleTrack(
    val id: String,
    val label: String,
    val lang: String,
    val playlistUrl: String,
    val isDefault: Boolean = false,
) {
    companion object {
        fun fromSpec(spec: ExternalSubtitleSpec, index: Int): ExternalSubtitleTrack {
            val lang = spec.language.trim()
            val label = TrackLogic.cleanTrackLabel(spec.label.ifBlank { null }, lang)
            return ExternalSubtitleTrack(
                id = "ext_sub_${index}_${lang.ifBlank { "und" }}",
                label = label,
                lang = lang,
                playlistUrl = spec.url,
                isDefault = spec.isDefault,
            )
        }

        fun mergeUnique(
            providerSpecs: List<ExternalSubtitleSpec>,
            masterTracks: List<ExternalSubtitleTrack>,
        ): List<ExternalSubtitleTrack> {
            val seenUrls = HashSet<String>()
            val merged = mutableListOf<ExternalSubtitleTrack>()
            providerSpecs.forEachIndexed { idx, spec ->
                val url = spec.url.trim()
                if (url.isNotEmpty() && seenUrls.add(url)) {
                    merged.add(fromSpec(spec, idx))
                }
            }
            for (track in masterTracks) {
                val url = track.playlistUrl.trim()
                if (url.isNotEmpty() && seenUrls.add(url)) {
                    merged.add(track)
                }
            }
            return merged
        }
    }
}

data class VttCue(
    val startMs: Long,
    val endMs: Long,
    val text: String,
)

object WebVttParser {
    /** One press of the "earlier" and "later" timing buttons, and how far they can go. */
    const val OFFSET_STEP_MS = 200L
    const val MAX_OFFSET_MS = 10_000L

    /**
     * NetMirror's subtitle files run about this far behind the speech, measured across Netflix,
     * Prime and Hotstar titles in several languages. Anime subtitles are on time.
     */
    private const val NETMIRROR_LAG_MS = 800L

    /**
     * Offset for [activeCuesAt] that puts [ott]'s subtitles on the speech. Applied while playing,
     * not to the saved file, so downloads made by older versions are corrected too.
     */
    fun sourceOffsetMs(ott: Ott?): Long = when (ott) {
        Ott.ANIME, Ott.VEGA, null -> 0L
        else -> -NETMIRROR_LAG_MS
    }

    /** "0.4 s earlier", "0.2 s later" or "In sync". */
    fun offsetLabel(offsetMs: Long): String {
        if (offsetMs == 0L) return "In sync"
        val seconds = String.format(Locale.getDefault(), "%.1f", kotlin.math.abs(offsetMs) / 1000.0)
        return if (offsetMs < 0L) "$seconds s earlier" else "$seconds s later"
    }

    private val attrRe = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
    private val cueTimingRe = Regex(
        """^\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3})\s*-->\s*(?:(\d{1,2}):)?(\d{2}):(\d{2})[.,](\d{3}).*$""",
    )
    private val assTimingRe = Regex("""^([0-9]+):([0-9]{1,2}):([0-9]{1,2})(?:[.,]([0-9]*))?$""")
    private val assOverrideTagRe = Regex("""\{[^}]*\}""")

    /** Extracts `#EXT-X-MEDIA:TYPE=SUBTITLES,...` entries from an HLS master playlist. */
    fun parseSubtitleTracksFromMaster(masterM3u8: String, masterUrl: String): List<ExternalSubtitleTrack> {
        val base = masterUrl.toHttpUrlOrNull()
        val tracks = mutableListOf<ExternalSubtitleTrack>()
        var idx = 0
        for (rawLine in masterM3u8.lineSequence()) {
            val line = rawLine.trim()
            if (!line.startsWith("#EXT-X-MEDIA:") || !line.contains("TYPE=SUBTITLES")) continue
            val attrs = mutableMapOf<String, String>()
            for (m in attrRe.findAll(line.removePrefix("#EXT-X-MEDIA:"))) {
                val key = m.groupValues[1]
                val value = if (m.groupValues[3].isNotEmpty() || m.groupValues[2].startsWith("\"")) {
                    m.groupValues[3]
                } else {
                    m.groupValues[4]
                }
                attrs[key] = value
            }
            val rawUri = attrs["URI"]?.trim().orEmpty()
            if (rawUri.isEmpty()) continue
            val resolvedUri = resolveUrl(base?.toString() ?: masterUrl, rawUri)
            val lang = attrs["LANGUAGE"].orEmpty()
            val name = TrackLogic.cleanTrackLabel(attrs["NAME"], lang)
            val isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true)
            tracks.add(
                ExternalSubtitleTrack(
                    id = "sub_${idx++}_$lang",
                    label = name,
                    lang = lang,
                    playlistUrl = resolvedUri,
                    isDefault = isDefault,
                ),
            )
        }
        return tracks
    }

    /** Resolves `.vtt`/`.srt` segment URLs from a subtitle media `.m3u8` playlist. */
    fun parseSegmentUrlsFromSubtitlePlaylist(playlistBody: String, playlistUrl: String): List<String> {
        val trimmed = playlistBody.trim()
        if (trimmed.startsWith("WEBVTT", ignoreCase = true) || cueTimingRe.containsMatchIn(trimmed)) {
            // Direct VTT/SRT file rather than an m3u8 playlist
            return listOf(playlistUrl)
        }
        return playlistBody.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() && !it.startsWith("#") }
            .map { resolveUrl(playlistUrl, it) }
            .toList()
    }

    /** Parses WebVTT, SRT, or ASS/SSA subtitle text into time-sorted cues. */
    fun parseSubtitles(rawText: String): List<VttCue> {
        val cleaned = rawText.removePrefix("\uFEFF").trimStart()
        if (isAssDocument(cleaned)) {
            val assCues = parseAss(cleaned)
            if (assCues.isNotEmpty()) return assCues
        }
        return parseVtt(rawText)
    }

    /** Parses ASS/SSA `Dialogue:` events into plain-text [VttCue]s. */
    fun parseAss(rawText: String): List<VttCue> {
        val normalized = rawText
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')
        val cues = mutableListOf<VttCue>()
        // Standard ASS Dialogue format: Layer,Start,End,Style,Name,MarginL,MarginR,MarginV,Effect,Text
        var startIdx = 1
        var endIdx = 2
        var textIdx = 9
        var inEvents = false

        for (rawLine in normalized.lineSequence()) {
            val line = rawLine.trim()
            if (line.startsWith('[') && line.endsWith(']')) {
                inEvents = line.equals("[Events]", ignoreCase = true)
                continue
            }
            if (inEvents && line.startsWith("Format:", ignoreCase = true)) {
                val fields = line.substringAfter(':')
                    .split(',')
                    .map { it.trim().lowercase(Locale.US) }
                fields.indexOf("start").takeIf { it >= 0 }?.let { startIdx = it }
                fields.indexOf("end").takeIf { it >= 0 }?.let { endIdx = it }
                fields.indexOf("text").takeIf { it >= 0 }?.let { textIdx = it }
                continue
            }
            if (!line.startsWith("Dialogue:", ignoreCase = true)) continue
            val payload = line.substringAfter(':').trimStart()
            val requiredCount = maxOf(startIdx, endIdx, textIdx) + 1
            val parts = payload.split(',', limit = requiredCount)
            if (parts.size < requiredCount) continue
            val startMs = parseAssTimestamp(parts[startIdx].trim()) ?: continue
            val endMs = parseAssTimestamp(parts[endIdx].trim()) ?: continue
            if (endMs <= startMs) continue
            val text = assOverrideTagRe.replace(parts[textIdx], "")
                .replace("\\N", "\n")
                .replace("\\n", "\n")
                .replace("\\h", " ")
                .lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("\n")
            if (text.isNotEmpty()) {
                cues.add(VttCue(startMs = startMs, endMs = endMs, text = text))
            }
        }
        cues.sortBy { it.startMs }
        return cues
    }

    private fun isAssDocument(trimmedNoBom: String): Boolean {
        if (trimmedNoBom.startsWith("[Script Info]", ignoreCase = true)) return true
        if (trimmedNoBom.startsWith("[Events]", ignoreCase = true)) return true
        if (trimmedNoBom.startsWith("Dialogue:", ignoreCase = true)) return true
        return trimmedNoBom.contains("\nDialogue:", ignoreCase = true) ||
            trimmedNoBom.contains("\rDialogue:", ignoreCase = true)
    }

    internal fun isDirectSubtitleDocument(rawText: String): Boolean {
        val trimmed = rawText.removePrefix("\uFEFF").trimStart()
        if (trimmed.isEmpty()) return false
        if (trimmed.startsWith("WEBVTT", ignoreCase = true)) return true
        if (isAssDocument(trimmed)) return true
        return cueTimingRe.containsMatchIn(trimmed)
    }

    private fun parseAssTimestamp(raw: String): Long? {
        val m = assTimingRe.matchEntire(raw.trim()) ?: return null
        val h = m.groupValues[1].toLongOrNull() ?: return null
        val min = m.groupValues[2].toLongOrNull() ?: return null
        val sec = m.groupValues[3].toLongOrNull() ?: return null
        if (min >= 60L || sec >= 60L) return null
        val frac = m.groupValues[4]
        val ms = when (frac.length) {
            0 -> 0L
            1 -> (frac.toLongOrNull() ?: return null) * 100L
            2 -> (frac.toLongOrNull() ?: return null) * 10L
            else -> frac.substring(0, 3).toLongOrNull() ?: return null
        }
        return ((h * 3600L) + (min * 60L) + sec) * 1000L + ms
    }

    /** Parses WebVTT or SRT text into time-sorted cues. */
    fun parseVtt(rawText: String): List<VttCue> {
        val normalized = rawText
            .removePrefix("\uFEFF")
            .replace("\r\n", "\n")
            .replace('\r', '\n')

        val lines = normalized.split('\n')
        val cues = mutableListOf<VttCue>()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trim()
            val match = cueTimingRe.matchEntire(line)
            if (match == null) {
                i++
                continue
            }
            val startMs = toMillis(
                match.groupValues[1],
                match.groupValues[2],
                match.groupValues[3],
                match.groupValues[4],
            )
            val endMs = toMillis(
                match.groupValues[5],
                match.groupValues[6],
                match.groupValues[7],
                match.groupValues[8],
            )
            i++
            val textLines = mutableListOf<String>()
            while (i < lines.size && lines[i].isNotBlank()) {
                textLines.add(lines[i].trim())
                i++
            }
            val text = textLines.joinToString("\n").trim()
            if (text.isNotEmpty() && endMs > startMs) {
                cues.add(VttCue(startMs = startMs, endMs = endMs, text = text))
            }
        }
        cues.sortBy { it.startMs }
        return cues
    }

    /** Returns all cues active at [positionMs] (with optional [offsetMs] shift). */
    fun activeCuesAt(cues: List<VttCue>, positionMs: Long, offsetMs: Long = 0L): List<String> {
        if (cues.isEmpty()) return emptyList()
        val t = positionMs - offsetMs
        if (t < 0L) return emptyList()

        // Binary search for the last cue whose startMs <= t, then scan a short window backwards.
        var lo = 0
        var hi = cues.lastIndex
        var idx = -1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            if (cues[mid].startMs <= t) {
                idx = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }
        if (idx < 0) return emptyList()

        val result = ArrayList<String>(2)
        // Scan backwards up to 8 cues to capture overlapping multi-speaker cues.
        val floor = (idx - 8).coerceAtLeast(0)
        for (j in floor..idx) {
            val c = cues[j]
            if (t >= c.startMs && t <= c.endMs) {
                result.add(c.text)
            }
        }
        return result
    }

    /** Resolves relative URLs while safely encoding brackets like `[CC]` in Prime subtitle paths. */
    fun resolveUrl(baseUrl: String, relative: String): String {
        val safeRel = relative.trim().replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
        if (safeRel.startsWith("http://") || safeRel.startsWith("https://")) return safeRel
        val safeBase = baseUrl.trim().replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
        val parsedBase = safeBase.toHttpUrlOrNull()
        return parsedBase?.resolve(safeRel)?.toString() ?: safeRel
    }

    private fun toMillis(h: String, m: String, s: String, ms: String): Long {
        val hours = h.toLongOrNull() ?: 0L
        val mins = m.toLongOrNull() ?: 0L
        val secs = s.toLongOrNull() ?: 0L
        val millis = ms.toLongOrNull() ?: 0L
        return ((hours * 3600L) + (mins * 60L) + secs) * 1000L + millis
    }
}

class SubtitleFetcher(private val http: OkHttpClient) {
    suspend fun fetchTracksFromMaster(
        masterUrl: String,
        referer: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap(),
    ): List<ExternalSubtitleTrack> = withContext(Dispatchers.IO) {
        val body = fetchText(masterUrl, referer, userAgent, headers) ?: return@withContext emptyList()
        WebVttParser.parseSubtitleTracksFromMaster(body, masterUrl)
    }

    suspend fun fetchCues(
        track: ExternalSubtitleTrack,
        referer: String,
        userAgent: String,
        batchSize: Int = 3,
        batchDelayMs: Long = 35L,
        headers: Map<String, String> = emptyMap(),
        onPartialCues: ((List<VttCue>) -> Unit)? = null,
    ): List<VttCue> = withContext(Dispatchers.IO) {
        val playlistOrigin = originKey(track.playlistUrl)
        val playlistBody = fetchText(track.playlistUrl, referer, userAgent, headers, playlistOrigin)
        if (playlistBody == null) {
            Log.w("MirrorSub", "Playlist fetch failed: ${track.playlistUrl}")
            return@withContext emptyList()
        }
        if (WebVttParser.isDirectSubtitleDocument(playlistBody)) {
            val parsed = WebVttParser.parseSubtitles(playlistBody)
            Log.i("MirrorSub", "Parsed direct subtitles: ${parsed.size} cues from ${track.playlistUrl}")
            onPartialCues?.invoke(parsed)
            return@withContext parsed
        }
        val segments = WebVttParser.parseSegmentUrlsFromSubtitlePlaylist(playlistBody, track.playlistUrl)
        if (segments.isEmpty()) {
            Log.w("MirrorSub", "No segments in subtitle playlist: ${track.playlistUrl}")
            return@withContext emptyList()
        }
        val allCues = mutableListOf<VttCue>()
        val effectiveBatch = batchSize.coerceIn(1, 4)
        // Fetch subtitle segments in small, paced concurrent batches so subtitles load progressively
        // without saturating the CDN or starving HLS video/audio segment fetches.
        segments.chunked(effectiveBatch).forEachIndexed { batchIdx, batch ->
            val batchResults = coroutineScope {
                batch.map { segUrl ->
                    async { fetchText(segUrl, referer, userAgent, headers, playlistOrigin) }
                }.awaitAll()
            }
            var added = false
            for (vttText in batchResults) {
                if (vttText != null) {
                    val parsed = WebVttParser.parseSubtitles(vttText)
                    if (parsed.isNotEmpty()) {
                        allCues.addAll(parsed)
                        added = true
                    }
                }
            }
            if (added && onPartialCues != null && (batchIdx == 0 || batchIdx % 4 == 0)) {
                val snapshot = allCues.sortedBy { it.startMs }
                onPartialCues(snapshot)
            }
            if (batchDelayMs > 0L && batchIdx >= 1) {
                delay(batchDelayMs)
            }
        }
        allCues.sortBy { it.startMs }
        Log.i("MirrorSub", "Loaded ${allCues.size} cues across ${segments.size} segment(s) for ${track.label}")
        allCues
    }

    private fun fetchText(
        url: String,
        referer: String,
        userAgent: String,
        headers: Map<String, String> = emptyMap(),
        allowedAuthOrigin: String? = originKey(url),
    ): String? {
        return runCatching {
            val safeUrl = url.replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
            val targetOrigin = originKey(safeUrl) ?: return@runCatching null
            val allowCredentials = allowedAuthOrigin != null && targetOrigin == allowedAuthOrigin
            val reqBuilder = Request.Builder()
                .url(safeUrl)
                .header("User-Agent", userAgent)
            var hasReferer = false
            for ((k, v) in headers) {
                if (k.isBlank() || v.isBlank()) continue
                val lower = k.trim().lowercase(Locale.US)
                if (!allowCredentials && lower in credentialHeaders) continue
                if (lower == "referer") hasReferer = true
                reqBuilder.header(k, v)
            }
            if (!hasReferer && referer.isNotBlank()) {
                reqBuilder.header("Referer", referer)
            }
            http.newCall(reqBuilder.build()).execute().use { resp ->
                if (!resp.isSuccessful) {
                    Log.w("MirrorSub", "Subtitle HTTP ${resp.code}")
                    null
                } else {
                    resp.body?.string()
                }
            }
        }.onFailure {
            Log.w("MirrorSub", "Subtitle request failed: ${it.javaClass.simpleName}")
        }.getOrNull()
    }

    companion object {
        private val credentialHeaders = setOf("authorization", "cookie", "proxy-authorization")

        internal fun originKey(rawUrl: String?): String? {
            val parsed = rawUrl?.trim()?.toHttpUrlOrNull() ?: return null
            if (parsed.scheme != "http" && parsed.scheme != "https") return null
            if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
            return "${parsed.scheme}://${parsed.host.lowercase(Locale.US)}:${parsed.port}"
        }
    }
}
