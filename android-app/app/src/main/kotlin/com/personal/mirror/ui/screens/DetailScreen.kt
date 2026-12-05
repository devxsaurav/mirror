package com.personal.mirror.ui.screens

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.LiveDownloadMetrics
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.NextEpisodeRef
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.findNextEpisodeInList
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.local.resolveSeriesPrimaryCta
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.DownloadStatusButton
import com.personal.mirror.ui.components.DownloadedBadgePill
import com.personal.mirror.ui.components.OttDotBadge
import com.personal.mirror.ui.components.PosterCard
import com.personal.mirror.ui.components.SessionExpiredDownloadBanner
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.downloadStatusInlineSummary
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.launch

typealias PlayRequest = com.personal.mirror.player.PlayRequest

internal fun resolveInitialSeason(
    seasons: List<SeasonInfo>,
    watchingSeasonId: String?,
    latestEpisodeSeasonId: String?,
    nextSeasonId: String? = null,
): SeasonInfo? {
    if (seasons.isEmpty()) return null
    val nextSeason = nextSeasonId?.takeIf { it.isNotEmpty() }
        ?.let { id -> seasons.firstOrNull { it.id == id } }
    if (nextSeason != null) return nextSeason

    val watching = watchingSeasonId?.takeIf { it.isNotEmpty() }
        ?.let { id -> seasons.firstOrNull { it.id == id } }
    if (watching != null) return watching

    val fromEpisodes = latestEpisodeSeasonId?.takeIf { it.isNotEmpty() }
        ?.let { id -> seasons.firstOrNull { it.id == id } }
    if (fromEpisodes != null) return fromEpisodes

    // Unwatched show: start from the first season (lowest season number).
    return seasons.minByOrNull { it.number } ?: seasons.first()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    ott: Ott,
    titleId: String,
    api: NetMirrorClient,
    local: LocalRepository,
    isBookmarked: Boolean,
    historyEntry: WatchHistoryEntry?,
    downloadsByKey: Map<String, DownloadEntry> = emptyMap(),
    liveMetrics: Map<String, LiveDownloadMetrics> = emptyMap(),
    onBack: () -> Unit,
    onToggleBookmark: (TitleDetail) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    isTvConnected: Boolean = false,
    onOpenCast: () -> Unit = {},
    onCastPlay: (PlayRequest) -> Unit = {},
    onOpenRelated: (Ott, String) -> Unit,
    onDownloadMovie: (TitleDetail) -> Unit = {},
    onDownloadEpisode: (TitleDetail, SeasonInfo, EpisodeItem) -> Unit = { _, _, _ -> },
    onDownloadSeason: (TitleDetail, SeasonInfo, List<EpisodeItem>) -> Unit = { _, _, _ -> },
    onPauseDownload: (DownloadEntry) -> Unit = {},
    onResumeDownload: (DownloadEntry) -> Unit = {},
    onManageDownload: (DownloadEntry) -> Unit = {},
    onOpenExternalDownload: (DownloadEntry) -> Unit = {},
) {
    var detail by remember(ott, titleId) { mutableStateOf<TitleDetail?>(null) }
    var loading by remember(ott, titleId) { mutableStateOf(true) }
    var error by remember(ott, titleId) { mutableStateOf<String?>(null) }

    var selectedSeason by remember(ott, titleId) { mutableStateOf<SeasonInfo?>(null) }
    var episodes by remember(ott, titleId) { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    var nextPage by remember(ott, titleId) { mutableStateOf<Int?>(null) }
    var loadingEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var resolvingNextEpisode by remember(ott, titleId) { mutableStateOf(false) }
    var seasonMenuOpen by remember { mutableStateOf(false) }
    var expandDesc by remember(ott, titleId) { mutableStateOf(false) }
    var episodeProgress by remember(ott, titleId) { mutableStateOf<Map<String, EpisodeProgressEntry>>(emptyMap()) }
    val scope = rememberCoroutineScope()

    fun fetchSeasonPageOne(season: SeasonInfo) {
        scope.launch {
            episodes = emptyList()
            nextPage = null
            loadingEpisodes = true
            runCatching { api.season(ott, season.id, page = 1) }
                .onSuccess { page ->
                    if (selectedSeason?.id == season.id) {
                        episodes = page.items
                        nextPage = page.nextPage
                    }
                }
            if (selectedSeason?.id == season.id) {
                loadingEpisodes = false
            }
        }
    }

    fun loadTitle() {
        scope.launch {
            loading = true
            error = null
            runCatching { api.title(ott, titleId) }
                .onSuccess { d ->
                    detail = d
                    val progMap = local.getEpisodeProgressMap(ott, d.id)
                    episodeProgress = progMap
                    if (d.isSeries) {
                        val activeHistory = historyEntry ?: local.historyFor(ott, d.id)
                        val completedHistory = activeHistory != null &&
                            TrackLogic.isCompleted(activeHistory.positionMs, activeHistory.durationMs)
                        val latestEpSeasonId = progMap.values.maxByOrNull { it.updatedAt }?.seasonId
                        val initialSeason = resolveInitialSeason(
                            seasons = d.seasons,
                            watchingSeasonId = activeHistory?.lastSeasonId,
                            latestEpisodeSeasonId = latestEpSeasonId,
                            nextSeasonId = if (completedHistory) activeHistory?.nextSeasonId else null,
                        )
                        selectedSeason = initialSeason
                        if (initialSeason != null && initialSeason.id == d.selectedSeasonId) {
                            episodes = d.episodes?.items.orEmpty()
                            nextPage = d.episodes?.nextPage
                        } else if (initialSeason != null) {
                            fetchSeasonPageOne(initialSeason)
                        }
                    }
                }
                .onFailure {
                    error = it.message ?: "Unable to load title details"
                }
            loading = false
        }
    }

    LaunchedEffect(ott, titleId, historyEntry?.updatedAt) {
        if (detail == null) {
            loadTitle()
        } else {
            episodeProgress = local.getEpisodeProgressMap(ott, detail!!.id)
        }
    }

    // Resolve and persist the next episode whenever the last watched episode is completed
    // (including across episode pagination or season boundaries) so the primary CTA never resets to E1.
    LaunchedEffect(
        detail?.id,
        selectedSeason?.id,
        episodes.size,
        loadingEpisodes,
        historyEntry?.lastContentId,
        historyEntry?.positionMs,
        historyEntry?.durationMs,
        historyEntry?.nextContentId,
        historyEntry?.seriesFinished,
    ) {
        val d = detail ?: return@LaunchedEffect
        val hist = historyEntry ?: return@LaunchedEffect
        if (!d.isSeries || !hist.isSeries || loadingEpisodes) return@LaunchedEffect
        if (!TrackLogic.isCompleted(hist.positionMs, hist.durationMs)) return@LaunchedEffect

        // If next episode is already known and lives in the currently selected season on a later page, auto-load pages.
        if (hist.nextContentId.isNotEmpty()) {
            val curSeason = selectedSeason
            if (
                curSeason != null &&
                curSeason.id == hist.nextSeasonId &&
                episodes.none { it.id == hist.nextContentId } &&
                nextPage != null
            ) {
                loadingEpisodes = true
                var loaded = episodes
                var pageToLoad = nextPage
                var guard = 0
                while (pageToLoad != null && loaded.none { it.id == hist.nextContentId } && guard < 10) {
                    val page = runCatching { api.season(ott, curSeason.id, page = pageToLoad) }.getOrNull() ?: break
                    if (page.items.isEmpty()) break
                    loaded = loaded + page.items
                    pageToLoad = page.nextPage
                    guard++
                }
                if (selectedSeason?.id == curSeason.id) {
                    episodes = loaded
                    nextPage = pageToLoad
                }
                loadingEpisodes = false
            }
            return@LaunchedEffect
        }

        if (hist.seriesFinished) return@LaunchedEffect

        resolvingNextEpisode = true
        try {
            val curSeason = selectedSeason
            if (curSeason != null && curSeason.id == hist.lastSeasonId) {
                var loaded = episodes
                var pageToLoad = nextPage
                var nextEp = findNextEpisodeInList(loaded, hist.lastContentId, hist.lastEpisodeNum)
                var guard = 0
                while (nextEp == null && pageToLoad != null && guard < 10) {
                    val page = runCatching { api.season(ott, curSeason.id, page = pageToLoad) }.getOrNull() ?: break
                    if (page.items.isEmpty()) break
                    loaded = loaded + page.items
                    pageToLoad = page.nextPage
                    nextEp = findNextEpisodeInList(loaded, hist.lastContentId, hist.lastEpisodeNum)
                    guard++
                }
                if (selectedSeason?.id == curSeason.id && loaded.size != episodes.size) {
                    episodes = loaded
                    nextPage = pageToLoad
                }
                if (nextEp != null) {
                    local.updateNextEpisodeAsync(
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = NextEpisodeRef(
                            contentId = nextEp.id,
                            seasonId = curSeason.id,
                            seasonNum = curSeason.number,
                            episodeNum = nextEp.num,
                            episodeTitle = nextEp.title,
                            stillUrl = nextEp.still,
                        ),
                        seriesFinished = false,
                    )
                    return@LaunchedEffect
                }

                // End of current season reached -> advance to the next season if available.
                val nextSeason = d.seasons
                    .filter { it.number > curSeason.number }
                    .minByOrNull { it.number }
                if (nextSeason != null) {
                    val nextPageOne = if (nextSeason.id == d.selectedSeasonId && d.episodes != null) {
                        d.episodes
                    } else {
                        runCatching { api.season(ott, nextSeason.id, page = 1) }.getOrNull()
                    }
                    val firstEp = nextPageOne?.items?.firstOrNull()
                    if (firstEp != null) {
                        local.updateNextEpisodeAsync(
                            ott = ott,
                            titleId = d.id,
                            expectedLastContentId = hist.lastContentId,
                            next = NextEpisodeRef(
                                contentId = firstEp.id,
                                seasonId = nextSeason.id,
                                seasonNum = nextSeason.number,
                                episodeNum = firstEp.num,
                                episodeTitle = firstEp.title,
                                stillUrl = firstEp.still,
                            ),
                            seriesFinished = false,
                        )
                        if (selectedSeason?.id == curSeason.id) {
                            selectedSeason = nextSeason
                            episodes = nextPageOne.items
                            nextPage = nextPageOne.nextPage
                        }
                    }
                } else {
                    local.updateNextEpisodeAsync(
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = null,
                        seriesFinished = true,
                    )
                }
            } else {
                when (
                    val res = resolveNextEpisodeFromApi(
                        api = api,
                        ott = ott,
                        titleId = d.id,
                        lastSeasonId = hist.lastSeasonId,
                        lastSeasonNum = hist.lastSeasonNum,
                        lastContentId = hist.lastContentId,
                        lastEpisodeNum = hist.lastEpisodeNum,
                    )
                ) {
                    is NextEpisodeResolution.Next -> local.updateNextEpisodeAsync(
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = res.ref,
                        seriesFinished = false,
                    )
                    NextEpisodeResolution.SeriesFinished -> local.updateNextEpisodeAsync(
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = null,
                        seriesFinished = true,
                    )
                    NextEpisodeResolution.Unknown -> Unit
                }
            }
        } finally {
            resolvingNextEpisode = false
        }
    }

    fun selectSeason(season: SeasonInfo) {
        if (selectedSeason?.id == season.id) return
        selectedSeason = season
        seasonMenuOpen = false
        fetchSeasonPageOne(season)
    }

    fun loadMoreEpisodes() {
        val season = selectedSeason ?: return
        val pageNum = nextPage ?: return
        if (loadingEpisodes) return
        scope.launch {
            loadingEpisodes = true
            runCatching { api.season(ott, season.id, page = pageNum) }
                .onSuccess { page ->
                    episodes = episodes + page.items
                    nextPage = page.nextPage
                }
            loadingEpisodes = false
        }
    }

    val listState = rememberLazyListState()
    val showStickyHeader by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 220
        }
    }
    val stickyAlpha by animateFloatAsState(
        targetValue = if (showStickyHeader && detail != null) 1f else 0f,
        animationSpec = tween(180),
        label = "detailStickyBar",
    )

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas),
    ) {
        when {
            loading -> {
                Column(modifier = Modifier.fillMaxSize()) {
                    ShimmerBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp),
                        cornerRadius = 0.dp,
                    )
                    Column(
                        modifier = Modifier.padding(MirrorDimens.ScreenHorizontal),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        ShimmerBox(Modifier.width(220.dp).height(24.dp), 4.dp)
                        ShimmerBox(Modifier.width(140.dp).height(14.dp), 4.dp)
                        ShimmerBox(Modifier.fillMaxWidth().height(48.dp), 10.dp)
                        ShimmerBox(Modifier.fillMaxWidth().height(60.dp), 6.dp)
                    }
                }
            }

            error != null || detail == null -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    StateMessageBlock(
                        title = "Title unavailable",
                        subtitle = error ?: "Could not load metadata.",
                        actionLabel = "Retry",
                        onAction = { loadTitle() },
                    )
                }
            }

            else -> {
                val d = detail!!
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = 28.dp),
                ) {
                    // Backdrop header
                    item(key = "backdrop") {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(290.dp),
                        ) {
                            AsyncImage(
                                model = d.backdrop.ifEmpty { d.poster },
                                contentDescription = d.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color(0x880B0B0D),
                                            0.35f to Color.Transparent,
                                            0.75f to Color(0xCC0B0B0D),
                                            1f to MirrorColors.Canvas,
                                        ),
                                    ),
                            )
                        }
                    }

                    // Metadata & Primary CTAs
                    item(key = "meta") {
                        val movieDownload = if (!d.isSeries) {
                            downloadsByKey[DownloadEntry.downloadKey(d.ott, d.id)]
                        } else {
                            null
                        }
                        val movieMetrics = movieDownload?.let { liveMetrics[it.key] }
                        val downloadedEpCount = if (d.isSeries) {
                            downloadsByKey.values.count {
                                it.ott == d.ott && it.titleId == d.id && it.status == DownloadStatus.COMPLETED
                            }
                        } else {
                            0
                        }

                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MirrorDimens.ScreenHorizontal),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                OttDotBadge(ott = d.ott)
                                if (movieDownload?.status == DownloadStatus.COMPLETED) {
                                    DownloadedBadgePill(label = "Downloaded · ${movieDownload.qualityLabel}")
                                } else if (downloadedEpCount > 0) {
                                    DownloadedBadgePill(
                                        label = "$downloadedEpCount ep${if (downloadedEpCount == 1) "" else "s"} offline",
                                    )
                                }
                            }
                            Text(
                                text = d.title,
                                style = MaterialTheme.typography.headlineMedium,
                            )

                            val metaItems = listOfNotNull(
                                d.year.takeIf { it.isNotEmpty() },
                                d.rating.takeIf { it.isNotEmpty() },
                                d.runtime.takeIf { it.isNotEmpty() },
                                d.quality.takeIf { it.isNotEmpty() },
                            )
                            if (metaItems.isNotEmpty()) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    metaItems.forEachIndexed { idx, part ->
                                        if (idx > 0) {
                                            Text("·", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text(
                                            text = part,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = MirrorColors.TextSecondary,
                                            ),
                                        )
                                    }
                                }
                            }

                            // Primary Play / Resume / Up Next CTA + Bookmark
                            val canResumeMovie = !d.isSeries &&
                                historyEntry != null &&
                                historyEntry.positionMs > 5_000L &&
                                !TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)

                            val seriesCta = if (d.isSeries) {
                                resolveSeriesPrimaryCta(
                                    selectedSeason = selectedSeason,
                                    episodes = episodes,
                                    historyEntry = historyEntry,
                                    episodeProgress = episodeProgress,
                                    defaultStillUrl = d.backdrop,
                                )
                            } else {
                                null
                            }

                            val waitingNextResolution = d.isSeries &&
                                resolvingNextEpisode &&
                                historyEntry != null &&
                                TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs) &&
                                historyEntry.nextContentId.isEmpty()

                            val ctaText = when {
                                waitingNextResolution -> "Finding next episode…"
                                d.isSeries && seriesCta != null -> seriesCta.label
                                canResumeMovie -> "Resume (${TrackLogic.formatTimeMs(historyEntry!!.positionMs)})"
                                else -> "Play"
                            }

                            fun buildPrimaryPlayRequest(): PlayRequest? = if (d.isSeries) {
                                val target = seriesCta ?: return null
                                val matchingQueue = if (selectedSeason?.id == target.seasonId) {
                                    episodes
                                } else {
                                    emptyList()
                                }
                                PlayRequest(
                                    ott = d.ott,
                                    titleId = d.id,
                                    title = d.title,
                                    isSeries = true,
                                    poster = d.poster,
                                    backdrop = d.backdrop,
                                    contentId = target.contentId,
                                    seasonId = target.seasonId,
                                    seasonNum = target.seasonNum,
                                    episodeNum = target.episodeNum,
                                    episodeTitle = target.episodeTitle,
                                    stillUrl = target.stillUrl,
                                    startPositionMs = target.startPositionMs,
                                    queue = matchingQueue,
                                )
                            } else {
                                val startPos = if (canResumeMovie) historyEntry!!.positionMs else 0L
                                PlayRequest(
                                    ott = d.ott,
                                    titleId = d.id,
                                    title = d.title,
                                    isSeries = false,
                                    poster = d.poster,
                                    backdrop = d.backdrop,
                                    contentId = d.id,
                                    seasonId = "",
                                    seasonNum = 0,
                                    episodeNum = 0,
                                    episodeTitle = "",
                                    stillUrl = d.backdrop,
                                    startPositionMs = startPos,
                                )
                            }

                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Button(
                                    onClick = {
                                        buildPrimaryPlayRequest()?.let(onPlay)
                                    },
                                    enabled = !d.isSeries || (seriesCta != null && !waitingNextResolution),
                                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MirrorColors.ActionPrimaryBg,
                                        contentColor = MirrorColors.ActionPrimaryFg,
                                    ),
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PlayArrow,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = ctaText,
                                        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                                            color = MirrorColors.ActionPrimaryFg,
                                        ),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }

                                if (!d.isSeries) {
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                                            .background(
                                                if (movieDownload?.status == DownloadStatus.COMPLETED || movieDownload?.needsOtpVerification == true) MirrorColors.AccentMuted
                                                else MirrorColors.Surface2,
                                            )
                                            .border(
                                                0.75.dp,
                                                if (movieDownload?.status == DownloadStatus.COMPLETED || movieDownload?.needsOtpVerification == true) MirrorColors.Accent.copy(alpha = 0.6f)
                                                else MirrorColors.Hairline,
                                                RoundedCornerShape(MirrorDimens.ControlRadius),
                                            )
                                            .clickable {
                                                when (movieDownload?.status) {
                                                    null -> onDownloadMovie(d)
                                                    DownloadStatus.DOWNLOADING, DownloadStatus.RESOLVING, DownloadStatus.QUEUED ->
                                                        onPauseDownload(movieDownload)
                                                    DownloadStatus.PAUSED, DownloadStatus.WAITING_WIFI, DownloadStatus.WAITING_NETWORK, DownloadStatus.FAILED ->
                                                        onResumeDownload(movieDownload)
                                                    DownloadStatus.COMPLETED, DownloadStatus.MUXING ->
                                                        onManageDownload(movieDownload)
                                                }
                                            },
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        when {
                                            movieDownload?.needsOtpVerification == true -> Icon(
                                                imageVector = Icons.Rounded.Key,
                                                contentDescription = "Verify session to resume",
                                                tint = MirrorColors.Accent,
                                                modifier = Modifier.size(21.dp),
                                            )
                                            movieDownload == null -> Icon(
                                                imageVector = Icons.Rounded.Download,
                                                contentDescription = "Download movie",
                                                tint = MirrorColors.TextPrimary,
                                                modifier = Modifier.size(22.dp),
                                            )
                                            movieDownload.status == DownloadStatus.COMPLETED -> Icon(
                                                imageVector = Icons.Rounded.DownloadDone,
                                                contentDescription = "Downloaded",
                                                tint = MirrorColors.Accent,
                                                modifier = Modifier.size(22.dp),
                                            )
                                            movieDownload.status == DownloadStatus.DOWNLOADING || movieDownload.status == DownloadStatus.RESOLVING || movieDownload.status == DownloadStatus.MUXING -> {
                                                CircularProgressIndicator(
                                                    progress = { movieDownload.progressFraction.coerceIn(0.05f, 0.99f) },
                                                    color = MirrorColors.Accent,
                                                    trackColor = MirrorColors.Surface3,
                                                    strokeWidth = 2.5.dp,
                                                    modifier = Modifier.size(26.dp),
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.Pause,
                                                    contentDescription = "Pause download",
                                                    tint = MirrorColors.TextPrimary,
                                                    modifier = Modifier.size(13.dp),
                                                )
                                            }
                                            movieDownload.status == DownloadStatus.FAILED -> Icon(
                                                imageVector = Icons.Rounded.Refresh,
                                                contentDescription = "Retry download",
                                                tint = MirrorColors.Danger,
                                                modifier = Modifier.size(21.dp),
                                            )
                                            else -> Icon(
                                                imageVector = Icons.Rounded.PlayArrow,
                                                contentDescription = "Resume download",
                                                tint = MirrorColors.Accent,
                                                modifier = Modifier.size(22.dp),
                                            )
                                        }
                                    }
                                }

                                // Play on Mirror TV button
                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                                        .background(if (isTvConnected) MirrorColors.AccentMuted else MirrorColors.Surface2)
                                        .border(
                                            0.75.dp,
                                            if (isTvConnected) MirrorColors.Accent.copy(alpha = 0.7f) else MirrorColors.Hairline,
                                            RoundedCornerShape(MirrorDimens.ControlRadius),
                                        )
                                        .clickable(enabled = !d.isSeries || (seriesCta != null && !waitingNextResolution)) {
                                            buildPrimaryPlayRequest()?.let(onCastPlay)
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isTvConnected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                                        contentDescription = "Play on Mirror TV",
                                        tint = if (isTvConnected) MirrorColors.Accent else MirrorColors.TextPrimary,
                                        modifier = Modifier.size(21.dp),
                                    )
                                }

                                Box(
                                    modifier = Modifier
                                        .size(48.dp)
                                        .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                                        .background(MirrorColors.Surface2)
                                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius))
                                        .clickable { onToggleBookmark(d) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(
                                        imageVector = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                        contentDescription = if (isBookmarked) "Remove bookmark" else "Bookmark",
                                        tint = if (isBookmarked) MirrorColors.Accent else MirrorColors.TextPrimary,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }

                            // Inline Movie Download Status Strip
                            if (movieDownload != null) {
                                MovieDownloadStatusStrip(
                                    entry = movieDownload,
                                    metrics = movieMetrics,
                                    onPause = { onPauseDownload(movieDownload) },
                                    onResume = { onResumeDownload(movieDownload) },
                                    onOpenExternal = { onOpenExternalDownload(movieDownload) },
                                    onManage = { onManageDownload(movieDownload) },
                                )
                            }

                            // Synopsis
                            if (d.desc.isNotEmpty()) {
                                var descOverflows by remember(d.id, d.desc) { mutableStateOf(false) }
                                Column(
                                    modifier = Modifier
                                        .padding(top = 4.dp)
                                        .animateContentSize(tween(180))
                                        .then(
                                            if (descOverflows || expandDesc) {
                                                Modifier.clickable { expandDesc = !expandDesc }
                                            } else {
                                                Modifier
                                            },
                                        ),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        text = d.desc,
                                        style = MaterialTheme.typography.bodyMedium.copy(
                                            color = MirrorColors.TextPrimary.copy(alpha = 0.85f),
                                        ),
                                        maxLines = if (expandDesc) Int.MAX_VALUE else 3,
                                        overflow = TextOverflow.Ellipsis,
                                        onTextLayout = { layout ->
                                            if (!expandDesc) descOverflows = layout.hasVisualOverflow
                                        },
                                    )
                                    if (descOverflows || expandDesc) {
                                        Text(
                                            text = if (expandDesc) "Show less" else "Read more",
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = MirrorColors.Accent,
                                                fontWeight = FontWeight.SemiBold,
                                            ),
                                        )
                                    }
                                }
                            }

                            // Audio languages
                            if (d.langs.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    d.langs.forEach { lang ->
                                        Text(
                                            text = lang.label,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = MirrorColors.TextSecondary,
                                            ),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(MirrorColors.Surface1)
                                                .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 8.dp, vertical = 4.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Season picker + Download Season + Episodes (for series)
                    if (d.isSeries && d.seasons.isNotEmpty()) {
                        item(key = "season_header") {
                            val curSeason = selectedSeason
                            val seasonDownloads = remember(downloadsByKey, d.ott, d.id, curSeason?.id, episodes) {
                                val epIds = episodes.map { it.id }.toSet()
                                downloadsByKey.values.filter {
                                    it.ott == d.ott &&
                                        it.titleId == d.id &&
                                        (it.seasonId == curSeason?.id || it.contentId in epIds)
                                }
                            }
                            val seasonCompletedCount = seasonDownloads.count { it.status == DownloadStatus.COMPLETED }
                            val seasonActiveCount = seasonDownloads.count { it.status.isPendingOrActive }
                            val seasonOtpPaused = seasonDownloads.filter { it.needsOtpVerification }
                            val expectedEpCount = curSeason?.episodeCount?.takeIf { it > 0 } ?: episodes.size
                            val allSeasonDownloaded = expectedEpCount > 0 && seasonCompletedCount >= expectedEpCount && nextPage == null

                            Column(modifier = Modifier.fillMaxWidth()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MirrorDimens.ScreenHorizontal)
                                    .padding(top = 22.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Episodes", style = MaterialTheme.typography.titleMedium)

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (curSeason != null) {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(
                                                    if (allSeasonDownloaded) MirrorColors.AccentMuted else MirrorColors.Surface2,
                                                )
                                                .border(
                                                    0.75.dp,
                                                    if (allSeasonDownloaded || seasonActiveCount > 0) MirrorColors.Accent.copy(alpha = 0.6f)
                                                    else MirrorColors.Hairline,
                                                    RoundedCornerShape(8.dp),
                                                )
                                                .clickable(enabled = !allSeasonDownloaded) {
                                                    onDownloadSeason(d, curSeason, episodes)
                                                }
                                                .padding(horizontal = 10.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                imageVector = if (allSeasonDownloaded) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                                contentDescription = "Download season",
                                                tint = if (allSeasonDownloaded || seasonActiveCount > 0) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                modifier = Modifier.size(15.dp),
                                            )
                                            val seasonDlLabel = when {
                                                allSeasonDownloaded -> "Saved"
                                                seasonActiveCount > 0 -> "$seasonCompletedCount/$expectedEpCount"
                                                seasonCompletedCount > 0 -> "Get Rest"
                                                else -> "Season"
                                            }
                                            Text(
                                                text = seasonDlLabel,
                                                style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                                    color = if (allSeasonDownloaded || seasonActiveCount > 0) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                ),
                                            )
                                        }
                                    }

                                    Box {
                                        Row(
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(8.dp))
                                                .background(MirrorColors.Surface2)
                                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(8.dp))
                                                .then(
                                                    if (d.seasons.size > 1) {
                                                        Modifier.clickable { seasonMenuOpen = true }
                                                    } else {
                                                        Modifier
                                                    },
                                                )
                                                .padding(horizontal = 12.dp, vertical = 7.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Text(
                                                text = selectedSeason?.label ?: "Season 1",
                                                style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
                                            )
                                            if (d.seasons.size > 1) {
                                                Icon(
                                                    imageVector = Icons.Rounded.ExpandMore,
                                                    contentDescription = "Select season",
                                                    tint = MirrorColors.TextSecondary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                        }

                                        DropdownMenu(
                                            expanded = seasonMenuOpen && d.seasons.size > 1,
                                            onDismissRequest = { seasonMenuOpen = false },
                                            containerColor = MirrorColors.Surface2,
                                        ) {
                                            d.seasons.forEach { season ->
                                                val suffix = if (season.episodeCount > 0) " (${season.episodeCount})" else ""
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = "${season.label}$suffix",
                                                            color = if (season.id == selectedSeason?.id) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                        )
                                                    },
                                                    onClick = { selectSeason(season) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                            if (seasonOtpPaused.isNotEmpty()) {
                                SessionExpiredDownloadBanner(
                                    pausedCount = seasonOtpPaused.size,
                                    onVerify = { onResumeDownload(seasonOtpPaused.first()) },
                                    modifier = Modifier
                                        .padding(horizontal = MirrorDimens.ScreenHorizontal)
                                        .padding(bottom = 10.dp),
                                )
                            }
                            }
                        }

                        if (loadingEpisodes && episodes.isEmpty()) {
                            item(key = "ep_loading") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    CircularProgressIndicator(
                                        color = MirrorColors.TextPrimary,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(22.dp),
                                    )
                                }
                            }
                        } else {
                            items(
                                items = episodes,
                                key = { "ep_${it.id}" },
                            ) { ep ->
                                val epDownload = downloadsByKey[DownloadEntry.downloadKey(d.ott, ep.id)]
                                val epMetrics = epDownload?.let { liveMetrics[it.key] }
                                EpisodeRowCard(
                                    episode = ep,
                                    progress = episodeProgress[ep.id],
                                    download = epDownload,
                                    downloadMetrics = epMetrics,
                                    onDownloadClick = {
                                        val season = selectedSeason ?: SeasonInfo("", 1, "Season 1", episodes.size)
                                        onDownloadEpisode(d, season, ep)
                                    },
                                    onPauseDownload = { epDownload?.let(onPauseDownload) },
                                    onResumeDownload = { epDownload?.let(onResumeDownload) },
                                    onManageDownload = { onManageDownload(it) },
                                    onCastClick = if (isTvConnected) {
                                        {
                                            val prog = episodeProgress[ep.id]
                                            val startPos = if (prog != null && !TrackLogic.isCompleted(prog.positionMs, prog.durationMs)) {
                                                prog.positionMs
                                            } else {
                                                0L
                                            }
                                            onCastPlay(
                                                PlayRequest(
                                                    ott = d.ott,
                                                    titleId = d.id,
                                                    title = d.title,
                                                    isSeries = true,
                                                    poster = d.poster,
                                                    backdrop = d.backdrop,
                                                    contentId = ep.id,
                                                    seasonId = selectedSeason?.id.orEmpty(),
                                                    seasonNum = selectedSeason?.number ?: 1,
                                                    episodeNum = ep.num,
                                                    episodeTitle = ep.title,
                                                    stillUrl = ep.still,
                                                    startPositionMs = startPos,
                                                    queue = episodes,
                                                ),
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onClick = {
                                        val prog = episodeProgress[ep.id]
                                        val startPos = if (prog != null && !TrackLogic.isCompleted(prog.positionMs, prog.durationMs)) {
                                            prog.positionMs
                                        } else {
                                            0L
                                        }
                                        onPlay(
                                            PlayRequest(
                                                ott = d.ott,
                                                titleId = d.id,
                                                title = d.title,
                                                isSeries = true,
                                                poster = d.poster,
                                                backdrop = d.backdrop,
                                                contentId = ep.id,
                                                seasonId = selectedSeason?.id.orEmpty(),
                                                seasonNum = selectedSeason?.number ?: 1,
                                                episodeNum = ep.num,
                                                episodeTitle = ep.title,
                                                stillUrl = ep.still,
                                                startPositionMs = startPos,
                                                queue = episodes,
                                            ),
                                        )
                                    },
                                )
                            }

                            if (nextPage != null) {
                                item(key = "load_more_ep") {
                                    OutlinedButton(
                                        onClick = { loadMoreEpisodes() },
                                        enabled = !loadingEpisodes,
                                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 10.dp)
                                            .height(44.dp),
                                    ) {
                                        if (loadingEpisodes) {
                                            CircularProgressIndicator(
                                                color = MirrorColors.TextPrimary,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        } else {
                                            Text("Load More Episodes", color = MirrorColors.TextPrimary)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // More Like This
                    if (d.suggest.isNotEmpty()) {
                        item(key = "more_like_this") {
                            Column(
                                modifier = Modifier
                                    .padding(top = 24.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = "More Like This",
                                    style = MaterialTheme.typography.titleMedium,
                                    modifier = Modifier.padding(horizontal = MirrorDimens.ScreenHorizontal),
                                )
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                                    horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
                                ) {
                                    items(
                                        items = d.suggest,
                                        key = { "sug_${it.id}" },
                                    ) { item ->
                                        PosterCard(
                                            imageUrl = item.poster,
                                            contentDescriptionText = "Related title",
                                            isPortrait = d.ott == Ott.HS,
                                            onClick = { onOpenRelated(item.ott, item.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    item(key = "nav_bar_spacer") {
                        Spacer(Modifier.navigationBarsPadding().height(8.dp))
                    }
                }
            }
        }

        // Collapsible sticky top bar + floating Back & Cast buttons
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .align(Alignment.TopStart),
        ) {
            if (stickyAlpha > 0.01f) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .alpha(stickyAlpha)
                        .background(MirrorColors.Canvas.copy(alpha = 0.94f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 66.dp, end = 66.dp, top = 8.dp, bottom = 8.dp)
                            .height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = detail?.title.orEmpty(),
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(if (showStickyHeader) Color.Transparent else Color(0xB80B0B0D))
                        .then(
                            if (showStickyHeader) Modifier
                            else Modifier.border(0.75.dp, MirrorColors.Hairline, CircleShape),
                        ),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                        contentDescription = "Back",
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(21.dp),
                    )
                }

                IconButton(
                    onClick = onOpenCast,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isTvConnected -> MirrorColors.AccentMuted
                                showStickyHeader -> Color.Transparent
                                else -> Color(0xB80B0B0D)
                            },
                        )
                        .then(
                            if (showStickyHeader && !isTvConnected) Modifier
                            else Modifier.border(
                                0.75.dp,
                                if (isTvConnected) MirrorColors.Accent else MirrorColors.Hairline,
                                CircleShape,
                            ),
                        ),
                ) {
                    Icon(
                        imageVector = if (isTvConnected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                        contentDescription = "Mirror TV Remote",
                        tint = if (isTvConnected) MirrorColors.Accent else MirrorColors.TextPrimary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun MovieDownloadStatusStrip(
    entry: DownloadEntry,
    metrics: LiveDownloadMetrics?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onOpenExternal: () -> Unit,
    onManage: () -> Unit,
) {
    val isActive = entry.status.isActive
    val needsOtp = entry.needsOtpVerification
    val statusText = downloadStatusInlineSummary(entry, metrics)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (needsOtp) MirrorColors.AccentMuted else MirrorColors.Surface1)
            .border(
                0.75.dp,
                if (needsOtp) MirrorColors.Accent.copy(alpha = 0.55f) else MirrorColors.Hairline,
                RoundedCornerShape(10.dp),
            )
            .clickable(onClick = if (needsOtp) onResume else onManage)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                        color = when {
                            needsOtp -> MirrorColors.Accent
                            entry.status == DownloadStatus.FAILED -> MirrorColors.Danger
                            entry.status == DownloadStatus.COMPLETED || isActive -> MirrorColors.Accent
                            else -> MirrorColors.TextPrimary
                        },
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (entry.status == DownloadStatus.COMPLETED && entry.publicFilePath.isNotBlank()) {
                    Text(
                        text = entry.publicFilePath,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                when {
                    needsOtp -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(44.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = "Verify session to resume",
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status == DownloadStatus.COMPLETED && entry.isMp4 -> {
                        IconButton(onClick = onOpenExternal, modifier = Modifier.size(44.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Open in external player",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status.isPendingOrActive && entry.status != DownloadStatus.MUXING -> {
                        IconButton(onClick = onPause, modifier = Modifier.size(44.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status.isResumable -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(44.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume",
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
        if (entry.status != DownloadStatus.COMPLETED) {
            LinearProgressIndicator(
                progress = { entry.progressFraction.coerceIn(0f, 1f) },
                color = if (entry.status == DownloadStatus.FAILED && !needsOtp) MirrorColors.Danger else MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(CircleShape),
            )
        }
    }
}

@Composable
private fun EpisodeRowCard(
    episode: EpisodeItem,
    progress: EpisodeProgressEntry?,
    download: DownloadEntry?,
    downloadMetrics: LiveDownloadMetrics?,
    onDownloadClick: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onManageDownload: (DownloadEntry) -> Unit,
    onCastClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val frac = if (progress != null) TrackLogic.progressFraction(progress.positionMs, progress.durationMs) else 0f
    val watched = progress != null && TrackLogic.isCompleted(progress.positionMs, progress.durationMs)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(126.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(6.dp))
                    .background(MirrorColors.Surface2),
            ) {
                AsyncImage(
                    model = episode.still,
                    contentDescription = episode.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xB00B0B0D)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                }
                if (frac > 0.01f) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(Color(0x44FFFFFF)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(frac)
                                .height(3.dp)
                                .background(if (watched) MirrorColors.TextSecondary else MirrorColors.Accent),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = if (episode.num > 0) "${episode.num}. ${episode.title}" else episode.title,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subParts = buildList {
                    if (episode.runtime.isNotEmpty()) add(episode.runtime)
                    if (watched) {
                        add("Watched")
                    } else if (progress != null && progress.positionMs > 5_000L) {
                        add("${TrackLogic.formatTimeMs(progress.positionMs)} watched")
                    }
                }
                if (subParts.isNotEmpty()) {
                    Text(
                        text = subParts.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = if (watched) MirrorColors.Accent else MirrorColors.TextSecondary,
                        ),
                    )
                }
                if (download != null) {
                    val dlColor = when {
                        download.needsOtpVerification -> MirrorColors.Accent
                        download.status == DownloadStatus.FAILED -> MirrorColors.Danger
                        download.status == DownloadStatus.COMPLETED || download.status.isActive -> MirrorColors.Accent
                        else -> MirrorColors.TextSecondary
                    }
                    Text(
                        text = downloadStatusInlineSummary(download, downloadMetrics),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(color = dlColor),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = if (download.needsOtpVerification) {
                            Modifier.clickable(onClick = onResumeDownload)
                        } else {
                            Modifier
                        },
                    )
                }
            }

            if (onCastClick != null) {
                IconButton(onClick = onCastClick, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.CastConnected,
                        contentDescription = "Play episode on TV",
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            DownloadStatusButton(
                entry = download,
                metrics = downloadMetrics,
                onStartDownload = onDownloadClick,
                onPause = onPauseDownload,
                onResume = onResumeDownload,
                onManage = onManageDownload,
            )
        }
        if (episode.desc.isNotEmpty()) {
            Text(
                text = episode.desc,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
