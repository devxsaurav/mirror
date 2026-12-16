package com.personal.mirror.data.discovery

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.TitleDetail
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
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
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class MovieDiscoveryTest {
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<RecordedRequest>()
    private val failAll = AtomicBoolean(false)
    private val nowMs = AtomicLong(0L)

    @Before
    fun setUp() {
        requests.clear()
        failAll.set(false)
        nowMs.set(utcMillis(2026, Calendar.JUNE, 15))

        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.add(request)
                if (failAll.get()) {
                    return MockResponse().setResponseCode(500).setBody("upstream down")
                }
                val path = request.requestUrl?.encodedPath.orEmpty()
                when (path) {
                    "/catalog/movie/top/search=The%20Matrix.json" -> {
                        return MockResponse().setBody("""{"metas":[{"type":"movie","id":"tt0133093","name":"The Matrix","releaseInfo":"1999"}]}""")
                    }
                    "/meta/movie/tt0133093.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt0133093","name":"The Matrix","year":"1999","imdbRating":"8.7"}}""")
                    }
                    "/catalog/movie/top/search=Undated%20Matrix.json" -> {
                        return MockResponse().setBody("""{"metas":[{"type":"movie","id":"tt0133094","name":"Undated Matrix"}]}""")
                    }
                    "/meta/movie/tt0133094.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt0133094","name":"Undated Matrix","releaseInfo":"1999","imdbRating":"8.7"}}""")
                    }
                    "/catalog/movie/top/search=Sparse%20Dune.json" -> {
                        return MockResponse().setBody(
                            """{"metas":[
                                {"type":"movie","id":"tt1160419","name":"Sparse Dune"},
                                {"type":"movie","id":"tt0087182","name":"Sparse Dune"}
                            ]}""",
                        )
                    }
                    "/meta/movie/tt1160419.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt1160419","name":"Sparse Dune","releaseInfo":"2021","imdbRating":"8.0"}}""")
                    }
                    "/meta/movie/tt0087182.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt0087182","name":"Sparse Dune","releaseInfo":"1984","imdbRating":"6.3"}}""")
                    }
                    "/catalog/movie/top/search=Sparse%20Ambiguous.json" -> {
                        return MockResponse().setBody(
                            """{"metas":[
                                {"type":"movie","id":"tt3330001","name":"Sparse Ambiguous"},
                                {"type":"movie","id":"tt3330002","name":"Sparse Ambiguous"}
                            ]}""",
                        )
                    }
                    "/meta/movie/tt3330001.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt3330001","name":"Sparse Ambiguous","releaseInfo":"2023","imdbRating":"7.1"}}""")
                    }
                    "/meta/movie/tt3330002.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"movie","id":"tt3330002","name":"Sparse Ambiguous","releaseInfo":"2023","imdbRating":"6.4"}}""")
                    }
                    "/catalog/movie/top/search=Too%20Many%20Undated.json" -> {
                        return MockResponse().setBody(
                            """{"metas":[
                                {"type":"movie","id":"tt4440001","name":"Too Many Undated"},
                                {"type":"movie","id":"tt4440002","name":"Too Many Undated"},
                                {"type":"movie","id":"tt4440003","name":"Too Many Undated"},
                                {"type":"movie","id":"tt4440004","name":"Too Many Undated"},
                                {"type":"movie","id":"tt4440005","name":"Too Many Undated"}
                            ]}""",
                        )
                    }
                    "/catalog/movie/top/search=Wrong%20Meta%20Type.json" -> {
                        return MockResponse().setBody("""{"metas":[{"id":"tt5550001","name":"Wrong Meta Type","releaseInfo":"2020"}]}""")
                    }
                    "/meta/movie/tt5550001.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"series","id":"tt5550001","name":"Wrong Meta Type","releaseInfo":"2020","imdbRating":"8.8"}}""")
                    }
                    "/catalog/series/top/search=Breaking%20Bad.json" -> {
                        return MockResponse().setBody("""{"metas":[{"type":"series","id":"tt0903747","name":"Breaking Bad","releaseInfo":"2008\u20132013"}]}""")
                    }
                    "/meta/series/tt0903747.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"series","id":"tt0903747","name":"Breaking Bad","releaseInfo":"2008\u20132013","imdbRating":"9.5"}}""")
                    }
                    "/catalog/series/top/search=Stranger%20Things.json" -> {
                        return MockResponse().setBody("""{"metas":[{"type":"series","id":"tt4574334","name":"Stranger Things","releaseInfo":"2016\u2013"}]}""")
                    }
                    "/meta/series/tt4574334.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"series","id":"tt4574334","name":"Stranger Things","releaseInfo":"2016-","imdbRating":"8.7"}}""")
                    }
                    "/catalog/series/top/search=The%20Boys.json" -> {
                        return MockResponse().setBody("""{"metas":[{"type":"series","id":"tt1190634","name":"The Boys","releaseInfo":"2019\u2013ongoing"}]}""")
                    }
                    "/meta/series/tt1190634.json" -> {
                        return MockResponse().setBody("""{"meta":{"type":"series","id":"tt1190634","name":"The Boys","releaseInfo":"2019-ongoing","imdbRating":"8.7"}}""")
                    }
                    "/catalog/series/top/search=Dune.json" -> {
                        return MockResponse().setBody(loadFixture("search_dune.json"))
                    }
                    "/catalog/series/top/search=Am%C3%A9lie%20%26%20Co..json" -> {
                        return MockResponse().setBody(loadFixture("search_mixed_types.json"))
                    }
                }
                val fixture = when (path) {
                    "/catalog/movie/top.json" -> "top_all.json"
                    "/catalog/movie/top/skip=48.json" -> "top_all_48.json"
                    "/catalog/movie/imdbRating.json" -> "imdb_all_0.json"
                    "/catalog/movie/imdbRating/skip=48.json" -> "imdb_all_48.json"
                    "/catalog/movie/top/genre=Action.json" -> "top_action.json"
                    "/catalog/movie/imdbRating/genre=Action.json" -> "imdb_action_0.json"
                    "/catalog/movie/top/search=Dune.json" -> "search_dune.json"
                    "/catalog/movie/top/search=The%20Killer.json" -> "search_ambiguous.json"
                    "/catalog/movie/top/search=Am%C3%A9lie%20%26%20Co..json" -> "search_mixed_types.json"
                    "/catalog/movie/top/search=Adult%20Exact.json" -> "search_mixed_types.json"
                    else -> null
                } ?: return MockResponse().setResponseCode(404)
                return MockResponse().setBody(loadFixture(fixture))
            }
        }
        server.start()

        MovieDiscovery.configureForTesting(
            MovieDiscoveryClient(
                baseUrl = server.url("/").toString(),
                httpClient = OkHttpClient(),
                clockMs = { nowMs.get() },
            ),
        )
    }

    @After
    fun tearDown() {
        MovieDiscovery.resetForTesting()
        server.shutdown()
    }

    private fun loadFixture(name: String): String =
        javaClass.classLoader!!.getResource("discovery/$name")!!.readText()

    private fun utcMillis(year: Int, monthZeroBased: Int, day: Int): Long =
        Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            clear()
            set(year, monthZeroBased, day, 12, 0, 0)
        }.timeInMillis

    private fun sampleDetail(
        ott: Ott = Ott.NF,
        isSeries: Boolean = false,
        title: String = "Dune",
        year: String = "2021",
        rating: String = "U/A 16+",
        imdbRating: String = "",
    ): TitleDetail = TitleDetail(
        id = "id-1",
        ott = ott,
        isSeries = isSeries,
        title = title,
        year = year,
        rating = rating,
        runtime = "2h 35m",
        quality = "HD",
        desc = "Synopsis",
        backdrop = "",
        poster = "",
        langs = emptyList(),
        seasons = emptyList(),
        selectedSeasonId = "",
        episodes = null,
        suggest = emptyList(),
        epPosterTemplate = "",
        imdbRating = imdbRating,
    )

    @Test
    fun genresExcludeAllAndAdult() {
        assertTrue(MovieDiscovery.genres.isNotEmpty())
        assertFalse(MovieDiscovery.genres.any { it.equals("All", ignoreCase = true) })
        assertFalse(MovieDiscovery.genres.any { it.equals("Adult", ignoreCase = true) })
        assertTrue("Action" in MovieDiscovery.genres)
        assertTrue("Sci-Fi" in MovieDiscovery.genres)
    }

    @Test
    fun trendingPreservesPopularOrderFiltersInvalidAndSendsNoAppCredentials() = runTest {
        val list = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)

        assertEquals(
            listOf("tt15239678", "tt0816692", "tt2026003", "tt1000001", "tt1000002", "tt1000003"),
            list.map { it.imdbId },
        )
        assertEquals(8.5, list[0].imdbRating!!, 0.001)
        assertEquals(8.7, list[1].imdbRating!!, 0.001)
        assertEquals(7.4, list[2].imdbRating!!, 0.001)
        assertEquals(6.4, list[3].imdbRating!!, 0.001)
        assertNull(list[4].imdbRating)
        assertNull(list[5].imdbRating)
        assertEquals("A bold & sharp story.", list[5].overview)

        assertEquals(1, requests.size)
        val req = requests.single()
        assertEquals("/catalog/movie/top.json", req.requestUrl?.encodedPath)
        assertNull(req.getHeader("x-requested-with"))
        assertNull(req.getHeader("ott"))
        assertNull(req.getHeader("usertoken"))
        assertNull(req.getHeader("otp"))
        assertFalse(req.getHeader("User-Agent").orEmpty().contains("Netmirror", ignoreCase = true))
    }

    @Test
    fun topRatedSamplesBothFeedsFiltersSevenPlusDedupsMergesAndSortsDescending() = runTest {
        val list = MovieDiscovery.movies(DiscoveryMode.TOP_RATED, null)

        assertEquals(
            listOf(
                "tt0111161",
                "tt0068646",
                "tt0468569",
                "tt0137523",
                "tt1375666",
                "tt0109830",
                "tt0816692",
                "tt0133093",
                "tt15239678",
                "tt2026003",
            ),
            list.map { it.imdbId },
        )
        assertEquals(
            listOf(9.3, 9.2, 9.0, 8.8, 8.8, 8.8, 8.7, 8.7, 8.5, 7.4),
            list.map { it.imdbRating },
        )
        assertTrue(list.all { (it.imdbRating ?: 0.0) >= 7.0 })

        // Verify duplicate tt0816692 merged poster and overview from imdb_all_0.json.
        val interstellar = list.first { it.imdbId == "tt0816692" }
        assertEquals("https://images.metahub.space/poster/small/tt0816692/img", interstellar.poster)
        assertEquals("A team of explorers travel through a wormhole in space.", interstellar.overview)

        val paths = requests.map { it.requestUrl?.encodedPath }.toSet()
        assertEquals(
            setOf(
                "/catalog/movie/top.json",
                "/catalog/movie/top/skip=48.json",
                "/catalog/movie/imdbRating.json",
                "/catalog/movie/imdbRating/skip=48.json",
            ),
            paths,
        )
    }

    @Test
    fun sparseSearchUsesVerifiedMetadataAndCachesScore() = runTest {
        val movie = sampleDetail(title = "The Matrix", year = "1999", imdbRating = "")
        repeat(2) { assertEquals(8.7, MovieDiscovery.imdbRating(movie)) }
        assertEquals(2, requests.size)
    }

    @Test
    fun genreFilteringWorksForTrendingAndTopRatedAndBlocksAdult() = runTest {
        assertTrue(MovieDiscovery.movies(DiscoveryMode.TRENDING, "Adult").isEmpty())
        assertEquals(0, requests.size)

        val trendingAction = MovieDiscovery.movies(DiscoveryMode.TRENDING, "action")
        assertEquals(listOf("tt2911666", "tt1392190", "tt2000001"), trendingAction.map { it.imdbId })

        // Top rated reuses cached top/genre=Action.json and tolerates missing skip=48 pages.
        val topAction = MovieDiscovery.movies(DiscoveryMode.TOP_RATED, "Action")
        assertEquals(
            listOf("tt0468569", "tt0095016", "tt1392190", "tt2911666"),
            topAction.map { it.imdbId },
        )
        assertEquals(listOf(9.0, 8.2, 8.1, 7.4), topAction.map { it.imdbRating })
    }

    @Test
    fun cachesWithinTtlAndReturnsStaleOnUpstreamFailure() = runTest {
        val initial = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)
        assertEquals(6, initial.size)
        assertEquals(1, requests.size)

        // Within TTL: served from memory without network call.
        nowMs.addAndGet(MovieDiscoveryClient.DISCOVERY_TTL_MS - 1_000L)
        val cached = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)
        assertEquals(initial, cached)
        assertEquals(1, requests.size)

        // Past TTL with upstream failure: returns stale cached list instead of failing.
        nowMs.addAndGet(2_000L)
        failAll.set(true)
        val stale = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)
        assertEquals(initial, stale)
        assertEquals(2, requests.size)

        // Cold-start failure with no stale cache propagates error.
        val coldFailure = runCatching { MovieDiscovery.movies(DiscoveryMode.TRENDING, "Comedy") }
        assertNotNull(coldFailure.exceptionOrNull())
    }

    @Test
    fun forceRefreshAndClearCacheControlFreshFetchesSafely() = runTest {
        val initial = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)
        assertEquals(1, requests.size)

        // Force refresh bypasses unexpired TTL and hits network again.
        val refreshed = MovieDiscovery.movies(DiscoveryMode.TRENDING, null, forceRefresh = true)
        assertEquals(initial, refreshed)
        assertEquals(2, requests.size)

        // Force refresh during upstream outage still falls back to cached data.
        failAll.set(true)
        val staleFallback = MovieDiscovery.movies(DiscoveryMode.TRENDING, null, forceRefresh = true)
        assertEquals(initial, staleFallback)
        assertEquals(3, requests.size)

        // clearCache drops in-memory entries so subsequent calls require fresh upstream data.
        failAll.set(false)
        MovieDiscovery.clearCache()
        val afterClear = MovieDiscovery.movies(DiscoveryMode.TRENDING, null)
        assertEquals(initial, afterClear)
        assertEquals(4, requests.size)
    }

    @Test
    fun imdbRatingPrefersMoreDetailsAndRejectsAnimeAndCertificates() = runTest {
        // Explicit IMDb rating from more_details returns immediately without Cinemeta call.
        val pvMovie = sampleDetail(ott = Ott.PV, isSeries = false, title = "Obsession", year = "2026", rating = "U/A 18+ [A]", imdbRating = "8")
        assertEquals(8.0, MovieDiscovery.explicitImdbRating(pvMovie)!!, 0.001)
        assertEquals(8.0, MovieDiscovery.cachedImdbRating(pvMovie)!!, 0.001)
        assertEquals(8.0, MovieDiscovery.imdbRating(pvMovie)!!, 0.001)

        val pvSeries = sampleDetail(ott = Ott.PV, isSeries = true, title = "Gram Chikitsalay", year = "2025", rating = "U/A 16+", imdbRating = "7.2")
        assertEquals(7.2, MovieDiscovery.explicitImdbRating(pvSeries)!!, 0.001)
        assertEquals(7.2, MovieDiscovery.cachedImdbRating(pvSeries)!!, 0.001)
        assertEquals(7.2, MovieDiscovery.imdbRating(pvSeries)!!, 0.001)

        // Anime titles never return IMDb scores (even when AniList score is in detail.rating or imdbRating is populated).
        val anime = sampleDetail(ott = Ott.ANIME, isSeries = true, title = "Cowboy Bebop", year = "1998", rating = "8.6 / 10", imdbRating = "8.9")
        assertNull(MovieDiscovery.explicitImdbRating(anime))
        assertNull(MovieDiscovery.cachedImdbRating(anime))
        assertNull(MovieDiscovery.imdbRating(anime))

        assertEquals(0, requests.size)

        // Series lookup queries /catalog/series/ and never matches movie-only entries of the same title/year.
        val nfSeries = sampleDetail(ott = Ott.NF, isSeries = true, title = "Dune", year = "2021", rating = "U/A 16+", imdbRating = "")
        assertNull(MovieDiscovery.imdbRating(nfSeries))
        assertEquals(1, requests.size)
        assertEquals("/catalog/series/top/search=Dune.json", requests.single().requestUrl?.encodedPath)
    }

    @Test
    fun seriesLookupHandlesReleaseInfoRangesSparseMetaFollowUpAndExactStartYear() = runTest {
        val breakingBad = sampleDetail(ott = Ott.NF, isSeries = true, title = "Breaking Bad", year = "2008", rating = "U/A 18+")
        assertEquals(9.5, MovieDiscovery.imdbRating(breakingBad)!!, 0.001)
        assertEquals(2, requests.size)
        assertEquals(
            listOf("/catalog/series/top/search=Breaking%20Bad.json", "/meta/series/tt0903747.json"),
            requests.map { it.requestUrl?.encodedPath },
        )
        // Series requests stay keyless with no NetMirror credentials.
        requests.forEach { req ->
            assertNull(req.getHeader("x-requested-with"))
            assertNull(req.getHeader("ott"))
            assertNull(req.getHeader("usertoken"))
        }

        // Cached synchronously and reused without extra network requests (even with range year).
        assertEquals(9.5, MovieDiscovery.cachedImdbRating(breakingBad)!!, 0.001)
        val breakingBadRange = breakingBad.copy(year = "2008\u20132013")
        assertEquals(9.5, MovieDiscovery.cachedImdbRating(breakingBadRange)!!, 0.001)
        assertEquals(9.5, MovieDiscovery.imdbRating(breakingBadRange)!!, 0.001)
        assertEquals(2, requests.size)

        // End year (2013) does NOT match start year (2008) of 2008-2013 series.
        val wrongEndYear = breakingBad.copy(year = "2013")
        assertNull(MovieDiscovery.imdbRating(wrongEndYear))

        // Ongoing series range ("2016–" / "2016-" / "2019–ongoing") resolves start year cleanly.
        val strangerThings = sampleDetail(ott = Ott.NF, isSeries = true, title = "Stranger Things", year = "2016", rating = "U/A 16+")
        assertEquals(8.7, MovieDiscovery.imdbRating(strangerThings)!!, 0.001)

        val theBoys = sampleDetail(ott = Ott.PV, isSeries = true, title = "The Boys", year = "2019\u2013ongoing", rating = "A")
        assertEquals(8.7, MovieDiscovery.imdbRating(theBoys)!!, 0.001)
    }

    @Test
    fun sparseUndatedSearchVerifiesViaBoundedMetaFollowUpAndOmitsUncertainMatches() = runTest {
        // Single undated sparse search entry resolves via verified /meta/movie/{id}.json.
        val undatedSingle = sampleDetail(title = "Undated Matrix", year = "1999")
        assertEquals(8.7, MovieDiscovery.imdbRating(undatedSingle)!!, 0.001)

        // Two undated entries sharing a title disambiguate cleanly by exact start year in /meta/.
        val sparseDune2021 = sampleDetail(title = "Sparse Dune", year = "2021")
        assertEquals(8.0, MovieDiscovery.imdbRating(sparseDune2021)!!, 0.001)
        val sparseDune1984 = sampleDetail(title = "Sparse Dune", year = "1984")
        assertEquals(6.3, MovieDiscovery.imdbRating(sparseDune1984)!!, 0.001)

        // Two undated entries with identical verified year remain ambiguous and are omitted.
        val sparseAmbiguous = sampleDetail(title = "Sparse Ambiguous", year = "2023")
        assertNull(MovieDiscovery.imdbRating(sparseAmbiguous))

        // Exceeding bounded undated candidate limit omits without fanning out metadata calls.
        val beforeTooMany = requests.size
        assertNull(MovieDiscovery.imdbRating(sampleDetail(title = "Too Many Undated", year = "2022")))
        assertEquals(beforeTooMany + 1, requests.size)

        // Meta follow-up with mismatched media type (series instead of movie) is rejected.
        assertNull(MovieDiscovery.imdbRating(sampleDetail(title = "Wrong Meta Type", year = "2020")))
    }

    @Test
    fun movieAndSeriesSharingTitleAndYearUseSeparateLookupsAndCaches() = runTest {
        val movie = sampleDetail(isSeries = false, title = "Amélie & Co.", year = "2001", rating = "U/A 7+")
        val series = sampleDetail(isSeries = true, title = "Amélie & Co.", year = "2001", rating = "U/A 7+")

        assertEquals(8.3, MovieDiscovery.imdbRating(movie)!!, 0.001)
        assertEquals(9.1, MovieDiscovery.imdbRating(series)!!, 0.001)
        assertEquals(2, requests.size)
        assertEquals(
            listOf(
                "/catalog/movie/top/search=Am%C3%A9lie%20%26%20Co..json",
                "/catalog/series/top/search=Am%C3%A9lie%20%26%20Co..json",
            ),
            requests.map { it.requestUrl?.encodedPath },
        )

        // Subsequent lookups read separate cache entries without cross-contamination or extra calls.
        assertEquals(8.3, MovieDiscovery.cachedImdbRating(movie)!!, 0.001)
        assertEquals(9.1, MovieDiscovery.cachedImdbRating(series)!!, 0.001)
        assertEquals(8.3, MovieDiscovery.imdbRating(movie)!!, 0.001)
        assertEquals(9.1, MovieDiscovery.imdbRating(series)!!, 0.001)
        assertEquals(2, requests.size)
    }

    @Test
    fun yearParserHandlesSeriesRangesAndRejectsMalformedOrMovieRanges() {
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008", allowRange = false))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008-01-20T00:00:00.000Z", allowRange = false))
        assertNull(MovieDiscoveryClient.parseYearInt("2008-2013", allowRange = false))
        assertNull(MovieDiscoveryClient.parseYearInt("2016-ongoing", allowRange = false))

        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008-2013", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008\u20132013", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008\u20142013", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008-", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008\u2013", allowRange = true))
        assertEquals(2008, MovieDiscoveryClient.parseYearInt("2008 - present", allowRange = true))
        assertEquals(2016, MovieDiscoveryClient.parseYearInt("2016-ongoing", allowRange = true))
        assertEquals(2016, MovieDiscoveryClient.parseYearInt("2016\u2013ongoing", allowRange = true))
        assertEquals(2016, MovieDiscoveryClient.parseYearInt("2016 - Ongoing", allowRange = true))

        assertNull(MovieDiscoveryClient.parseYearInt("-2013", allowRange = true))
        assertNull(MovieDiscoveryClient.parseYearInt("\u20132013", allowRange = true))
        assertNull(MovieDiscoveryClient.parseYearInt("2013-2008", allowRange = true))
        assertNull(MovieDiscoveryClient.parseYearInt("TBD", allowRange = true))
    }

    @Test
    fun imdbRatingStrictCinemetaFallbackRequiresExactNormalizedTitleYearAndUnambiguity() = runTest {
        // Exact title + year match (ignores 1984 movie, 2024 sequel, 2000 series).
        val dune2021 = sampleDetail(title = "Dune", year = "2021", rating = "U/A 13+")
        assertEquals(8.0, MovieDiscovery.imdbRating(dune2021)!!, 0.001)
        assertEquals(1, requests.size)

        // Cached hit within TTL.
        assertEquals(8.0, MovieDiscovery.imdbRating(dune2021)!!, 0.001)
        assertEquals(1, requests.size)

        // Exact year 1984 matches the 1984 Dune film.
        val dune1984 = sampleDetail(title = "Dune", year = "1984", rating = "PG-13")
        assertEquals(6.3, MovieDiscovery.imdbRating(dune1984)!!, 0.001)

        // Off-by-one year does NOT fuzzy match.
        val duneWrongYear = sampleDetail(title = "Dune", year = "2020", rating = "U/A 13+")
        assertNull(MovieDiscovery.imdbRating(duneWrongYear))

        // Prefix/partial title does NOT match "Dune: Part Two" (2024).
        val dune2024Partial = sampleDetail(title = "Dune", year = "2024", rating = "U/A 13+")
        assertNull(MovieDiscovery.imdbRating(dune2024Partial))

        // Missing year returns null without network call.
        val beforeNoYear = requests.size
        assertNull(MovieDiscovery.imdbRating(sampleDetail(title = "Dune", year = "")))
        assertEquals(beforeNoYear, requests.size)

        // Ambiguous two distinct movies with identical title + year returns null.
        val ambiguous = sampleDetail(title = "The Killer", year = "2023", rating = "18+")
        assertNull(MovieDiscovery.imdbRating(ambiguous))

        // Diacritics & punctuation normalize identically; series entry ignored so movie is unambiguous.
        val normalized = sampleDetail(title = "Amélie & Co.", year = "2001", rating = "U/A 7+")
        assertEquals(8.3, MovieDiscovery.imdbRating(normalized)!!, 0.001)

        // Adult exact match excluded.
        val adult = sampleDetail(title = "Adult Exact", year = "2022", rating = "18+")
        assertNull(MovieDiscovery.imdbRating(adult))

        // Post-TTL network failure returns stale cached rating instead of null.
        nowMs.addAndGet(MovieDiscoveryClient.RATING_HIT_TTL_MS + 1_000L)
        failAll.set(true)
        assertEquals(8.0, MovieDiscovery.imdbRating(dune2021)!!, 0.001)
    }

    @Test
    fun ratingNormalizerRejectsCertificatesAndOutOfRangeValues() {
        assertEquals(8.0, MovieDiscoveryClient.normalizeImdbRating("8")!!, 0.001)
        assertEquals(8.4, MovieDiscoveryClient.normalizeImdbRating("8.4 / 10")!!, 0.001)
        assertEquals(7.9, MovieDiscoveryClient.normalizeImdbRating("IMDb: 7.9/10")!!, 0.001)
        assertEquals(8.5, MovieDiscoveryClient.normalizeImdbRating("8.46")!!, 0.001)
        assertEquals(10.0, MovieDiscoveryClient.normalizeImdbRating(10)!!, 0.001)

        assertNull(MovieDiscoveryClient.normalizeImdbRating("U/A 18+ [A]"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("U/A 16+"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("U/A 7+"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("7+"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("TV-Y7"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("TV-14"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("PG-13"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("12A"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("85%"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("4/5"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("0"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("0.0"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("10.5"))
        assertNull(MovieDiscoveryClient.normalizeImdbRating("N/A"))
    }

    @Test
    fun concurrentCallsRemainThreadSafe() = runTest {
        val jobs = (1..8).map { idx ->
            async {
                if (idx % 2 == 0) {
                    MovieDiscovery.movies(DiscoveryMode.TOP_RATED, null).size
                } else {
                    MovieDiscovery.movies(DiscoveryMode.TRENDING, null).size
                }
            }
        }
        val sizes = jobs.awaitAll()
        assertEquals(listOf(6, 10, 6, 10, 6, 10, 6, 10), sizes)
    }
}
