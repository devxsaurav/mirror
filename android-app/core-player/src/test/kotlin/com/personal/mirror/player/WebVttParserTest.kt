package com.personal.mirror.player

import com.personal.mirror.data.api.Ott
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebVttParserTest {
    @Test
    fun `netmirror subtitles are pulled forward onto the speech and anime is untouched`() {
        val cues = listOf(VttCue(10_000L, 12_000L, "Hi"))
        for (ott in listOf(Ott.NF, Ott.PV, Ott.HS)) {
            val offset = WebVttParser.sourceOffsetMs(ott)
            assertTrue(WebVttParser.activeCuesAt(cues, 9_100L, offset).isEmpty())
            assertEquals(listOf("Hi"), WebVttParser.activeCuesAt(cues, 9_200L, offset))
            assertTrue(WebVttParser.activeCuesAt(cues, 11_300L, offset).isEmpty())
        }
        assertEquals(0L, WebVttParser.sourceOffsetMs(Ott.ANIME))
        assertEquals(0L, WebVttParser.sourceOffsetMs(null))
    }

    @Test
    fun stripsAssFormattingAroundDialogue() {
        val line = """Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\i1}Hello{\i0}!"""
        assertEquals(VttCue(1000, 3000, "Hello!"), WebVttParser.parseAss(line).single())
    }

    @Test
    fun parseAssUsesEventsFormatColumnIndicesAndPreservesCommasInText() {
        val ass = """
            [Script Info]
            Title: Custom Columns

            [V4+ Styles]
            Format: Name, Fontname, PrimaryColour
            Style: Default,Arial,&H00FFFFFF

            [Events]
            Format: Style, Start, End, Text
            Dialogue: Default,0:00:01.50,0:00:04.25,{\i1}First, part{\i0}
        """.trimIndent()

        val cues = WebVttParser.parseSubtitles(ass)
        assertEquals(listOf(VttCue(1_500L, 4_250L, "First, part")), cues)
    }

    @Test
    fun parseAssHandlesFractionalTimestampsAndRejectsMalformed() {
        val ass = """
            [Events]
            Format: Start, End, Text
            Dialogue: 0:00:01,0:00:01.5,Whole and tenths
            Dialogue: 0:00:02.25,0:00:03.456,Centi and milli
            Dialogue: 0:00:04.1239,0:00:05.98765,Sub-milli truncated
            Dialogue: 0:00:06.12é,0:00:08.00,Bad non-ascii fraction
            Dialogue: 0:60:01.00,0:61:00.00,Invalid minutes
        """.trimIndent()

        val cues = WebVttParser.parseAss(ass)
        assertEquals(
            listOf(
                VttCue(1_000L, 1_500L, "Whole and tenths"),
                VttCue(2_250L, 3_456L, "Centi and milli"),
                VttCue(4_123L, 5_987L, "Sub-milli truncated"),
            ),
            cues,
        )
    }

    @Test
    fun parseAssNormalizesBlankLinesForCueSafety() {
        val ass = """
            Dialogue: 0,0:00:01.00,0:00:03.00,Default,,0,0,0,,{\i1}Hello{\i0}\N\NWorld
            Dialogue: 0,0:00:04.00,0:00:06.00,Default,,0,0,0,,Line 1\N  \h  \nLine 2
            Dialogue: 0,0:00:07.00,0:00:09.00,Default,,0,0,0,,{\an8}  \N \h
        """.trimIndent()

        val cues = WebVttParser.parseAss(ass)
        assertEquals(
            listOf(
                VttCue(1_000L, 3_000L, "Hello\nWorld"),
                VttCue(4_000L, 6_000L, "Line 1\nLine 2"),
            ),
            cues,
        )
    }

    @Test
    fun invalidSubtitleRequestsDoNotAbortPlayback() = kotlinx.coroutines.runBlocking {
        val fetcher = SubtitleFetcher(okhttp3.OkHttpClient())
        assertTrue(fetcher.fetchTracksFromMaster("not-a-url", "", "Mirror").isEmpty())
        assertTrue(fetcher.fetchTracksFromMaster("https://example.invalid/", "", "Mirror",
            mapOf("X-Invalid" to "bad\nvalue")).isEmpty())
    }

    @Test
    fun extractsNetflixAndPrimeSubtitlesFromMaster() {
        val master = """
            #EXTM3U
            #EXT-X-VERSION:3
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English  [CC]",DEFAULT=NO,AUTOSELECT=YES,FORCED=NO,LANGUAGE="en-us.[CC]",URI="https://pv.subscdn.top/subs/0M1G8W35/en-us.[CC].m3u8"
            #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="हिन्दी",DEFAULT=NO,AUTOSELECT=YES,FORCED=NO,LANGUAGE="hi-in",URI="https://pv.subscdn.top/subs/0M1G8W35/hi-in.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="eng",NAME="[1] English",DEFAULT=YES,URI="https://cdn/a/0/0.m3u8"
        """.trimIndent()

        val tracks = WebVttParser.parseSubtitleTracksFromMaster(master, "https://tv.imgcdn.kim/newtv/hls/pv/0M1G8W35.m3u8")
        assertEquals(2, tracks.size)
        assertEquals("English  [CC]", tracks[0].label)
        assertEquals("en-us.[CC]", tracks[0].lang)
        assertEquals("https://pv.subscdn.top/subs/0M1G8W35/en-us.%5BCC%5D.m3u8", tracks[0].playlistUrl)
        assertEquals("हिन्दी", tracks[1].label)
    }

    @Test
    fun resolvesRelativeVttSegmentAndParsesCues() {
        val playlist = """
            #EXTM3U
            #EXT-X-TARGETDURATION:99999
            #EXTINF:99999.0,
            en.vtt
            #EXT-X-ENDLIST
        """.trimIndent()
        val segs = WebVttParser.parseSegmentUrlsFromSubtitlePlaylist(playlist, "https://subscdn.top/subs/82813021/en.m3u8")
        assertEquals(listOf("https://subscdn.top/subs/82813021/en.vtt"), segs)

        val vtt = """
            WEBVTT

            1
            00:02:42.458 --> 00:02:43.583
            Don't say a word in there.

            2
            00:55:02.875 --> 00:55:08.708
            He thought taking out Rehman <i>bhai</i>
            would crown him king of Lyari.
        """.trimIndent()

        val cues = WebVttParser.parseVtt(vtt)
        assertEquals(2, cues.size)
        assertEquals(listOf("Don't say a word in there."), WebVttParser.activeCuesAt(cues, 163_000L))
        assertTrue(WebVttParser.activeCuesAt(cues, 165_000L).isEmpty())
        assertEquals(
            listOf("He thought taking out Rehman <i>bhai</i>\nwould crown him king of Lyari."),
            WebVttParser.activeCuesAt(cues, 3_305_000L),
        )
        // Offset shifts cue timing cleanly
        assertTrue(WebVttParser.activeCuesAt(cues, 162_000L, offsetMs = -1_000L).isNotEmpty())
    }
}
