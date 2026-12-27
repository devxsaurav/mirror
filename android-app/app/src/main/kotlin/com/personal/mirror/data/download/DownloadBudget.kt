package com.personal.mirror.data.download

import com.personal.mirror.player.PlaybackPressure
import kotlinx.coroutines.delay
import java.util.concurrent.atomic.AtomicInteger

/**
 * One cap on media transfers across every HLS and MP4 download. The cap is re-read before each
 * request so playback can take bandwidth back: requests already running finish, new ones wait.
 */
internal class DownloadBudget(private val cap: () -> Int) {
    private val inUse = AtomicInteger(0)

    suspend fun <T> withPermit(block: suspend () -> T): T {
        while (true) {
            val used = inUse.get()
            // Never below one, so downloads slow down under playback but don't stall.
            if (used < cap().coerceAtLeast(1)) {
                if (inUse.compareAndSet(used, used + 1)) break
            } else {
                delay(WAIT_MS)
            }
        }
        try {
            return block()
        } finally {
            inUse.decrementAndGet()
        }
    }

    companion object {
        private const val WAIT_MS = 100L
        val shared = DownloadBudget { PlaybackPressure.downloadCap() }
    }
}
