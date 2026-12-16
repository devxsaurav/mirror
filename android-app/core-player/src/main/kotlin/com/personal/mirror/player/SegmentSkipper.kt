package com.personal.mirror.player

import com.personal.mirror.data.api.SkipRange
import com.personal.mirror.data.api.SkipRanges

enum class SkipSegmentKind(val label: String) {
    INTRO("Skip Intro"),
    OUTRO("Skip Outro"),
}

/**
 * Pure local playback-position evaluator for anime intro/outro skip segments.
 * Performs zero network I/O or JSON parsing on the player tick loop.
 */
class SegmentSkipper {
    private var episodeKey: String = ""
    private val handled = mutableSetOf<SkipSegmentKind>()
    private val dismissed = mutableSetOf<SkipSegmentKind>()
    private var intro: SkipRange? = null
    private var outro: SkipRange? = null
    private var introMode: SkipMode = SkipMode.MANUAL
    private var outroMode: SkipMode = SkipMode.MANUAL

    fun reset() {
        episodeKey = ""
        handled.clear()
        dismissed.clear()
        intro = null
        outro = null
    }

    fun load(
        episodeKey: String,
        ranges: SkipRanges,
        introMode: SkipMode = SkipMode.MANUAL,
        outroMode: SkipMode = SkipMode.MANUAL,
    ) {
        if (this.episodeKey != episodeKey) {
            handled.clear()
            dismissed.clear()
            this.episodeKey = episodeKey
        }
        update(ranges, introMode, outroMode)
    }

    fun update(
        ranges: SkipRanges,
        introMode: SkipMode = this.introMode,
        outroMode: SkipMode = this.outroMode,
    ) {
        intro = ranges.intro?.takeIf { it.startMs >= 0L && it.endMs > it.startMs }
        outro = ranges.outro?.takeIf { it.startMs >= 0L && it.endMs > it.startMs }
        this.introMode = introMode
        this.outroMode = outroMode
    }

    fun active(positionMs: Long, durationMs: Long): SkipSegmentKind? {
        if (durationMs <= 0L) return null
        if (introMode != SkipMode.OFF && contains(intro, positionMs, durationMs)) return SkipSegmentKind.INTRO
        if (outroMode != SkipMode.OFF && contains(outro, positionMs, durationMs)) return SkipSegmentKind.OUTRO
        return null
    }

    /** Returns the active segment eligible for UI prompt (excludes user-dismissed segments). */
    fun activePrompt(positionMs: Long, durationMs: Long): SkipSegmentKind? {
        val kind = active(positionMs, durationMs) ?: return null
        return if (kind in dismissed) null else kind
    }

    fun shouldAutoSkip(kind: SkipSegmentKind): Boolean {
        if (kind in handled || kind in dismissed) return false
        val mode = if (kind == SkipSegmentKind.INTRO) introMode else outroMode
        return mode == SkipMode.AUTO
    }

    fun skip(kind: SkipSegmentKind, positionMs: Long, durationMs: Long): Long? {
        if (active(positionMs, durationMs) != kind) return null
        val range = if (kind == SkipSegmentKind.INTRO) intro else outro
        handled.add(kind)
        return range?.endMs
    }

    fun skip(positionMs: Long, durationMs: Long): Long? {
        val kind = active(positionMs, durationMs) ?: return null
        return skip(kind, positionMs, durationMs)
    }

    /** Hides the manual skip pill for [kind] on the current episode without jumping. */
    fun dismiss(kind: SkipSegmentKind) {
        dismissed.add(kind)
        handled.add(kind)
    }

    /** Seeking manually into an intro or outro signals intent to watch it rather than auto-skip. */
    fun manualSeek(positionMs: Long, durationMs: Long = Long.MAX_VALUE) {
        active(positionMs, durationMs)?.let { handled.add(it) }
    }

    fun hasRanges(): Boolean =
        (intro != null && introMode != SkipMode.OFF) || (outro != null && outroMode != SkipMode.OFF)

    private fun contains(range: SkipRange?, positionMs: Long, durationMs: Long): Boolean =
        range != null &&
            range.endMs <= durationMs &&
            positionMs >= range.startMs &&
            positionMs < range.endMs
}
