package com.personal.mirror.data.download

import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.ExperimentalCoroutinesApi
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class DownloadBudgetTest {
    @Test
    fun sharesOneCapAndFollowsItWhenPlaybackLowersIt() = runTest {
        var cap = 2
        var running = 0
        var started = 0
        val budget = DownloadBudget { cap }
        val jobs = List(4) {
            launch {
                budget.withPermit {
                    running++
                    started++
                    delay(1_000)
                    running--
                }
            }
        }
        runCurrent()
        assertEquals(2, running)

        cap = 1
        advanceTimeBy(1_200)
        assertEquals(1, running)
        assertEquals(3, started)
        jobs.joinAll()
        assertEquals(4, started)
    }

    @Test
    fun cancellingAHolderFreesItsSlot() = runTest {
        val budget = DownloadBudget { 1 }
        val holder = launch { budget.withPermit { delay(60_000) } }
        runCurrent()
        holder.cancel()
        var ran = false
        launch { budget.withPermit { ran = true } }.join()
        assertTrue(ran)
    }

    @Test
    fun usesACachedSegmentWithoutRequestingIt() = runTest {
        val server = MockWebServer().apply { start() }
        val dir = Files.createTempDirectory("mirror_cache_test").toFile()
        try {
            val url = server.url("/seg.ts?sig=1").toString()
            val cache = SegmentCacheSource { asked, dest ->
                if (asked != com.personal.mirror.player.AnimeMediaKey("e1", "https://net52.cc", "TestAgent", emptyMap()).key(url)) return@SegmentCacheSource null
                dest.writeText("CACHED")
                dest.length()
            }
            val target = dir.resolve("v_00000.ts")
            val bytes = ParallelSegmentDownloader(segmentCache = cache, budget = DownloadBudget { 1 })
                .downloadSegments(
                    initialTasks = listOf(SegmentDownloadTask(0, url, target)),
                    animeEpisode = "e1",
                    initialReferer = "https://net52.cc",
                    userAgent = "TestAgent",
                    concurrency = 1,
                    onProgress = {},
                )
            assertEquals("CACHED", target.readText())
            assertEquals(6L, bytes)
            assertEquals(0, server.requestCount)
        } finally {
            server.shutdown()
            dir.deleteRecursively()
        }
    }

    @Test
    fun addsAnMp4ConnectionOnlyWhileThroughputKeepsImproving() {
        fun add(bps: Long, baseline: Long, connections: Int = 4, limited: Boolean = false) =
            ParallelSegmentDownloader.shouldAddChunkConnection(bps, baseline, connections, limited)
        assertTrue(add(1_000, 0))
        assertTrue(add(1_100, 1_000))
        assertFalse(add(1_050, 1_000))
        assertFalse(add(2_000, 1_000, connections = 8))
        assertFalse(add(2_000, 1_000, limited = true))
        assertFalse(add(0, 0))
    }
}
