package com.personal.mirror.data.local

import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.player.TrackLogic

/**
 * Determines whether a watch-history entry should appear in Home's Continue Watching rail.
 * - Movies remain visible until completed.
 * - Series remain visible both mid-episode AND after completing an episode (to surface "Up next"),
 *   leaving Continue Watching only once the entire series is marked [WatchHistoryEntry.seriesFinished].
 */
fun isContinueWatchingVisible(entry: WatchHistoryEntry): Boolean {
    if (entry.hiddenFromContinueWatching) return false
    val completed = TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
    if (!entry.isSeries) return !completed
    if (!completed) return true
    return !entry.seriesFinished
}

/**
 * Finds the episode immediately following [currentContentId] / [currentEpisodeNum] in [episodes].
 */
fun findNextEpisodeInList(
    episodes: List<EpisodeItem>,
    currentContentId: String,
    currentEpisodeNum: Int,
): EpisodeItem? {
    if (episodes.isEmpty()) return null
    if (currentContentId.isNotEmpty()) {
        val idx = episodes.indexOfFirst { it.id == currentContentId }
        if (idx >= 0) {
            return episodes.getOrNull(idx + 1)
        }
    }
    if (currentEpisodeNum > 0) {
        return episodes.firstOrNull { it.num > currentEpisodeNum }
    }
    return null
}

sealed class NextEpisodeResolution {
    data class Next(
        val ref: NextEpisodeRef,
        val queue: List<EpisodeItem>,
    ) : NextEpisodeResolution()

    data object SeriesFinished : NextEpisodeResolution()
    data object Unknown : NextEpisodeResolution()
}

/**
 * Resolves the next episode after a watched episode across pagination boundaries and seasons.
 */
suspend fun resolveNextEpisodeFromApi(
    api: NetMirrorClient,
    ott: Ott,
    titleId: String,
    lastSeasonId: String,
    lastSeasonNum: Int,
    lastContentId: String,
    lastEpisodeNum: Int,
): NextEpisodeResolution {
    val detail = runCatching { api.title(ott, titleId) }.getOrNull() ?: return NextEpisodeResolution.Unknown
    if (!detail.isSeries || detail.seasons.isEmpty()) return NextEpisodeResolution.Unknown

    val orderedSeasons = detail.seasons.sortedBy { it.number }
    val currentSeasonIdx = orderedSeasons.indexOfFirst { season ->
        lastSeasonId.isNotEmpty() && (season.id == lastSeasonId || season.editions.any { it.id == lastSeasonId })
    }.let { idx ->
        if (idx >= 0) idx
        else if (lastSeasonNum > 0) orderedSeasons.indexOfFirst { it.number == lastSeasonNum }
        else -1
    }
    if (currentSeasonIdx < 0) return NextEpisodeResolution.Unknown

    val currentSeason = orderedSeasons[currentSeasonIdx]
    val activeEdition = currentSeason.editions.firstOrNull { it.id == lastSeasonId }
    val effectiveCurrentSeasonId = activeEdition?.id ?: currentSeason.id
    val directStartPage = if (ott == Ott.ANIME && lastEpisodeNum > 0) {
        AnimeEpisodeUxLogic.pageForEpisode(lastEpisodeNum)
    } else {
        1
    }
    val firstPage = if (directStartPage == 1 && detail.selectedSeasonId == effectiveCurrentSeasonId && detail.episodes != null) {
        detail.episodes
    } else {
        runCatching { api.season(ott, effectiveCurrentSeasonId, page = directStartPage) }.getOrNull()
            ?: return NextEpisodeResolution.Unknown
    }

    val loaded = firstPage.items.toMutableList()
    var nextPageNum = firstPage.nextPage
    var pagesFetched = 1

    while (true) {
        val nextInSeason = findNextEpisodeInList(loaded, lastContentId, lastEpisodeNum)
        if (nextInSeason != null) {
            return NextEpisodeResolution.Next(
                ref = NextEpisodeRef(
                    contentId = nextInSeason.id,
                    seasonId = effectiveCurrentSeasonId,
                    seasonNum = currentSeason.number,
                    episodeNum = nextInSeason.num,
                    episodeTitle = nextInSeason.title,
                    stillUrl = nextInSeason.still,
                ),
                queue = loaded,
            )
        }
        val pageToLoad = nextPageNum ?: break
        if (pagesFetched >= 10) return NextEpisodeResolution.Unknown
        val page = runCatching { api.season(ott, effectiveCurrentSeasonId, page = pageToLoad) }.getOrNull()
            ?: return NextEpisodeResolution.Unknown
        if (page.items.isEmpty()) break
        loaded.addAll(page.items)
        nextPageNum = page.nextPage
        pagesFetched++
    }

    // Reached the end of currentSeason — advance to the next season if one exists (preserving edition such as sub/dub).
    val nextSeason = orderedSeasons.getOrNull(currentSeasonIdx + 1)
        ?: return NextEpisodeResolution.SeriesFinished
    val activeEditionCode = activeEdition?.code
    val nextSeasonId = if (!activeEditionCode.isNullOrEmpty()) {
        nextSeason.editions.firstOrNull { it.code == activeEditionCode }?.id ?: nextSeason.id
    } else {
        nextSeason.id
    }

    val nextSeasonPage = if (detail.selectedSeasonId == nextSeasonId && detail.episodes != null) {
        detail.episodes
    } else {
        runCatching { api.season(ott, nextSeasonId, page = 1) }.getOrNull()
            ?: return NextEpisodeResolution.Unknown
    }
    val firstEp = nextSeasonPage.items.firstOrNull() ?: return NextEpisodeResolution.Unknown
    return NextEpisodeResolution.Next(
        ref = NextEpisodeRef(
            contentId = firstEp.id,
            seasonId = nextSeasonId,
            seasonNum = nextSeason.number,
            episodeNum = firstEp.num,
            episodeTitle = firstEp.title,
            stillUrl = firstEp.still,
        ),
        queue = nextSeasonPage.items,
    )
}

/**
 * Loads all episode pages of [seasonId] needed to include [targetEpisodeId] (and its immediate follower).
 */
suspend fun loadSeasonQueueContaining(
    api: NetMirrorClient,
    ott: Ott,
    seasonId: String,
    targetEpisodeId: String,
): List<EpisodeItem> {
    if (seasonId.isEmpty()) return emptyList()
    val startPage = if (ott == Ott.ANIME) {
        val parsedEp = runCatching { AnimeCanonicalId.parseEpisodeId(targetEpisodeId).episode }.getOrNull()
        if (parsedEp != null && parsedEp >= 1) AnimeEpisodeUxLogic.pageForEpisode(parsedEp) else 1
    } else {
        1
    }
    val firstPage = runCatching { api.season(ott, seasonId, page = startPage) }.getOrNull() ?: return emptyList()
    val loaded = firstPage.items.toMutableList()
    var nextPageNum = firstPage.nextPage
    var pagesFetched = 1

    while (nextPageNum != null && pagesFetched < 10) {
        val idx = loaded.indexOfFirst { it.id == targetEpisodeId }
        // Keep loading if target episode hasn't appeared yet, or if it's the last item on the page so nextEpisode() works.
        if (idx >= 0 && idx + 1 < loaded.size) break
        val page = runCatching { api.season(ott, seasonId, page = nextPageNum) }.getOrNull() ?: break
        if (page.items.isEmpty()) break
        loaded.addAll(page.items)
        nextPageNum = page.nextPage
        pagesFetched++
    }
    return loaded
}

data class SeriesPrimaryCta(
    val label: String,
    val contentId: String,
    val seasonId: String,
    val seasonNum: Int,
    val episodeNum: Int,
    val episodeTitle: String,
    val stillUrl: String,
    val startPositionMs: Long,
)

/**
 * Computes the primary Play / Resume / Up Next CTA for a series on DetailScreen.
 * Ensures watching through S2 E6 suggests S2 E7 (or S3 E1) rather than resetting to E1.
 */
fun resolveSeriesPrimaryCta(
    selectedSeason: SeasonInfo?,
    episodes: List<EpisodeItem>,
    historyEntry: WatchHistoryEntry?,
    episodeProgress: Map<String, EpisodeProgressEntry>,
    defaultStillUrl: String,
    selectedSeasonId: String = selectedSeason?.id.orEmpty(),
): SeriesPrimaryCta? {
    val activeSeasonId = selectedSeasonId.ifEmpty { selectedSeason?.id.orEmpty() }
    val hasEditions = selectedSeason?.editions?.isNotEmpty() == true
    val historyMatchesActiveEdition = !hasEditions ||
        historyEntry == null ||
        historyEntry.lastSeasonId == activeSeasonId ||
        historyEntry.nextSeasonId == activeSeasonId

    // 1. Active history entry exists (for editioned anime, only resume when active edition matches)
    if (historyEntry != null && historyEntry.isSeries && historyMatchesActiveEdition) {
        val completed = TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)
        if (!completed && historyEntry.lastContentId.isNotEmpty() && (!hasEditions || historyEntry.lastSeasonId == activeSeasonId)) {
            val sNum = historyEntry.lastSeasonNum.coerceAtLeast(1)
            val eNum = historyEntry.lastEpisodeNum.coerceAtLeast(1)
            val resumePos = if (historyEntry.positionMs > 5_000L) historyEntry.positionMs else 0L
            val label = if (resumePos > 0L) {
                "Resume S$sNum · E$eNum (${TrackLogic.formatTimeMs(resumePos)})"
            } else {
                "Play S$sNum · E$eNum"
            }
            return SeriesPrimaryCta(
                label = label,
                contentId = historyEntry.lastContentId,
                seasonId = historyEntry.lastSeasonId,
                seasonNum = sNum,
                episodeNum = eNum,
                episodeTitle = historyEntry.lastEpisodeTitle,
                stillUrl = defaultStillUrl,
                startPositionMs = resumePos,
            )
        }

        // Last watched episode is completed -> point to next episode!
        if (completed) {
            if (historyEntry.nextContentId.isNotEmpty() && (!hasEditions || historyEntry.nextSeasonId == activeSeasonId)) {
                val nextProg = episodeProgress[historyEntry.nextContentId]
                val resumePos = if (
                    nextProg != null &&
                    nextProg.positionMs > 5_000L &&
                    !TrackLogic.isCompleted(nextProg.positionMs, nextProg.durationMs)
                ) {
                    nextProg.positionMs
                } else {
                    0L
                }
                val sNum = historyEntry.nextSeasonNum.coerceAtLeast(1)
                val eNum = historyEntry.nextEpisodeNum.coerceAtLeast(1)
                val label = if (resumePos > 0L) {
                    "Resume S$sNum · E$eNum (${TrackLogic.formatTimeMs(resumePos)})"
                } else {
                    "Play S$sNum · E$eNum"
                }
                return SeriesPrimaryCta(
                    label = label,
                    contentId = historyEntry.nextContentId,
                    seasonId = historyEntry.nextSeasonId,
                    seasonNum = sNum,
                    episodeNum = eNum,
                    episodeTitle = historyEntry.nextEpisodeTitle,
                    stillUrl = historyEntry.nextStillUrl.ifEmpty { defaultStillUrl },
                    startPositionMs = resumePos,
                )
            }

            // Same season loaded locally -> compute immediate next episode without waiting for network.
            if (selectedSeason != null && activeSeasonId == historyEntry.lastSeasonId) {
                val nextEp = findNextEpisodeInList(episodes, historyEntry.lastContentId, historyEntry.lastEpisodeNum)
                if (nextEp != null) {
                    val prog = episodeProgress[nextEp.id]
                    val resumePos = if (
                        prog != null &&
                        prog.positionMs > 5_000L &&
                        !TrackLogic.isCompleted(prog.positionMs, prog.durationMs)
                    ) {
                        prog.positionMs
                    } else {
                        0L
                    }
                    val sNum = selectedSeason.number.coerceAtLeast(1)
                    val eNum = nextEp.num.coerceAtLeast(1)
                    val label = if (resumePos > 0L) {
                        "Resume S$sNum · E$eNum (${TrackLogic.formatTimeMs(resumePos)})"
                    } else {
                        "Play S$sNum · E$eNum"
                    }
                    return SeriesPrimaryCta(
                        label = label,
                        contentId = nextEp.id,
                        seasonId = activeSeasonId,
                        seasonNum = sNum,
                        episodeNum = eNum,
                        episodeTitle = nextEp.title,
                        stillUrl = nextEp.still.ifEmpty { defaultStillUrl },
                        startPositionMs = resumePos,
                    )
                }
            }

            // Entire series finished -> explicit Watch Again CTA on current season's first episode.
            if (historyEntry.seriesFinished && episodes.isNotEmpty()) {
                val first = episodes.first()
                val sNum = selectedSeason?.number?.coerceAtLeast(1) ?: 1
                val eNum = first.num.coerceAtLeast(1)
                return SeriesPrimaryCta(
                    label = "Watch Again · S$sNum · E$eNum",
                    contentId = first.id,
                    seasonId = activeSeasonId,
                    seasonNum = sNum,
                    episodeNum = eNum,
                    episodeTitle = first.title,
                    stillUrl = first.still.ifEmpty { defaultStillUrl },
                    startPositionMs = 0L,
                )
            }
        }
    }

    // 2. Fallback to per-episode progress map (filtered to active edition for anime)
    val relevantProgress = if (hasEditions) {
        episodeProgress.values.filter { it.seasonId == activeSeasonId }
    } else {
        episodeProgress.values
    }
    if (relevantProgress.isNotEmpty()) {
        val latest = relevantProgress.maxByOrNull { it.updatedAt }
        if (latest != null) {
            val latestCompleted = TrackLogic.isCompleted(latest.positionMs, latest.durationMs)
            if (!latestCompleted) {
                val sNum = latest.seasonNum.coerceAtLeast(1)
                val eNum = latest.episodeNum.coerceAtLeast(1)
                val resumePos = if (latest.positionMs > 5_000L) latest.positionMs else 0L
                val label = if (resumePos > 0L) {
                    "Resume S$sNum · E$eNum (${TrackLogic.formatTimeMs(resumePos)})"
                } else {
                    "Play S$sNum · E$eNum"
                }
                return SeriesPrimaryCta(
                    label = label,
                    contentId = latest.episodeId,
                    seasonId = latest.seasonId,
                    seasonNum = sNum,
                    episodeNum = eNum,
                    episodeTitle = latest.episodeTitle,
                    stillUrl = latest.stillUrl.ifEmpty { defaultStillUrl },
                    startPositionMs = resumePos,
                )
            } else if (selectedSeason != null && activeSeasonId == latest.seasonId) {
                val nextEp = findNextEpisodeInList(episodes, latest.episodeId, latest.episodeNum)
                if (nextEp != null) {
                    val sNum = selectedSeason.number.coerceAtLeast(1)
                    val eNum = nextEp.num.coerceAtLeast(1)
                    return SeriesPrimaryCta(
                        label = "Play S$sNum · E$eNum",
                        contentId = nextEp.id,
                        seasonId = activeSeasonId,
                        seasonNum = sNum,
                        episodeNum = eNum,
                        episodeTitle = nextEp.title,
                        stillUrl = nextEp.still.ifEmpty { defaultStillUrl },
                        startPositionMs = 0L,
                    )
                }
            }
        }
    }

    // 3. Unwatched series (or fallback when next episode is unavailable): first unwatched / first episode.
    val first = episodes.firstOrNull() ?: return null
    val sNum = selectedSeason?.number?.coerceAtLeast(1) ?: 1
    val eNum = first.num.coerceAtLeast(1)
    val prog = episodeProgress[first.id]
    val resumePos = if (
        prog != null &&
        prog.positionMs > 5_000L &&
        !TrackLogic.isCompleted(prog.positionMs, prog.durationMs)
    ) {
        prog.positionMs
    } else {
        0L
    }
    return SeriesPrimaryCta(
        label = if (resumePos > 0L) "Resume S$sNum · E$eNum (${TrackLogic.formatTimeMs(resumePos)})" else "Play S$sNum · E$eNum",
        contentId = first.id,
        seasonId = activeSeasonId,
        seasonNum = sNum,
        episodeNum = eNum,
        episodeTitle = first.title,
        stillUrl = first.still.ifEmpty { defaultStillUrl },
        startPositionMs = resumePos,
    )
}
