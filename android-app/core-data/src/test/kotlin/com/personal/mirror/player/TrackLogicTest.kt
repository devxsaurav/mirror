package com.personal.mirror.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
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
        assertEquals("18 min left", TrackLogic.remainingLabel(12 * 60_000L, 30 * 60_000L))
        assertEquals("72 min left", TrackLogic.remainingLabel(0L, 72 * 60_000L))
        assertEquals("1 min left", TrackLogic.remainingLabel(59 * 60_000L, 59 * 60_000L + 30_000L))
    }

    @Test
    fun detectsCompletionThreshold() {
        assertFalse(TrackLogic.isCompleted(500_000L, 1_000_000L))
        assertTrue(TrackLogic.isCompleted(950_000L, 1_000_000L))
        assertTrue(TrackLogic.isCompleted(3_580_000L, 3_600_000L))
    }

    @Test
    fun normalizesCinemaAndPortraitResolutionsToStandardTiers() {
        assertEquals(2160, TrackLogic.effectiveQualityHeight(3840, 1600))
        assertEquals(1080, TrackLogic.effectiveQualityHeight(1920, 816))
        assertEquals(1080, TrackLogic.effectiveQualityHeight(1920, 1080))
        assertEquals(720, TrackLogic.effectiveQualityHeight(1280, 544))
        assertEquals(720, TrackLogic.effectiveQualityHeight(1280, 720))
        assertEquals(720, TrackLogic.effectiveQualityHeight(720, 1280))
        assertEquals(480, TrackLogic.effectiveQualityHeight(854, 360))
        assertEquals(360, TrackLogic.effectiveQualityHeight(640, 272))
        assertEquals(0, TrackLogic.effectiveQualityHeight(-1, -1))
    }

    @Test
    fun buildsQualityOptionsForLetterboxedAndBitrateOnlyStreams() {
        // NetMirror cinema movie variants (1920x816 & 1280x544)
        val cinema = listOf(
            VideoTrackCandidate(0, 0, width = 1280, height = 544, bitrate = 600_000, supported = true),
            VideoTrackCandidate(0, 1, width = 1920, height = 816, bitrate = 1_200_000, supported = true),
        )
        val autoOpts = TrackLogic.buildVideoQualityOptions(cinema, overriddenTrack = null)
        assertEquals(2, autoOpts.size)
        assertEquals("1080p", autoOpts[0].label)
        assertEquals(1080, autoOpts[0].height)
        assertEquals("1.2 Mbps", autoOpts[0].subtitle)
        assertFalse(autoOpts[0].selected)
        assertEquals("720p", autoOpts[1].label)
        assertEquals(720, autoOpts[1].height)
        assertEquals("600 kbps", autoOpts[1].subtitle)
        assertFalse(autoOpts[1].selected)

        // Manual override selects only the overridden track immediately
        val lockedOpts = TrackLogic.buildVideoQualityOptions(cinema, overriddenTrack = 0 to 0)
        assertFalse(lockedOpts[0].selected)
        assertTrue(lockedOpts[1].selected)

        // HLS master playlist omitting RESOLUTION (width = -1, height = -1)
        val bitrateOnly = listOf(
            VideoTrackCandidate(0, 0, width = -1, height = -1, bitrate = 650_000, supported = true),
            VideoTrackCandidate(0, 1, width = -1, height = -1, bitrate = 2_100_000, supported = true),
        )
        val bitrateOpts = TrackLogic.buildVideoQualityOptions(bitrateOnly, overriddenTrack = 0 to 1)
        assertEquals(2, bitrateOpts.size)
        assertEquals("2100 kbps", bitrateOpts[0].label)
        assertEquals("", bitrateOpts[0].subtitle)
        assertTrue(bitrateOpts[0].selected)
        assertEquals("650 kbps", bitrateOpts[1].label)
        assertFalse(bitrateOpts[1].selected)
    }

    @Test
    fun picksBestVideoTrackForSavedQualityPreference() {
        val options = TrackLogic.buildVideoQualityOptions(
            listOf(
                VideoTrackCandidate(0, 0, width = 1280, height = 544, bitrate = 600_000, supported = true),
                VideoTrackCandidate(0, 1, width = 1920, height = 816, bitrate = 1_200_000, supported = true),
            ),
        )
        assertNull(TrackLogic.pickVideoTrackForPreference(options, 0))
        assertEquals(1080, TrackLogic.pickVideoTrackForPreference(options, 9999)?.height)
        assertEquals(1080, TrackLogic.pickVideoTrackForPreference(options, 1080)?.height)
        assertEquals(720, TrackLogic.pickVideoTrackForPreference(options, 720)?.height)
        assertEquals(720, TrackLogic.pickVideoTrackForPreference(options, 480)?.height)

        // Legacy saved raw letterboxed height (e.g., 816) gracefully selects 720p without failing
        assertEquals(720, TrackLogic.pickVideoTrackForPreference(options, 816)?.height)
        assertEquals("Auto", TrackLogic.qualityPrefLabel(0))
        assertEquals("Best", TrackLogic.qualityPrefLabel(9999))
        assertEquals("1080p", TrackLogic.qualityPrefLabel(1080))
    }

    @Test
    fun subtitleAppearanceEnumsExposeLabelsValuesAndFallback() {
        assertEquals(
            listOf(SubtitlePosition.BOTTOM, SubtitlePosition.LOWER, SubtitlePosition.CENTER, SubtitlePosition.TOP),
            SubtitlePosition.entries,
        )
        assertEquals("Raised", SubtitlePosition.LOWER.label)
        assertEquals(SubtitlePosition.LOWER, SubtitlePosition.fromCode("LOWER"))
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePosition.fromCode("unknown"))
        assertEquals(SubtitlePosition.BOTTOM, SubtitlePosition.fromCode(null))

        assertEquals(
            listOf(SubtitleWeight.LIGHT, SubtitleWeight.REGULAR, SubtitleWeight.MEDIUM, SubtitleWeight.BOLD),
            SubtitleWeight.entries,
        )
        assertEquals(listOf(300, 400, 500, 700), SubtitleWeight.entries.map { it.value })
        assertEquals(SubtitleWeight.BOLD, SubtitleWeight.fromCode("Bold"))
        assertEquals(SubtitleWeight.MEDIUM, SubtitleWeight.fromCode("invalid"))
        assertEquals(SubtitleWeight.MEDIUM, SubtitleWeight.fromCode(null))

        assertEquals(
            listOf(SubtitleColor.WHITE, SubtitleColor.YELLOW, SubtitleColor.CYAN, SubtitleColor.GREEN),
            SubtitleColor.entries,
        )
        assertTrue(SubtitleColor.entries.all { it.argb ushr 24 == 0xFFL })
        assertEquals(SubtitleColor.entries.size, SubtitleColor.entries.map { it.argb }.toSet().size)
        assertEquals(SubtitleColor.CYAN, SubtitleColor.fromCode("CYAN"))
        assertEquals(SubtitleColor.WHITE, SubtitleColor.fromCode("magenta"))
        assertEquals(SubtitleColor.WHITE, SubtitleColor.fromCode(null))

        assertEquals(
            listOf(SubtitleFont.SANS, SubtitleFont.SERIF, SubtitleFont.MONO),
            SubtitleFont.entries,
        )
        assertEquals(SubtitleFont.MONO, SubtitleFont.fromCode("Mono"))
        assertEquals(SubtitleFont.SANS, SubtitleFont.fromCode("comic"))
        assertEquals(SubtitleFont.SANS, SubtitleFont.fromCode(null))
    }

    @Test
    fun resetSubtitleAppearanceResetsOnlySixAppearanceFields() {
        val defaults = TrackPrefs()
        assertEquals(SubtitleSize.MEDIUM, defaults.subtitleSize)
        assertEquals(SubtitleStyle.SHADOW, defaults.subtitleStyle)
        assertEquals(SubtitlePosition.BOTTOM, defaults.subtitlePosition)
        assertEquals(SubtitleWeight.MEDIUM, defaults.subtitleWeight)
        assertEquals(SubtitleColor.WHITE, defaults.subtitleColor)
        assertEquals(SubtitleFont.SANS, defaults.subtitleFont)
        assertNull(defaults.customSubtitleColor)
        assertEquals(SubtitleColor.WHITE.argb, defaults.subtitleArgb)

        val custom = TrackPrefs(
            audioLang = "hi",
            subtitleLang = "en",
            maxHeight = 720,
            playbackSpeed = 1.5f,
            autoNext = false,
            subtitleSize = SubtitleSize.LARGE,
            subtitleStyle = SubtitleStyle.BOX,
            introSkipMode = SkipMode.AUTO,
            outroSkipMode = SkipMode.OFF,
            subtitlePosition = SubtitlePosition.TOP,
            subtitleWeight = SubtitleWeight.BOLD,
            subtitleColor = SubtitleColor.YELLOW,
            subtitleFont = SubtitleFont.MONO,
            customSubtitleColor = 0xFFFF8800L,
        )

        val reset = custom.resetSubtitleAppearance()
        assertEquals("hi", reset.audioLang)
        assertEquals("en", reset.subtitleLang)
        assertEquals(720, reset.maxHeight)
        assertEquals(1.5f, reset.playbackSpeed, 0f)
        assertFalse(reset.autoNext)
        assertEquals(SkipMode.AUTO, reset.introSkipMode)
        assertEquals(SkipMode.OFF, reset.outroSkipMode)

        assertEquals(SubtitleSize.MEDIUM, reset.subtitleSize)
        assertEquals(SubtitleStyle.SHADOW, reset.subtitleStyle)
        assertEquals(SubtitlePosition.BOTTOM, reset.subtitlePosition)
        assertEquals(SubtitleWeight.MEDIUM, reset.subtitleWeight)
        assertEquals(SubtitleColor.WHITE, reset.subtitleColor)
        assertEquals(SubtitleFont.SANS, reset.subtitleFont)
        assertNull(reset.customSubtitleColor)
        assertEquals(SubtitleColor.WHITE.argb, reset.subtitleArgb)
    }

    @Test
    fun subtitleArgbPrefersOpaqueCustomColorAndFallsBackToPreset() {
        assertEquals(
            SubtitleColor.CYAN.argb,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = null).subtitleArgb,
        )
        assertEquals(
            0xFFFF6D00L,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0xFFFF6D00L).subtitleArgb,
        )
        assertEquals(
            0xFF000000L,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0xFF000000L).subtitleArgb,
        )
        assertEquals(
            0xFFFFFFFFL,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0xFFFFFFFFL).subtitleArgb,
        )
        assertEquals(
            SubtitleColor.CYAN.argb,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0x80FF6D00L).subtitleArgb,
        )
        assertEquals(
            SubtitleColor.CYAN.argb,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0x00FF6D00L).subtitleArgb,
        )
        assertEquals(
            SubtitleColor.CYAN.argb,
            TrackPrefs(subtitleColor = SubtitleColor.CYAN, customSubtitleColor = 0x1FFFF6D00L).subtitleArgb,
        )
    }
}
