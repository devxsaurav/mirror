package com.personal.mirror.data.anime

import com.personal.mirror.data.api.SkipRange
import com.personal.mirror.data.api.SkipRanges
import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class AnimeSkipTest {
    private lateinit var server: MockWebServer
    private lateinit var http: AnimeHttpClient

    @Before
    fun setUp() {
        http = AnimeHttpClient(OkHttpClient())
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun loadFixture(name: String): String =
        javaClass.classLoader!!.getResource("anime/$name")!!.readText()

    @Test
    fun skipFieldsParserHandlesCommonProviderSchemas() {
        val obj = JSONObject(
            """
            {
              "intro": { "start": 12.5, "end": 102.5 },
              "outro": [1320, 1410]
            }
            """.trimIndent(),
        )
        val parsed = SkipFieldsParser.parse(obj)
        assertEquals(12_500L, parsed.intro?.startMs)
        assertEquals(102_500L, parsed.intro?.endMs)
        assertEquals(1_320_000L, parsed.outro?.startMs)
        assertEquals(1_410_000L, parsed.outro?.endMs)
    }

    @Test
    fun chapterVttParserExtractsOpeningAndEndingCredits() {
        val ranges = ChapterVttParser.parse(loadFixture("chapters.vtt"))
        assertNotNull(ranges.intro)
        assertEquals(15_000L, ranges.intro!!.startMs)
        assertEquals(105_000L, ranges.intro!!.endMs)
        assertNotNull(ranges.outro)
        assertEquals(1_320_000L, ranges.outro!!.startMs)
        assertEquals(1_410_000L, ranges.outro!!.endMs)
    }

    @Test
    fun aniSkipClientEnforcesTwoSecondDurationTolerance() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return MockResponse().setBody(loadFixture("aniskip_response.json"))
            }
        }
        val client = AniSkipClient(baseUrl = server.url("/v2/skip-times").toString(), http = http)

        // 1440s matches fixture episodeLength (1441.2s / 1440.5s) within 2.0s tolerance
        val matched = client.get(malId = 1, episode = 1, audio = "sub", durationMs = 1_440_000L)
        assertEquals(12_500L, matched.intro?.startMs)
        assertEquals(102_500L, matched.intro?.endMs)
        assertEquals(1_320_000L, matched.outro?.startMs)

        // 1400s is 40s away -> must reject shifted crowd-sourced timestamps
        client.clearCache()
        val rejected = client.get(malId = 1, episode = 1, audio = "sub", durationMs = 1_400_000L)
        assertNull(rejected.intro)
        assertNull(rejected.outro)
    }

    @Test
    fun skipTimesWaterfallPrioritizesProviderThenChaptersThenAniSkip() = runBlocking {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path == "/anilist" -> MockResponse().setBody(loadFixture("anilist_media_cowboy_bebop.json"))
                    path == "/chapters.vtt" -> MockResponse().setBody(loadFixture("chapters.vtt"))
                    path.startsWith("/aniskip") -> MockResponse().setBody(loadFixture("aniskip_response.json"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val svc = AnimeService(
            metadata = AniListMetadataClient(endpointUrl = server.url("/anilist").toString(), http = http),
            skipClient = AniSkipClient(baseUrl = server.url("/aniskip").toString(), http = http),
            http = http,
        )

        // Provider supplies intro only; chapter VTT fills outro without overriding provider intro
        val streamWithProviderIntro = StreamInfo(
            referer = "",
            url = "https://cdn.example.com/ep1.m3u8",
            chapterUrl = server.url("/chapters.vtt").toString(),
            skipRanges = SkipRanges(intro = SkipRange(5_000L, 85_000L, "provider")),
        )
        val merged = svc.skipTimes("1:sub:1", streamWithProviderIntro, durationMs = 1_440_000L)
        assertEquals(5_000L, merged.intro?.startMs)
        assertEquals("provider", merged.intro?.source)
        assertEquals(1_320_000L, merged.outro?.startMs)
        assertEquals("chapters", merged.outro?.source)
    }

    @Test
    fun skipTimesMergesProviderHeadersWithRefererForChapterFetch() = runBlocking {
        val chapterRequests = mutableListOf<RecordedRequest>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path == "/anilist" -> MockResponse().setBody(loadFixture("anilist_media_cowboy_bebop.json"))
                    path == "/chapters.vtt" -> {
                        chapterRequests.add(request)
                        MockResponse().setBody(loadFixture("chapters.vtt"))
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        val svc = AnimeService(
            metadata = AniListMetadataClient(endpointUrl = server.url("/anilist").toString(), http = http),
            http = http,
        )

        val streamWithHeadersAndReferer = StreamInfo(
            url = "https://cdn.example.com/ep1.m3u8",
            referer = "https://embed.example/watch/1",
            headers = mapOf(
                "Origin" to "https://embed.example",
                "X-Provider-Auth" to "token-123",
                " " to "ignored",
                "X-Blank" to "   ",
            ),
            chapterUrl = server.url("/chapters.vtt").toString(),
        )
        val merged = svc.skipTimes("1:sub:1", streamWithHeadersAndReferer, durationMs = 1_440_000L)
        assertEquals(15_000L, merged.intro?.startMs)
        assertEquals(1_320_000L, merged.outro?.startMs)
        assertEquals(1, chapterRequests.size)
        assertEquals("https://embed.example", chapterRequests[0].getHeader("Origin"))
        assertEquals("token-123", chapterRequests[0].getHeader("X-Provider-Auth"))
        assertEquals("https://embed.example/watch/1", chapterRequests[0].getHeader("Referer"))
        assertNull(chapterRequests[0].getHeader("X-Blank"))

        val streamWithExplicitHeaderReferer = StreamInfo(
            url = "https://cdn.example.com/ep1.m3u8",
            referer = "https://fallback.example/",
            headers = mapOf(
                "Origin" to "https://custom.example",
                "referer" to "https://custom.example/player",
            ),
            chapterUrl = server.url("/chapters.vtt").toString(),
        )
        svc.skipTimes("1:sub:1", streamWithExplicitHeaderReferer, durationMs = 1_440_000L)
        assertEquals(2, chapterRequests.size)
        assertEquals("https://custom.example", chapterRequests[1].getHeader("Origin"))
        assertEquals("https://custom.example/player", chapterRequests[1].getHeader("Referer"))
    }
}
