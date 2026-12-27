package com.personal.mirror.player

import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Prepares the episode that plays next: resolves its stream ahead of time and, through [warm],
 * fetches its opening media. Holds one episode at a time. Call from the main thread only.
 */
class NextEpisodePreloader(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private var key: String? = null
    private var job: Job? = null
    private var stream: StreamInfo? = null
    private var resolvedAtMs = 0L
    private var done = false

    /**
     * [key] names the episode and viewer, or is null when nothing should be prepared. While
     * [healthy] is false, work stops so the current episode gets the bandwidth; the resolved
     * stream is kept. A failure is not retried for the same [key].
     */
    fun update(
        key: String?,
        healthy: Boolean,
        resolve: suspend () -> StreamInfo,
        warm: suspend (StreamInfo) -> Unit = {},
    ) {
        if (key != this.key) {
            cancel()
            this.key = key
        }
        if (key == null) return
        if (!healthy) {
            job?.cancel()
            job = null
            return
        }
        if (stream != null && isStale()) {
            stream = null
            done = false
        }
        if (done || job?.isActive == true) return
        job = scope.launch {
            try {
                val resolved = stream ?: resolve().also {
                    stream = it
                    resolvedAtMs = nowMs()
                }
                if (isStale()) { stream = null; done = true; return@launch }
                warm(resolved)
                done = true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Best effort: the player resolves and reports errors itself on the transition.
                done = true
            }
        }
    }

    /** Stops all work and hands over the stream when it was prepared for [key] and is still fresh. */
    fun take(key: String): StreamInfo? {
        val prepared = stream?.takeIf { this.key == key && !isStale() }
        cancel()
        return prepared
    }

    fun cancel() {
        job?.cancel()
        job = null
        key = null
        stream = null
        done = false
    }

    private fun isStale(): Boolean {
        if (nowMs() - resolvedAtMs > MAX_AGE_MS) return true
        val url = stream?.url ?: return false
        val expiry = EXPIRY.findAll(url).mapNotNull { it.groupValues[1].toLongOrNull() }
            .map { if (it < 10_000_000_000L) it * 1000 else it }.minOrNull()
        return expiry != null && expiry <= System.currentTimeMillis() + 15_000L
    }

    companion object {
        /** Signed stream URLs expire, so an old one is resolved again. */
        const val MAX_AGE_MS = 120_000L
        private val EXPIRY = Regex("[?&](?:exp|expires|expire)=([0-9]+)(?:[&#]|$)", RegexOption.IGNORE_CASE)
        private const val LEAD_MS = 90_000L
        private const val MIN_AHEAD_MS = 20_000L

        /** Near enough the end, with enough of the current episode buffered to spare bandwidth. */
        fun isHealthyNearEnd(positionMs: Long, durationMs: Long, bufferedMs: Long): Boolean {
            val remaining = durationMs - positionMs
            if (durationMs <= 60_000L || remaining !in 0L..LEAD_MS) return false
            return bufferedMs - positionMs >= minOf(MIN_AHEAD_MS, remaining - 1_000L)
        }
    }
}
