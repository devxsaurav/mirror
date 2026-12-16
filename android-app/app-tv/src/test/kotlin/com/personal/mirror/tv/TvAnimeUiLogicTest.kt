package com.personal.mirror.tv

import com.personal.mirror.data.api.EditionOption
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvAnimeUiLogicTest {
    private val animeSeasons = listOf(
        SeasonInfo(
            id = "1:sub",
            number = 1,
            label = "Cowboy Bebop",
            episodeCount = 26,
            editions = listOf(
                EditionOption("1:sub", "sub", "Subtitled"),
                EditionOption("1:dub", "dub", "English dub"),
            ),
        ),
        SeasonInfo(
            id = "2:sub",
            number = 2,
            label = "Cowboy Bebop Season 2",
            episodeCount = 12,
            editions = listOf(
                EditionOption("2:sub", "sub", "Subtitled"),
                EditionOption("2:dub", "dub", "English dub"),
            ),
        ),
    )

    @Test
    fun animeIsKeylessForSignInChipAndPlaybackGate() {
        assertFalse(shouldShowTvSignInChip(hasToken = false, selectedOtt = Ott.ANIME))
        assertTrue(shouldShowTvSignInChip(hasToken = false, selectedOtt = Ott.NF))
        assertFalse(shouldShowTvSignInChip(hasToken = true, selectedOtt = Ott.NF))

        assertTrue(shouldBypassTvTokenGate(Ott.ANIME, explicitBypass = false))
        assertFalse(shouldBypassTvTokenGate(Ott.NF, explicitBypass = false))
        assertTrue(shouldBypassTvTokenGate(Ott.NF, explicitBypass = true))
    }

    @Test
    fun imageRefererAttachesOnlyToNetMirrorHosts() {
        assertTrue(shouldAttachNetMirrorImageReferer("imgcdn.kim", "https://net52.cc/newtv/"))
        assertTrue(shouldAttachNetMirrorImageReferer("net52.cc", "https://net52.cc/newtv/"))
        assertFalse(shouldAttachNetMirrorImageReferer("s4.anilist.co", "https://net52.cc/newtv/"))
        assertFalse(shouldAttachNetMirrorImageReferer("media.kitsu.app", "https://net52.cc/newtv/"))
        assertFalse(shouldAttachNetMirrorImageReferer("artworks.thetvdb.com", "https://net52.cc/newtv/"))
    }

    @Test
    fun seasonAndEditionSelectionRestoresAndPreservesSubDub() {
        val restored = resolveInitialSeasonAndEdition(animeSeasons, preferredSeasonId = "1:dub")
        assertNotNull(restored)
        assertEquals("1:sub", restored!!.first.id)
        assertEquals("1:dub", restored.second)

        // Switching from Season 1 (dub) to Season 2 preserves dub
        assertEquals("2:dub", resolveEditionForSeason(animeSeasons[1], currentSeasonId = "1:dub"))
        assertEquals("2:sub", resolveEditionForSeason(animeSeasons[1], currentSeasonId = "1:sub"))
    }

    @Test
    fun unwatchedAnimeAppliesPersistedDefaultAudioWhileProgressOverridesIt() {
        val unwatchedDub = resolveInitialSeasonAndEdition(
            seasons = animeSeasons,
            preferredSeasonId = null,
            defaultAudio = "dub",
        )
        assertEquals("1:dub", unwatchedDub?.second)

        val watchedSub = resolveInitialSeasonAndEdition(
            seasons = animeSeasons,
            preferredSeasonId = "1:sub",
            defaultAudio = "dub",
        )
        assertEquals("1:sub", watchedSub?.second)
    }

    @Test
    fun seriesCtaQueueSkipsUnmatchingEpisodeWindowForLongAnime() {
        val page1 = listOf(
            EpisodeItem("21:sub:1", 1, "Episode 1", "", "24 min", ""),
            EpisodeItem("21:sub:2", 2, "Episode 2", "", "24 min", ""),
        )
        val page21 = listOf(
            EpisodeItem("21:sub:1011", 1011, "Episode 1011", "", "24 min", ""),
            EpisodeItem("21:sub:1012", 1012, "Episode 1012", "", "24 min", ""),
        )

        assertTrue(
            resolveQueueForSeriesCta(
                selectedSeasonId = "21:sub",
                ctaSeasonId = "21:sub",
                loadedEpisodes = page1,
                ctaContentId = "21:sub:1011",
            ).isEmpty(),
        )
        assertEquals(
            page21,
            resolveQueueForSeriesCta(
                selectedSeasonId = "21:sub",
                ctaSeasonId = "21:sub",
                loadedEpisodes = page21,
                ctaContentId = "21:sub:1011",
            ),
        )
    }
}
