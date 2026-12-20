package com.personal.mirror.data.api

import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class NetMirrorClientTest {
    private lateinit var server: MockWebServer
    private var token = ""
    private val requests = java.util.concurrent.CopyOnWriteArrayList<RecordedRequest>()

    @Before
    fun setUp() {
        requests.clear()
        token = ""
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                val url = request.requestUrl ?: return MockResponse().setResponseCode(404)
                val path = url.encodedPath
                if (path == "/newtv/player.php" && !request.getHeader("usertoken").isNullOrEmpty()) {
                    val id = url.queryParameter("id").orEmpty()
                    val tok = request.getHeader("usertoken").orEmpty()
                    return MockResponse().setBody(
                        """{"status":"ok","video_link":"https://tv.imgcdn.kim/newtv/hls/nf/$id.m3u8?in=$tok::t","referer":"https://net52.cc","title":"T"}""",
                    )
                }
                val fixture = fixtureFor(path, request.getHeader("ott").orEmpty(), url.queryParameter("id").orEmpty(), url.queryParameter("s").orEmpty(), url.queryParameter("page").orEmpty(), request.getHeader("otp").orEmpty())
                    ?: return MockResponse().setResponseCode(404)
                val text = javaClass.classLoader!!.getResource("netmirror/$fixture")!!.readText()
                return MockResponse().setBody(text)
            }
        }
        server.start()
    }

    @Test
    fun retriesOnlyTheTransientlyFailedPlatform() = runTest {
        val original = server.dispatcher
        val attempts = java.util.concurrent.atomic.AtomicInteger()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.getHeader("ott") == "nf" && attempts.incrementAndGet() == 1) {
                    return MockResponse().setResponseCode(503)
                }
                return original.dispatch(request)
            }
        }
        val result = client().unifiedSearch("stranger")
        assertTrue(result.items.any { it.ott == Ott.NF })
        assertTrue(result.failedOtts.isEmpty())
        assertEquals(4, server.requestCount)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun client(): NetMirrorClient = NetMirrorClient(
        configProvider = { ApiConfig(baseUrl = server.url("/newtv/").toString()) },
        tokenProvider = { token },
    )

    private fun fixtureFor(path: String, ott: String, id: String, s: String, page: String, otp: String): String? =
        when (path) {
            "/newtv/main.php" -> "home_$ott.json"
            "/newtv/search.php" -> if (s == "stranger") "search_hit_nf.json" else "search_miss_nf.json"
            "/newtv/post.php" -> when (id) {
                "82813021" -> "post_movie_nf.json"
                "81762865" -> "post_series_nf.json"
                "70136120" -> "post_series_multi_nf.json"
                "0M1G8W35R6LZYZ25OYBKKX3PBF" -> "post_movie_pv.json"
                "0O0Y3RM5NIGN9SMVL6098UHNBR" -> "post_series_pv.json"
                "1271643838" -> "post_series_hs.json"
                else -> "post_unknown_nf.json"
            }
            "/newtv/episodes.php" -> when ("$id/$page") {
                "81762866/1" -> "episodes_nf.json"
                "70242419/2" -> "episodes_page2_nf.json"
                "70242419/3" -> "episodes_page3_nf.json"
                "70023522/1" -> "episodes_s1_nf.json"
                else -> null
            }
            "/newtv/player.php" -> "player_notoken_nf.json"
            "/newtv/otp.php" -> when (otp) {
                "" -> "otp_prompt.json"
                "111111" -> "otp_ok.json"
                else -> "otp_bad.json"
            }
            else -> null
        }

    @Test
    fun homeSendsRequiredHeadersAndParsesLayouts() = runTest {
        val c = client()
        val nf = c.home(Ott.NF)
        val req = requests.last()
        assertEquals(ApiConfig.DEFAULT_REQUESTED_WITH, req.getHeader("x-requested-with"))
        assertEquals("nf", req.getHeader("ott"))
        assertTrue(req.getHeader("User-Agent")!!.endsWith(" /OS.GatuNewTV v1.0"))

        assertEquals(27, nf.rows.size)
        assertFalse(nf.rows[0].isPortrait)
        assertEquals("https://imgcdn.kim/poster/341/81768525.jpg", nf.rows[0].items[0].poster)
        assertTrue(nf.rows[2].isPortrait)
        assertTrue(nf.rows[2].items[0].poster.startsWith("https://imgcdn.kim/poster/v/"))
        assertTrue(nf.slider.isNotEmpty())
        assertEquals("82813021", nf.slider[0].id)
    }

    @Test
    fun hotstarHomeUsesPortraitLayout() = runTest {
        val hs = client().home(Ott.HS)
        assertTrue(hs.rows[0].isPortrait)
        assertEquals("https://imgcdn.kim/hs/v/166/1260016021.jpg", hs.rows[0].items[0].poster)
    }

    @Test
    fun unifiedSearchMergesAcrossOttsAndHandlesNoResult() = runTest {
        val c = client()
        val hit = c.unifiedSearch("stranger")
        assertTrue(hit.items.isNotEmpty())
        assertEquals(3, hit.countsByOtt.size)
        assertEquals("Stranger", hit.items[0].title)

        val miss = c.unifiedSearch("zzqq")
        assertTrue(miss.items.isEmpty())
        assertTrue(miss.failedOtts.isEmpty())
    }

    @Test
    fun movieAndMultiSeasonSeriesParseCleanly() = runTest {
        val c = client()
        val movie = c.title(Ott.NF, "82813021")
        assertFalse(movie.isSeries)
        assertEquals("2026", movie.year)
        assertEquals("3h 52m", movie.runtime)
        assertEquals(5, movie.langs.size)
        assertEquals("", movie.imdbRating)
        assertNull(movie.episodes)

        val pvMovie = c.title(Ott.PV, "0M1G8W35R6LZYZ25OYBKKX3PBF")
        assertFalse(pvMovie.isSeries)
        assertEquals("Obsession", pvMovie.title)
        assertEquals("8", pvMovie.imdbRating)

        val series = c.title(Ott.NF, "70136120")
        assertTrue(series.isSeries)
        assertEquals(9, series.seasons.size)
        assertEquals("70242419", series.selectedSeasonId)
        assertEquals(10, series.episodes?.items?.size)
        assertEquals(2, series.episodes?.nextPage)

        val page2 = c.season(Ott.NF, "70242419", 2)
        assertEquals(10, page2.items.size)
        assertEquals(11, page2.items[0].num)
        assertTrue(page2.items[0].still.startsWith("https://imgcdn.kim/epimg/150/"))
        assertEquals(3, page2.nextPage)

        val page3 = c.season(Ott.NF, "70242419", 3)
        assertEquals(3, page3.items.size)
        assertNull(page3.nextPage)
    }

    @Test
    fun primeAndHotstarEpisodeRuntimesParse() = runTest {
        val c = client()
        val pv = c.title(Ott.PV, "0O0Y3RM5NIGN9SMVL6098UHNBR")
        assertEquals("38m", pv.episodes?.items?.first()?.runtime)
        assertEquals("7.2", pv.imdbRating)

        val hs = c.title(Ott.HS, "1271643838")
        assertEquals("36m", hs.episodes?.items?.first()?.runtime)
        assertEquals("Punishment Posting", hs.episodes?.items?.first()?.title)
        assertEquals("7.5", hs.imdbRating)
    }

    @Test
    fun resolveAndOtpFlowsWork() = runTest {
        val c = client()
        assertEquals("https://tv.imgcdn.kim/otp2.jpg", c.loginImage())

        val tok = c.login("111111")
        assertTrue(tok.contains("::ni"))

        val badResult = runCatching { c.login("123456") }
        assertTrue(badResult.exceptionOrNull() is NetMirrorException.BadOtp)

        val noTokResult = runCatching { c.resolve(Ott.NF, "82813021") }
        assertTrue(noTokResult.exceptionOrNull() is NetMirrorException.NoToken)

        token = tok
        val stream = c.resolve(Ott.NF, "82813021")
        assertTrue(stream.url.contains("in=$tok::t"))
        assertEquals("https://net52.cc", stream.referer)
        assertNotNull(stream)
    }

    @Test
    fun rejectsMissingEmptyOrUnknownStreamTokens() {
        assertTrue(
            NetMirrorClient.hasValidStreamToken(
                "https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=abc::def::1790701931::ni::t",
            ),
        )
        assertFalse(NetMirrorClient.hasValidStreamToken("https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8"))
        assertFalse(NetMirrorClient.hasValidStreamToken("https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in="))
        assertFalse(NetMirrorClient.hasValidStreamToken("https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=unknown::ni"))
        assertFalse(NetMirrorClient.hasValidStreamToken("https://tv.imgcdn.kim/newtv/hls/nf/123.m3u8?in=UNKNOWN::ni"))
    }

    @Test
    fun extractExplicitImdbRatingParsesMoreDetailsAndRejectsCertificates() {
        assertEquals(
            "8.1",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"more_details":[{"k":"IMDB Genres","v":"Drama"},{"k":"IMDB Rating","v":"8.1"}]}""",
                ),
            ),
        )
        assertEquals(
            "",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"moredetails":[{"k":"IMDB Rating","v":"U/A 16+"},{"k":"Maturity Desc","v":"7+"}]}""",
                ),
            ),
        )
        assertEquals(
            "7.4",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"more_details":{"imdb_rating":"7.4"}}""",
                ),
            ),
        )
        assertEquals(
            "8.3",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"more_details":{"imdbRating":"8.3"}}""",
                ),
            ),
        )
        assertEquals(
            "7.8",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"imdb_rating":"7.8","ua":"U/A 16+"}""",
                ),
            ),
        )
        assertEquals(
            "★ 8.2/10",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"moredetails":[{"label":"IMDb:","value":"★ 8.2/10"}]}""",
                ),
            ),
        )
        // Never confuse maturity, age rating, or generic numeric fields with an IMDb rating.
        assertEquals(
            "",
            NetMirrorClient.extractExplicitImdbRating(
                org.json.JSONObject(
                    """{"ua":"7","rating":"8.5","moredetails":[{"k":"Maturity Rating","v":"7"},{"k":"Age Rating","v":"10"}]}""",
                ),
            ),
        )
    }
}
