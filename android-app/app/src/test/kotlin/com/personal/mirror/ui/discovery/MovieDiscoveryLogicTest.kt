package com.personal.mirror.ui.discovery

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreShelfKind
import com.personal.mirror.data.discovery.MovieDiscovery
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MovieDiscoveryLogicTest {

    private fun sampleMovie(
        title: String = "Dune",
        year: String = "2021",
        genres: List<String> = listOf("Sci-Fi", "Adventure"),
        imdbRating: Double? = 8.0,
    ) = DiscoveryMovie(
        imdbId = "tt1160419",
        title = title,
        year = year,
        poster = "https://images.metahub.space/poster/medium/tt1160419/img",
        genres = genres,
        imdbRating = imdbRating,
        overview = "Paul Atreides arrives on Arrakis.",
    )

    private fun sampleDetail(
        ott: Ott = Ott.NF,
        isSeries: Boolean = false,
        rating: String = "U/A 13+",
    ) = TitleDetail(
        id = "m1",
        ott = ott,
        isSeries = isSeries,
        title = "Dune",
        year = "2021",
        rating = rating,
        runtime = "2h 35m",
        quality = "HD",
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
    fun exploreShelvesShowTrendingAndHighlyRatedTogetherThenGenresByDefault() {
        val shelves = MovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = null,
            availableGenres = MovieDiscovery.genres,
        )
        assertEquals(ExploreShelfKind.TRENDING, shelves[0].kind)
        assertEquals(ExploreShelfKind.TOP_RATED, shelves[1].kind)
        assertTrue(shelves.size > 2)
        assertTrue(shelves.drop(2).all { it.kind == ExploreShelfKind.GENRE })
    }

    @Test
    fun exploreGenreFilterNarrowsBothRankingsAndResetsCleanly() {
        val filtered = MovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = "Sci-Fi",
            availableGenres = MovieDiscovery.genres,
        )
        assertEquals(2, filtered.size)
        assertEquals("Sci-Fi", filtered[0].genre)
        assertEquals("Sci-Fi", filtered[1].genre)
        assertEquals(DiscoveryMode.TRENDING, filtered[0].mode)
        assertEquals(DiscoveryMode.TOP_RATED, filtered[1].mode)

        val reset = MovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = null,
            availableGenres = MovieDiscovery.genres,
        )
        assertTrue(reset.size > 2)
        assertNull(reset[0].genre)
        assertNull(reset[1].genre)
    }

    @Test
    fun exploreDeduplicatesRepeatedPostersInGenreShelves() {
        val shelves = MovieDiscoveryLogic.buildExploreShelves(
            selectedGenre = null,
            availableGenres = listOf("Sci-Fi"),
        )
        val duplicate = sampleMovie(title = "Dune")
        val freshList = (1..6).map { idx ->
            sampleMovie(title = "Fresh $idx").copy(
                imdbId = "tt900000$idx",
                poster = "https://images.metahub.space/poster/medium/tt900000$idx/img",
            )
        }
        val deduped = MovieDiscoveryLogic.deduplicateExploreShelves(
            shelves = shelves,
            rawMoviesByShelfId = mapOf(
                shelves[0].id to listOf(duplicate),
                shelves[1].id to listOf(duplicate),
                shelves[2].id to (listOf(duplicate) + freshList),
            ),
        )
        assertEquals(listOf(duplicate.imdbId), deduped[shelves[0].id]?.map { it.imdbId })
        assertEquals(listOf(duplicate.imdbId), deduped[shelves[1].id]?.map { it.imdbId })
        assertFalse(duplicate.imdbId in deduped[shelves[2].id].orEmpty().map { it.imdbId })
    }

    @Test
    fun genreChoicesPrependsAllAndDeduplicates() {
        val choices = MovieDiscoveryLogic.genreChoices(listOf("Action", "All", "Comedy", "action", " "))
        assertEquals(listOf(null, "Action", "Comedy"), choices)
    }

    @Test
    fun modeSubtitlesAvoidFalseAllTimeClaims() {
        val topRatedSubtitle = MovieDiscoveryLogic.modeSubtitle(DiscoveryMode.TOP_RATED).lowercase()
        assertFalse(topRatedSubtitle.contains("all-time"))
        assertFalse(topRatedSubtitle.contains("all time"))
        assertTrue(topRatedSubtitle.contains("7.0+"))
    }

    @Test
    fun imdbFormattingValidatesBounds() {
        assertEquals("8.1", MovieDiscoveryLogic.formatImdbScore(8.14))
        assertEquals("IMDb 8.1/10", MovieDiscoveryLogic.formatDetailImdbLabel(8.14))
        assertNull(MovieDiscoveryLogic.formatImdbScore(null))
        assertNull(MovieDiscoveryLogic.formatImdbScore(0.0))
        assertNull(MovieDiscoveryLogic.formatImdbScore(10.5))
        assertNull(MovieDiscoveryLogic.formatImdbScore(Double.NaN))
    }

    @Test
    fun detailImdbRatingAllowsCertificatesAndAvoidsDuplicateScores() {
        // Age certificates should not block IMDb /10 display.
        assertTrue(MovieDiscoveryLogic.hasExistingNumericRating("IMDb 8.1/10"))
        assertFalse(MovieDiscoveryLogic.hasExistingNumericRating("U/A 16+"))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "U/A 16+"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "PG-13"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "18+"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "R"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = ""), 8.1))

        // Existing numeric/IMDb scores must not be duplicated.
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "IMDb 8.1/10"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "8.1/10"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "★ 8.5"), 8.1))
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(rating = "8.1"), 8.1))

        // Non-anime series also show IMDb ratings; anime details never show IMDb enrichment.
        assertTrue(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(isSeries = true, rating = "U/A 16+"), 8.1))
        assertFalse(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(ott = Ott.ANIME, rating = ""), 8.1))
        assertFalse(MovieDiscoveryLogic.shouldShowDetailImdbRating(sampleDetail(ott = Ott.ANIME, isSeries = true, rating = "8.6 / 10"), 8.1))
    }

    @Test
    fun buildDetailMetaLayoutPlacesImdbImmediatelyBesideYearAndKeepsCertificatesDistinct() {
        val movieLayout = MovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(isSeries = false, rating = "U/A 13+"),
            imdbRating = 8.0,
        )
        assertEquals("2021", movieLayout.year)
        assertEquals("IMDb 8.0/10", movieLayout.imdbLabel)
        assertEquals(listOf("U/A 13+", "2h 35m", "HD"), movieLayout.trailingItems)

        val seriesLayout = MovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(ott = Ott.PV, isSeries = true, rating = "U/A 16+").copy(
                year = "2025",
                runtime = "1 Season",
            ),
            imdbRating = 7.2,
        )
        assertEquals("2025", seriesLayout.year)
        assertEquals("IMDb 7.2/10", seriesLayout.imdbLabel)
        assertEquals(listOf("U/A 16+", "1 Season", "HD"), seriesLayout.trailingItems)

        // Existing numeric rating is not duplicated when IMDb label is displayed.
        val dedupedLayout = MovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(rating = "IMDb 8.0/10"),
            imdbRating = 8.0,
        )
        assertEquals("IMDb 8.0/10", dedupedLayout.imdbLabel)
        assertEquals(listOf("2h 35m", "HD"), dedupedLayout.trailingItems)

        // Anime omits IMDb label and preserves its AniList score in trailing items.
        val animeLayout = MovieDiscoveryLogic.buildDetailMetaLayout(
            detail = sampleDetail(ott = Ott.ANIME, isSeries = true, rating = "8.6 / 10"),
            imdbRating = 8.9,
        )
        assertNull(animeLayout.imdbLabel)
        assertTrue("8.6 / 10" in animeLayout.trailingItems)
    }

    @Test
    fun rankMirrorMatchesReturnsSingleExactAndKeepsRelatedAsOthers() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = listOf(
                SearchItem(id = "1", ott = Ott.NF, title = "Dune", poster = "", isPortrait = true),
                SearchItem(id = "2", ott = Ott.PV, title = "Dune: Part Two", poster = "", isPortrait = true),
                SearchItem(id = "3", ott = Ott.HS, title = "Completely Unrelated", poster = "", isPortrait = true),
            ),
            countsByOtt = mapOf(Ott.NF to 1, Ott.PV to 1, Ott.HS to 1),
            failedOtts = emptySet(),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(), search)
        assertTrue(outcome is DiscoverySearchOutcome.SingleExact)
        val exact = outcome as DiscoverySearchOutcome.SingleExact
        assertEquals("1", exact.primary.item.id)
        assertEquals(Ott.NF, exact.primary.item.ott)
        assertEquals(listOf("2"), exact.others.map { it.item.id })
    }

    @Test
    fun rankMirrorMatchesKeepsMultipleExactMatchesAmbiguous() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = listOf(
                SearchItem(id = "nf1", ott = Ott.NF, title = "Dune", poster = "", isPortrait = true),
                SearchItem(id = "pv1", ott = Ott.PV, title = "Dune (2021)", poster = "", isPortrait = true),
            ),
            countsByOtt = mapOf(Ott.NF to 1, Ott.PV to 1),
            failedOtts = emptySet(),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(), search)
        assertTrue(outcome is DiscoverySearchOutcome.Ambiguous)
        val amb = outcome as DiscoverySearchOutcome.Ambiguous
        assertTrue(amb.hasExactMatches)
        assertEquals(listOf("pv1", "nf1"), amb.candidates.map { it.item.id })
    }

    @Test
    fun rankMirrorMatchesDemotesConflictingYearRemakeFromExact() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = listOf(
                SearchItem(id = "old", ott = Ott.PV, title = "Dune (1984)", poster = "", isPortrait = true),
            ),
            countsByOtt = mapOf(Ott.PV to 1),
            failedOtts = emptySet(),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(title = "Dune", year = "2021"), search)
        assertTrue(outcome is DiscoverySearchOutcome.Ambiguous)
        val amb = outcome as DiscoverySearchOutcome.Ambiguous
        assertFalse(amb.hasExactMatches)
        assertTrue(amb.candidates.first().yearConflicted)
    }

    @Test
    fun rankMirrorMatchesNeverAutoSelectsNonExactMatch() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = listOf(
                SearchItem(id = "seq", ott = Ott.NF, title = "Dune: Part Two", poster = "", isPortrait = true),
            ),
            countsByOtt = mapOf(Ott.NF to 1),
            failedOtts = emptySet(),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(), search)
        assertTrue(outcome is DiscoverySearchOutcome.Ambiguous)
        val amb = outcome as DiscoverySearchOutcome.Ambiguous
        assertFalse(amb.hasExactMatches)
        assertEquals("seq", amb.candidates.single().item.id)
    }

    @Test
    fun rankMirrorMatchesFiltersAnimeByGenre() {
        val search = UnifiedSearchResult(
            query = "Monster",
            items = listOf(
                SearchItem(id = "an1", ott = Ott.ANIME, title = "Monster", poster = "", isPortrait = true),
            ),
            countsByOtt = mapOf(Ott.ANIME to 1),
            failedOtts = emptySet(),
        )

        val liveActionOutcome = MovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(title = "Monster", genres = listOf("Drama", "Thriller")),
            search,
        )
        assertTrue(liveActionOutcome is DiscoverySearchOutcome.Empty)

        val animationOutcome = MovieDiscoveryLogic.rankMirrorMatches(
            sampleMovie(title = "Monster", genres = listOf("Animation", "Fantasy")),
            search,
        )
        assertTrue(animationOutcome is DiscoverySearchOutcome.SingleExact)
    }

    @Test
    fun rankMirrorMatchesReturnsErrorWhenAllMovieOttsFail() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = emptyList(),
            countsByOtt = emptyMap(),
            failedOtts = setOf(Ott.NF, Ott.PV, Ott.HS),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(), search)
        assertTrue(outcome is DiscoverySearchOutcome.Error)
    }

    @Test
    fun rankMirrorMatchesPreservesPartialFailuresOnEmpty() {
        val search = UnifiedSearchResult(
            query = "Dune",
            items = emptyList(),
            countsByOtt = mapOf(Ott.NF to 0, Ott.PV to 0),
            failedOtts = setOf(Ott.HS),
        )

        val outcome = MovieDiscoveryLogic.rankMirrorMatches(sampleMovie(), search)
        assertTrue(outcome is DiscoverySearchOutcome.Empty)
        assertEquals(setOf(Ott.HS), (outcome as DiscoverySearchOutcome.Empty).failedOtts)
    }

    @Test
    fun fallbackSearchQuerySimplifiesPunctuatedTitles() {
        assertEquals(
            "spider man across the spider verse",
            MovieDiscoveryLogic.fallbackSearchQuery("Spider-Man: Across the Spider-Verse"),
        )
        assertNull(MovieDiscoveryLogic.fallbackSearchQuery("Dune"))
    }

    @Test
    fun requestGateDropsStaleTokens() {
        val gate = DiscoveryRequestGate()
        val first = gate.nextToken()
        assertTrue(gate.isLatest(first))
        val second = gate.nextToken()
        assertFalse(gate.isLatest(first))
        assertTrue(gate.isLatest(second))
    }
}
