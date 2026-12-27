package com.personal.mirror.data.vegaplay

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** VegaPlay pages and the rule for which ones the embedded browser may show. */
object VegaPlayUrls {
    const val HOME = "https://vegaplay.im/"
    private const val HOST = "vegaplay.im"
    const val MAX_SEASON = 999
    const val MAX_EPISODE = 9999
    private val IMDB_ID = Regex("tt\\d{7,10}")

    fun isImdbId(id: String): Boolean = IMDB_ID.matches(id)

    /** The site's player-only page for a movie (`tt…`) or an episode (`tt…:season:episode`), or null. */
    fun player(contentId: String): String? {
        val parts = contentId.split(':')
        if (parts.size == 1) return contentId.takeIf(::isImdbId)?.let { "$HOME$it" }
        val (id, season) = parseSeason(contentId.substringBeforeLast(':')) ?: return null
        val episode = number(parts.last(), MAX_EPISODE)?.takeIf { it > 0 } ?: return null
        return String.format(Locale.US, "%sseries/%s/s-%02d/ep-%02d", HOME, id, season, episode)
    }

    /** [player] with the site's embed options: its controls or none, where to start, and languages. */
    fun embed(contentId: String, startMs: Long, controls: Boolean, audioLang: String, subtitleLang: String): String? {
        val url = (player(contentId) ?: return null).toHttpUrlOrNull() ?: return null
        return url.newBuilder().apply {
            addQueryParameter("poster", "0")
            if (!controls) {
                addQueryParameter("controls", "0")
                addQueryParameter("meta", "0")
            }
            if (startMs >= 1_000) addQueryParameter("t", (startMs / 1_000).toString())
            if (audioLang.isNotBlank()) addQueryParameter("lang", audioLang)
            if (subtitleLang.isNotBlank()) addQueryParameter("sub", subtitleLang)
        }.build().toString()
    }

    /** Requests the player works without: page analytics, and full-size artwork Mirror already shows. */
    fun isWasted(host: String, path: String): Boolean =
        host.endsWith("googletagmanager.com") || host.endsWith("google-analytics.com") ||
            host == "static.cloudflareinsights.com" ||
            (host == "image.tmdb.org" && path.startsWith("/t/p/original/"))

    /** Splits `tt…:season`, or null. */
    fun parseSeason(seasonId: String): Pair<String, Int>? {
        val parts = seasonId.split(':')
        if (parts.size != 2 || !isImdbId(parts[0])) return null
        return number(parts[1], MAX_SEASON)?.let { parts[0] to it }
    }

    private fun number(raw: String, max: Int): Int? =
        raw.takeIf { it.isNotEmpty() && it.all { c -> c in '0'..'9' } }?.toIntOrNull()?.takeIf { it <= max }

    /** HTTPS on vegaplay.im or a subdomain, default port, no user info. */
    fun isSiteUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return parsed.isHttps &&
            parsed.port == 443 &&
            parsed.username.isEmpty() &&
            parsed.password.isEmpty() &&
            (parsed.host == HOST || parsed.host.endsWith(".$HOST"))
    }
}
