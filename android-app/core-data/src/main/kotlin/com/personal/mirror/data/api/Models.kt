package com.personal.mirror.data.api

enum class Ott(
    val code: String,
    val displayName: String,
    val shortLabel: String,
) {
    NF("nf", "Netflix", "NF"),
    PV("pv", "Prime Video", "PV"),
    HS("hs", "Hotstar", "HS");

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
)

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
)

data class LangOption(
    val code: String,
    val label: String,
)

data class SeasonInfo(
    val id: String,
    val number: Int,
    val label: String,
    val episodeCount: Int,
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

data class StreamInfo(
    val url: String,
    val referer: String,
)

sealed class NetMirrorException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class NotFound(message: String) : NetMirrorException(message)
    class NoToken(message: String = "Playback requires a valid session token") : NetMirrorException(message)
    class BadOtp(message: String) : NetMirrorException(message)
    class Upstream(val statusCode: Int, message: String) : NetMirrorException(message)
}
