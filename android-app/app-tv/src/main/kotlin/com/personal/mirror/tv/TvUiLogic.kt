package com.personal.mirror.tv

import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import java.io.IOException

/**
 * Shared timing constants (in milliseconds) for Android TV navigation, overlay, dialog, and drawer motion.
 */
internal object TvMotion {
    const val NAV_ENTER_MS = 180
    const val NAV_EXIT_MS = 130
    const val OVERLAY_ENTER_MS = 160
    const val OVERLAY_EXIT_MS = 120
    const val DIALOG_ENTER_MS = 180
    const val DIALOG_EXIT_MS = 130
    const val DRAWER_ENTER_MS = 180
    const val DRAWER_EXIT_MS = 130
    const val RAIL_WIDTH_MS = 170
}

/**
 * Returns [durationMs] when animations are enabled, or 0 under reduced motion / low-RAM TV mode.
 */
internal fun motionDurationMs(enabled: Boolean, durationMs: Int): Int =
    if (enabled) durationMs else 0

/**
 * Only auto-dismiss the OTP dialog when a *new* non-blank token arrives after the dialog opened,
 * so clicking "Refresh Session" while an old expired token is still saved doesn't immediately close it.
 */
internal fun shouldAutoDismissOtpDialog(
    showOtpDialog: Boolean,
    userToken: String,
    tokenAtOpen: String,
): Boolean = showOtpDialog && userToken.isNotBlank() && userToken != tokenAtOpen

/**
 * Progressive hold-to-seek step for TV D-pad Left/Right:
 * - Tap / repeats 0..4: 10s
 * - Hold repeats 5..12: 30s
 * - Long hold repeats 13+: 60s
 */
internal fun acceleratedSeekDeltaMs(direction: Int, repeatCount: Int): Long {
    val sign = if (direction >= 0) 1L else -1L
    val stepMs = when {
        repeatCount >= 13 -> 60_000L
        repeatCount >= 5 -> 30_000L
        else -> 10_000L
    }
    return sign * stepMs
}

/**
 * Only attaches the currently loaded season's episode list as the playback queue when it belongs
 * to the exact season targeted by the series CTA; otherwise returns empty so TvPlayerActivity
 * resolves the true next episode from the API instead of jumping into the wrong season.
 */
internal fun resolveQueueForSeriesCta(
    selectedSeasonId: String?,
    ctaSeasonId: String,
    loadedEpisodes: List<EpisodeItem>,
    ctaContentId: String = "",
): List<EpisodeItem> {
    if (loadedEpisodes.isEmpty()) return emptyList()
    if (ctaSeasonId.isBlank() || selectedSeasonId.isNullOrBlank()) return emptyList()
    if (selectedSeasonId != ctaSeasonId) return emptyList()
    if (ctaContentId.isNotBlank() && loadedEpisodes.none { it.id == ctaContentId }) return emptyList()
    return loadedEpisodes
}

internal fun formatPairedAgo(pairedAtMs: Long, nowMs: Long = System.currentTimeMillis()): String {
    if (pairedAtMs <= 0L) return "Authorized on local Wi-Fi"
    val diffMs = (nowMs - pairedAtMs).coerceAtLeast(0L)
    val mins = diffMs / 60_000L
    val hours = mins / 60L
    val days = hours / 24L
    return when {
        mins < 2L -> "Paired just now · local Wi-Fi"
        mins < 60L -> "Paired ${mins}m ago · local Wi-Fi"
        hours < 24L -> "Paired ${hours}h ago · local Wi-Fi"
        days == 1L -> "Paired yesterday · local Wi-Fi"
        else -> "Paired ${days}d ago · local Wi-Fi"
    }
}

/**
 * Ensures every poster card has a non-empty TalkBack label even when upstream catalog items
 * only provide poster artwork without a separate title string.
 */
internal fun accessiblePosterLabel(
    title: String,
    rowTitle: String = "",
    index: Int = -1,
    total: Int = 0,
): String {
    val cleanTitle = title.trim()
    if (cleanTitle.isNotEmpty()) return cleanTitle
    val cleanRow = rowTitle.trim()
    return when {
        cleanRow.isNotEmpty() && index >= 0 && total > 0 -> "$cleanRow, item ${index + 1} of $total"
        cleanRow.isNotEmpty() -> "$cleanRow title"
        index >= 0 && total > 0 -> "Title ${index + 1} of $total"
        else -> "Open title"
    }
}

internal val TV_AUDIO_LANGUAGE_OPTIONS = com.personal.mirror.data.api.audioLanguageOptions

/**
 * Maps raw exceptions into concise, viewer-friendly copy without URLs or HTTP status dumps.
 */
internal fun friendlyTvError(err: Throwable?, fallback: String): String {
    if (err == null) return fallback
    if (err is NetMirrorException.NoToken) {
        return "Verification needed. Verify playback to keep streaming."
    }
    var cur: Throwable? = err
    while (cur != null) {
        if (cur is IOException) {
            return "Couldn't connect. Check your internet and try again."
        }
        cur = cur.cause
    }
    val msg = err.message?.trim().orEmpty()
    val looksRaw = msg.isEmpty() ||
        msg.contains("http://", ignoreCase = true) ||
        msg.contains("https://", ignoreCase = true) ||
        msg.contains("HTTP ", ignoreCase = true) ||
        msg.contains("Exception", ignoreCase = true) ||
        msg.contains("TOKEN", ignoreCase = true) ||
        msg.contains("OTP", ignoreCase = true) ||
        msg.length > 110
    return if (looksRaw) fallback else msg
}

/**
 * User-facing message when one or more platforms fail during unified search.
 */
internal fun partialSearchFailureMessage(failedOtts: Set<Ott>): String? {
    if (failedOtts.isEmpty()) return null
    val names = failedOtts.joinToString(", ") { it.displayName }
    return "Couldn't check $names."
}

/**
 * Hero auto-rotation only runs when the hero is actually on screen, no hero/top-bar control
 * holds focus, the user has not yet pressed a key, and TalkBack is not exploring (WCAG 2.2.2).
 */
internal fun shouldAutoRotateHero(
    slideCount: Int,
    heroCtaFocused: Boolean,
    topBarHasFocus: Boolean,
    firstVisibleItemIndex: Int,
    talkBackEnabled: Boolean,
    userHasInteracted: Boolean = false,
): Boolean =
    slideCount > 1 &&
        !heroCtaFocused &&
        !topBarHasFocus &&
        firstVisibleItemIndex == 0 &&
        !talkBackEnabled &&
        !userHasInteracted

/**
 * Finds the previous episode in an episode queue for physical remote KEYCODE_MEDIA_PREVIOUS.
 */
internal fun previousEpisodeInList(
    queue: List<EpisodeItem>,
    currentContentId: String,
    currentEpisodeNum: Int,
): EpisodeItem? {
    if (queue.isEmpty()) return null
    val idxById = queue.indexOfFirst { it.id == currentContentId }
    if (idxById > 0) return queue[idxById - 1]
    val idxByNum = if (currentEpisodeNum > 0) queue.indexOfFirst { it.num == currentEpisodeNum } else -1
    if (idxByNum > 0) return queue[idxByNum - 1]
    return null
}

/**
 * Double-back exit confirmation window on the Home navigation rail.
 */
internal fun isWithinDoubleBackWindow(
    lastBackAtMs: Long,
    nowMs: Long,
    windowMs: Long = 2_500L,
): Boolean = lastBackAtMs > 0L && (nowMs - lastBackAtMs) in 0L..windowMs

/**
 * Only show the "Sign in to stream" chip when the active catalog requires a NetMirror token.
 * Anime is 100% keyless and never needs OTP sign-in.
 */
internal fun shouldShowTvSignInChip(hasToken: Boolean, selectedOtt: Ott): Boolean =
    !hasToken && selectedOtt.requiresToken

/**
 * Bypasses the NetMirror OTP token gate for keyless catalogs (such as Anime).
 */
internal fun shouldBypassTvTokenGate(ott: Ott, explicitBypass: Boolean): Boolean =
    explicitBypass || !ott.requiresToken

/**
 * Attaches NetMirror's stream Referer only to NetMirror/imgcdn hosts so external anime CDNs
 * (AniList, Kitsu, TVDB, MAL) never reject poster/still requests due to foreign referers.
 */
internal fun shouldAttachNetMirrorImageReferer(imageHost: String?, apiBaseUrl: String): Boolean {
    val host = imageHost?.lowercase()?.trim().orEmpty()
    if (host.isEmpty()) return false
    if (host.contains("imgcdn") || host.contains("netmirror") || host.contains("net52") || host.contains("net22")) {
        return true
    }
    val apiHost = runCatching {
        java.net.URI(apiBaseUrl).host?.lowercase().orEmpty()
    }.getOrDefault("")
    return apiHost.isNotEmpty() && (host == apiHost || host.endsWith(".$apiHost"))
}

/**
 * Matches a preferred season or edition ID (e.g. "1:dub") against [seasons] and returns both
 * the matched [SeasonInfo] and the active season/edition ID to fetch.
 */
internal fun resolveInitialSeasonAndEdition(
    seasons: List<SeasonInfo>,
    preferredSeasonId: String?,
    defaultAudio: String = AnimeCanonicalId.AUDIO_SUB,
): Pair<SeasonInfo, String>? {
    if (seasons.isEmpty()) return null
    val pref = preferredSeasonId?.trim().orEmpty()
    if (pref.isNotEmpty()) {
        val exact = seasons.firstOrNull { season ->
            season.id == pref || season.editions.any { it.id == pref }
        }
        if (exact != null) {
            val activeId = exact.editions.firstOrNull { it.id == pref }?.id ?: exact.id
            return exact to activeId
        }
    }
    val first = seasons.first()
    val firstId = if (first.editions.isNotEmpty() || AnimeCanonicalId.audioOf(first.id) != null) {
        AnimeEpisodeUxLogic.resolveSeasonIdForAudio(first, defaultAudio)
    } else {
        first.id
    }
    return first to firstId
}

/**
 * When switching between anime franchise releases/seasons, preserves the user's currently chosen
 * sub/dub audio edition if the newly selected season offers it, falling back to [defaultAudio].
 */
internal fun resolveEditionForSeason(
    season: SeasonInfo,
    currentSeasonId: String,
    defaultAudio: String = AnimeCanonicalId.AUDIO_SUB,
): String {
    if (season.editions.isEmpty() && AnimeCanonicalId.audioOf(season.id) == null) return season.id
    val currentAudio = AnimeCanonicalId.audioOf(currentSeasonId) ?: defaultAudio
    return AnimeEpisodeUxLogic.resolveSeasonIdForAudio(season, currentAudio)
}
