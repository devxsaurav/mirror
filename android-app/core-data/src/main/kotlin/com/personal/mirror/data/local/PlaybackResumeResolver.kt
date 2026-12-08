package com.personal.mirror.data.local

import com.personal.mirror.player.TrackLogic

/**
 * Playback target extracted from the launching [android.content.Intent].
 */
data class PlaybackLaunchTarget(
    val contentId: String,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val stillUrl: String = "",
    val startPositionMs: Long = 0L,
    val isSeries: Boolean = false,
)

/**
 * Playback snapshot persisted by `onSaveInstanceState` across process death or configuration recreation.
 */
data class SavedPlaybackState(
    val contentId: String,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val stillUrl: String = "",
    val positionMs: Long = 0L,
    val savedAtMs: Long = 0L,
)

/**
 * Authoritative playback target resolved before loading the stream.
 */
data class ResolvedPlaybackTarget(
    val contentId: String,
    val seasonId: String,
    val seasonNum: Int,
    val episodeNum: Int,
    val episodeTitle: String,
    val stillUrl: String,
    val startPositionMs: Long,
)

/**
 * Pure, deterministic resolver for deciding which episode and timestamp a player Activity
 * should start at across both fresh launches and Android process-death recreation.
 *
 * Resolution rules:
 * 1. **Fresh launch (`isRestoringInstance == false`)**:
 *    - Never changes the requested episode/content.
 *    - Respects `intentTarget.startPositionMs == 0L` so explicit "Watch Again" / restart-from-beginning
 *      actions on completed movies or episodes are never hijacked back to an old timestamp.
 *    - When `intentTarget.startPositionMs > 0L` (explicit resume), upgrades to SQLite's position for the
 *      exact same `contentId` if SQLite has a strictly further, non-completed timestamp.
 * 2. **Process-death / recreation (`isRestoringInstance == true`)**:
 *    - Restores active episode and position from [SavedPlaybackState] rather than the stale launch Intent.
 *    - Reconciles against SQLite:
 *      - For series, if SQLite recorded a newer episode (`updatedAt > savedAtMs`, or `savedState == null`):
 *        switches to that episode's non-completed timestamp, or to `nextContentId` at `0L` if that episode
 *        was completed and a next episode is known.
 *      - For the same `contentId`, if SQLite holds a non-completed progress record that is newer than
 *        `savedAtMs` (or equal timestamp with a further position, or `savedState` had `0L`), adopts SQLite's
 *        authoritative timestamp so progress never regresses.
 */
object PlaybackResumeResolver {

    private data class DbProgress(
        val positionMs: Long,
        val durationMs: Long,
        val updatedAt: Long,
    )

    private fun bestDbProgressForContent(
        contentId: String,
        watchHistory: WatchHistoryEntry?,
        episodeProgress: EpisodeProgressEntry?,
    ): DbProgress? {
        if (contentId.isBlank()) return null
        val epMatch = episodeProgress
            ?.takeIf { it.episodeId == contentId }
            ?.let { DbProgress(it.positionMs.coerceAtLeast(0L), it.durationMs.coerceAtLeast(0L), it.updatedAt) }
        val histMatch = watchHistory
            ?.takeIf { it.lastContentId == contentId }
            ?.let { DbProgress(it.positionMs.coerceAtLeast(0L), it.durationMs.coerceAtLeast(0L), it.updatedAt) }
        return when {
            epMatch == null -> histMatch
            histMatch == null -> epMatch
            epMatch.updatedAt > histMatch.updatedAt -> epMatch
            histMatch.updatedAt > epMatch.updatedAt -> histMatch
            epMatch.positionMs >= histMatch.positionMs -> epMatch
            else -> histMatch
        }
    }

    fun resolve(
        isRestoringInstance: Boolean,
        intentTarget: PlaybackLaunchTarget,
        savedState: SavedPlaybackState?,
        watchHistory: WatchHistoryEntry?,
        episodeProgress: EpisodeProgressEntry?,
        fallbackStillUrl: String = intentTarget.stillUrl,
    ): ResolvedPlaybackTarget {
        if (!isRestoringInstance) {
            val intentPos = intentTarget.startPositionMs.coerceAtLeast(0L)
            val resolvedPos = if (intentPos > 0L) {
                val dbMatch = bestDbProgressForContent(intentTarget.contentId, watchHistory, episodeProgress)
                if (
                    dbMatch != null &&
                    !TrackLogic.isCompleted(dbMatch.positionMs, dbMatch.durationMs) &&
                    dbMatch.positionMs > intentPos
                ) {
                    dbMatch.positionMs
                } else {
                    intentPos
                }
            } else {
                0L
            }
            return ResolvedPlaybackTarget(
                contentId = intentTarget.contentId,
                seasonId = intentTarget.seasonId,
                seasonNum = intentTarget.seasonNum,
                episodeNum = intentTarget.episodeNum,
                episodeTitle = intentTarget.episodeTitle,
                stillUrl = intentTarget.stillUrl,
                startPositionMs = resolvedPos,
            )
        }

        val hasSaved = savedState != null && savedState.contentId.isNotBlank()
        val base = if (hasSaved) {
            ResolvedPlaybackTarget(
                contentId = savedState!!.contentId,
                seasonId = savedState.seasonId,
                seasonNum = savedState.seasonNum,
                episodeNum = savedState.episodeNum,
                episodeTitle = savedState.episodeTitle,
                stillUrl = savedState.stillUrl.ifBlank { fallbackStillUrl },
                startPositionMs = savedState.positionMs.coerceAtLeast(0L),
            )
        } else {
            ResolvedPlaybackTarget(
                contentId = intentTarget.contentId,
                seasonId = intentTarget.seasonId,
                seasonNum = intentTarget.seasonNum,
                episodeNum = intentTarget.episodeNum,
                episodeTitle = intentTarget.episodeTitle,
                stillUrl = intentTarget.stillUrl.ifBlank { fallbackStillUrl },
                startPositionMs = intentTarget.startPositionMs.coerceAtLeast(0L),
            )
        }

        val savedAtMs = if (hasSaved) savedState!!.savedAtMs else 0L

        // On series recreation, check if SQLite advanced to a newer episode (e.g. during PiP or synced from TV).
        if (
            intentTarget.isSeries &&
            watchHistory != null &&
            watchHistory.isSeries &&
            watchHistory.lastContentId.isNotBlank() &&
            watchHistory.lastContentId != base.contentId &&
            (!hasSaved || watchHistory.updatedAt > savedAtMs)
        ) {
            val dbPos = watchHistory.positionMs.coerceAtLeast(0L)
            val dbDur = watchHistory.durationMs.coerceAtLeast(0L)
            if (!TrackLogic.isCompleted(dbPos, dbDur)) {
                val epStill = episodeProgress
                    ?.takeIf { it.episodeId == watchHistory.lastContentId }
                    ?.stillUrl
                    .orEmpty()
                return ResolvedPlaybackTarget(
                    contentId = watchHistory.lastContentId,
                    seasonId = watchHistory.lastSeasonId,
                    seasonNum = watchHistory.lastSeasonNum,
                    episodeNum = watchHistory.lastEpisodeNum,
                    episodeTitle = watchHistory.lastEpisodeTitle,
                    stillUrl = epStill.ifBlank { fallbackStillUrl },
                    startPositionMs = dbPos,
                )
            } else if (watchHistory.nextContentId.isNotBlank()) {
                return ResolvedPlaybackTarget(
                    contentId = watchHistory.nextContentId,
                    seasonId = watchHistory.nextSeasonId,
                    seasonNum = watchHistory.nextSeasonNum,
                    episodeNum = watchHistory.nextEpisodeNum,
                    episodeTitle = watchHistory.nextEpisodeTitle,
                    stillUrl = watchHistory.nextStillUrl.ifBlank { fallbackStillUrl },
                    startPositionMs = 0L,
                )
            }
        }

        // Reconcile same contentId against SQLite so timestamps never regress across process death.
        val dbMatch = bestDbProgressForContent(base.contentId, watchHistory, episodeProgress)
        if (dbMatch != null && !TrackLogic.isCompleted(dbMatch.positionMs, dbMatch.durationMs)) {
            val dbPos = dbMatch.positionMs
            val basePos = base.startPositionMs
            val resolvedPos = when {
                !hasSaved -> if (dbPos > 0L) dbPos else basePos
                dbMatch.updatedAt > savedAtMs -> dbPos
                dbMatch.updatedAt == savedAtMs && dbPos > basePos -> dbPos
                basePos <= 0L && dbPos > 0L -> dbPos
                else -> basePos
            }
            return base.copy(startPositionMs = resolvedPos)
        }

        return base
    }

    /**
     * Resolves the resume position for launching an offline downloaded movie or series episode.
     * For series, consults `episode_progress` for [contentId] and falls back to [watchHistory]
     * only when [WatchHistoryEntry.lastContentId] matches [contentId].
     */
    fun resolveDownloadedStartPositionMs(
        isSeries: Boolean,
        contentId: String,
        watchHistory: WatchHistoryEntry?,
        episodeProgress: EpisodeProgressEntry?,
    ): Long {
        if (isSeries) {
            val dbMatch = bestDbProgressForContent(contentId, watchHistory, episodeProgress) ?: return 0L
            return if (!TrackLogic.isCompleted(dbMatch.positionMs, dbMatch.durationMs)) {
                dbMatch.positionMs
            } else {
                0L
            }
        }
        val hist = watchHistory ?: return 0L
        val pos = hist.positionMs.coerceAtLeast(0L)
        return if (!TrackLogic.isCompleted(pos, hist.durationMs.coerceAtLeast(0L))) {
            pos
        } else {
            0L
        }
    }
}
