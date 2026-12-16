package com.personal.mirror.data.mal

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

@OptIn(ExperimentalCoroutinesApi::class)
class MalImportPlannerAndRepositoryTest {

    private class FakeMalImportStore(
        initial: List<MalImportedEntry> = emptyList(),
    ) : MalImportStore {
        private val map = LinkedHashMap<String, MalImportedEntry>().apply {
            initial.forEach { put(it.anilistId, it) }
        }

        override fun getAllImported(): List<MalImportedEntry> =
            map.values.sortedWith(
                compareBy<MalImportedEntry> { if (it.status == MalWatchStatus.WATCHING) 0 else 1 }
                    .thenByDescending { it.importedAt },
            )

        override fun upsertImported(entries: List<MalImportedEntry>) {
            for (e in entries) {
                map[e.anilistId] = e
            }
        }

        override fun deleteImported(anilistId: String) {
            map.remove(anilistId)
        }

        override fun clearImported() {
            map.clear()
        }
    }

    private class FakeBookmarkGateway(
        initial: List<BookmarkEntry> = emptyList(),
    ) : MalBookmarkGateway {
        val bookmarks = LinkedHashMap<Pair<Ott, String>, BookmarkEntry>().apply {
            initial.forEach { put(it.ott to it.titleId, it) }
        }

        override fun currentBookmarks(): List<BookmarkEntry> = bookmarks.values.toList()

        override suspend fun addBookmarksIfMissing(entries: List<BookmarkEntry>): Int {
            var added = 0
            for (entry in entries) {
                val key = entry.ott to entry.titleId
                if (!bookmarks.containsKey(key)) {
                    bookmarks[key] = entry
                    added++
                }
            }
            return added
        }
    }

    @Test
    fun plannerRoutesPlanToWatchToBookmarksAndRetainsWatchingCompletedCountsWithDedup() {
        val parseResult = MalParseResult(
            entries = listOf(
                MalExportEntry(1, "Cowboy Bebop", "TV", 26, 0, MalWatchStatus.PLAN_TO_WATCH, 0),
                MalExportEntry(5114, "FMAB", "TV", 64, 0, MalWatchStatus.PLAN_TO_WATCH, 0),
                MalExportEntry(21, "One Piece", "TV", 0, 1105, MalWatchStatus.WATCHING, 9),
                MalExportEntry(16498, "Attack on Titan", "TV", 25, 25, MalWatchStatus.COMPLETED, 10),
                MalExportEntry(9253, "Steins;Gate", "TV", 24, 24, MalWatchStatus.COMPLETED, 9),
                MalExportEntry(999, "Dropped Title", "TV", 12, 2, MalWatchStatus.DROPPED, 3),
                // Duplicate AniList ID mapping edge case (distinct MAL ID -> same AniList ID as One Piece)
                MalExportEntry(21000, "One Piece Alias", "TV", 0, 0, MalWatchStatus.PLAN_TO_WATCH, 0),
            ),
            duplicateMalIdCount = 1,
            invalidRowCount = 0,
        )

        val mapping = MalMappingResult(
            matchedByMalId = mapOf(
                1 to AniListMalMatch(1, 1, "Cowboy Bebop", "https://img/1.jpg", "", "TV", 26, 86, "1998"),
                5114 to AniListMalMatch(5114, 5114, "Fullmetal Alchemist: Brotherhood", "https://img/5114.jpg", "", "TV", 64, 91, "2009"),
                21 to AniListMalMatch(21, 21, "One Piece", "https://img/21.jpg", "", "TV", 0, 88, "1999"),
                21000 to AniListMalMatch(21, 21000, "One Piece", "https://img/21.jpg", "", "TV", 0, 88, "1999"),
                16498 to AniListMalMatch(16498, 16498, "Attack on Titan", "https://img/16498.jpg", "", "TV", 25, 85, "2013"),
                9253 to AniListMalMatch(9253, 9253, "Steins;Gate", "https://img/9253.jpg", "", "TV", 24, 90, "2011"),
            ),
            skipped = emptyList(),
        )

        val existingBookmarks = listOf(
            BookmarkEntry(Ott.ANIME, "1", "Cowboy Bebop", true, "", "", "1998", "", 100L),
        )
        val existingImported = listOf(
            // Unchanged completed entry
            MalImportedEntry("9253", 9253, "Steins;Gate", "", "", "2011", "9.0 / 10", MalWatchStatus.COMPLETED, 24, 24, 9, 200L),
            // Outdated watching entry that progressed to Completed
            MalImportedEntry("16498", 16498, "Attack on Titan", "", "", "2013", "8.5 / 10", MalWatchStatus.WATCHING, 10, 25, 0, 200L),
        )

        val plan = MalImportPlanner.buildPlan(
            parseResult = parseResult,
            mappingResult = mapping,
            existingBookmarks = existingBookmarks,
            existingImported = existingImported,
            nowMs = 5_000L,
        )

        // Plan to Watch: Cowboy Bebop deduplicated; FMAB added; One Piece Alias deduplicated by AniList ID
        assertEquals(1, plan.newBookmarks.size)
        assertEquals("5114", plan.newBookmarks[0].titleId)
        assertEquals(Ott.ANIME, plan.newBookmarks[0].ott)
        assertEquals(1, plan.alreadyBookmarkedCount)
        assertEquals(1, plan.duplicateAniListIdCount)
        assertEquals(1, plan.duplicateMalIdCount)

        // Watching: One Piece added with exact MAL watched count retained (1105 / 0 -> "1105 eps watched")
        assertEquals(1, plan.newWatchingEntries.size)
        assertEquals(1105, plan.newWatchingEntries[0].watchedEpisodes)
        assertEquals(0, plan.newWatchingEntries[0].totalEpisodes)
        assertEquals("1105 eps watched", plan.newWatchingEntries[0].episodeProgressLabel())

        // Completed: Attack on Titan updated from Watching -> Completed; Steins;Gate unchanged
        assertEquals(0, plan.newCompletedEntries.size)
        assertEquals(1, plan.updatedCompletedEntries.size)
        assertEquals(25, plan.updatedCompletedEntries[0].watchedEpisodes)
        assertEquals(25, plan.updatedCompletedEntries[0].totalEpisodes)
        assertEquals(1, plan.unchangedCompletedCount)

        // Dropped ignored cleanly
        assertEquals(1, plan.ignoredOtherStatusCount)
    }

    @Test
    fun controllerPreviewConfirmAndReimportDedupNeverTouchesWatchHistory() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val mediaArr = JSONArray()
                    .put(
                        JSONObject()
                            .put("id", 5114)
                            .put("idMal", 5114)
                            .put("title", JSONObject().put("english", "FMAB").put("romaji", "FMAB"))
                            .put("coverImage", JSONObject().put("large", "https://img/5114.jpg"))
                            .put("format", "TV")
                            .put("episodes", 64)
                            .put("averageScore", 91)
                            .put("startDate", JSONObject().put("year", 2009)),
                    )
                    .put(
                        JSONObject()
                            .put("id", 21)
                            .put("idMal", 21)
                            .put("title", JSONObject().put("english", "One Piece").put("romaji", "One Piece"))
                            .put("coverImage", JSONObject().put("large", "https://img/21.jpg"))
                            .put("format", "TV")
                            .put("episodes", 0)
                            .put("averageScore", 88)
                            .put("startDate", JSONObject().put("year", 1999)),
                    )
                return MockResponse().setBody(
                    JSONObject().put(
                        "data",
                        JSONObject().put(
                            "Page",
                            JSONObject()
                                .put("pageInfo", JSONObject().put("hasNextPage", false))
                                .put("media", mediaArr),
                        ),
                    ).toString(),
                )
            }
        }
        server.start()

        try {
            val xml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <myanimelist>
                    <anime>
                        <series_animedb_id>5114</series_animedb_id>
                        <series_title>FMAB</series_title>
                        <series_type>TV</series_type>
                        <series_episodes>64</series_episodes>
                        <my_watched_episodes>0</my_watched_episodes>
                        <my_status>Plan to Watch</my_status>
                    </anime>
                    <anime>
                        <series_animedb_id>21</series_animedb_id>
                        <series_title>One Piece</series_title>
                        <series_type>TV</series_type>
                        <series_episodes>0</series_episodes>
                        <my_watched_episodes>420</my_watched_episodes>
                        <my_status>Watching</my_status>
                    </anime>
                </myanimelist>
            """.trimIndent()

            val bookmarkGateway = FakeBookmarkGateway()
            val importStore = FakeMalImportStore()
            val importRepo = MalImportRepository(importStore, Dispatchers.IO.limitedParallelism(1))
            val mapper = MalAniListMapper(
                baseHttpClient = OkHttpClient(),
                endpointUrl = server.url("/graphql").toString(),
                minBatchIntervalMs = 0L,
                delayFn = {},
            )
            val controller = MalImportController(
                mapper = mapper,
                bookmarkGateway = bookmarkGateway,
                importRepository = importRepo,
                ioDispatcher = Dispatchers.IO,
                clockMs = { 10_000L },
            )

            controller.startImportFromStream { ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)) }

            // Preview state reached; nothing written locally before confirmation!
            val preview = withTimeout(5_000L) {
                controller.uiState.first { it is MalImportUiState.Preview } as MalImportUiState.Preview
            }
            assertEquals(1, preview.plan.newBookmarks.size)
            assertEquals(1, preview.plan.newWatchingEntries.size)
            assertTrue(bookmarkGateway.bookmarks.isEmpty())
            assertTrue(importRepo.entries.value.isEmpty())

            // Confirm import
            controller.confirmImport()

            val completed = withTimeout(5_000L) {
                controller.uiState.first { it is MalImportUiState.Completed } as MalImportUiState.Completed
            }
            assertEquals(1, completed.summary.bookmarksAdded)
            assertEquals(1, completed.summary.importedAdded)
            assertEquals(1, bookmarkGateway.bookmarks.size)
            assertEquals("5114", bookmarkGateway.bookmarks[Ott.ANIME to "5114"]?.titleId)
            assertEquals(1, importRepo.entries.value.size)
            assertEquals(420, importRepo.entries.value[0].watchedEpisodes)
            assertEquals(MalWatchStatus.WATCHING, importRepo.entries.value[0].status)

            // Re-import the exact same file: all items deduplicated cleanly
            controller.startImportFromStream { ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)) }

            val secondPreview = withTimeout(5_000L) {
                controller.uiState.first { it is MalImportUiState.Preview } as MalImportUiState.Preview
            }
            assertEquals(0, secondPreview.plan.newBookmarks.size)
            assertEquals(1, secondPreview.plan.alreadyBookmarkedCount)
            assertEquals(0, secondPreview.plan.newWatchingEntries.size)
            assertEquals(1, secondPreview.plan.unchangedWatchingCount)
            assertEquals(0, secondPreview.plan.actionableCount(secondPreview.options))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun repositorySupportsRemoveAndClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeMalImportStore()
        val repo = MalImportRepository(store, dispatcher)
        advanceUntilIdle()

        repo.upsertAll(
            listOf(
                MalImportedEntry("1", 1, "Cowboy Bebop", "", "", "1998", "", MalWatchStatus.COMPLETED, 26, 26, 10, 100L),
                MalImportedEntry("21", 21, "One Piece", "", "", "1999", "", MalWatchStatus.WATCHING, 500, 0, 9, 200L),
            ),
        )
        advanceUntilIdle()
        assertEquals(2, repo.entries.value.size)
        // Watching entries sort before Completed
        assertEquals("21", repo.entries.value[0].anilistId)

        repo.remove("21")
        advanceUntilIdle()
        assertEquals(1, repo.entries.value.size)
        assertEquals("1", repo.entries.value[0].anilistId)

        repo.clearAll()
        advanceUntilIdle()
        assertTrue(repo.entries.value.isEmpty())
    }
}
