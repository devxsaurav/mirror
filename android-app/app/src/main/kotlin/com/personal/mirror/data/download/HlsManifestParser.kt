package com.personal.mirror.data.download

import com.personal.mirror.player.ExternalSubtitleTrack
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.player.WebVttParser
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil

data class HlsVideoVariant(
    val url: String,
    val bandwidth: Long,
    val width: Int,
    val height: Int,
    val audioGroupId: String,
    val codecs: String,
) {
    val label: String
        get() = when {
            height >= 2160 -> "4K"
            height > 0 -> "${height}p"
            bandwidth > 0 -> "${(bandwidth / 1000L)} kbps"
            else -> "Default"
        }
}

data class HlsAudioTrack(
    val groupId: String,
    val lang: String,
    val label: String,
    val url: String,
    val isDefault: Boolean,
    val autoselect: Boolean,
)

data class HlsMasterInfo(
    val isDirectMediaPlaylist: Boolean,
    val variants: List<HlsVideoVariant>,
    val audioTracks: List<HlsAudioTrack>,
    val subtitleTracks: List<ExternalSubtitleTrack>,
)

data class HlsSegment(
    val index: Int,
    val url: String,
    val durationSec: Double,
    val mediaSequence: Long,
    val keyMethod: String = "NONE",
    val keyUri: String = "",
    val keyIvHex: String = "",
    val discontinuityBefore: Boolean = false,
)

data class HlsMediaPlaylist(
    val mediaSequenceStart: Long,
    val targetDurationSec: Int,
    val initMapUrl: String?,
    val segments: List<HlsSegment>,
    val totalDurationSec: Double,
)

object HlsManifestParser {
    private val attrRe = Regex("""([A-Z0-9-]+)=("([^"]*)"|([^,]*))""")
    private val resRe = Regex("""(\d+)x(\d+)""")
    private val extInfRe = Regex("""^#EXTINF:\s*([0-9]+(?:\.[0-9]+)?)""")
    private val unsafeFilenameRe = Regex("""[\\/:*?"<>|\p{Cntrl}]+""")
    private val multiSpaceRe = Regex("""\s+""")

    fun parseMaster(body: String, masterUrl: String): HlsMasterInfo {
        val lines = body.lineSequence().map { it.trim() }.toList()
        val hasStreamInf = lines.any { it.startsWith("#EXT-X-STREAM-INF:") }
        val hasExtInf = lines.any { it.startsWith("#EXTINF:") }

        if (!hasStreamInf && hasExtInf) {
            // Upstream returned a single-variant media playlist directly.
            return HlsMasterInfo(
                isDirectMediaPlaylist = true,
                variants = listOf(
                    HlsVideoVariant(
                        url = masterUrl,
                        bandwidth = 0L,
                        width = 0,
                        height = 0,
                        audioGroupId = "",
                        codecs = "",
                    ),
                ),
                audioTracks = emptyList(),
                subtitleTracks = emptyList(),
            )
        }

        val audioTracks = mutableListOf<HlsAudioTrack>()
        val variants = mutableListOf<HlsVideoVariant>()

        var i = 0
        while (i < lines.size) {
            val line = lines[i]
            when {
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MEDIA:"))
                    if (attrs["TYPE"].equals("AUDIO", ignoreCase = true)) {
                        val rawUri = attrs["URI"].orEmpty().trim()
                        if (rawUri.isNotEmpty()) {
                            val lang = attrs["LANGUAGE"].orEmpty()
                            audioTracks.add(
                                HlsAudioTrack(
                                    groupId = attrs["GROUP-ID"].orEmpty(),
                                    lang = lang,
                                    label = TrackLogic.cleanTrackLabel(attrs["NAME"], lang),
                                    url = WebVttParser.resolveUrl(masterUrl, rawUri),
                                    isDefault = attrs["DEFAULT"].equals("YES", ignoreCase = true),
                                    autoselect = attrs["AUTOSELECT"].equals("YES", ignoreCase = true),
                                ),
                            )
                        }
                    }
                }

                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-STREAM-INF:"))
                    var nextIdx = i + 1
                    while (nextIdx < lines.size && (lines[nextIdx].isEmpty() || lines[nextIdx].startsWith("#"))) {
                        nextIdx++
                    }
                    if (nextIdx < lines.size) {
                        val uri = WebVttParser.resolveUrl(masterUrl, lines[nextIdx])
                        val bw = attrs["AVERAGE-BANDWIDTH"]?.toLongOrNull()
                            ?: attrs["BANDWIDTH"]?.toLongOrNull()
                            ?: 0L
                        val resMatch = attrs["RESOLUTION"]?.let { resRe.find(it) }
                        val width = resMatch?.groupValues?.get(1)?.toIntOrNull() ?: 0
                        val height = resMatch?.groupValues?.get(2)?.toIntOrNull() ?: 0
                        variants.add(
                            HlsVideoVariant(
                                url = uri,
                                bandwidth = bw,
                                width = width,
                                height = height,
                                audioGroupId = attrs["AUDIO"].orEmpty(),
                                codecs = attrs["CODECS"].orEmpty(),
                            ),
                        )
                        i = nextIdx
                    }
                }
            }
            i++
        }

        // Deduplicate by height keeping highest bitrate per tier, sorted high -> low.
        val dedupedVariants = variants
            .groupBy { if (it.height > 0) it.height else it.bandwidth.toInt() }
            .values
            .map { group -> group.maxBy { it.bandwidth } }
            .sortedWith(compareByDescending<HlsVideoVariant> { it.height }.thenByDescending { it.bandwidth })

        val subtitleTracks = WebVttParser.parseSubtitleTracksFromMaster(body, masterUrl)

        return HlsMasterInfo(
            isDirectMediaPlaylist = false,
            variants = dedupedVariants,
            audioTracks = audioTracks,
            subtitleTracks = subtitleTracks,
        )
    }

    fun parseMediaPlaylist(body: String, playlistUrl: String): HlsMediaPlaylist {
        var mediaSeqStart = 0L
        var targetDuration = 6
        var initMapUrl: String? = null
        var curKeyMethod = "NONE"
        var curKeyUri = ""
        var curKeyIv = ""
        var pendingDuration = 0.0
        var pendingDiscontinuity = false

        val segments = mutableListOf<HlsSegment>()
        var totalDuration = 0.0

        for (rawLine in body.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSeqStart = line.removePrefix("#EXT-X-MEDIA-SEQUENCE:").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-TARGETDURATION:") -> {
                    targetDuration = line.removePrefix("#EXT-X-TARGETDURATION:").trim().toDoubleOrNull()
                        ?.let { ceil(it).toInt() }
                        ?.coerceAtLeast(1) ?: 6
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-MAP:"))
                    val uri = attrs["URI"].orEmpty().trim()
                    if (uri.isNotEmpty() && initMapUrl == null) {
                        initMapUrl = WebVttParser.resolveUrl(playlistUrl, uri)
                    }
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.removePrefix("#EXT-X-KEY:"))
                    curKeyMethod = attrs["METHOD"].orEmpty().uppercase(Locale.US).ifEmpty { "NONE" }
                    val uri = attrs["URI"].orEmpty().trim()
                    curKeyUri = if (uri.isNotEmpty()) WebVttParser.resolveUrl(playlistUrl, uri) else ""
                    curKeyIv = attrs["IV"].orEmpty().trim()
                }
                line.startsWith("#EXT-X-DISCONTINUITY") -> {
                    pendingDiscontinuity = true
                }
                line.startsWith("#EXTINF:") -> {
                    val match = extInfRe.find(line)
                    pendingDuration = match?.groupValues?.get(1)?.toDoubleOrNull() ?: 4.0
                }
                !line.startsWith("#") -> {
                    val segIdx = segments.size
                    val dur = if (pendingDuration > 0.0) pendingDuration else 4.0
                    segments.add(
                        HlsSegment(
                            index = segIdx,
                            url = WebVttParser.resolveUrl(playlistUrl, line),
                            durationSec = dur,
                            mediaSequence = mediaSeqStart + segIdx,
                            keyMethod = curKeyMethod,
                            keyUri = curKeyUri,
                            keyIvHex = curKeyIv,
                            discontinuityBefore = pendingDiscontinuity,
                        ),
                    )
                    totalDuration += dur
                    pendingDuration = 0.0
                    pendingDiscontinuity = false
                }
            }
        }

        return HlsMediaPlaylist(
            mediaSequenceStart = mediaSeqStart,
            targetDurationSec = targetDuration,
            initMapUrl = initMapUrl,
            segments = segments,
            totalDurationSec = totalDuration,
        )
    }

    /**
     * Picks the best video variant for [preferredHeight]:
     * - `<= 0` or `>= 9999`: highest available resolution/bitrate
     * - Otherwise: highest variant `<= preferredHeight`, or closest available if all exceed it.
     */
    fun selectVariant(variants: List<HlsVideoVariant>, preferredHeight: Int): HlsVideoVariant? {
        if (variants.isEmpty()) return null
        if (preferredHeight <= 0 || preferredHeight >= 9999) {
            return variants.maxWithOrNull(compareBy<HlsVideoVariant> { it.height }.thenBy { it.bandwidth })
        }
        val withHeights = variants.filter { it.height > 0 }
        if (withHeights.isEmpty()) return variants.first()
        val exact = withHeights.firstOrNull { it.height == preferredHeight }
        if (exact != null) return exact
        val belowOrEqual = withHeights.filter { it.height <= preferredHeight }.maxByOrNull { it.height }
        if (belowOrEqual != null) return belowOrEqual
        return withHeights.minByOrNull { abs(it.height - preferredHeight) }
    }

    /**
     * Picks the best audio rendition matching [audioGroupId] and [preferredAudio].
     */
    fun selectAudio(
        audioTracks: List<HlsAudioTrack>,
        audioGroupId: String,
        preferredAudio: String?,
    ): HlsAudioTrack? = selectAllAudio(audioTracks, audioGroupId, preferredAudio).firstOrNull()

    /**
     * Returns ALL audio renditions belonging to [audioGroupId] (or all tracks if none match),
     * deduplicated by URL and ordered with the preferred/default track first (`isDefault = true`).
     */
    fun selectAllAudio(
        audioTracks: List<HlsAudioTrack>,
        audioGroupId: String,
        preferredAudio: String?,
    ): List<HlsAudioTrack> {
        if (audioTracks.isEmpty()) return emptyList()
        val groupCandidates = if (audioGroupId.isNotEmpty()) {
            audioTracks.filter { it.groupId == audioGroupId }.ifEmpty { audioTracks }
        } else {
            audioTracks
        }
        val deduped = groupCandidates.distinctBy { it.url }.toMutableList()
        if (deduped.isEmpty()) return emptyList()

        val defaultIdx = if (!preferredAudio.isNullOrBlank()) {
            deduped.indexOfFirst { TrackLogic.matchesLanguage(it.lang, it.label, preferredAudio) }
                .takeIf { it >= 0 }
        } else {
            null
        } ?: deduped.indexOfFirst { it.isDefault }.takeIf { it >= 0 }
            ?: deduped.indexOfFirst { TrackLogic.matchesLanguage(it.lang, it.label, "en") }.takeIf { it >= 0 }
            ?: 0

        if (defaultIdx > 0) {
            val preferred = deduped.removeAt(defaultIdx)
            deduped.add(0, preferred)
        }
        return deduped.mapIndexed { idx, track ->
            track.copy(isDefault = idx == 0, autoselect = true)
        }
    }

    /**
     * Keeps the languages in [langs]; an empty list keeps all of them. An episode with none of the
     * chosen languages keeps its default track, so a download is never silent.
     */
    fun keepLanguages(tracks: List<HlsAudioTrack>, langs: List<String>): List<HlsAudioTrack> {
        if (langs.isEmpty() || tracks.isEmpty()) return tracks
        val kept = tracks.filter { t ->
            langs.any { it.equals(t.label, ignoreCase = true) || TrackLogic.matchesLanguage(t.lang, t.label, it) }
        }.ifEmpty { listOf(tracks.firstOrNull { it.isDefault } ?: tracks.first()) }
        return if (kept.any { it.isDefault }) kept else listOf(kept.first().copy(isDefault = true)) + kept.drop(1)
    }

    /** Estimates total download size in bytes from HLS bandwidth + duration. */
    fun estimateSizeBytes(
        videoBandwidthBps: Long,
        durationSec: Double,
        hasSeparateAudio: Boolean,
        assumedAudioBps: Long = 128_000L,
    ): Long = estimateSizeBytes(
        videoBandwidthBps = videoBandwidthBps,
        durationSec = durationSec,
        audioTrackCount = if (hasSeparateAudio) 1 else 0,
        assumedAudioBps = assumedAudioBps,
    )

    /** Estimates total download size in bytes from HLS video bandwidth + N audio tracks + duration. */
    fun estimateSizeBytes(
        videoBandwidthBps: Long,
        durationSec: Double,
        audioTrackCount: Int,
        assumedAudioBps: Long = 128_000L,
    ): Long {
        if (durationSec <= 0.0) return 0L
        val effectiveVideoBps = if (videoBandwidthBps > 0L) videoBandwidthBps else 1_800_000L
        val totalBps = effectiveVideoBps + (audioTrackCount.coerceAtLeast(0).toLong() * assumedAudioBps)
        // HLS BANDWIDTH header is peak bitrate; average VOD bitrate is typically ~78% of peak.
        return ((totalBps * 0.78 / 8.0) * durationSec).toLong().coerceAtLeast(0L)
    }

    /**
     * Rewrites a media playlist so every segment points to its decrypted local filename.
     */
    fun rewriteLocalMediaPlaylist(
        playlist: HlsMediaPlaylist,
        localSegmentNames: List<String>,
        localInitMapName: String? = null,
    ): String {
        val sb = StringBuilder(playlist.segments.size * 48 + 128)
        sb.appendLine("#EXTM3U")
        sb.appendLine("#EXT-X-VERSION:4")
        sb.appendLine("#EXT-X-TARGETDURATION:${playlist.targetDurationSec.coerceAtLeast(1)}")
        sb.appendLine("#EXT-X-MEDIA-SEQUENCE:${playlist.mediaSequenceStart}")
        sb.appendLine("#EXT-X-PLAYLIST-TYPE:VOD")
        if (!localInitMapName.isNullOrBlank()) {
            sb.appendLine("#EXT-X-MAP:URI=\"$localInitMapName\"")
        }
        for (i in playlist.segments.indices) {
            val seg = playlist.segments[i]
            val localName = localSegmentNames.getOrNull(i) ?: continue
            if (seg.discontinuityBefore) {
                sb.appendLine("#EXT-X-DISCONTINUITY")
            }
            sb.appendLine(String.format(Locale.US, "#EXTINF:%.3f,", seg.durationSec))
            sb.appendLine(localName)
        }
        sb.appendLine("#EXT-X-ENDLIST")
        return sb.toString()
    }

    /**
     * Rewrites a self-contained local master playlist referencing `video.m3u8` and optional `audio.m3u8`.
     */
    fun rewriteLocalMasterPlaylist(
        variant: HlsVideoVariant,
        videoPlaylistName: String,
        audioTrack: HlsAudioTrack?,
        audioPlaylistName: String?,
    ): String {
        val pairs = if (audioTrack != null && !audioPlaylistName.isNullOrBlank()) {
            listOf(audioTrack to audioPlaylistName)
        } else {
            emptyList()
        }
        return rewriteLocalMasterPlaylist(
            variant = variant,
            videoPlaylistName = videoPlaylistName,
            audioEntries = pairs,
        )
    }

    /**
     * Rewrites a self-contained local master playlist referencing `video.m3u8` and ALL local audio playlists.
     */
    fun rewriteLocalMasterPlaylist(
        variant: HlsVideoVariant,
        videoPlaylistName: String,
        audioEntries: List<Pair<HlsAudioTrack, String>>,
    ): String {
        val sb = StringBuilder(256 + audioEntries.size * 128)
        sb.appendLine("#EXTM3U")
        sb.appendLine("#EXT-X-VERSION:4")
        val hasAudio = audioEntries.isNotEmpty()
        val defaultIdx = audioEntries.indexOfFirst { it.first.isDefault }.takeIf { it >= 0 } ?: 0
        val seenNames = HashSet<String>()
        audioEntries.forEachIndexed { idx, (audioTrack, audioPlaylistName) ->
            val baseName = audioTrack.label.replace("\"", "'").ifEmpty { "Audio ${idx + 1}" }
            var safeName = baseName
            var suffix = 2
            while (!seenNames.add(safeName)) {
                safeName = "$baseName ($suffix)"
                suffix++
            }
            val safeLang = audioTrack.lang.replace("\"", "").ifEmpty { "und" }
            val isDefault = idx == defaultIdx
            sb.appendLine(
                "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"audio\",NAME=\"$safeName\",LANGUAGE=\"$safeLang\",DEFAULT=${if (isDefault) "YES" else "NO"},AUTOSELECT=YES,URI=\"$audioPlaylistName\"",
            )
        }
        val streamInf = buildList {
            add("BANDWIDTH=${variant.bandwidth.coerceAtLeast(500_000L)}")
            if (variant.width > 0 && variant.height > 0) {
                add("RESOLUTION=${variant.width}x${variant.height}")
            }
            if (variant.codecs.isNotBlank()) {
                add("CODECS=\"${variant.codecs}\"")
            }
            if (hasAudio) {
                add("AUDIO=\"audio\"")
            }
        }
        sb.appendLine("#EXT-X-STREAM-INF:${streamInf.joinToString(",")}")
        sb.appendLine(videoPlaylistName)
        return sb.toString()
    }

    /** Converts WebVTT cues to standard SubRip (.srt) text for external players (VLC, MX Player, Kodi). */
    fun convertVttToSrt(rawVtt: String): String {
        val cues = WebVttParser.parseVtt(rawVtt)
        if (cues.isEmpty()) return ""
        val sb = StringBuilder(cues.size * 64)
        cues.forEachIndexed { idx, cue ->
            sb.appendLine(idx + 1)
            sb.append(formatSrtTimestamp(cue.startMs))
            sb.append(" --> ")
            sb.appendLine(formatSrtTimestamp(cue.endMs))
            sb.appendLine(cue.text)
            sb.appendLine()
        }
        return sb.toString()
    }

    private fun formatSrtTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val hours = clamped / 3_600_000L
        val mins = (clamped % 3_600_000L) / 60_000L
        val secs = (clamped % 60_000L) / 1_000L
        val millis = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d,%03d", hours, mins, secs, millis)
    }

    fun sanitizeFileName(raw: String, maxLen: Int = 80): String {
        val cleaned = unsafeFilenameRe.replace(raw.trim(), " ")
            .let { multiSpaceRe.replace(it, " ") }
            .trim()
            .trim('.')
        return cleaned.take(maxLen).trim().ifEmpty { "Mirror_Video" }
    }

    /** Builds a clean public filename like `S01E01 - Pilot.mp4`, `S01E01 - Pilot [DUB] (720p).mp4`, or `Inception (720p).mp4`. */
    fun buildPublicMediaBaseName(
        title: String,
        isSeries: Boolean,
        seasonNum: Int,
        episodeNum: Int,
        episodeTitle: String,
        qualityHeight: Int,
        audioTag: String = "",
    ): String {
        val aTag = sanitizeFileName(audioTag, maxLen = 12)
            .takeIf { audioTag.isNotBlank() && it != "Mirror_Video" }
            ?.let { " [$it]" }
            .orEmpty()
        val qTag = if (qualityHeight > 0) " (${if (qualityHeight >= 2160) "4K" else "${qualityHeight}p"})" else ""
        return if (isSeries) {
            val s = seasonNum.coerceAtLeast(1)
            val e = episodeNum.coerceAtLeast(1)
            val code = String.format(Locale.US, "S%02dE%02d", s, e)
            val epPart = sanitizeFileName(episodeTitle, maxLen = 50)
            if (epPart.isNotEmpty() && epPart != "Mirror_Video" && !epPart.equals("Episode $e", ignoreCase = true)) {
                sanitizeFileName("$code - $epPart$aTag$qTag", maxLen = 96)
            } else {
                sanitizeFileName("${sanitizeFileName(title, 45)} $code$aTag$qTag", maxLen = 96)
            }
        } else {
            sanitizeFileName("${sanitizeFileName(title, 70)}$aTag$qTag", maxLen = 96)
        }
    }

    /** Relative directory under Android's public Movies folder: `Movies/Mirror` or `Movies/Mirror/<Series>`. */
    fun buildPublicRelativeDir(title: String, isSeries: Boolean): String {
        return if (isSeries) {
            "Movies/Mirror/${sanitizeFileName(title, maxLen = 55)}"
        } else {
            "Movies/Mirror"
        }
    }

    private fun parseAttributes(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        for (m in attrRe.findAll(raw)) {
            val key = m.groupValues[1]
            val value = if (m.groupValues[3].isNotEmpty() || m.groupValues[2].startsWith("\"")) {
                m.groupValues[3]
            } else {
                m.groupValues[4]
            }
            map[key] = value
        }
        return map
    }
}
