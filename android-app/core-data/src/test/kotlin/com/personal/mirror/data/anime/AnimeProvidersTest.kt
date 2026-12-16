package com.personal.mirror.data.anime

import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AnimeProvidersTest {
    private lateinit var server: MockWebServer
    private lateinit var http: AnimeHttpClient

    private val sampleMedia = AnimeMedia(
        id = 1,
        idMal = 1,
        format = "TV",
        status = "FINISHED",
        episodes = 26,
        duration = 24,
        startDate = AnimeStartDate(year = 1998),
        title = AnimeTitle(english = "Cowboy Bebop", romaji = "Cowboy Bebop"),
    )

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

    @Test
    fun pureKotlinParsingAndTitleMatchingHelpers() {
        // Pure-Kotlin RFC4648 base64 decoder (works on Android API 24+ and JVM unit tests)
        assertEquals("hello anime", AnimeParsing.base64DecodeString("aGVsbG8gYW5pbWU="))
        assertEquals("Cowboy & Bebop <1>", AnimeParsing.unescapeHtml("Cowboy &amp; Bebop &lt;1&gt;"))

        // Normalized matching preserves '?' and '!' while ignoring punctuation noise
        val kaguya = AnimeMedia(
            id = 112641,
            title = AnimeTitle(english = "Kaguya-sama: Love is War?"),
        )
        assertTrue(AnimeParsing.matches(kaguya, "Kaguya sama Love is War?"))
        assertFalse(AnimeParsing.matches(kaguya, "Kaguya-sama: Love is War"))

        assertEquals(
            "s1",
            AnimeParsing.uniqueMatch(
                sampleMedia,
                listOf(
                    AnimeParsing.TitleCandidate("s1", listOf("Cowboy Bebop")),
                    AnimeParsing.TitleCandidate("s2", listOf("Cowboy Bebop Movie")),
                ),
            ),
        )
        org.junit.Assert.assertThrows(com.personal.mirror.data.api.NetMirrorException.SourceUnavailable::class.java) {
            AnimeParsing.uniqueMatch(
                sampleMedia,
                listOf(
                    AnimeParsing.TitleCandidate("s1", listOf("Cowboy Bebop")),
                    AnimeParsing.TitleCandidate("s2", listOf("Cowboy Bebop")),
                ),
            )
        }
    }

    @Test
    fun anizoneScraperExtractsHlsSubtitlesAndChapters() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when (path) {
                    "/anime" -> MockResponse().setBody(
                        """<script>items: JSON.parse('[{"slug":"abc123","main_title":"Cowboy Bebop","start_year":1998}]')</script>""",
                    )
                    "/anime/abc123/1" -> MockResponse().setBody(
                        """
                        <script>
                        vidstackPlayer(JSON.parse('{"src":"https://cdn.anizone.test/ep1/master.m3u8","chapter":"$base/chapters.vtt","subtitles":[{"file":"https://cdn.anizone.test/ep1/en.vtt","title":"English","language":"en","format":"vtt","default":true}]}'))
                        </script>
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val provider = AnimeScraperProvider("anizone", base, http)
        val stream = provider.resolve(sampleMedia, episode = 1, audio = "sub")

        assertEquals("https://cdn.anizone.test/ep1/master.m3u8", stream.url)
        assertEquals(AnimeParsing.MIME_HLS, stream.mimeType)
        assertEquals("$base/anime/abc123/1", stream.referer)
        assertEquals("$base/chapters.vtt", stream.chapterUrl)
        assertEquals(1, stream.subtitles.size)
        assertEquals("English", stream.subtitles[0].label)
        assertEquals("en", stream.subtitles[0].language)
        assertTrue(stream.subtitles[0].isDefault)
    }

    @Test
    fun animeOnsenProviderExtractsBearerHeadersSubtitlesAndSkips() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        // AnimeOnsen shifts each decoded session cookie byte by +1; "abc" shifted by -1 is "`ab" -> base64 "YGFi"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when (path) {
                    "/" -> MockResponse()
                        .addHeader("Set-Cookie", "ao.session=YGFi; Path=/")
                        .setBody(
                            """
                            <html><head>
                            <meta name="ao-api-origin" content="$base">
                            <meta name="ao-search-origin" content="$base">
                            <meta name="ao-search-token" content="stoken">
                            </head></html>
                            """.trimIndent(),
                        )
                    "/multi-search" -> MockResponse().setBody(
                        """{"results":[{"hits":[{"content_id":"ao-1","content_title":"Cowboy Bebop","content_title_en":"Cowboy Bebop"}]}]}""",
                    )
                    "/v4/content/ao-1/episodes" -> MockResponse().setBody(
                        """{"1":{"contentTitle":"Asteroid Blues"}}""",
                    )
                    "/v4/content/ao-1/video/1" -> {
                        assertEquals("Bearer abc", request.getHeader("Authorization"))
                        MockResponse().setBody(
                            """
                            {
                              "uri": {
                                "stream": "https://cdn.onsen.test/1/master.m3u8",
                                "subtitles": { "en-US": "https://cdn.onsen.test/1/en.vtt" }
                              },
                              "metadata": {
                                "is_movie": false,
                                "mal_id": 1,
                                "subtitles": { "en-US": "English" },
                                "episode": [
                                  { "skipIntro_s": 10, "skipIntro_e": 95 }
                                ]
                              }
                            }
                            """.trimIndent(),
                        )
                    }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val provider = AnimeReferenceProvider("animeonsen", base, http)
        val stream = provider.resolve(sampleMedia, episode = 1, audio = "sub")

        assertEquals("https://cdn.onsen.test/1/master.m3u8", stream.url)
        assertEquals("Bearer abc", stream.headers["Authorization"])
        assertEquals(1, stream.subtitles.size)
        assertEquals("en-US", stream.subtitles[0].language)
        assertEquals("English", stream.subtitles[0].label)
        assertNotNull(stream.skipRanges.intro)
        assertEquals(10_000L, stream.skipRanges.intro!!.startMs)
        assertEquals(95_000L, stream.skipRanges.intro!!.endMs)
    }

    @Test
    fun senshiProviderResolvesStreamAndMalEpisodeSkips() = runBlocking {
        val base = server.url("/").toString().trimEnd('/')
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when (path) {
                    "/episode-embeds/1/1" -> MockResponse().setBody(
                        """[{"status":"sub","remote_source_id":"rem-1"}]""",
                    )
                    "/_v1/sources" -> MockResponse().setBody(
                        """
                        [
                          {
                            "source": { "src": "https://cdn.senshi.test/ep1.m3u8", "audio": "sub" },
                            "tracks": [{ "vtt_url": "https://cdn.senshi.test/en.vtt", "label": "English", "default": true }]
                          }
                        ]
                        """.trimIndent(),
                    )
                    "/episodes/1" -> MockResponse().setBody(
                        """[{"number":1,"intro":{"start":14,"end":104},"outro":{"start":1330,"end":1420}}]""",
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }

        val provider = AnimeReferenceProvider("senshi", base, http, secondaryUrl = base)
        val stream = provider.resolve(sampleMedia, episode = 1, audio = "sub")
        assertEquals("https://cdn.senshi.test/ep1.m3u8", stream.url)
        assertEquals("$base/", stream.referer)
        assertEquals(1, stream.subtitles.size)
        assertEquals("en", stream.subtitles[0].language)

        val skips = provider.fetchSenshiSkipRanges(malId = 1, episode = 1)
        assertEquals(14_000L, skips.intro?.startMs)
        assertEquals(104_000L, skips.intro?.endMs)
        assertEquals(1_330_000L, skips.outro?.startMs)
    }
}
