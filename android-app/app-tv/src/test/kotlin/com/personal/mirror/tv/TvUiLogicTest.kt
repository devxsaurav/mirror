package com.personal.mirror.tv

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.tv.remote.TvCastController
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
}
