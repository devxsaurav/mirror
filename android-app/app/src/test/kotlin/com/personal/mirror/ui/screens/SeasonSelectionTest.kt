package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.SeasonInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonSelectionTest {
    private val seasons = listOf(
        SeasonInfo(id = "s3", number = 3, label = "Season 3", episodeCount = 10),
        SeasonInfo(id = "s1", number = 1, label = "Season 1", episodeCount = 8),
        SeasonInfo(id = "s2", number = 2, label = "Season 2", episodeCount = 9),
    )

    @Test
    fun unwatchedShowPicksFirstSeason() {
        val picked = resolveInitialSeason(seasons, watchingSeasonId = null, latestEpisodeSeasonId = null)
        assertEquals("s1", picked?.id)
    }

    @Test
    fun watchingShowPicksLastWatchedSeasonFromHistory() {
        val picked = resolveInitialSeason(seasons, watchingSeasonId = "s2", latestEpisodeSeasonId = "s1")
        assertEquals("s2", picked?.id)
    }

    @Test
    fun fallsBackToLatestEpisodeSeasonWhenHistorySeasonMissing() {
        val picked = resolveInitialSeason(seasons, watchingSeasonId = "", latestEpisodeSeasonId = "s3")
        assertEquals("s3", picked?.id)
    }

    @Test
    fun completedSeasonFinaleAdvancesToNextSeason() {
        val picked = resolveInitialSeason(
            seasons = seasons,
            watchingSeasonId = "s2",
            latestEpisodeSeasonId = "s2",
            nextSeasonId = "s3",
        )
        assertEquals("s3", picked?.id)
    }

    @Test
    fun emptySeasonsReturnsNull() {
        assertNull(resolveInitialSeason(emptyList(), watchingSeasonId = "s1", latestEpisodeSeasonId = null))
    }
}
