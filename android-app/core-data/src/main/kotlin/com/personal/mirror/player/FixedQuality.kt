package com.personal.mirror.player

import com.personal.mirror.data.api.StreamInfo

/**
 * Quality handling for sources that offer one file per quality instead of an adaptive stream.
 * Mirrors `starting_height` in `mirror-core/src/tracks.rs`.
 */
object FixedQuality {
    /** Marks a [VideoQualityOption] that switches files instead of selecting a track. */
    const val FILE_GROUP = -1

    fun hasChoices(stream: StreamInfo?): Boolean = (stream?.variants?.size ?: 0) > 1

    /** Bitrate a file needs to play without pausing, in bits per second. */
    private fun comfortableBitrate(height: Int): Long {
        val typical = when {
            height > 1080 -> 12_000_000L
            height > 720 -> 2_600_000L
            height > 480 -> 1_500_000L
            height > 360 -> 900_000L
            else -> 500_000L
        }
        return typical * 3 / 2
    }

    /** Best quality [bitsPerSecond] can carry. Unknown speed starts at 720p or below. */
    fun startingHeight(heights: List<Int>, bitsPerSecond: Long?): Int? {
        val known = heights.filter { it > 0 }
        return known.filter { h -> if (bitsPerSecond == null) h <= 720 else comfortableBitrate(h) <= bitsPerSecond }
            .maxOrNull() ?: known.minOrNull()
    }

    /** Opens [stream] at the user's fixed quality, or at what the connection can carry. */
    fun start(stream: StreamInfo, preferredHeight: Int?, bitsPerSecond: Long?): StreamInfo {
        if (!hasChoices(stream)) return stream
        val target = preferredHeight ?: startingHeight(stream.variants.map { it.height }, bitsPerSecond) ?: return stream
        return stream.withVariantFor(target)
    }

    /** The quality [steps] below the one playing, or null when already at the lowest. */
    fun lower(stream: StreamInfo, steps: Int = 1): StreamInfo? = stream.variants
        .filter { it.height in 1 until stream.height }
        .sortedByDescending { it.height }
        .take(steps)
        .lastOrNull()
        ?.let { stream.copy(url = it.url, height = it.height) }

    fun options(stream: StreamInfo, auto: Boolean): List<VideoQualityOption> = stream.variants.mapIndexed { i, v ->
        VideoQualityOption(
            groupIndex = FILE_GROUP,
            trackIndex = i,
            label = TrackLogic.formatQualityLabel(v.height, 0, i),
            height = v.height,
            selected = !auto && v.height == stream.height,
        )
    }
}

/**
 * Decides when a stream that can't adapt by itself should drop to a lower quality.
 * Call [tick] regularly while the player is meant to be playing. Mirrors `stallTracker.ts`.
 */
class StallTracker {
    private data class Stall(val at: Long, val ms: Long)

    private var stalls = emptyList<Stall>()
    private var since: Long? = null
    private var startedAt: Long? = null
    private var seeking = false

    /** Call when a new file is opened. Its first load is never counted as a stall. */
    fun reset() {
        stalls = emptyList()
        since = null
        startedAt = null
        seeking = false
    }

    fun onSeek() {
        seeking = true
        since = null
    }

    /** How many qualities to step down now: 0, 1, or 2 when the connection is far too slow. */
    fun tick(buffering: Boolean, nowMs: Long): Int {
        val from = since
        if (!buffering) {
            if (from != null && !seeking) stalls = stalls + Stall(nowMs, nowMs - from)
            since = null
            seeking = false
            if (startedAt == null) startedAt = nowMs
            return 0
        }
        val begun = startedAt ?: return 0
        val current = nowMs - (from ?: nowMs.also { since = it })
        if (seeking) return if (current >= SEEK_LIMIT_MS) 1 else 0
        stalls = stalls.filter { nowMs - it.at < WINDOW_MS }
        val stalled = stalls.sumOf { it.ms } + current
        if (stalled < LIMIT_MS) return 0
        return if (stalled >= minOf(nowMs - begun, WINDOW_MS) * SEVERE_SHARE) 2 else 1
    }

    private companion object {
        /** Buffering allowed within the window before a lower quality is worth the switch. */
        const val LIMIT_MS = 8_000L
        const val WINDOW_MS = 60_000L

        /** Jumping to a new position legitimately takes a while on slow hosts. */
        const val SEEK_LIMIT_MS = 12_000L

        /** Buffering this share of the time means the next quality down would struggle too. */
        const val SEVERE_SHARE = 0.35
    }
}
