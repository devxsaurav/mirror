package com.personal.mirror.tv

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreShelfKind
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.tv.ui.discovery.TvDiscoveryRequestGate
import com.personal.mirror.tv.ui.discovery.TvDiscoverySearchOutcome
import com.personal.mirror.tv.ui.discovery.TvMovieDiscoveryLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvMovieDiscoveryLogicTest {

    private fun sampleMovie(
        title: String = "Interstellar",
        year: String = "2014",
        genres: List<String> = listOf("Sci-Fi", "Drama"),
        imdbRating: Double? = 8.7,
    ) = DiscoveryMovie(
        imdbId = "tt0816692",
        title = title,
        year = year,
        poster = "https://images.metahub.space/poster/medium/tt0816692/img",
        genres = genres,
        imdbRating = imdbRating,
        overview = "Explorers travel through a wormhole in space.",
    )

    private fun sampleDetail(
        ott: Ott = Ott.PV,
        isSeries: Boolean = false,
        rating: String = "PG-13",
    ) = TitleDetail(
        id = "tv1",
        ott = ott,
        isSeries = isSeries,
        title = "Interstellar",
        year = "2014",
        rating = rating,
        runtime = "2h 49m",
        quality = "4K",
        desc = "Overview",
        backdrop = "",
        poster = "",
        langs = emptyList(),
        seasons = emptyList(),
        selectedSeasonId = "",
        episodes = null,
        suggest = emptyList(),
        epPosterTemplate = "",
    )

    @Test
    fun tvExploreShelvesShowTrendingAndHighlyRatedTogetherThenGenresByDefault() {
        val shelves = TvMovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = null,
            availableGenres = MovieDiscovery.genres,
        )
        assertEquals(ExploreShelfKind.TRENDING, shelves[0].kind)
        assertEquals(ExploreShelfKind.TOP_RATED, shelves[1].kind)
        assertTrue(shelves.size > 2)
        assertTrue(shelves.drop(2).all { it.kind == ExploreShelfKind.GENRE })
    }

    @Test
    fun tvExploreGenreFilterNarrowsBothRankingsAndDeduplicatesGenrePosters() {
        val filtered = TvMovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = "Action",
            availableGenres = MovieDiscovery.genres,
        )
        assertEquals(2, filtered.size)
        assertEquals("Action", filtered[0].genre)
        assertEquals("Action", filtered[1].genre)

        val allShelves = TvMovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = null,
            availableGenres = listOf("Sci-Fi"),
        )
        val shared = sampleMovie()
        val unique = (1..6).map { idx ->
            sampleMovie(title = "Sci-Fi $idx").copy(
                imdbId = "tt800000$idx",
                poster = "https://images.metahub.space/poster/medium/tt800000$idx/img",
            )
        }
        val deduped = TvMovieDiscoveryLogic.deduplicateExploreShelves(
            shelves = allShelves,
            rawMoviesByShelfId = mapOf(
                allShelves[0].id to listOf(shared),
                allShelves[1].id to listOf(shared),
                allShelves[2].id to (listOf(shared) + unique),
            ),
        )
        assertFalse(shared.imdbId in deduped[allShelves[2].id].orEmpty().map { it.imdbId })
    }

    @Test
    fun genreChoicesStartWithAllAndSkipDuplicateAll() {
        assertEquals(
            listOf(null, "Action", "Drama"),
            TvMovieDiscoveryLogic.genreChoices(listOf("All", "Action", "Drama", "drama")),
        )
    }

    @Test
    fun accessibleMovieLabelIncludesTitleYearScoreAndPosition() {
        val label = TvMovieDiscoveryLogic.accessibleMovieLabel(sampleMovie(), index = 0, total = 12)
        assertEquals("Interstellar, 2014, IMDb 8.7 out of 10, item 1 of 12", label)
    }

    @Test
    fun detailImdbRatingDedupesScoresWithoutBlockingCertificates() {
        assertTrue(TvMovieDiscoveryLogic.hasExistingNumericRating("IMDb 8.1/10"))
        assertFalse(TvMovieDiscoveryLogic.hasExistingNumericRating("U/A 16+"))
        assertTrue(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "PG-13"), 8.7))
        assertTrue(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "U/A 13+"), 8.7))
        assertTrue(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "IMDb 8.7/10"), 8.7))
        assertTrue(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "8.7/10"), 8.7))
        assertTrue(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(isSeries = true, rating = "PG-13"), 8.7))
        assertFalse(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(ott = Ott.ANIME, rating = ""), 8.7))
        assertFalse(TvMovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(ott = Ott.ANIME, isSeries = true, rating = "8.6 / 10"), 8.7))
        assertNull(TvMovieDiscoveryLogic.formatImdbScore(-1.0))
    }

    @Test
    fun buildDetailMetaLayoutPlacesImdbImmediatelyBesideYearForMoviesAndSeries() {
        val movieLayout = TvMovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(ott = Ott.PV, isSeries = false, rating = "PG-13"),
            imdbRating = 8.7,
        )
        assertEquals("PG-13", movieLayout.certificate)
        assertEquals("2014", movieLayout.year)
        assertEquals("IMDb 8.7/10", movieLayout.imdbLabel)
        assertEquals(listOf("2h 49m", "4K"), movieLayout.trailingItems)

        val seriesLayout = TvMovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(ott = Ott.HS, isSeries = true, rating = "U/A 16+").copy(
                year = "2025",
                runtime = "",
            ),
            imdbRating = 7.5,
        )
        assertEquals("U/A 16+", seriesLayout.certificate)
        assertEquals("2025", seriesLayout.year)
        assertEquals("IMDb 7.5/10", seriesLayout.imdbLabel)
        assertEquals(listOf("4K"), seriesLayout.trailingItems)

        val dedupedLayout = TvMovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(rating = "IMDb 8.7/10"),
            imdbRating = 8.7,
        )
        assertNull(dedupedLayout.certificate)
        assertEquals("IMDb 8.7/10", dedupedLayout.imdbLabel)

        val animeLayout = TvMovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(ott = Ott.ANIME, isSeries = true, rating = "8.6 / 10"),
            imdbRating = 8.9,
        )
        assertEquals("8.6 / 10", animeLayout.certificate)
        assertNull(animeLayout.imdbLabel)
    }

    @Test
    fun rankMirrorMatchesHandlesSingleExactAmbiguousAndEmptySafely() {
        val single = TvMovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(),
            UnifiedSearchResult(
                query = "Interstellar",
                items = listOf(SearchItem("p1", Ott.PV, "Interstellar", "", true)),
                countsByOtt = mapOf(Ott.PV to 1),
                failedOtts = emptySet(),
            ),
        )
        assertTrue(single is TvDiscoverySearchOutcome.SingleExact)
        assertEquals("p1", (single as TvDiscoverySearchOutcome.SingleExact).primary.item.id)

        val multiExact = TvMovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(),
            UnifiedSearchResult(
                query = "Interstellar",
                items = listOf(
                    SearchItem("n1", Ott.NF, "Interstellar", "", true),
                    SearchItem("p1", Ott.PV, "Interstellar", "", true),
                ),
                countsByOtt = mapOf(Ott.NF to 1, Ott.PV to 1),
                failedOtts = emptySet(),
            ),
        )
        assertTrue(multiExact is TvDiscoverySearchOutcome.Ambiguous)
        assertTrue((multiExact as TvDiscoverySearchOutcome.Ambiguous).hasExactMatches)

        val relatedOnly = TvMovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(),
            UnifiedSearchResult(
                query = "Interstellar",
                items = listOf(SearchItem("h1", Ott.HS, "The Science of Interstellar", "", true)),
                countsByOtt = mapOf(Ott.HS to 1),
                failedOtts = emptySet(),
            ),
        )
        assertTrue(relatedOnly is TvDiscoverySearchOutcome.Ambiguous)
        assertFalse((relatedOnly as TvDiscoverySearchOutcome.Ambiguous).hasExactMatches)

        val allFailed = TvMovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(),
            UnifiedSearchResult(
                query = "Interstellar",
                items = emptyList(),
                countsByOtt = emptyMap(),
                failedOtts = setOf(Ott.NF, Ott.PV, Ott.HS),
            ),
        )
        assertTrue(allFailed is TvDiscoverySearchOutcome.Error)
    }

    @Test
    fun requestGatePreventsStaleOverrides() {
        val gate = TvDiscoveryRequestGate()
        val t1 = gate.nextToken()
        val t2 = gate.nextToken()
        assertFalse(gate.isLatest(t1))
        assertTrue(gate.isLatest(t2))
    }

    @Test
    fun modeSubtitlesAreHonest() {
        assertEquals("Popular worldwide", TvMovieDiscoveryLogic.modeSubtitle(DiscoveryMode.TRENDING))
        assertEquals("IMDb 7.0+ among popular", TvMovieDiscoveryLogic.modeSubtitle(DiscoveryMode.TOP_RATED))
    }
}
