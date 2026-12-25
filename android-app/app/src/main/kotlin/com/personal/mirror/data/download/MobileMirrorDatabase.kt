package com.personal.mirror.data.download

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.MirrorDatabase

/**
 * Mobile-only extension of [MirrorDatabase] that keeps the offline `downloads` table
 * inside the existing `mirror_local.db` without pulling download models into `:core-data` or `:app-tv`.
 */
class MobileMirrorDatabase(context: Context) : MirrorDatabase(context) {
    override fun onCreateExtraTables(db: SQLiteDatabase) {
        createDownloadsTable(db)
    }

    override fun onUpgradeExtraTables(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 3) {
            createDownloadsTable(db)
        }
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (db.isReadOnly) return
        val columns = db.rawQuery("PRAGMA table_info(downloads)", null).use { c ->
            buildSet { while (c.moveToNext()) add(c.getString(1)) }
        }
        for (name in listOf("audio_langs", "missing_audio")) {
            if (columns.isNotEmpty() && name !in columns) {
                db.execSQL("ALTER TABLE downloads ADD COLUMN $name TEXT NOT NULL DEFAULT ''")
            }
        }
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
                audio_langs TEXT NOT NULL DEFAULT '',
                missing_audio TEXT NOT NULL DEFAULT '',
                created_at INTEGER NOT NULL,
                updated_at INTEGER NOT NULL,
                PRIMARY KEY (ott, content_id)
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_title ON downloads(ott, title_id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_downloads_created ON downloads(created_at DESC)")
    }

    fun getAllDownloads(): List<DownloadEntry> = readableDatabase.rawQuery(
        """
        SELECT ott, content_id, title_id, title, is_series, poster, backdrop,
               season_id, season_num, episode_num, episode_title, still_url, runtime,
               status, quality_height, audio_lang, total_segments, completed_segments,
               downloaded_bytes, estimated_bytes, duration_ms, local_dir, playable_uri,
               public_file_path, is_mp4, local_poster_path, subtitles_json, error_message,
               created_at, updated_at, audio_langs, missing_audio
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
                        audioLangs = c.getString(30),
                        missingAudio = c.getString(31),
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
            put("audio_langs", entry.audioLangs)
            put("missing_audio", entry.missingAudio)
            put("created_at", entry.createdAt)
            put("updated_at", entry.updatedAt)
        }
        writableDatabase.insertWithOnConflict("downloads", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }

    fun deleteDownload(ott: Ott, contentId: String) {
        writableDatabase.delete("downloads", "ott = ? AND content_id = ?", arrayOf(ott.code, contentId))
    }
}
