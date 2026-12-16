package com.personal.mirror.data.mal

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class MalAniListMapperTest {
    private lateinit var server: MockWebServer
    private lateinit var okHttp: OkHttpClient

    @Before
    fun setUp() {
        okHttp = OkHttpClient()
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun malEntry(id: Int, status: MalWatchStatus = MalWatchStatus.PLAN_TO_WATCH) = MalExportEntry(
        malId = id,
        title = "MAL Anime $id",
        seriesType = "TV",
        totalEpisodes = 12,
        watchedEpisodes = if (status == MalWatchStatus.COMPLETED) 12 else 0,
        status = status,
    )

    private fun mediaJson(anilistId: Int, malId: Int, english: String?, romaji: String): JSONObject =
        JSONObject()
            .put("id", anilistId)
            .put("idMal", malId)
            .put(
                "title",
                JSONObject()
                    .put("english", english ?: JSONObject.NULL)
                    .put("romaji", romaji)
                    .put("native", JSONObject.NULL),
            )
            .put("coverImage", JSONObject().put("large", "https://s4.anilist.co/$anilistId.jpg"))
            .put("bannerImage", JSONObject.NULL)
            .put("format", "TV")
            .put("episodes", 24)
            .put("averageScore", 86)
            .put("startDate", JSONObject().put("year", 2023))

    @Test
    fun batchesIdMalInQueriesAndFallbacksNullEnglishToRomaji() = runBlocking {
        val requestedBatchSizes = mutableListOf<Int>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val reqJson = JSONObject(request.body.readUtf8())
                assertTrue(reqJson.getString("query").contains("idMal_in"))
                val ids = reqJson.getJSONObject("variables").getJSONArray("ids")
                requestedBatchSizes.add(ids.length())

                val mediaArr = JSONArray()
                for (i in 0 until ids.length()) {
                    val malId = ids.getInt(i)
                    // Intentionally omit MAL ID 60 to test NOT_FOUND_ON_ANILIST reporting
                    if (malId == 60) continue
                    mediaArr.put(
                        mediaJson(
                            anilistId = 10_000 + malId,
                            malId = malId,
                            english = if (malId == 1) null else "English $malId",
                            romaji = "Romaji $malId",
                        ),
                    )
                }
                val body = JSONObject().put(
                    "data",
                    JSONObject().put(
                        "Page",
                        JSONObject()
                            .put("pageInfo", JSONObject().put("hasNextPage", false))
                            .put("media", mediaArr),
                    ),
                )
                return MockResponse().setBody(body.toString())
            }
        }

        val entries = (1..65).map { malEntry(it) }
        val mapper = MalAniListMapper(
            baseHttpClient = okHttp,
            endpointUrl = server.url("/graphql").toString(),
            minBatchIntervalMs = 0L,
            delayFn = {},
        )

        val result = mapper.mapEntries(entries)
        assertEquals(listOf(50, 15), requestedBatchSizes)
        assertEquals(64, result.matchedByMalId.size)
        assertEquals("Romaji 1", result.matchedByMalId[1]?.title)
        assertEquals("", result.matchedByMalId[1]?.bannerImage)
        assertEquals(1, result.skipped.size)
        assertEquals(60, result.skipped[0].entry.malId)
        assertEquals(MalSkipReason.NOT_FOUND_ON_ANILIST, result.skipped[0].reason)
    }

    @Test
    fun respectsHttp429RetryAfterAndProactiveRateLimitReset() = runBlocking {
        val nowMs = longArrayOf(100_000L)
        val recordedDelays = mutableListOf<Long>()
        val progressRateLimitWaits = mutableListOf<Int>()
        val attempts = AtomicInteger(0)

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val n = attempts.incrementAndGet()
                val reqJson = JSONObject(request.body.readUtf8())
                val ids = reqJson.getJSONObject("variables").getJSONArray("ids")
                if (n == 1) {
                    return MockResponse()
                        .setResponseCode(429)
                        .addHeader("Retry-After", "3")
                        .setBody("""{"errors":[{"message":"Too Many Requests.","status":429}]}""")
                }
                val mediaArr = JSONArray()
                for (i in 0 until ids.length()) {
                    val malId = ids.getInt(i)
                    mediaArr.put(mediaJson(20_000 + malId, malId, "Show $malId", "Show $malId"))
                }
                val resp = MockResponse().setBody(
                    JSONObject().put(
                        "data",
                        JSONObject().put(
                            "Page",
                            JSONObject()
                                .put("pageInfo", JSONObject().put("hasNextPage", false))
                                .put("media", mediaArr),
                        ),
                    ).toString(),
                )
                if (n == 2) {
                    // Simulate near-exhausted window forcing proactive pause before next batch
                    resp.addHeader("X-RateLimit-Remaining", "1")
                    resp.addHeader("X-RateLimit-Reset", ((nowMs[0] / 1000L) + 4L).toString())
                }
                return resp
            }
        }

        val mapper = MalAniListMapper(
            baseHttpClient = okHttp,
            endpointUrl = server.url("/graphql").toString(),
            batchSize = 2,
            minBatchIntervalMs = 0L,
            clockMs = { nowMs[0] },
            delayFn = { ms ->
                recordedDelays.add(ms)
                nowMs[0] += ms
            },
        )

        val entries = listOf(malEntry(1), malEntry(2), malEntry(3), malEntry(4))
        val result = mapper.mapEntries(entries) { progress ->
            if (progress.rateLimitWaitSeconds > 0) {
                progressRateLimitWaits.add(progress.rateLimitWaitSeconds)
            }
        }

        assertEquals(4, result.matchedByMalId.size)
        assertTrue(result.skipped.isEmpty())
        assertEquals(3, attempts.get())
        // First delay is 3000ms from Retry-After: 3; second delay is ~4500ms from X-RateLimit-Reset
        assertEquals(2, recordedDelays.size)
        assertEquals(3_000L, recordedDelays[0])
        assertTrue(recordedDelays[1] >= 4_000L)
        assertTrue(progressRateLimitWaits.contains(3))
    }

    @Test
    fun partialBatchFailurePreservesSucceededBatchesAndSupportsTargetedRetry() = runBlocking {
        val failBatch2 = AtomicInteger(1)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val reqJson = JSONObject(request.body.readUtf8())
                val ids = reqJson.getJSONObject("variables").getJSONArray("ids")
                val firstId = ids.getInt(0)
                if (firstId >= 3 && failBatch2.get() == 1) {
                    return MockResponse().setResponseCode(503)
                }
                val mediaArr = JSONArray()
                for (i in 0 until ids.length()) {
                    val malId = ids.getInt(i)
                    mediaArr.put(mediaJson(30_000 + malId, malId, "Title $malId", "Title $malId"))
                }
                return MockResponse().setBody(
                    JSONObject().put(
                        "data",
                        JSONObject().put(
                            "Page",
                            JSONObject()
                                .put("pageInfo", JSONObject().put("hasNextPage", false))
                                .put("media", mediaArr),
                        ),
                    ).toString(),
                )
            }
        }

        val mapper = MalAniListMapper(
            baseHttpClient = okHttp,
            endpointUrl = server.url("/graphql").toString(),
            batchSize = 2,
            minBatchIntervalMs = 0L,
            maxTransientRetries = 1,
            delayFn = {},
        )

        val entries = listOf(malEntry(1), malEntry(2), malEntry(3), malEntry(4))
        val firstPass = mapper.mapEntries(entries)
        assertEquals(2, firstPass.matchedByMalId.size)
        assertEquals(2, firstPass.retryableCount)
        assertTrue(firstPass.skipped.all { it.reason == MalSkipReason.LOOKUP_FAILED })

        // Now AniList recovers; retry only the failed MAL IDs
        failBatch2.set(0)
        val failedEntries = firstPass.skipped.filter { it.reason.retryable }.map { it.entry }
        val retryPass = mapper.mapEntries(failedEntries)
        val merged = MalImportPlanner.mergeRetryMapping(
            previous = firstPass,
            retried = retryPass,
            retriedMalIds = failedEntries.map { it.malId }.toHashSet(),
        )

        assertEquals(4, merged.matchedByMalId.size)
        assertTrue(merged.skipped.isEmpty())
    }
}
