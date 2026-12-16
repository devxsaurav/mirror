package com.personal.mirror.tv

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.personal.mirror.data.api.EpisodePage
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.tv.ui.discovery.TvDiscoveryQueryKey
import com.personal.mirror.tv.ui.screens.TvDetailScreen
import com.personal.mirror.tv.ui.screens.TvExploreScreen
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-xhdpi")
class TvDetailAndExploreUiTest {

    @get:Rule
    val rule = createComposeRule()

    private fun sampleDetail(
        ott: Ott,
        isSeries: Boolean,
        title: String,
        year: String,
        rating: String,
        imdbRating: String,
    ): TitleDetail = TitleDetail(
        id = "ui-$title",
        ott = ott,
        isSeries = isSeries,
        title = title,
        year = year,
        rating = rating,
        runtime = if (isSeries) "" else "1h 50m",
        quality = "HD",
        desc = "Offline UI test synopsis.",
        backdrop = "",
        poster = "",
        langs = emptyList(),
        seasons = emptyList(),
        selectedSeasonId = "",
        episodes = if (isSeries) EpisodePage(emptyList(), null) else null,
        suggest = emptyList(),
        epPosterTemplate = "",
        imdbRating = imdbRating,
    )

    @Test
    fun tvExploreResetChipUsesClearFilterWithSelectedGenreAccessibleName() {
        val sampleMovie = DiscoveryMovie(
            imdbId = "tt0816692",
            title = "Interstellar",
            year = "2014",
            poster = "",
            genres = listOf("Action"),
            imdbRating = 8.7,
            overview = "Overview",
        )
        val cached = mapOf(
            TvDiscoveryQueryKey(DiscoveryMode.TRENDING, "Action") to listOf(sampleMovie),
            TvDiscoveryQueryKey(DiscoveryMode.TOP_RATED, "Action") to listOf(sampleMovie),
        )
        var changedTo: String? = "Action"

        rule.setContent {
            val entryFocus = remember { FocusRequester() }
            val railFocus = remember { FocusRequester() }
            TvMirrorTheme {
                TvExploreScreen(
                    selectedGenre = "Action",
                    onGenreChange = { changedTo = it },
                    cachedMovies = cached,
                    onMoviesLoaded = { _, _ -> },
                    entryFocusRequester = entryFocus,
                    railFocusRequester = railFocus,
                    onSelectMovie = {},
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("All genres").assertDoesNotExist()
        rule.onNodeWithContentDescription("Clear Action filter").assertExists()
        rule.onNodeWithContentDescription("Clear Action filter").performClick()
        rule.waitForIdle()
        assertEquals(null, changedTo)
    }

    @Test
    fun tvDetailScreenShowsImmediateImdbScoreBesideYearForMovie() {
        val movie = sampleDetail(
            ott = Ott.PV,
            isSeries = false,
            title = "Obsession",
            year = "2026",
            rating = "U/A 18+ [A]",
            imdbRating = "8",
        )

        rule.setContent {
            TvMirrorTheme {
                TvDetailScreen(
                    ott = movie.ott,
                    titleId = movie.id,
                    api = TvMirrorApp.instance.api,
                    local = TvMirrorApp.instance.local,
                    initialDetail = movie,
                    isBookmarked = false,
                    historyEntry = null,
                    onBack = {},
                    onToggleBookmark = {},
                    onPlay = {},
                    onOpenRelated = { _, _ -> },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("U/A 18+ [A]").assertExists()
        val yearBounds = rule.onNodeWithText("2026").getBoundsInRoot()
        val imdbBounds = rule.onNodeWithText("IMDb 8.0/10").getBoundsInRoot()
        assertTrue(
            "IMDb score should appear immediately to the right of year, year=$yearBounds imdb=$imdbBounds",
            imdbBounds.left >= yearBounds.right,
        )
    }

    @Test
    fun tvDetailScreenShowsImmediateImdbScoreBesideYearForSeries() {
        val series = sampleDetail(
            ott = Ott.HS,
            isSeries = true,
            title = "Pritam and Pedro",
            year = "2025",
            rating = "U/A 16+",
            imdbRating = "7.5",
        )

        rule.setContent {
            TvMirrorTheme {
                TvDetailScreen(
                    ott = series.ott,
                    titleId = series.id,
                    api = TvMirrorApp.instance.api,
                    local = TvMirrorApp.instance.local,
                    initialDetail = series,
                    isBookmarked = false,
                    historyEntry = null,
                    onBack = {},
                    onToggleBookmark = {},
                    onPlay = {},
                    onOpenRelated = { _, _ -> },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("U/A 16+").assertExists()
        val yearBounds = rule.onNodeWithText("2025").getBoundsInRoot()
        val imdbBounds = rule.onNodeWithText("IMDb 7.5/10").getBoundsInRoot()
        assertTrue(
            "Series IMDb score should appear immediately to the right of year, year=$yearBounds imdb=$imdbBounds",
            imdbBounds.left >= yearBounds.right,
        )
    }

    @Test
    fun tvDetailScreenOmitsImdbForAnime() {
        val anime = sampleDetail(
            ott = Ott.ANIME,
            isSeries = true,
            title = "Cowboy Bebop",
            year = "1998",
            rating = "8.6 / 10",
            imdbRating = "8.9",
        )

        rule.setContent {
            TvMirrorTheme {
                TvDetailScreen(
                    ott = anime.ott,
                    titleId = anime.id,
                    api = TvMirrorApp.instance.api,
                    local = TvMirrorApp.instance.local,
                    initialDetail = anime,
                    isBookmarked = false,
                    historyEntry = null,
                    onBack = {},
                    onToggleBookmark = {},
                    onPlay = {},
                    onOpenRelated = { _, _ -> },
                )
            }
        }
        rule.waitForIdle()

        rule.onNodeWithText("8.6 / 10").assertExists()
        rule.onNodeWithText("IMDb 8.9/10").assertDoesNotExist()
    }
}
