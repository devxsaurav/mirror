package com.personal.mirror.data.local

import com.personal.mirror.data.api.Ott
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackResumeResolverTest {

    private fun movieHistory(
        contentId: String = "mov_1",
        positionMs: Long,
        durationMs: Long = 7_200_000L,
        updatedAt: Long = 1_000L,
    ) = WatchHistoryEntry(
        ott = Ott.NF,
        titleId = contentId,
        title = "Sample Movie",
        isSeries = false,
        poster = "https://img/poster.jpg",
        backdrop = "https://img/backdrop.jpg",
        lastContentId = contentId,
        lastSeasonId = "",
        lastSeasonNum = 0,
        lastEpisodeNum = 0,
        lastEpisodeTitle = "",
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt,
    )

    private fun seriesHistory(
        lastContentId: String,
        lastSeasonId: String = "s1",
        lastSeasonNum: Int = 1,
        lastEpisodeNum: Int = 1,
        lastEpisodeTitle: String = "Episode $lastEpisodeNum",
        positionMs: Long,
        durationMs: Long = 2_700_000L,
        updatedAt: Long = 1_000L,
        nextContentId: String = "",
        nextSeasonId: String = "",
        nextSeasonNum: Int = 0,
        nextEpisodeNum: Int = 0,
        nextEpisodeTitle: String = "",
        nextStillUrl: String = "",
    ) = WatchHistoryEntry(
        ott = Ott.NF,
        titleId = "show_1",
        title = "Sample Show",
        isSeries = true,
        poster = "https://img/poster.jpg",
        backdrop = "https://img/backdrop.jpg",
        lastContentId = lastContentId,
        lastSeasonId = lastSeasonId,
        lastSeasonNum = lastSeasonNum,
        lastEpisodeNum = lastEpisodeNum,
        lastEpisodeTitle = lastEpisodeTitle,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt,
        nextContentId = nextContentId,
        nextSeasonId = nextSeasonId,
        nextSeasonNum = nextSeasonNum,
        nextEpisodeNum = nextEpisodeNum,
        nextEpisodeTitle = nextEpisodeTitle,
        nextStillUrl = nextStillUrl,
    )

    private fun epProgress(
        episodeId: String,
        seasonId: String = "s1",
        seasonNum: Int = 1,
        episodeNum: Int = 1,
        episodeTitle: String = "Episode $episodeNum",
        stillUrl: String = "https://img/$episodeId.jpg",
        positionMs: Long,
        durationMs: Long = 2_700_000L,
        updatedAt: Long = 1_000L,
    ) = EpisodeProgressEntry(
        ott = Ott.NF,
        titleId = "show_1",
        episodeId = episodeId,
        seasonId = seasonId,
        seasonNum = seasonNum,
        episodeNum = episodeNum,
        episodeTitle = episodeTitle,
        stillUrl = stillUrl,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt,
    )

    @Test
    fun processDeathMidMovieRestoresSavedTimestampOverStaleIntent() {
        val intent = PlaybackLaunchTarget(
            contentId = "mov_1",
            stillUrl = "https://img/backdrop.jpg",
            startPositionMs = 300_000L, // stale 5:00 from hours earlier
            isSeries = false,
        )
        val saved = SavedPlaybackState(
            contentId = "mov_1",
            stillUrl = "https://img/backdrop.jpg",
            positionMs = 2_520_000L, // 42:00
            savedAtMs = 5_000L,
        )
        val db = movieHistory(positionMs = 2_520_000L, updatedAt = 4_990L)

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = intent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals("mov_1", resolved.contentId)
        assertEquals(2_520_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathAfterAutoAdvancingEpisodesRestoresActiveEpisodeAndPosition() {
        val staleIntent = PlaybackLaunchTarget(
            contentId = "ep_1",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 1,
            episodeTitle = "Pilot",
            stillUrl = "https://img/ep_1.jpg",
            startPositionMs = 0L,
            isSeries = true,
        )
        val saved = SavedPlaybackState(
            contentId = "ep_2",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 2,
            episodeTitle = "Second",
            stillUrl = "https://img/ep_2.jpg",
            positionMs = 1_110_000L, // 18:30
            savedAtMs = 5_000L,
        )
        val db = seriesHistory(
            lastContentId = "ep_2",
            lastEpisodeNum = 2,
            lastEpisodeTitle = "Second",
            positionMs = 1_110_000L,
            updatedAt = 4_900L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = staleIntent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = epProgress("ep_2", episodeNum = 2, positionMs = 1_110_000L, updatedAt = 4_900L),
        )

        assertEquals("ep_2", resolved.contentId)
        assertEquals(2, resolved.episodeNum)
        assertEquals("Second", resolved.episodeTitle)
        assertEquals(1_110_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathPrefersSqliteWhenSqliteIsNewerThanSavedInstanceState() {
        val intent = PlaybackLaunchTarget(contentId = "mov_1", startPositionMs = 0L, isSeries = false)
        val saved = SavedPlaybackState(
            contentId = "mov_1",
            positionMs = 900_000L, // 15:00 saved before PiP continued
            savedAtMs = 1_000L,
        )
        val db = movieHistory(
            positionMs = 1_800_000L, // 30:00 saved later during PiP / TV sync
            updatedAt = 2_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = intent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals(1_800_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathPreservesSavedInstanceStateWhenNewerThanSqlite() {
        val intent = PlaybackLaunchTarget(contentId = "mov_1", startPositionMs = 0L, isSeries = false)
        val saved = SavedPlaybackState(
            contentId = "mov_1",
            positionMs = 2_100_000L,
            savedAtMs = 3_000L,
        )
        val db = movieHistory(
            positionMs = 1_500_000L,
            updatedAt = 1_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = intent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals(2_100_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathRecoversFromSqliteWhenSavedPositionWasZero() {
        val intent = PlaybackLaunchTarget(contentId = "mov_1", startPositionMs = 0L, isSeries = false)
        val saved = SavedPlaybackState(
            contentId = "mov_1",
            positionMs = 0L,
            savedAtMs = 3_000L,
        )
        val db = movieHistory(positionMs = 1_200_000L, updatedAt = 1_000L)

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = intent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals(1_200_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathSwitchesToNewerSeriesEpisodeRecordedInSqlite() {
        val staleIntent = PlaybackLaunchTarget(
            contentId = "ep_1",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 1,
            episodeTitle = "Ep 1",
            isSeries = true,
        )
        val saved = SavedPlaybackState(
            contentId = "ep_2",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 2,
            episodeTitle = "Ep 2",
            positionMs = 600_000L,
            savedAtMs = 1_000L,
        )
        val db = seriesHistory(
            lastContentId = "ep_3",
            lastSeasonId = "s1",
            lastSeasonNum = 1,
            lastEpisodeNum = 3,
            lastEpisodeTitle = "Ep 3",
            positionMs = 720_000L,
            updatedAt = 5_000L,
        )
        val ep3Prog = epProgress(
            episodeId = "ep_3",
            episodeNum = 3,
            episodeTitle = "Ep 3",
            stillUrl = "https://img/ep_3.jpg",
            positionMs = 720_000L,
            updatedAt = 5_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = staleIntent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = ep3Prog,
        )

        assertEquals("ep_3", resolved.contentId)
        assertEquals(3, resolved.episodeNum)
        assertEquals("Ep 3", resolved.episodeTitle)
        assertEquals("https://img/ep_3.jpg", resolved.stillUrl)
        assertEquals(720_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathAdvancesToNextEpisodeWhenNewerSqliteEpisodeCompleted() {
        val staleIntent = PlaybackLaunchTarget(contentId = "ep_1", isSeries = true)
        val saved = SavedPlaybackState(
            contentId = "ep_2",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 2,
            episodeTitle = "Ep 2",
            positionMs = 600_000L,
            savedAtMs = 1_000L,
        )
        val db = seriesHistory(
            lastContentId = "ep_3",
            lastEpisodeNum = 3,
            positionMs = 2_650_000L, // > 94% completed
            durationMs = 2_700_000L,
            updatedAt = 5_000L,
            nextContentId = "ep_4",
            nextSeasonId = "s1",
            nextSeasonNum = 1,
            nextEpisodeNum = 4,
            nextEpisodeTitle = "Ep 4",
            nextStillUrl = "https://img/ep_4.jpg",
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = staleIntent,
            savedState = saved,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals("ep_4", resolved.contentId)
        assertEquals(4, resolved.episodeNum)
        assertEquals("Ep 4", resolved.episodeTitle)
        assertEquals("https://img/ep_4.jpg", resolved.stillUrl)
        assertEquals(0L, resolved.startPositionMs)
    }

    @Test
    fun processDeathWithoutSavedBundleKeysStillRecoversFromSqlite() {
        val staleIntent = PlaybackLaunchTarget(
            contentId = "mov_1",
            startPositionMs = 0L,
            isSeries = false,
        )
        val db = movieHistory(positionMs = 3_000_000L, updatedAt = 2_000L)

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = staleIntent,
            savedState = null,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals(3_000_000L, resolved.startPositionMs)
    }

    @Test
    fun processDeathDoesNotJumpSavedPositionToCompletedSqliteCredits() {
        val intent = PlaybackLaunchTarget(contentId = "mov_1", startPositionMs = 0L, isSeries = false)
        val saved = SavedPlaybackState(
            contentId = "mov_1",
            positionMs = 3_600_000L,
            savedAtMs = 1_000L,
        )
        val completedDb = movieHistory(
            positionMs = 7_000_000L, // ~97.2% completed
            durationMs = 7_200_000L,
            updatedAt = 5_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = true,
            intentTarget = intent,
            savedState = saved,
            watchHistory = completedDb,
            episodeProgress = null,
        )

        assertEquals(3_600_000L, resolved.startPositionMs)
    }

    @Test
    fun freshLaunchWatchAgainOnCompletedMovieRespectsZeroStartPosition() {
        val intent = PlaybackLaunchTarget(
            contentId = "mov_1",
            startPositionMs = 0L,
            isSeries = false,
        )
        val completedDb = movieHistory(
            positionMs = 7_050_000L, // 97.9% completed
            durationMs = 7_200_000L,
            updatedAt = 5_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = completedDb,
            episodeProgress = null,
        )

        assertEquals(0L, resolved.startPositionMs)
    }

    @Test
    fun freshLaunchExplicitZeroStartDoesNotHijackInProgressContent() {
        val intent = PlaybackLaunchTarget(
            contentId = "ep_1",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 1,
            startPositionMs = 0L,
            isSeries = true,
        )
        val db = seriesHistory(lastContentId = "ep_1", positionMs = 900_000L, updatedAt = 5_000L)

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = db,
            episodeProgress = epProgress("ep_1", positionMs = 900_000L, updatedAt = 5_000L),
        )

        assertEquals("ep_1", resolved.contentId)
        assertEquals(0L, resolved.startPositionMs)
    }

    @Test
    fun freshLaunchResumeUpgradesToNewerNonCompletedSqlitePosition() {
        val intent = PlaybackLaunchTarget(
            contentId = "mov_1",
            startPositionMs = 600_000L, // 10:00
            isSeries = false,
        )
        val db = movieHistory(
            positionMs = 1_500_000L, // 25:00
            durationMs = 7_200_000L,
            updatedAt = 5_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = db,
            episodeProgress = null,
        )

        assertEquals(1_500_000L, resolved.startPositionMs)
    }

    @Test
    fun freshLaunchRespectsCompletedThresholdBoundary() {
        // Duration 1_000_000ms (16m40s): 94% = 940_000ms is completed; 939_000ms (61s left) is NOT completed.
        val intent = PlaybackLaunchTarget(contentId = "mov_1", startPositionMs = 300_000L, isSeries = false)

        val justUnderCompleted = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = movieHistory(positionMs = 939_000L, durationMs = 1_000_000L),
            episodeProgress = null,
        )
        assertEquals(939_000L, justUnderCompleted.startPositionMs)

        val atCompletedBoundary = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = movieHistory(positionMs = 940_000L, durationMs = 1_000_000L),
            episodeProgress = null,
        )
        assertEquals(300_000L, atCompletedBoundary.startPositionMs)

        // Final-30s rule on long video (duration 200_000ms > 180_000ms): 170_000ms has 30s left -> completed.
        val withinFinal30s = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent.copy(startPositionMs = 50_000L),
            savedState = null,
            watchHistory = movieHistory(positionMs = 170_000L, durationMs = 200_000L),
            episodeProgress = null,
        )
        assertEquals(50_000L, withinFinal30s.startPositionMs)
    }

    @Test
    fun freshLaunchOnSpecificEpisodeNeverSwitchesToDifferentWatchHistoryEpisode() {
        val intent = PlaybackLaunchTarget(
            contentId = "ep_2",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 2,
            episodeTitle = "Ep 2",
            startPositionMs = 120_000L,
            isSeries = true,
        )
        val dbHistoryForEp5 = seriesHistory(
            lastContentId = "ep_5",
            lastEpisodeNum = 5,
            positionMs = 1_500_000L,
            updatedAt = 9_000L,
        )
        val ep2Prog = epProgress(
            episodeId = "ep_2",
            episodeNum = 2,
            positionMs = 240_000L,
            updatedAt = 4_000L,
        )

        val resolved = PlaybackResumeResolver.resolve(
            isRestoringInstance = false,
            intentTarget = intent,
            savedState = null,
            watchHistory = dbHistoryForEp5,
            episodeProgress = ep2Prog,
        )

        assertEquals("ep_2", resolved.contentId)
        assertEquals(240_000L, resolved.startPositionMs)
    }

    @Test
    fun downloadedResumePositionSupportsSeriesEpisodesAndCompletedGuard() {
        val ep2Prog = epProgress("ep_2", episodeNum = 2, positionMs = 840_000L, durationMs = 2_700_000L)
        assertEquals(
            840_000L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = true,
                contentId = "ep_2",
                watchHistory = seriesHistory(lastContentId = "ep_5", positionMs = 100_000L),
                episodeProgress = ep2Prog,
            ),
        )

        // Completed episode restarts at 0
        val completedEp2 = ep2Prog.copy(positionMs = 2_650_000L)
        assertEquals(
            0L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = true,
                contentId = "ep_2",
                watchHistory = null,
                episodeProgress = completedEp2,
            ),
        )

        // Fallback to watchHistory when episode_progress missing and lastContentId matches
        assertEquals(
            540_000L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = true,
                contentId = "ep_2",
                watchHistory = seriesHistory(lastContentId = "ep_2", positionMs = 540_000L),
                episodeProgress = null,
            ),
        )

        // Do NOT borrow another episode's timestamp from watchHistory
        assertEquals(
            0L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = true,
                contentId = "ep_2",
                watchHistory = seriesHistory(lastContentId = "ep_5", positionMs = 540_000L),
                episodeProgress = null,
            ),
        )

        // Downloaded movie
        assertEquals(
            1_800_000L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = false,
                contentId = "mov_1",
                watchHistory = movieHistory(positionMs = 1_800_000L),
                episodeProgress = null,
            ),
        )
        assertEquals(
            0L,
            PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = false,
                contentId = "mov_1",
                watchHistory = movieHistory(positionMs = 7_000_000L, durationMs = 7_200_000L),
                episodeProgress = null,
            ),
        )
    }
}
