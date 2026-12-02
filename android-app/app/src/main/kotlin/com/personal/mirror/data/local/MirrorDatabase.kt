package com.personal.mirror.data.local

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadStatus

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

class MirrorDatabase(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {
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

        createDownloadsTable(db)
    }

    private fun createDownloadsTable(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS downloads (
                ott TEXT NOT NULL,
                content_id TEXT NOT NULL,
                title_id TEXT NOT NULL,
                title TEXT NOT NULL,
                is_series INTEGER NOT NULL,
                poster TEXT NOT NULL,
                backdrop TEXT NOT NULL,
                season_id TEXT NOT NULL DEFAULT '',
                season_num INTEGER NOT NULL DEFAULT 0,
                episode_num INTEGER NOT NULL DEFAULT 0,
                episode_title TEXT NOT NULL DEFAULT '',
                still_url TEXT NOT NULL DEFAULT '',
                runtime TEXT NOT NULL DEFAULT '',
                status TEXT NOT NULL,
                quality_height INTEGER NOT NULL DEFAULT 720,
                audio_lang TEXT NOT NULL DEFAULT '',
                total_segments INTEGER NOT NULL DEFAULT 0,
                completed_segments INTEGER NOT NULL DEFAULT 0,
                downloaded_bytes INTEGER NOT NULL DEFAULT 0,
                estimated_bytes INTEGER NOT NULL DEFAULT 0,
                duration_ms INTEGER NOT NULL DEFAULT 0,
                local_dir TEXT NOT NULL DEFAULT '',
                playable_uri TEXT NOT NULL DEFAULT '',
                public_file_path TEXT NOT NULL DEFAULT '',
                is_mp4 INTEGER NOT NULL DEFAULT 1,
                local_poster_path TEXT NOT NULL DEFAULT '',
                subtitles_json TEXT NOT NULL DEFAULT '',
                error_message TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (ott, content_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_title ON downloads(ott, title_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_created ON downloads(created_at DESC)")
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
        if (oldVersion < 3) {
            createDownloadsTable(db)
        }
    }

    fun getAllBookmarks(): List<BookmarkEntry> = readableDatabase.rawQuery(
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

    fun upsertBookmark(entry: BookmarkEntry) {
        val cv = ContentValues().apply {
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
        writableDatabase.insertWithOnConflict("bookmarks", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteBookmark(ott: Ott, titleId: String) {
        writableDatabase.delete("bookmarks", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
    }

    fun getAllWatchHistory(): List<WatchHistoryEntry> = readableDatabase.rawQuery(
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
                add(
                    WatchHistoryEntry(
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
                    ),
                )
            }
        }
    }

    fun upsertWatchHistory(entry: WatchHistoryEntry) {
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

    fun updateWatchHistoryNextEpisode(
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

    fun deleteWatchHistory(ott: Ott, titleId: String) {
        writableDatabase.delete("watch_history", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
        writableDatabase.delete("episode_progress", "ott = ? AND title_id = ?", arrayOf(ott.code, titleId))
    }

    fun clearWatchHistory() {
        writableDatabase.delete("watch_history", null, null)
        writableDatabase.delete("episode_progress", null, null)
    }

    fun upsertEpisodeProgress(entry: EpisodeProgressEntry) {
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

    fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry> =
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
                    val entry = EpisodeProgressEntry(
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
                    put(entry.episodeId, entry)
                }
            }
        }

    fun getRecentSearches(limit: Int = 12): List<String> = readableDatabase.rawQuery(
        "SELECT query FROM search_history ORDER BY updated_at DESC LIMIT ?",
        arrayOf(limit.toString()),
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(c.getString(0))
            }
        }
    }

    fun addSearchQuery(query: String) {
        val clean = query.trim()
        if (clean.length < 2) return
        val cv = ContentValues().apply {
            put("query", clean)
            put("updated_at", System.currentTimeMillis())
        }
        writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteSearchQuery(query: String) {
        writableDatabase.delete("search_history", "query = ?", arrayOf(query))
    }

    fun clearSearchHistory() {
        writableDatabase.delete("search_history", null, null)
    }

    fun getAllDownloads(): List<DownloadEntry> = readableDatabase.rawQuery(
        """
        SELECT ott, content_id, title_id, title, is_series, poster, backdrop,
               season_id, season_num, episode_num, episode_title, still_url, runtime,
               status, quality_height, audio_lang, total_segments, completed_segments,
               downloaded_bytes, estimated_bytes, duration_ms, local_dir, playable_uri,
               public_file_path, is_mp4, local_poster_path, subtitles_json, error_message,
               created_at, updated_at
        FROM downloads
        ORDER BY created_at DESC
        """.trimIndent(),
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    DownloadEntry(
                        ott = Ott.fromCode(c.getString(0)),
                        contentId = c.getString(1),
                        titleId = c.getString(2),
                        title = c.getString(3),
                        isSeries = c.getInt(4) == 1,
                        poster = c.getString(5),
                        backdrop = c.getString(6),
                        seasonId = c.getString(7),
                        seasonNum = c.getInt(8),
                        episodeNum = c.getInt(9),
                        episodeTitle = c.getString(10),
                        stillUrl = c.getString(11),
                        runtime = c.getString(12),
                        status = DownloadStatus.fromCode(c.getString(13)),
                        qualityHeight = c.getInt(14),
                        audioLang = c.getString(15),
                        totalSegments = c.getInt(16),
                        completedSegments = c.getInt(17),
                        downloadedBytes = c.getLong(18),
                        estimatedBytes = c.getLong(19),
                        durationMs = c.getLong(20),
                        localDir = c.getString(21),
                        playableUri = c.getString(22),
                        publicFilePath = c.getString(23),
                        isMp4 = c.getInt(24) == 1,
                        localPosterPath = c.getString(25),
                        subtitlesJson = c.getString(26),
                        errorMessage = c.getString(27),
                        createdAt = c.getLong(28),
                        updatedAt = c.getLong(29),
                    ),
                )
            }
        }
    }

    fun upsertDownload(entry: DownloadEntry) {
        val cv = ContentValues().apply {
            put("ott", entry.ott.code)
            put("content_id", entry.contentId)
            put("title_id", entry.titleId)
            put("title", entry.title)
            put("is_series", if (entry.isSeries) 1 else 0)
            put("poster", entry.poster)
            put("backdrop", entry.backdrop)
            put("season_id", entry.seasonId)
            put("season_num", entry.seasonNum)
            put("episode_num", entry.episodeNum)
            put("episode_title", entry.episodeTitle)
            put("still_url", entry.stillUrl)
            put("runtime", entry.runtime)
            put("status", entry.status.code)
            put("quality_height", entry.qualityHeight)
            put("audio_lang", entry.audioLang)
            put("total_segments", entry.totalSegments)
            put("completed_segments", entry.completedSegments)
            put("downloaded_bytes", entry.downloadedBytes)
            put("estimated_bytes", entry.estimatedBytes)
            put("duration_ms", entry.durationMs)
            put("local_dir", entry.localDir)
            put("playable_uri", entry.playableUri)
            put("public_file_path", entry.publicFilePath)
            put("is_mp4", if (entry.isMp4) 1 else 0)
            put("local_poster_path", entry.localPosterPath)
            put("subtitles_json", entry.subtitlesJson)
            put("error_message", entry.errorMessage)
            put("created_at", entry.createdAt)
            put("updated_at", entry.updatedAt)
        }
        writableDatabase.insertWithOnConflict("downloads", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteDownload(ott: Ott, contentId: String) {
        writableDatabase.delete("downloads", "ott = ? AND content_id = ?", arrayOf(ott.code, contentId))
    }

    companion object {
        private const val DB_NAME = "mirror_local.db"
        private const val DB_VERSION = 3
    }
}
