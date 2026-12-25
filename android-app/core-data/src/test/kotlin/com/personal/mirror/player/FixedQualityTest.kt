package com.personal.mirror.player

import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.StreamVariant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class FixedQualityTest {
    private val stream = StreamInfo(
        url = "u1080",
        referer = "",
        height = 1080,
        variants = listOf(1080, 720, 480, 360).map { StreamVariant(it, "u$it") },
    )

    @Test
    fun startsAtWhatTheConnectionCanCarryUnlessTheUserChose() {
        fun at(bps: Long?, preferred: Int? = null) = FixedQuality.start(stream, preferred, bps).url
        assertEquals("u720", at(null))
        assertEquals("u1080", at(8_000_000))
        assertEquals("u720", at(3_000_000))
        assertEquals("u360", at(100_000))
        assertEquals("u480", at(8_000_000, preferred = 480))
        assertEquals("u1080", at(100_000, preferred = 9999))
        val single = stream.copy(variants = emptyList())
        assertSame(single, FixedQuality.start(single, 480, null))
    }

    @Test
    fun stepsDownOneQualityAtATimeAndListsFiles() {
        val mid = FixedQuality.lower(stream)!!
        assertEquals("u720", mid.url)
        assertEquals("u480", FixedQuality.lower(stream, steps = 2)!!.url)
        assertEquals("u360", FixedQuality.lower(stream, steps = 9)!!.url)
        assertNull(FixedQuality.lower(stream.copy(height = 360)))
        assertTrue(FixedQuality.options(mid, auto = true).none { it.selected })
        assertEquals(720, FixedQuality.options(mid, auto = false).single { it.selected }.height)
    }

    @Test
    fun stallsCountOnlyAfterPlaybackStartedAndWithinTheWindow() {
        val t = StallTracker()
        assertEquals(0, t.tick(true, 0))
        assertEquals(0, t.tick(true, 30_000))
        t.tick(false, 31_000)
        t.tick(true, 40_000)
        assertEquals(0, t.tick(true, 47_000))
        assertEquals(2, t.tick(true, 48_000))

        t.reset()
        t.tick(false, 100_000)
        t.onSeek()
        t.tick(true, 101_000)
        assertEquals(0, t.tick(true, 110_000))
        assertEquals(1, t.tick(true, 113_000))
    }
}
