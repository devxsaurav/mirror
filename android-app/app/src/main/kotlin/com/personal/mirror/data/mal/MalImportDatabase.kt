package com.personal.mirror.data.mal

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.personal.mirror.MirrorApp
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.ProfileSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import kotlin.math.ceil

interface MalImportStore {
    fun getAllImported(): List<MalImportedEntry>
    fun upsertImported(entries: List<MalImportedEntry>)
    fun deleteImported(anilistId: String)
    fun clearImported()
}

/**
 * Standalone SQLite database (`mirror_mal_import.db`) dedicated to imported MyAnimeList
 * Watching / Completed reference entries. Isolated from `mirror_local.db` so imported MAL
 * status & episode counts never touch Mirror's Watch History or episode resume timestamps.
 */
class MalImportDatabase(context: Context, name: String = DB_NAME) :
    SQLiteOpenHelper(context, name, null, DB_VERSION),
    MalImportStore {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE mal_imported_anime (
                anilist_id TEXT PRIMARY KEY,
                mal_id INTEGER NOT NULL,
                title TEXT NOT NULL,
                poster TEXT NOT NULL,
                backdrop TEXT NOT NULL,
                year TEXT NOT NULL,
                rating TEXT NOT NULL,
                status TEXT NOT NULL,
                watched_episodes INTEGER NOT NULL,
                total_episodes INTEGER NOT NULL,
                mal_score INTEGER NOT NULL,
                imported_at INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        db.execSQL("CREATE INDEX idx_mal_imported_order ON mal_imported_anime(status, imported_at DESC)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    override fun getAllImported(): List<MalImportedEntry> = readableDatabase.rawQuery(
        """
        SELECT anilist_id, mal_id, title, poster, backdrop, year, rating,
               status, watched_episodes, total_episodes, mal_score, imported_at
        FROM mal_imported_anime
        ORDER BY CASE status WHEN 'watching' THEN 0 ELSE 1 END, imported_at DESC
        """.trimIndent(),
        null,
    ).use { c ->
        buildList {
            while (c.moveToNext()) {
                add(
                    MalImportedEntry(
                        anilistId = c.getString(0),
                        malId = c.getInt(1),
                        title = c.getString(2),
                        poster = c.getString(3),
                        backdrop = c.getString(4),
                        year = c.getString(5),
                        rating = c.getString(6),
                        status = MalWatchStatus.fromStorageCode(c.getString(7)),
                        watchedEpisodes = c.getInt(8),
                        totalEpisodes = c.getInt(9),
                        malScore = c.getInt(10),
                        importedAt = c.getLong(11),
                    ),
                )
            }
        }
    }

    override fun upsertImported(entries: List<MalImportedEntry>) {
        if (entries.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (entry in entries) {
                val cv = ContentValues().apply {
                    put("anilist_id", entry.anilistId)
                    put("mal_id", entry.malId)
                    put("title", entry.title)
                    put("poster", entry.poster)
                    put("backdrop", entry.backdrop)
                    put("year", entry.year)
                    put("rating", entry.rating)
                    put("status", entry.status.code)
                    put("watched_episodes", entry.watchedEpisodes.coerceAtLeast(0))
                    put("total_episodes", entry.totalEpisodes.coerceAtLeast(0))
                    put("mal_score", entry.malScore.coerceIn(0, 10))
                    put("imported_at", entry.importedAt)
                }
                db.insertWithOnConflict("mal_imported_anime", null, cv, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    override fun deleteImported(anilistId: String) {
        writableDatabase.delete("mal_imported_anime", "anilist_id = ?", arrayOf(anilistId))
    }

    override fun clearImported() {
        writableDatabase.delete("mal_imported_anime", null, null)
    }

    companion object {
        internal const val DB_NAME = "mirror_mal_import.db"
        internal const val PROFILE_DB_PREFIX = "mirror_mal_import_"
        private const val DB_VERSION = 1
    }
}

class MalImportRepository internal constructor(
    private val store: MalImportStore,
    private val dbDispatcher: CoroutineDispatcher,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    constructor(context: Context, databaseName: String = MalImportDatabase.DB_NAME) : this(
        store = MalImportDatabase(context.applicationContext, databaseName),
        dbDispatcher = Dispatchers.IO.limitedParallelism(1),
    )

    private val writeScope = CoroutineScope(SupervisorJob() + dbDispatcher)

    private val _entries = MutableStateFlow<List<MalImportedEntry>>(emptyList())
    val entries: StateFlow<List<MalImportedEntry>> = _entries.asStateFlow()

    init {
        writeScope.launch {
            _entries.value = store.getAllImported()
        }
    }

    suspend fun currentEntries(): List<MalImportedEntry> = withContext(dbDispatcher) {
        val loaded = store.getAllImported()
        _entries.value = loaded
        loaded
    }

    suspend fun upsertAll(entries: List<MalImportedEntry>) = withContext(dbDispatcher) {
        if (entries.isEmpty()) return@withContext
        store.upsertImported(entries)
        _entries.value = store.getAllImported()
    }

    suspend fun remove(anilistId: String) = withContext(dbDispatcher) {
        store.deleteImported(anilistId)
        _entries.value = store.getAllImported()
    }

    suspend fun clearAll() = withContext(dbDispatcher) {
        store.clearImported()
        _entries.value = emptyList()
    }
}

/**
 * Narrow bookmark-only gateway used by [MalImportController], guaranteeing by construction
 * that MAL imports can only append deduplicated bookmarks and can never read or modify
 * Mirror's local Watch History or episode playback timestamps.
 */
interface MalBookmarkGateway {
    fun currentBookmarks(): List<BookmarkEntry>
    suspend fun addBookmarksIfMissing(entries: List<BookmarkEntry>): Int
}

class LocalRepositoryBookmarkGateway(
    private val localRepository: LocalRepository,
    private val owner: ProfileSession = localRepository.captureOwner(),
) : MalBookmarkGateway {
    override fun currentBookmarks(): List<BookmarkEntry> = localRepository.bookmarks.value
    override suspend fun addBookmarksIfMissing(entries: List<BookmarkEntry>): Int =
        localRepository.addBookmarksIfMissing(entries, owner)
}

/**
 * Coordinates the keyless MyAnimeList import lifecycle:
 * local bounded parse -> batched AniList `idMal_in` lookup -> preview & confirm ->
 * deduplicated bookmarks + local imported list write (never touching Watch History),
 * plus targeted retry of failed lookups.
 */
class MalImportController(
    private val mapper: MalAniListMapper,
    private val bookmarkGateway: MalBookmarkGateway,
    val importRepository: MalImportRepository,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    private val _uiState = MutableStateFlow<MalImportUiState>(MalImportUiState.Intro())
    val uiState: StateFlow<MalImportUiState> = _uiState.asStateFlow()

    private var activeJob: Job? = null
    private var lastParseResult: MalParseResult? = null
    private var lastMappingResult: MalMappingResult? = null
    private var lastOptions: MalImportOptions = MalImportOptions()

    fun reset() {
        activeJob?.cancel()
        activeJob = null
        lastParseResult = null
        lastMappingResult = null
        lastOptions = MalImportOptions()
        _uiState.value = MalImportUiState.Intro()
    }

    fun cancelActiveOperation() {
        activeJob?.cancel()
        activeJob = null
        val prevParse = lastParseResult
        val prevMap = lastMappingResult
        if (prevParse != null && prevMap != null) {
            val plan = MalImportPlanner.buildPlan(
                parseResult = prevParse,
                mappingResult = prevMap,
                existingBookmarks = bookmarkGateway.currentBookmarks(),
                existingImported = importRepository.entries.value,
                nowMs = clockMs(),
            )
            _uiState.value = MalImportUiState.Preview(plan = plan, options = lastOptions)
        } else {
            _uiState.value = MalImportUiState.Intro()
        }
    }

    fun startImportFromStream(openStream: () -> InputStream?) {
        activeJob?.cancel()
        lastParseResult = null
        lastMappingResult = null
        lastOptions = MalImportOptions()

        activeJob = scope.launch {
            _uiState.value = MalImportUiState.Parsing("Reading export locally…")
            val parseResult = try {
                val stream = openStream()
                    ?: throw MalExportException.InvalidFormat("Could not open the selected file.")
                stream.use { MalExportParser.parse(it) }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: MalExportException) {
                _uiState.value = MalImportUiState.Intro(errorMessage = e.message ?: "Could not read export file.")
                return@launch
            } catch (_: Throwable) {
                _uiState.value = MalImportUiState.Intro(
                    errorMessage = "Could not read the selected file. Make sure it is a MyAnimeList .xml or .xml.gz export.",
                )
                return@launch
            }

            val importable = MalImportPlanner.importableEntries(parseResult.entries)
            if (importable.isEmpty()) {
                _uiState.value = MalImportUiState.Intro(
                    errorMessage = "No Plan to Watch, Watching, or Completed anime were found in this export.",
                )
                return@launch
            }

            val totalBatches = ceil(importable.size.toDouble() / MalAniListMapper.DEFAULT_BATCH_SIZE).toInt().coerceAtLeast(1)
            _uiState.value = MalImportUiState.Mapping(
                progress = MalMappingProgress(
                    processedCount = 0,
                    totalCount = importable.size,
                    currentBatch = 1,
                    totalBatches = totalBatches,
                ),
                isRetrying = false,
            )

            val mappingResult = try {
                mapper.mapEntries(importable) { progress ->
                    _uiState.value = MalImportUiState.Mapping(progress = progress, isRetrying = false)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.value = MalImportUiState.Intro(
                    errorMessage = "Could not reach AniList to match anime IDs. Check your connection and try again.",
                )
                return@launch
            }

            lastParseResult = parseResult
            lastMappingResult = mappingResult
            val currentImported = importRepository.currentEntries()
            val plan = MalImportPlanner.buildPlan(
                parseResult = parseResult,
                mappingResult = mappingResult,
                existingBookmarks = bookmarkGateway.currentBookmarks(),
                existingImported = currentImported,
                nowMs = clockMs(),
            )
            lastOptions = MalImportOptions(
                includePlanToWatch = plan.totalPlanToWatchMatched > 0,
                includeWatching = plan.totalWatchingMatched > 0,
                includeCompleted = plan.totalCompletedMatched > 0,
            )
            _uiState.value = MalImportUiState.Preview(plan = plan, options = lastOptions)
        }
    }

    fun updateOptions(transform: (MalImportOptions) -> MalImportOptions) {
        val current = _uiState.value as? MalImportUiState.Preview ?: return
        val updated = transform(current.options)
        lastOptions = updated
        _uiState.value = current.copy(options = updated, errorMessage = null)
    }

    fun retryFailedLookups() {
        val parseResult = lastParseResult ?: return
        val prevMapping = lastMappingResult ?: return
        val failedEntries = prevMapping.skipped
            .filter { it.reason.retryable }
            .map { it.entry }
        if (failedEntries.isEmpty()) return

        activeJob?.cancel()
        activeJob = scope.launch {
            val totalBatches = ceil(failedEntries.size.toDouble() / MalAniListMapper.DEFAULT_BATCH_SIZE).toInt().coerceAtLeast(1)
            _uiState.value = MalImportUiState.Mapping(
                progress = MalMappingProgress(
                    processedCount = 0,
                    totalCount = failedEntries.size,
                    currentBatch = 1,
                    totalBatches = totalBatches,
                ),
                isRetrying = true,
            )

            val retried = try {
                mapper.mapEntries(failedEntries) { progress ->
                    _uiState.value = MalImportUiState.Mapping(progress = progress, isRetrying = true)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                MalMappingResult(
                    matchedByMalId = emptyMap(),
                    skipped = failedEntries.map { MalSkippedItem(it, MalSkipReason.LOOKUP_FAILED) },
                )
            }

            val merged = MalImportPlanner.mergeRetryMapping(
                previous = prevMapping,
                retried = retried,
                retriedMalIds = failedEntries.map { it.malId }.toHashSet(),
            )
            lastMappingResult = merged

            val currentImported = importRepository.currentEntries()
            val updatedPlan = MalImportPlanner.buildPlan(
                parseResult = parseResult,
                mappingResult = merged,
                existingBookmarks = bookmarkGateway.currentBookmarks(),
                existingImported = currentImported,
                nowMs = clockMs(),
            )
            val refreshedOptions = MalImportOptions(
                includePlanToWatch = lastOptions.includePlanToWatch || updatedPlan.newBookmarks.isNotEmpty(),
                includeWatching = lastOptions.includeWatching ||
                    updatedPlan.newWatchingEntries.isNotEmpty() ||
                    updatedPlan.updatedWatchingEntries.isNotEmpty(),
                includeCompleted = lastOptions.includeCompleted ||
                    updatedPlan.newCompletedEntries.isNotEmpty() ||
                    updatedPlan.updatedCompletedEntries.isNotEmpty(),
            )
            lastOptions = refreshedOptions
            _uiState.value = MalImportUiState.Preview(plan = updatedPlan, options = refreshedOptions)
        }
    }

    fun confirmImport() {
        val current = _uiState.value as? MalImportUiState.Preview ?: return
        if (current.isApplying) return

        val options = current.options
        val plan = current.plan
        if (plan.actionableCount(options) == 0) {
            _uiState.value = current.copy(errorMessage = "Select at least one category with new or updated titles to import.")
            return
        }

        _uiState.value = current.copy(isApplying = true, errorMessage = null)
        activeJob = scope.launch {
            try {
                val bookmarksAdded = if (options.includePlanToWatch) {
                    bookmarkGateway.addBookmarksIfMissing(plan.newBookmarks)
                } else {
                    0
                }
                val alreadyBookmarked = if (options.includePlanToWatch) {
                    plan.alreadyBookmarkedCount + (plan.newBookmarks.size - bookmarksAdded).coerceAtLeast(0)
                } else {
                    0
                }

                val importedToWrite = buildList {
                    if (options.includeWatching) {
                        addAll(plan.newWatchingEntries)
                        addAll(plan.updatedWatchingEntries)
                    }
                    if (options.includeCompleted) {
                        addAll(plan.newCompletedEntries)
                        addAll(plan.updatedCompletedEntries)
                    }
                }
                if (importedToWrite.isNotEmpty()) {
                    importRepository.upsertAll(importedToWrite)
                }

                val importedAdded = (if (options.includeWatching) plan.newWatchingEntries.size else 0) +
                    (if (options.includeCompleted) plan.newCompletedEntries.size else 0)
                val importedUpdated = (if (options.includeWatching) plan.updatedWatchingEntries.size else 0) +
                    (if (options.includeCompleted) plan.updatedCompletedEntries.size else 0)
                val importedUnchanged = (if (options.includeWatching) plan.unchangedWatchingCount else 0) +
                    (if (options.includeCompleted) plan.unchangedCompletedCount else 0)

                _uiState.value = MalImportUiState.Completed(
                    summary = MalImportExecutionSummary(
                        bookmarksAdded = bookmarksAdded,
                        alreadyBookmarked = alreadyBookmarked,
                        importedAdded = importedAdded,
                        importedUpdated = importedUpdated,
                        importedUnchanged = importedUnchanged,
                        skipped = plan.skipped,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                _uiState.value = current.copy(
                    isApplying = false,
                    errorMessage = "Could not save imported titles locally. Please try again.",
                )
            }
        }
    }
}

/**
 * One import controller per profile session, each on that profile's own database, so a preview or a
 * late save can never surface in someone else's library.
 */
object MalImportRuntime {
    private var current: Pair<ProfileSession, MalImportController>? = null

    @Synchronized
    fun controller(app: MirrorApp, viewer: ProfileSession): MalImportController {
        current?.let { (session, controller) ->
            if (session === viewer) return controller
            controller.reset()
        }
        return MalImportController(
            mapper = MalAniListMapper(baseHttpClient = app.httpClient),
            bookmarkGateway = LocalRepositoryBookmarkGateway(app.local, viewer),
            importRepository = MalImportRepository(app.applicationContext, databaseName(app, viewer.profileId)),
        ).also { current = viewer to it }
    }

    private fun databaseName(app: MirrorApp, profileId: String): String =
        if (app.prefs.ownsLegacyProfileData(profileId)) {
            MalImportDatabase.DB_NAME
        } else {
            "${MalImportDatabase.PROFILE_DB_PREFIX}$profileId.db"
        }

    /** Removes the imports of profiles that no longer exist. */
    fun pruneDeleted(app: MirrorApp, profileIds: Set<String>) {
        app.databaseList()
            .filter { it.startsWith(MalImportDatabase.PROFILE_DB_PREFIX) && it.endsWith(".db") }
            .filter { it.removePrefix(MalImportDatabase.PROFILE_DB_PREFIX).removeSuffix(".db") !in profileIds }
            .forEach(app::deleteDatabase)
        if (profileIds.none(app.prefs::ownsLegacyProfileData)) app.deleteDatabase(MalImportDatabase.DB_NAME)
    }
}
