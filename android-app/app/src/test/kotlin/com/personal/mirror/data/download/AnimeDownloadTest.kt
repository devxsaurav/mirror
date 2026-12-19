package com.personal.mirror.data.download

import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.EpisodePage
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.player.ExternalSubtitleTrack
import com.personal.mirror.player.SubtitleFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.TimeUnit

class AnimeDownloadTest {
    private lateinit var server: MockWebServer
    private lateinit var otherServer: MockWebServer
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        server = MockWebServer().also { it.start() }
        otherServer = MockWebServer().also { it.start() }
        tempDir = Files.createTempDirectory("mirror_anime_dl_test").toFile()
    }

    @After
    fun tearDown() {
        server.shutdown()
        otherServer.shutdown()
        tempDir.deleteRecursively()
    }

    @Test
    fun pausingDirectDownloadInterruptsBlockedReadWithoutPublishingCompletion() = runBlocking {
        server.enqueue(MockResponse().setBody("bytes").setBodyDelay(4, TimeUnit.SECONDS))
        val started = CompletableDeferred<Unit>()
        val target = File(tempDir, "paused.mp4")
        val events = AtomicInteger()
        val job = launch {
            ParallelSegmentDownloader().downloadDirectMedia(
                url = server.url("/paused.mp4").toString(),
                target = target,
                sourceKey = "paused",
                referer = "",
                userAgent = "Mirror",
                onProgress = {
                    events.incrementAndGet()
                    started.complete(Unit)
                },
            )
        }
        withTimeout(5_000) { started.await() }
        withTimeout(3_000) { job.cancelAndJoin() }
        assertEquals(1, events.get())
        assertFalse(target.exists())
    }

    @Test
    fun probeContentLengthSupportsHeadAndRangeFallbackAndRejectsHtml() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/head.mp4" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "video/mp4")
                    .setHeader("Content-Length", "123456")
                "/range.mp4" -> if (request.method == "HEAD") {
                    MockResponse().setResponseCode(405)
                } else {
                    assertEquals("bytes=0-0", request.getHeader("Range"))
                    assertEquals("Bearer ok", request.getHeader("Authorization"))
                    MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 0-0/987654")
                        .setBody("x")
                }
                "/html.mp4" -> MockResponse()
                    .setResponseCode(200)
                    .setHeader("Content-Type", "text/html; charset=utf-8")
                    .apply {
                        if (request.method != "HEAD") setBody("<html>blocked</html>")
                    }
                "/expired.mp4" -> MockResponse().setResponseCode(403)
                else -> MockResponse().setResponseCode(404)
            }
        }

        val dl = ParallelSegmentDownloader()
        val headUrl = server.url("/head.mp4").toString()
        assertEquals(123456L, dl.probeContentLength(headUrl, "", "AnimeUA"))

        val rangeUrl = server.url("/range.mp4").toString()
        assertEquals(
            987654L,
            dl.probeContentLength(
                url = rangeUrl,
                referer = "https://anime.example/",
                userAgent = "AnimeUA",
                extraHeaders = mapOf("Authorization" to "Bearer ok"),
                authOrigin = DownloadHeaders.originKey(rangeUrl),
            ),
        )

        val htmlErr = runCatching { dl.probeContentLength(server.url("/html.mp4").toString(), "", "AnimeUA") }
        assertTrue(htmlErr.exceptionOrNull() is IOException)

        val expErr = runCatching { dl.probeContentLength(server.url("/expired.mp4").toString(), "", "AnimeUA") }
        assertTrue(expErr.exceptionOrNull() is TokenExpiredDownloadException)
    }

    @Test
    fun directMp4ResumesMatchingSourceAndRestartsOnSourceOrRangeMismatch() = runTest {
        val fullPayload = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray()
        val rangeHeadersSeen = mutableListOf<String?>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                rangeHeadersSeen.add(range)
                return when (request.path) {
                    "/ok.mp4" -> {
                        assertEquals("Bearer tok", request.getHeader("Authorization"))
                        if (range == "bytes=10-") {
                            val tail = fullPayload.copyOfRange(10, fullPayload.size)
                            MockResponse()
                                .setResponseCode(206)
                                .setHeader("Content-Type", "video/mp4")
                                .setHeader("Content-Range", "bytes 10-${fullPayload.lastIndex}/${fullPayload.size}")
                                .setBody(Buffer().write(tail))
                        } else {
                            MockResponse()
                                .setResponseCode(200)
                                .setHeader("Content-Type", "video/mp4")
                                .setBody(Buffer().write(fullPayload))
                        }
                    }
                    "/bad_range.mp4" -> if (range != null) {
                        MockResponse()
                            .setResponseCode(206)
                            .setHeader("Content-Type", "video/mp4")
                            .setHeader("Content-Range", "bytes 0-${fullPayload.lastIndex}/${fullPayload.size}")
                            .setBody(Buffer().write(fullPayload))
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "video/mp4")
                            .setBody(Buffer().write(fullPayload))
                    }
                    "/range416.mp4" -> if (range != null) {
                        MockResponse().setResponseCode(416)
                    } else {
                        MockResponse()
                            .setResponseCode(200)
                            .setHeader("Content-Type", "video/mp4")
                            .setBody(Buffer().write(fullPayload))
                    }
                    "/fake200.mp4" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "text/html")
                        .setBody("<html>not a video</html>")
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val dl = ParallelSegmentDownloader()

        // 1. Matching sourceKey resumes seamlessly from byte 10.
        val target1 = File(tempDir, "resume.mp4")
        File(tempDir, "resume.mp4.part").writeBytes(fullPayload.copyOfRange(0, 10))
        File(tempDir, "resume.mp4.part.meta").writeText("provA|ok")
        val url1 = server.url("/ok.mp4").toString()
        val res1 = dl.downloadDirectMedia(
            url = url1,
            target = target1,
            sourceKey = "provA|ok",
            referer = "https://anime.example/",
            userAgent = "AnimeUA",
            extraHeaders = mapOf("Authorization" to "Bearer tok"),
            authOrigin = DownloadHeaders.originKey(url1),
            onProgress = {},
        )
        assertArrayEquals(fullPayload, res1.file.readBytes())
        assertEquals(fullPayload.size.toLong(), res1.totalBytes)
        assertFalse(File(tempDir, "resume.mp4.part.meta").exists())

        // 2. Changed sourceKey restarts cleanly from byte 0 (never splices different encodes).
        rangeHeadersSeen.clear()
        val target2 = File(tempDir, "changed.mp4")
        File(tempDir, "changed.mp4.part").writeBytes("STALE_OLD_PROVIDER".toByteArray())
        File(tempDir, "changed.mp4.part.meta").writeText("provA|old")
        val res2 = dl.downloadDirectMedia(
            url = url1,
            target = target2,
            sourceKey = "provB|new",
            referer = "",
            userAgent = "AnimeUA",
            extraHeaders = mapOf("Authorization" to "Bearer tok"),
            authOrigin = DownloadHeaders.originKey(url1),
            onProgress = {},
        )
        assertNull(rangeHeadersSeen.first())
        assertArrayEquals(fullPayload, res2.file.readBytes())

        // 3. Mismatched Content-Range restarts from byte 0 instead of corrupting output.
        val target3 = File(tempDir, "badrange.mp4")
        File(tempDir, "badrange.mp4.part").writeBytes("GARBAGE".toByteArray())
        File(tempDir, "badrange.mp4.part.meta").writeText("provA|bad")
        val res3 = dl.downloadDirectMedia(
            url = server.url("/bad_range.mp4").toString(),
            target = target3,
            sourceKey = "provA|bad",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertArrayEquals(fullPayload, res3.file.readBytes())

        // 4. HTTP 416 clears stale part and restarts cleanly.
        val target4 = File(tempDir, "r416.mp4")
        File(tempDir, "r416.mp4.part").writeBytes("TOOLONG".toByteArray())
        File(tempDir, "r416.mp4.part.meta").writeText("provA|416")
        val res4 = dl.downloadDirectMedia(
            url = server.url("/range416.mp4").toString(),
            target = target4,
            sourceKey = "provA|416",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertArrayEquals(fullPayload, res4.file.readBytes())

        // 5. HTML 200 error page is rejected.
        val htmlErr = runCatching {
            dl.downloadDirectMedia(
                url = server.url("/fake200.mp4").toString(),
                target = File(tempDir, "html.mp4"),
                sourceKey = "provA|html",
                referer = "",
                userAgent = "AnimeUA",
                onProgress = {},
            )
        }
        assertTrue(htmlErr.exceptionOrNull() is IOException)
    }

    @Test
    fun downloadSegmentsSendsSafeHeadersSameOriginAndStripsCrossOrigin() = runTest {
        var sameAuth: String? = null
        var crossAuth: String? = null
        var crossCookie: String? = null
        var crossReferer: String? = null

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                sameAuth = request.getHeader("Authorization")
                return MockResponse().setResponseCode(200).setBody("SAME")
            }
        }
        otherServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                crossAuth = request.getHeader("Authorization")
                crossCookie = request.getHeader("Cookie")
                crossReferer = request.getHeader("Referer")
                return MockResponse().setResponseCode(200).setBody("CROSS")
            }
        }

        val sameUrl = server.url("/seg0.ts").toString()
        val crossUrl = otherServer.url("/seg1.ts").toString()
        val seg0 = File(tempDir, "seg0.ts")
        val seg1 = File(tempDir, "seg1.ts")
        ParallelSegmentDownloader().downloadSegments(
            initialTasks = listOf(
                SegmentDownloadTask(0, sameUrl, seg0),
                SegmentDownloadTask(1, crossUrl, seg1),
            ),
            initialReferer = "https://anime-provider.example/",
            userAgent = "AnimeUA",
            concurrency = 2,
            extraHeaders = mapOf(
                "Authorization" to "Bearer anime-secret",
                "Cookie" to "sid=anime",
            ),
            authOrigin = DownloadHeaders.originKey(sameUrl),
            onProgress = {},
        )

        assertEquals("Bearer anime-secret", sameAuth)
        assertNull(crossAuth)
        assertNull(crossCookie)
        assertEquals("https://anime-provider.example/", crossReferer)
    }

    @Test
    fun animeProviderFallbackSkipsExpiredAndSwitchedProvidersAndRespectsLimit() = runTest {
        val switches = AtomicInteger(0)
        val seenExcluded = mutableListOf<List<String>>()
        val result = DownloadManager.runWithAnimeProviderFallback(
            ott = Ott.ANIME,
            resolve = { excluded ->
                seenExcluded.add(excluded)
                when {
                    "prov1" !in excluded -> StreamInfo("https://a.example/ep.m3u8", "", provider = "prov1")
                    "prov2" !in excluded -> StreamInfo("https://b.example/ep.m3u8", "", provider = "prov2")
                    else -> StreamInfo("https://c.example/ep.mp4", "", mimeType = "video/mp4", provider = "prov3")
                }
            },
            onSwitchProvider = { switches.incrementAndGet() },
            attempt = { stream ->
                when (stream.provider) {
                    "prov1" -> throw TokenExpiredDownloadException(403)
                    "prov2" -> throw DownloadManager.Companion.AnimeProviderChangedException("prov2")
                    else -> "OK:${stream.provider}"
                }
            },
        )

        assertEquals("OK:prov3", result)
        assertEquals(2, switches.get())
        assertEquals(listOf(emptyList(), listOf("prov1"), listOf("prov1", "prov2")), seenExcluded)

        // Cancellation propagates immediately without burning remaining providers.
        val cancelErr = runCatching {
            DownloadManager.runWithAnimeProviderFallback(
                ott = Ott.ANIME,
                resolve = { StreamInfo("https://a.example/ep.m3u8", "", provider = "prov1") },
                attempt = { throw CancellationException("paused") },
            )
        }
        assertTrue(cancelErr.exceptionOrNull() is CancellationException)

        // Exhausting max attempts propagates the last failure instead of looping forever.
        val attempts = AtomicInteger(0)
        val exhausted = runCatching {
            DownloadManager.runWithAnimeProviderFallback(
                ott = Ott.ANIME,
                maxAttempts = 3,
                resolve = { excluded ->
                    val n = excluded.size + 1
                    StreamInfo("https://p$n.example/ep.m3u8", "", provider = "p$n")
                },
                attempt = {
                    attempts.incrementAndGet()
                    throw TokenExpiredDownloadException(403)
                },
            )
        }
        assertTrue(exhausted.exceptionOrNull() is TokenExpiredDownloadException)
        assertEquals(3, attempts.get())

        // SourceUnavailable from resolve stops immediately.
        val noSource = runCatching {
            DownloadManager.runWithAnimeProviderFallback<String>(
                ott = Ott.ANIME,
                resolve = { throw NetMirrorException.SourceUnavailable("none left") },
                attempt = { error("should not run") },
            )
        }
        assertTrue(noSource.exceptionOrNull() is NetMirrorException.SourceUnavailable)
    }

    @Test
    fun animeModelsSupportSubDubDistinctionByteProgressAndNeverRequireOtp() {
        val subName = HlsManifestParser.buildPublicMediaBaseName(
            title = "Frieren",
            isSeries = true,
            seasonNum = 1,
            episodeNum = 1,
            episodeTitle = "The Journey's End",
            qualityHeight = 1080,
            audioTag = "SUB",
        )
        val dubName = HlsManifestParser.buildPublicMediaBaseName(
            title = "Frieren",
            isSeries = true,
            seasonNum = 1,
            episodeNum = 1,
            episodeTitle = "The Journey's End",
            qualityHeight = 1080,
            audioTag = "DUB",
        )
        assertEquals("S01E01 - The Journey's End [SUB] (1080p)", subName)
        assertEquals("S01E01 - The Journey's End [DUB] (1080p)", dubName)

        val animeEntry = DownloadEntry(
            ott = Ott.ANIME,
            contentId = "154587:dub:1",
            titleId = "154587",
            title = "Frieren",
            isSeries = true,
            poster = "",
            backdrop = "",
            seasonId = "154587:dub",
            status = DownloadStatus.PAUSED,
            errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
            totalSegments = 0,
            downloadedBytes = 50_000L,
            estimatedBytes = 100_000L,
        )
        assertEquals("anime:154587:dub:1", animeEntry.key)
        assertEquals("dub", animeEntry.animeAudioEdition)
        assertFalse(animeEntry.needsOtpVerification)
        assertEquals(0.5f, animeEntry.progressFraction, 0.001f)
    }

    @Test
    fun subtitleFetcherStripsCredentialsOnCrossOriginSegmentRequests() = runTest {
        var playlistAuth: String? = null
        var crossSegAuth: String? = null
        var crossSegCookie: String? = null
        val crossSegUrl = otherServer.url("/en_0.vtt").toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                playlistAuth = request.getHeader("Authorization")
                return MockResponse().setResponseCode(200).setBody(
                    """
                    #EXTM3U
                    #EXT-X-TARGETDURATION:10
                    #EXTINF:5.0,
                    $crossSegUrl
                    #EXT-X-ENDLIST
                    """.trimIndent(),
                )
            }
        }
        otherServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                crossSegAuth = request.getHeader("Authorization")
                crossSegCookie = request.getHeader("Cookie")
                return MockResponse().setResponseCode(200).setBody(
                    """
                    WEBVTT

                    00:00:01.000 --> 00:00:03.000
                    Safe offline subtitle
                    """.trimIndent(),
                )
            }
        }

        val fetcher = SubtitleFetcher(ParallelSegmentDownloader.createDownloadHttpClient())
        val cues = fetcher.fetchCues(
            track = ExternalSubtitleTrack(
                id = "sub_0",
                label = "English",
                lang = "en",
                playlistUrl = server.url("/en.m3u8").toString(),
            ),
            referer = "https://anime.example/",
            userAgent = "AnimeUA",
            headers = mapOf(
                "Authorization" to "Bearer sub-secret",
                "Cookie" to "sub=cookie",
            ),
        )

        assertEquals(1, cues.size)
        assertEquals("Safe offline subtitle", cues[0].text)
        assertEquals("Bearer sub-secret", playlistAuth)
        assertNull(crossSegAuth)
        assertNull(crossSegCookie)
    }

    @Test
    fun directMp4RejectsUnsolicited206AndUnidentifiedCompletedTarget() = runTest {
        val fullPayload = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".toByteArray()
        val requestCount = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requestCount.incrementAndGet()
                return when (request.path) {
                    "/unsolicited_partial.mp4" -> MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 0-9/${fullPayload.size}")
                        .setBody(Buffer().write(fullPayload.copyOfRange(0, 10)))
                    "/unsolicited_no_range.mp4" -> MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setBody(Buffer().write(fullPayload.copyOfRange(0, 10)))
                    "/unsolicited_offset.mp4" -> MockResponse()
                        .setResponseCode(206)
                        .setHeader("Content-Type", "video/mp4")
                        .setHeader("Content-Range", "bytes 5-${fullPayload.lastIndex}/${fullPayload.size}")
                        .setBody(Buffer().write(fullPayload.copyOfRange(5, fullPayload.size)))
                    "/good.mp4" -> MockResponse()
                        .setResponseCode(200)
                        .setHeader("Content-Type", "video/mp4")
                        .setBody(Buffer().write(fullPayload))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val dl = ParallelSegmentDownloader()

        // Unsolicited 206 responses on full requests must fail without leaving target files.
        for (path in listOf("/unsolicited_partial.mp4", "/unsolicited_no_range.mp4", "/unsolicited_offset.mp4")) {
            val target = File(tempDir, path.trimStart('/'))
            val res = runCatching {
                dl.downloadDirectMedia(
                    url = server.url(path).toString(),
                    target = target,
                    sourceKey = "sha256:test",
                    referer = "",
                    userAgent = "AnimeUA",
                    onProgress = {},
                )
            }
            assertTrue("Expected failure for $path", res.exceptionOrNull() is IOException)
            assertFalse("Target should not exist for $path", target.exists())
        }

        // Unrelated completed target with missing meta must not be reused.
        val missingMeta = File(tempDir, "missing_meta.mp4").apply { writeBytes("STALE_OTHER_EPISODE".toByteArray()) }
        val goodUrl = server.url("/good.mp4").toString()
        val beforeMissing = requestCount.get()
        val resMissing = dl.downloadDirectMedia(
            url = goodUrl,
            target = missingMeta,
            sourceKey = "sha256:good",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertEquals(beforeMissing + 1, requestCount.get())
        assertArrayEquals(fullPayload, resMissing.file.readBytes())

        // Unrelated completed target with empty meta must not be reused.
        val emptyMeta = File(tempDir, "empty_meta.mp4").apply { writeBytes("STALE_EMPTY".toByteArray()) }
        File(tempDir, "empty_meta.mp4.part.meta").writeText("")
        val beforeEmpty = requestCount.get()
        val resEmpty = dl.downloadDirectMedia(
            url = goodUrl,
            target = emptyMeta,
            sourceKey = "sha256:good",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertEquals(beforeEmpty + 1, requestCount.get())
        assertArrayEquals(fullPayload, resEmpty.file.readBytes())

        // Unrelated completed target with mismatched meta must not be reused.
        val wrongMeta = File(tempDir, "wrong_meta.mp4").apply { writeBytes("STALE_WRONG".toByteArray()) }
        File(tempDir, "wrong_meta.mp4.part.meta").writeText("sha256:other")
        val beforeWrong = requestCount.get()
        val resWrong = dl.downloadDirectMedia(
            url = goodUrl,
            target = wrongMeta,
            sourceKey = "sha256:good",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertEquals(beforeWrong + 1, requestCount.get())
        assertArrayEquals(fullPayload, resWrong.file.readBytes())

        // Empty sourceKey must never reuse an existing target even if meta is empty.
        val blankKey = File(tempDir, "blank_key.mp4").apply { writeBytes("STALE_BLANK".toByteArray()) }
        val beforeBlank = requestCount.get()
        val resBlank = dl.downloadDirectMedia(
            url = goodUrl,
            target = blankKey,
            sourceKey = "",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertEquals(beforeBlank + 1, requestCount.get())
        assertArrayEquals(fullPayload, resBlank.file.readBytes())

        // Matching non-empty sourceKey reuses existing completed target without hitting network.
        val matched = File(tempDir, "matched.mp4").apply { writeBytes(fullPayload) }
        File(tempDir, "matched.mp4.part.meta").writeText("sha256:good")
        val beforeMatched = requestCount.get()
        val resMatched = dl.downloadDirectMedia(
            url = goodUrl,
            target = matched,
            sourceKey = "sha256:good",
            referer = "",
            userAgent = "AnimeUA",
            onProgress = {},
        )
        assertEquals(beforeMatched, requestCount.get())
        assertArrayEquals(fullPayload, resMatched.file.readBytes())
    }

    @Test
    fun loadFullSeasonEpisodesSupportsOver1000AnimeEpisodesAndIsBoundedAndCycleSafe() = runTest {
        fun makePage(page: Int, totalEpisodes: Int, pageSize: Int = 50): EpisodePage {
            val start = (page - 1) * pageSize + 1
            val end = minOf(start + pageSize - 1, totalEpisodes)
            val items = (start..end).map { ep ->
                EpisodeItem(id = "21:sub:$ep", num = ep, title = "Ep $ep", desc = "", runtime = "24 min", still = "")
            }
            val next = if (end < totalEpisodes) page + 1 else null
            return EpisodePage(items = items, nextPage = next)
        }

        // 1. Anime with 1,122 episodes (23 pages) must NOT truncate at 20 pages / 1,000 eps.
        val animeEpisodes = DownloadManager.loadFullSeasonEpisodes(
            ott = Ott.ANIME,
            alreadyLoaded = emptyList(),
            fetchPage = { page -> makePage(page, totalEpisodes = 1122) },
        )
        assertEquals(1122, animeEpisodes.size)
        assertEquals(1, animeEpisodes.first().num)
        assertEquals(1122, animeEpisodes.last().num)

        // 2. Network/API error mid-pagination throws SeasonPaginationException instead of claiming complete.
        val pageFailure = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.ANIME,
                alreadyLoaded = emptyList(),
                fetchPage = { page ->
                    if (page == 22) throw IOException("timeout")
                    makePage(page, totalEpisodes = 1122)
                },
            )
        }.exceptionOrNull()
        assertTrue(pageFailure is SeasonPaginationException)
        val pagErr = pageFailure as SeasonPaginationException
        assertEquals(1050, pagErr.loadedCount)
        assertEquals(21, pagErr.pagesFetched)
        assertTrue(pagErr.message!!.contains("page 22"))

        // 3. Cancellation propagates immediately without being swallowed or wrapped.
        val cancelErr = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.ANIME,
                alreadyLoaded = emptyList(),
                fetchPage = { page ->
                    if (page == 2) throw CancellationException("cancelled")
                    makePage(page, totalEpisodes = 200)
                },
            )
        }.exceptionOrNull()
        assertTrue(cancelErr is CancellationException)

        // 4. Cycles (1 -> 2 -> 1 and 1 -> 1) fail fast instead of looping.
        val cycleCalls = AtomicInteger(0)
        val cycleErr = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.ANIME,
                alreadyLoaded = emptyList(),
                fetchPage = { page ->
                    cycleCalls.incrementAndGet()
                    when (page) {
                        1 -> EpisodePage(listOf(EpisodeItem("e1", 1, "1", "", "", "")), nextPage = 2)
                        else -> EpisodePage(listOf(EpisodeItem("e2", 2, "2", "", "", "")), nextPage = 1)
                    }
                },
            )
        }.exceptionOrNull()
        assertTrue(cycleErr is SeasonPaginationException)
        assertEquals(2, cycleCalls.get())

        val selfCycleErr = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.ANIME,
                alreadyLoaded = emptyList(),
                fetchPage = { EpisodePage(listOf(EpisodeItem("e1", 1, "1", "", "", "")), nextPage = 1) },
            )
        }.exceptionOrNull()
        assertTrue(selfCycleErr is SeasonPaginationException)

        // 5. Empty page claiming a nextPage fails instead of silently truncating.
        val emptyWithNextErr = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.ANIME,
                alreadyLoaded = emptyList(),
                fetchPage = { EpisodePage(emptyList(), nextPage = 2) },
            )
        }.exceptionOrNull()
        assertTrue(emptyWithNextErr is SeasonPaginationException)

        // 6. Non-anime catalogs preserve the 20-page cap (20 complete pages OK, >20 fails explicitly).
        val nonAnime20 = DownloadManager.loadFullSeasonEpisodes(
            ott = Ott.NF,
            alreadyLoaded = emptyList(),
            fetchPage = { page -> makePage(page, totalEpisodes = 200, pageSize = 10) },
        )
        assertEquals(200, nonAnime20.size)

        val nonAnime21 = runCatching {
            DownloadManager.loadFullSeasonEpisodes(
                ott = Ott.NF,
                alreadyLoaded = emptyList(),
                fetchPage = { page -> makePage(page, totalEpisodes = 210, pageSize = 10) },
            )
        }.exceptionOrNull()
        assertTrue(nonAnime21 is SeasonPaginationException)
        assertEquals(20, (nonAnime21 as SeasonPaginationException).pagesFetched)
    }

    @Test
    fun hlsAnimeStagingValidatesFingerprintWithoutPersistingSensitiveUrls() {
        val secretMasterA = "https://cdn-a.example/secret-token-path/master.m3u8?auth=super-secret-1"
        val secretMasterARotated = "https://cdn-a.example/secret-token-path/master.m3u8?auth=rotated-token-2"
        val secretMasterB = "https://cdn-b.example/other-path/master.m3u8?auth=other-secret"
        val variant720 = HlsVideoVariant(
            url = "https://cdn-a.example/secret-token-path/720p/index.m3u8?auth=super-secret-1",
            bandwidth = 1_500_000L,
            width = 1280,
            height = 720,
            audioGroupId = "",
            codecs = "avc1.4d401f",
        )
        val variant720Rotated = variant720.copy(
            url = "https://cdn-a.example/secret-token-path/720p/index.m3u8?auth=rotated-token-2",
        )
        val variant1080 = variant720.copy(
            url = "https://cdn-a.example/secret-token-path/1080p/index.m3u8?auth=super-secret-1",
            bandwidth = 3_500_000L,
            width = 1920,
            height = 1080,
        )
        val playlistA = HlsMediaPlaylist(
            mediaSequenceStart = 0L,
            targetDurationSec = 6,
            initMapUrl = null,
            segments = listOf(
                HlsSegment(0, "https://cdn-a.example/secret-token-path/720p/seg0.ts?auth=s1", 6.0, 0L),
                HlsSegment(1, "https://cdn-a.example/secret-token-path/720p/seg1.ts?auth=s1", 6.0, 1L),
            ),
            totalDurationSec = 12.0,
        )
        val playlistARotated = playlistA.copy(
            segments = listOf(
                HlsSegment(0, "https://cdn-a.example/secret-token-path/720p/seg0.ts?auth=s2", 6.0, 0L),
                HlsSegment(1, "https://cdn-a.example/secret-token-path/720p/seg1.ts?auth=s2", 6.0, 1L),
            ),
        )
        val playlist1080 = playlistA.copy(
            segments = listOf(
                HlsSegment(0, "https://cdn-a.example/secret-token-path/1080p/seg0.ts?auth=s1", 6.0, 0L),
                HlsSegment(1, "https://cdn-a.example/secret-token-path/1080p/seg1.ts?auth=s1", 6.0, 1L),
            ),
        )

        val directKey = DownloadManager.directSourceKey(
            "provA",
            "https://cdn-a.example/secret-token-path/ep.mp4?token=my-secret",
        )
        assertTrue(directKey.startsWith("sha256:"))
        assertFalse(directKey.contains("cdn-a.example"))
        assertFalse(directKey.contains("secret-token-path"))
        assertFalse(directKey.contains("my-secret"))

        val fpA = DownloadManager.computeHlsStagingFingerprint("provA", secretMasterA, variant720, playlistA, emptyList())
        val fpARotated = DownloadManager.computeHlsStagingFingerprint("provA", secretMasterARotated, variant720Rotated, playlistARotated, emptyList())
        val fpProvB = DownloadManager.computeHlsStagingFingerprint("provB", secretMasterA, variant720, playlistA, emptyList())
        val fpMasterB = DownloadManager.computeHlsStagingFingerprint("provA", secretMasterB, variant720, playlistA, emptyList())
        val fp1080 = DownloadManager.computeHlsStagingFingerprint("provA", secretMasterA, variant1080, playlist1080, emptyList())

        assertEquals(fpA, fpARotated)
        assertTrue(fpA.startsWith("sha256:"))
        assertFalse(fpA.contains("cdn-a.example"))
        assertFalse(fpA.contains("secret-token-path"))
        assertFalse(fpA.contains("super-secret-1"))
        assertFalse(fpA == fpProvB)
        assertFalse(fpA == fpMasterB)
        assertFalse(fpA == fp1080)

        val segDir = File(tempDir, "segments")
        assertFalse(DownloadManager.prepareHlsStagingDir(segDir, fpA))
        val markerText = File(segDir, DownloadManager.HLS_STAGING_MARKER_FILE).readText()
        assertEquals(fpA, markerText)
        assertFalse(markerText.contains("http"))
        assertFalse(markerText.contains("secret"))

        val seg0 = File(segDir, "v_00000.ts").apply { writeBytes("SEG0_A".toByteArray()) }

        // Query-token rotation keeps matching fingerprint and preserves staged segment.
        assertFalse(DownloadManager.prepareHlsStagingDir(segDir, fpARotated))
        assertTrue(seg0.exists())
        assertEquals("SEG0_A", seg0.readText())

        // Changing provider wipes staged segments.
        assertTrue(DownloadManager.prepareHlsStagingDir(segDir, fpProvB))
        assertFalse(seg0.exists())

        // Changing variant wipes staged segments.
        val seg0ProvB = File(segDir, "v_00000.ts").apply { writeBytes("SEG0_PROVB".toByteArray()) }
        assertTrue(DownloadManager.prepareHlsStagingDir(segDir, fp1080))
        assertFalse(seg0ProvB.exists())

        // Legacy staging without marker file is wiped instead of trusted on restart.
        File(segDir, DownloadManager.HLS_STAGING_MARKER_FILE).delete()
        val legacySeg = File(segDir, "v_00000.ts").apply { writeBytes("LEGACY_UNMARKED".toByteArray()) }
        assertTrue(DownloadManager.prepareHlsStagingDir(segDir, fp1080))
        assertFalse(legacySeg.exists())
        assertEquals(fp1080, File(segDir, DownloadManager.HLS_STAGING_MARKER_FILE).readText())
    }

    @Test
    fun buildRefreshedHlsUrlsRejectsAnimeSourceOrVariantChangeAndAllowsTokenRotation() {
        val masterA = "https://cdn-a.example/ep1/master.m3u8?tok=1"
        val variant720 = HlsVideoVariant(
            url = "https://cdn-a.example/ep1/720p/index.m3u8?tok=1",
            bandwidth = 1_500_000L,
            width = 1280,
            height = 720,
            audioGroupId = "aud",
            codecs = "avc1.4d401f",
        )
        val videoA = HlsMediaPlaylist(
            mediaSequenceStart = 0L,
            targetDurationSec = 6,
            initMapUrl = null,
            segments = listOf(
                HlsSegment(0, "https://cdn-a.example/ep1/720p/0.ts?tok=1", 6.0, 0L),
                HlsSegment(1, "https://cdn-a.example/ep1/720p/1.ts?tok=1", 6.0, 1L),
            ),
            totalDurationSec = 12.0,
        )
        val audioTrack = HlsAudioTrack(groupId = "aud", lang = "ja", label = "Japanese", url = "https://cdn-a.example/ep1/ja/index.m3u8", isDefault = true, autoselect = true)
        val audioPlaylist = HlsMediaPlaylist(
            mediaSequenceStart = 0L,
            targetDurationSec = 6,
            initMapUrl = null,
            segments = listOf(
                HlsSegment(0, "https://cdn-a.example/ep1/ja/0.ts?tok=1", 6.0, 0L),
                HlsSegment(1, "https://cdn-a.example/ep1/ja/1.ts?tok=1", 6.0, 1L),
            ),
            totalDurationSec = 12.0,
        )
        val expectedVideoFp = DownloadManager.computeHlsVideoFingerprint("provA", masterA, variant720, videoA)
        val expectedAudioFp = DownloadManager.computeHlsAudioFingerprint(audioTrack, audioPlaylist)
        val expectedAudioRef = listOf(
            DownloadManager.Companion.ExpectedHlsAudioRef(
                track = audioTrack,
                segmentCount = audioPlaylist.segments.size,
                hasInitMap = false,
                fingerprint = expectedAudioFp,
            ),
        )

        // Same source/variant with rotated query token succeeds.
        val rotatedUrls = DownloadManager.buildRefreshedHlsUrls(
            ott = Ott.ANIME,
            expectedProvider = "provA",
            expectedVideoFingerprint = expectedVideoFp,
            expectedVideoCount = 2,
            expectedVideoHasInit = false,
            expectedAudio = expectedAudioRef,
            freshProvider = "provA",
            freshMasterUrl = "https://cdn-a.example/ep1/master.m3u8?tok=2",
            freshVariant = variant720.copy(url = "https://cdn-a.example/ep1/720p/index.m3u8?tok=2"),
            freshVideoPlaylist = videoA.copy(
                segments = listOf(
                    HlsSegment(0, "https://cdn-a.example/ep1/720p/0.ts?tok=2", 6.0, 0L),
                    HlsSegment(1, "https://cdn-a.example/ep1/720p/1.ts?tok=2", 6.0, 1L),
                ),
            ),
            freshAudio = listOf(
                audioTrack to audioPlaylist.copy(
                    segments = listOf(
                        HlsSegment(0, "https://cdn-a.example/ep1/ja/0.ts?tok=2", 6.0, 0L),
                        HlsSegment(1, "https://cdn-a.example/ep1/ja/1.ts?tok=2", 6.0, 1L),
                    ),
                ),
            ),
        )
        assertEquals(
            listOf(
                "https://cdn-a.example/ep1/720p/0.ts?tok=2",
                "https://cdn-a.example/ep1/720p/1.ts?tok=2",
                "https://cdn-a.example/ep1/ja/0.ts?tok=2",
                "https://cdn-a.example/ep1/ja/1.ts?tok=2",
            ),
            rotatedUrls,
        )

        // Different provider rejected.
        assertTrue(
            runCatching {
                DownloadManager.buildRefreshedHlsUrls(
                    ott = Ott.ANIME,
                    expectedProvider = "provA",
                    expectedVideoFingerprint = expectedVideoFp,
                    expectedVideoCount = 2,
                    expectedVideoHasInit = false,
                    expectedAudio = expectedAudioRef,
                    freshProvider = "provB",
                    freshMasterUrl = masterA,
                    freshVariant = variant720,
                    freshVideoPlaylist = videoA,
                    freshAudio = listOf(audioTrack to audioPlaylist),
                )
            }.exceptionOrNull() is DownloadManager.Companion.AnimeProviderChangedException,
        )

        // Different variant (720p -> 1080p) rejected.
        assertTrue(
            runCatching {
                DownloadManager.buildRefreshedHlsUrls(
                    ott = Ott.ANIME,
                    expectedProvider = "provA",
                    expectedVideoFingerprint = expectedVideoFp,
                    expectedVideoCount = 2,
                    expectedVideoHasInit = false,
                    expectedAudio = expectedAudioRef,
                    freshProvider = "provA",
                    freshMasterUrl = masterA,
                    freshVariant = variant720.copy(width = 1920, height = 1080, bandwidth = 3_500_000L),
                    freshVideoPlaylist = videoA,
                    freshAudio = listOf(audioTrack to audioPlaylist),
                )
            }.exceptionOrNull() is DownloadManager.Companion.AnimeProviderChangedException,
        )

        // Different video path or extra segment count rejected.
        val longerVideo = videoA.copy(
            segments = videoA.segments + HlsSegment(2, "https://cdn-a.example/ep1/720p/2.ts?tok=2", 6.0, 2L),
            totalDurationSec = 18.0,
        )
        assertTrue(
            runCatching {
                DownloadManager.buildRefreshedHlsUrls(
                    ott = Ott.ANIME,
                    expectedProvider = "provA",
                    expectedVideoFingerprint = expectedVideoFp,
                    expectedVideoCount = 2,
                    expectedVideoHasInit = false,
                    expectedAudio = expectedAudioRef,
                    freshProvider = "provA",
                    freshMasterUrl = masterA,
                    freshVariant = variant720,
                    freshVideoPlaylist = longerVideo,
                    freshAudio = listOf(audioTrack to audioPlaylist),
                )
            }.exceptionOrNull() is DownloadManager.Companion.AnimeProviderChangedException,
        )

        // Different audio playlist rejected for anime.
        assertTrue(
            runCatching {
                DownloadManager.buildRefreshedHlsUrls(
                    ott = Ott.ANIME,
                    expectedProvider = "provA",
                    expectedVideoFingerprint = expectedVideoFp,
                    expectedVideoCount = 2,
                    expectedVideoHasInit = false,
                    expectedAudio = expectedAudioRef,
                    freshProvider = "provA",
                    freshMasterUrl = masterA,
                    freshVariant = variant720,
                    freshVideoPlaylist = videoA,
                    freshAudio = listOf(
                        audioTrack to audioPlaylist.copy(
                            segments = listOf(
                                HlsSegment(0, "https://cdn-a.example/ep1/ja-alt/0.ts?tok=2", 6.0, 0L),
                                HlsSegment(1, "https://cdn-a.example/ep1/ja-alt/1.ts?tok=2", 6.0, 1L),
                            ),
                        ),
                    ),
                )
            }.exceptionOrNull() is DownloadManager.Companion.AnimeProviderChangedException,
        )

        // Non-anime catalogs preserve existing lenient CDN-path refresh behavior.
        val nonAnimeUrls = DownloadManager.buildRefreshedHlsUrls(
            ott = Ott.NF,
            expectedProvider = "",
            expectedVideoFingerprint = "",
            expectedVideoCount = 2,
            expectedVideoHasInit = false,
            expectedAudio = emptyList(),
            freshProvider = "",
            freshMasterUrl = "https://edge2.example/newpath/master.m3u8",
            freshVariant = variant720.copy(url = "https://edge2.example/newpath/720p.m3u8"),
            freshVideoPlaylist = longerVideo,
            freshAudio = emptyList(),
        )
        assertEquals(2, nonAnimeUrls.size)
    }
}
