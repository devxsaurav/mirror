package com.personal.mirror.player

import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NextEpisodePreloaderTest {
    private val stream = StreamInfo(url = "https://cdn.example.com/a.m3u8?in=signed", referer = "r")
    private var now = 0L
    private var resolves = 0
    private val preloader = NextEpisodePreloader(TestScope(UnconfinedTestDispatcher())) { now }

    private fun update(key: String?, healthy: Boolean = true, warm: suspend (StreamInfo) -> Unit = {}) =
        preloader.update(key, healthy, { resolves++; stream }, warm)

    @Test
    fun resolvesOnceAndHandsTheStreamOver() {
        update("e2")
        update("e2")
        assertEquals(1, resolves)
        assertEquals(stream, preloader.take("e2"))
        assertNull(preloader.take("e2"))
    }

    @Test
    fun doesNotHandOverAnotherEpisodeOrAStaleUrl() {
        update("e2")
        assertNull(preloader.take("e3"))
        update("e2")
        now += NextEpisodePreloader.MAX_AGE_MS + 1
        assertNull(preloader.take("e2"))
    }

    @Test
    fun unhealthyPlaybackStopsWarmingButKeepsTheStream() {
        var cancelled = false
        val warm: suspend (StreamInfo) -> Unit = {
            try { awaitCancellation() } finally { cancelled = true }
        }
        update("e2", warm = warm)
        update("e2", healthy = false, warm = warm)
        assertTrue(cancelled)
        assertEquals(stream, preloader.take("e2"))
    }

    @Test
    fun droppingTheKeyCancelsAndForgets() {
        var cancelled = false
        update("e2") { try { awaitCancellation() } finally { cancelled = true } }
        update(null)
        assertTrue(cancelled)
        assertNull(preloader.take("e2"))
    }

    @Test
    fun aFailureIsNotRetried() {
        repeat(3) { preloader.update("e2", true, { resolves++; error("no token") }) }
        assertEquals(1, resolves)
    }

    @Test
    fun preparesOnlyNearTheEndWithBufferToSpare() {
        val dur = 1_200_000L
        assertFalse(NextEpisodePreloader.isHealthyNearEnd(600_000, dur, 700_000))
        assertTrue(NextEpisodePreloader.isHealthyNearEnd(1_130_000, dur, 1_160_000))
        assertFalse(NextEpisodePreloader.isHealthyNearEnd(1_130_000, dur, 1_135_000))
        assertTrue(NextEpisodePreloader.isHealthyNearEnd(1_195_000, dur, dur))
    }

    @Test
    fun picksTheVariantPlaybackWouldOpen() {
        val v = listOf(VariantChoice(480, 1_500_000), VariantChoice(720, 3_000_000), VariantChoice(1080, 6_000_000))
        assertEquals(1, pickPreloadVariant(v, null, null))
        assertEquals(2, pickPreloadVariant(v, null, 10_000_000))
        assertEquals(0, pickPreloadVariant(v, null, 500_000))
        assertEquals(0, pickPreloadVariant(v, 480, 10_000_000))
        assertNull(pickPreloadVariant(emptyList(), null, null))
    }

    @Test
    fun expiredLinkIsNeitherWarmedNorHandedOff() {
        val expired = stream.copy(url = "https://cdn.example.com/a.m3u8?exp=1")
        var warmed = false
        preloader.update("e2", true, { expired }, { warmed = true })
        assertFalse(warmed)
        assertNull(preloader.take("e2"))
    }

    @Test
    fun cacheKeysRequireMatchingEpisodeHeadersAndSignature() {
        fun key(ep: String, cookie: String, sig: Int) =
            AnimeMediaKey(ep, "ref", "ua", mapOf("Cookie" to cookie)).key("https://cdn.test/s.ts?sig=$sig")
        assertEquals(key("e1", "a", 1), key("e1", "a", 1))
        assertFalse(key("e1", "a", 1) == key("e2", "a", 1))
        assertFalse(key("e1", "a", 1) == key("e1", "b", 1))
        assertFalse(key("e1", "a", 1) == key("e1", "a", 2))
    }
}
