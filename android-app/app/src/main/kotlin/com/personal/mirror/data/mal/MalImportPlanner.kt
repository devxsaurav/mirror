package com.personal.mirror.data.mal

import com.personal.mirror.data.anime.AniListMetadataClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry

/**
 * Pure, deterministic planner that turns parsed MAL export entries + AniList `idMal_in` matches
 * into a previewable, deduplicated import plan:
 * - Plan to Watch -> Mirror Bookmarks (`Ott.ANIME`), deduplicated against existing bookmarks.
 * - Watching / Completed -> Local imported MAL list retaining MAL status and episode counts,
 *   never touching Mirror's Watch History or inventing playback timestamps.
 * - On-Hold / Dropped / Other -> Excluded and counted transparently.
 */
object MalImportPlanner {

    fun importableEntries(entries: List<MalExportEntry>): List<MalExportEntry> =
        entries.filter { isSupportedStatus(it.status) }

    fun isSupportedStatus(status: MalWatchStatus): Boolean =
        status == MalWatchStatus.PLAN_TO_WATCH ||
            status == MalWatchStatus.WATCHING ||
            status == MalWatchStatus.COMPLETED

    fun buildPlan(
        parseResult: MalParseResult,
        mappingResult: MalMappingResult,
        existingBookmarks: List<BookmarkEntry>,
        existingImported: List<MalImportedEntry>,
        nowMs: Long = System.currentTimeMillis(),
    ): MalImportPlan {
        val existingBookmarkIds = existingBookmarks
            .asSequence()
            .filter { it.ott == Ott.ANIME }
            .map { it.titleId }
            .toHashSet()
        val existingImportedById = existingImported.associateBy { it.anilistId }

        var ignoredOtherStatusCount = 0
        val supported = mutableListOf<MalExportEntry>()
        for (entry in parseResult.entries) {
            if (isSupportedStatus(entry.status)) {
                supported.add(entry)
            } else {
                ignoredOtherStatusCount++
            }
        }

        // Process Watching -> Completed -> Plan to Watch so if two distinct MAL IDs collapse to
        // one AniList ID, active progress takes deterministic precedence over Plan to Watch.
        val prioritized = supported.sortedBy { statusPriority(it.status) }

        val seenAniListIds = HashSet<String>(prioritized.size)
        var duplicateAniListIdCount = 0

        val newBookmarks = mutableListOf<BookmarkEntry>()
        var alreadyBookmarkedCount = 0

        val newWatching = mutableListOf<MalImportedEntry>()
        val updatedWatching = mutableListOf<MalImportedEntry>()
        var unchangedWatchingCount = 0

        val newCompleted = mutableListOf<MalImportedEntry>()
        val updatedCompleted = mutableListOf<MalImportedEntry>()
        var unchangedCompletedCount = 0

        var orderOffset = 0L

        for (entry in prioritized) {
            val match = mappingResult.matchedByMalId[entry.malId] ?: continue
            val anilistId = match.anilistId.toString()
            if (!seenAniListIds.add(anilistId)) {
                duplicateAniListIdCount++
                continue
            }

            val resolvedTitle = match.title.ifBlank { entry.title }
            val resolvedRating = AniListMetadataClient.formatScore(match.averageScore)
            val stamp = nowMs - orderOffset
            orderOffset++

            when (entry.status) {
                MalWatchStatus.PLAN_TO_WATCH -> {
                    if (anilistId in existingBookmarkIds) {
                        alreadyBookmarkedCount++
                    } else {
                        newBookmarks.add(
                            BookmarkEntry(
                                ott = Ott.ANIME,
                                titleId = anilistId,
                                title = resolvedTitle,
                                isSeries = true,
                                poster = match.posterImage(),
                                backdrop = match.heroBackdrop(),
                                year = match.year,
                                rating = resolvedRating,
                                addedAt = stamp,
                            ),
                        )
                    }
                }

                MalWatchStatus.WATCHING, MalWatchStatus.COMPLETED -> {
                    val totalEpisodes = if (match.episodes > 0) match.episodes else entry.totalEpisodes
                    val candidate = MalImportedEntry(
                        anilistId = anilistId,
                        malId = entry.malId,
                        title = resolvedTitle,
                        poster = match.posterImage(),
                        backdrop = match.heroBackdrop(),
                        year = match.year,
                        rating = resolvedRating,
                        status = entry.status,
                        watchedEpisodes = entry.watchedEpisodes.coerceAtLeast(0),
                        totalEpisodes = totalEpisodes.coerceAtLeast(0),
                        malScore = entry.score.coerceIn(0, 10),
                        importedAt = stamp,
                    )
                    val existing = existingImportedById[anilistId]
                    val isUnchanged = existing != null &&
                        existing.status == candidate.status &&
                        existing.watchedEpisodes == candidate.watchedEpisodes &&
                        existing.totalEpisodes == candidate.totalEpisodes &&
                        existing.malScore == candidate.malScore

                    if (entry.status == MalWatchStatus.WATCHING) {
                        when {
                            existing == null -> newWatching.add(candidate)
                            isUnchanged -> unchangedWatchingCount++
                            else -> updatedWatching.add(candidate)
                        }
                    } else {
                        when {
                            existing == null -> newCompleted.add(candidate)
                            isUnchanged -> unchangedCompletedCount++
                            else -> updatedCompleted.add(candidate)
                        }
                    }
                }

                else -> Unit
            }
        }

        return MalImportPlan(
            newBookmarks = newBookmarks,
            alreadyBookmarkedCount = alreadyBookmarkedCount,
            newWatchingEntries = newWatching,
            updatedWatchingEntries = updatedWatching,
            unchangedWatchingCount = unchangedWatchingCount,
            newCompletedEntries = newCompleted,
            updatedCompletedEntries = updatedCompleted,
            unchangedCompletedCount = unchangedCompletedCount,
            ignoredOtherStatusCount = ignoredOtherStatusCount,
            duplicateMalIdCount = parseResult.duplicateMalIdCount,
            duplicateAniListIdCount = duplicateAniListIdCount,
            invalidRowCount = parseResult.invalidRowCount,
            skipped = mappingResult.skipped,
        )
    }

    /**
     * Merges a retry mapping pass (run only for previously failed MAL IDs) into the prior
     * [MalMappingResult] without discarding earlier matches or unrelated skipped entries.
     */
    fun mergeRetryMapping(
        previous: MalMappingResult,
        retried: MalMappingResult,
        retriedMalIds: Set<Int>,
    ): MalMappingResult {
        val mergedMatches = LinkedHashMap<Int, AniListMalMatch>(previous.matchedByMalId.size + retried.matchedByMalId.size)
        mergedMatches.putAll(previous.matchedByMalId)
        mergedMatches.putAll(retried.matchedByMalId)

        val retainedSkipped = previous.skipped.filterNot { it.entry.malId in retriedMalIds }
        val mergedSkipped = retainedSkipped + retried.skipped

        return MalMappingResult(
            matchedByMalId = mergedMatches,
            skipped = mergedSkipped,
        )
    }

    private fun statusPriority(status: MalWatchStatus): Int = when (status) {
        MalWatchStatus.WATCHING -> 0
        MalWatchStatus.COMPLETED -> 1
        MalWatchStatus.PLAN_TO_WATCH -> 2
        else -> 3
    }
}
