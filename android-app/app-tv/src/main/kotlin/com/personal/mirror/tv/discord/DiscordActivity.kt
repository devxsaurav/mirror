package com.personal.mirror.tv.discord

import com.personal.mirror.cast.CastPlaybackStatus
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URLEncoder
import kotlin.math.abs

/** What the Discord profile shows. Empty strings and zero times are left out. */
data class DiscordActivity(
    val details: String,
    val state: String = "",
    val image: String = MIRROR_IMAGE,
    val imageText: String = "",
    val startMs: Long = 0L,
    val endMs: Long = 0L,
    val buttons: List<Pair<String, String>> = emptyList(),
) {
    /** True when only the clock wobbled. Discord runs the timer itself, so resending is a waste. */
    fun sameAs(other: DiscordActivity?): Boolean = other != null &&
        copy(startMs = 0L, endMs = 0L) == other.copy(startMs = 0L, endMs = 0L) &&
        abs(startMs - other.startMs) <= CLOCK_JITTER_MS && abs(endMs - other.endMs) <= CLOCK_JITTER_MS

    companion object {
        /** Art asset uploaded to the Mirror TV application on Discord. */
        const val MIRROR_IMAGE = "mirror"
        private const val CLOCK_JITTER_MS = 2_500L
        private const val MAX_TEXT = 128
        private const val MAX_URL = 512
        private val posterHosts = setOf(
            "imgcdn.kim",
            "image.tmdb.org",
            "s4.anilist.co",
            "cdn.myanimelist.net",
            "media.kitsu.app",
            "media.kitsu.io",
        )
        private val imageFile = Regex(""".*\.(jpe?g|webp|png|avif)$""", RegexOption.IGNORE_CASE)

        fun from(status: CastPlaybackStatus, spoilerFree: Boolean, nowMs: Long): DiscordActivity? {
            val title = clean(status.title)
            if (!status.isActive || title.isEmpty()) return null
            val episode = when {
                !status.isSeries || status.episodeNum <= 0 -> ""
                status.seasonNum > 0 -> "S${status.seasonNum} E${status.episodeNum}"
                else -> "E${status.episodeNum}"
            }
            val playing = status.state == CastPlaybackStatus.STATE_PLAYING
            val state = listOf(
                if (status.state == CastPlaybackStatus.STATE_PAUSED) "Paused" else "",
                episode,
                if (spoilerFree || episode.isEmpty()) "" else status.episodeTitle,
            ).filter { it.isNotBlank() }.joinToString(" · ")
            val timed = playing && status.positionMs >= 0L && status.durationMs > status.positionMs
            val start = nowMs - status.positionMs
            val search = "https://www.themoviedb.org/search?query=" + URLEncoder.encode(title, "UTF-8")
            return DiscordActivity(
                details = title,
                state = clean(state),
                image = publicPoster(status.poster) ?: MIRROR_IMAGE,
                imageText = title,
                startMs = if (timed) start else 0L,
                endMs = if (timed) start + status.durationMs else 0L,
                buttons = buildList {
                    if (search.length <= MAX_URL) add("Find on TMDB" to search)
                    add("Get Mirror" to "https://devxsaurav.github.io/mirror/#downloads")
                },
            )
        }

        /** Only plain poster files on known public hosts: never a signed or local address. */
        internal fun publicPoster(raw: String): String? {
            val url = raw.trim().toHttpUrlOrNull() ?: return null
            val plain = url.isHttps && url.port == 443 && url.query == null && url.fragment == null &&
                url.username.isEmpty() && url.password.isEmpty()
            return url.toString().takeIf {
                plain && it.length <= 256 && url.host in posterHosts && imageFile.matches(url.encodedPath)
            }
        }

        private fun clean(value: String): String {
            val flat = value.replace(Regex("""[\s\p{Cntrl}]+"""), " ").trim()
            if (flat.codePointCount(0, flat.length) <= MAX_TEXT) return flat
            return flat.substring(0, flat.offsetByCodePoints(0, MAX_TEXT))
        }
    }
}
