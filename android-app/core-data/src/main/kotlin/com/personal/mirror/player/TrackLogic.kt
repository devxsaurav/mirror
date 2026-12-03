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

data class TrackPrefs(
    val audioLang: String = "",
    val subtitleLang: String = "en",
    val maxHeight: Int = 0, // 0 = Auto
    val playbackSpeed: Float = 1.0f,
    val autoNext: Boolean = true,
    val subtitleSize: SubtitleSize = SubtitleSize.MEDIUM,
    val subtitleStyle: SubtitleStyle = SubtitleStyle.SHADOW,
) {
    val preferredAudio: String? get() = audioLang.trim().takeIf { it.isNotEmpty() }
    val subtitlesOff: Boolean get() = subtitleLang.equals("off", ignoreCase = true)
    val preferredSubtitle: String?
        get() = subtitleLang.trim().takeIf { it.isNotEmpty() && !it.equals("off", ignoreCase = true) }
    val fixedHeight: Int? get() = maxHeight.takeIf { it > 0 }
}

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
}
