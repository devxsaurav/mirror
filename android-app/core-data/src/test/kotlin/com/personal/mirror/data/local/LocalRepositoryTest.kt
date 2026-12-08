package com.personal.mirror.data.local

import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LocalRepositoryTest {

    private class FakeLocalDataStore(
        initialHistory: List<WatchHistoryEntry> = emptyList(),
        initialEpisodes: List<EpisodeProgressEntry> = emptyList(),
    ) : LocalDataStore {
        private val bookmarks = LinkedHashMap<Pair<Ott, String>, BookmarkEntry>()
        private val history = LinkedHashMap<Pair<Ott, String>, WatchHistoryEntry>().apply {
            initialHistory.forEach { put(it.ott to it.titleId, it) }
        }
        private val episodes = LinkedHashMap<Pair<Ott, String>, EpisodeProgressEntry>().apply {
            initialEpisodes.forEach { put(it.ott to it.episodeId, it) }
        }
        private val searches = mutableListOf<String>()

        override fun getAllBookmarks(): List<BookmarkEntry> = bookmarks.values.sortedByDescending { it.addedAt }
        override fun upsertBookmark(entry: BookmarkEntry) { bookmarks[entry.ott to entry.titleId] = entry }
        override fun deleteBookmark(ott: Ott, titleId: String) { bookmarks.remove(ott to titleId) }

        override fun getAllWatchHistory(): List<WatchHistoryEntry> =
            history.values.sortedByDescending { it.updatedAt }

        override fun getWatchHistoryEntry(ott: Ott, titleId: String): WatchHistoryEntry? =
            history[ott to titleId]

        override fun upsertWatchHistory(entry: WatchHistoryEntry) {
            history[entry.ott to entry.titleId] = entry
        }

        override fun updateWatchHistoryNextEpisode(
            ott: Ott,
            titleId: String,
            expectedLastContentId: String,
            next: NextEpisodeRef?,
            seriesFinished: Boolean,
        ) {
            val cur = history[ott to titleId] ?: return
            if (cur.lastContentId != expectedLastContentId) return
            history[ott to titleId] = cur.copy(
                nextContentId = next?.contentId.orEmpty(),
                nextSeasonId = next?.seasonId.orEmpty(),
                nextSeasonNum = next?.seasonNum ?: 0,
                nextEpisodeNum = next?.episodeNum ?: 0,
                nextEpisodeTitle = next?.episodeTitle.orEmpty(),
                nextStillUrl = next?.stillUrl.orEmpty(),
                seriesFinished = seriesFinished,
            )
        }

        override fun deleteWatchHistory(ott: Ott, titleId: String) {
            history.remove(ott to titleId)
            episodes.entries.removeIf { it.value.ott == ott && it.value.titleId == titleId }
        }

        override fun clearWatchHistory() {
            history.clear()
            episodes.clear()
        }

        override fun upsertEpisodeProgress(entry: EpisodeProgressEntry) {
            episodes[entry.ott to entry.episodeId] = entry
        }

        override fun getEpisodeProgress(ott: Ott, episodeId: String): EpisodeProgressEntry? =
            episodes[ott to episodeId]

        override fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry> =
            episodes.values.filter { it.ott == ott && it.titleId == titleId }.associateBy { it.episodeId }

        override fun getRecentSearches(limit: Int): List<String> = searches.take(limit)
        override fun addSearchQuery(query: String) { searches.remove(query); searches.add(0, query) }
        override fun deleteSearchQuery(query: String) { searches.remove(query) }
        override fun clearSearchHistory() { searches.clear() }
    }

    private fun entry(
        ott: Ott = Ott.NF,
        titleId: String,
        posMs: Long,
        updatedAt: Long,
        isSeries: Boolean = false,
        lastContentId: String = titleId,
    ) = WatchHistoryEntry(
        ott = ott,
        titleId = titleId,
        title = "Title $titleId",
        isSeries = isSeries,
        poster = "",
        backdrop = "",
        lastContentId = lastContentId,
        lastSeasonId = if (isSeries) "s1" else "",
        lastSeasonNum = if (isSeries) 1 else 0,
        lastEpisodeNum = if (isSeries) 1 else 0,
        lastEpisodeTitle = "",
        positionMs = posMs,
        durationMs = 3_600_000L,
        updatedAt = updatedAt,
    )

    @Test
    fun mergeHydratedWatchHistoryPreservesNewerInMemoryUpdatesAndMergesOlderDbRows() {
        val dbRows = listOf(
            entry(titleId = "A", posMs = 600_000L, updatedAt = 100L),
            entry(titleId = "B", posMs = 1_200_000L, updatedAt = 200L),
            entry(titleId = "C", posMs = 900_000L, updatedAt = 300L),
        )
        val inMemory = listOf(
            entry(titleId = "A", posMs = 2_400_000L, updatedAt = 500L), // newer optimistic update
            entry(titleId = "C", posMs = 100_000L, updatedAt = 150L),   // older than DB row -> DB wins
            entry(titleId = "D", posMs = 300_000L, updatedAt = 400L),   // not yet in DB
        )

        val merged = mergeHydratedWatchHistory(current = inMemory, fromDb = dbRows)

        assertEquals(4, merged.size)
        assertEquals(listOf("A", "D", "C", "B"), merged.map { it.titleId })
        assertEquals(2_400_000L, merged.first { it.titleId == "A" }.positionMs)
        assertEquals(900_000L, merged.first { it.titleId == "C" }.positionMs)
        assertEquals(300_000L, merged.first { it.titleId == "D" }.positionMs)
        assertEquals(1_200_000L, merged.first { it.titleId == "B" }.positionMs)
    }

    @Test
    fun initHydrationDoesNotClobberEarlyOptimisticRecordProgressAsync() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeLocalDataStore(
            initialHistory = listOf(
                entry(titleId = "mov_1", posMs = 600_000L, updatedAt = 100L),
                entry(titleId = "mov_2", posMs = 1_200_000L, updatedAt = 200L),
            ),
        )

        // Construct repository; init hydration coroutine is queued on dispatcher but has NOT run yet.
        val repo = LocalRepository(store, dispatcher)
        assertEquals(emptyList<WatchHistoryEntry>(), repo.watchHistory.value)

        // Early optimistic write happens BEFORE init hydration executes.
        repo.recordProgressAsync(
            ott = Ott.NF,
            titleId = "mov_1",
            title = "Title mov_1",
            isSeries = false,
            poster = "",
            backdrop = "",
            contentId = "mov_1",
            seasonId = "",
            seasonNum = 0,
            episodeNum = 0,
            episodeTitle = "",
            stillUrl = "",
            positionMs = 2_700_000L,
            durationMs = 3_600_000L,
        )

        // Now run both queued coroutines (init hydration, then upsert).
        advanceUntilIdle()

        val history = repo.watchHistory.value
        assertEquals(2, history.size)
        assertEquals("mov_1", history[0].titleId)
        assertEquals(2_700_000L, history[0].positionMs)
        assertEquals("mov_2", history[1].titleId)
        assertEquals(1_200_000L, history[1].positionMs)
    }

    @Test
    fun suspendDbLookupsReturnPersistedRowsImmediatelyAfterProcessDeath() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val savedEp = EpisodeProgressEntry(
            ott = Ott.PV,
            titleId = "show_9",
            episodeId = "show_9_e4",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 4,
            episodeTitle = "Ep 4",
            stillUrl = "https://img/e4.jpg",
            positionMs = 1_450_000L,
            durationMs = 2_700_000L,
            updatedAt = 9_999L,
        )
        val store = FakeLocalDataStore(
            initialHistory = listOf(
                entry(
                    ott = Ott.PV,
                    titleId = "show_9",
                    posMs = 1_450_000L,
                    updatedAt = 9_999L,
                    isSeries = true,
                    lastContentId = "show_9_e4",
                ),
            ),
            initialEpisodes = listOf(savedEp),
        )

        val repo = LocalRepository(store, dispatcher)
        // Before hydration runs, synchronous StateFlow is still empty (simulating right after process death).
        assertNull(repo.historyFor(Ott.PV, "show_9"))

        // Suspend lookups serialize on dbDispatcher and return authoritative DB rows.
        val hist = repo.getWatchHistoryEntry(Ott.PV, "show_9")
        val ep = repo.getEpisodeProgress(Ott.PV, "show_9_e4")

        assertNotNull(hist)
        assertEquals("show_9_e4", hist!!.lastContentId)
        assertEquals(1_450_000L, hist.positionMs)

        assertNotNull(ep)
        assertEquals(1_450_000L, ep!!.positionMs)
        assertEquals("https://img/e4.jpg", ep.stillUrl)

        assertNull(repo.getWatchHistoryEntry(Ott.NF, "show_9"))
        assertNull(repo.getEpisodeProgress(Ott.PV, "missing_ep"))
    }

    @Test
    fun suspendDbLookupsObservePrecedingRecordProgressAsyncWritesInFifoOrder() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = LocalRepository(FakeLocalDataStore(), dispatcher)

        repo.recordProgressAsync(
            ott = Ott.NF,
            titleId = "show_2",
            title = "Series 2",
            isSeries = true,
            poster = "",
            backdrop = "",
            contentId = "show_2_e3",
            seasonId = "s1",
            seasonNum = 1,
            episodeNum = 3,
            episodeTitle = "Third",
            stillUrl = "https://img/e3.jpg",
            positionMs = 987_654L,
            durationMs = 2_700_000L,
        )

        val hist = repo.getWatchHistoryEntry(Ott.NF, "show_2")
        val ep = repo.getEpisodeProgress(Ott.NF, "show_2_e3")

        assertNotNull(hist)
        assertEquals(987_654L, hist!!.positionMs)
        assertEquals("show_2_e3", hist.lastContentId)
        assertNotNull(ep)
        assertEquals(987_654L, ep!!.positionMs)
    }
}
