package com.personal.mirror.data.local

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.personal.mirror.data.anime.AnimePlaybackPrefs
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ProfilesTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private var clock = 1_000_000L
    private var uptime = 0L

    @After
    fun tearDown() = ProfileScope.reset()

    private fun TestScope.repository(db: MirrorDatabase = MirrorDatabase(context)): LocalRepository {
        val repo = LocalRepository(db, StandardTestDispatcher(testScheduler), { clock }, { uptime })
        advanceUntilIdle()
        return repo
    }

    private fun LocalRepository.play(
        titleId: String,
        positionMs: Long = 1_000L,
        owner: ProfileSession = captureOwner(),
    ) = recordProgressAsync(
        ott = Ott.NF, titleId = titleId, title = titleId, isSeries = true, poster = "", backdrop = "",
        contentId = "$titleId-e1", seasonId = "s1", seasonNum = 1, episodeNum = 1, episodeTitle = "",
        stillUrl = "", positionMs = positionMs, durationMs = 100_000L, owner = owner,
    )

    private suspend fun LocalRepository.save(titleId: String) =
        toggleBookmarkSimple(Ott.NF, titleId, titleId, false, "", "")

    private suspend fun LocalRepository.create(name: String, pin: String? = null): Profile =
        (createProfile(name, "owl", pin) as ProfileResult.Success).value.profile

    private val LocalRepository.mainId get() = profiles.value.first().id

    @Test
    fun freshInstallAutoActivatesOneUnlockedMain() = runTest {
        val repo = repository()
        assertEquals(listOf("Main"), repo.profiles.value.map { it.name })
        assertEquals("fox", repo.profiles.value.single().avatarId)
        assertFalse(repo.profiles.value.single().isLocked)
        assertEquals(repo.mainId, repo.session.value?.profileId)
    }

    @Test
    fun tiedTimestampsAcrossHistoryPagesStayWithOneViewer() = runTest {
        val repo = repository()
        val guest = repo.create("Guest")
        repeat(125) { repo.play("title-$it") }
        advanceUntilIdle()
        val pages = (0..2).flatMap { repo.getHistoryPage(60, it * 60) }
        assertEquals(125, pages.distinctBy { it.titleId }.size)
        repo.activate(guest.id)
        assertTrue(repo.getHistoryPage(60).isEmpty())
        repo.activate(repo.mainId)
        advanceUntilIdle()
        assertEquals(pages.map { it.titleId }, repo.watchHistory.value.map { it.titleId })
    }

    @Test
    fun identicalTitlesStayIsolatedAndClearTouchesOnlyOneProfile() = runTest {
        val repo = repository()
        val main = repo.mainId
        val guest = repo.create("Guest").id
        repo.play("show", 10_000L)
        repo.save("movie")
        repo.recordSearch("alien")
        advanceUntilIdle()

        repo.activate(guest)
        assertTrue(repo.watchHistory.value.isEmpty())
        assertTrue(repo.bookmarks.value.isEmpty())
        assertTrue(repo.recentSearches.value.isEmpty())
        assertNull(repo.getEpisodeProgress(Ott.NF, "show-e1"))
        repo.play("show", 20_000L)
        repo.save("movie")
        repo.recordSearch("alien")
        repo.clearHistory()
        repo.clearSearchHistory()
        repo.removeBookmark(Ott.NF, "movie")

        repo.activate(main)
        assertEquals(10_000L, repo.watchHistory.value.single().positionMs)
        assertEquals(10_000L, repo.getEpisodeProgress(Ott.NF, "show-e1")?.positionMs)
        assertEquals(listOf("movie"), repo.bookmarks.value.map { it.titleId })
        assertEquals(listOf("alien"), repo.recentSearches.value)
    }

    @Test
    fun lateWritesStayWithTheirOwnerAndStaleReadsAreRejected() = runTest {
        val repo = repository()
        val guest = repo.create("Guest").id
        repo.play("show")
        val owner = repo.captureOwner()
        repo.lock()
        assertTrue(repo.watchHistory.value.isEmpty())
        repo.activate(guest)

        repo.play("show", 30_000L, owner)
        repo.updateNextEpisodeAsync(Ott.NF, "show", "show-e1", null, true, owner)
        advanceUntilIdle()
        assertTrue(repo.watchHistory.value.isEmpty())
        assertFalse(repo.isCurrent(owner))
        assertNull(repo.getWatchHistoryEntry(Ott.NF, "show", owner))

        repo.activate(owner.profileId)
        assertEquals(30_000L, repo.watchHistory.value.single().positionMs)
        assertTrue(repo.watchHistory.value.single().seriesFinished)
    }

    @Test
    fun undoRemovalAfterSwitchRemovesOnlyFromTheOriginalProfile() = runTest {
        val repo = repository()
        val guest = repo.create("Guest").id
        repo.play("show")
        val owner = repo.captureOwner()
        repo.activate(guest)
        repo.play("show")
        advanceUntilIdle()

        repo.removeHistory(Ott.NF, "show", owner)

        assertEquals(1, repo.watchHistory.value.size)
        repo.activate(owner.profileId)
        assertTrue(repo.watchHistory.value.isEmpty())
    }

    @Test
    fun hidingKeepsProgressUntilNewPlayback() = runTest {
        val repo = repository()
        repo.play("show", 5_000L)
        advanceUntilIdle()
        clock += 10
        repo.hideFromContinueWatching(Ott.NF, "show")
        val hidden = repo.watchHistory.value.single()
        assertFalse(isContinueWatchingVisible(hidden))
        assertEquals(5_000L, hidden.positionMs)

        repo.mergeRemoteHistoryAsync(hidden.copy(updatedAt = hidden.updatedAt + 1, dismissedAt = 0))
        advanceUntilIdle()
        assertFalse(isContinueWatchingVisible(repo.watchHistory.value.single()))

        clock += 10
        repo.play("show", 6_000L)
        advanceUntilIdle()
        assertTrue(isContinueWatchingVisible(repo.watchHistory.value.single()))
    }

    @Test
    fun anotherViewersNewerPlaysCannotPushMyTitleOut() = runTest {
        val repo = repository()
        val main = repo.mainId
        val guest = repo.create("Guest").id
        repo.play("mine")
        advanceUntilIdle()
        repo.activate(guest)
        repeat(121) { clock += 1; repo.play("guest-$it") }
        advanceUntilIdle()

        repo.activate(main)
        assertEquals(listOf("mine"), repo.getHistoryPage(120).map { it.titleId })
    }

    @Test
    fun pinsVerifyThrottleAcrossRestartAndRecover() = runTest {
        val repo = repository()
        val created = repo.createProfile("Me", "cat", "1234", withRecoveryCode = true)
        val (profile, code) = (created as ProfileResult.Success).value
        assertTrue(profile.isLocked)
        assertEquals(ProfileResult.WrongPin, repo.activate(profile.id))
        repeat(4) { assertEquals(ProfileResult.WrongPin, repo.activate(profile.id, "0000")) }
        assertEquals(ProfileResult.Throttled(30_000L), repo.activate(profile.id, "0000"))

        val restarted = repository()
        assertNull(restarted.session.value)
        assertTrue(restarted.activate(profile.id, "1234") is ProfileResult.Throttled)
        clock += 30_000L
        assertTrue(restarted.activate(profile.id, "1234") is ProfileResult.Success)
        assertEquals(ProfileResult.WrongPin, restarted.updateProfile(profile.id, name = "New"))
        assertEquals(ProfileResult.WrongPin, restarted.deleteProfile(profile.id))

        val reset = restarted.resetPinWithRecovery(profile.id, code!!.lowercase(), "9999")
        assertTrue(reset is ProfileResult.Success)
        assertEquals(ProfileResult.WrongPin, restarted.resetPinWithRecovery(profile.id, code, "1111"))
        assertEquals(ProfileResult.WrongPin, restarted.activate(profile.id, "1234"))
        assertTrue(restarted.activate(profile.id, "9999") is ProfileResult.Success)
    }

    @Test
    fun relocksALockedProfileOnlyAfterFiveMinutesAway() = runTest {
        val repo = repository()
        val locked = repo.create("Me", "1234").id
        repo.activate(locked, "1234")

        repo.onBackgrounded()
        uptime += 299_999
        repo.onForegrounded()
        assertNotNull(repo.session.value)
        repo.onBackgrounded(playbackActive = true)
        uptime += 600_000
        repo.onForegrounded()
        assertNotNull(repo.session.value)
        repo.onBackgrounded()
        uptime += 300_000
        repo.onForegrounded()
        assertNull(repo.session.value)
    }

    @Test
    fun namesAvatarsAndLastProfileAreValidated() = runTest {
        val repo = repository()
        repo.create("  Zoë ")
        assertEquals("Zoë", repo.profiles.value.last().name)
        assertEquals(ProfileResult.DuplicateName, repo.createProfile("zOË", "fox"))
        assertEquals(ProfileResult.InvalidName, repo.createProfile(" \u00a0 ", "fox"))
        assertEquals(ProfileResult.InvalidPin, repo.createProfile("A", "fox", "12a4"))
        assertEquals(ProfileResult.InvalidAvatar, repo.createProfile("A", "dragon"))
        val tooBig = "data:image/jpeg;base64," + "A".repeat(128 * 1024)
        assertEquals(ProfileResult.InvalidAvatar, repo.createProfile("A", tooBig))
        val custom = "data:image/jpeg;base64,/9j/4AAQ"
        assertTrue(repo.updateProfile(repo.mainId, avatarId = custom) is ProfileResult.Success)
        assertEquals(custom, repo.profiles.value.first().avatarId)

        repo.deleteProfile(repo.profiles.value.last().id)
        assertEquals(ProfileResult.LastProfile, repo.deleteProfile(repo.mainId))
    }

    @Test
    fun preferencesFollowTheViewerAndLegacySettingsGoToMain() = runTest {
        context.getSharedPreferences(AppPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("pref_audio_lang", "hi").putLong("sub_offset_NF_show", 500L)
            .putString("usertoken", "secret").commit()
        context.getSharedPreferences(AnimePlaybackPrefs.PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("anime_default_audio", "dub").commit()
        val prefs = AppPrefs(context)
        val anime = AnimePlaybackPrefs.get(context)
        val repo = repository()
        val main = repo.mainId
        assertEquals("hi", prefs.currentTrackPrefs().audioLang)
        assertEquals(500L, prefs.subtitleOffsetMs(Ott.NF, "show"))

        val guest = repo.create("Guest").id
        repo.activate(guest)
        assertEquals("", prefs.currentTrackPrefs().audioLang)
        assertEquals(0L, prefs.subtitleOffsetMs(Ott.NF, "show"))
        assertEquals("sub", anime.currentDefaultAudio())
        assertEquals("secret", prefs.currentToken())
        prefs.updateTrackPrefs { it.copy(audioLang = "ta") }
        prefs.updateTrackPrefs(main) { it.copy(playbackSpeed = 1.5f) }
        assertEquals(1.0f, prefs.currentTrackPrefs().playbackSpeed)

        repo.lock()
        assertEquals("", prefs.currentTrackPrefs().audioLang)
        repo.activate(main)
        assertEquals("hi", prefs.currentTrackPrefs().audioLang)
        assertEquals(1.5f, prefs.currentTrackPrefs().playbackSpeed)
        assertEquals("dub", anime.currentDefaultAudio())
    }

    @Test
    fun directDatabaseReadsFailClosedWhenNobodyIsUnlocked() = runTest {
        val db = MirrorDatabase(context)
        val repo = repository(db)
        repo.save("movie")
        assertEquals(1, db.getAllBookmarks().size)
        repo.lock()
        assertTrue(db.getAllBookmarks().isEmpty())
    }

    /** Writes the v3 schema, optionally with the unreleased v4 beta's extra column and table. */
    private fun legacyDatabase(version: Int, beta: Boolean) {
        val db = SQLiteDatabase.openOrCreateDatabase(context.getDatabasePath("mirror_local.db").apply {
            parentFile?.mkdirs()
        }, null)
        val extra = if (beta) "canonical_key TEXT NOT NULL DEFAULT ''," else ""
        db.execSQL(
            "CREATE TABLE bookmarks (ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL, " +
                "is_series INTEGER NOT NULL, poster TEXT NOT NULL, backdrop TEXT NOT NULL, year TEXT NOT NULL, " +
                "rating TEXT NOT NULL, added_at INTEGER NOT NULL, $extra PRIMARY KEY (ott, title_id))",
        )
        db.execSQL("CREATE INDEX idx_bookmarks_added ON bookmarks(added_at DESC)")
        db.execSQL(
            "CREATE TABLE watch_history (ott TEXT NOT NULL, title_id TEXT NOT NULL, title TEXT NOT NULL, " +
                "is_series INTEGER NOT NULL, poster TEXT NOT NULL, backdrop TEXT NOT NULL, " +
                "last_content_id TEXT NOT NULL, last_season_id TEXT NOT NULL, last_season_num INTEGER NOT NULL, " +
                "last_episode_num INTEGER NOT NULL, last_episode_title TEXT NOT NULL, position_ms INTEGER NOT NULL, " +
                "duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL, " +
                "next_content_id TEXT NOT NULL DEFAULT '', next_season_id TEXT NOT NULL DEFAULT '', " +
                "next_season_num INTEGER NOT NULL DEFAULT 0, next_episode_num INTEGER NOT NULL DEFAULT 0, " +
                "next_episode_title TEXT NOT NULL DEFAULT '', next_still_url TEXT NOT NULL DEFAULT '', " +
                "series_finished INTEGER NOT NULL DEFAULT 0, $extra PRIMARY KEY (ott, title_id))",
        )
        db.execSQL("CREATE INDEX idx_history_updated ON watch_history(updated_at DESC)")
        db.execSQL(
            "CREATE TABLE episode_progress (ott TEXT NOT NULL, title_id TEXT NOT NULL, episode_id TEXT NOT NULL, " +
                "season_id TEXT NOT NULL, season_num INTEGER NOT NULL, episode_num INTEGER NOT NULL, " +
                "episode_title TEXT NOT NULL, still_url TEXT NOT NULL, position_ms INTEGER NOT NULL, " +
                "duration_ms INTEGER NOT NULL, updated_at INTEGER NOT NULL, $extra PRIMARY KEY (ott, episode_id))",
        )
        db.execSQL("CREATE INDEX idx_ep_progress_title ON episode_progress(ott, title_id)")
        db.execSQL("CREATE TABLE search_history (query TEXT PRIMARY KEY, updated_at INTEGER NOT NULL)")
        db.execSQL("CREATE TABLE downloads (ott TEXT, content_id TEXT)")
        db.execSQL("INSERT INTO downloads VALUES ('nf', 'kept')")
        val key = if (beta) ", canonical_key" else ""
        val value = if (beta) ", 'imdb:1'" else ""
        db.execSQL(
            "INSERT INTO bookmarks (ott, title_id, title, is_series, poster, backdrop, year, rating, added_at$key) " +
                "VALUES ('nf', 'm', 'Movie', 0, '', '', '', '', 5$value)",
        )
        db.execSQL(
            "INSERT INTO watch_history (ott, title_id, title, is_series, poster, backdrop, last_content_id, " +
                "last_season_id, last_season_num, last_episode_num, last_episode_title, position_ms, duration_ms, " +
                "updated_at$key) VALUES ('nf', 's', 'Show', 1, '', '', 'e1', '', 1, 1, '', 42, 100, 7$value)",
        )
        db.execSQL("INSERT INTO episode_progress (ott, title_id, episode_id, season_id, season_num, episode_num, " +
            "episode_title, still_url, position_ms, duration_ms, updated_at) VALUES ('nf','s','e1','',1,1,'','',42,100,7)")
        db.execSQL("INSERT INTO search_history VALUES ('dune', 1)")
        db.version = version
        db.close()
    }

    private suspend fun LocalRepository.assertMigrated() {
        assertEquals(listOf("Main"), profiles.value.map { it.name })
        assertEquals(listOf("m"), bookmarks.value.map { it.titleId })
        assertEquals(42L, watchHistory.value.single().positionMs)
        assertEquals(42L, getEpisodeProgress(Ott.NF, "e1")?.positionMs)
        assertEquals(listOf("dune"), recentSearches.value)
    }

    private fun single(db: MirrorDatabase, sql: String): String =
        db.readableDatabase.rawQuery(sql, null).use { it.moveToFirst(); it.getString(0) }

    @Test
    fun upgradesVersion3IntoMainOnceAndKeepsMobileTables() = runTest {
        legacyDatabase(version = 3, beta = false)
        val db = MirrorDatabase(context)
        repository(db).assertMigrated()
        assertEquals("kept", single(db, "SELECT content_id FROM downloads"))
        db.close()

        val reopened = MirrorDatabase(context)
        repository(reopened).assertMigrated()
        assertEquals("1", single(reopened, "SELECT COUNT(*) FROM profiles"))
        assertEquals("5", single(reopened, "PRAGMA user_version"))
    }

    @Test
    fun upgradesTheVersion4BetaKeepingItsColumns() = runTest {
        legacyDatabase(version = 4, beta = true)
        val db = MirrorDatabase(context)
        repository(db).assertMigrated()
        assertEquals("imdb:1", single(db, "SELECT canonical_key FROM watch_history"))
    }

    @Test
    fun interruptedMigrationRollsBackAndSucceedsOnRetry() = runTest {
        legacyDatabase(version = 3, beta = false)
        val failing = object : MirrorDatabase(context) {
            override fun onProfilesMigrated(db: SQLiteDatabase) = error("process died")
        }
        assertTrue(runCatching { failing.writableDatabase }.isFailure)
        failing.close()

        repository().assertMigrated()
    }
}
