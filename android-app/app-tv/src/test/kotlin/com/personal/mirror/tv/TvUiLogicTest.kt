package com.personal.mirror.tv

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.Ott
import com.personal.mirror.tv.remote.TvCastController
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TvUiLogicTest {

    @Test
    fun otpAutoDismissOnlyTriggersOnNewToken() {
        // Refresh Session opened when an old expired token is already present -> must NOT self-dismiss
        assertFalse(
            shouldAutoDismissOtpDialog(
                showOtpDialog = true,
                userToken = "expired-token",
                tokenAtOpen = "expired-token",
            ),
        )
        // Fresh token synced from phone -> must auto-dismiss
        assertTrue(
            shouldAutoDismissOtpDialog(
                showOtpDialog = true,
                userToken = "fresh-token",
                tokenAtOpen = "expired-token",
            ),
        )
        // First sign-in from blank -> auto-dismiss once token arrives
        assertTrue(
            shouldAutoDismissOtpDialog(
                showOtpDialog = true,
                userToken = "fresh-token",
                tokenAtOpen = "",
            ),
        )
        // Blank token or closed dialog -> never dismiss
        assertFalse(shouldAutoDismissOtpDialog(true, "", ""))
        assertFalse(shouldAutoDismissOtpDialog(false, "fresh-token", ""))
    }

    @Test
    fun acceleratedSeekStepsUpCleanlyOnLongHold() {
        assertEquals(10_000L, acceleratedSeekDeltaMs(1, 0))
        assertEquals(10_000L, acceleratedSeekDeltaMs(1, 4))
        assertEquals(30_000L, acceleratedSeekDeltaMs(1, 5))
        assertEquals(30_000L, acceleratedSeekDeltaMs(1, 12))
        assertEquals(60_000L, acceleratedSeekDeltaMs(1, 13))

        assertEquals(-10_000L, acceleratedSeekDeltaMs(-1, 2))
        assertEquals(-30_000L, acceleratedSeekDeltaMs(-1, 8))
        assertEquals(-60_000L, acceleratedSeekDeltaMs(-1, 20))
    }

    @Test
    fun seriesCtaQueueOnlyAttachesMatchingSeason() {
        val season2Eps = listOf(
            EpisodeItem("s2e1", 1, "Ep 1", "", "42m", ""),
            EpisodeItem("s2e2", 2, "Ep 2", "", "44m", ""),
        )
        assertEquals(
            season2Eps,
            resolveQueueForSeriesCta(selectedSeasonId = "s2", ctaSeasonId = "s2", loadedEpisodes = season2Eps),
        )
        assertTrue(
            resolveQueueForSeriesCta(selectedSeasonId = "s2", ctaSeasonId = "s1", loadedEpisodes = season2Eps).isEmpty(),
        )
        assertTrue(
            resolveQueueForSeriesCta(selectedSeasonId = null, ctaSeasonId = "s1", loadedEpisodes = season2Eps).isEmpty(),
        )
    }

    @Test
    fun pairedAgoFormatsHumanReadableLabels() {
        val now = 1_700_000_000_000L
        assertEquals("Authorized on local Wi-Fi", formatPairedAgo(0L, now))
        assertEquals("Paired just now · local Wi-Fi", formatPairedAgo(now - 30_000L, now))
        assertEquals("Paired 15m ago · local Wi-Fi", formatPairedAgo(now - 15 * 60_000L, now))
        assertEquals("Paired 3h ago · local Wi-Fi", formatPairedAgo(now - 3 * 3_600_000L, now))
        assertEquals("Paired yesterday · local Wi-Fi", formatPairedAgo(now - 26 * 3_600_000L, now))
        assertEquals("Paired 4d ago · local Wi-Fi", formatPairedAgo(now - 4 * 86_400_000L, now))
    }

    @Test
    fun apiConfigValidationAcceptsHttpAndHttpsOnly() {
        assertTrue(TvCastController.isValidApiConfig(ApiConfig()))
        assertTrue(
            TvCastController.isValidApiConfig(
                ApiConfig(baseUrl = "http://192.168.1.10/api", streamReferer = "https://example.com/"),
            ),
        )
        assertFalse(
            TvCastController.isValidApiConfig(
                ApiConfig(baseUrl = "javascript:alert(1)"),
            ),
        )
        assertFalse(
            TvCastController.isValidApiConfig(
                ApiConfig(baseUrl = "https://valid.example", streamReferer = "file:///etc/passwd"),
            ),
        )
    }

    @Test
    fun accessiblePosterLabelNeverReturnsBlank() {
        assertEquals("Inception", accessiblePosterLabel(title = "Inception", rowTitle = "Top Picks", index = 0, total = 10))
        assertEquals("Top Picks, item 3 of 10", accessiblePosterLabel(title = "", rowTitle = "Top Picks", index = 2, total = 10))
        assertEquals("Title 1 of 5", accessiblePosterLabel(title = "", rowTitle = "", index = 0, total = 5))
        assertEquals("Open title", accessiblePosterLabel(title = "", rowTitle = "", index = -1, total = 0))
    }

    @Test
    fun heroAutoRotationRespectsFocusScrollAndTalkBack() {
        assertTrue(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = false, topBarHasFocus = false, firstVisibleItemIndex = 0, talkBackEnabled = false))
        assertFalse(shouldAutoRotateHero(slideCount = 1, heroCtaFocused = false, topBarHasFocus = false, firstVisibleItemIndex = 0, talkBackEnabled = false))
        assertFalse(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = true, topBarHasFocus = false, firstVisibleItemIndex = 0, talkBackEnabled = false))
        assertFalse(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = false, topBarHasFocus = true, firstVisibleItemIndex = 0, talkBackEnabled = false))
        assertFalse(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = false, topBarHasFocus = false, firstVisibleItemIndex = 2, talkBackEnabled = false))
        assertFalse(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = false, topBarHasFocus = false, firstVisibleItemIndex = 0, talkBackEnabled = true))
        assertFalse(shouldAutoRotateHero(slideCount = 4, heroCtaFocused = false, topBarHasFocus = false, firstVisibleItemIndex = 0, talkBackEnabled = false, userHasInteracted = true))
    }

    @Test
    fun audioLanguagesMatchPhoneListIncludingJapanese() {
        assertEquals(12, TV_AUDIO_LANGUAGE_OPTIONS.size)
        assertTrue(TV_AUDIO_LANGUAGE_OPTIONS.any { it.first == "ja" && it.second == "Japanese" })
        assertEquals("" to "Default", TV_AUDIO_LANGUAGE_OPTIONS.first())
    }

    @Test
    fun friendlyTvErrorHidesRawUrlsAndHttpErrors() {
        val fallback = "This source isn't responding. Try again."
        assertEquals(fallback, friendlyTvError(RuntimeException("HTTP 403 Forbidden: https://cdn.example/x.m3u8"), fallback))
        assertEquals(fallback, friendlyTvError(RuntimeException("Invalid OTP token"), fallback))
        assertEquals("Couldn't connect. Check your internet and try again.", friendlyTvError(IOException("timeout"), fallback))
        assertEquals("Nothing released yet.", friendlyTvError(RuntimeException("Nothing released yet."), fallback))
    }

    @Test
    fun partialSearchFailureMessageFormatsFailedPlatforms() {
        assertEquals(null, partialSearchFailureMessage(emptySet()))
        assertEquals("Couldn't check Hotstar.", partialSearchFailureMessage(setOf(Ott.HS)))
        assertEquals("Couldn't check Netflix, Hotstar.", partialSearchFailureMessage(setOf(Ott.NF, Ott.HS)))
    }

    @Test
    fun previousEpisodeInListResolvesPriorItemSafely() {
        val eps = listOf(
            EpisodeItem("e1", 1, "Pilot", "", "42m", ""),
            EpisodeItem("e2", 2, "Second", "", "44m", ""),
            EpisodeItem("e3", 3, "Third", "", "45m", ""),
        )
        assertEquals(null, previousEpisodeInList(eps, "e1", 1))
        assertEquals("e1", previousEpisodeInList(eps, "e2", 2)?.id)
        assertEquals("e2", previousEpisodeInList(eps, "unknown", 3)?.id)
        assertEquals(null, previousEpisodeInList(emptyList(), "e2", 2))
    }

    @Test
    fun doubleBackExitWindowValidatesBounds() {
        assertFalse(isWithinDoubleBackWindow(lastBackAtMs = 0L, nowMs = 1_000L))
        assertTrue(isWithinDoubleBackWindow(lastBackAtMs = 10_000L, nowMs = 11_500L))
        assertTrue(isWithinDoubleBackWindow(lastBackAtMs = 10_000L, nowMs = 12_500L))
        assertFalse(isWithinDoubleBackWindow(lastBackAtMs = 10_000L, nowMs = 12_501L))
    }

    @Test
    fun motionDurationsUseConfiguredTimingAndZeroWhenDisabled() {
        assertEquals(180, TvMotion.NAV_ENTER_MS)
        assertTrue(TvMotion.NAV_EXIT_MS in 120..140)
        assertTrue(TvMotion.DIALOG_EXIT_MS in 120..140)
        assertTrue(TvMotion.DRAWER_EXIT_MS in 120..140)
        assertTrue(TvMotion.OVERLAY_EXIT_MS in 120..140)
        assertEquals(180, motionDurationMs(enabled = true, durationMs = TvMotion.NAV_ENTER_MS))
        assertEquals(0, motionDurationMs(enabled = false, durationMs = TvMotion.NAV_ENTER_MS))
        assertEquals(130, motionDurationMs(enabled = true, durationMs = TvMotion.DIALOG_EXIT_MS))
        assertEquals(0, motionDurationMs(enabled = false, durationMs = TvMotion.DIALOG_EXIT_MS))
    }
}
