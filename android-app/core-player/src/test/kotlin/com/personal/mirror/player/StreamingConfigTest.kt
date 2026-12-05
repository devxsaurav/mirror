package com.personal.mirror.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Inet4Address
import java.net.InetAddress

class StreamingConfigTest {
    @Test
    fun preferIpv4DnsOrdersIpv4AheadOfIpv6AndKeepsFallback() {
        val v6 = InetAddress.getByName("2606:4700:4700::1111")
        val v4 = InetAddress.getByName("1.1.1.1")
        val sorted = PreferIpv4Dns.sortIpv4First(listOf(v6, v4))

        assertEquals(2, sorted.size)
        assertTrue(sorted[0] is Inet4Address)
        assertEquals(v6, sorted[1])
    }

    @Test
    fun detectsHlsUrlsWithQueryTokens() {
        assertTrue(StreamingConfig.isHlsUrl("https://cdn.example.com/hls/master.m3u8?in=abc123"))
        assertTrue(StreamingConfig.isHlsUrl("https://cdn.example.com/stream/index.M3U8"))
        assertFalse(StreamingConfig.isHlsUrl("https://cdn.example.com/video/movie.mp4?token=1"))
    }

    @Test
    fun cachesMediaSegmentsButBypassesHlsManifests() {
        assertFalse(StreamingConfig.shouldCachePath("/hls/master.m3u8"))
        assertFalse(StreamingConfig.shouldCachePath("/hls/1080p/index.M3U8"))
        assertTrue(StreamingConfig.shouldCachePath("/hls/seg_001.ts"))
        assertTrue(StreamingConfig.shouldCachePath("/hls/seg_001.woff2"))
        assertTrue(StreamingConfig.shouldCachePath("/hls/seg_001.jpg"))
    }

    @Test
    fun tvProfilesUseStrictByteCapsAndDisableDiskSegmentCache() {
        val lowRam = StreamingProfile.resolveTvProfile(isLowRamDevice = true, memoryClassMb = 256)
        assertEquals(StreamingProfile.TvLowRam, lowRam)
        assertEquals(0L, lowRam.mediaCacheBytes)
        assertFalse(lowRam.prioritizeTimeOverSizeThresholds)
        assertTrue(lowRam.targetBufferBytes in (16 * 1024 * 1024)..(32 * 1024 * 1024))
        assertTrue(lowRam.minBufferMs >= 15_000)
        assertEquals(0, lowRam.backBufferMs)

        val smallHeap = StreamingProfile.resolveTvProfile(isLowRamDevice = false, memoryClassMb = 128)
        assertEquals(StreamingProfile.TvLowRam, smallHeap)

        val lowTotalRam = StreamingProfile.resolveTvProfile(isLowRamDevice = false, memoryClassMb = 256, totalRamMb = 1_024L)
        assertEquals(StreamingProfile.TvLowRam, lowTotalRam)

        // 2 GB Android TV boxes frequently report memoryClass=192 MB and should NOT be throttled to TvLowRam.
        val twoGbTv = StreamingProfile.resolveTvProfile(isLowRamDevice = false, memoryClassMb = 192, totalRamMb = 2_048L)
        assertEquals(StreamingProfile.TvStandard, twoGbTv)

        val standardTv = StreamingProfile.resolveTvProfile(isLowRamDevice = false, memoryClassMb = 256)
        assertEquals(StreamingProfile.TvStandard, standardTv)
        assertEquals(0L, standardTv.mediaCacheBytes)
        assertFalse(standardTv.prioritizeTimeOverSizeThresholds)
        assertTrue(standardTv.targetBufferBytes > lowRam.targetBufferBytes)
        assertTrue(standardTv.minBufferMs >= 25_000)
        assertTrue(standardTv.maxBufferMs >= 60_000)
    }

    @Test
    fun resetsGoldfishDecodersOnResolutionChangeOnly() {
        assertTrue(StreamingConfig.needsResolutionChangeCodecReset("c2.goldfish.h264.decoder"))
        assertTrue(StreamingConfig.needsResolutionChangeCodecReset("c2.goldfish.hevc.decoder"))
        assertTrue(StreamingConfig.needsResolutionChangeCodecReset("OMX.goldfish.h264.decoder"))
        assertFalse(StreamingConfig.needsResolutionChangeCodecReset("c2.qti.avc.decoder"))
        assertFalse(StreamingConfig.needsResolutionChangeCodecReset("c2.android.avc.decoder"))
        assertFalse(StreamingConfig.needsResolutionChangeCodecReset(""))
    }
}
