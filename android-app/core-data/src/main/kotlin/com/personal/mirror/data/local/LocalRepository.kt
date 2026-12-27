package com.personal.mirror.data.local

import android.os.SystemClock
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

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

/**
 * The profile-scoped library. Reads and writes take an [ProfileSession] owner that defaults to
 * whoever is active at call time; work that finishes later must pass the owner it captured with
 * [captureOwner].
 */
class LocalRepository private constructor(
    private val store: ProfileStore,
    private val dbDispatcher: CoroutineDispatcher,
    private val hashDispatcher: CoroutineDispatcher,
    private val now: () -> Long,
    private val elapsed: () -> Long,
    private val bindPrefs: Boolean,
) {
    internal constructor(db: LocalDataStore, dbDispatcher: CoroutineDispatcher) :
        this(SingleProfileStore(db), dbDispatcher, dbDispatcher, System::currentTimeMillis, { 0L }, false)

    internal constructor(
        db: MirrorDatabase,
        dbDispatcher: CoroutineDispatcher,
        now: () -> Long = System::currentTimeMillis,
        elapsed: () -> Long = { 0L },
    ) : this(db.profileStore, dbDispatcher, dbDispatcher, now, elapsed, true)

    @OptIn(ExperimentalCoroutinesApi::class)
    constructor(db: MirrorDatabase) : this(
        store = db.profileStore,
        dbDispatcher = Dispatchers.IO.limitedParallelism(1),
        hashDispatcher = Dispatchers.Default,
        now = System::currentTimeMillis,
        elapsed = SystemClock::elapsedRealtime,
        bindPrefs = true,
    )

    /**
     * Application-lived, FIFO-serialized writer scope so progress saves triggered during
     * Activity teardown (onPause/onStop/onDestroy) are never cancelled and never race out of order.
     */
    private val writeScope = CoroutineScope(SupervisorJob() + dbDispatcher)

    /** Guards the session and the personal flows so they can never disagree. */
    private val stateLock = Any()
    private val pinMutex = Mutex()
    private var generation = 0L
    private var backgroundedAt: Long? = null

    @Volatile
    private var started = false

    @Volatile
    private var startupSession: ProfileSession? = null

    private val _isReady = MutableStateFlow(false)
    val isReady: StateFlow<Boolean> = _isReady.asStateFlow()

    private val _profiles = MutableStateFlow<List<Profile>>(emptyList())
    val profiles: StateFlow<List<Profile>> = _profiles.asStateFlow()

    private val _lastSelectedProfileId = MutableStateFlow<String?>(null)
    val lastSelectedProfileId: StateFlow<String?> = _lastSelectedProfileId.asStateFlow()

    private val _session = MutableStateFlow<ProfileSession?>(null)
    val session: StateFlow<ProfileSession?> = _session.asStateFlow()

    private val _bookmarks = MutableStateFlow<List<BookmarkEntry>>(emptyList())
    val bookmarks: StateFlow<List<BookmarkEntry>> = _bookmarks.asStateFlow()

    private val _watchHistory = MutableStateFlow<List<WatchHistoryEntry>>(emptyList())
    val watchHistory: StateFlow<List<WatchHistoryEntry>> = _watchHistory.asStateFlow()

    private val _recentSearches = MutableStateFlow<List<String>>(emptyList())
    val recentSearches: StateFlow<List<String>> = _recentSearches.asStateFlow()

    init {
        // Hydrate off the main thread so Application.onCreate() has zero blocking SQLite I/O.
        writeScope.launch {
            val records = refreshProfiles()
            _lastSelectedProfileId.value = store.lastSelectedId()
            val sole = records.singleOrNull()?.takeIf { it.pinVerifier == null }
            val ticket = synchronized(stateLock) { generation }
            startupSession = sole?.let { open(it, ticket) }
            if (sole == null) synchronized(stateLock) { if (ticket == generation) bind(null) }
            started = true
            _isReady.value = true
        }
    }

    // ---- sessions ----

    /** The owner to hold on to for work that finishes later. */
    fun captureOwner(): ProfileSession =
        _session.value ?: if (started) ProfileSession.NONE else ProfileSession.PENDING

    /** False once the viewer switched or locked; use it to drop stale results. */
    fun isCurrent(owner: ProfileSession): Boolean {
        val resolved = resolve(owner) ?: return false
        return _session.value === resolved
    }

    /** Leaves the current profile. Personal flows are empty by the time this returns. */
    fun lock() {
        synchronized(stateLock) {
            generation++
            clearPersonal()
            bind(null)
        }
    }

    suspend fun activate(profileId: String, pin: String? = null): ProfileResult<ProfileSession> {
        val ticket = synchronized(stateLock) { ++generation }
        return authorized(profileId, pin) { record ->
            val opened = open(record, ticket)
            if (opened == null) ProfileResult.Superseded else ProfileResult.Success(opened)
        }
    }

    fun onBackgrounded(playbackActive: Boolean = false) {
        backgroundedAt = if (playbackActive) null else elapsed()
    }

    fun onForegrounded() {
        val since = backgroundedAt ?: return
        backgroundedAt = null
        if (elapsed() - since < RELOCK_AFTER_MS) return
        val active = _session.value?.profileId
        if (_profiles.value.any { it.id == active && it.isLocked }) lock()
    }

    private fun open(record: ProfileRecord, ticket: Long): ProfileSession? {
        synchronized(stateLock) {
            if (ticket != generation) return null
            clearPersonal()
        }
        val library = store.library(record.id)
        // Bind preferences and direct reads only once this viewer is known to have won the race.
        val bookmarks = library.getAllBookmarks()
        val pageSize = 60
        val history = library.getWatchHistoryPage(pageSize, 0)
        val searches = library.getRecentSearches()
        store.setLastSelectedId(record.id)
        synchronized(stateLock) {
            if (ticket != generation) return null
            bind(record)
            _bookmarks.value = bookmarks
            _watchHistory.value = history
            _recentSearches.value = searches
            _lastSelectedProfileId.value = record.id
            val owner = ProfileSession(record.id, ticket)
            _session.value = owner
            // Let Home render the recent page first. Older rows also feed offline resume,
            // detail and provider filters, so finish hydrating them on the serial DB queue.
            if (history.size == pageSize) writeScope.launch {
                // A removal or clear reloads the complete list. Never put those rows back.
                if (!isCurrent(owner)) return@launch
                val rows = if (_watchHistory.value === history) ArrayList(history) else ArrayList()
                while (isCurrent(owner)) {
                    val page = library.getWatchHistoryPage(pageSize, rows.size)
                    rows.addAll(page)
                    if (page.size < pageSize) break
                }
                synchronized(stateLock) {
                    if (!isCurrent(owner)) return@launch
                    // An optimistic save may already be in the flow. Keep its newer value.
                    val current = _watchHistory.value
                    _watchHistory.value = if (current === history) rows else
                        (current + rows).distinctBy { it.ott to it.titleId }
                }
            }
            return owner
        }
    }

    private fun clearPersonal() {
        _session.value = null
        _bookmarks.value = emptyList()
        _watchHistory.value = emptyList()
        _recentSearches.value = emptyList()
    }

    private fun bind(record: ProfileRecord?) {
        store.bindActive(record?.id)
        if (bindPrefs) ProfileScope.bind(record?.id, record?.original == true)
    }

    private fun resolve(owner: ProfileSession): ProfileSession? = when (owner) {
        ProfileSession.PENDING -> startupSession
        ProfileSession.NONE -> null
        else -> owner
    }

    private fun isViewing(profileId: String) = _session.value?.profileId == profileId

    /** Publishes rows only if their owner is still the visible viewer. */
    private fun publish(profileId: String, block: () -> Unit) {
        synchronized(stateLock) { if (isViewing(profileId)) block() }
    }

    // ---- profile management ----

    suspend fun createProfile(
        name: String,
        avatarId: String,
        pin: String? = null,
        withRecoveryCode: Boolean = false,
    ): ProfileResult<ProfileWithRecovery> {
        if (pin != null && !PinHasher.isValidPin(pin)) return ProfileResult.InvalidPin
        if (!ProfileAvatars.isValid(avatarId)) return ProfileResult.InvalidAvatar
        val clean = cleanProfileName(name)
        if (clean.isEmpty()) return ProfileResult.InvalidName
        val code = if (pin != null && withRecoveryCode) PinHasher.newRecoveryCode() else null
        val verifiers = withContext(hashDispatcher) {
            pin?.let(PinHasher::hash) to code?.let { PinHasher.hash(PinHasher.normalizeRecoveryCode(it)) }
        }
        return withContext(dbDispatcher) {
            if (nameTaken(clean, exceptId = null)) return@withContext ProfileResult.DuplicateName
            val record = ProfileRecord(
                id = UUID.randomUUID().toString(),
                name = clean,
                avatarId = avatarId,
                createdAt = now(),
                pinVerifier = verifiers.first,
                recoveryVerifier = verifiers.second,
            )
            store.saveProfile(record)
            refreshProfiles()
            ProfileResult.Success(ProfileWithRecovery(record.toProfile(), code))
        }
    }

    suspend fun updateProfile(
        profileId: String,
        name: String? = null,
        avatarId: String? = null,
        shareActivity: Boolean? = null,
        pin: String? = null,
    ): ProfileResult<Profile> = authorized(profileId, pin) { record ->
        val clean = name?.let(::cleanProfileName)
        when {
            clean != null && clean.isEmpty() -> ProfileResult.InvalidName
            clean != null && nameTaken(clean, record.id) -> ProfileResult.DuplicateName
            avatarId != null && !ProfileAvatars.isValid(avatarId) ->
                ProfileResult.InvalidAvatar
            else -> {
                val next = record.copy(
                    name = clean ?: record.name,
                    avatarId = avatarId ?: record.avatarId,
                    shareActivity = shareActivity ?: record.shareActivity,
                )
                store.saveProfile(next)
                refreshProfiles()
                ProfileResult.Success(next.toProfile())
            }
        }
    }

    suspend fun setPin(
        profileId: String,
        newPin: String,
        currentPin: String? = null,
        withRecoveryCode: Boolean = false,
    ): ProfileResult<ProfileWithRecovery> {
        if (!PinHasher.isValidPin(newPin)) return ProfileResult.InvalidPin
        return authorized(profileId, currentPin) { record -> savePin(record, newPin, withRecoveryCode) }
    }

    suspend fun removePin(profileId: String, currentPin: String): ProfileResult<Profile> =
        authorized(profileId, currentPin) { record ->
            val next = record.copy(pinVerifier = null, recoveryVerifier = null)
            store.saveProfile(next)
            refreshProfiles()
            ProfileResult.Success(next.toProfile())
        }

    /** Replaces a forgotten PIN. The used code is retired and a fresh one returned. */
    suspend fun resetPinWithRecovery(
        profileId: String,
        recoveryCode: String,
        newPin: String,
    ): ProfileResult<ProfileWithRecovery> {
        if (!PinHasher.isValidPin(newPin)) return ProfileResult.InvalidPin
        val code = PinHasher.normalizeRecoveryCode(recoveryCode)
        return authorized(profileId, code, ProfileRecord::recoveryVerifier, requireSecret = true) { record ->
            savePin(record, newPin, withRecoveryCode = true)
        }
    }

    suspend fun deleteProfile(profileId: String, pin: String? = null): ProfileResult<Unit> =
        authorized(profileId, pin) { record ->
            if (store.profiles().size <= 1) return@authorized ProfileResult.LastProfile
            if (isViewing(record.id)) lock()
            store.deleteProfile(record.id)
            if (bindPrefs) ProfileScope.deleted(record.id)
            refreshProfiles()
            _lastSelectedProfileId.value = store.lastSelectedId()
            ProfileResult.Success(Unit)
        }

    private suspend fun savePin(
        record: ProfileRecord,
        pin: String,
        withRecoveryCode: Boolean,
    ): ProfileResult<ProfileWithRecovery> {
        val code = if (withRecoveryCode) PinHasher.newRecoveryCode() else null
        val (pinVerifier, recoveryVerifier) = withContext(hashDispatcher) {
            PinHasher.hash(pin) to code?.let { PinHasher.hash(PinHasher.normalizeRecoveryCode(it)) }
        }
        val next = record.copy(
            pinVerifier = pinVerifier,
            recoveryVerifier = recoveryVerifier,
            failedAttempts = 0,
            retryAfter = 0,
        )
        store.saveProfile(next)
        refreshProfiles()
        return ProfileResult.Success(ProfileWithRecovery(next.toProfile(), code))
    }

    /**
     * Runs [action] on the database dispatcher once [secret] matches the profile's verifier.
     * Attempts are serialized and counted before hashing, so neither parallel guesses nor
     * killing the process skips the retry delay.
     */
    private suspend fun <T> authorized(
        profileId: String,
        secret: String?,
        verifier: (ProfileRecord) -> String? = ProfileRecord::pinVerifier,
        requireSecret: Boolean = false,
        action: suspend (ProfileRecord) -> ProfileResult<T>,
    ): ProfileResult<T> = pinMutex.withLock {
        withContext(dbDispatcher) {
            val record = store.profiles().firstOrNull { it.id == profileId }
                ?: return@withContext ProfileResult.NotFound
            val expected = verifier(record)
            if (expected == null) {
                return@withContext if (requireSecret) ProfileResult.WrongPin else action(record)
            }
            if (secret.isNullOrEmpty()) return@withContext ProfileResult.WrongPin
            val time = now()
            // A clock set backwards must not stretch the wait past the delay it was given.
            val wait = (record.retryAfter - time).coerceAtMost(retryDelay(record.failedAttempts))
            if (wait > 0) return@withContext ProfileResult.Throttled(wait)
            val failures = record.failedAttempts + 1
            store.saveProfile(record.copy(failedAttempts = failures, retryAfter = time + retryDelay(failures)))
            if (!withContext(hashDispatcher) { PinHasher.verify(secret, expected) }) {
                val delay = retryDelay(failures)
                return@withContext if (delay > 0) ProfileResult.Throttled(delay) else ProfileResult.WrongPin
            }
            val cleared = record.copy(failedAttempts = 0, retryAfter = 0)
            store.saveProfile(cleared)
            action(cleared)
        }
    }

    private fun retryDelay(failures: Int): Long =
        if (failures < FREE_ATTEMPTS) 0L else (30_000L shl (failures - FREE_ATTEMPTS).coerceAtMost(7)).coerceAtMost(3_600_000L)

    private fun nameTaken(name: String, exceptId: String?): Boolean =
        store.profiles().any { it.id != exceptId && profileNameKey(it.name) == profileNameKey(name) }

    private fun refreshProfiles(): List<ProfileRecord> =
        store.profiles().also { records -> _profiles.value = records.map(ProfileRecord::toProfile) }

    // ---- library ----

    fun isBookmarked(ott: Ott, titleId: String): Boolean =
        _bookmarks.value.any { it.ott == ott && it.titleId == titleId }

    fun historyFor(ott: Ott, titleId: String): WatchHistoryEntry? =
        _watchHistory.value.firstOrNull { it.ott == ott && it.titleId == titleId }

    /** Runs a write for [owner], even a stale one, unless that profile no longer exists. */
    private fun <T> withOwner(owner: ProfileSession, fallback: T, block: (String, LocalDataStore) -> T): T {
        val profileId = resolve(owner)?.profileId ?: return fallback
        if (store.profiles().none { it.id == profileId }) return fallback
        return block(profileId, store.library(profileId))
    }

    /** Reads are only answered while [owner] is still the visible session. */
    private suspend fun <T> read(owner: ProfileSession, fallback: T, block: (LocalDataStore) -> T): T =
        withContext(dbDispatcher) {
            if (!isCurrent(owner)) return@withContext fallback
            val result = block(store.library(resolve(owner)!!.profileId))
            if (isCurrent(owner)) result else fallback
        }

    suspend fun toggleBookmark(detail: TitleDetail, owner: ProfileSession = captureOwner()): Boolean =
        toggleBookmarkSimple(
            ott = detail.ott,
            titleId = detail.id,
            title = detail.title,
            isSeries = detail.isSeries,
            poster = detail.poster,
            backdrop = detail.backdrop,
            year = detail.year,
            rating = detail.rating,
            owner = owner,
        )

    suspend fun toggleBookmarkSimple(
        ott: Ott,
        titleId: String,
        title: String,
        isSeries: Boolean,
        poster: String,
        backdrop: String,
        year: String = "",
        rating: String = "",
        owner: ProfileSession = captureOwner(),
    ): Boolean = withContext(dbDispatcher) {
        withOwner(owner, false) { profileId, db ->
            val exists = db.getAllBookmarks().any { it.ott == ott && it.titleId == titleId }
            if (exists) {
                db.deleteBookmark(ott, titleId)
            } else {
                db.upsertBookmark(
                    BookmarkEntry(ott, titleId, title, isSeries, poster, backdrop, year, rating, now()),
                )
            }
            val rows = db.getAllBookmarks()
            publish(profileId) { _bookmarks.value = rows }
            !exists
        }
    }

    suspend fun removeBookmark(ott: Ott, titleId: String, owner: ProfileSession = captureOwner()) =
        withContext(dbDispatcher) {
            withOwner(owner, Unit) { profileId, db ->
                db.deleteBookmark(ott, titleId)
                val rows = db.getAllBookmarks()
                publish(profileId) { _bookmarks.value = rows }
            }
        }

    /**
     * Atomically inserts only bookmarks that do not already exist in SQLite for `(ott, titleId)`,
     * preserving existing bookmarks and their `addedAt` timestamps. Returns the count inserted.
     */
    suspend fun addBookmarksIfMissing(
        entries: List<BookmarkEntry>,
        owner: ProfileSession = captureOwner(),
    ): Int = withContext(dbDispatcher) {
        if (entries.isEmpty()) return@withContext 0
        withOwner(owner, 0) { profileId, db ->
            val added = db.insertMissingBookmarks(entries)
            if (added > 0) {
                val rows = db.getAllBookmarks()
                publish(profileId) { _bookmarks.value = rows }
            }
            added
        }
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
        owner: ProfileSession = captureOwner(),
    ) {
        val time = now()
        val safePos = positionMs.coerceAtLeast(0L)
        val safeDur = durationMs.coerceAtLeast(0L)

        fun entryFrom(existing: WatchHistoryEntry?): WatchHistoryEntry {
            // Keep a resolved Up Next for the same episode unless this call says otherwise.
            val kept = existing?.takeIf { it.lastContentId == contentId && nextEpisode == null && !seriesFinished }
            return WatchHistoryEntry(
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
                updatedAt = time,
                nextContentId = nextEpisode?.contentId ?: kept?.nextContentId.orEmpty(),
                nextSeasonId = nextEpisode?.seasonId ?: kept?.nextSeasonId.orEmpty(),
                nextSeasonNum = nextEpisode?.seasonNum ?: kept?.nextSeasonNum ?: 0,
                nextEpisodeNum = nextEpisode?.episodeNum ?: kept?.nextEpisodeNum ?: 0,
                nextEpisodeTitle = nextEpisode?.episodeTitle ?: kept?.nextEpisodeTitle.orEmpty(),
                nextStillUrl = nextEpisode?.stillUrl ?: kept?.nextStillUrl.orEmpty(),
                seriesFinished = nextEpisode == null && (seriesFinished || kept?.seriesFinished == true),
            )
        }

        // Optimistic synchronous update so MainActivity/DetailScreen render the exact position immediately.
        var optimistic: WatchHistoryEntry? = null
        synchronized(stateLock) {
            if (resolve(owner)?.let { isViewing(it.profileId) } == true) {
                val entry = entryFrom(historyFor(ott, titleId))
                optimistic = entry
                _watchHistory.value = mergeWatchHistory(_watchHistory.value, entry)
            }
        }

        // Durable, strictly ordered SQLite commit immune to Activity lifecycle cancellation.
        writeScope.launch {
            withOwner(owner, Unit) { profileId, db ->
                val entry = optimistic ?: entryFrom(db.getWatchHistoryEntry(ott, titleId))
                db.upsertWatchHistory(entry)
                if (isSeries) {
                    db.upsertEpisodeProgress(
                        EpisodeProgressEntry(
                            ott, titleId, contentId, seasonId, seasonNum, episodeNum,
                            episodeTitle, stillUrl, safePos, safeDur, time,
                        ),
                    )
                }
                if (optimistic == null) {
                    publish(profileId) { _watchHistory.value = mergeWatchHistory(_watchHistory.value, entry) }
                }
            }
        }
    }

    /**
     * Merges a watch-history entry synced from Mirror TV only if this device has no record
     * for `(ott, titleId)` or the TV record has a strictly newer [WatchHistoryEntry.updatedAt].
     * Preserves the original timestamp so repeat syncs are idempotent.
     */
    fun mergeRemoteHistoryAsync(remote: WatchHistoryEntry, owner: ProfileSession = captureOwner()) {
        if (remote.titleId.isBlank() || remote.lastContentId.isBlank() || remote.updatedAt <= 0L) return

        /** The row to store, keeping a local dismissal, or null when ours is as new. */
        fun merged(existing: WatchHistoryEntry?): WatchHistoryEntry? =
            if (existing != null && existing.updatedAt >= remote.updatedAt) {
                null
            } else {
                remote.copy(dismissedAt = existing?.dismissedAt ?: 0L)
            }

        var optimistic: WatchHistoryEntry? = null
        var viewing = false
        synchronized(stateLock) {
            viewing = resolve(owner)?.let { isViewing(it.profileId) } == true
            if (viewing) {
                optimistic = merged(historyFor(remote.ott, remote.titleId))
                optimistic?.let { _watchHistory.value = mergeWatchHistory(_watchHistory.value, it) }
            }
        }
        if (viewing && optimistic == null) return

        writeScope.launch {
            withOwner(owner, Unit) { profileId, db ->
                val entry = optimistic
                    ?: merged(db.getWatchHistoryEntry(remote.ott, remote.titleId))
                    ?: return@withOwner
                db.upsertWatchHistory(entry)
                if (remote.isSeries) {
                    db.upsertEpisodeProgress(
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
                        ),
                    )
                }
                if (optimistic == null) {
                    publish(profileId) { _watchHistory.value = mergeWatchHistory(_watchHistory.value, entry) }
                }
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
        owner: ProfileSession = captureOwner(),
    ) {
        fun apply(entry: WatchHistoryEntry) =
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

        resolve(owner)?.let { publish(it.profileId) { _watchHistory.value = _watchHistory.value.map(::apply) } }
        writeScope.launch {
            withOwner(owner, Unit) { profileId, db ->
                db.updateWatchHistoryNextEpisode(ott, titleId, expectedLastContentId, next, seriesFinished)
                publish(profileId) { _watchHistory.value = _watchHistory.value.map(::apply) }
            }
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
        owner: ProfileSession = captureOwner(),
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
            owner = owner,
        )
        // Barrier on dbDispatcher to guarantee SQLite write has flushed when caller awaits.
        withContext(dbDispatcher) { Unit }
    }

    suspend fun getWatchHistoryEntry(
        ott: Ott,
        titleId: String,
        owner: ProfileSession = captureOwner(),
    ): WatchHistoryEntry? = read(owner, null) { it.getWatchHistoryEntry(ott, titleId) }

    suspend fun getHistoryPage(
        limit: Int,
        offset: Int = 0,
        owner: ProfileSession = captureOwner(),
    ): List<WatchHistoryEntry> = read(owner, emptyList()) { it.getWatchHistoryPage(limit, offset) }

    suspend fun getEpisodeProgress(
        ott: Ott,
        episodeId: String,
        owner: ProfileSession = captureOwner(),
    ): EpisodeProgressEntry? = read(owner, null) { it.getEpisodeProgress(ott, episodeId) }

    suspend fun getEpisodeProgressMap(
        ott: Ott,
        titleId: String,
        owner: ProfileSession = captureOwner(),
    ): Map<String, EpisodeProgressEntry> = read(owner, emptyMap()) { it.getEpisodeProgressMap(ott, titleId) }

    /** Hides a title from Continue Watching without touching progress or History. */
    suspend fun hideFromContinueWatching(ott: Ott, titleId: String, owner: ProfileSession = captureOwner()) =
        changeHistory(owner) { it.dismissWatchHistory(ott, titleId, now()) }

    /** Removes the title from History, resetting its resume point and watched markers. */
    suspend fun removeHistory(ott: Ott, titleId: String, owner: ProfileSession = captureOwner()) =
        changeHistory(owner) { it.deleteWatchHistory(ott, titleId) }

    suspend fun clearHistory(owner: ProfileSession = captureOwner()) =
        changeHistory(owner) { it.clearWatchHistory() }

    private suspend fun changeHistory(owner: ProfileSession, change: (LocalDataStore) -> Unit) =
        withContext(dbDispatcher) {
            withOwner(owner, Unit) { profileId, db ->
                change(db)
                val rows = db.getAllWatchHistory()
                publish(profileId) { _watchHistory.value = rows }
            }
        }

    suspend fun recordSearch(query: String, owner: ProfileSession = captureOwner()) =
        changeSearches(owner) { it.addSearchQuery(query) }

    suspend fun deleteSearch(query: String, owner: ProfileSession = captureOwner()) =
        changeSearches(owner) { it.deleteSearchQuery(query) }

    suspend fun clearSearchHistory(owner: ProfileSession = captureOwner()) =
        changeSearches(owner) { it.clearSearchHistory() }

    private suspend fun changeSearches(owner: ProfileSession, change: (LocalDataStore) -> Unit) =
        withContext(dbDispatcher) {
            withOwner(owner, Unit) { profileId, db ->
                change(db)
                val rows = db.getRecentSearches()
                publish(profileId) { _recentSearches.value = rows }
            }
        }

    private companion object {
        const val FREE_ATTEMPTS = 5
        const val RELOCK_AFTER_MS = 5 * 60_000L
    }
}
