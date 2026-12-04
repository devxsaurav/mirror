package com.personal.mirror.data.local

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import kotlinx.coroutines.test.runTest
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

class WatchProgressLogicTest {
    private val s2 = SeasonInfo(id = "s2", number = 2, label = "Season 2", episodeCount = 10)
    private val s2Episodes = (1..8).map { n ->
        EpisodeItem(
            id = "s2_e$n",
            num = n,
            title = "Episode $n",
            desc = "",
            runtime = "45m",
            still = "https://img/s2_e$n.jpg",
        )
    }

    private fun seriesHistory(
        lastContentId: String = "s2_e6",
        lastSeasonId: String = "s2",
        lastSeasonNum: Int = 2,
        lastEpisodeNum: Int = 6,
        positionMs: Long = 2_650_000L,
        durationMs: Long = 2_700_000L,
        nextContentId: String = "",
        nextSeasonId: String = "",
        nextSeasonNum: Int = 0,
        nextEpisodeNum: Int = 0,
        nextEpisodeTitle: String = "",
        seriesFinished: Boolean = false,
    ) = WatchHistoryEntry(
        ott = Ott.NF,
        titleId = "show1",
        title = "Sample Show",
        isSeries = true,
        poster = "",
        backdrop = "https://img/backdrop.jpg",
        lastContentId = lastContentId,
        lastSeasonId = lastSeasonId,
        lastSeasonNum = lastSeasonNum,
        lastEpisodeNum = lastEpisodeNum,
        lastEpisodeTitle = "Episode $lastEpisodeNum",
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = 1_000L,
        nextContentId = nextContentId,
        nextSeasonId = nextSeasonId,
        nextSeasonNum = nextSeasonNum,
        nextEpisodeNum = nextEpisodeNum,
        nextEpisodeTitle = nextEpisodeTitle,
        seriesFinished = seriesFinished,
    )

    @Test
    fun continueWatchingKeepsCompletedSeriesEpisodeUntilSeriesFinished() {
        val completedMovie = seriesHistory().copy(isSeries = false)
        assertFalse(isContinueWatchingVisible(completedMovie))

        val inProgressMovie = completedMovie.copy(positionMs = 600_000L)
        assertTrue(isContinueWatchingVisible(inProgressMovie))

        val completedEpWithNext = seriesHistory(
            nextContentId = "s2_e7",
            nextSeasonId = "s2",
            nextSeasonNum = 2,
            nextEpisodeNum = 7,
        )
        assertTrue(isContinueWatchingVisible(completedEpWithNext))

        // Legacy DB row where episode is complete and next episode has not been resolved yet
        val legacyCompletedEp = seriesHistory(nextContentId = "", seriesFinished = false)
        assertTrue(isContinueWatchingVisible(legacyCompletedEp))

        val finishedSeries = seriesHistory(seriesFinished = true)
        assertFalse(isContinueWatchingVisible(finishedSeries))
    }

    @Test
    fun detailCtaSuggestsNextEpisodeAfterCompletingS2E6() {
        // Case A: nextContentId already stored on history entry
        val histWithNext = seriesHistory(
            nextContentId = "s2_e7",
            nextSeasonId = "s2",
            nextSeasonNum = 2,
            nextEpisodeNum = 7,
            nextEpisodeTitle = "Episode 7",
        )
        val ctaA = resolveSeriesPrimaryCta(
            selectedSeason = s2,
            episodes = s2Episodes,
            historyEntry = histWithNext,
            episodeProgress = emptyMap(),
            defaultStillUrl = "https://img/backdrop.jpg",
        )
        assertNotNull(ctaA)
        assertEquals("Play S2 · E7", ctaA!!.label)
        assertEquals("s2_e7", ctaA.contentId)
        assertEquals(0L, ctaA.startPositionMs)

        // Case B: legacy completed S2 E6 row without nextContentId yet, resolved locally from loaded season
        val legacyHist = seriesHistory(nextContentId = "")
        val ctaB = resolveSeriesPrimaryCta(
            selectedSeason = s2,
            episodes = s2Episodes,
            historyEntry = legacyHist,
            episodeProgress = emptyMap(),
            defaultStillUrl = "https://img/backdrop.jpg",
        )
        assertNotNull(ctaB)
        assertEquals("Play S2 · E7", ctaB!!.label)
        assertEquals("s2_e7", ctaB.contentId)
        assertEquals(0L, ctaB.startPositionMs)
    }

    @Test
    fun detailCtaResumesPartiallyWatchedEpisodeAndDoesNotResetShortStartToEp1() {
        val midEp6 = seriesHistory(positionMs = 300_000L, durationMs = 2_700_000L)
        val ctaMid = resolveSeriesPrimaryCta(s2, s2Episodes, midEp6, emptyMap(), "")
        assertEquals("Resume S2 · E6 (05:00)", ctaMid?.label)
        assertEquals("s2_e6", ctaMid?.contentId)
        assertEquals(300_000L, ctaMid?.startPositionMs)

        val shortStartEp6 = seriesHistory(positionMs = 2_000L, durationMs = 2_700_000L)
        val ctaShort = resolveSeriesPrimaryCta(s2, s2Episodes, shortStartEp6, emptyMap(), "")
        assertEquals("Play S2 · E6", ctaShort?.label)
        assertEquals("s2_e6", ctaShort?.contentId)
        assertEquals(0L, ctaShort?.startPositionMs)
    }

    @Test
    fun detailCtaShowsWatchAgainWhenEntireSeriesFinished() {
        val finished = seriesHistory(
            lastContentId = "s2_e8",
            lastEpisodeNum = 8,
            seriesFinished = true,
        )
        val cta = resolveSeriesPrimaryCta(s2, s2Episodes, finished, emptyMap(), "")
        assertEquals("Watch Again · S2 · E1", cta?.label)
        assertEquals("s2_e1", cta?.contentId)
    }

    @Test
    fun detailCtaPicksUpNewlyReleasedEpisodeEvenIfPreviouslyFinished() {
        val prevFinished = seriesHistory(
            lastContentId = "s2_e6",
            lastEpisodeNum = 6,
            seriesFinished = true,
        )
        val cta = resolveSeriesPrimaryCta(s2, s2Episodes, prevFinished, emptyMap(), "")
        assertEquals("Play S2 · E7", cta?.label)
        assertEquals("s2_e7", cta?.contentId)
    }

    @Test
    fun findNextEpisodeHandlesEndOfList() {
        assertEquals("s2_e7", findNextEpisodeInList(s2Episodes, "s2_e6", 6)?.id)
        assertNull(findNextEpisodeInList(s2Episodes, "s2_e8", 8))
    }

    @Test
    fun resolveNextEpisodeFromApiCrossesPaginationAndSeasons() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val url = request.requestUrl!!
                val path = url.encodedPath
                return when {
                    path.endsWith("post.php") -> MockResponse().setBody(
                        """
                        {
                          "type": "t",
                          "main_id": "show1",
                          "title": "Sample Show",
                          "ep_poster": "https://img/------------------.jpg",
                          "season": [
                            {"s": "Season 1 (2 EP)", "id": "s1", "selected": false},
                            {"s": "Season 2 (2 EP)", "id": "s2", "selected": true}
                          ],
                          "episodes": [
                            {"id": "s2_e1", "ep": "1", "t": "S2 Ep 1", "ep_desc": "", "info": ["E1","S2","40m"]},
                            {"id": "s2_e2", "ep": "2", "t": "S2 Ep 2", "ep_desc": "", "info": ["E2","S2","40m"]}
                          ],
                          "nextPageShow": 0
                        }
                        """.trimIndent(),
                    )
                    path.endsWith("episodes.php") && url.queryParameter("id") == "s1" && url.queryParameter("page") == "1" ->
                        MockResponse().setBody(
                            """
                            {
                              "episodes": [
                                {"id": "s1_e1", "ep": "1", "t": "S1 Ep 1", "ep_desc": "", "info": ["E1","S1","40m"]}
                              ],
                              "nextPageShow": 1,
                              "nextPage": 2
                            }
                            """.trimIndent(),
                        )
                    path.endsWith("episodes.php") && url.queryParameter("id") == "s1" && url.queryParameter("page") == "2" ->
                        MockResponse().setBody(
                            """
                            {
                              "episodes": [
                                {"id": "s1_e2", "ep": "2", "t": "S1 Ep 2", "ep_desc": "", "info": ["E2","S1","40m"]}
                              ],
                              "nextPageShow": 0
                            }
                            """.trimIndent(),
                        )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        try {
            val api = NetMirrorClient(
                configProvider = { ApiConfig(baseUrl = server.url("/").toString()) },
                tokenProvider = { "tok" },
            )

            // Cross-page within Season 1 (S1 E1 -> S1 E2 on page 2)
            val crossPage = resolveNextEpisodeFromApi(
                api = api,
                ott = Ott.NF,
                titleId = "show1",
                lastSeasonId = "s1",
                lastSeasonNum = 1,
                lastContentId = "s1_e1",
                lastEpisodeNum = 1,
            )
            assertTrue(crossPage is NextEpisodeResolution.Next)
            assertEquals("s1_e2", (crossPage as NextEpisodeResolution.Next).ref.contentId)

            // Cross-season (S1 E2 finale -> S2 E1)
            val crossSeason = resolveNextEpisodeFromApi(
                api = api,
                ott = Ott.NF,
                titleId = "show1",
                lastSeasonId = "s1",
                lastSeasonNum = 1,
                lastContentId = "s1_e2",
                lastEpisodeNum = 2,
            )
            assertTrue(crossSeason is NextEpisodeResolution.Next)
            val nextS2 = (crossSeason as NextEpisodeResolution.Next).ref
            assertEquals("s2_e1", nextS2.contentId)
            assertEquals(2, nextS2.seasonNum)
            assertEquals(1, nextS2.episodeNum)

            // Series finale (S2 E2 -> SeriesFinished)
            val finale = resolveNextEpisodeFromApi(
                api = api,
                ott = Ott.NF,
                titleId = "show1",
                lastSeasonId = "s2",
                lastSeasonNum = 2,
                lastContentId = "s2_e2",
                lastEpisodeNum = 2,
            )
            assertEquals(NextEpisodeResolution.SeriesFinished, finale)
        } finally {
            server.shutdown()
        }
    }
}
