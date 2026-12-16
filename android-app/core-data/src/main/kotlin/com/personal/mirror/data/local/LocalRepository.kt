package com.personal.mirror.data.local

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.TitleDetail
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Pure merge helper for optimistic watch-history updates: replaces any existing entry
 * for (ott, titleId) and keeps the list sorted by [WatchHistoryEntry.updatedAt] descending.
 */
internal fun mergeWatchHistory(
    current: List<WatchHistoryEntry>,
    updated: WatchHistoryEntry,
): List<WatchHistoryEntry> {
    val filtered = current.filterNot { it.ott == updated.ott && it.titleId == updated.titleId }
    return (listOf(updated) + filtered).sortedByDescending { it.updatedAt }
}

/**
 * Pure merge helper for initial SQLite hydration: combines DB rows with any early in-memory
 * optimistic updates, keeping the entry with the higher [WatchHistoryEntry.updatedAt] per
 * `(ott, titleId)` so async hydration can never clobber newer playback progress.
 */
internal fun mergeHydratedWatchHistory(
    current: List<WatchHistoryEntry>,
    fromDb: List<WatchHistoryEntry>,
): List<WatchHistoryEntry> {
    val byKey = LinkedHashMap<Pair<Ott, String>, WatchHistoryEntry>(fromDb.size + current.size)
    for (entry in fromDb) {
        byKey[entry.ott to entry.titleId] = entry
    }
    for (entry in current) {
        val key = entry.ott to entry.titleId
        val existing = byKey[key]
        if (existing == null || entry.updatedAt >= existing.updatedAt) {
            byKey[key] = entry
        }
    }
    return byKey.values.sortedByDescending { it.updatedAt }
}

class LocalRepository internal constructor(
    private val db: LocalDataStore,
    private val dbDispatcher: CoroutineDispatcher,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    constructor(db: MirrorDatabase) : this(
        db = db as LocalDataStore,
        dbDispatcher = Dispatchers.IO.limitedParallelism(1),
    )

    /**
     * Application-lived, FIFO-serialized writer scope so progress saves triggered during
     * Activity teardown (onPause/onStop/onDestroy) are never cancelled and never race out of order.
     */
    private val writeScope = CoroutineScope(SupervisorJob() + dbDispatcher)

    private val _bookmarks = MutableStateFlow<List<BookmarkEntry>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkEntry>> = _bookmarks.asStateFlow()

    private val _watchHistory = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    val watchHistory: StateFlow<List<WatchHistoryEntry>> = _watchHistory.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    init {
        // Hydrate off the main thread so Application.onCreate() has zero blocking SQLite I/O.
        writeScope.launch {
            val dbBookmarks = db.getAllBookmarks()
            val dbHistory = db.getAllWatchHistory()
            val dbSearches = db.getRecentSearches()
            _bookmarks.value = dbBookmarks
            _watchHistory.update { current -> mergeHydratedWatchHistory(current, dbHistory) }
            _recentSearches.value = dbSearches
        }
    }

    fun isBookmarked(ott: Ott, titleId: String): Boolean =
        _bookmarks.value.any { it.ott == ott && it.titleId == titleId }

    fun historyFor(ott: Ott, titleId: String): WatchHistoryEntry? =
        _watchHistory.value.firstOrNull { it.ott == ott && it.titleId == titleId }

    suspend fun toggleBookmark(detail: TitleDetail): Boolean = withContext(dbDispatcher) {
        val exists = isBookmarked(detail.ott, detail.id)
        if (exists) {
            db.deleteBookmark(detail.ott, detail.id)
        } else {
            db.upsertBookmark(
                BookmarkEntry(
                    ott = detail.ott,
                    titleId = detail.id,
                    title = detail.title,
                    isSeries = detail.isSeries,
                    poster = detail.poster,
                    backdrop = detail.backdrop,
                    year = detail.year,
                    rating = detail.rating,
                    addedAt = System.currentTimeMillis(),
                ),
            )
        }
        _bookmarks.value = db.getAllBookmarks()
        !exists
    }

    suspend fun toggleBookmarkSimple(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean,
        poster: String,
        backdrop: String,
        year: String = "",
        rating: String = "",
    ): Boolean = withContext(dbDispatcher) {
        val exists = isBookmarked(ott, titleId)
        if (exists) {
            db.deleteBookmark(ott, titleId)
        } else {
            db.upsertBookmark(
                BookmarkEntry(
                    ott = ott,
                    titleId = titleId,
                    title = title,
                    isSeries = isSeries,
                    poster = poster,
                    backdrop = backdrop,
                    year = year,
                    rating = rating,
                    addedAt = System.currentTimeMillis(),
                ),
            )
        }
        _bookmarks.value = db.getAllBookmarks()
        !exists
    }

    suspend fun removeBookmark(ott: Ott, titleId: String) = withContext(dbDispatcher) {
        db.deleteBookmark(ott, titleId)
        _bookmarks.value = db.getAllBookmarks()
    }

    /**
     * Atomically inserts only bookmarks that do not already exist in SQLite for `(ott, titleId)`,
     * preserving existing bookmarks and their `addedAt` timestamps. Returns the count inserted.
     */
    suspend fun addBookmarksIfMissing(entries: List<BookmarkEntry>): Int = withContext(dbDispatcher) {
        if (entries.isEmpty()) return@withContext 0
        val added = db.insertMissingBookmarks(entries)
        if (added > 0) {
            _bookmarks.value = db.getAllBookmarks()
        }
        added
    }

    /**
     * Immediately updates the in-memory [watchHistory] StateFlow so returning screens see the
     * exact millisecond with zero lag, then commits to SQLite in strict FIFO order on [writeScope]
     * (never cancelled by Activity lifecycle teardown).
     */
    fun recordProgressAsync(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean,
        poster: String,
        backdrop: String,
        contentId: String,
        seasonId: String,
        seasonNum: Int,
        episodeNum: Int,
        episodeTitle: String,
        stillUrl: String,
        positionMs: Long,
        durationMs: Long,
        nextEpisode: NextEpisodeRef? = null,
        seriesFinished: Boolean = false,
    ) {
        val now = System.currentTimeMillis()
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)
        val existing = _watchHistory.value.firstOrNull { it.ott == ott && it.titleId == titleId }
        val sameEpisode = existing != null && existing.lastContentId == contentId
        val resolvedNextId = when {
            nextEpisode != null -> nextEpisode.contentId
            seriesFinished -> ""
            sameEpisode -> existing!!.nextContentId
            else -> ""
        }
        val resolvedNextSeasonId = when {
            nextEpisode != null -> nextEpisode.seasonId
            seriesFinished -> ""
            sameEpisode -> existing!!.nextSeasonId
            else -> ""
        }
        val resolvedNextSeasonNum = when {
            nextEpisode != null -> nextEpisode.seasonNum
            seriesFinished -> 0
            sameEpisode -> existing!!.nextSeasonNum
            else -> 0
        }
        val resolvedNextEpisodeNum = when {
            nextEpisode != null -> nextEpisode.episodeNum
            seriesFinished -> 0
            sameEpisode -> existing!!.nextEpisodeNum
            else -> 0
        }
        val resolvedNextEpisodeTitle = when {
            nextEpisode != null -> nextEpisode.episodeTitle
            seriesFinished -> ""
            sameEpisode -> existing!!.nextEpisodeTitle
            else -> ""
        }
        val resolvedNextStillUrl = when {
            nextEpisode != null -> nextEpisode.stillUrl
            seriesFinished -> ""
            sameEpisode -> existing!!.nextStillUrl
            else -> ""
        }
        val resolvedFinished = when {
            nextEpisode != null -> false
            seriesFinished -> true
            sameEpisode -> existing!!.seriesFinished
            else -> false
        }

        val historyEntry = WatchHistoryEntry(
            ott = ott,
            titleId = titleId,
            title = title,
            isSeries = isSeries,
            poster = poster,
            backdrop = backdrop,
            lastContentId = contentId,
            lastSeasonId = seasonId,
            lastSeasonNum = seasonNum,
            lastEpisodeNum = episodeNum,
            lastEpisodeTitle = episodeTitle,
            positionMs = safePos,
            durationMs = safeDur,
            updatedAt = now,
            nextContentId = resolvedNextId,
            nextSeasonId = resolvedNextSeasonId,
            nextSeasonNum = resolvedNextSeasonNum,
            nextEpisodeNum = resolvedNextEpisodeNum,
            nextEpisodeTitle = resolvedNextEpisodeTitle,
            nextStillUrl = resolvedNextStillUrl,
            seriesFinished = resolvedFinished,
        )
        val epEntry = if (isSeries) {
            EpisodeProgressEntry(
                ott = ott,
                titleId = titleId,
                episodeId = contentId,
                seasonId = seasonId,
                seasonNum = seasonNum,
                episodeNum = episodeNum,
                episodeTitle = episodeTitle,
                stillUrl = stillUrl,
                positionMs = safePos,
                durationMs = safeDur,
                updatedAt = now,
            )
        } else {
            null
        }

        // Optimistic synchronous update so MainActivity/DetailScreen render the exact position immediately.
        _watchHistory.update { current -> mergeWatchHistory(current, historyEntry) }

        // Durable, strictly ordered SQLite commit immune to Activity lifecycle cancellation.
        writeScope.launch {
            db.upsertWatchHistory(historyEntry)
            if (epEntry != null) {
                db.upsertEpisodeProgress(epEntry)
            }
        }
    }

    /**
     * Merges a watch-history entry synced from Mirror TV only if this device has no record
     * for `(ott, titleId)` or the TV record has a strictly newer [WatchHistoryEntry.updatedAt].
     * Preserves the original timestamp so repeat syncs are idempotent.
     */
    fun mergeRemoteHistoryAsync(remote: WatchHistoryEntry) {
        if (remote.titleId.isBlank() || remote.lastContentId.isBlank() || remote.updatedAt <= 0L) return
        val existing = _watchHistory.value.firstOrNull { it.ott == remote.ott && it.titleId == remote.titleId }
        if (existing != null && existing.updatedAt >= remote.updatedAt) return

        val epEntry = if (remote.isSeries) {
            EpisodeProgressEntry(
                ott = remote.ott,
                titleId = remote.titleId,
                episodeId = remote.lastContentId,
                seasonId = remote.lastSeasonId,
                seasonNum = remote.lastSeasonNum,
                episodeNum = remote.lastEpisodeNum,
                episodeTitle = remote.lastEpisodeTitle,
                stillUrl = remote.backdrop.ifBlank { remote.poster },
                positionMs = remote.positionMs.coerceAtLeast(0L),
                durationMs = remote.durationMs.coerceAtLeast(0L),
                updatedAt = remote.updatedAt,
            )
        } else {
            null
        }

        _watchHistory.update { current -> mergeWatchHistory(current, remote) }
        writeScope.launch {
            db.upsertWatchHistory(remote)
            if (epEntry != null) {
                db.upsertEpisodeProgress(epEntry)
            }
        }
    }

    /**
     * Attaches the resolved next episode (or marks the series finished) to an existing
     * watch-history row, guarded by [expectedLastContentId] so stale resolutions cannot
     * overwrite newer playback.
     */
    fun updateNextEpisodeAsync(
        ott: Ott,
        titleId: String,
        expectedLastContentId: String,
        next: NextEpisodeRef?,
        seriesFinished: Boolean,
    ) {
        _watchHistory.update { current ->
            current.map { entry ->
                if (entry.ott == ott && entry.titleId == titleId && entry.lastContentId == expectedLastContentId) {
                    entry.copy(
                        nextContentId = next?.contentId.orEmpty(),
                        nextSeasonId = next?.seasonId.orEmpty(),
                        nextSeasonNum = next?.seasonNum ?: 0,
                        nextEpisodeNum = next?.episodeNum ?: 0,
                        nextEpisodeTitle = next?.episodeTitle.orEmpty(),
                        nextStillUrl = next?.stillUrl.orEmpty(),
                        seriesFinished = seriesFinished,
                    )
                } else {
                    entry
                }
            }
        }
        writeScope.launch {
            db.updateWatchHistoryNextEpisode(
                ott = ott,
                titleId = titleId,
                expectedLastContentId = expectedLastContentId,
                next = next,
                seriesFinished = seriesFinished,
            )
        }
    }

    suspend fun recordProgress(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean,
        poster: String,
        backdrop: String,
        contentId: String,
        seasonId: String,
        seasonNum: Int,
        episodeNum: Int,
        episodeTitle: String,
        stillUrl: String,
        positionMs: Long,
        durationMs: Long,
    ) {
        recordProgressAsync(
            ott = ott,
            titleId = titleId,
            title = title,
            isSeries = isSeries,
            poster = poster,
            backdrop = backdrop,
            contentId = contentId,
            seasonId = seasonId,
            seasonNum = seasonNum,
            episodeNum = episodeNum,
            episodeTitle = episodeTitle,
            stillUrl = stillUrl,
            positionMs = positionMs,
            durationMs = durationMs,
        )
        // Barrier on dbDispatcher to guarantee SQLite write has flushed when caller awaits.
        withContext(dbDispatcher) { Unit }
    }

    suspend fun getWatchHistoryEntry(ott: Ott, titleId: String): WatchHistoryEntry? =
        withContext(dbDispatcher) {
            db.getWatchHistoryEntry(ott, titleId)
        }

    suspend fun getEpisodeProgress(ott: Ott, episodeId: String): EpisodeProgressEntry? =
        withContext(dbDispatcher) {
            db.getEpisodeProgress(ott, episodeId)
        }

    suspend fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry> =
        withContext(dbDispatcher) {
            db.getEpisodeProgressMap(ott, titleId)
        }

    suspend fun removeHistory(ott: Ott, titleId: String) = withContext(dbDispatcher) {
        db.deleteWatchHistory(ott, titleId)
        _watchHistory.value = db.getAllWatchHistory()
    }

    suspend fun clearHistory() = withContext(dbDispatcher) {
        db.clearWatchHistory()
        _watchHistory.value = emptyList()
    }

    suspend fun recordSearch(query: String) = withContext(dbDispatcher) {
        db.addSearchQuery(query)
        _recentSearches.value = db.getRecentSearches()
    }

    suspend fun deleteSearch(query: String) = withContext(dbDispatcher) {
        db.deleteSearchQuery(query)
        _recentSearches.value = db.getRecentSearches()
    }

    suspend fun clearSearchHistory() = withContext(dbDispatcher) {
        db.clearSearchHistory()
        _recentSearches.value = emptyList()
    }
}
