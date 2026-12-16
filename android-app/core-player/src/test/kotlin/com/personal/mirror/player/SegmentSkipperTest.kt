package com.personal.mirror.player

import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.SkipRange
import com.personal.mirror.data.api.SkipRanges
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentSkipperTest {
    private val sampleRanges = SkipRanges(
        intro = SkipRange(15_000L, 105_000L, "provider"),
        outro = SkipRange(1_320_000L, 1_410_000L, "aniskip"),
    )
    private val durMs = 1_440_000L

    @Test
    fun manualPromptSkipAndDismissLifecycle() {
        val skipper = SegmentSkipper()
        skipper.load("1:sub:1", sampleRanges, introMode = SkipMode.MANUAL, outroMode = SkipMode.MANUAL)

        assertNull(skipper.activePrompt(10_000L, durMs))
        assertEquals(SkipSegmentKind.INTRO, skipper.activePrompt(20_000L, durMs))
        assertFalse(skipper.shouldAutoSkip(SkipSegmentKind.INTRO))

        // Skipping jumps to endMs and marks handled
        assertEquals(105_000L, skipper.skip(20_000L, durMs))
        assertNull(skipper.activePrompt(105_000L, durMs))

        // Outro prompt can be dismissed without seeking
        assertEquals(SkipSegmentKind.OUTRO, skipper.activePrompt(1_330_000L, durMs))
        skipper.dismiss(SkipSegmentKind.OUTRO)
        assertNull(skipper.activePrompt(1_335_000L, durMs))
    }

    @Test
    fun autoSkipFiresOnceAndRespectsManualSeekIntoIntro() {
        val skipper = SegmentSkipper()
        skipper.load("1:sub:1", sampleRanges, introMode = SkipMode.AUTO, outroMode = SkipMode.OFF)

        assertTrue(skipper.shouldAutoSkip(SkipSegmentKind.INTRO))
        assertEquals(105_000L, skipper.skip(SkipSegmentKind.INTRO, 20_000L, durMs))
        assertFalse(skipper.shouldAutoSkip(SkipSegmentKind.INTRO))
        assertNull(skipper.activePrompt(1_330_000L, durMs)) // Outro is OFF

        // New episode resets handled/dismissed state
        skipper.load("1:sub:2", sampleRanges, introMode = SkipMode.AUTO, outroMode = SkipMode.AUTO)
        assertTrue(skipper.shouldAutoSkip(SkipSegmentKind.INTRO))

        // Manually seeking into intro suppresses auto-skip for that segment
        skipper.manualSeek(30_000L, durMs)
        assertFalse(skipper.shouldAutoSkip(SkipSegmentKind.INTRO))
    }

    @Test
    fun parsesAssSubtitlesAndMergesExternalTracksAndHeaders() {
        val ass = """
            [Script Info]
            Title: Test
            [Events]
            Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
            Dialogue: 0,0:00:10.00,0:00:14.50,Default,,0,0,0,,{\i1}See you space cowboy...{\i0}
            Dialogue: 0,0:00:15.00,0:00:18.25,Default,,0,0,0,,First line\NSecond line
        """.trimIndent()
        val cues = WebVttParser.parseSubtitles(ass)
        assertEquals(2, cues.size)
        assertEquals(listOf("See you space cowboy..."), WebVttParser.activeCuesAt(cues, 12_000L))
        assertEquals(listOf("First line\nSecond line"), WebVttParser.activeCuesAt(cues, 16_000L))

        val spec = ExternalSubtitleSpec(
            url = "https://cdn.example.com/en.ass",
            label = "English",
            language = "en",
            isDefault = true,
        )
        val merged = ExternalSubtitleTrack.mergeUnique(
            listOf(spec),
            listOf(
                ExternalSubtitleTrack("hls_0", "English", "en", "https://cdn.example.com/en.ass", false),
                ExternalSubtitleTrack("hls_1", "Japanese", "ja", "https://cdn.example.com/ja.vtt", false),
            ),
        )
        assertEquals(2, merged.size)
        assertTrue(merged[0].isDefault)

        val headers = StreamingConfig.buildStreamHeaders(
            referer = "https://provider.example/",
            extraHeaders = mapOf("Authorization" to "Bearer abc", "Referer" to "https://override.example/"),
        )
        assertEquals("Bearer abc", headers["Authorization"])
        assertEquals("https://override.example/", headers["Referer"])
        assertTrue(StreamingConfig.isHlsStream("https://cdn.example/video.m3u8", ""))
        assertFalse(StreamingConfig.isHlsStream("https://cdn.example/video.mp4", "video/mp4"))
    }
}
