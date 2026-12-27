package com.personal.mirror.data.local

import android.os.Bundle
import android.os.Debug
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Exercises the actual SQLite and Argon2 implementations in the isolated library test APK. */
class ProfileDeviceTest {
    @Test fun unlockSwitchAndDelayedPlayback() = runBlocking {
        val runner = InstrumentationRegistry.getInstrumentation()
        val context = runner.targetContext
        check(context.packageName == "com.personal.mirror.core.data.test")
        context.deleteDatabase("mirror_local.db")
        val metrics = Bundle()
        fun now() = SystemClock.elapsedRealtime()
        val start = now()
        MirrorDatabase(context).use { db ->
            val repo = LocalRepository(db)
            withTimeout(15000) { repo.isReady.first { it } }
            metrics.putLong("openToReadyMs", now() - start)
            val main = repo.captureOwner()
            val created = repo.createProfile("Viewer", "owl", "5712", true) as ProfileResult.Success
            val id = created.value.profile.id
            repo.lock()
            assertEquals(ProfileResult.WrongPin, repo.activate(id, "0000"))
            assertNull(repo.session.value)
            val unlock = now()
            assertTrue(repo.activate(id, "5712") is ProfileResult.Success)
            metrics.putLong("pinUnlockMs", now() - unlock)
            metrics.putInt("unlockedPssKiB", Debug.getPss().toInt())
            repo.recordProgressAsync(Ott.NF, "movie", "Movie", false, "", "", "movie",
                "", 0, 0, "", "", 43000L, 150000L, owner = main)
            assertNull(repo.getWatchHistoryEntry(Ott.NF, "movie"))
            repo.lock()
            val switch = now()
            assertTrue(repo.activate(main.profileId) is ProfileResult.Success)
            assertEquals(43000L, repo.watchHistory.value.single().positionMs)
            metrics.putLong("switchToRowMs", now() - switch)
        }
        MirrorDatabase(context).use { db ->
            val repo = LocalRepository(db)
            withTimeout(15000) { repo.isReady.first { it } }
            assertNull(repo.session.value)
            assertTrue(repo.watchHistory.value.isEmpty())
        }
        runner.sendStatus(2, metrics)
    }
}
