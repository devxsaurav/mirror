package com.personal.mirror.data.api

enum class Ott(
    val code: String,
    val displayName: String,
    val shortLabel: String,
    val requiresToken: Boolean = true,
) {
    NF("nf", "Netflix", "NF", true),
    PV("pv", "Prime Video", "PV", true),
    HS("hs", "Hotstar", "HS", true),
    ANIME("anime", "Anime", "AN", false),
    VEGA("vega", "VegaPlay", "VP", false);

    /** Plays only in the site's own embedded page, so no downloads, casting or native player. */
    val embeddedOnly: Boolean get() = this == VEGA

    companion object {
        fun fromCode(code: String?): Ott =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: NF
    }
}

data class ApiConfig(
    val baseUrl: String = DEFAULT_BASE_URL,
    val requestedWith: String = DEFAULT_REQUESTED_WITH,
    val userAgent: String = DEFAULT_USER_AGENT,
    val streamReferer: String = DEFAULT_STREAM_REFERER,
) {
    val normalizedBaseUrl: String
        get() = baseUrl.trim().trimEnd('/') + "/"

    companion object {
        const val DEFAULT_BASE_URL = "https://tv.imgcdn.kim/newtv/"
        const val DEFAULT_REQUESTED_WITH = "NetmirrorNewTV v1.0"
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64; rv:130.0) Gecko/20100101 Firefox/130.0 /OS.GatuNewTV v1.0"
        const val DEFAULT_STREAM_REFERER = "https://net52.cc"
    }
}

data class HomeFeed(
    val ott: Ott,
    val slider: List<HeroSlide>,
    val rows: List<CatalogRow>,
)

data class HeroSlide(
    val id: String,
    val ott: Ott,
    val img: String,
    val logo: String,
    val desc: String,
    val rating: String,
    val title: String = "",
    val format: String = "",
    val status: String = "",
    val episodeCount: Int = 0,
    val genres: List<String> = emptyList(),
)

data class CatalogRow(
    val title: String,
    val isPortrait: Boolean,
    val items: List<PosterItem>,
)

data class PosterItem(
    val id: String,
    val ott: Ott,
    val poster: String,
    val title: String = "",
    val rating: String = "",
    val format: String = "",
    val episodeCount: Int = 0,
    val status: String = "",
    val genres: List<String> = emptyList(),
) {
    val isAiring: Boolean get() = status == "RELEASING"
}

data class SearchItem(
    val id: String,
    val ott: Ott,
    val title: String,
    val poster: String,
    val isPortrait: Boolean,
)

data class UnifiedSearchResult(
    val query: String,
    val items: List<SearchItem>,
    val countsByOtt: Map<Ott, Int>,
    val failedOtts: Set<Ott>,
    val pendingOtts: Set<Ott> = emptySet(),
)

data class TitleDetail(
    val id: String,
    val ott: Ott,
    val isSeries: Boolean,
    val title: String,
    val year: String,
    val rating: String,
    val runtime: String,
    val quality: String,
    val desc: String,
    val backdrop: String,
    val poster: String,
    val langs: List<LangOption>,
    val seasons: List<SeasonInfo>,
    val selectedSeasonId: String,
    val episodes: EpisodePage?,
    val suggest: List<PosterItem>,
    val epPosterTemplate: String,
    val imdbRating: String = "",
    val genres: List<String> = emptyList(),
    val status: String = "",
    val format: String = "",
)

data class LangOption(
    val code: String,
    val label: String,
)

data class EditionOption(
    val id: String,
    val code: String,
    val label: String,
)

data class SeasonInfo(
    val id: String,
    val number: Int,
    val label: String,
    val episodeCount: Int,
    val editions: List<EditionOption> = emptyList(),
)

data class EpisodeItem(
    val id: String,
    val num: Int,
    val title: String,
    val desc: String,
    val runtime: String,
    val still: String,
)

data class EpisodePage(
    val items: List<EpisodeItem>,
    val nextPage: Int?,
)

data class ExternalSubtitleSpec(
    val url: String,
    val label: String = "",
    val language: String = "",
    val mimeType: String = "text/vtt",
    val isDefault: Boolean = false,
)

data class SkipRange(
    val startMs: Long,
    val endMs: Long,
    val source: String = "",
)

data class SkipRanges(
    val intro: SkipRange? = null,
    val outro: SkipRange? = null,
) {
    fun forDuration(durationMs: Long): SkipRanges {
        fun valid(r: SkipRange?): SkipRange? {
            if (r == null || r.startMs < 0L || r.endMs <= r.startMs) return null
            if (durationMs > 0L && r.endMs > durationMs) return null
            return r
        }
        return SkipRanges(intro = valid(intro), outro = valid(outro))
    }

    fun fill(other: SkipRanges): SkipRanges = SkipRanges(
        intro = intro ?: other.intro,
        outro = outro ?: other.outro,
    )

    companion object {
        fun secondsRange(startSec: Double, endSec: Double, source: String): SkipRange? {
            if (startSec.isNaN() || endSec.isNaN() || startSec.isInfinite() || endSec.isInfinite()) return null
            if (startSec < 0.0 || endSec <= startSec || endSec > 24.0 * 60.0 * 60.0) return null
            val startMs = kotlin.math.round(startSec * 1000.0).toLong()
            val endMs = kotlin.math.round(endSec * 1000.0).toLong()
            if (endMs <= startMs) return null
            return SkipRange(startMs = startMs, endMs = endMs, source = source)
        }
    }
}

data class StreamInfo(
    val url: String,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val mimeType: String = "",
    val subtitles: List<ExternalSubtitleSpec> = emptyList(),
    val skipRanges: SkipRanges = SkipRanges(),
    val chapterUrl: String = "",
    val provider: String = "",
    val failedProviders: List<String> = emptyList(),
    /** Video height when the source states it; 0 otherwise. */
    val height: Int = 0,
    /** Fixed-quality files offered next to [url] (MP4 sources), best first. */
    val variants: List<StreamVariant> = emptyList(),
) {
    /** Switches to the variant closest to [target], preferring the next lower one; 0 means best. */
    fun withVariantFor(target: Int): StreamInfo {
        val best = variants.maxWithOrNull(compareBy { qualityRank(it.height, target) }) ?: return this
        return copy(url = best.url, height = best.height)
    }
}

data class StreamVariant(val height: Int, val url: String)

/**
 * Orders heights by how well they satisfy [target]: exact, then the next lower one, then anything
 * higher. Unknown heights rank last. A target of 0, or 9999 and above, means the best available.
 */
fun qualityRank(height: Int, target: Int): Int = when {
    height <= 0 -> Int.MIN_VALUE
    target !in 1..9998 || height <= target -> height
    else -> -height
}

sealed class NetMirrorException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NotFound(message: String) : NetMirrorException(message)
    class NoToken(message: String = "Playback requires a valid session token") : NetMirrorException(message)
    class BadOtp(message: String) : NetMirrorException(message)
    class InvalidArgument(message: String) : NetMirrorException(message)
    class SourceUnavailable(message: String, cause: Throwable? = null) : NetMirrorException(message, cause)
    class Upstream(val statusCode: Int, message: String) : NetMirrorException(message)
}
