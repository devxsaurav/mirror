package com.personal.mirror.data.anime

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.EditionOption
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.loadSeasonQueueContaining
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeEpisodeUxLogicTest {
    private val seasons = listOf(
        SeasonInfo(
            id = "21:sub",
            number = 1,
            label = "One Piece",
            episodeCount = 1122,
            editions = listOf(
                EditionOption("21:sub", "sub", "Subtitled"),
                EditionOption("21:dub", "dub", "English dub"),
            ),
        ),
        SeasonInfo(
            id = "22:sub",
            number = 2,
            label = "Sequel Arc",
            episodeCount = 24,
            editions = listOf(
                EditionOption("22:sub", "sub", "Subtitled"),
                EditionOption("22:dub", "dub", "English dub"),
            ),
        ),
    )

    private fun animeHistory(
        lastContentId: String,
        lastSeasonId: String,
        lastEpisodeNum: Int,
        positionMs: Long = 300_000L,
        durationMs: Long = 1_440_000L,
        nextContentId: String = "",
        nextSeasonId: String = "",
        nextEpisodeNum: Int = 0,
    ) = WatchHistoryEntry(
        ott = Ott.ANIME,
        titleId = "21",
        title = "One Piece",
        isSeries = true,
        poster = "",
        backdrop = "",
        lastContentId = lastContentId,
        lastSeasonId = lastSeasonId,
        lastSeasonNum = 1,
        lastEpisodeNum = lastEpisodeNum,
        lastEpisodeTitle = "Episode $lastEpisodeNum",
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = 2_000L,
        nextContentId = nextContentId,
        nextSeasonId = nextSeasonId,
        nextSeasonNum = 1,
        nextEpisodeNum = nextEpisodeNum,
        nextEpisodeTitle = if (nextEpisodeNum > 0) "Episode $nextEpisodeNum" else "",
        seriesFinished = false,
    )

    @Test
    fun unwatchedTitleUsesPersistedDefaultAudioAndHonorsRequestedRelease() {
        val firstSeasonDub = AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
            seasons = seasons,
            historyEntry = null,
            episodeProgress = emptyMap(),
            defaultAudio = "dub",
            detailSelectedSeasonId = "21:sub",
        )
        assertNotNull(firstSeasonDub)
        assertEquals("21:sub", firstSeasonDub!!.first.id)
        assertEquals("21:dub", firstSeasonDub.second)

        val secondSeasonDub = AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
            seasons = seasons,
            historyEntry = null,
            episodeProgress = emptyMap(),
            defaultAudio = "dub",
            detailSelectedSeasonId = "22:sub",
        )
        assertNotNull(secondSeasonDub)
        assertEquals("22:sub", secondSeasonDub!!.first.id)
        assertEquals("22:dub", secondSeasonDub.second)
    }

    @Test
    fun existingTitleProgressOverridesGlobalDefaultSoEditionNeverSilentlySwitches() {
        val subHistory = animeHistory(
            lastContentId = "21:sub:1011",
            lastSeasonId = "21:sub",
            lastEpisodeNum = 1011,
        )
        val resolved = AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
            seasons = seasons,
            historyEntry = subHistory,
            episodeProgress = emptyMap(),
            defaultAudio = "dub",
            detailSelectedSeasonId = "21:sub",
        )
        assertNotNull(resolved)
        assertEquals("21:sub", resolved!!.second)

        val activeAfterReturn = AnimeEpisodeUxLogic.resolveActiveAnimeSeasonId(
            season = seasons[0],
            historyEntry = subHistory,
            episodeProgress = emptyMap(),
            defaultAudio = "dub",
        )
        assertEquals("21:sub", activeAfterReturn)
    }

    @Test
    fun episodeProgressRespectsEditionWhenHistoryEntryMissing() {
        val epProg = mapOf(
            "21:dub:4" to EpisodeProgressEntry(
                ott = Ott.ANIME,
                titleId = "21",
                episodeId = "21:dub:4",
                seasonId = "21:dub",
                seasonNum = 1,
                episodeNum = 4,
                episodeTitle = "Episode 4",
                stillUrl = "",
                positionMs = 420_000L,
                durationMs = 1_440_000L,
                updatedAt = 5_000L,
            ),
        )
        val resolved = AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
            seasons = seasons,
            historyEntry = null,
            episodeProgress = epProg,
            defaultAudio = "sub",
            detailSelectedSeasonId = "21:sub",
        )
        assertEquals("21:dub", resolved?.second)
    }

    @Test
    fun remapEpisodesPreservesJumpedWindowAcrossAudioSync() {
        val jumpedWindow = listOf(
            EpisodeItem("21:sub:1001", 1001, "Episode 1001", "", "24 min", ""),
            EpisodeItem("21:sub:1011", 1011, "Episode 1011", "", "24 min", ""),
        )
        val remapped = AnimeEpisodeUxLogic.remapEpisodesToAudio(jumpedWindow, "dub")
        assertEquals(listOf("21:dub:1001", "21:dub:1011"), remapped.map { it.id })
        assertEquals(listOf(1001, 1011), remapped.map { it.num })
    }

    @Test
    fun audioSwitchTrackerPersistsOnlySuccessfulUserChoice() {
        val store = InMemoryAnimeAudioPreferenceStore(initialAudio = "sub")
        val tracker = AnimeAudioSwitchTracker()

        // Resuming an existing dub title without user switching must NOT overwrite default "sub"
        tracker.onContentStarted("21:dub:5")
        assertNull(tracker.onPlaybackReady("21:dub:5", store))
        assertEquals("sub", store.currentDefaultAudio())

        // User switches to dub, but dub fails -> must NOT persist "dub"
        tracker.onUserRequestedAudioSwitch("21:dub:5", "dub")
        tracker.onContentStarted("21:dub:5")
        assertTrue(tracker.hasPendingChoiceFor("21:dub:5"))
        tracker.onPlaybackFailed("21:dub:5")
        assertFalse(tracker.hasPendingChoiceFor("21:dub:5"))
        assertNull(tracker.onPlaybackReady("21:dub:5", store))
        assertEquals("sub", store.currentDefaultAudio())

        // User switches to dub and stream becomes ready -> silently persists "dub"
        tracker.onUserRequestedAudioSwitch("21:dub:5", "dub")
        tracker.onContentStarted("21:dub:5")
        assertEquals("dub", tracker.onPlaybackReady("21:dub:5", store))
        assertEquals("dub", store.currentDefaultAudio())

        // Default is now "dub"; first source unavailable on a sub-only title -> user switches to "sub" -> succeeds -> persists "sub"
        tracker.onContentStarted("99:dub:1")
        tracker.onPlaybackFailed("99:dub:1")
        assertEquals("dub", store.currentDefaultAudio())
        tracker.onUserRequestedAudioSwitch("99:sub:1", "sub")
        tracker.onContentStarted("99:sub:1")
        assertEquals("sub", tracker.onPlaybackReady("99:sub:1", store))
        assertEquals("sub", store.currentDefaultAudio())

        // Navigating to a different episode cancels an unconfirmed switch
        tracker.onUserRequestedAudioSwitch("99:dub:1", "dub")
        tracker.onContentStarted("99:sub:2")
        assertFalse(tracker.hasPendingChoiceFor("99:dub:1"))
        assertNull(tracker.onPlaybackReady("99:sub:2", store))
        assertEquals("sub", store.currentDefaultAudio())
    }

    @Test
    fun episodeJumpMathAndReleaseLimitValidationHandleOnePiece1011AndInvalidInputs() {
        assertEquals(1, AnimeEpisodeUxLogic.pageForEpisode(1))
        assertEquals(1, AnimeEpisodeUxLogic.pageForEpisode(50))
        assertEquals(2, AnimeEpisodeUxLogic.pageForEpisode(51))
        assertEquals(20, AnimeEpisodeUxLogic.pageForEpisode(1000))
        assertEquals(21, AnimeEpisodeUxLogic.pageForEpisode(1001))
        assertEquals(21, AnimeEpisodeUxLogic.pageForEpisode(1011))
        assertEquals(21, AnimeEpisodeUxLogic.pageForEpisode(1050))
        assertEquals(22, AnimeEpisodeUxLogic.pageForEpisode(1051))

        val valid = AnimeEpisodeUxLogic.validateEpisodeJump("1011", releasedEpisodeCount = 1122)
        assertEquals(EpisodeJumpValidation.Valid(episodeNum = 1011, page = 21), valid)

        val boundaryLast = AnimeEpisodeUxLogic.validateEpisodeJump("1122", releasedEpisodeCount = 1122)
        assertEquals(EpisodeJumpValidation.Valid(episodeNum = 1122, page = 23), boundaryLast)

        val unreleased = AnimeEpisodeUxLogic.validateEpisodeJump("1123", releasedEpisodeCount = 1122)
        assertTrue(unreleased is EpisodeJumpValidation.Invalid)
        assertTrue((unreleased as EpisodeJumpValidation.Invalid).message.contains("1122"))

        listOf("", "   ", "0", "-3", "12a", "999999999999").forEach { bad ->
            assertTrue("Expected Invalid for '$bad'", AnimeEpisodeUxLogic.validateEpisodeJump(bad, 1122) is EpisodeJumpValidation.Invalid)
        }

        val noReleases = AnimeEpisodeUxLogic.validateEpisodeJump("1", releasedEpisodeCount = 0)
        assertTrue(noReleases is EpisodeJumpValidation.Invalid)

        assertFalse(AnimeEpisodeUxLogic.shouldShowEpisodeJump(Ott.NF, 100, 50, true))
        assertFalse(AnimeEpisodeUxLogic.shouldShowEpisodeJump(Ott.ANIME, 0, 0, false))
        assertFalse(AnimeEpisodeUxLogic.shouldShowEpisodeJump(Ott.ANIME, 12, 12, false))
        assertTrue(AnimeEpisodeUxLogic.shouldShowEpisodeJump(Ott.ANIME, 24, 24, false))
        assertTrue(AnimeEpisodeUxLogic.shouldShowEpisodeJump(Ott.ANIME, 1122, 50, true))
    }

    @Test
    fun directPagingResolvesOnePiece1011SeasonPageNextEpisodeAndQueue() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when (path) {
                    "/anilist" -> MockResponse().setBody(
                        """
                        {
                          "data": {
                            "Media": {
                              "id": 21,
                              "idMal": 21,
                              "format": "TV",
                              "status": "RELEASING",
                              "episodes": null,
                              "duration": 24,
                              "seasonYear": 1999,
                              "nextAiringEpisode": { "episode": 1123 },
                              "title": { "english": "One Piece", "romaji": "ONE PIECE" },
                              "coverImage": { "large": "https://s4.anilist.co/21.jpg" },
                              "relations": { "edges": [] }
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val okHttp = OkHttpClient()
            val animeHttp = AnimeHttpClient(okHttp)
            val animeService = AnimeService(
                metadata = AniListMetadataClient(endpointUrl = server.url("/anilist").toString(), http = animeHttp),
                http = animeHttp,
            )
            val api = NetMirrorClient(
                configProvider = { ApiConfig(baseUrl = server.url("/").toString()) },
                tokenProvider = { "" },
                http = okHttp,
                animeService = animeService,
            )

            // Direct page fetch for episode 1011 -> page 21 (1001..1050)
            val page21 = api.season(Ott.ANIME, "21:sub", page = AnimeEpisodeUxLogic.pageForEpisode(1011))
            assertEquals(50, page21.items.size)
            assertEquals(1001, page21.items.first().num)
            assertEquals(1050, page21.items.last().num)
            assertEquals("21:sub:1011", page21.items.firstOrNull { it.num == 1011 }?.id)
            assertEquals(22, page21.nextPage)

            // resolveNextEpisodeFromApi uses direct paging for episode 1011 -> 1012
            val next1012 = resolveNextEpisodeFromApi(
                api = api,
                ott = Ott.ANIME,
                titleId = "21",
                lastSeasonId = "21:sub",
                lastSeasonNum = 1,
                lastContentId = "21:sub:1011",
                lastEpisodeNum = 1011,
            )
            assertTrue(next1012 is NextEpisodeResolution.Next)
            assertEquals("21:sub:1012", (next1012 as NextEpisodeResolution.Next).ref.contentId)
            assertEquals(1012, next1012.ref.episodeNum)

            // Boundary episode 1050 crosses directly from page 21 -> page 22 (1051) while keeping dub edition
            val next1051 = resolveNextEpisodeFromApi(
                api = api,
                ott = Ott.ANIME,
                titleId = "21",
                lastSeasonId = "21:dub",
                lastSeasonNum = 1,
                lastContentId = "21:dub:1050",
                lastEpisodeNum = 1050,
            )
            assertTrue(next1051 is NextEpisodeResolution.Next)
            assertEquals("21:dub:1051", (next1051 as NextEpisodeResolution.Next).ref.contentId)

            // loadSeasonQueueContaining jumps straight to page 21 for episode 1011
            val queue = loadSeasonQueueContaining(api, Ott.ANIME, "21:sub", "21:sub:1011")
            assertEquals(50, queue.size)
            assertTrue(queue.any { it.id == "21:sub:1011" })
            assertTrue(queue.any { it.id == "21:sub:1012" })
        } finally {
            server.shutdown()
        }
    }
}
