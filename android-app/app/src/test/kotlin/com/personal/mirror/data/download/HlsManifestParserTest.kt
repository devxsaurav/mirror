package com.personal.mirror.data.download

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HlsManifestParserTest {
    private val sampleMaster = """
        #EXTM3U
        #EXT-X-VERSION:3
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="eng",NAME="[1] English",DEFAULT=YES,AUTOSELECT=YES,URI="https://cdn.example.com/a/en.m3u8?in=tok1"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aac",LANGUAGE="hin",NAME="[2] Hindi",DEFAULT=NO,AUTOSELECT=YES,URI="https://cdn.example.com/a/hi.m3u8?in=tok1"
        #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="subs",NAME="English [CC]",DEFAULT=YES,LANGUAGE="en-us.[CC]",URI="https://subs.example.com/en-us.[CC].m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=4800000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="aac",SUBTITLES="subs"
        1080p/index.m3u8?in=tok1
        #EXT-X-STREAM-INF:BANDWIDTH=2400000,RESOLUTION=1280x720,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="aac",SUBTITLES="subs"
        720p/index.m3u8?in=tok1
        #EXT-X-STREAM-INF:BANDWIDTH=950000,RESOLUTION=854x480,CODECS="avc1.4d401e,mp4a.40.2",AUDIO="aac",SUBTITLES="subs"
        480p/index.m3u8?in=tok1
    """.trimIndent()

    @Test
    fun parsesMasterVariantsAudioAndSubtitles() {
        val master = HlsManifestParser.parseMaster(sampleMaster, "https://cdn.example.com/hls/master.m3u8?in=tok1")
        assertFalse(master.isDirectMediaPlaylist)
        assertEquals(3, master.variants.size)
        assertEquals(1080, master.variants[0].height)
        assertEquals(720, master.variants[1].height)
        assertEquals(480, master.variants[2].height)
        assertEquals("https://cdn.example.com/hls/720p/index.m3u8?in=tok1", master.variants[1].url)

        assertEquals(2, master.audioTracks.size)
        assertEquals("English", master.audioTracks[0].label)
        assertEquals("Hindi", master.audioTracks[1].label)

        assertEquals(1, master.subtitleTracks.size)
        assertEquals("https://subs.example.com/en-us.%5BCC%5D.m3u8", master.subtitleTracks[0].playlistUrl)
    }

    @Test
    fun selectsVariantAndAudioByPreference() {
        val master = HlsManifestParser.parseMaster(sampleMaster, "https://cdn.example.com/hls/master.m3u8")

        assertEquals(1080, HlsManifestParser.selectVariant(master.variants, 9999)?.height)
        assertEquals(720, HlsManifestParser.selectVariant(master.variants, 720)?.height)
        assertEquals(480, HlsManifestParser.selectVariant(master.variants, 360)?.height)

        val hiAudio = HlsManifestParser.selectAudio(master.audioTracks, "aac", "hi")
        assertNotNull(hiAudio)
        assertEquals("Hindi", hiAudio!!.label)

        val defaultAudio = HlsManifestParser.selectAudio(master.audioTracks, "aac", "fr")
        assertEquals("English", defaultAudio?.label)
    }

    @Test
    fun selectsAllAudioTracksWithPreferredFirstAndWritesMultiAudioMaster() {
        val master = HlsManifestParser.parseMaster(sampleMaster, "https://cdn.example.com/hls/master.m3u8")
        val all = HlsManifestParser.selectAllAudio(master.audioTracks, "aac", "hi")
        assertEquals(2, all.size)
        assertEquals("Hindi", all[0].label)
        assertTrue(all[0].isDefault)
        assertEquals("English", all[1].label)
        assertFalse(all[1].isDefault)

        val localMaster = HlsManifestParser.rewriteLocalMasterPlaylist(
            variant = master.variants.first(),
            videoPlaylistName = "video.m3u8",
            audioEntries = listOf(all[0] to "audio_0.m3u8", all[1] to "audio_1.m3u8"),
        )
        assertTrue(localMaster.contains("NAME=\"Hindi\",LANGUAGE=\"hin\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_0.m3u8\""))
        assertTrue(localMaster.contains("NAME=\"English\",LANGUAGE=\"eng\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_1.m3u8\""))
        assertTrue(localMaster.contains("AUDIO=\"audio\""))

        // Duplicate track labels and multiple isDefault flags must be disambiguated per RFC 8216
        val dupMaster = HlsManifestParser.rewriteLocalMasterPlaylist(
            variant = master.variants.first(),
            videoPlaylistName = "video.m3u8",
            audioEntries = listOf(
                all[1].copy(isDefault = true) to "audio_0.m3u8",
                all[1].copy(isDefault = true) to "audio_1.m3u8",
            ),
        )
        assertTrue(dupMaster.contains("NAME=\"English\",LANGUAGE=\"eng\",DEFAULT=YES,AUTOSELECT=YES,URI=\"audio_0.m3u8\""))
        assertTrue(dupMaster.contains("NAME=\"English (2)\",LANGUAGE=\"eng\",DEFAULT=NO,AUTOSELECT=YES,URI=\"audio_1.m3u8\""))
    }

    @Test
    fun parsesMediaPlaylistWithDisguisedSegmentsEncryptionAndDiscontinuity() {
        val media = """
            #EXTM3U
            #EXT-X-VERSION:4
            #EXT-X-TARGETDURATION:6
            #EXT-X-MEDIA-SEQUENCE:10
            #EXT-X-MAP:URI="init.mp4"
            #EXT-X-KEY:METHOD=AES-128,URI="key.bin",IV=0x0000000000000000000000000000000A
            #EXTINF:5.500,
            chunk_000.woff2?in=abc
            #EXT-X-DISCONTINUITY
            #EXTINF:4.500,
            chunk_001.jpg?in=abc
            #EXT-X-ENDLIST
        """.trimIndent()

        val parsed = HlsManifestParser.parseMediaPlaylist(media, "https://cdn.example.com/hls/720p/index.m3u8")
        assertEquals(10L, parsed.mediaSequenceStart)
        assertEquals(6, parsed.targetDurationSec)
        assertEquals("https://cdn.example.com/hls/720p/init.mp4", parsed.initMapUrl)
        assertEquals(2, parsed.segments.size)
        assertEquals(10.0, parsed.totalDurationSec, 0.01)

        assertEquals("AES-128", parsed.segments[0].keyMethod)
        assertEquals("https://cdn.example.com/hls/720p/key.bin", parsed.segments[0].keyUri)
        assertEquals("https://cdn.example.com/hls/720p/chunk_000.woff2?in=abc", parsed.segments[0].url)
        assertFalse(parsed.segments[0].discontinuityBefore)
        assertTrue(parsed.segments[1].discontinuityBefore)
        assertEquals(11L, parsed.segments[1].mediaSequence)

        val rewritten = HlsManifestParser.rewriteLocalMediaPlaylist(
            playlist = parsed,
            localSegmentNames = listOf("v_00000.ts", "v_00001.ts"),
            localInitMapName = "v_init.mp4",
        )
        assertTrue(rewritten.contains("#EXT-X-MAP:URI=\"v_init.mp4\""))
        assertTrue(rewritten.contains("v_00000.ts"))
        assertTrue(rewritten.contains("#EXT-X-DISCONTINUITY"))
        assertTrue(rewritten.contains("v_00001.ts"))
        assertFalse(rewritten.contains("#EXT-X-KEY"))
    }

    @Test
    fun convertsVttToSrtCleanly() {
        val vtt = """
            WEBVTT

            00:01:02.345 --> 00:01:05.678
            Hello offline world!
        """.trimIndent()
        val srt = HlsManifestParser.convertVttToSrt(vtt)
        assertTrue(srt.contains("1\n00:01:02,345 --> 00:01:05,678\nHello offline world!"))
    }

    @Test
    fun buildsSafePublicFileNamesAndFolders() {
        assertEquals(
            "Movies/Mirror/Stranger Things",
            HlsManifestParser.buildPublicRelativeDir("Stranger: Things?", isSeries = true),
        )
        assertEquals(
            "Movies/Mirror",
            HlsManifestParser.buildPublicRelativeDir("Inception", isSeries = false),
        )
        assertEquals(
            "S01E02 - The Vanishing (720p)",
            HlsManifestParser.buildPublicMediaBaseName(
                title = "Stranger Things",
                isSeries = true,
                seasonNum = 1,
                episodeNum = 2,
                episodeTitle = "The Vanishing",
                qualityHeight = 720,
            ),
        )
        assertEquals(
            "Inception (1080p)",
            HlsManifestParser.buildPublicMediaBaseName(
                title = "Inception",
                isSeries = false,
                seasonNum = 0,
                episodeNum = 0,
                episodeTitle = "",
                qualityHeight = 1080,
            ),
        )
    }

    @Test
    fun estimatesReasonableDownloadSize() {
        // 2.4 Mbps video + 128 kbps audio for 1 hour (~3600s) at ~78% avg bitrate -> ~885 MB
        val bytes = HlsManifestParser.estimateSizeBytes(
            videoBandwidthBps = 2_400_000L,
            durationSec = 3600.0,
            hasSeparateAudio = true,
        )
        assertTrue("Expected > 700 MB, got $bytes", bytes > 700_000_000L)
        assertTrue("Expected < 1.1 GB, got $bytes", bytes < 1_100_000_000L)
    }
}
