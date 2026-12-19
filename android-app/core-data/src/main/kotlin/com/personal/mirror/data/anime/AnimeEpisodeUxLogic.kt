package com.personal.mirror.data.anime

import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.PosterItem
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic
import java.util.Locale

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

    private val jumpPrefixRegex = Regex("""^(?:episode|ep\.?|#)\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val signedDigitsRegex = Regex("""^-?\d+$""")

    /**
     * Classifies an anime episode query input into:
     * - [EpisodeQueryIntent.Empty] when blank.
     * - [EpisodeQueryIntent.Jump] when formatted as an episode number (`"1011"`, `"#42"`, `"ep 12"`, `"-3"`, `"0"`).
     * - [EpisodeQueryIntent.Search] otherwise, for honest filtering within the currently loaded range.
     */
    fun parseEpisodeSearchOrJump(
        rawInput: String,
        releasedEpisodeCount: Int,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): EpisodeQueryIntent {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return EpisodeQueryIntent.Empty
        val candidate = jumpPrefixRegex.matchEntire(trimmed)?.groupValues?.get(1)?.trim() ?: trimmed
        if (signedDigitsRegex.matches(candidate)) {
            return EpisodeQueryIntent.Jump(
                validateEpisodeJump(candidate, releasedEpisodeCount, pageSize),
            )
        }
        return EpisodeQueryIntent.Search(trimmed)
    }

    fun filterLoadedEpisodes(episodes: List<EpisodeItem>, query: String): List<EpisodeItem> {
        val needle = query.trim().lowercase(Locale.US)
        if (needle.isEmpty()) return episodes
        return episodes.filter { ep ->
            ep.num.toString().contains(needle) ||
                ep.title.lowercase(Locale.US).contains(needle) ||
                ep.desc.lowercase(Locale.US).contains(needle)
        }
    }

    fun totalPagesForEpisodes(
        releasedEpisodeCount: Int,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): Int {
        val safeMax = releasedEpisodeCount.coerceAtMost(MAX_SUPPORTED_EPISODES)
        if (safeMax <= 0) return 0
        val safeSize = pageSize.coerceAtLeast(1)
        return ((safeMax - 1) / safeSize) + 1
    }

    /**
     * Builds HiAnime-style 50-episode range descriptors (e.g. `1–50`, `1001–1050`, `1101–1122`)
     * enriched strictly from local [episodeProgress] matching [activeSeasonId] so sub/dub state
     * remains isolated.
     */
    fun buildEpisodeRanges(
        releasedEpisodeCount: Int,
        activePage: Int,
        activeSeasonId: String,
        episodeProgress: Map<String, EpisodeProgressEntry>,
        currentEpisodeNum: Int? = null,
        pageSize: Int = AnimeService.PAGE_SIZE,
    ): List<EpisodeRangePage> {
        val safeMax = releasedEpisodeCount.coerceAtMost(MAX_SUPPORTED_EPISODES)
        if (safeMax <= 0) return emptyList()
        val safeSize = pageSize.coerceAtLeast(1)
        val totalPages = totalPagesForEpisodes(safeMax, safeSize)

        val scopedProgress = if (activeSeasonId.isNotBlank()) {
            episodeProgress.values.filter { it.seasonId == activeSeasonId }
        } else {
            episodeProgress.values.toList()
        }
        val watchedByPage = HashMap<Int, Int>()
        val inProgressPages = HashSet<Int>()
        for (entry in scopedProgress) {
            if (entry.episodeNum !in 1..safeMax) continue
            val page = pageForEpisode(entry.episodeNum, safeSize)
            if (TrackLogic.isCompleted(entry.positionMs, entry.durationMs)) {
                watchedByPage[page] = (watchedByPage[page] ?: 0) + 1
            } else if (entry.positionMs > 5_000L) {
                inProgressPages.add(page)
            }
        }

        val currentPage = currentEpisodeNum
            ?.takeIf { it in 1..safeMax }
            ?.let { pageForEpisode(it, safeSize) }

        return (1..totalPages).map { page ->
            val range = episodeRangeForPage(page, safeMax, safeSize)
            EpisodeRangePage(
                page = page,
                startEpisode = range.first,
                endEpisode = range.last,
                label = "${range.first}–${range.last}",
                watchedCount = watchedByPage[page] ?: 0,
                hasInProgress = page in inProgressPages,
                containsCurrent = page == currentPage,
                isActive = page == activePage,
            )
        }
    }

    fun resolveEpisodeVisualState(
        episode: EpisodeItem,
        progress: EpisodeProgressEntry?,
        currentContentId: String?,
        targetedEpisodeId: String?,
    ): EpisodeVisualState {
        val watched = progress != null && TrackLogic.isCompleted(progress.positionMs, progress.durationMs)
        val positionMs = progress?.positionMs ?: 0L
        val fraction = if (progress != null) TrackLogic.progressFraction(progress.positionMs, progress.durationMs) else 0f
        val inProgress = !watched && progress != null && positionMs > 5_000L
        return EpisodeVisualState(
            watched = watched,
            inProgress = inProgress,
            progressFraction = fraction,
            isCurrent = !currentContentId.isNullOrBlank() && episode.id == currentContentId,
            isTargeted = !targetedEpisodeId.isNullOrBlank() && episode.id == targetedEpisodeId,
            positionMs = positionMs,
        )
    }

    /**
     * Responsive tile column count for the compact numbered episode grid.
     * Guarantees 4-digit numbers fit without wrapping/clipping at large font scales
     * and preserves >= 48dp touch targets on small compact widths (320-374dp).
     */
    fun computeAnimeEpisodeGridColumns(
        availableWidthDp: Float,
        fontScale: Float,
        maxEpisodeNumber: Int,
    ): Int {
        val minTileWidth = when {
            maxEpisodeNumber >= 1000 -> 64f
            maxEpisodeNumber >= 100 -> 58f
            else -> 52f
        }
        val scaledMinWidth = minTileWidth * fontScale.coerceIn(1f, 1.8f).let { scale ->
            if (scale <= 1f) 1f else 1f + (scale - 1f) * 0.65f
        }
        val gap = 8f
        val raw = ((availableWidthDp + gap) / (scaledMinWidth + gap)).toInt()
        return raw.coerceIn(3, 8)
    }

    fun formatAnimeFormatLabel(raw: String): String = when (raw.trim().uppercase(Locale.US)) {
        "TV" -> "TV"
        "TV_SHORT" -> "TV Short"
        "OVA" -> "OVA"
        "ONA" -> "ONA"
        "MOVIE" -> "Movie"
        "SPECIAL" -> "Special"
        "MUSIC" -> "Music"
        else -> ""
    }

    fun formatAnimeStatusLabel(raw: String): String = when (raw.trim().uppercase(Locale.US)) {
        "RELEASING" -> "Airing"
        "FINISHED" -> "Completed"
        "NOT_YET_RELEASED" -> "Upcoming"
        "CANCELLED" -> "Cancelled"
        "HIATUS" -> "Hiatus"
        else -> ""
    }

    const val ANIME_FILTER_AIRING = "Airing"
    const val ANIME_FILTER_COMPLETED = "Completed"

    fun animeHomeFilterChips(feed: HomeFeed, maxGenres: Int = 8): List<String> {
        val seenIds = HashSet<String>()
        val genreCounts = LinkedHashMap<String, Int>()
        var hasAiring = false
        var hasCompleted = false
        for (row in feed.rows) {
            for (item in row.items) {
                if (!seenIds.add(item.id)) continue
                if (item.isAiring) hasAiring = true else if (item.status == "FINISHED") hasCompleted = true
                for (genre in item.genres) {
                    val clean = genre.trim()
                    if (clean.isNotEmpty()) {
                        genreCounts[clean] = (genreCounts[clean] ?: 0) + 1
                    }
                }
            }
        }
        val topGenres = genreCounts.entries
            .sortedByDescending { it.value }
            .take(maxGenres)
            .map { it.key }
        return buildList {
            if (hasAiring) add(ANIME_FILTER_AIRING)
            if (hasCompleted) add(ANIME_FILTER_COMPLETED)
            addAll(topGenres)
        }
    }

    fun filterAnimeHomeItems(feed: HomeFeed, activeFilter: String?): List<PosterItem> {
        val seenIds = HashSet<String>()
        val deduped = buildList {
            for (row in feed.rows) {
                for (item in row.items) {
                    if (seenIds.add(item.id)) add(item)
                }
            }
        }
        val filter = activeFilter?.trim().orEmpty()
        if (filter.isEmpty()) return deduped
        return when {
            filter.equals(ANIME_FILTER_AIRING, ignoreCase = true) ->
                deduped.filter { it.isAiring }
            filter.equals(ANIME_FILTER_COMPLETED, ignoreCase = true) ->
                deduped.filter { it.status == "FINISHED" }
            else ->
                deduped.filter { item -> item.genres.any { it.equals(filter, ignoreCase = true) } }
        }
    }

    /**
     * Exact LazyColumn item index for scrolling to [targetEpisodeId] inside either
     * Grid (chunked rows) or List episode rendering.
     */
    fun episodeLazyListIndex(
        headerItemCount: Int,
        episodes: List<EpisodeItem>,
        targetEpisodeId: String,
        isGrid: Boolean,
        gridColumns: Int,
    ): Int? {
        val idx = episodes.indexOfFirst { it.id == targetEpisodeId }
        if (idx < 0) return null
        return if (isGrid) {
            val cols = gridColumns.coerceAtLeast(1)
            headerItemCount + (idx / cols)
        } else {
            headerItemCount + idx
        }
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

sealed class EpisodeQueryIntent {
    data object Empty : EpisodeQueryIntent()
    data class Jump(val validation: EpisodeJumpValidation) : EpisodeQueryIntent()
    data class Search(val query: String) : EpisodeQueryIntent()
}

data class EpisodeRangePage(
    val page: Int,
    val startEpisode: Int,
    val endEpisode: Int,
    val label: String,
    val watchedCount: Int = 0,
    val hasInProgress: Boolean = false,
    val containsCurrent: Boolean = false,
    val isActive: Boolean = false,
)

data class EpisodeVisualState(
    val watched: Boolean,
    val inProgress: Boolean,
    val progressFraction: Float,
    val isCurrent: Boolean,
    val isTargeted: Boolean,
    val positionMs: Long,
)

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
