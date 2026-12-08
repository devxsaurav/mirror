package com.personal.mirror.widget

import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.player.TrackLogic
import kotlin.math.roundToInt

data class ContinueWatchingWidgetModel(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val subtitle: String,
    val metaLabel: String,
    val ctaLabel: String,
    val isUpNext: Boolean,
    val progressPercent: Int,
    val showProgress: Boolean,
    val isOffline: Boolean,
    val artworkUrl: String,
    val localArtworkPath: String,
)

data class QuickBarWidgetModel(
    val hasContinueWatching: Boolean,
    val completedDownloadCount: Int,
) {
    val downloadBadgeLabel: String
        get() = when {
            completedDownloadCount <= 0 -> ""
            completedDownloadCount > 9 -> "9+"
            else -> completedDownloadCount.toString()
        }
}

data class WatchlistWidgetRow(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val subtitle: String,
    val isContinueWatching: Boolean,
    val isUpNext: Boolean,
    val progressPercent: Int,
    val showProgress: Boolean,
    val isOffline: Boolean,
    val artworkUrl: String,
    val localArtworkPath: String,
)

sealed class WidgetAction {
    data class OpenTab(val tabKey: String) : WidgetAction()
    data class OpenDetail(val ott: Ott, val titleId: String) : WidgetAction()
    data class ResumeItem(val ott: Ott, val titleId: String) : WidgetAction()
    data object ResumeLatest : WidgetAction()
}

/**
 * Pure formatting, merging, deduplication, and intent-parsing logic for Mirror's home screen widgets.
 * Kept free of Android framework types so every edge case is verified in fast JVM unit tests.
 */
object WidgetDataFormatter {
    const val TAB_HOME = "home"
    const val TAB_SEARCH = "search"
    const val TAB_DOWNLOADS = "downloads"
    const val TAB_LIBRARY = "library"

    private val validTabs = setOf(TAB_HOME, TAB_SEARCH, TAB_DOWNLOADS, TAB_LIBRARY)

    fun clampProgressPercent(positionMs: Long, durationMs: Long): Int {
        if (durationMs <= 0L || positionMs <= 0L) return 0
        return ((positionMs.toDouble() / durationMs.toDouble()) * 100.0)
            .roundToInt()
            .coerceIn(0, 100)
    }

    fun targetContentIdForOffline(entry: WatchHistoryEntry): String =
        if (
            entry.isSeries &&
            TrackLogic.isCompleted(entry.positionMs, entry.durationMs) &&
            entry.nextContentId.isNotEmpty()
        ) {
            entry.nextContentId
        } else {
            entry.lastContentId
        }

    fun formatContinueWatching(
        history: List<WatchHistoryEntry>,
        downloads: List<DownloadEntry>,
    ): ContinueWatchingWidgetModel? {
        val top = history
            .asSequence()
            .filter { isContinueWatchingVisible(it) }
            .sortedByDescending { it.updatedAt }
            .firstOrNull()
            ?: return null

        val completedDownloads = downloads.filter { it.status == DownloadStatus.COMPLETED }
        val targetContentId = targetContentIdForOffline(top)
        val matchedDownload = completedDownloads.firstOrNull {
            it.ott == top.ott && it.contentId == targetContentId
        }
        val fallbackLocalPoster = matchedDownload?.localPosterPath?.trim().orEmpty().ifBlank {
            completedDownloads
                .firstOrNull { it.ott == top.ott && it.titleId == top.titleId && it.localPosterPath.isNotBlank() }
                ?.localPosterPath
                ?.trim()
                .orEmpty()
        }

        val isUpNext = top.isSeries && TrackLogic.isCompleted(top.positionMs, top.durationMs)
        val subtitle = formatHistorySubtitle(top, isUpNext)
        val metaLabel = if (isUpNext) "" else TrackLogic.remainingLabel(top.positionMs, top.durationMs)
        val showProgress = !isUpNext && top.durationMs > 0L
        val progressPercent = if (showProgress) clampProgressPercent(top.positionMs, top.durationMs) else 0
        val ctaLabel = if (isUpNext) "Play Next" else "Resume"
        val artworkUrl = if (isUpNext && top.nextStillUrl.isNotBlank()) {
            top.nextStillUrl
        } else {
            top.backdrop.ifBlank { top.poster }
        }

        return ContinueWatchingWidgetModel(
            ott = top.ott,
            titleId = top.titleId,
            title = top.title.ifBlank { "Untitled" },
            subtitle = subtitle,
            metaLabel = metaLabel,
            ctaLabel = ctaLabel,
            isUpNext = isUpNext,
            progressPercent = progressPercent,
            showProgress = showProgress,
            isOffline = matchedDownload != null,
            artworkUrl = artworkUrl,
            localArtworkPath = fallbackLocalPoster,
        )
    }

    fun formatQuickBar(
        history: List<WatchHistoryEntry>,
        downloads: List<DownloadEntry>,
    ): QuickBarWidgetModel = QuickBarWidgetModel(
        hasContinueWatching = history.any { isContinueWatchingVisible(it) },
        completedDownloadCount = downloads.count { it.status == DownloadStatus.COMPLETED },
    )

    fun buildWatchlistRows(
        history: List<WatchHistoryEntry>,
        bookmarks: List<BookmarkEntry>,
        downloads: List<DownloadEntry>,
        maxItems: Int = 20,
    ): List<WatchlistWidgetRow> {
        if (maxItems <= 0) return emptyList()
        val completedDownloads = downloads.filter { it.status == DownloadStatus.COMPLETED }
        val completedByKey = completedDownloads.associateBy { it.key }
        val completedByTitle = completedDownloads.groupBy { titleKey(it.ott, it.titleId) }

        val seenTitles = HashSet<String>()
        val rows = ArrayList<WatchlistWidgetRow>()

        // 1. Active Continue Watching items first (most recent first)
        val activeHistory = history
            .asSequence()
            .filter { isContinueWatchingVisible(it) }
            .sortedByDescending { it.updatedAt }

        for (entry in activeHistory) {
            if (rows.size >= maxItems) break
            val tKey = titleKey(entry.ott, entry.titleId)
            if (!seenTitles.add(tKey)) continue

            val isUpNext = entry.isSeries && TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
            val targetContentId = targetContentIdForOffline(entry)
            val matchedDownload = completedByKey[DownloadEntry.downloadKey(entry.ott, targetContentId)]
            val localArtwork = matchedDownload?.localPosterPath?.trim().orEmpty().ifBlank {
                completedByTitle[tKey]
                    ?.firstOrNull { it.localPosterPath.isNotBlank() }
                    ?.localPosterPath
                    ?.trim()
                    .orEmpty()
            }
            val showProgress = !isUpNext && entry.durationMs > 0L
            val artworkUrl = if (isUpNext && entry.nextStillUrl.isNotBlank()) {
                entry.nextStillUrl
            } else {
                entry.backdrop.ifBlank { entry.poster }
            }

            rows.add(
                WatchlistWidgetRow(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    title = entry.title.ifBlank { "Untitled" },
                    subtitle = formatHistorySubtitle(entry, isUpNext),
                    isContinueWatching = true,
                    isUpNext = isUpNext,
                    progressPercent = if (showProgress) clampProgressPercent(entry.positionMs, entry.durationMs) else 0,
                    showProgress = showProgress,
                    isOffline = matchedDownload != null,
                    artworkUrl = artworkUrl,
                    localArtworkPath = localArtwork,
                ),
            )
        }

        // 2. Recent Bookmarks (deduplicated against Continue Watching)
        val sortedBookmarks = bookmarks
            .asSequence()
            .sortedByDescending { it.addedAt }

        for (bookmark in sortedBookmarks) {
            if (rows.size >= maxItems) break
            val tKey = titleKey(bookmark.ott, bookmark.titleId)
            if (!seenTitles.add(tKey)) continue

            val titleDownloads = completedByTitle[tKey].orEmpty()
            val localArtwork = titleDownloads
                .firstOrNull { it.localPosterPath.isNotBlank() }
                ?.localPosterPath
                ?.trim()
                .orEmpty()
            val typeLabel = if (bookmark.isSeries) "Series" else "Movie"
            val subtitleParts = buildList {
                add(bookmark.ott.displayName)
                val cleanYear = bookmark.year.trim()
                if (cleanYear.isNotEmpty()) add(cleanYear)
                add(typeLabel)
            }

            rows.add(
                WatchlistWidgetRow(
                    ott = bookmark.ott,
                    titleId = bookmark.titleId,
                    title = bookmark.title.ifBlank { "Untitled" },
                    subtitle = subtitleParts.joinToString(" · "),
                    isContinueWatching = false,
                    isUpNext = false,
                    progressPercent = 0,
                    showProgress = false,
                    isOffline = titleDownloads.isNotEmpty(),
                    artworkUrl = bookmark.backdrop.ifBlank { bookmark.poster },
                    localArtworkPath = localArtwork,
                ),
            )
        }

        return rows
    }

    /**
     * Compact structural signature of widget-relevant fields so active download segment byte ticks
     * do not trigger redundant widget redraws.
     */
    fun snapshotSignature(
        history: List<WatchHistoryEntry>,
        bookmarks: List<BookmarkEntry>,
        downloads: List<DownloadEntry>,
    ): String {
        val sb = StringBuilder(256)
        sb.append("H:")
        history.asSequence()
            .filter { isContinueWatchingVisible(it) }
            .sortedByDescending { it.updatedAt }
            .take(20)
            .forEach { h ->
                val pct = clampProgressPercent(h.positionMs, h.durationMs)
                sb.append(h.ott.code).append(':').append(h.titleId)
                    .append(':').append(h.lastContentId)
                    .append(':').append(h.nextContentId)
                    .append(':').append(h.nextSeasonNum).append('x').append(h.nextEpisodeNum)
                    .append(':').append(pct)
                    .append(':').append(h.positionMs / 1000L)
                    .append(':').append(h.seriesFinished)
                    .append(';')
            }
        sb.append("|B:")
        bookmarks.asSequence()
            .sortedByDescending { it.addedAt }
            .take(20)
            .forEach { b ->
                sb.append(b.ott.code).append(':').append(b.titleId).append(';')
            }
        sb.append("|D:")
        downloads.asSequence()
            .filter { it.status == DownloadStatus.COMPLETED }
            .sortedBy { it.key }
            .forEach { d ->
                sb.append(d.key).append(':').append(d.localPosterPath.isNotBlank()).append(';')
            }
        return sb.toString()
    }

    fun parseWidgetAction(
        openTab: String? = null,
        detailOtt: String? = null,
        detailTitleId: String? = null,
        resumeOtt: String? = null,
        resumeTitleId: String? = null,
        resumeLatest: Boolean = false,
    ): WidgetAction? {
        val parsedResumeOtt = parseStrictOtt(resumeOtt)
        val cleanResumeTitleId = resumeTitleId?.trim().orEmpty()
        if (parsedResumeOtt != null && cleanResumeTitleId.isNotEmpty()) {
            return WidgetAction.ResumeItem(parsedResumeOtt, cleanResumeTitleId)
        }

        if (resumeLatest) {
            return WidgetAction.ResumeLatest
        }

        val parsedDetailOtt = parseStrictOtt(detailOtt)
        val cleanDetailTitleId = detailTitleId?.trim().orEmpty()
        if (parsedDetailOtt != null && cleanDetailTitleId.isNotEmpty()) {
            return WidgetAction.OpenDetail(parsedDetailOtt, cleanDetailTitleId)
        }

        val cleanTab = openTab?.trim()?.lowercase().orEmpty()
        if (cleanTab in validTabs) {
            return WidgetAction.OpenTab(cleanTab)
        }

        return null
    }

    private fun parseStrictOtt(code: String?): Ott? {
        val clean = code?.trim().orEmpty()
        if (clean.isEmpty()) return null
        return Ott.entries.firstOrNull { it.code.equals(clean, ignoreCase = true) }
    }

    private fun titleKey(ott: Ott, titleId: String): String = "${ott.code}:$titleId"

    private fun formatHistorySubtitle(entry: WatchHistoryEntry, isUpNext: Boolean): String = when {
        isUpNext && entry.nextEpisodeNum > 0 -> {
            val sTag = if (entry.nextSeasonNum > 0) "S${entry.nextSeasonNum} · " else ""
            "Up next · ${sTag}E${entry.nextEpisodeNum}"
        }
        isUpNext && entry.lastEpisodeNum > 0 -> {
            val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} · " else ""
            "Watched ${sTag}E${entry.lastEpisodeNum} · Up next"
        }
        isUpNext -> "Up next"
        entry.isSeries && entry.lastEpisodeNum > 0 -> {
            val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} · " else ""
            val epTag = "E${entry.lastEpisodeNum}"
            val posTag = if (entry.durationMs > 0L) {
                " · ${TrackLogic.formatTimeMs(entry.positionMs)}"
            } else {
                ""
            }
            "$sTag$epTag$posTag"
        }
        entry.durationMs > 0L -> {
            "${TrackLogic.formatTimeMs(entry.positionMs)} / ${TrackLogic.formatTimeMs(entry.durationMs)}"
        }
        else -> entry.ott.displayName
    }
}
