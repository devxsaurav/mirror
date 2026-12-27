package com.personal.mirror.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackPressureTest {
    @Test
    fun capDropsWhileAnyPlayerBuffers() {
        val a = Any()
        val b = Any()
        assertEquals(24, PlaybackPressure.downloadCap())
        PlaybackPressure.report(a, true)
        PlaybackPressure.report(b, true)
        assertEquals(4, PlaybackPressure.downloadCap())
        PlaybackPressure.release(a)
        assertEquals(4, PlaybackPressure.downloadCap())
        PlaybackPressure.report(b, false)
        assertEquals(24, PlaybackPressure.downloadCap())
    }
}
