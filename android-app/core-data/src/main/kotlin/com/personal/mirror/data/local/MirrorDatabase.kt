package com.personal.mirror.data.local

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.personal.mirror.data.api.Ott
import java.util.UUID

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
    /** When the viewer hid this from Continue Watching; later playback shows it again. */
    val dismissedAt: Long = 0L,
) {
    val hiddenFromContinueWatching: Boolean get() = dismissedAt > 0L && dismissedAt >= updatedAt
}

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
    fun dismissWatchHistory(ott: Ott, titleId: String, dismissedAt: Long) {
        getWatchHistoryEntry(ott, titleId)?.let { upsertWatchHistory(it.copy(dismissedAt = dismissedAt)) }
    }
    fun getWatchHistoryPage(limit: Int, offset: Int): List<WatchHistoryEntry> =
        getAllWatchHistory().drop(offset).take(limit)
    fun clearWatchHistory()
    fun upsertEpisodeProgress(entry: EpisodeProgressEntry)
    fun getEpisodeProgress(ott: Ott, episodeId: String): EpisodeProgressEntry?
    fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry>
    fun getRecentSearches(limit: Int = 12): List<String>
    fun addSearchQuery(query: String)
    fun deleteSearchQuery(query: String)
    fun clearSearchHistory()
}

open class MirrorDatabase(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION), LocalDataStore {
    @Volatile
    private var activeBound = false

    @Volatile
    private var activeId: String? = null

    internal val profileStore: ProfileStore = object : ProfileStore {
        override fun profiles() = readProfiles()
        override fun saveProfile(record: ProfileRecord) = writeProfile(record)
        override fun deleteProfile(id: String) = removeProfile(id)
        override fun lastSelectedId() = readLastSelectedId()
        override fun setLastSelectedId(id: String) = writeLastSelectedId(id)
        override fun bindActive(id: String?) {
            activeId = id
            activeBound = true
        }
        override fun library(profileId: String): LocalDataStore = ProfileLibrary(profileId)
    }

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        createProfileTables(db)
        insertMainProfile(db)
        PERSONAL_TABLES.forEach { createPersonalTable(db, it, it.name) }
        PERSONAL_TABLES.forEach { it.indexes.forEach(db::execSQL) }
        onCreateExtraTables(db)
    }

    protected open fun onCreateExtraTables(db: SQLiteDatabase) = Unit

    protected open fun onUpgradeExtraTables(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    /** Runs inside the upgrade transaction, after the rebuild. */
    protected open fun onProfilesMigrated(db: SQLiteDatabase) = Unit

    /** SQLiteOpenHelper wraps this and the version bump in one transaction. */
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
        if (oldVersion < 5) migrateToProfiles(db)
    }

    private fun createProfileTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE profiles (
                id TEXT PRIMARY KEY,
                name TEXT NOT NULL,
                name_key TEXT NOT NULL UNIQUE,
                avatar_id TEXT NOT NULL,
                created_at INTEGER NOT NULL,
                is_original INTEGER NOT NULL DEFAULT 0,
                share_activity INTEGER NOT NULL DEFAULT 0,
                pin_verifier TEXT,
                recovery_verifier TEXT,
                failed_attempts INTEGER NOT NULL DEFAULT 0,
                retry_after INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE TABLE profile_meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
    }

    private fun insertMainProfile(db: SQLiteDatabase): String {
        val main = ProfileRecord(
            id = UUID.randomUUID().toString(),
            name = "Main",
            avatarId = ProfileAvatars.DEFAULT,
            createdAt = System.currentTimeMillis(),
            original = true,
            shareActivity = true,
        )
        db.insertOrThrow("profiles", null, profileValues(main))
        return main.id
    }

    private fun createPersonalTable(db: SQLiteDatabase, table: PersonalTable, name: String) {
        db.execSQL(
            "CREATE TABLE $name (profile_id TEXT NOT NULL, ${table.columns}, " +
                "PRIMARY KEY (profile_id, ${table.key}))",
        )
    }

    /** Rebuilds the v3 / v4-beta personal tables around Main, keeping any beta-only columns. */
    private fun migrateToProfiles(db: SQLiteDatabase) {
        createProfileTables(db)
        val mainId = insertMainProfile(db)
        for (table in PERSONAL_TABLES) {
            val rebuilt = "${table.name}_profiles"
            createPersonalTable(db, table, rebuilt)
            val present = columnsOf(db, rebuilt).mapTo(HashSet()) { it.name }
            val old = columnsOf(db, table.name)
            for (column in old.filter { it.name !in present }) {
                val notNull = if (column.notNull && column.default != null) " NOT NULL" else ""
                val default = column.default?.let { " DEFAULT $it" }.orEmpty()
                db.execSQL("ALTER TABLE $rebuilt ADD COLUMN ${column.name} ${column.type}$notNull$default")
            }
            val names = old.joinToString(", ") { it.name }
            db.execSQL(
                "INSERT INTO $rebuilt (profile_id, $names) SELECT ?, $names FROM ${table.name}",
                arrayOf<Any>(mainId),
            )
            check(countRows(db, rebuilt) == countRows(db, table.name)) { "Row count changed for ${table.name}" }
            db.execSQL("DROP TABLE ${table.name}")
            db.execSQL("ALTER TABLE $rebuilt RENAME TO ${table.name}")
            table.indexes.forEach(db::execSQL)
            if (old.any { it.name == "canonical_key" }) table.betaIndex?.let(db::execSQL)
        }
        onProfilesMigrated(db)
    }

    private class Column(val name: String, val type: String, val notNull: Boolean, val default: String?)

    private fun columnsOf(db: SQLiteDatabase, table: String): List<Column> =
        db.rawQuery("PRAGMA table_info($table)", null).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(Column(c.getString(1), c.getString(2), c.getInt(3) == 1, c.getString(4)))
                }
            }
        }

    private fun countRows(db: SQLiteDatabase, table: String): Long =
        db.rawQuery("SELECT COUNT(*) FROM $table", null).use { c -> c.moveToFirst(); c.getLong(0) }

    // ---- profiles ----

    private fun profileValues(record: ProfileRecord) = ContentValues().apply {
        put("id", record.id)
        put("name", record.name)
        put("name_key", profileNameKey(record.name))
        put("avatar_id", record.avatarId)
        put("created_at", record.createdAt)
        put("is_original", if (record.original) 1 else 0)
        put("share_activity", if (record.shareActivity) 1 else 0)
        put("pin_verifier", record.pinVerifier)
        put("recovery_verifier", record.recoveryVerifier)
        put("failed_attempts", record.failedAttempts)
        put("retry_after", record.retryAfter)
    }

    private fun readProfiles(): List<ProfileRecord> = readableDatabase.rawQuery(
        """
        SELECT id, name, avatar_id, created_at, is_original, share_activity,
               pin_verifier, recovery_verifier, failed_attempts, retry_after
        FROM profiles
        ORDER BY is_original DESC, created_at, rowid
        """.trimIndent(),
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    ProfileRecord(
                        id = c.getString(0),
                        name = c.getString(1),
                        avatarId = c.getString(2),
                        createdAt = c.getLong(3),
                        original = c.getInt(4) == 1,
                        shareActivity = c.getInt(5) == 1,
                        pinVerifier = c.getString(6),
                        recoveryVerifier = c.getString(7),
                        failedAttempts = c.getInt(8),
                        retryAfter = c.getLong(9),
                    ),
                )
            }
        }
    }

    private fun writeProfile(record: ProfileRecord) {
        val db = writableDatabase
        val values = profileValues(record)
        if (db.update("profiles", values, "id = ?", arrayOf(record.id)) == 0) {
            db.insertOrThrow("profiles", null, values)
        }
    }

    private fun removeProfile(id: String) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            PERSONAL_TABLES.forEach { db.delete(it.name, "profile_id = ?", arrayOf(id)) }
            db.delete("profiles", "id = ?", arrayOf(id))
            db.delete("profile_meta", "key = ? AND value = ?", arrayOf(KEY_LAST_PROFILE, id))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    private fun readLastSelectedId(): String? = readableDatabase.rawQuery(
        "SELECT value FROM profile_meta WHERE key = ?",
        arrayOf(KEY_LAST_PROFILE),
    ).use { c -> if (c.moveToFirst()) c.getString(0) else null }

    private fun writeLastSelectedId(id: String) {
        val values = ContentValues().apply {
            put("key", KEY_LAST_PROFILE)
            put("value", id)
        }
        writableDatabase.insertWithOnConflict("profile_meta", null, values, SQLiteDatabase.CONFLICT_REPLACE)
    }

    /**
     * The profile behind the unscoped [LocalDataStore] calls (widgets, sync): the unlocked
     * viewer, or before anyone is bound, a sole unlocked profile. Otherwise nothing.
     */
    private fun current(): LocalDataStore {
        val id = if (activeBound) activeId else readProfiles().singleOrNull()?.takeIf { it.pinVerifier == null }?.id
        return ProfileLibrary(id)
    }

    override fun getAllBookmarks() = current().getAllBookmarks()
    override fun upsertBookmark(entry: BookmarkEntry) = current().upsertBookmark(entry)
    override fun insertMissingBookmarks(entries: List<BookmarkEntry>) = current().insertMissingBookmarks(entries)
    override fun deleteBookmark(ott: Ott, titleId: String) = current().deleteBookmark(ott, titleId)
    override fun getAllWatchHistory() = current().getAllWatchHistory()
    override fun getWatchHistoryPage(limit: Int, offset: Int) = current().getWatchHistoryPage(limit, offset)
    override fun getWatchHistoryEntry(ott: Ott, titleId: String) = current().getWatchHistoryEntry(ott, titleId)
    override fun upsertWatchHistory(entry: WatchHistoryEntry) = current().upsertWatchHistory(entry)
    override fun updateWatchHistoryNextEpisode(
        ott: Ott,
        titleId: String,
        expectedLastContentId: String,
        next: NextEpisodeRef?,
        seriesFinished: Boolean,
    ) = current().updateWatchHistoryNextEpisode(ott, titleId, expectedLastContentId, next, seriesFinished)
    override fun dismissWatchHistory(ott: Ott, titleId: String, dismissedAt: Long) =
        current().dismissWatchHistory(ott, titleId, dismissedAt)
    override fun deleteWatchHistory(ott: Ott, titleId: String) = current().deleteWatchHistory(ott, titleId)
    override fun clearWatchHistory() = current().clearWatchHistory()
    override fun upsertEpisodeProgress(entry: EpisodeProgressEntry) = current().upsertEpisodeProgress(entry)
    override fun getEpisodeProgress(ott: Ott, episodeId: String) = current().getEpisodeProgress(ott, episodeId)
    override fun getEpisodeProgressMap(ott: Ott, titleId: String) = current().getEpisodeProgressMap(ott, titleId)
    override fun getRecentSearches(limit: Int) = current().getRecentSearches(limit)
    override fun addSearchQuery(query: String) = current().addSearchQuery(query)
    override fun deleteSearchQuery(query: String) = current().deleteSearchQuery(query)
    override fun clearSearchHistory() = current().clearSearchHistory()

    /** Every statement is filtered by owner; a null owner reads nothing and writes nothing. */
    private inner class ProfileLibrary(private val profileId: String?) : LocalDataStore {
        private val owner: String get() = profileId.orEmpty()

        override fun getAllBookmarks(): List<BookmarkEntry> = readableDatabase.rawQuery(
            "SELECT ott, title_id, title, is_series, poster, backdrop, year, rating, added_at FROM bookmarks WHERE profile_id = ? ORDER BY added_at DESC",
            arrayOf(owner),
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
            put("profile_id", owner)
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
            if (profileId == null) return
            writableDatabase.insertWithOnConflict("bookmarks", null, bookmarkValues(entry), SQLiteDatabase.CONFLICT_REPLACE)
        }

        override fun insertMissingBookmarks(entries: List<BookmarkEntry>): Int {
            if (profileId == null) return 0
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
            writableDatabase.delete("bookmarks", TITLE_WHERE, arrayOf(owner, ott.code, titleId))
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
            dismissedAt = c.getLong(21),
        )

        override fun getAllWatchHistory(): List<WatchHistoryEntry> = queryHistory("", emptyArray())

        override fun getWatchHistoryPage(limit: Int, offset: Int): List<WatchHistoryEntry> =
            queryHistory("", emptyArray(), "LIMIT ${limit.coerceAtLeast(0)} OFFSET ${offset.coerceAtLeast(0)}")

        override fun getWatchHistoryEntry(ott: Ott, titleId: String): WatchHistoryEntry? =
            queryHistory("AND ott = ? AND title_id = ?", arrayOf(ott.code, titleId), "LIMIT 1").firstOrNull()

        private fun queryHistory(
            filter: String,
            args: Array<String>,
            limit: String = "",
        ): List<WatchHistoryEntry> = readableDatabase.rawQuery(
            """
            SELECT ott, title_id, title, is_series, poster, backdrop,
                   last_content_id, last_season_id, last_season_num, last_episode_num, last_episode_title,
                   position_ms, duration_ms, updated_at,
                   next_content_id, next_season_id, next_season_num, next_episode_num, next_episode_title,
                   next_still_url, series_finished, dismissed_at
            FROM watch_history
            WHERE profile_id = ? $filter
            ORDER BY updated_at DESC, rowid DESC
            $limit
            """.trimIndent(),
            arrayOf(owner, *args),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(readWatchHistoryEntry(c))
                }
            }
        }

        override fun upsertWatchHistory(entry: WatchHistoryEntry) {
            if (profileId == null) return
            val cv = ContentValues().apply {
                put("profile_id", owner)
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
                put("dismissed_at", entry.dismissedAt)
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
                "$TITLE_WHERE AND last_content_id = ?",
                arrayOf(owner, ott.code, titleId, expectedLastContentId),
            )
        }

        override fun dismissWatchHistory(ott: Ott, titleId: String, dismissedAt: Long) {
            val cv = ContentValues().apply { put("dismissed_at", dismissedAt) }
            writableDatabase.update("watch_history", cv, TITLE_WHERE, arrayOf(owner, ott.code, titleId))
        }

        override fun deleteWatchHistory(ott: Ott, titleId: String) {
            deleteHistoryRows(TITLE_WHERE, arrayOf(owner, ott.code, titleId))
        }

        override fun clearWatchHistory() {
            deleteHistoryRows("profile_id = ?", arrayOf(owner))
        }

        private fun deleteHistoryRows(where: String, args: Array<String>) {
            val db = writableDatabase
            db.beginTransaction()
            try {
                db.delete("watch_history", where, args)
                db.delete("episode_progress", where, args)
                db.setTransactionSuccessful()
            } finally {
                db.endTransaction()
            }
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
            if (profileId == null) return
            val cv = ContentValues().apply {
                put("profile_id", owner)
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
                WHERE profile_id = ? AND ott = ? AND episode_id = ?
                LIMIT 1
                """.trimIndent(),
                arrayOf(owner, ott.code, episodeId),
            ).use { c ->
                if (c.moveToFirst()) readEpisodeProgressEntry(c) else null
            }

        override fun getEpisodeProgressMap(ott: Ott, titleId: String): Map<String, EpisodeProgressEntry> =
            readableDatabase.rawQuery(
                """
                SELECT ott, title_id, episode_id, season_id, season_num, episode_num, episode_title,
                       still_url, position_ms, duration_ms, updated_at
                FROM episode_progress
                WHERE $TITLE_WHERE
                """.trimIndent(),
                arrayOf(owner, ott.code, titleId),
            ).use { c ->
                buildMap {
                    while (c.moveToNext()) {
                        val entry = readEpisodeProgressEntry(c)
                        put(entry.episodeId, entry)
                    }
                }
            }

        override fun getRecentSearches(limit: Int): List<String> = readableDatabase.rawQuery(
            "SELECT query FROM search_history WHERE profile_id = ? ORDER BY updated_at DESC LIMIT ?",
            arrayOf(owner, limit.toString()),
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    add(c.getString(0))
                }
            }
        }

        override fun addSearchQuery(query: String) {
            val clean = query.trim()
            if (profileId == null || clean.length < 2) return
            val cv = ContentValues().apply {
                put("profile_id", owner)
                put("query", clean)
                put("updated_at", System.currentTimeMillis())
            }
            writableDatabase.insertWithOnConflict("search_history", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }

        override fun deleteSearchQuery(query: String) {
            writableDatabase.delete("search_history", "profile_id = ? AND query = ?", arrayOf(owner, query))
        }

        override fun clearSearchHistory() {
            writableDatabase.delete("search_history", "profile_id = ?", arrayOf(owner))
        }
    }

    private class PersonalTable(
        val name: String,
        val columns: String,
        val key: String,
        val indexes: List<String>,
        val betaIndex: String? = null,
    )

    companion object {
        private const val DB_NAME = "mirror_local.db"
        // v4 was an unreleased beta that added canonical_key columns; profiles start above it.
        private const val DB_VERSION = 5
        private const val KEY_LAST_PROFILE = "last_profile_id"
        private const val TITLE_WHERE = "profile_id = ? AND ott = ? AND title_id = ?"

        private val PERSONAL_TABLES = listOf(
            PersonalTable(
                name = "bookmarks",
                columns = "ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL, " +
                    "is_series INTEGER NOT NULL, poster TEXT NOT NULL, backdrop TEXT NOT NULL, " +
                    "year TEXT NOT NULL, rating TEXT NOT NULL, added_at INTEGER NOT NULL",
                key = "ott, title_id",
                indexes = listOf("CREATE INDEX idx_bookmarks_added ON bookmarks(profile_id, added_at DESC)"),
                betaIndex = "CREATE INDEX idx_bookmarks_canonical ON bookmarks(canonical_key)",
            ),
            PersonalTable(
                name = "watch_history",
                columns = "ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL, " +
                    "is_series INTEGER NOT NULL, poster TEXT NOT NULL, backdrop TEXT NOT NULL, " +
                    "last_content_id TEXT NOT NULL, last_season_id TEXT NOT NULL, " +
                    "last_season_num INTEGER NOT NULL, last_episode_num INTEGER NOT NULL, " +
                    "last_episode_title TEXT NOT NULL, position_ms INTEGER NOT NULL, " +
                    "duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL, " +
                    "next_content_id TEXT NOT NULL DEFAULT '', next_season_id TEXT NOT NULL DEFAULT '', " +
                    "next_season_num INTEGER NOT NULL DEFAULT 0, next_episode_num INTEGER NOT NULL DEFAULT 0, " +
                    "next_episode_title TEXT NOT NULL DEFAULT '', next_still_url TEXT NOT NULL DEFAULT '', " +
                    "series_finished INTEGER NOT NULL DEFAULT 0, dismissed_at INTEGER NOT NULL DEFAULT 0",
                key = "ott, title_id",
                indexes = listOf("CREATE INDEX idx_history_updated ON watch_history(profile_id, updated_at DESC)"),
                betaIndex = "CREATE INDEX idx_history_canonical ON watch_history(canonical_key)",
            ),
            PersonalTable(
                name = "episode_progress",
                columns = "ott TEXT NOT NULL, title_id TEXT NOT NULL, episode_id TEXT NOT NULL, " +
                    "season_id TEXT NOT NULL, season_num INTEGER NOT NULL, episode_num INTEGER NOT NULL, " +
                    "episode_title TEXT NOT NULL, still_url TEXT NOT NULL, position_ms INTEGER NOT NULL, " +
                    "duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL",
                key = "ott, episode_id",
                indexes = listOf(
                    "CREATE INDEX idx_ep_progress_title ON episode_progress(profile_id, ott, title_id)",
                ),
                betaIndex = "CREATE INDEX idx_ep_progress_canonical " +
                    "ON episode_progress(canonical_key, season_num, episode_num)",
            ),
            PersonalTable(
                name = "search_history",
                columns = "query TEXT NOT NULL, updated_at INTEGER NOT NULL",
                key = "query",
                indexes = listOf("CREATE INDEX idx_search_updated ON search_history(profile_id, updated_at DESC)"),
            ),
        )
    }
}
