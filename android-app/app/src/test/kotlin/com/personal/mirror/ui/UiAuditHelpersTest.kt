package com.personal.mirror.ui

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.MobileAppPrefs
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.remainingTimeLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiAuditHelpersTest {

    @Test
    fun communityHomeCardShowsOnlyAfterThirdPlaybackAndUntilDismissed() {
        assertFalse(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 0, dismissed = false))
        assertFalse(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 1, dismissed = false))
        assertFalse(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 2, dismissed = false))
        assertTrue(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 3, dismissed = false))
        assertTrue(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 7, dismissed = false))
        assertFalse(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 3, dismissed = true))
        assertFalse(MobileAppPrefs.shouldShowCommunityHomeCard(completedCount = 10, dismissed = true))
    }

    @Test
    fun friendlyErrorMessageHidesRawHttpAndTechnicalTerms() {
        assertEquals(
            "This source isn't responding. Try again.",
            friendlyErrorMessage("Playback failed: HTTP 403 Forbidden: https://example.com/secret"),
        )
        assertEquals(
            "This title isn't available from this source right now.",
            friendlyErrorMessage("HTTP 404 Not Found"),
        )
        assertEquals(
            "Can't connect right now. Check your internet connection and try again.",
            friendlyErrorMessage("java.net.UnknownHostException: api.example.com"),
        )
        assertEquals(
            "That took too long. Check your connection and try again.",
            friendlyErrorMessage("Socket timed out after 10000ms"),
        )
        assertEquals(
            "This source isn't responding. Try again.",
            friendlyErrorMessage("https://cdn.example.com/stream.m3u8 failed"),
        )
        val sanitized = friendlyErrorMessage("Invalid OTP token for NetMirror session")
        assertFalse(sanitized.contains("OTP", ignoreCase = true))
        assertFalse(sanitized.contains("token", ignoreCase = true))
        assertFalse(sanitized.contains("NetMirror", ignoreCase = true))
        assertFalse(sanitized.contains("session", ignoreCase = true))
    }

    @Test
    fun remainingTimeLabelRoundsUpToMinutes() {
        assertEquals("", remainingTimeLabel(0L, 0L))
        assertEquals("1 min left", remainingTimeLabel(59_000L, 60_000L))
        assertEquals("42 min left", remainingTimeLabel(18 * 60_000L, 60 * 60_000L))
        assertEquals("60 min left", remainingTimeLabel(0L, 60 * 60_000L))
        assertEquals("75 min left", remainingTimeLabel(0L, 75 * 60_000L))
    }

    @Test
    fun needsOtpVerificationMatchesNewAndLegacyMessages() {
        val base = DownloadEntry(
            ott = Ott.NF,
            contentId = "1",
            titleId = "1",
            title = "Test",
            isSeries = false,
            poster = "",
            backdrop = "",
            status = DownloadStatus.PAUSED,
        )
        assertTrue(base.copy(errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR).needsOtpVerification)
        assertTrue(base.copy(errorMessage = "Session expired · Tap to verify").needsOtpVerification)
        assertTrue(base.copy(errorMessage = "OTP required").needsOtpVerification)
        assertTrue(base.copy(errorMessage = "Stream token expired (HTTP 403)").needsOtpVerification)
        assertFalse(base.copy(errorMessage = "Disk full").needsOtpVerification)
    }
}
