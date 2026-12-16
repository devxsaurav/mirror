package com.personal.mirror.data.anime

import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic

/**
 * Pure, deterministic anime episode UX logic shared by Android phone and Android TV:
 * - Default audio edition resolution that respects existing title/season progress and never
 *   silently overrides a watched edition.
 * - In-player user audio-switch tracking so only successful user-initiated switches silently
 *   persist as the new default across episodes, titles, and launches.
 * - Direct-paging episode jump math and release-limit validation for long anime (e.g. One Piece 1011).
 */
object AnimeEpisodeUxLogic {
    const val MIN_EPISODES_FOR_JUMP = 13
    const val MAX_SUPPORTED_EPISODES = 10_000

    fun alternateAudio(currentAudio: String): String =
        if (AnimeCanonicalId.normalizeAudio(currentAudio) == AnimeCanonicalId.AUDIO_DUB) {
            AnimeCanonicalId.AUDIO_SUB
        } else {
            AnimeCanonicalId.AUDIO_DUB
        }

    fun audioLabel(audio: String): String =
        if (AnimeCanonicalId.normalizeAudio(audio) == AnimeCanonicalId.AUDIO_DUB) {
            "English dub"
        } else {
            "Subtitled"
        }

    fun audioShortBadge(audio: String): String =
        if (AnimeCanonicalId.normalizeAudio(audio) == AnimeCanonicalId.AUDIO_DUB) "DUB" else "SUB"

    fun switchToAudioActionLabel(targetAudio: String): String =
        "Switch to ${audioLabel(targetAudio)}"

    fun seasonMatchesId(season: SeasonInfo, candidateSeasonId: String?): Boolean {
        val clean = candidateSeasonId?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return season.id == clean || season.editions.any { it.id == clean }
    }

    fun resolveSeasonIdForAudio(season: SeasonInfo, audio: String): String {
        val target = AnimeCanonicalId.normalizeAudio(audio)
        season.editions.firstOrNull { it.code.equals(target, ignoreCase = true) }?.let { return it.id }
        return if (AnimeCanonicalId.audioOf(season.id) != null) {
            AnimeCanonicalId.withAudio(season.id, target)
        } else {
            season.id
        }
    }

    /**
     * Resolves the initial anime season and active edition ID for Detail screens.
     *
     * Precedence:
     * 1. Existing title progress (next season if last episode completed, else last watched season,
     *    else most recently updated per-episode progress) — preserves the exact watched edition so
     *    resuming never silently switches audio.
     * 2. Unwatched title — honors [detailSelectedSeasonId]'s release (e.g. opening Season 2 directly
     *    from search) or falls back to the first season, applying the user's persisted [defaultAudio].
     */
    fun resolveInitialAnimeSeasonAndId(
        seasons: List<SeasonInfo>,
        historyEntry: WatchHistoryEntry?,
        episodeProgress: Map<String, EpisodeProgressEntry>,
        defaultAudio: String,
        detailSelectedSeasonId: String? = null,
    ): Pair<SeasonInfo, String>? {
        if (seasons.isEmpty()) return null

        val completedHistory = historyEntry != null &&
            TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)
        val progressCandidates = listOfNotNull(
            historyEntry?.takeIf { completedHistory }?.nextSeasonId?.takeIf { it.isNotBlank() },
            historyEntry?.lastSeasonId?.takeIf { it.isNotBlank() },
            episodeProgress.values.maxByOrNull { it.updatedAt }?.seasonId?.takeIf { it.isNotBlank() },
        )

        for (candidate in progressCandidates) {
            val matched = seasons.firstOrNull { seasonMatchesId(it, candidate) }
            if (matched != null) {
                val activeId = matched.editions.firstOrNull { it.id == candidate }?.id
                    ?: AnimeCanonicalId.audioOf(candidate)?.let { resolveSeasonIdForAudio(matched, it) }
                    ?: matched.id
                return matched to activeId
            }
        }

        val initialSeason = seasons.firstOrNull { seasonMatchesId(it, detailSelectedSeasonId) }
            ?: seasons.minByOrNull { it.number }
            ?: seasons.first()
        return initialSeason to resolveSeasonIdForAudio(initialSeason, defaultAudio)
    }

    /**
     * Computes the active edition ID for an already-selected anime [season] when watch history
     * or the persisted [defaultAudio] updates (e.g. returning from the player after switching audio).
     * Respects progress on [season] first; falls back to [defaultAudio] when [season] has no progress.
     */
    fun resolveActiveAnimeSeasonId(
        season: SeasonInfo,
        historyEntry: WatchHistoryEntry?,
        episodeProgress: Map<String, EpisodeProgressEntry>,
        defaultAudio: String,
    ): String {
        val completedHistory = historyEntry != null &&
            TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)
        if (completedHistory && seasonMatchesId(season, historyEntry?.nextSeasonId)) {
            val nextId = historyEntry!!.nextSeasonId
            return season.editions.firstOrNull { it.id == nextId }?.id
                ?: AnimeCanonicalId.audioOf(nextId)?.let { resolveSeasonIdForAudio(season, it) }
                ?: season.id
        }
        if (seasonMatchesId(season, historyEntry?.lastSeasonId)) {
            val lastId = historyEntry!!.lastSeasonId
            return season.editions.firstOrNull { it.id == lastId }?.id
                ?: AnimeCanonicalId.audioOf(lastId)?.let { resolveSeasonIdForAudio(season, it) }
                ?: season.id
        }
        val latestOnSeason = episodeProgress.values
            .filter { seasonMatchesId(season, it.seasonId) }
            .maxByOrNull { it.updatedAt }
        if (latestOnSeason != null) {
            val epSeasonId = latestOnSeason.seasonId
            return season.editions.firstOrNull { it.id == epSeasonId }?.id
                ?: AnimeCanonicalId.audioOf(epSeasonId)?.let { resolveSeasonIdForAudio(season, it) }
                ?: season.id
        }
        return resolveSeasonIdForAudio(season, defaultAudio)
    }

    /**
     * Computes the target season/edition ID when the user switches to [season] from [currentSeasonId].
     * Uses existing progress on [season] if present; otherwise preserves [currentSeasonId]'s audio
     * edition (or falls back to [defaultAudio]).
     */
    fun resolveSeasonIdForSelection(
        season: SeasonInfo,
        currentSeasonId: String,
        defaultAudio: String,
        historyEntry: WatchHistoryEntry?,
        episodeProgress: Map<String, EpisodeProgressEntry>,
    ): String {
        val isAnimeSeason = season.editions.isNotEmpty() || AnimeCanonicalId.audioOf(season.id) != null
        if (!isAnimeSeason) return season.id

        val completedHistory = historyEntry != null &&
            TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)
        if (completedHistory && seasonMatchesId(season, historyEntry?.nextSeasonId)) {
            return historyEntry!!.nextSeasonId
        }
        if (seasonMatchesId(season, historyEntry?.lastSeasonId)) {
            return historyEntry!!.lastSeasonId
        }
        val latestOnSeason = episodeProgress.values
            .filter { seasonMatchesId(season, it.seasonId) }
            .maxByOrNull { it.updatedAt }
        if (latestOnSeason != null) {
            return latestOnSeason.seasonId
        }
        val preservedAudio = AnimeCanonicalId.audioOf(currentSeasonId) ?: defaultAudio
        return resolveSeasonIdForAudio(season, preservedAudio)
    }

    /**
     * Remaps loaded anime [EpisodeItem] IDs to [targetAudio] without refetching or losing the
     * user's current page/jump window (episode metadata is edition-independent).
     */
    fun remapEpisodesToAudio(episodes: List<EpisodeItem>, targetAudio: String): List<EpisodeItem> {
        val normalized = AnimeCanonicalId.normalizeAudio(targetAudio)
        return episodes.map { ep ->
            ep.copy(id = AnimeCanonicalId.withAudio(ep.id, normalized))
        }
    }

    fun shouldShowEpisodeJump(
        ott: Ott,
        releasedEpisodeCount: Int,
        loadedEpisodeCount: Int,
        hasNextPage: Boolean,
    ): Boolean {
        if (ott != Ott.ANIME) return false
        val effectiveCount = maxOf(releasedEpisodeCount, loadedEpisodeCount)
        return effectiveCount >= MIN_EPISODES_FOR_JUMP || hasNextPage
    }

    fun pageForEpisode(
        episodeNum: Int,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): Int {
        require(episodeNum >= 1) { "episodeNum must be >= 1" }
        require(pageSize >= 1) { "pageSize must be >= 1" }
        return ((episodeNum - 1) / pageSize) + 1
    }

    fun episodeRangeForPage(
        page: Int,
        releasedEpisodeCount: Int,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): IntRange {
        val safePage = page.coerceAtLeast(1)
        val start = (safePage - 1) * pageSize + 1
        val max = releasedEpisodeCount.coerceAtMost(MAX_SUPPORTED_EPISODES)
        val end = if (max > 0) (start + pageSize - 1).coerceAtMost(max) else start + pageSize - 1
        return start..end.coerceAtLeast(start)
    }

    fun validateEpisodeJump(
        rawInput: String,
        releasedEpisodeCount: Int,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): EpisodeJumpValidation {
        val effectiveMax = releasedEpisodeCount.coerceAtMost(MAX_SUPPORTED_EPISODES)
        if (effectiveMax <= 0) {
            return EpisodeJumpValidation.Invalid("No released episodes are available yet.")
        }
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) {
            return EpisodeJumpValidation.Invalid("Enter an episode number (1–$effectiveMax).")
        }
        if (trimmed.startsWith("-")) {
            return EpisodeJumpValidation.Invalid("Enter an episode number between 1 and $effectiveMax.")
        }
        if (trimmed.any { !it.isDigit() }) {
            return EpisodeJumpValidation.Invalid("Enter digits only (1–$effectiveMax).")
        }
        val parsed = trimmed.toIntOrNull()
            ?: return EpisodeJumpValidation.Invalid("Episode number is too large (1–$effectiveMax available).")
        if (parsed < 1) {
            return EpisodeJumpValidation.Invalid("Enter an episode number between 1 and $effectiveMax.")
        }
        if (parsed > effectiveMax) {
            return EpisodeJumpValidation.Invalid("Episode $parsed isn't released yet (1–$effectiveMax available).")
        }
        return EpisodeJumpValidation.Valid(
            episodeNum = parsed,
            page = pageForEpisode(parsed, pageSize),
        )
    }
}

sealed class EpisodeJumpValidation {
    data class Valid(
        val episodeNum: Int,
        val page: Int,
    ) : EpisodeJumpValidation()

    data class Invalid(
        val message: String,
    ) : EpisodeJumpValidation()
}

/**
 * Tracks explicit user-initiated anime audio switches inside the player so that:
 * - Only a switch explicitly chosen by the user (from tracks panel/drawer or error recovery)
 *   updates the persisted default audio preference.
 * - The preference is persisted ONLY after the switched stream actually becomes ready to play.
 * - Failed switches and automatic resume of previously watched editions never mutate the default.
 */
class AnimeAudioSwitchTracker {
    private data class PendingChoice(
        val contentId: String,
        val audio: String,
    )

    private var pending: PendingChoice? = null

    fun onUserRequestedAudioSwitch(targetContentId: String, targetAudio: String) {
        if (targetContentId.isBlank()) return
        pending = PendingChoice(
            contentId = targetContentId,
            audio = AnimeCanonicalId.normalizeAudio(targetAudio),
        )
    }

    fun onContentStarted(contentId: String) {
        if (pending?.contentId != contentId) {
            pending = null
        }
    }

    fun onPlaybackReady(readyContentId: String, store: AnimeAudioPreferenceStore): String? {
        val current = pending ?: return null
        if (current.contentId != readyContentId) return null
        pending = null
        store.setDefaultAudio(current.audio)
        return current.audio
    }

    fun onPlaybackFailed(failedContentId: String) {
        if (pending?.contentId == failedContentId) {
            pending = null
        }
    }

    fun hasPendingChoiceFor(contentId: String): Boolean = pending?.contentId == contentId
}
