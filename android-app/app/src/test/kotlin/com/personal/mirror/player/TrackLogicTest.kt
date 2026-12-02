package com.personal.mirror.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackLogicTest {
    @Test
    fun cleansNetMirrorNumberedLabels() {
        assertEquals("Hindi", TrackLogic.cleanTrackLabel("1. Hindi", "hin"))
        assertEquals("English", TrackLogic.cleanTrackLabel("[2] English", "eng"))
        assertEquals("Tamil", TrackLogic.cleanTrackLabel("", "ta"))
        assertEquals("English", TrackLogic.cleanTrackLabel("", "en-us.[CC]"))
        assertEquals("Unknown", TrackLogic.cleanTrackLabel(null, "und"))
    }

    @Test
    fun matchesLanguagesAcrossOtts() {
        assertTrue(TrackLogic.matchesLanguage("en-us.[CC]", "English [CC]", "en"))
        assertTrue(TrackLogic.matchesLanguage("en", "English", "en-us.[CC]"))
        assertTrue(TrackLogic.matchesLanguage("hi-in", "हिन्दी", "hin"))
        assertFalse(TrackLogic.matchesLanguage("ta", "Tamil", "en"))
    }

    @Test
    fun parsesCueHtmlFormatting() {
        val spans = TrackLogic.parseCueSpans("Hello <i>world</i> &amp; <b>friends</b>")
        assertEquals(4, spans.size)
        assertEquals("Hello ", spans[0].text)
        assertFalse(spans[0].italic)
        assertEquals("world", spans[1].text)
        assertTrue(spans[1].italic)
        assertEquals(" & ", spans[2].text)
        assertEquals("friends", spans[3].text)
        assertTrue(spans[3].bold)
    }

    @Test
    fun formatsTimestampsAndRemaining() {
        assertEquals("00:00", TrackLogic.formatTimeMs(0))
        assertEquals("04:05", TrackLogic.formatTimeMs(245_000))
        assertEquals("1:02:03", TrackLogic.formatTimeMs(3_723_000))
        assertEquals("+01:30", TrackLogic.formatDeltaMs(90_000))
        assertEquals("−00:15", TrackLogic.formatDeltaMs(-15_000))
        assertEquals("18m left", TrackLogic.remainingLabel(12 * 60_000L, 30 * 60_000L))
        assertEquals("1h 12m left", TrackLogic.remainingLabel(0L, 72 * 60_000L))
        assertEquals("<1m left", TrackLogic.remainingLabel(59 * 60_000L, 59 * 60_000L + 30_000L))
    }

    @Test
    fun detectsCompletionThreshold() {
        assertFalse(TrackLogic.isCompleted(500_000L, 1_000_000L))
        assertTrue(TrackLogic.isCompleted(950_000L, 1_000_000L))
        assertTrue(TrackLogic.isCompleted(3_580_000L, 3_600_000L))
    }
}
