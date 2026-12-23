package com.personal.mirror.widget

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WidgetDataFormatterTest {

    @Test
    fun clampProgressPercentClampsToZeroThroughHundred() {
        assertEquals(0, WidgetDataFormatter.clampProgressPercent(0L, 0L))
        assertEquals(0, WidgetDataFormatter.clampProgressPercent(50_000L, 0L))
        assertEquals(0, WidgetDataFormatter.clampProgressPercent(50_000L, -100L))
        assertEquals(0, WidgetDataFormatter.clampProgressPercent(-5_000L, 100_000L))
        assertEquals(0, WidgetDataFormatter.clampProgressPercent(0L, 100_000L))
        assertEquals(50, WidgetDataFormatter.clampProgressPercent(50_000L, 100_000L))
        assertEquals(100, WidgetDataFormatter.clampProgressPercent(100_000L, 100_000L))
        assertEquals(100, WidgetDataFormatter.clampProgressPercent(145_000L, 100_000L))
    }

    @Test
    fun formatContinueWatchingMidMovie() {
        val posMs = (42L * 60L + 15L) * 1000L // 42:15
        val durMs = (1L * 3600L + 58L * 60L) * 1000L // 1:58:00
        val movie = historyEntry(
            ott = Ott.NF,
            titleId = "m1",
            title = "Dune: Part Two",
            isSeries = false,
            lastContentId = "m1",
            positionMs = posMs,
            durationMs = durMs,
            backdrop = "https://img.example/dune_bg.jpg",
            poster = "https://img.example/dune_p.jpg",
        )
        val offlineMovie = downloadEntry(
            ott = Ott.NF,
            contentId = "m1",
            titleId = "m1",
            status = DownloadStatus.COMPLETED,
            localPosterPath = "/data/posters/m1.jpg",
        )

        val model = WidgetDataFormatter.formatContinueWatching(listOf(movie), listOf(offlineMovie))
        assertNotNull(model)
        assertEquals("Dune: Part Two", model!!.title)
        assertEquals("76 min left", model.subtitle)
        assertEquals(Ott.NF.displayName, model.metaLabel)
        assertEquals("Resume", model.ctaLabel)
        assertFalse(model.isUpNext)
        assertTrue(model.showProgress)
        assertEquals(36, model.progressPercent)
        assertTrue(model.isOffline)
        assertEquals("/data/posters/m1.jpg", model.localArtworkPath)
        assertEquals("https://img.example/dune_bg.jpg", model.artworkUrl)
    }

    @Test
    fun formatContinueWatchingMidEpisode() {
        val posMs = (24L * 60L + 10L) * 1000L // 24:10
        val durMs = 48L * 60L * 1000L // 48:00
        val episode = historyEntry(
            ott = Ott.PV,
            titleId = "s1",
            title = "Fallout",
            isSeries = true,
            lastContentId = "ep4",
            lastSeasonNum = 2,
            lastEpisodeNum = 4,
            positionMs = posMs,
            durationMs = durMs,
        )
        val downloading = downloadEntry(
            ott = Ott.PV,
            contentId = "ep4",
            titleId = "s1",
            status = DownloadStatus.DOWNLOADING,
        )

        val model = WidgetDataFormatter.formatContinueWatching(listOf(episode), listOf(downloading))
        assertNotNull(model)
        assertEquals("S2 · E4 · 24 min left", model!!.subtitle)
        assertEquals(Ott.PV.displayName, model.metaLabel)
        assertEquals("Resume", model.ctaLabel)
        assertFalse(model.isUpNext)
        assertTrue(model.showProgress)
        assertEquals(50, model.progressPercent)
        assertFalse(model.isOffline)
    }

    @Test
    fun formatContinueWatchingCompletedEpisodeWithResolvedNextEpisode() {
        val durMs = 45L * 60L * 1000L
        val completedEp = historyEntry(
            ott = Ott.NF,
            titleId = "show1",
            title = "Severance",
            isSeries = true,
            lastContentId = "ep4",
            lastSeasonNum = 2,
            lastEpisodeNum = 4,
            positionMs = durMs - 10_000L, // Completed (>94% & within 30s)
            durationMs = durMs,
            nextContentId = "ep5",
            nextSeasonNum = 2,
            nextEpisodeNum = 5,
            nextStillUrl = "https://img.example/ep5_still.jpg",
            backdrop = "https://img.example/show_bg.jpg",
        )
        // Only ep4 is downloaded, NOT ep5 -> offline badge must be false for Up Next!
        val ep4Download = downloadEntry(ott = Ott.NF, contentId = "ep4", titleId = "show1", status = DownloadStatus.COMPLETED)
        val modelNotOffline = WidgetDataFormatter.formatContinueWatching(listOf(completedEp), listOf(ep4Download))
        assertNotNull(modelNotOffline)
        assertEquals("Up next · S2 · E5", modelNotOffline!!.subtitle)
        assertEquals("", modelNotOffline.metaLabel)
        assertEquals("Play Next", modelNotOffline.ctaLabel)
        assertTrue(modelNotOffline.isUpNext)
        assertFalse(modelNotOffline.showProgress)
        assertEquals(0, modelNotOffline.progressPercent)
        assertFalse(modelNotOffline.isOffline)
        assertEquals("https://img.example/ep5_still.jpg", modelNotOffline.artworkUrl)

        // Now ep5 IS downloaded -> offline badge turns true!
        val ep5Download = downloadEntry(ott = Ott.NF, contentId = "ep5", titleId = "show1", status = DownloadStatus.COMPLETED)
        val modelOffline = WidgetDataFormatter.formatContinueWatching(listOf(completedEp), listOf(ep4Download, ep5Download))
        assertTrue(modelOffline!!.isOffline)
    }

    @Test
    fun formatContinueWatchingCompletedEpisodeWithoutResolvedNextEpisode() {
        val durMs = 40L * 60L * 1000L
        val unresolvedUpNext = historyEntry(
            ott = Ott.HS,
            titleId = "show2",
            title = "Shogun",
            isSeries = true,
            lastContentId = "ep3",
            lastSeasonNum = 1,
            lastEpisodeNum = 3,
            positionMs = durMs,
            durationMs = durMs,
            nextContentId = "",
            nextSeasonNum = 0,
            nextEpisodeNum = 0,
            seriesFinished = false,
        )

        val model = WidgetDataFormatter.formatContinueWatching(listOf(unresolvedUpNext), emptyList())
        assertNotNull(model)
        assertEquals("Watched S1 · E3 · Up next", model!!.subtitle)
        assertEquals("Play Next", model.ctaLabel)
        assertTrue(model.isUpNext)
        assertFalse(model.showProgress)
        assertEquals(0, model.progressPercent)
    }

    @Test
    fun formatContinueWatchingEmptyAndFilteredStates() {
        assertNull(WidgetDataFormatter.formatContinueWatching(emptyList(), emptyList()))

        val completedMovie = historyEntry(
            ott = Ott.NF,
            titleId = "m_done",
            title = "Done Movie",
            isSeries = false,
            lastContentId = "m_done",
            positionMs = 98_000L,
            durationMs = 100_000L,
            updatedAt = 2000L,
        )
        val finishedSeries = historyEntry(
            ott = Ott.PV,
            titleId = "s_done",
            title = "Finished Series",
            isSeries = true,
            lastContentId = "ep10",
            positionMs = 99_000L,
            durationMs = 100_000L,
            seriesFinished = true,
            updatedAt = 3000L,
        )
        assertNull(WidgetDataFormatter.formatContinueWatching(listOf(completedMovie, finishedSeries), emptyList()))

        val activeOlder = historyEntry(
            ott = Ott.HS,
            titleId = "m_active",
            title = "Active Movie",
            isSeries = false,
            lastContentId = "m_active",
            positionMs = 30_000L,
            durationMs = 100_000L,
            updatedAt = 1000L,
        )
        val model = WidgetDataFormatter.formatContinueWatching(
            listOf(completedMovie, activeOlder, finishedSeries),
            emptyList(),
        )
        assertNotNull(model)
        assertEquals("Active Movie", model!!.title)
    }

    @Test
    fun formatQuickBarCountsOnlyCompletedDownloadsAndActiveHistory() {
        val empty = WidgetDataFormatter.formatQuickBar(emptyList(), emptyList())
        assertFalse(empty.hasContinueWatching)
        assertEquals(0, empty.completedDownloadCount)
        assertEquals("", empty.downloadBadgeLabel)

        val completedMovie = historyEntry(
            ott = Ott.NF,
            titleId = "m1",
            title = "Finished",
            isSeries = false,
            positionMs = 99_000L,
            durationMs = 100_000L,
        )
        val activeMovie = historyEntry(
            ott = Ott.NF,
            titleId = "m2",
            title = "Watching",
            isSeries = false,
            positionMs = 20_000L,
            durationMs = 100_000L,
        )
        val downloads = (1..10).map { i ->
            downloadEntry(
                ott = Ott.NF,
                contentId = "c$i",
                titleId = "t$i",
                status = if (i <= 10) DownloadStatus.COMPLETED else DownloadStatus.PAUSED,
            )
        } + downloadEntry(ott = Ott.PV, contentId = "q1", titleId = "tq1", status = DownloadStatus.QUEUED)

        val barNoActive = WidgetDataFormatter.formatQuickBar(listOf(completedMovie), downloads.take(3))
        assertFalse(barNoActive.hasContinueWatching)
        assertEquals(3, barNoActive.completedDownloadCount)
        assertEquals("3", barNoActive.downloadBadgeLabel)

        val barActiveTen = WidgetDataFormatter.formatQuickBar(listOf(completedMovie, activeMovie), downloads)
        assertTrue(barActiveTen.hasContinueWatching)
        assertEquals(10, barActiveTen.completedDownloadCount)
        assertEquals("9+", barActiveTen.downloadBadgeLabel)
    }

    @Test
    fun buildWatchlistRowsMergesContinueWatchingFirstAndDeduplicatesBookmarks() {
        val cw1 = historyEntry(
            ott = Ott.NF,
            titleId = "dup_id",
            title = "Dark",
            isSeries = true,
            lastContentId = "ep2",
            lastSeasonNum = 1,
            lastEpisodeNum = 2,
            positionMs = 600_000L,
            durationMs = 3_000_000L,
            updatedAt = 5000L,
        )
        val cw2 = historyEntry(
            ott = Ott.PV,
            titleId = "up_next_id",
            title = "The Boys",
            isSeries = true,
            lastContentId = "ep3",
            lastSeasonNum = 4,
            lastEpisodeNum = 3,
            positionMs = 3_000_000L,
            durationMs = 3_000_000L,
            nextContentId = "ep4",
            nextSeasonNum = 4,
            nextEpisodeNum = 4,
            updatedAt = 4000L,
        )
        val duplicateBookmark = bookmarkEntry(
            ott = Ott.NF,
            titleId = "dup_id",
            title = "Dark",
            isSeries = true,
            year = "2017",
            addedAt = 9000L,
        )
        val sameIdDifferentOttBookmark = bookmarkEntry(
            ott = Ott.PV,
            titleId = "dup_id",
            title = "Other Platform Show",
            isSeries = false,
            year = "2024",
            addedAt = 8000L,
        )
        val bookmarkNoYear = bookmarkEntry(
            ott = Ott.HS,
            titleId = "bm_hs",
            title = "Andor",
            isSeries = true,
            year = "",
            addedAt = 7000L,
        )
        val downloads = listOf(
            downloadEntry(ott = Ott.NF, contentId = "ep2", titleId = "dup_id", status = DownloadStatus.COMPLETED),
            downloadEntry(ott = Ott.HS, contentId = "ep1", titleId = "bm_hs", status = DownloadStatus.COMPLETED),
        )

        val rows = WidgetDataFormatter.buildWatchlistRows(
            history = listOf(cw2, cw1),
            bookmarks = listOf(bookmarkNoYear, duplicateBookmark, sameIdDifferentOttBookmark),
            downloads = downloads,
        )

        assertEquals(4, rows.size)

        // Row 0: most recent Continue Watching (takes precedence over duplicate bookmark)
        assertEquals("Dark", rows[0].title)
        assertTrue(rows[0].isContinueWatching)
        assertFalse(rows[0].isUpNext)
        assertTrue(rows[0].showProgress)
        assertEquals(20, rows[0].progressPercent)
        assertEquals("S1 · E2 · 40 min left", rows[0].subtitle)
        assertTrue(rows[0].isOffline)

        // Row 1: older Continue Watching (Up Next)
        assertEquals("The Boys", rows[1].title)
        assertTrue(rows[1].isContinueWatching)
        assertTrue(rows[1].isUpNext)
        assertFalse(rows[1].showProgress)
        assertEquals("Up next · S4 · E4", rows[1].subtitle)
        assertFalse(rows[1].isOffline)

        // Row 2: same titleId on different OTT is NOT deduplicated
        assertEquals("Other Platform Show", rows[2].title)
        assertFalse(rows[2].isContinueWatching)
        assertEquals("Prime Video · 2024 · Movie", rows[2].subtitle)
        assertFalse(rows[2].isOffline)

        // Row 3: bookmark without year, with completed download on title
        assertEquals("Andor", rows[3].title)
        assertFalse(rows[3].isContinueWatching)
        assertEquals("Hotstar · Series", rows[3].subtitle)
        assertTrue(rows[3].isOffline)
    }

    @Test
    fun buildWatchlistRowsHandlesEmptyAndMaxItems() {
        assertTrue(WidgetDataFormatter.buildWatchlistRows(emptyList(), emptyList(), emptyList()).isEmpty())

        val bookmarks = (1..10).map { i ->
            bookmarkEntry(ott = Ott.NF, titleId = "id_$i", title = "Title $i", addedAt = i.toLong())
        }
        val capped = WidgetDataFormatter.buildWatchlistRows(emptyList(), bookmarks, emptyList(), maxItems = 3)
        assertEquals(3, capped.size)
        assertEquals("Title 10", capped[0].title)
        assertEquals("Title 8", capped[2].title)
    }

    @Test
    fun snapshotSignatureIgnoresInProgressDownloadByteTicks() {
        val dlTick1 = downloadEntry(
            ott = Ott.NF,
            contentId = "c1",
            titleId = "t1",
            status = DownloadStatus.DOWNLOADING,
            completedSegments = 10,
        )
        val dlTick2 = dlTick1.copy(completedSegments = 42, downloadedBytes = 12_000_000L)
        val dlCompleted = dlTick2.copy(status = DownloadStatus.COMPLETED)

        val sig1 = WidgetDataFormatter.snapshotSignature(emptyList(), emptyList(), listOf(dlTick1))
        val sig2 = WidgetDataFormatter.snapshotSignature(emptyList(), emptyList(), listOf(dlTick2))
        val sigDone = WidgetDataFormatter.snapshotSignature(emptyList(), emptyList(), listOf(dlCompleted))

        assertEquals(sig1, sig2)
        assertNotEquals(sig2, sigDone)
    }

    @Test
    fun parseWidgetActionValidatesExtrasAndPriority() {
        assertNull(WidgetDataFormatter.parseWidgetAction())
        assertNull(WidgetDataFormatter.parseWidgetAction(openTab = "unknown"))
        assertNull(WidgetDataFormatter.parseWidgetAction(openTab = "   "))

        assertEquals(
            WidgetAction.OpenTab("search"),
            WidgetDataFormatter.parseWidgetAction(openTab = " SEARCH "),
        )
        assertEquals(
            WidgetAction.OpenTab("downloads"),
            WidgetDataFormatter.parseWidgetAction(openTab = "downloads"),
        )
        assertEquals(
            WidgetAction.OpenTab("library"),
            WidgetDataFormatter.parseWidgetAction(openTab = "library"),
        )
        assertEquals(
            WidgetAction.OpenTab("home"),
            WidgetDataFormatter.parseWidgetAction(openTab = "home"),
        )

        // Strict OTT validation: unknown code must NOT default to NF
        assertNull(WidgetDataFormatter.parseWidgetAction(detailOtt = "hulu", detailTitleId = "123"))
        assertNull(WidgetDataFormatter.parseWidgetAction(detailOtt = "nf", detailTitleId = "   "))
        assertNull(WidgetDataFormatter.parseWidgetAction(resumeOtt = "bad", resumeTitleId = "123"))
        assertNull(WidgetDataFormatter.parseWidgetAction(resumeOtt = "pv", resumeTitleId = ""))

        assertEquals(
            WidgetAction.OpenDetail(Ott.PV, "abc123"),
            WidgetDataFormatter.parseWidgetAction(detailOtt = "PV", detailTitleId = " abc123 "),
        )
        assertEquals(
            WidgetAction.ResumeItem(Ott.HS, "ep_99"),
            WidgetDataFormatter.parseWidgetAction(resumeOtt = "hs", resumeTitleId = "ep_99"),
        )
        assertEquals(
            WidgetAction.ResumeLatest,
            WidgetDataFormatter.parseWidgetAction(resumeLatest = true),
        )

        // Priority: ResumeItem > ResumeLatest > OpenDetail > OpenTab
        assertEquals(
            WidgetAction.ResumeItem(Ott.NF, "t1"),
            WidgetDataFormatter.parseWidgetAction(
                openTab = "search",
                detailOtt = "pv",
                detailTitleId = "t2",
                resumeOtt = "nf",
                resumeTitleId = "t1",
                resumeLatest = true,
            ),
        )
        assertEquals(
            WidgetAction.ResumeLatest,
            WidgetDataFormatter.parseWidgetAction(
                openTab = "search",
                detailOtt = "pv",
                detailTitleId = "t2",
                resumeLatest = true,
            ),
        )
        assertEquals(
            WidgetAction.OpenDetail(Ott.PV, "t2"),
            WidgetDataFormatter.parseWidgetAction(
                openTab = "search",
                detailOtt = "pv",
                detailTitleId = "t2",
            ),
        )
    }

    private fun historyEntry(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean,
        poster: String = "",
        backdrop: String = "",
        lastContentId: String = titleId,
        lastSeasonId: String = "",
        lastSeasonNum: Int = 0,
        lastEpisodeNum: Int = 0,
        lastEpisodeTitle: String = "",
        positionMs: Long = 0L,
        durationMs: Long = 0L,
        updatedAt: Long = 1000L,
        nextContentId: String = "",
        nextSeasonNum: Int = 0,
        nextEpisodeNum: Int = 0,
        nextStillUrl: String = "",
        seriesFinished: Boolean = false,
    ) = WatchHistoryEntry(
        ott = ott,
        titleId = titleId,
        title = title,
        isSeries = isSeries,
        poster = poster,
        backdrop = backdrop,
        lastContentId = lastContentId,
        lastSeasonId = lastSeasonId,
        lastSeasonNum = lastSeasonNum,
        lastEpisodeNum = lastEpisodeNum,
        lastEpisodeTitle = lastEpisodeTitle,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt,
        nextContentId = nextContentId,
        nextSeasonNum = nextSeasonNum,
        nextEpisodeNum = nextEpisodeNum,
        nextStillUrl = nextStillUrl,
        seriesFinished = seriesFinished,
    )

    private fun bookmarkEntry(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean = false,
        year: String = "",
        addedAt: Long = 1000L,
    ) = BookmarkEntry(
        ott = ott,
        titleId = titleId,
        title = title,
        isSeries = isSeries,
        poster = "",
        backdrop = "",
        year = year,
        rating = "",
        addedAt = addedAt,
    )

    private fun downloadEntry(
        ott: Ott,
        contentId: String,
        titleId: String,
        status: DownloadStatus,
        localPosterPath: String = "",
        completedSegments: Int = 0,
    ) = DownloadEntry(
        ott = ott,
        contentId = contentId,
        titleId = titleId,
        title = "Download",
        isSeries = false,
        poster = "",
        backdrop = "",
        status = status,
        localPosterPath = localPosterPath,
        completedSegments = completedSegments,
    )
}
