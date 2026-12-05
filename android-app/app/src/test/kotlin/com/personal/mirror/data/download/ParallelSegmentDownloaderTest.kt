package com.personal.mirror.data.download

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class ParallelSegmentDownloaderTest {
    private lateinit var server: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        tempDir = Files.createTempDirectory("mirror_dl_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun downloadsSegmentsInParallelAndResumesExistingChunksWithoutRefetching() = runTest {
        val hitCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hitCount.incrementAndGet()
                assertEquals("https://net52.cc", request.getHeader("Referer"))
                val payload = "SEG_DATA_${request.path}".toByteArray()
                return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }

        // Pre-create segment 0 to simulate resuming a paused download.
        val seg0File = File(tempDir, "v_00000.ts").apply { writeBytes("ALREADY_DONE".toByteArray()) }
        val seg1File = File(tempDir, "v_00001.ts")
        val seg2File = File(tempDir, "v_00002.ts")

        val tasks = listOf(
            SegmentDownloadTask(0, server.url("/seg0.woff2").toString(), seg0File),
            SegmentDownloadTask(1, server.url("/seg1.jpg").toString(), seg1File),
            SegmentDownloadTask(2, server.url("/seg2.js").toString(), seg2File),
        )

        val downloader = ParallelSegmentDownloader()
        var lastCompleted = 0
        val totalBytes = downloader.downloadSegments(
            initialTasks = tasks,
            initialReferer = "https://net52.cc",
            userAgent = "TestAgent",
            concurrency = 3,
            onProgress = { lastCompleted = it.completedCount },
        )

        // Segment 0 was already on disk -> only 2 HTTP calls made!
        assertEquals(2, hitCount.get())
        assertEquals(3, lastCompleted)
        assertTrue(totalBytes > 0L)
        assertEquals("ALREADY_DONE", seg0File.readText())
        assertEquals("SEG_DATA_/seg1.jpg", seg1File.readText())
        assertEquals("SEG_DATA_/seg2.js", seg2File.readText())
    }

    @Test
    fun refreshesExpiredTokenOnceOnHttp403AndCompletesAllSegments() = runTest {
        val refreshCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (path.contains("in=old")) {
                    MockResponse().setResponseCode(403)
                } else {
                    MockResponse().setResponseCode(200).setBody("FRESH_$path")
                }
            }
        }

        val tasks = (0..3).map { i ->
            SegmentDownloadTask(
                index = i,
                url = server.url("/seg$i.ts?in=old").toString(),
                targetFile = File(tempDir, "v_0000$i.ts"),
            )
        }

        val downloader = ParallelSegmentDownloader()
        downloader.downloadSegments(
            initialTasks = tasks,
            initialReferer = "https://net52.cc",
            userAgent = "TestAgent",
            concurrency = 4,
            onRefreshUrls = {
                refreshCount.incrementAndGet()
                val fresh = (0..3).map { i -> server.url("/seg$i.ts?in=fresh").toString() }
                fresh to "https://net52.cc"
            },
            onProgress = {},
        )

        // All 4 parallel workers hit 403, but mutex + epoch ensures only 1 refresh call!
        assertEquals(1, refreshCount.get())
        for (i in 0..3) {
            assertEquals("FRESH_/seg$i.ts?in=fresh", File(tempDir, "v_0000$i.ts").readText())
        }
    }

    @Test
    fun decryptsAes128EncryptedSegmentCleanly() = runTest {
        val keyBytes = ByteArray(16) { (it + 1).toByte() }
        val ivBytes = ParallelSegmentDownloader.parseAesIv("", mediaSequence = 42L)
        val plaintext = "DECRYPTED_MPEG_TS_PAYLOAD_1234567890".toByteArray()

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        val encrypted = cipher.doFinal(plaintext)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/key.bin" -> MockResponse().setResponseCode(200).setBody(Buffer().write(keyBytes))
                "/seg.ts" -> MockResponse().setResponseCode(200).setBody(Buffer().write(encrypted))
                else -> MockResponse().setResponseCode(404)
            }
        }

        val outFile = File(tempDir, "v_00000.ts")
        val task = SegmentDownloadTask(
            index = 0,
            url = server.url("/seg.ts").toString(),
            targetFile = outFile,
            keyMethod = "AES-128",
            keyUri = server.url("/key.bin").toString(),
            keyIvHex = "",
            mediaSequence = 42L,
        )

        ParallelSegmentDownloader().downloadSegments(
            initialTasks = listOf(task),
            initialReferer = "https://net52.cc",
            userAgent = "TestAgent",
            concurrency = 2,
            onProgress = {},
        )

        assertArrayEquals(plaintext, outFile.readBytes())
    }

    @Test
    fun persistentHttp403FailsFastAfterConsecutiveRefreshFailures() = runTest {
        val refreshCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(403)
        }

        val tasks = (0..2).map { i ->
            SegmentDownloadTask(
                index = i,
                url = server.url("/seg$i.ts?in=stale").toString(),
                targetFile = File(tempDir, "v_0000$i.ts"),
            )
        }

        val result = runCatching {
            ParallelSegmentDownloader().downloadSegments(
                initialTasks = tasks,
                initialReferer = "https://net52.cc",
                userAgent = "TestAgent",
                concurrency = 3,
                onRefreshUrls = {
                    val n = refreshCount.incrementAndGet()
                    (0..2).map { i -> server.url("/seg$i.ts?in=try$n").toString() } to "https://net52.cc"
                },
                onProgress = {},
            )
        }

        assertTrue(result.exceptionOrNull() is TokenExpiredDownloadException)
        assertEquals(2, refreshCount.get())
    }

    @Test
    fun needsOtpVerificationMatchesCurrentAndLegacyExpiredDownloadStates() {
        val pausedOtp = DownloadEntry(
            ott = com.personal.mirror.data.api.Ott.PV,
            contentId = "ep4",
            titleId = "show1",
            title = "Gram Chikitsalay",
            isSeries = true,
            poster = "",
            backdrop = "",
            status = DownloadStatus.PAUSED,
            errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
        )
        val legacyFailed403 = pausedOtp.copy(
            status = DownloadStatus.FAILED,
            errorMessage = "Stream token expired (HTTP 403)",
        )
        val unrelatedFailure = pausedOtp.copy(
            status = DownloadStatus.FAILED,
            errorMessage = "HTTP 500 for segment 12",
        )

        assertTrue(pausedOtp.needsOtpVerification)
        assertTrue(legacyFailed403.needsOtpVerification)
        assertTrue(!unrelatedFailure.needsOtpVerification)
    }
}
