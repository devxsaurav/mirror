package com.personal.mirror.data.mal

import com.personal.mirror.data.local.BookmarkEntry

/**
 * Watch statuses parsed from an official MyAnimeList anime export XML file.
 */
enum class MalWatchStatus(val code: String, val label: String) {
    PLAN_TO_WATCH("plan_to_watch", "Plan to Watch"),
    WATCHING("watching", "Watching"),
    COMPLETED("completed", "Completed"),
    ON_HOLD("on_hold", "On-Hold"),
    DROPPED("dropped", "Dropped"),
    OTHER("other", "Other");

    companion object {
        fun fromMalRaw(raw: String): MalWatchStatus {
            val normalized = raw.trim().lowercase()
            return when (normalized) {
                "plan to watch", "plan_to_watch", "6" -> PLAN_TO_WATCH
                "watching", "1" -> WATCHING
                "completed", "2" -> COMPLETED
                "on-hold", "on hold", "on_hold", "3" -> ON_HOLD
                "dropped", "4" -> DROPPED
                else -> OTHER
            }
        }

        fun fromStorageCode(code: String): MalWatchStatus = when (code.trim().lowercase()) {
            "watching" -> WATCHING
            "completed" -> COMPLETED
            "plan_to_watch" -> PLAN_TO_WATCH
            "on_hold" -> ON_HOLD
            "dropped" -> DROPPED
            else -> OTHER
        }
    }
}

/**
 * Minimal non-personal anime row extracted from an official MyAnimeList XML export.
 * Personal metadata (usernames, user IDs, comments, tags) is intentionally omitted.
 */
data class MalExportEntry(
    val malId: Int,
    val title: String,
    val seriesType: String,
    val totalEpisodes: Int,
    val watchedEpisodes: Int,
    val status: MalWatchStatus,
    val score: Int = 0,
)

/**
 * Result of locally parsing a user-selected MyAnimeList anime export XML or XML.gz file.
 */
data class MalParseResult(
    val entries: List<MalExportEntry>,
    val duplicateMalIdCount: Int = 0,
    val invalidRowCount: Int = 0,
    val wasGzipped: Boolean = false,
)

sealed class MalExportException(message: String) : Exception(message) {
    class FileTooLarge(message: String) : MalExportException(message)
    class UnsafeXml(message: String) : MalExportException(message)
    class UnsupportedExportType(message: String) : MalExportException(message)
    class InvalidFormat(message: String) : MalExportException(message)
    class TooManyEntries(message: String) : MalExportException(message)
}

/**
 * Canonical AniList metadata resolved for a MAL anime ID via batched `idMal_in` GraphQL queries.
 */
data class AniListMalMatch(
    val anilistId: Int,
    val malId: Int,
    val title: String,
    val coverImage: String,
    val bannerImage: String,
    val format: String,
    val episodes: Int,
    val averageScore: Int,
    val year: String,
) {
    fun heroBackdrop(): String = bannerImage.ifBlank { coverImage }
    fun posterImage(): String = coverImage.ifBlank { bannerImage }
}

enum class MalSkipReason(val label: String, val retryable: Boolean) {
    NOT_FOUND_ON_ANILIST("Not found on AniList", retryable = false),
    LOOKUP_FAILED("AniList lookup failed", retryable = true),
}

data class MalSkippedItem(
    val entry: MalExportEntry,
    val reason: MalSkipReason,
)

data class MalMappingProgress(
    val processedCount: Int,
    val totalCount: Int,
    val currentBatch: Int,
    val totalBatches: Int,
    val rateLimitWaitSeconds: Int = 0,
) {
    val fraction: Float
        get() = if (totalCount <= 0) 0f else (processedCount.toFloat() / totalCount.toFloat()).coerceIn(0f, 1f)
}

data class MalMappingResult(
    val matchedByMalId: Map<Int, AniListMalMatch>,
    val skipped: List<MalSkippedItem>,
) {
    val retryableCount: Int
        get() = skipped.count { it.reason.retryable }
}

data class MalImportOptions(
    val includePlanToWatch: Boolean = true,
    val includeWatching: Boolean = true,
    val includeCompleted: Boolean = true,
)

/**
 * Local imported MAL entry persisted separately from Mirror's Watch History so
 * MAL episode counts never invent playback timestamps or overwrite local watch history.
 */
data class MalImportedEntry(
    val anilistId: String,
    val malId: Int,
    val title: String,
    val poster: String,
    val backdrop: String,
    val year: String,
    val rating: String,
    val status: MalWatchStatus,
    val watchedEpisodes: Int,
    val totalEpisodes: Int,
    val malScore: Int,
    val importedAt: Long,
) {
    fun episodeProgressLabel(): String = when {
        totalEpisodes > 0 -> "Ep $watchedEpisodes / $totalEpisodes"
        watchedEpisodes > 0 -> "$watchedEpisodes ep${if (watchedEpisodes == 1) "" else "s"} watched"
        status == MalWatchStatus.COMPLETED -> "Completed"
        else -> "0 eps watched"
    }
}

/**
 * Preview plan computed before writing anything locally.
 */
data class MalImportPlan(
    val newBookmarks: List<BookmarkEntry>,
    val alreadyBookmarkedCount: Int,
    val newWatchingEntries: List<MalImportedEntry>,
    val updatedWatchingEntries: List<MalImportedEntry>,
    val unchangedWatchingCount: Int,
    val newCompletedEntries: List<MalImportedEntry>,
    val updatedCompletedEntries: List<MalImportedEntry>,
    val unchangedCompletedCount: Int,
    val ignoredOtherStatusCount: Int,
    val duplicateMalIdCount: Int,
    val duplicateAniListIdCount: Int,
    val invalidRowCount: Int,
    val skipped: List<MalSkippedItem>,
) {
    val totalPlanToWatchMatched: Int
        get() = newBookmarks.size + alreadyBookmarkedCount

    val totalWatchingMatched: Int
        get() = newWatchingEntries.size + updatedWatchingEntries.size + unchangedWatchingCount

    val totalCompletedMatched: Int
        get() = newCompletedEntries.size + updatedCompletedEntries.size + unchangedCompletedCount

    val totalMatchedCount: Int
        get() = totalPlanToWatchMatched + totalWatchingMatched + totalCompletedMatched

    val retryableSkippedCount: Int
        get() = skipped.count { it.reason.retryable }

    val unmatchedSkippedCount: Int
        get() = skipped.count { !it.reason.retryable }

    fun actionableCount(options: MalImportOptions): Int {
        var count = 0
        if (options.includePlanToWatch) count += newBookmarks.size
        if (options.includeWatching) count += newWatchingEntries.size + updatedWatchingEntries.size
        if (options.includeCompleted) count += newCompletedEntries.size + updatedCompletedEntries.size
        return count
    }

    fun previewSamples(options: MalImportOptions, limit: Int = 5): List<MalPreviewSample> = buildList {
        if (options.includePlanToWatch) {
            for (b in newBookmarks) {
                if (size >= limit) return@buildList
                add(MalPreviewSample(title = b.title, destination = "Watchlist", detail = "Plan to Watch"))
            }
        }
        if (options.includeWatching) {
            for (e in newWatchingEntries + updatedWatchingEntries) {
                if (size >= limit) return@buildList
                add(MalPreviewSample(title = e.title, destination = "MAL List", detail = "Watching · ${e.episodeProgressLabel()}"))
            }
        }
        if (options.includeCompleted) {
            for (e in newCompletedEntries + updatedCompletedEntries) {
                if (size >= limit) return@buildList
                add(MalPreviewSample(title = e.title, destination = "MAL List", detail = "Completed · ${e.episodeProgressLabel()}"))
            }
        }
    }
}

data class MalPreviewSample(
    val title: String,
    val destination: String,
    val detail: String,
)

data class MalImportExecutionSummary(
    val bookmarksAdded: Int,
    val alreadyBookmarked: Int,
    val importedAdded: Int,
    val importedUpdated: Int,
    val importedUnchanged: Int,
    val skipped: List<MalSkippedItem>,
) {
    val retryableSkippedCount: Int
        get() = skipped.count { it.reason.retryable }

    val hasImportedListChanges: Boolean
        get() = importedAdded > 0 || importedUpdated > 0
}

sealed class MalImportUiState {
    data class Intro(val errorMessage: String? = null) : MalImportUiState()

    data class Parsing(val message: String = "Reading export locally…") : MalImportUiState()

    data class Mapping(
        val progress: MalMappingProgress,
        val isRetrying: Boolean = false,
    ) : MalImportUiState()

    data class Preview(
        val plan: MalImportPlan,
        val options: MalImportOptions,
        val isApplying: Boolean = false,
        val errorMessage: String? = null,
    ) : MalImportUiState()

    data class Completed(
        val summary: MalImportExecutionSummary,
    ) : MalImportUiState()
}
