package com.personal.mirror.tv

import com.personal.mirror.data.api.EpisodeItem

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
): List<EpisodeItem> {
    if (loadedEpisodes.isEmpty()) return emptyList()
    if (ctaSeasonId.isBlank() || selectedSeasonId.isNullOrBlank()) return emptyList()
    return if (selectedSeasonId == ctaSeasonId) loadedEpisodes else emptyList()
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
