package com.personal.mirror.player

import java.util.Locale

enum class SubtitleSize(val code: String, val label: String, val fontSp: Float) {
    SMALL("s", "Small", 15f),
    MEDIUM("m", "Medium", 18.5f),
    LARGE("l", "Large", 22.5f);

    companion object {
        fun fromCode(code: String?): SubtitleSize =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: MEDIUM
    }
}

enum class SubtitleStyle(val code: String, val label: String) {
    SHADOW("shadow", "Shadow"),
    PILL("pill", "Pill"),
    BOX("box", "Box");

    companion object {
        fun fromCode(code: String?): SubtitleStyle =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SHADOW
    }
}

enum class SubtitlePosition(val code: String, val label: String) {
    BOTTOM("bottom", "Bottom"),
    LOWER("lower", "Raised"),
    CENTER("center", "Center"),
    TOP("top", "Top");

    companion object {
        fun fromCode(code: String?): SubtitlePosition =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: BOTTOM
    }
}

enum class SubtitleWeight(val code: String, val label: String, val value: Int) {
    LIGHT("light", "Light", 300),
    REGULAR("regular", "Regular", 400),
    MEDIUM("medium", "Medium", 500),
    BOLD("bold", "Bold", 700);

    companion object {
        fun fromCode(code: String?): SubtitleWeight =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: MEDIUM
    }
}

enum class SubtitleColor(val code: String, val label: String, val argb: Long) {
    WHITE("white", "White", 0xFFFFFFFFL),
    YELLOW("yellow", "Yellow", 0xFFFFEB3BL),
    CYAN("cyan", "Cyan", 0xFF00E5FFL),
    GREEN("green", "Green", 0xFF69F0AEL);

    companion object {
        fun fromCode(code: String?): SubtitleColor =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: WHITE
    }
}

enum class SubtitleFont(val code: String, val label: String) {
    SANS("sans", "Sans"),
    SERIF("serif", "Serif"),
    MONO("mono", "Mono");

    companion object {
        fun fromCode(code: String?): SubtitleFont =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: SANS
    }
}

enum class SkipMode(val code: String, val label: String) {
    MANUAL("manual", "Button"),
    AUTO("auto", "Auto-skip"),
    OFF("off", "Off");

    companion object {
        fun fromCode(code: String?): SkipMode =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: MANUAL
    }
}

data class TrackPrefs(
    val audioLang: String = "",
    val subtitleLang: String = "en",
    val maxHeight: Int = 0, // 0 = Auto, 9999 = Best, otherwise target tier height (e.g. 480, 720, 1080)
    val playbackSpeed: Float = 1.0f,
    val autoNext: Boolean = true,
    val subtitleSize: SubtitleSize = SubtitleSize.MEDIUM,
    val subtitleStyle: SubtitleStyle = SubtitleStyle.SHADOW,
    val introSkipMode: SkipMode = SkipMode.MANUAL,
    val outroSkipMode: SkipMode = SkipMode.MANUAL,
    val subtitlePosition: SubtitlePosition = SubtitlePosition.BOTTOM,
    val subtitleWeight: SubtitleWeight = SubtitleWeight.MEDIUM,
    val subtitleColor: SubtitleColor = SubtitleColor.WHITE,
    val subtitleFont: SubtitleFont = SubtitleFont.SANS,
    val customSubtitleColor: Long? = null,
    val customSubtitleSizeSp: Float? = null,
    val customSubtitleHeightPercent: Int? = null,
    val customSubtitleWeight: Int? = null,
) {
    val preferredAudio: String? get() = audioLang.trim().takeIf { it.isNotEmpty() }
    val subtitlesOff: Boolean get() = subtitleLang.equals("off", ignoreCase = true)
    val preferredSubtitle: String?
        get() = subtitleLang.trim().takeIf { it.isNotEmpty() && !it.equals("off", ignoreCase = true) }
    val fixedHeight: Int? get() = maxHeight.takeIf { it > 0 }
    // Older installs store named presets. Keep those as the fallback until adjusted.
    val subtitleSizeSp: Float
        get() = customSubtitleSizeSp?.takeIf { it in 10f..36f } ?: subtitleSize.fontSp
    val subtitleHeightPercent: Int
        get() = customSubtitleHeightPercent?.takeIf { it in 0..100 } ?: when (subtitlePosition) {
            SubtitlePosition.BOTTOM -> 0
            SubtitlePosition.LOWER -> 25
            SubtitlePosition.CENTER -> 50
            SubtitlePosition.TOP -> 100
        }
    val subtitleWeightValue: Int
        get() = customSubtitleWeight?.takeIf { it in 100..900 } ?: subtitleWeight.value

    val subtitleArgb: Long
        get() = customSubtitleColor?.takeIf { (it ushr 24) == 0xFFL } ?: subtitleColor.argb

    fun resetSubtitleAppearance(): TrackPrefs = copy(
        subtitleSize = SubtitleSize.MEDIUM,
        subtitleStyle = SubtitleStyle.SHADOW,
        subtitlePosition = SubtitlePosition.BOTTOM,
        subtitleWeight = SubtitleWeight.MEDIUM,
        subtitleColor = SubtitleColor.WHITE,
        subtitleFont = SubtitleFont.SANS,
        customSubtitleColor = null,
        customSubtitleSizeSp = null,
        customSubtitleHeightPercent = null,
        customSubtitleWeight = null,
    )
}

data class VideoTrackCandidate(
    val groupIndex: Int,
    val trackIndex: Int,
    val width: Int,
    val height: Int,
    val bitrate: Int,
    val supported: Boolean,
)

data class VideoQualityOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val subtitle: String = "",
    val height: Int = 0,
    val bitrate: Int = 0,
    val selected: Boolean = false,
)

data class CueSpan(
    val text: String,
    val italic: Boolean = false,
    val bold: Boolean = false,
)

object TrackLogic {
    private val numberingRe = Regex("""^\s*(\d+\.|\[\d+])\s*""")
    private val htmlTagRe = Regex("""<(/?)(i|b|u|em|strong|c(?:\.[^>]*)?|font[^>]*)>""", RegexOption.IGNORE_CASE)
    private val anyTagRe = Regex("""<[^>]+>""")

    /** Strips NetMirror's numeric prefixes ("1. Hindi", "[2] English") for clean labels. */
    fun cleanTrackLabel(label: String?, lang: String?): String {
        val cleaned = label?.replace(numberingRe, "")?.trim()
        if (!cleaned.isNullOrEmpty()) return cleaned
        if (lang.isNullOrBlank() || lang == "und") return "Unknown"
        val baseTag = normalizeLangCode(lang)
        val display = Locale.forLanguageTag(baseTag).getDisplayLanguage(Locale.ENGLISH)
        return display.ifEmpty { lang }
    }

    /**
     * Normalizes messy upstream language tags like "en-us.[CC]", "hi-in", "eng", "hin"
     * into a canonical base code so preferences transfer cleanly across Netflix, Prime, and Hotstar.
     */
    fun normalizeLangCode(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val first = raw.trim().lowercase(Locale.US)
            .substringBefore('.')
            .substringBefore('-')
            .substringBefore('_')
        return when (first) {
            "eng" -> "en"
            "hin" -> "hi"
            "tam" -> "ta"
            "tel" -> "te"
            "kan" -> "kn"
            "mal" -> "ml"
            "ben" -> "bn"
            "mar" -> "mr"
            "guj" -> "gu"
            "pan" -> "pa"
            "urd" -> "ur"
            "kor" -> "ko"
            "jpn" -> "ja"
            "spa" -> "es"
            "fra", "fre" -> "fr"
            "deu", "ger" -> "de"
            else -> first
        }
    }

    fun matchesLanguage(trackLang: String?, trackLabel: String?, preferred: String): Boolean {
        if (preferred.isBlank()) return false
        val prefNorm = normalizeLangCode(preferred)
        val trackNorm = normalizeLangCode(trackLang)
        if (prefNorm.isNotEmpty() && trackNorm.isNotEmpty() && prefNorm == trackNorm) return true
        val prefLower = preferred.trim().lowercase(Locale.US)
        if (!trackLang.isNullOrBlank() && trackLang.trim().lowercase(Locale.US) == prefLower) return true
        if (!trackLabel.isNullOrBlank() && trackLabel.lowercase(Locale.US).contains(prefLower)) return true
        return false
    }

    /** Parses simple WebVTT inline formatting (`<i>`, `<b>`) and strips stray tags/entities. */
    fun parseCueSpans(raw: String): List<CueSpan> {
        val unescaped = raw
            .replace("&amp;", "&")
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&nbsp;", " ")
            .replace("&#39;", "'")
            .replace("&quot;", "\"")
            .trim()
        if (unescaped.isEmpty()) return emptyList()

        val spans = mutableListOf<CueSpan>()
        var italic = false
        var bold = false
        var cursor = 0

        for (match in htmlTagRe.findAll(unescaped)) {
            if (match.range.first > cursor) {
                val chunk = anyTagRe.replace(unescaped.substring(cursor, match.range.first), "")
                if (chunk.isNotEmpty()) spans.add(CueSpan(chunk, italic = italic, bold = bold))
            }
            val closing = match.groupValues[1] == "/"
            when (match.groupValues[2].lowercase(Locale.US)) {
                "i", "em" -> italic = !closing
                "b", "strong" -> bold = !closing
            }
            cursor = match.range.last + 1
        }
        if (cursor < unescaped.length) {
            val tail = anyTagRe.replace(unescaped.substring(cursor), "")
            if (tail.isNotEmpty()) spans.add(CueSpan(tail, italic = italic, bold = bold))
        }
        return spans
    }

    /** Formats milliseconds into `h:mm:ss` or `mm:ss` using compact cinema formatting. */
    fun formatTimeMs(ms: Long): String {
        val totalSec = (ms.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    /** Formats a signed seek delta like "+01:20" or "−00:15". */
    fun formatDeltaMs(deltaMs: Long): String {
        val sign = if (deltaMs >= 0L) "+" else "−"
        return sign + formatTimeMs(kotlin.math.abs(deltaMs))
    }

    /** Formats remaining watch time ("18m left", "1h 12m left", "<1m left"). */
    fun remainingLabel(positionMs: Long, durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val remSec = ((durationMs - positionMs).coerceAtLeast(0L) / 1000L)
        val remMin = remSec / 60L
        return when {
            remMin <= 0L -> "<1m left"
            remMin < 60L -> "${remMin}m left"
            else -> {
                val h = remMin / 60L
                val m = remMin % 60L
                if (m == 0L) "${h}h left" else "${h}h ${m}m left"
            }
        }
    }

    fun progressFraction(positionMs: Long, durationMs: Long): Float {
        if (durationMs <= 0L) return 0f
        return (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
    }

    /** Consider a title watched/completed once past 94% or within final 30s of a long video. */
    fun isCompleted(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return false
        val frac = positionMs.toFloat() / durationMs.toFloat()
        return frac >= 0.94f || (durationMs > 180_000L && (durationMs - positionMs) <= 30_000L)
    }

    /**
     * Normalizes letterboxed cinema aspect ratios (e.g., 1920x816 -> 1080, 1280x544 -> 720)
     * and portrait streams (720x1280 -> 720) into standard quality tiers so labels stay clean
     * and saved quality preferences transfer cleanly across movies and shows.
     */
    fun effectiveQualityHeight(width: Int, height: Int): Int {
        if (width > 0 && height > 0) {
            val longEdge = maxOf(width, height)
            val shortEdge = minOf(width, height)
            return when {
                longEdge >= 3800 || shortEdge >= 2160 -> 2160
                longEdge >= 2500 || shortEdge >= 1440 -> 1440
                longEdge >= 1880 || shortEdge >= 1000 -> 1080
                longEdge >= 1240 || shortEdge >= 700 -> 720
                longEdge >= 820 || shortEdge >= 460 -> 480
                longEdge >= 600 || shortEdge >= 340 -> 360
                else -> shortEdge
            }
        }
        if (height > 0) return height
        if (width > 0) {
            return when {
                width >= 3800 -> 2160
                width >= 2500 -> 1440
                width >= 1880 -> 1080
                width >= 1240 -> 720
                width >= 820 -> 480
                width >= 600 -> 360
                else -> 0
            }
        }
        return 0
    }

    fun formatQualityLabel(height: Int, bitrate: Int = 0, fallbackIndex: Int = 0): String = when {
        height >= 2160 -> "4K"
        height > 0 -> "${height}p"
        bitrate > 0 -> "${(bitrate / 1000).coerceAtLeast(1)} kbps"
        else -> "Quality ${fallbackIndex + 1}"
    }

    fun formatBitrateLabel(bitrate: Int): String = when {
        bitrate <= 0 -> ""
        bitrate >= 1_000_000 -> String.format(Locale.US, "%.1f Mbps", bitrate / 1_000_000.0)
        else -> "${(bitrate / 1000).coerceAtLeast(1)} kbps"
    }

    fun qualityPrefLabel(maxHeight: Int): String = when {
        maxHeight <= 0 -> "Auto"
        maxHeight >= 9999 -> "Best"
        maxHeight >= 2160 -> "4K"
        else -> "${maxHeight}p"
    }

    /**
     * Builds deduplicated, sorted video quality options from Media3 track candidates,
     * preserving bitrate-only HLS variants (where height <= 0) and deriving selection directly
     * from the active [overriddenTrack] so UI state never lags behind async track reselection.
     */
    fun buildVideoQualityOptions(
        candidates: List<VideoTrackCandidate>,
        overriddenTrack: Pair<Int, Int>? = null,
    ): List<VideoQualityOption> {
        val supported = candidates.filter { it.supported }
        if (supported.isEmpty()) return emptyList()

        data class Keyed(val candidate: VideoTrackCandidate, val effectiveHeight: Int, val dedupeKey: String)

        val keyed = supported.map { c ->
            val effH = effectiveQualityHeight(c.width, c.height)
            val key = when {
                effH > 0 -> "h:$effH"
                c.bitrate > 0 -> "b:${c.bitrate}"
                else -> "t:${c.groupIndex}:${c.trackIndex}"
            }
            Keyed(c, effH, key)
        }

        val deduped = keyed
            .groupBy { it.dedupeKey }
            .values
            .map { group ->
                val overridden = overriddenTrack?.let { ov ->
                    group.firstOrNull { it.candidate.groupIndex == ov.first && it.candidate.trackIndex == ov.second }
                }
                overridden ?: group.maxWith(
                    compareBy<Keyed> { it.candidate.bitrate }
                        .thenBy { it.candidate.height }
                        .thenByDescending { it.candidate.trackIndex },
                )
            }
            .sortedWith(
                compareByDescending<Keyed> { it.effectiveHeight }
                    .thenByDescending { it.candidate.bitrate }
                    .thenBy { it.candidate.trackIndex },
            )

        return deduped.mapIndexed { idx, item ->
            val c = item.candidate
            val isSelected = overriddenTrack != null &&
                overriddenTrack.first == c.groupIndex &&
                overriddenTrack.second == c.trackIndex
            VideoQualityOption(
                groupIndex = c.groupIndex,
                trackIndex = c.trackIndex,
                label = formatQualityLabel(item.effectiveHeight, c.bitrate, idx),
                subtitle = if (item.effectiveHeight > 0) formatBitrateLabel(c.bitrate) else "",
                height = item.effectiveHeight,
                bitrate = c.bitrate.coerceAtLeast(0),
                selected = isSelected,
            )
        }
    }

    /**
     * Picks the best video track for a saved [preferredHeight]:
     * - `<= 0`: Auto (returns null)
     * - `>= 9999`: Best (highest available quality)
     * - Otherwise: exact tier match, else highest tier <= preferredHeight, else closest available.
     */
    fun pickVideoTrackForPreference(
        options: List<VideoQualityOption>,
        preferredHeight: Int,
    ): VideoQualityOption? {
        if (options.isEmpty() || preferredHeight <= 0) return null
        if (preferredHeight >= 9999) {
            return options.maxWithOrNull(compareBy<VideoQualityOption> { it.height }.thenBy { it.bitrate })
        }
        val withHeight = options.filter { it.height > 0 }
        if (withHeight.isEmpty()) return options.first()
        withHeight.firstOrNull { it.height == preferredHeight }?.let { return it }
        withHeight.filter { it.height <= preferredHeight }.maxByOrNull { it.height }?.let { return it }
        return withHeight.minByOrNull { kotlin.math.abs(it.height - preferredHeight) }
    }
}
