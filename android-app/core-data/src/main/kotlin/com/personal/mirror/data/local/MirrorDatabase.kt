package com.personal.mirror.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.personal.mirror.data.api.Ott

data class BookmarkEntry(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val year: String,
    val rating: String,
    val addedAt: Long,
)

data class WatchHistoryEntry(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val lastContentId: String,
    val lastSeasonId: String,
    val lastSeasonNum: Int,
    val lastEpisodeNum: Int,
    val lastEpisodeTitle: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val nextContentId: String = "",
    val nextSeasonId: String = "",
    val nextSeasonNum: Int = 0,
    val nextEpisodeNum: Int = 0,
    val nextEpisodeTitle: String = "",
    val nextStillUrl: String = "",
    val seriesFinished: Boolean = false,
)

data class NextEpisodeRef(
    val contentId: String,
    val seasonId: String,
    val seasonNum: Int,
    val episodeNum: Int,
    val episodeTitle: String,
    val stillUrl: String = "",
)

data class EpisodeProgressEntry(
    val ott: Ott,
    val titleId: String,
    val episodeId: String,
    val seasonId: String,
    val seasonNum: Int,
    val episodeNum: Int,
    val episodeTitle: String,
    val stillUrl: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
)

interface LocalDataStore {
    fun getAllBookmarks(): List<BookmarkEntry>
    fun upsertBookmark(entry: BookmarkEntry)
    fun insertMissingBookmarks(entries: List<BookmarkEntry>): Int {
        val existingKeys = getAllBookmarks()
            .mapTo(HashSet()) { it.ott to it.titleId }
        var added = 0
        for (entry in entries) {
            if (existingKeys.add(entry.ott to entry.titleId)) {
                upsertBookmark(entry)
                added++
            }
        }
        return added
    }
    fun deleteBookmark(ott: Ott, titleId: String)
    fun getAllWatchHistory(): List<WatchHistoryEntry>
    fun getWatchHistoryEntry(ott: Ott, titleId: String): WatchHistoryEntry?
    fun upsertWatchHistory(entry: WatchHistoryEntry)
    fun updateWatchHistoryNextEpisode(
        ott: Ott,
        titleId: String,
        expectedLastContentId: String,
        next: NextEpisodeRef?,
        seriesFinished: Boolean,
    )
    fun deleteWatchHistory(ott: Ott, titleId: String)
    fun clearWatchHistory()
    fun upsertEpisodeProgress(entry: EpisodeProgressEntry)
    fun getEpisodeProgress(ott: Ott, episodeId: String): EpisodeProgressEntry?
    fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry>
    fun getRecentSearches(limit: Int = 12): List<String>
    fun addSearchQuery(query: String)
    fun deleteSearchQuery(query: String)
    fun clearSearchHistory()
}

open class MirrorDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION), LocalDataStore {
    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE bookmarks (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                title TEXT NOT NULL,
                is_series INTEGER NOT NULL,
                poster TEXT NOT NULL,
                backdrop TEXT NOT NULL,
                year TEXT NOT NULL,
                rating TEXT NOT NULL,
                added_at INTEGER NOT NULL,
                PRIMARY KEY (ott, title_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_bookmarks_added ON bookmarks(added_at DESC)")

        db.execSQL(
            """
            CREATE TABLE watch_history (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                title TEXT NOT NULL,
                is_series INTEGER NOT NULL,
                poster TEXT NOT NULL,
                backdrop TEXT NOT NULL,
                last_content_id TEXT NOT NULL,
                last_season_id TEXT NOT NULL,
                last_season_num INTEGER NOT NULL,
                last_episode_num INTEGER NOT NULL,
                last_episode_title TEXT NOT NULL,
                position_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                next_content_id TEXT NOT NULL DEFAULT '',
                next_season_id TEXT NOT NULL DEFAULT '',
                next_season_num INTEGER NOT NULL DEFAULT 0,
                next_episode_num INTEGER NOT NULL DEFAULT 0,
                next_episode_title TEXT NOT NULL DEFAULT '',
                next_still_url TEXT NOT NULL DEFAULT '',
                series_finished INTEGER NOT NULL DEFAULT 0,
                PRIMARY KEY (ott, title_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_history_updated ON watch_history(updated_at DESC)")

        db.execSQL(
            """
            CREATE TABLE episode_progress (
                ott TEXT NOT NULL,
                title_id TEXT NOT NULL,
                episode_id TEXT NOT NULL,
                season_id TEXT NOT NULL,
                season_num INTEGER NOT NULL,
                episode_num INTEGER NOT NULL,
                episode_title TEXT NOT NULL,
                still_url TEXT NOT NULL,
                position_ms INTEGER NOT NULL,
                duration_ms INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (ott, episode_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_ep_progress_title ON episode_progress(ott, title_id)")

        db.execSQL(
            """
            CREATE TABLE search_history (
                query TEXT PRIMARY KEY,
                updated_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )

        onCreateExtraTables(db)
    }

    protected open fun onCreateExtraTables(db: SQLiteDatabase) = Unit

    protected open fun onUpgradeExtraTables(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun onDowngrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // The earlier v4 beta only added tables and columns with defaults. Keep them intact.
        if (oldVersion == 4 && newVersion == 3) return
        super.onDowngrade(db, oldVersion, newVersion)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_content_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_season_id TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_season_num INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_episode_num INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_episode_title TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN next_still_url TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE watch_history ADD COLUMN series_finished INTEGER NOT NULL DEFAULT 0")
        }
        onUpgradeExtraTables(db, oldVersion, newVersion)
    }

    override fun getAllBookmarks(): List<BookmarkEntry> = readableDatabase.rawQuery(
        "SELECT ott, title_id, title, is_series, poster, backdrop, year, rating, added_at FROM bookmarks ORDER BY added_at DESC",
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    BookmarkEntry(
                        ott = Ott.fromCode(c.getString(0)),
                        titleId = c.getString(1),
                        title = c.getString(2),
                        isSeries = c.getInt(3) == 1,
                        poster = c.getString(4),
                        backdrop = c.getString(5),
                        year = c.getString(6),
                        rating = c.getString(7),
                        addedAt = c.getLong(8),
                    ),
                )
            }
        }
    }

    private fun bookmarkValues(entry: BookmarkEntry) = ContentValues().apply {
        put("ott", entry.ott.code)
        put("title_id", entry.titleId)
        put("title", entry.title)
        put("is_series", if (entry.isSeries) 1 else 0)
        put("poster", entry.poster)
        put("backdrop", entry.backdrop)
        put("year", entry.year)
        put("rating", entry.rating)
        put("added_at", entry.addedAt)
    }

    override fun upsertBookmark(entry: BookmarkEntry) {
        writableDatabase.insertWithOnConflict("bookmarks", null, bookmarkValues(entry), SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun insertMissingBookmarks(entries: List<BookmarkEntry>): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val existing = getAllBookmarks().mapTo(HashSet()) { it.ott to it.titleId }
            var added = 0
            for (entry in entries) {
                if (!existing.add(entry.ott to entry.titleId)) continue
                db.insertOrThrow("bookmarks", null, bookmarkValues(entry))
                added++
            }
            db.setTransactionSuccessful()
            return added
        } finally {
            db.endTransaction()
        }
    }

    override fun deleteBookmark(ott: Ott, titleId: String) {
        writableDatabase.delete("bookmarks", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
    }

    private fun readWatchHistoryEntry(c: Cursor): WatchHistoryEntry = WatchHistoryEntry(
        ott = Ott.fromCode(c.getString(0)),
        titleId = c.getString(1),
        title = c.getString(2),
        isSeries = c.getInt(3) == 1,
        poster = c.getString(4),
        backdrop = c.getString(5),
        lastContentId = c.getString(6),
        lastSeasonId = c.getString(7),
        lastSeasonNum = c.getInt(8),
        lastEpisodeNum = c.getInt(9),
        lastEpisodeTitle = c.getString(10),
        positionMs = c.getLong(11),
        durationMs = c.getLong(12),
        updatedAt = c.getLong(13),
        nextContentId = c.getString(14),
        nextSeasonId = c.getString(15),
        nextSeasonNum = c.getInt(16),
        nextEpisodeNum = c.getInt(17),
        nextEpisodeTitle = c.getString(18),
        nextStillUrl = c.getString(19),
        seriesFinished = c.getInt(20) == 1,
    )

    override fun getAllWatchHistory(): List<WatchHistoryEntry> = readableDatabase.rawQuery(
        """
        SELECT ott, title_id, title, is_series, poster, backdrop,
               last_content_id, last_season_id, last_season_num, last_episode_num, last_episode_title,
               position_ms, duration_ms, updated_at,
               next_content_id, next_season_id, next_season_num, next_episode_num, next_episode_title,
               next_still_url, series_finished
        FROM watch_history
        ORDER BY updated_at DESC
        """.trimIndent(),
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(readWatchHistoryEntry(c))
            }
        }
    }

    override fun getWatchHistoryEntry(ott: Ott, titleId: String): WatchHistoryEntry? = readableDatabase.rawQuery(
        """
        SELECT ott, title_id, title, is_series, poster, backdrop,
               last_content_id, last_season_id, last_season_num, last_episode_num, last_episode_title,
               position_ms, duration_ms, updated_at,
               next_content_id, next_season_id, next_season_num, next_episode_num, next_episode_title,
               next_still_url, series_finished
        FROM watch_history
        WHERE ott = ? AND title_id = ?
        LIMIT 1
        """.trimIndent(),
        arrayOf(ott.code, titleId),
    ).use { c ->
        if (c.moveToFirst()) readWatchHistoryEntry(c) else null
    }

    override fun upsertWatchHistory(entry: WatchHistoryEntry) {
        val cv = ContentValues().apply {
            put("ott", entry.ott.code)
            put("title_id", entry.titleId)
            put("title", entry.title)
            put("is_series", if (entry.isSeries) 1 else 0)
            put("poster", entry.poster)
            put("backdrop", entry.backdrop)
            put("last_content_id", entry.lastContentId)
            put("last_season_id", entry.lastSeasonId)
            put("last_season_num", entry.lastSeasonNum)
            put("last_episode_num", entry.lastEpisodeNum)
            put("last_episode_title", entry.lastEpisodeTitle)
            put("position_ms", entry.positionMs)
            put("duration_ms", entry.durationMs)
            put("updated_at", entry.updatedAt)
            put("next_content_id", entry.nextContentId)
            put("next_season_id", entry.nextSeasonId)
            put("next_season_num", entry.nextSeasonNum)
            put("next_episode_num", entry.nextEpisodeNum)
            put("next_episode_title", entry.nextEpisodeTitle)
            put("next_still_url", entry.nextStillUrl)
            put("series_finished", if (entry.seriesFinished) 1 else 0)
        }
        writableDatabase.insertWithOnConflict("watch_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun updateWatchHistoryNextEpisode(
        ott: Ott,
        titleId: String,
        expectedLastContentId: String,
        next: NextEpisodeRef?,
        seriesFinished: Boolean,
    ) {
        val cv = ContentValues().apply {
            put("next_content_id", next?.contentId.orEmpty())
            put("next_season_id", next?.seasonId.orEmpty())
            put("next_season_num", next?.seasonNum ?: 0)
            put("next_episode_num", next?.episodeNum ?: 0)
            put("next_episode_title", next?.episodeTitle.orEmpty())
            put("next_still_url", next?.stillUrl.orEmpty())
            put("series_finished", if (seriesFinished) 1 else 0)
        }
        writableDatabase.update(
            "watch_history",
            cv,
            "ott = ? AND title_id = ? AND last_content_id = ?",
            arrayOf(ott.code, titleId, expectedLastContentId),
        )
    }

    override fun deleteWatchHistory(ott: Ott, titleId: String) {
        writableDatabase.delete("watch_history", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
        writableDatabase.delete("episode_progress", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
    }

    override fun clearWatchHistory() {
        writableDatabase.delete("watch_history", null, null)
        writableDatabase.delete("episode_progress", null, null)
    }

    private fun readEpisodeProgressEntry(c: Cursor): EpisodeProgressEntry = EpisodeProgressEntry(
        ott = Ott.fromCode(c.getString(0)),
        titleId = c.getString(1),
        episodeId = c.getString(2),
        seasonId = c.getString(3),
        seasonNum = c.getInt(4),
        episodeNum = c.getInt(5),
        episodeTitle = c.getString(6),
        stillUrl = c.getString(7),
        positionMs = c.getLong(8),
        durationMs = c.getLong(9),
        updatedAt = c.getLong(10),
    )

    override fun upsertEpisodeProgress(entry: EpisodeProgressEntry) {
        val cv = ContentValues().apply {
            put("ott", entry.ott.code)
            put("title_id", entry.titleId)
            put("episode_id", entry.episodeId)
            put("season_id", entry.seasonId)
            put("season_num", entry.seasonNum)
            put("episode_num", entry.episodeNum)
            put("episode_title", entry.episodeTitle)
            put("still_url", entry.stillUrl)
            put("position_ms", entry.positionMs)
            put("duration_ms", entry.durationMs)
            put("updated_at", entry.updatedAt)
        }
        writableDatabase.insertWithOnConflict("episode_progress", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun getEpisodeProgress(ott: Ott, episodeId: String): EpisodeProgressEntry? =
        readableDatabase.rawQuery(
            """
            SELECT ott, title_id, episode_id, season_id, season_num, episode_num, episode_title,
                   still_url, position_ms, duration_ms, updated_at
            FROM episode_progress
            WHERE ott = ? AND episode_id = ?
            LIMIT 1
            """.trimIndent(),
            arrayOf(ott.code, episodeId),
        ).use { c ->
            if (c.moveToFirst()) readEpisodeProgressEntry(c) else null
        }

    override fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry> =
        readableDatabase.rawQuery(
            """
            SELECT ott, title_id, episode_id, season_id, season_num, episode_num, episode_title,
                   still_url, position_ms, duration_ms, updated_at
            FROM episode_progress
            WHERE ott = ? AND title_id = ?
            """.trimIndent(),
            arrayOf(ott.code, titleId),
        ).use { c ->
            buildMap {
                while (c.moveToNext()) {
                    val entry = readEpisodeProgressEntry(c)
                    put(entry.episodeId, entry)
                }
            }
        }

    override fun getRecentSearches(limit: Int): List<String> = readableDatabase.rawQuery(
        "SELECT query FROM search_history ORDER BY updated_at DESC LIMIT ?",
        arrayOf(limit.toString()),
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(c.getString(0))
            }
        }
    }

    override fun addSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        val cv = ContentValues().apply {
            put("query", clean)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    override fun deleteSearchQuery(query: String) {
        writableDatabase.delete("search_history", "query = ?", arrayOf(query))
    }

    override fun clearSearchHistory() {
        writableDatabase.delete("search_history", null, null)
    }

    companion object {
        private const val DB_NAME = "mirror_local.db"
        private const val DB_VERSION = 3
    }
}
