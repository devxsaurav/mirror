package com.personal.mirror.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.MirrorApp
import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.anime.AnimePlaybackPrefs
import com.personal.mirror.data.anime.EpisodeJumpValidation
import com.personal.mirror.data.anime.EpisodeQueryIntent
import com.personal.mirror.data.anime.EpisodeRangePage
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.discovery.CastMember
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.LiveDownloadMetrics
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.NextEpisodeRef
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.findNextEpisodeInList
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.local.resolveSeriesPrimaryCta
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.AnimeArtwork
import com.personal.mirror.ui.components.AnimeEpisodeErrorCard
import com.personal.mirror.ui.components.AnimeEpisodeGridRow
import com.personal.mirror.ui.components.AnimeEpisodeGridShimmer
import com.personal.mirror.ui.components.AnimeEpisodeHeaderRow
import com.personal.mirror.ui.components.AnimeEpisodePaginationFooter
import com.personal.mirror.ui.components.AnimeEpisodeRangeBar
import com.personal.mirror.ui.components.AnimeEpisodeRangePickerSheet
import com.personal.mirror.ui.components.AnimeEpisodeSearchJumpBar
import com.personal.mirror.ui.components.AnimeEpisodeViewMode
import com.personal.mirror.ui.components.AnimeSeasonChipStrip
import com.personal.mirror.ui.components.AnimeTargetedEpisodeCard
import com.personal.mirror.ui.components.DownloadStatusButton
import com.personal.mirror.ui.components.DownloadedBadgePill
import com.personal.mirror.ui.components.MirrorImage
import com.personal.mirror.ui.components.OttDotBadge
import com.personal.mirror.ui.components.PosterCard
import com.personal.mirror.ui.components.ScaleProgressBar
import com.personal.mirror.ui.components.SessionExpiredDownloadBanner
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.TitleCastRow
import com.personal.mirror.ui.components.downloadStatusInlineSummary
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.components.sanitizeCastMembers
import com.personal.mirror.ui.discovery.MovieDiscoveryLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

typealias PlayRequest = com.personal.mirror.player.PlayRequest

internal fun resolveInitialSeason(
    seasons: List<SeasonInfo>,
    watchingSeasonId: String?,
    latestEpisodeSeasonId: String?,
    nextSeasonId: String? = null,
): SeasonInfo? {
    if (seasons.isEmpty()) return null
    fun findMatching(id: String?): SeasonInfo? {
        val target = id?.takeIf { it.isNotEmpty() } ?: return null
        return seasons.firstOrNull { s -> s.id == target || s.editions.any { it.id == target } }
    }
    findMatching(nextSeasonId)?.let { return it }
    findMatching(watchingSeasonId)?.let { return it }
    findMatching(latestEpisodeSeasonId)?.let { return it }

    // Unwatched show: start from the first season (lowest season number).
    return seasons.minByOrNull { it.number } ?: seasons.first()
}

internal fun resolveInitialSeasonEditionId(
    season: SeasonInfo?,
    preferredIds: List<String?>,
): String {
    if (season == null) return ""
    if (season.editions.isEmpty()) return season.id
    for (candidate in preferredIds) {
        val clean = candidate?.takeIf { it.isNotEmpty() } ?: continue
        season.editions.firstOrNull { it.id == clean }?.let { return it.id }
    }
    return season.id
}

internal enum class EpisodeRequestKind {
    SEASON,
    RANGE,
    JUMP,
    LOAD_MORE,
    LOAD_EARLIER,
    AUTO_NEXT,
}

/**
 * Superseding generation guard for concurrent season, range, jump, and pagination requests.
 * Prevents stale successes, failures, or cancelled calls from mutating current UI state.
 */
internal class EpisodePageRequestGuard {
    data class Token(
        val id: Long,
        val seasonId: String,
        val page: Int,
        val kind: EpisodeRequestKind,
        val episodeNum: Int? = null,
    )

    private var seq = 0L
    private var active: Token? = null

    fun begin(
        seasonId: String,
        page: Int,
        kind: EpisodeRequestKind,
        episodeNum: Int? = null,
    ): Token {
        val token = Token(
            id = ++seq,
            seasonId = seasonId,
            page = page,
            kind = kind,
            episodeNum = episodeNum,
        )
        active = token
        return token
    }

    fun isInFlight(
        seasonId: String,
        page: Int,
        kind: EpisodeRequestKind,
        episodeNum: Int? = null,
    ): Boolean {
        val cur = active ?: return false
        return cur.seasonId == seasonId &&
            cur.page == page &&
            cur.kind == kind &&
            cur.episodeNum == episodeNum
    }

    fun hasActiveRequest(): Boolean = active != null

    fun isCurrent(token: Token, currentSeasonId: String): Boolean {
        val cur = active ?: return false
        return cur.id == token.id && token.seasonId == currentSeasonId
    }

    fun finish(token: Token) {
        if (active?.id == token.id) {
            active = null
        }
    }

    fun invalidate() {
        seq++
        active = null
    }

    suspend fun <T> execute(
        token: Token,
        currentSeasonId: () -> String,
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: (Throwable) -> Unit,
        onComplete: () -> Unit = {},
    ) {
        try {
            val value = block()
            val stillCurrent = isCurrent(token, currentSeasonId())
            finish(token)
            if (stillCurrent) {
                onSuccess(value)
                onComplete()
            }
        } catch (ce: CancellationException) {
            finish(token)
            throw ce
        } catch (err: Throwable) {
            val stillCurrent = isCurrent(token, currentSeasonId())
            finish(token)
            if (stillCurrent) {
                onFailure(err)
                onComplete()
            }
        }
    }
}

internal data class EpisodeScrollTarget(
    val index: Int,
    val expectedKey: Any,
)

/**
 * Resolves the LazyColumn item index and key to keep visible on numeric jump or grid selection.
 * For anime with a visible action card, always targets the action card (index 3) so jumps and
 * grid tile selections never scroll past Play/Cast/Download to a distant row.
 */
internal fun resolveEpisodeScrollTarget(
    isAnime: Boolean,
    targetedCardShown: Boolean,
    episodes: List<EpisodeItem>,
    targetEpisodeId: String,
    isGrid: Boolean,
    gridColumns: Int,
    hasLoadEarlierItem: Boolean,
    hasCastItem: Boolean = false,
): EpisodeScrollTarget? {
    val castOffset = if (hasCastItem) 1 else 0
    if (isAnime && targetedCardShown) {
        return EpisodeScrollTarget(
            index = 3 + castOffset,
            expectedKey = "anime_targeted_ep",
        )
    }
    val headerItems = 3 + castOffset + (if (isAnime && targetedCardShown) 1 else 0) + (if (!isAnime && hasLoadEarlierItem) 1 else 0)
    val idx = AnimeEpisodeUxLogic.episodeLazyListIndex(
        headerItemCount = headerItems,
        episodes = episodes,
        targetEpisodeId = targetEpisodeId,
        isGrid = isGrid,
        gridColumns = gridColumns,
    ) ?: return null
    val expectedKey = if (isGrid) {
        val epIdx = episodes.indexOfFirst { it.id == targetEpisodeId }
        val cols = gridColumns.coerceAtLeast(1)
        val rowStartIdx = (epIdx / cols) * cols
        "ep_grid_${episodes[rowStartIdx].id}"
    } else {
        "ep_$targetEpisodeId"
    }
    return EpisodeScrollTarget(index = idx, expectedKey = expectedKey)
}

private class EpisodeJobHolder {
    var job: Job? = null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DetailScreen(
    ott: Ott,
    titleId: String,
    api: NetMirrorClient,
    local: LocalRepository,
    prefs: AppPrefs = MirrorApp.instance.prefs,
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
    val context = LocalContext.current
    val focusManager = LocalFocusManager.current
    val animePrefs = remember(context) { AnimePlaybackPrefs.get(context) }
    val defaultAnimeAudio by animePrefs.defaultAudio.collectAsState()

    // Late next-episode lookups stay with the viewer who opened this title.
    val owner = remember(ott, titleId) { local.captureOwner() }
    var detail by remember(ott, titleId) { mutableStateOf<TitleDetail?>(null) }
    var imdbRating by remember(ott, titleId) { mutableStateOf<Double?>(null) }
    var castMembers by remember(ott, titleId) { mutableStateOf<List<CastMember>>(emptyList()) }
    val castStripOpen by prefs.castStripOpen.collectAsState()
    var loading by remember(ott, titleId) { mutableStateOf(true) }
    var error by remember(ott, titleId) { mutableStateOf<String?>(null) }

    var selectedSeason by remember(ott, titleId) { mutableStateOf<SeasonInfo?>(null) }
    var selectedSeasonId by remember(ott, titleId) { mutableStateOf("") }
    var animeAudioOverride by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var episodes by remember(ott, titleId) { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    var firstLoadedPage by remember(ott, titleId) { mutableIntStateOf(1) }
    var firstEpisodeOfSeason by remember(ott, titleId) { mutableStateOf<EpisodeItem?>(null) }
    var nextPage by remember(ott, titleId) { mutableStateOf<Int?>(null) }
    var loadingEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var loadingEarlierEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var resolvingNextEpisode by remember(ott, titleId) { mutableStateOf(false) }
    var seasonMenuOpen by remember { mutableStateOf(false) }
    var expandDesc by remember(ott, titleId) { mutableStateOf(false) }
    var episodeProgress by remember(ott, titleId) { mutableStateOf<Map<String, EpisodeProgressEntry>>(emptyMap()) }
    var jumpInput by remember(ott, titleId) { mutableStateOf("") }
    var episodeSearchQuery by remember(ott, titleId) { mutableStateOf("") }
    var jumpError by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var jumpingToEpisode by remember(ott, titleId) { mutableStateOf(false) }
    var episodesError by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var failedRangePage by remember(ott, titleId) { mutableIntStateOf(1) }
    var animeViewMode by remember(ott, titleId) { mutableStateOf(AnimeEpisodeViewMode.LIST) }
    var showRangePickerSheet by remember(ott, titleId) { mutableStateOf(false) }
    var highlightedEpisodeId by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var highlightedFromJump by remember(ott, titleId) { mutableStateOf(false) }
    var pendingScrollEpisodeId by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var scrollRequestSeq by remember(ott, titleId) { mutableIntStateOf(0) }
    var topOverlayHeightPx by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val episodeRequestGuard = remember(ott, titleId) { EpisodePageRequestGuard() }
    val episodeJobHolder = remember(ott, titleId) { EpisodeJobHolder() }

    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val fontScale = density.fontScale

    fun cancelActiveEpisodeRequest(clearError: Boolean = true) {
        episodeRequestGuard.invalidate()
        episodeJobHolder.job?.cancel()
        episodeJobHolder.job = null
        loadingEpisodes = false
        jumpingToEpisode = false
        loadingEarlierEpisodes = false
        if (clearError) {
            episodesError = null
            jumpError = null
        }
    }

    DisposableEffect(ott, titleId) {
        onDispose {
            episodeJobHolder.job?.cancel()
            episodeJobHolder.job = null
            episodeRequestGuard.invalidate()
        }
    }

    fun fetchSeasonPageOne(season: SeasonInfo, targetSeasonId: String = season.id) {
        episodeJobHolder.job?.cancel()
        val token = episodeRequestGuard.begin(targetSeasonId, page = 1, kind = EpisodeRequestKind.SEASON)
        episodes = emptyList()
        firstLoadedPage = 1
        firstEpisodeOfSeason = null
        nextPage = null
        highlightedEpisodeId = null
        highlightedFromJump = false
        pendingScrollEpisodeId = null
        jumpError = null
        episodesError = null
        failedRangePage = 1
        episodeSearchQuery = ""
        jumpingToEpisode = false
        loadingEarlierEpisodes = false
        loadingEpisodes = true
        episodeJobHolder.job = scope.launch {
            episodeRequestGuard.execute(
                token = token,
                currentSeasonId = { selectedSeasonId },
                block = { api.season(ott, targetSeasonId, page = 1) },
                onSuccess = { page ->
                    episodes = page.items
                    firstEpisodeOfSeason = page.items.firstOrNull()
                    firstLoadedPage = 1
                    nextPage = page.nextPage
                    episodesError = null
                },
                onFailure = { err ->
                    episodesError = friendlyErrorMessage(err.message, "Check your connection and try again.")
                    failedRangePage = 1
                },
                onComplete = {
                    loadingEpisodes = false
                },
            )
        }
    }

    fun loadAnimePage(targetPage: Int) {
        val targetSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }
        if (targetSeasonId.isBlank() || targetPage < 1) return
        if (episodeRequestGuard.isInFlight(targetSeasonId, targetPage, EpisodeRequestKind.RANGE)) return
        episodeJobHolder.job?.cancel()
        val token = episodeRequestGuard.begin(targetSeasonId, page = targetPage, kind = EpisodeRequestKind.RANGE)
        loadingEpisodes = true
        jumpingToEpisode = false
        loadingEarlierEpisodes = false
        episodesError = null
        jumpError = null
        episodeSearchQuery = ""
        highlightedEpisodeId = null
        highlightedFromJump = false
        pendingScrollEpisodeId = null
        failedRangePage = targetPage
        episodeJobHolder.job = scope.launch {
            episodeRequestGuard.execute(
                token = token,
                currentSeasonId = { selectedSeasonId },
                block = { api.season(ott, targetSeasonId, page = targetPage) },
                onSuccess = { page ->
                    episodes = page.items
                    firstLoadedPage = targetPage
                    if (targetPage == 1) {
                        firstEpisodeOfSeason = page.items.firstOrNull()
                    }
                    nextPage = page.nextPage
                    episodesError = null
                },
                onFailure = { err ->
                    episodes = emptyList()
                    episodesError = friendlyErrorMessage(err.message, "Check your connection and try again.")
                    failedRangePage = targetPage
                },
                onComplete = {
                    loadingEpisodes = false
                },
            )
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
                        val initialPair: Pair<SeasonInfo?, String> = if (d.ott == Ott.ANIME) {
                            AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
                                seasons = d.seasons,
                                historyEntry = activeHistory,
                                episodeProgress = progMap,
                                defaultAudio = defaultAnimeAudio,
                                detailSelectedSeasonId = d.selectedSeasonId,
                            ) ?: (null to "")
                        } else {
                            val completedHistory = activeHistory != null &&
                                TrackLogic.isCompleted(activeHistory.positionMs, activeHistory.durationMs)
                            val latestEpSeasonId = progMap.values.maxByOrNull { it.updatedAt }?.seasonId
                            val nextCandidateId = if (completedHistory) activeHistory?.nextSeasonId else null
                            val initialSeason = resolveInitialSeason(
                                seasons = d.seasons,
                                watchingSeasonId = activeHistory?.lastSeasonId,
                                latestEpisodeSeasonId = latestEpSeasonId,
                                nextSeasonId = nextCandidateId,
                            )
                            val initialEditionId = resolveInitialSeasonEditionId(
                                season = initialSeason,
                                preferredIds = listOf(nextCandidateId, activeHistory?.lastSeasonId, latestEpSeasonId, d.selectedSeasonId),
                            )
                            initialSeason to initialEditionId
                        }
                        val initialSeason = initialPair.first
                        val initialEditionId = initialPair.second
                        selectedSeason = initialSeason
                        selectedSeasonId = initialEditionId
                        firstLoadedPage = 1
                        highlightedEpisodeId = null
                        if (initialSeason != null && initialEditionId == d.selectedSeasonId && d.episodes != null) {
                            episodes = d.episodes!!.items
                            firstEpisodeOfSeason = d.episodes!!.items.firstOrNull()
                            nextPage = d.episodes!!.nextPage
                        } else if (
                            d.ott == Ott.ANIME &&
                            initialSeason != null &&
                            d.episodes != null &&
                            AnimeEpisodeUxLogic.seasonMatchesId(initialSeason, d.selectedSeasonId)
                        ) {
                            val targetAudio = AnimeCanonicalId.audioOf(initialEditionId) ?: defaultAnimeAudio
                            val remapped = AnimeEpisodeUxLogic.remapEpisodesToAudio(d.episodes!!.items, targetAudio)
                            episodes = remapped
                            firstEpisodeOfSeason = remapped.firstOrNull()
                            nextPage = d.episodes!!.nextPage
                        } else if (initialSeason != null) {
                            fetchSeasonPageOne(initialSeason, initialEditionId)
                        }
                    }
                }
                .onFailure {
                    error = it.message ?: "Unable to load title details"
                }
            loading = false
        }
    }

    LaunchedEffect(ott, titleId, historyEntry?.updatedAt, defaultAnimeAudio) {
        if (detail == null) {
            loadTitle()
        } else {
            val updatedProg = local.getEpisodeProgressMap(ott, detail!!.id)
            episodeProgress = updatedProg
            if (ott == Ott.ANIME) {
                val curSeason = selectedSeason
                if (curSeason != null && animeAudioOverride == null) {
                    val desiredSeasonId = AnimeEpisodeUxLogic.resolveActiveAnimeSeasonId(
                        season = curSeason,
                        historyEntry = historyEntry,
                        episodeProgress = updatedProg,
                        defaultAudio = defaultAnimeAudio,
                    )
                    if (desiredSeasonId.isNotBlank() && desiredSeasonId != selectedSeasonId) {
                        cancelActiveEpisodeRequest(clearError = false)
                        val desiredAudio = AnimeCanonicalId.audioOf(desiredSeasonId) ?: defaultAnimeAudio
                        selectedSeasonId = desiredSeasonId
                        episodes = AnimeEpisodeUxLogic.remapEpisodesToAudio(episodes, desiredAudio)
                        firstEpisodeOfSeason = firstEpisodeOfSeason?.let {
                            it.copy(id = AnimeCanonicalId.withAudio(it.id, desiredAudio))
                        }
                        highlightedEpisodeId = highlightedEpisodeId?.let {
                            AnimeCanonicalId.withAudio(it, desiredAudio)
                        }
                        pendingScrollEpisodeId = pendingScrollEpisodeId?.let {
                            AnimeCanonicalId.withAudio(it, desiredAudio)
                        }
                    }
                }
            }
        }
    }

    LaunchedEffect(detail?.ott, detail?.id, detail?.isSeries, detail?.imdbRating) {
        val current = detail ?: return@LaunchedEffect
        if (current.ott == Ott.ANIME) {
            imdbRating = null
            return@LaunchedEffect
        }
        val explicit = MovieDiscovery.explicitImdbRating(current)
        if (explicit != null) {
            imdbRating = explicit
            return@LaunchedEffect
        }
        imdbRating = MovieDiscovery.cachedImdbRating(current)
        val resolved = try {
            MovieDiscovery.imdbRating(current)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
        if (detail?.ott == current.ott && detail?.id == current.id) {
            imdbRating = resolved
        }
    }

    LaunchedEffect(detail?.ott, detail?.id, detail?.isSeries) {
        val current = detail ?: return@LaunchedEffect
        castMembers = emptyList()
        val resolved = try {
            MovieDiscovery.cast(current)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            emptyList()
        }
        if (detail?.ott == current.ott && detail?.id == current.id) {
            castMembers = sanitizeCastMembers(resolved)
        }
    }

    // Resolve and persist the next episode whenever the last watched episode is completed
    // (including across episode pagination or season boundaries) so the primary CTA never resets to E1.
    LaunchedEffect(
        detail?.id,
        selectedSeason?.id,
        selectedSeasonId,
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
        if (!d.isSeries || !hist.isSeries || loadingEpisodes || jumpingToEpisode || episodeRequestGuard.hasActiveRequest()) return@LaunchedEffect
        if (!TrackLogic.isCompleted(hist.positionMs, hist.durationMs)) return@LaunchedEffect
        val activeSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }

        // If next episode is already known and lives in the currently selected season on a later page, auto-load pages.
        if (hist.nextContentId.isNotEmpty()) {
            val curSeason = selectedSeason
            if (
                curSeason != null &&
                activeSeasonId == hist.nextSeasonId &&
                episodes.none { it.id == hist.nextContentId } &&
                (nextPage != null || ott == Ott.ANIME)
            ) {
                val targetPage = if (ott == Ott.ANIME && hist.nextEpisodeNum > 0) {
                    AnimeEpisodeUxLogic.pageForEpisode(hist.nextEpisodeNum)
                } else {
                    nextPage ?: 1
                }
                val token = episodeRequestGuard.begin(activeSeasonId, page = targetPage, kind = EpisodeRequestKind.AUTO_NEXT)
                loadingEpisodes = true
                try {
                    if (ott == Ott.ANIME && hist.nextEpisodeNum > 0) {
                        val page = runCatching { api.season(ott, activeSeasonId, page = targetPage) }.getOrNull()
                        if (episodeRequestGuard.isCurrent(token, selectedSeasonId) && page != null && page.items.isNotEmpty()) {
                            episodes = page.items
                            firstLoadedPage = targetPage
                            nextPage = page.nextPage
                        }
                    } else {
                        var loaded = episodes
                        var pageToLoad = nextPage
                        var guard = 0
                        while (pageToLoad != null && loaded.none { it.id == hist.nextContentId } && guard < 10) {
                            if (!episodeRequestGuard.isCurrent(token, selectedSeasonId)) break
                            val page = runCatching { api.season(ott, activeSeasonId, page = pageToLoad) }.getOrNull() ?: break
                            if (page.items.isEmpty()) break
                            loaded = loaded + page.items
                            pageToLoad = page.nextPage
                            guard++
                        }
                        if (episodeRequestGuard.isCurrent(token, selectedSeasonId)) {
                            episodes = loaded
                            nextPage = pageToLoad
                        }
                    }
                } finally {
                    val stillCurrent = episodeRequestGuard.isCurrent(token, selectedSeasonId)
                    episodeRequestGuard.finish(token)
                    if (stillCurrent) {
                        loadingEpisodes = false
                    }
                }
            }
            return@LaunchedEffect
        }

        if (hist.seriesFinished) return@LaunchedEffect

        resolvingNextEpisode = true
        val autoNextToken = episodeRequestGuard.begin(activeSeasonId, page = firstLoadedPage, kind = EpisodeRequestKind.AUTO_NEXT)
        try {
            val curSeason = selectedSeason
            if (curSeason != null && activeSeasonId == hist.lastSeasonId) {
                var loaded = episodes
                var pageToLoad = nextPage
                var nextEp = findNextEpisodeInList(loaded, hist.lastContentId, hist.lastEpisodeNum)
                if (nextEp == null && ott == Ott.ANIME && hist.lastEpisodeNum > 0 && loaded.none { it.id == hist.lastContentId }) {
                    val startPage = AnimeEpisodeUxLogic.pageForEpisode(hist.lastEpisodeNum)
                    val directPage = runCatching { api.season(ott, activeSeasonId, page = startPage) }.getOrNull()
                    if (directPage != null && directPage.items.isNotEmpty()) {
                        loaded = directPage.items
                        pageToLoad = directPage.nextPage
                        nextEp = findNextEpisodeInList(loaded, hist.lastContentId, hist.lastEpisodeNum)
                        if (episodeRequestGuard.isCurrent(autoNextToken, selectedSeasonId)) {
                            episodes = loaded
                            firstLoadedPage = startPage
                            nextPage = pageToLoad
                        }
                    }
                }
                var guard = 0
                while (nextEp == null && pageToLoad != null && guard < 10) {
                    if (!episodeRequestGuard.isCurrent(autoNextToken, selectedSeasonId)) break
                    val page = runCatching { api.season(ott, activeSeasonId, page = pageToLoad) }.getOrNull() ?: break
                    if (page.items.isEmpty()) break
                    loaded = loaded + page.items
                    pageToLoad = page.nextPage
                    nextEp = findNextEpisodeInList(loaded, hist.lastContentId, hist.lastEpisodeNum)
                    guard++
                }
                if (episodeRequestGuard.isCurrent(autoNextToken, selectedSeasonId) && loaded.size != episodes.size) {
                    episodes = loaded
                    nextPage = pageToLoad
                }
                if (nextEp != null) {
                    local.updateNextEpisodeAsync(
                        owner = owner,
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = NextEpisodeRef(
                            contentId = nextEp.id,
                            seasonId = activeSeasonId,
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
                    val currentAudio = AnimeCanonicalId.audioOf(activeSeasonId)
                    val targetNextSeasonId = if (currentAudio != null && nextSeason.editions.isNotEmpty()) {
                        nextSeason.editions.firstOrNull { it.code.equals(currentAudio, ignoreCase = true) }?.id ?: nextSeason.id
                    } else {
                        nextSeason.id
                    }
                    val nextPageOne = if (targetNextSeasonId == d.selectedSeasonId && d.episodes != null) {
                        d.episodes
                    } else {
                        runCatching { api.season(ott, targetNextSeasonId, page = 1) }.getOrNull()
                    }
                    val firstEp = nextPageOne?.items?.firstOrNull()
                    if (firstEp != null) {
                        local.updateNextEpisodeAsync(
                            owner = owner,
                            ott = ott,
                            titleId = d.id,
                            expectedLastContentId = hist.lastContentId,
                            next = NextEpisodeRef(
                                contentId = firstEp.id,
                                seasonId = targetNextSeasonId,
                                seasonNum = nextSeason.number,
                                episodeNum = firstEp.num,
                                episodeTitle = firstEp.title,
                                stillUrl = firstEp.still,
                            ),
                            seriesFinished = false,
                        )
                        if (episodeRequestGuard.isCurrent(autoNextToken, selectedSeasonId)) {
                            selectedSeason = nextSeason
                            selectedSeasonId = targetNextSeasonId
                            episodes = nextPageOne.items
                            firstEpisodeOfSeason = nextPageOne.items.firstOrNull()
                            firstLoadedPage = 1
                            nextPage = nextPageOne.nextPage
                            highlightedEpisodeId = null
                            highlightedFromJump = false
                        }
                    }
                } else {
                    local.updateNextEpisodeAsync(
                        owner = owner,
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
                        owner = owner,
                        ott = ott,
                        titleId = d.id,
                        expectedLastContentId = hist.lastContentId,
                        next = res.ref,
                        seriesFinished = false,
                    )
                    NextEpisodeResolution.SeriesFinished -> local.updateNextEpisodeAsync(
                        owner = owner,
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
            episodeRequestGuard.finish(autoNextToken)
            resolvingNextEpisode = false
        }
    }

    fun selectSeason(season: SeasonInfo) {
        val targetId = if (ott == Ott.ANIME) {
            AnimeEpisodeUxLogic.resolveSeasonIdForSelection(
                season = season,
                currentSeasonId = selectedSeasonId,
                defaultAudio = defaultAnimeAudio,
                historyEntry = historyEntry,
                episodeProgress = episodeProgress,
            )
        } else {
            season.id
        }
        if (selectedSeason?.id == season.id && selectedSeasonId == targetId) return
        cancelActiveEpisodeRequest()
        selectedSeason = season
        selectedSeasonId = targetId
        seasonMenuOpen = false
        jumpInput = ""
        episodeSearchQuery = ""
        jumpError = null
        episodesError = null
        failedRangePage = 1
        highlightedEpisodeId = null
        highlightedFromJump = false
        pendingScrollEpisodeId = null
        firstLoadedPage = 1
        firstEpisodeOfSeason = null
        val d = detail
        if (d != null && targetId == d.selectedSeasonId && d.episodes != null) {
            episodes = d.episodes!!.items
            firstEpisodeOfSeason = d.episodes!!.items.firstOrNull()
            nextPage = d.episodes!!.nextPage
            loadingEpisodes = false
        } else if (
            ott == Ott.ANIME &&
            d != null &&
            d.episodes != null &&
            AnimeEpisodeUxLogic.seasonMatchesId(season, d.selectedSeasonId)
        ) {
            val audio = AnimeCanonicalId.audioOf(targetId) ?: defaultAnimeAudio
            val remapped = AnimeEpisodeUxLogic.remapEpisodesToAudio(d.episodes!!.items, audio)
            episodes = remapped
            firstEpisodeOfSeason = remapped.firstOrNull()
            nextPage = d.episodes!!.nextPage
            loadingEpisodes = false
        } else {
            fetchSeasonPageOne(season, targetId)
        }
    }

    fun loadEarlierEpisodes() {
        val targetSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }
        if (targetSeasonId.isBlank() || firstLoadedPage <= 1) return
        val prevPage = firstLoadedPage - 1
        if (episodeRequestGuard.isInFlight(targetSeasonId, prevPage, EpisodeRequestKind.LOAD_EARLIER)) return
        episodeJobHolder.job?.cancel()
        val token = episodeRequestGuard.begin(targetSeasonId, page = prevPage, kind = EpisodeRequestKind.LOAD_EARLIER)
        loadingEpisodes = false
        jumpingToEpisode = false
        loadingEarlierEpisodes = true
        episodeJobHolder.job = scope.launch {
            episodeRequestGuard.execute(
                token = token,
                currentSeasonId = { selectedSeasonId },
                block = { api.season(ott, targetSeasonId, page = prevPage) },
                onSuccess = { page ->
                    if (page.items.isNotEmpty()) {
                        val existing = episodes.map { it.id }.toSet()
                        val prepended = page.items.filterNot { it.id in existing }
                        episodes = prepended + episodes
                        firstLoadedPage = prevPage
                        if (prevPage == 1) {
                            firstEpisodeOfSeason = page.items.firstOrNull()
                        }
                    }
                },
                onFailure = {},
                onComplete = {
                    loadingEarlierEpisodes = false
                },
            )
        }
    }

    fun performEpisodeJump() {
        val curSeason = selectedSeason ?: return
        val targetSeasonId = selectedSeasonId.ifBlank { curSeason.id }
        val releasedCount = maxOf(curSeason.episodeCount, episodes.maxOfOrNull { it.num } ?: 0)
        when (val intent = AnimeEpisodeUxLogic.parseEpisodeSearchOrJump(jumpInput, releasedCount)) {
            EpisodeQueryIntent.Empty -> {
                episodeSearchQuery = ""
                jumpError = "Enter an episode number (1–$releasedCount) or a title keyword."
            }
            is EpisodeQueryIntent.Search -> {
                jumpError = null
                episodeSearchQuery = intent.query
                focusManager.clearFocus()
            }
            is EpisodeQueryIntent.Jump -> {
                when (val validation = intent.validation) {
                    is EpisodeJumpValidation.Invalid -> {
                        jumpError = validation.message
                    }
                    is EpisodeJumpValidation.Valid -> {
                        jumpError = null
                        episodeSearchQuery = ""
                        focusManager.clearFocus()
                        val alreadyLoaded = episodes.firstOrNull { it.num == validation.episodeNum }
                        if (alreadyLoaded != null) {
                            cancelActiveEpisodeRequest()
                            highlightedEpisodeId = alreadyLoaded.id
                            highlightedFromJump = true
                            pendingScrollEpisodeId = alreadyLoaded.id
                            scrollRequestSeq++
                            return
                        }
                        if (
                            episodeRequestGuard.isInFlight(
                                targetSeasonId,
                                validation.page,
                                EpisodeRequestKind.JUMP,
                                validation.episodeNum,
                            )
                        ) {
                            return
                        }
                        episodeJobHolder.job?.cancel()
                        val token = episodeRequestGuard.begin(
                            seasonId = targetSeasonId,
                            page = validation.page,
                            kind = EpisodeRequestKind.JUMP,
                            episodeNum = validation.episodeNum,
                        )
                        jumpingToEpisode = true
                        loadingEpisodes = false
                        loadingEarlierEpisodes = false
                        episodesError = null
                        jumpError = null
                        episodeJobHolder.job = scope.launch {
                            episodeRequestGuard.execute(
                                token = token,
                                currentSeasonId = { selectedSeasonId },
                                block = { api.season(ott, targetSeasonId, page = validation.page) },
                                onSuccess = { page ->
                                    val targetEp = page.items.firstOrNull { it.num == validation.episodeNum }
                                    if (targetEp == null) {
                                        jumpError = "Episode ${validation.episodeNum} isn't released yet."
                                    } else {
                                        episodes = page.items
                                        firstLoadedPage = validation.page
                                        if (validation.page == 1) {
                                            firstEpisodeOfSeason = page.items.firstOrNull()
                                        }
                                        nextPage = page.nextPage
                                        episodesError = null
                                        jumpError = null
                                        highlightedEpisodeId = targetEp.id
                                        highlightedFromJump = true
                                        pendingScrollEpisodeId = targetEp.id
                                        scrollRequestSeq++
                                    }
                                },
                                onFailure = { err ->
                                    jumpError = friendlyErrorMessage(err.message, "Couldn’t load episode ${validation.episodeNum}. Try again.")
                                },
                                onComplete = {
                                    jumpingToEpisode = false
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    fun loadMoreEpisodes() {
        val targetSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }
        if (targetSeasonId.isBlank()) return
        val pageNum = nextPage ?: return
        if (episodeRequestGuard.isInFlight(targetSeasonId, pageNum, EpisodeRequestKind.LOAD_MORE)) return
        episodeJobHolder.job?.cancel()
        val token = episodeRequestGuard.begin(targetSeasonId, page = pageNum, kind = EpisodeRequestKind.LOAD_MORE)
        jumpingToEpisode = false
        loadingEarlierEpisodes = false
        loadingEpisodes = true
        episodeJobHolder.job = scope.launch {
            episodeRequestGuard.execute(
                token = token,
                currentSeasonId = { selectedSeasonId },
                block = { api.season(ott, targetSeasonId, page = pageNum) },
                onSuccess = { page ->
                    val existing = episodes.map { it.id }.toSet()
                    episodes = episodes + page.items.filterNot { it.id in existing }
                    nextPage = page.nextPage
                },
                onFailure = {},
                onComplete = {
                    loadingEpisodes = false
                },
            )
        }
    }

    val listState = rememberLazyListState()
    val isAnimeGridActive = ott == Ott.ANIME && animeViewMode == AnimeEpisodeViewMode.GRID
    val displayedAnimeEpisodes = remember(episodes, episodeSearchQuery, ott) {
        if (ott == Ott.ANIME && episodeSearchQuery.isNotBlank()) {
            AnimeEpisodeUxLogic.filterLoadedEpisodes(episodes, episodeSearchQuery)
        } else {
            episodes
        }
    }
    val animeGridColumns = remember(configuration.screenWidthDp, fontScale, selectedSeason?.episodeCount, episodes.size) {
        val maxEp = maxOf(selectedSeason?.episodeCount ?: 0, episodes.maxOfOrNull { it.num } ?: 0)
        val availWidth = (configuration.screenWidthDp - (MirrorDimens.ScreenHorizontal.value * 2f)).coerceAtLeast(240f)
        AnimeEpisodeUxLogic.computeAnimeEpisodeGridColumns(availWidth, fontScale, maxEp)
    }
    val statusBarTopPx = WindowInsets.statusBars.getTop(density)
    val fallbackOverlayPx = statusBarTopPx + with(density) { (48.dp + 16.dp).roundToPx() }
    val scrollBreathingRoomPx = with(density) { 8.dp.roundToPx() }
    LaunchedEffect(
        pendingScrollEpisodeId,
        scrollRequestSeq,
        displayedAnimeEpisodes,
        firstLoadedPage,
        isAnimeGridActive,
        animeGridColumns,
        fallbackOverlayPx,
        scrollBreathingRoomPx,
        castMembers.isNotEmpty(),
    ) {
        val targetId = pendingScrollEpisodeId ?: return@LaunchedEffect
        val targetedShown = isAnimeGridActive && highlightedEpisodeId != null && episodes.any { it.id == highlightedEpisodeId }
        val targetList = if (ott == Ott.ANIME) displayedAnimeEpisodes else episodes
        val target = resolveEpisodeScrollTarget(
            isAnime = ott == Ott.ANIME,
            targetedCardShown = targetedShown,
            episodes = targetList,
            targetEpisodeId = targetId,
            isGrid = isAnimeGridActive,
            gridColumns = animeGridColumns,
            hasLoadEarlierItem = firstLoadedPage > 1,
            hasCastItem = detail?.isSeries != true && castMembers.isNotEmpty(),
        )
        if (target != null) {
            withFrameNanos { }
            val safeTopOffsetPx = if (topOverlayHeightPx > 0) topOverlayHeightPx else fallbackOverlayPx
            val scrollOffsetPx = -(safeTopOffsetPx + scrollBreathingRoomPx)
            val visibleItem = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == target.expectedKey }
            val fullyVisibleBelowHeader = visibleItem != null &&
                visibleItem.offset >= safeTopOffsetPx &&
                (visibleItem.offset + visibleItem.size) <= listState.layoutInfo.viewportEndOffset
            if (!fullyVisibleBelowHeader) {
                runCatching { listState.animateScrollToItem(index = target.index, scrollOffset = scrollOffsetPx) }
            }
            pendingScrollEpisodeId = null
        }
    }
    val stickyHeaderThresholdPx = with(density) { 80.dp.roundToPx() }
    val showStickyHeader by remember(stickyHeaderThresholdPx) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > stickyHeaderThresholdPx
        }
    }
    val motionDuration = if (rememberAnimationsEnabled()) 180 else 0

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
                            .height(290.dp),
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
                        subtitle = friendlyErrorMessage(error, "Could not load metadata. Try again."),
                        actionLabel = "Try again",
                        onAction = { loadTitle() },
                    )
                }
            }

            else -> {
                val d = detail!!
                val curSeason = selectedSeason
                val activeSeasonId = selectedSeasonId.ifBlank { curSeason?.id.orEmpty() }
                val releasedCount = maxOf(curSeason?.episodeCount ?: 0, episodes.maxOfOrNull { it.num } ?: 0)
                val activeAnimeAudio = AnimeCanonicalId.audioOf(activeSeasonId) ?: defaultAnimeAudio
                val ctaEpisodesForCurrent = remember(episodes, firstLoadedPage, firstEpisodeOfSeason) {
                    val firstEp = firstEpisodeOfSeason
                    if (firstLoadedPage > 1 && firstEp != null && episodes.none { it.id == firstEp.id }) {
                        listOf(firstEp) + episodes
                    } else {
                        episodes
                    }
                }
                val activeSeriesCta = if (d.ott == Ott.ANIME && d.isSeries) {
                    resolveSeriesPrimaryCta(
                        selectedSeason = curSeason,
                        episodes = ctaEpisodesForCurrent,
                        historyEntry = historyEntry,
                        episodeProgress = episodeProgress,
                        defaultStillUrl = d.backdrop,
                        selectedSeasonId = activeSeasonId,
                    )
                } else {
                    null
                }
                val currentEpisodeNum = activeSeriesCta?.takeIf { it.seasonId == activeSeasonId }?.episodeNum
                val currentContentId = activeSeriesCta?.takeIf { it.seasonId == activeSeasonId }?.contentId
                val animeRanges = remember(
                    d.ott,
                    releasedCount,
                    firstLoadedPage,
                    activeSeasonId,
                    episodeProgress,
                    currentEpisodeNum,
                ) {
                    if (d.ott == Ott.ANIME) {
                        AnimeEpisodeUxLogic.buildEpisodeRanges(
                            releasedEpisodeCount = releasedCount,
                            activePage = firstLoadedPage,
                            activeSeasonId = activeSeasonId,
                            episodeProgress = episodeProgress,
                            currentEpisodeNum = currentEpisodeNum,
                        )
                    } else {
                        emptyList()
                    }
                }
                val loadedRangeLabel = remember(episodes, firstLoadedPage, releasedCount, d.ott) {
                    if (d.ott != Ott.ANIME || episodes.isEmpty()) {
                        null
                    } else {
                        "${episodes.first().num}–${episodes.last().num}"
                    }
                }
                val targetedEpisode = remember(episodes, highlightedEpisodeId, d.ott) {
                    if (d.ott == Ott.ANIME && highlightedEpisodeId != null) {
                        episodes.firstOrNull { it.id == highlightedEpisodeId }
                    } else {
                        null
                    }
                }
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
                            if (d.ott == Ott.ANIME) {
                                AnimeArtwork(d.backdrop, d.poster, d.title, Modifier.fillMaxSize())
                            } else {
                                MirrorImage(
                                    model = d.backdrop.ifEmpty { d.poster },
                                    contentDescription = d.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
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
                                if (d.ott == Ott.ANIME) {
                                    val formatLabel = AnimeEpisodeUxLogic.formatAnimeFormatLabel(d.format)
                                    val statusLabel = AnimeEpisodeUxLogic.formatAnimeStatusLabel(d.status)
                                    if (formatLabel.isNotEmpty()) {
                                        Text(
                                            text = formatLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = MirrorColors.TextPrimary,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(MirrorColors.Surface2)
                                                .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                    if (statusLabel.isNotEmpty()) {
                                        val isAiring = d.status.equals("RELEASING", ignoreCase = true)
                                        Text(
                                            text = statusLabel,
                                            style = MaterialTheme.typography.labelSmall.copy(
                                                color = if (isAiring) MirrorColors.Accent else MirrorColors.TextSecondary,
                                                fontWeight = FontWeight.Medium,
                                            ),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(if (isAiring) MirrorColors.AccentMuted else MirrorColors.Surface1)
                                                .border(
                                                    0.5.dp,
                                                    if (isAiring) MirrorColors.Accent.copy(alpha = 0.55f) else MirrorColors.Hairline,
                                                    RoundedCornerShape(6.dp),
                                                )
                                                .padding(horizontal = 7.dp, vertical = 3.dp),
                                        )
                                    }
                                }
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

                            val immediateImdbRating = remember(d.ott, d.id, d.isSeries, d.title, d.year, d.imdbRating) {
                                MovieDiscovery.cachedImdbRating(d)
                            }
                            val effectiveImdbRating = imdbRating ?: immediateImdbRating
                            val metaLayout = MovieDiscoveryLogic.buildDetailMetaLayout(d, effectiveImdbRating)
                            if (metaLayout.year != null || metaLayout.imdbLabel != null || metaLayout.trailingItems.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    itemVerticalAlignment = Alignment.CenterVertically,
                                ) {
                                    var hasPrevious = false
                                    if (metaLayout.year != null) {
                                        Text(
                                            text = metaLayout.year,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = MirrorColors.TextSecondary,
                                            ),
                                        )
                                        hasPrevious = true
                                    }
                                    if (metaLayout.imdbLabel != null) {
                                        if (hasPrevious) {
                                            Text("·", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Star,
                                                contentDescription = null,
                                                tint = MirrorColors.Accent,
                                                modifier = Modifier.size(13.dp),
                                            )
                                            Text(
                                                text = metaLayout.imdbLabel,
                                                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                                                    color = MirrorColors.TextPrimary,
                                                    fontWeight = FontWeight.Medium,
                                                ),
                                            )
                                        }
                                        hasPrevious = true
                                    }
                                    metaLayout.trailingItems.forEach { part ->
                                        if (hasPrevious) {
                                            Text("·", style = MaterialTheme.typography.bodySmall)
                                        }
                                        Text(
                                            text = part,
                                            style = MaterialTheme.typography.bodySmall.copy(
                                                color = MirrorColors.TextSecondary,
                                            ),
                                        )
                                        hasPrevious = true
                                    }
                                }
                            }

                            // Primary Play / Resume / Up Next CTA + Bookmark
                            val canResumeMovie = !d.isSeries &&
                                historyEntry != null &&
                                historyEntry.positionMs > 5_000L &&
                                !TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)

                            val activeSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }
                            val ctaEpisodes = remember(episodes, firstLoadedPage, firstEpisodeOfSeason) {
                                val firstEp = firstEpisodeOfSeason
                                if (firstLoadedPage > 1 && firstEp != null && episodes.none { it.id == firstEp.id }) {
                                    listOf(firstEp) + episodes
                                } else {
                                    episodes
                                }
                            }
                            val seriesCta = if (d.isSeries) {
                                resolveSeriesPrimaryCta(
                                    selectedSeason = selectedSeason,
                                    episodes = ctaEpisodes,
                                    historyEntry = historyEntry,
                                    episodeProgress = episodeProgress,
                                    defaultStillUrl = d.backdrop,
                                    selectedSeasonId = activeSeasonId,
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
                                d.isSeries && !loadingEpisodes && episodes.isEmpty() -> "Not Released Yet"
                                canResumeMovie -> "Resume (${TrackLogic.formatTimeMs(historyEntry!!.positionMs)})"
                                else -> "Play"
                            }

                            fun buildPrimaryPlayRequest(): PlayRequest? = if (d.isSeries) {
                                val target = seriesCta ?: return null
                                val matchingQueue = if (
                                    activeSeasonId == target.seasonId &&
                                    episodes.any { it.id == target.contentId }
                                ) {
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

                                if (!d.isSeries && !d.ott.embeddedOnly) {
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
                                                contentDescription = "Verify playback to resume",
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
                                if (!d.ott.embeddedOnly) Box(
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
                                        contentDescription = if (isBookmarked) "Remove from watchlist" else "Add to watchlist",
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
                                        .animateContentSize(tween(motionDuration))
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

                            // Audio languages (or anime genres from AniList)
                            val metaTags = if (d.ott == Ott.ANIME) {
                                d.genres.take(6)
                            } else {
                                d.langs.map { it.label }
                            }
                            if (metaTags.isNotEmpty()) {
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier.padding(top = 2.dp),
                                ) {
                                    metaTags.forEach { tag ->
                                        Text(
                                            text = tag,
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

                    // Collapsible Cast row (movies keep Cast higher; series put Episodes first per A3)
                    if (!d.isSeries && castMembers.isNotEmpty()) {
                        item(key = "cast_row") {
                            TitleCastRow(
                                members = castMembers,
                                open = castStripOpen,
                                onToggle = { prefs.setCastStripOpen(!prefs.currentCastStripOpen()) },
                                modifier = Modifier.padding(top = 20.dp),
                            )
                        }
                    }

                    // Season picker + Download Season + Episodes (for series)
                    if (d.isSeries && d.seasons.isNotEmpty()) {
                        fun playEpisodeItem(ep: EpisodeItem, cast: Boolean) {
                            highlightedEpisodeId = null
                            highlightedFromJump = false
                            val prog = episodeProgress[ep.id]
                            val startPos = if (prog != null && !TrackLogic.isCompleted(prog.positionMs, prog.durationMs)) {
                                prog.positionMs
                            } else {
                                0L
                            }
                            val req = PlayRequest(
                                ott = d.ott,
                                titleId = d.id,
                                title = d.title,
                                isSeries = true,
                                poster = d.poster,
                                backdrop = d.backdrop,
                                contentId = ep.id,
                                seasonId = activeSeasonId,
                                seasonNum = selectedSeason?.number ?: 1,
                                episodeNum = ep.num,
                                episodeTitle = ep.title,
                                stillUrl = ep.still,
                                startPositionMs = startPos,
                                queue = episodes, // Always pass full loaded page so Up Next/queue works even when filtered
                            )
                            if (cast) onCastPlay(req) else onPlay(req)
                        }

                        fun requestEpisodeDownload(ep: EpisodeItem) {
                            val season = (curSeason ?: SeasonInfo(activeSeasonId, 1, "Season 1", releasedCount)).let {
                                if (activeSeasonId.isNotBlank()) it.copy(id = activeSeasonId) else it
                            }
                            onDownloadEpisode(d, season, ep)
                        }

                        if (d.ott == Ott.ANIME) {
                            item(key = "season_header") {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(top = 22.dp, bottom = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    val seasonAudioCodes = remember(curSeason) {
                                        curSeason?.editions
                                            ?.mapNotNull { it.code.lowercase().takeIf { c -> c == "sub" || c == "dub" } }
                                            ?.distinct()
                                            .orEmpty()
                                    }
                                    AnimeEpisodeHeaderRow(
                                        releasedCount = releasedCount,
                                        activeAudio = activeAnimeAudio,
                                        viewMode = animeViewMode,
                                        onViewModeChange = { animeViewMode = it },
                                        availableAudioCodes = seasonAudioCodes,
                                        onSelectAudio = if (seasonAudioCodes.size > 1 && curSeason != null) {
                                            { nextAudio ->
                                                val targetEdition = curSeason.editions.firstOrNull {
                                                    it.code.equals(nextAudio, ignoreCase = true)
                                                }
                                                val targetId = targetEdition?.id
                                                    ?: AnimeCanonicalId.withAudio(activeSeasonId, nextAudio)
                                                if (targetId != selectedSeasonId) {
                                                    animeAudioOverride = nextAudio
                                                    cancelActiveEpisodeRequest(clearError = false)
                                                    selectedSeasonId = targetId
                                                    episodes = AnimeEpisodeUxLogic.remapEpisodesToAudio(episodes, nextAudio)
                                                    firstEpisodeOfSeason = firstEpisodeOfSeason?.let {
                                                        it.copy(id = AnimeCanonicalId.withAudio(it.id, nextAudio))
                                                    }
                                                    highlightedEpisodeId = highlightedEpisodeId?.let {
                                                        AnimeCanonicalId.withAudio(it, nextAudio)
                                                    }
                                                    pendingScrollEpisodeId = pendingScrollEpisodeId?.let {
                                                        AnimeCanonicalId.withAudio(it, nextAudio)
                                                    }
                                                }
                                            }
                                        } else {
                                            null
                                        },
                                    )

                                    if (curSeason != null && releasedCount > 0) {
                                        val animeSeasonDownloads = remember(downloadsByKey, d.ott, d.id, activeSeasonId) {
                                            downloadsByKey.values.filter {
                                                it.ott == d.ott &&
                                                    it.titleId == d.id &&
                                                    it.seasonId == activeSeasonId
                                            }
                                        }
                                        val completedCount = animeSeasonDownloads.count { it.status == DownloadStatus.COMPLETED }
                                        val activeCount = animeSeasonDownloads.count { it.status.isPendingOrActive }
                                        val allSaved = completedCount >= releasedCount
                                        val seasonDlLabel = when {
                                            allSaved -> "Saved"
                                            activeCount > 0 -> "Downloading ($completedCount/$releasedCount)"
                                            completedCount > 0 -> "Download remaining (${releasedCount - completedCount})"
                                            else -> "Download all episodes"
                                        }
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = MirrorDimens.ScreenHorizontal),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (allSaved) MirrorColors.AccentMuted else MirrorColors.Surface2)
                                                    .border(
                                                        0.75.dp,
                                                        if (allSaved || activeCount > 0) MirrorColors.Accent.copy(alpha = 0.6f)
                                                        else MirrorColors.Hairline,
                                                        RoundedCornerShape(8.dp),
                                                    )
                                                    .clickable(enabled = !allSaved) {
                                                        val targetSeason = if (activeSeasonId.isNotBlank()) {
                                                            curSeason.copy(id = activeSeasonId)
                                                        } else {
                                                            curSeason
                                                        }
                                                        onDownloadSeason(d, targetSeason, episodes)
                                                    }
                                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Icon(
                                                    imageVector = if (allSaved) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                                    contentDescription = seasonDlLabel,
                                                    tint = if (allSaved || activeCount > 0) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                    modifier = Modifier.size(15.dp),
                                                )
                                                Text(
                                                    text = seasonDlLabel,
                                                    style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                                        color = if (allSaved || activeCount > 0) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                    ),
                                                )
                                            }
                                        }
                                    }

                                    if (d.seasons.size in 2..6) {
                                        AnimeSeasonChipStrip(
                                            seasons = d.seasons,
                                            selectedSeasonId = curSeason?.id,
                                            onSelectSeason = { selectSeason(it) },
                                        )
                                    } else if (d.seasons.size > 6) {
                                        Box(
                                            modifier = Modifier.padding(horizontal = MirrorDimens.ScreenHorizontal),
                                        ) {
                                            Row(
                                                modifier = Modifier
                                                    .defaultMinSize(minHeight = 48.dp)
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(MirrorColors.Surface2)
                                                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(8.dp))
                                                    .clickable { seasonMenuOpen = true }
                                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                Text(
                                                    text = curSeason?.label ?: "Season 1",
                                                    style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Icon(
                                                    imageVector = Icons.Rounded.ExpandMore,
                                                    contentDescription = "Select anime season or release",
                                                    tint = MirrorColors.TextSecondary,
                                                    modifier = Modifier.size(18.dp),
                                                )
                                            }
                                            DropdownMenu(
                                                expanded = seasonMenuOpen,
                                                onDismissRequest = { seasonMenuOpen = false },
                                                containerColor = MirrorColors.Surface2,
                                            ) {
                                                d.seasons.forEach { season ->
                                                    val suffix = if (season.episodeCount > 0) " (${season.episodeCount})" else ""
                                                    DropdownMenuItem(
                                                        text = {
                                                            Text(
                                                                text = "${season.label}$suffix",
                                                                color = if (season.id == curSeason?.id) MirrorColors.Accent else MirrorColors.TextPrimary,
                                                            )
                                                        },
                                                        onClick = { selectSeason(season) },
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (animeRanges.size > 1) {
                                        AnimeEpisodeRangeBar(
                                            ranges = animeRanges,
                                            onSelectRange = { range -> loadAnimePage(range.page) },
                                            onOpenAllRanges = { showRangePickerSheet = true },
                                        )
                                    }

                                    if (releasedCount > 0) {
                                        val isNumericIntent = AnimeEpisodeUxLogic.parseEpisodeSearchOrJump(
                                            jumpInput,
                                            releasedCount,
                                        ) is EpisodeQueryIntent.Jump
                                        val activeMatchCount = if (episodeSearchQuery.isNotBlank()) {
                                            displayedAnimeEpisodes.size
                                        } else {
                                            null
                                        }
                                        AnimeEpisodeSearchJumpBar(
                                            input = jumpInput,
                                            onInputChange = { raw ->
                                                jumpInput = raw.take(64)
                                                if (jumpError != null) jumpError = null
                                                when (val intent = AnimeEpisodeUxLogic.parseEpisodeSearchOrJump(jumpInput, releasedCount)) {
                                                    EpisodeQueryIntent.Empty -> episodeSearchQuery = ""
                                                    is EpisodeQueryIntent.Search -> episodeSearchQuery = intent.query
                                                    is EpisodeQueryIntent.Jump -> episodeSearchQuery = ""
                                                }
                                            },
                                            releasedCount = releasedCount,
                                            loadedRangeLabel = loadedRangeLabel,
                                            searchMatchCount = activeMatchCount,
                                            errorMessage = jumpError,
                                            isJumping = jumpingToEpisode,
                                            isNumericJump = isNumericIntent,
                                            onSubmit = { performEpisodeJump() },
                                            onClear = {
                                                jumpInput = ""
                                                episodeSearchQuery = ""
                                                jumpError = null
                                            },
                                        )
                                    }
                                }
                            }

                            if (isAnimeGridActive && targetedEpisode != null) {
                                item(key = "anime_targeted_ep") {
                                    val tState = AnimeEpisodeUxLogic.resolveEpisodeVisualState(
                                        episode = targetedEpisode,
                                        progress = episodeProgress[targetedEpisode.id],
                                        currentContentId = currentContentId,
                                        targetedEpisodeId = highlightedEpisodeId,
                                    )
                                    val targetedDownload = downloadsByKey[DownloadEntry.downloadKey(d.ott, targetedEpisode.id)]
                                    val targetedMetrics = targetedDownload?.let { liveMetrics[it.key] }
                                    AnimeTargetedEpisodeCard(
                                        episode = targetedEpisode,
                                        visualState = tState,
                                        isJumped = highlightedFromJump,
                                        download = targetedDownload,
                                        downloadMetrics = targetedMetrics,
                                        showDownloadAction = true,
                                        onPlay = { playEpisodeItem(it, cast = false) },
                                        onCast = if (isTvConnected) {
                                            { playEpisodeItem(it, cast = true) }
                                        } else {
                                            null
                                        },
                                        onDownloadClick = { requestEpisodeDownload(targetedEpisode) },
                                        onPauseDownload = { targetedDownload?.let(onPauseDownload) },
                                        onResumeDownload = { targetedDownload?.let(onResumeDownload) },
                                        onManageDownload = { onManageDownload(it) },
                                        onDismiss = {
                                            highlightedEpisodeId = null
                                            highlightedFromJump = false
                                        },
                                        modifier = Modifier.padding(bottom = 10.dp),
                                    )
                                }
                            }

                            when {
                                loadingEpisodes && episodes.isEmpty() -> {
                                    item(key = "ep_loading") {
                                        AnimeEpisodeGridShimmer(
                                            columns = if (isAnimeGridActive) animeGridColumns else 1,
                                            rows = if (isAnimeGridActive) 5 else 3,
                                        )
                                    }
                                }
                                episodesError != null && episodes.isEmpty() -> {
                                    item(key = "ep_error") {
                                        val failedRange = animeRanges.firstOrNull { it.page == failedRangePage }?.label
                                        AnimeEpisodeErrorCard(
                                            rangeLabel = failedRange,
                                            message = episodesError.orEmpty(),
                                            onRetry = { loadAnimePage(failedRangePage) },
                                        )
                                    }
                                }
                                episodes.isEmpty() -> {
                                    item(key = "ep_empty") {
                                        Text(
                                            text = "No released episodes are listed yet.",
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MirrorColors.TextSecondary,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 18.dp),
                                        )
                                    }
                                }
                                displayedAnimeEpisodes.isEmpty() && episodeSearchQuery.isNotBlank() -> {
                                    item(key = "ep_search_empty") {
                                        Column(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 16.dp)
                                                .clip(RoundedCornerShape(12.dp))
                                                .background(MirrorColors.Surface1)
                                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                                                .padding(14.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                        ) {
                                            Text(
                                                text = "No matches for \"$episodeSearchQuery\" in ep ${loadedRangeLabel.orEmpty()}",
                                                style = MaterialTheme.typography.titleMedium,
                                            )
                                            Text(
                                                text = if (releasedCount > 50) {
                                                    "Title search checks the loaded range only. Enter an episode number (1–$releasedCount) to jump anywhere."
                                                } else {
                                                    "Try another keyword or clear the filter."
                                                },
                                                style = MaterialTheme.typography.bodySmall,
                                            )
                                            OutlinedButton(
                                                onClick = {
                                                    jumpInput = ""
                                                    episodeSearchQuery = ""
                                                    jumpError = null
                                                },
                                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                                modifier = Modifier.defaultMinSize(minHeight = 48.dp),
                                            ) {
                                                Text("Clear filter", color = MirrorColors.TextPrimary)
                                            }
                                        }
                                    }
                                }
                                isAnimeGridActive -> {
                                    val rows = displayedAnimeEpisodes.chunked(animeGridColumns)
                                    items(
                                        items = rows,
                                        key = { row -> "ep_grid_${row.first().id}" },
                                    ) { row ->
                                        AnimeEpisodeGridRow(
                                            rowEpisodes = row,
                                            columns = animeGridColumns,
                                            visualStateFor = { ep ->
                                                AnimeEpisodeUxLogic.resolveEpisodeVisualState(
                                                    episode = ep,
                                                    progress = episodeProgress[ep.id],
                                                    currentContentId = currentContentId,
                                                    targetedEpisodeId = highlightedEpisodeId,
                                                )
                                            },
                                            onEpisodeClick = { ep ->
                                                cancelActiveEpisodeRequest(clearError = false)
                                                highlightedEpisodeId = ep.id
                                                highlightedFromJump = false
                                                pendingScrollEpisodeId = ep.id
                                                scrollRequestSeq++
                                            },
                                            modifier = Modifier.padding(vertical = 4.dp),
                                        )
                                    }
                                }
                                else -> {
                                    items(
                                        items = displayedAnimeEpisodes,
                                        key = { "ep_${it.id}" },
                                    ) { ep ->
                                        val epDownload = downloadsByKey[DownloadEntry.downloadKey(d.ott, ep.id)]
                                        val epMetrics = epDownload?.let { liveMetrics[it.key] }
                                        EpisodeRowCard(
                                            episode = ep.copy(still = ep.still.ifBlank { d.backdrop.ifBlank { d.poster } }),
                                            progress = episodeProgress[ep.id],
                                            download = epDownload,
                                            downloadMetrics = epMetrics,
                                            showDownloadAction = true,
                                            highlighted = ep.id == highlightedEpisodeId,
                                            isCurrent = !currentContentId.isNullOrBlank() && ep.id == currentContentId,
                                            onDownloadClick = { requestEpisodeDownload(ep) },
                                            onPauseDownload = { epDownload?.let(onPauseDownload) },
                                            onResumeDownload = { epDownload?.let(onResumeDownload) },
                                            onManageDownload = { onManageDownload(it) },
                                            onCastClick = if (isTvConnected && !d.ott.embeddedOnly) {
                                                { playEpisodeItem(ep, cast = true) }
                                            } else {
                                                null
                                            },
                                            onClick = { playEpisodeItem(ep, cast = false) },
                                        )
                                    }
                                }
                            }

                            if (animeRanges.size > 1 && episodes.isNotEmpty() && episodeSearchQuery.isBlank()) {
                                val prevRange = animeRanges.firstOrNull { it.page == firstLoadedPage - 1 }
                                val nextRange = animeRanges.firstOrNull { it.page == firstLoadedPage + 1 }
                                item(key = "anime_range_pager") {
                                    AnimeEpisodePaginationFooter(
                                        prevRange = prevRange,
                                        nextRange = nextRange,
                                        loading = loadingEpisodes || jumpingToEpisode,
                                        onSelectRange = { loadAnimePage(it.page) },
                                    )
                                }
                            }
                        } else {
                        item(key = "season_header") {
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
                                    if (curSeason != null && !d.ott.embeddedOnly) {
                                        Row(
                                            modifier = Modifier
                                                .defaultMinSize(minHeight = 48.dp)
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
                                                seasonCompletedCount > 0 -> "Get rest"
                                                else -> "Download all"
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
                                                .defaultMinSize(minHeight = 48.dp)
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
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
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
                        } else if (episodes.isEmpty()) {
                            item(key = "ep_empty") {
                                Text(
                                    text = "No released episodes are listed yet.",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MirrorColors.TextSecondary,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 18.dp),
                                )
                            }
                        } else {
                            if (firstLoadedPage > 1) {
                                item(key = "load_earlier_ep") {
                                    val prevRange = AnimeEpisodeUxLogic.episodeRangeForPage(
                                        page = firstLoadedPage - 1,
                                        releasedEpisodeCount = selectedSeason?.episodeCount ?: 0,
                                    )
                                    OutlinedButton(
                                        onClick = { loadEarlierEpisodes() },
                                        enabled = !loadingEarlierEpisodes,
                                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 6.dp)
                                            .defaultMinSize(minHeight = 48.dp),
                                    ) {
                                        if (loadingEarlierEpisodes) {
                                            CircularProgressIndicator(
                                                color = MirrorColors.TextPrimary,
                                                strokeWidth = 2.dp,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        } else {
                                            Text(
                                                text = "Load Earlier Episodes (${prevRange.first}–${prevRange.last})",
                                                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                                                    color = MirrorColors.TextPrimary,
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                            items(
                                items = episodes,
                                key = { "ep_${it.id}" },
                            ) { ep ->
                                val epDownload = if (d.ott != Ott.ANIME) {
                                    downloadsByKey[DownloadEntry.downloadKey(d.ott, ep.id)]
                                } else {
                                    null
                                }
                                val epMetrics = epDownload?.let { liveMetrics[it.key] }
                                EpisodeRowCard(
                                    episode = ep,
                                    progress = episodeProgress[ep.id],
                                    download = epDownload,
                                    downloadMetrics = epMetrics,
                                    showDownloadAction = d.ott != Ott.ANIME && !d.ott.embeddedOnly,
                                    highlighted = ep.id == highlightedEpisodeId,
                                    onDownloadClick = {
                                        val season = selectedSeason ?: SeasonInfo("", 1, "Season 1", episodes.size)
                                        onDownloadEpisode(d, season, ep)
                                    },
                                    onPauseDownload = { epDownload?.let(onPauseDownload) },
                                    onResumeDownload = { epDownload?.let(onResumeDownload) },
                                    onManageDownload = { onManageDownload(it) },
                                    onCastClick = if (isTvConnected && !d.ott.embeddedOnly) {
                                        {
                                            highlightedEpisodeId = null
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
                                                    seasonId = activeSeasonId,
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
                                        highlightedEpisodeId = null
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
                                                seasonId = activeSeasonId,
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
                                            .defaultMinSize(minHeight = 48.dp),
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
                                            contentDescriptionText = item.title.ifBlank { "Related title" },
                                            isPortrait = d.ott == Ott.HS || d.ott == Ott.ANIME,
                                            titleBelow = item.title.takeIf { it.isNotBlank() },
                                            onClick = { onOpenRelated(item.ott, item.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Collapsible Cast row (series place Cast after More Like This per A3)
                    if (d.isSeries && castMembers.isNotEmpty()) {
                        item(key = "cast_row") {
                            TitleCastRow(
                                members = castMembers,
                                open = castStripOpen,
                                onToggle = { prefs.setCastStripOpen(!prefs.currentCastStripOpen()) },
                                modifier = Modifier.padding(top = 24.dp),
                            )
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
            AnimatedVisibility(
                visible = showStickyHeader && detail != null,
                enter = fadeIn(tween(motionDuration)),
                exit = fadeOut(tween(motionDuration)),
                label = "detailStickyBar",
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(MirrorColors.Canvas.copy(alpha = 0.94f)),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(start = 68.dp, end = 68.dp, top = 8.dp, bottom = 8.dp)
                            .defaultMinSize(minHeight = 48.dp),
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
                    .onSizeChanged { topOverlayHeightPx = it.height }
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onBack,
                    modifier = Modifier
                        .size(48.dp)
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
            }
        }

        if (showRangePickerSheet && ott == Ott.ANIME && detail != null && selectedSeason != null) {
            val sheetSeason = selectedSeason!!
            val sheetSeasonId = selectedSeasonId.ifBlank { sheetSeason.id }
            val sheetReleasedCount = maxOf(sheetSeason.episodeCount, episodes.maxOfOrNull { it.num } ?: 0)
            val sheetCtaEps = remember(episodes, firstLoadedPage, firstEpisodeOfSeason) {
                val firstEp = firstEpisodeOfSeason
                if (firstLoadedPage > 1 && firstEp != null && episodes.none { it.id == firstEp.id }) {
                    listOf(firstEp) + episodes
                } else {
                    episodes
                }
            }
            val sheetCurrentNum = resolveSeriesPrimaryCta(
                selectedSeason = sheetSeason,
                episodes = sheetCtaEps,
                historyEntry = historyEntry,
                episodeProgress = episodeProgress,
                defaultStillUrl = detail!!.backdrop,
                selectedSeasonId = sheetSeasonId,
            )?.takeIf { it.seasonId == sheetSeasonId }?.episodeNum
            val sheetRanges = AnimeEpisodeUxLogic.buildEpisodeRanges(
                releasedEpisodeCount = sheetReleasedCount,
                activePage = firstLoadedPage,
                activeSeasonId = sheetSeasonId,
                episodeProgress = episodeProgress,
                currentEpisodeNum = sheetCurrentNum,
            )
            AnimeEpisodeRangePickerSheet(
                title = "${detail!!.title} · $sheetReleasedCount episodes",
                ranges = sheetRanges,
                onSelectRange = { range -> loadAnimePage(range.page) },
                onDismiss = { showRangePickerSheet = false },
            )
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
                        IconButton(onClick = onResume, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = "Verify playback to resume",
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status == DownloadStatus.COMPLETED && entry.isMp4 -> {
                        IconButton(onClick = onOpenExternal, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = "Open in external player",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status.isPendingOrActive && entry.status != DownloadStatus.MUXING -> {
                        IconButton(onClick = onPause, modifier = Modifier.size(48.dp)) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                    entry.status.isResumable -> {
                        IconButton(onClick = onResume, modifier = Modifier.size(48.dp)) {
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
            ScaleProgressBar(
                progress = entry.progressFraction.coerceIn(0f, 1f),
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
    showDownloadAction: Boolean = true,
    highlighted: Boolean = false,
    isCurrent: Boolean = false,
    onDownloadClick: () -> Unit,
    onPauseDownload: () -> Unit,
    onResumeDownload: () -> Unit,
    onManageDownload: (DownloadEntry) -> Unit,
    onCastClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val frac = if (progress != null) TrackLogic.progressFraction(progress.positionMs, progress.durationMs) else 0f
    val watched = progress != null && TrackLogic.isCompleted(progress.positionMs, progress.durationMs)
    val rowStateDesc = buildList {
        if (highlighted) add("Targeted episode ${episode.num}")
        if (isCurrent) add("Current episode")
        if (watched) add("Watched")
        else if (progress != null && progress.positionMs > 5_000L) add("${TrackLogic.formatTimeMs(progress.positionMs)} watched")
    }.joinToString(", ")

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(
                when {
                    highlighted -> Modifier
                        .padding(horizontal = MirrorDimens.ScreenHorizontal - 6.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MirrorColors.AccentMuted.copy(alpha = 0.28f))
                        .border(1.dp, MirrorColors.Accent.copy(alpha = 0.7f), RoundedCornerShape(10.dp))
                    isCurrent -> Modifier
                        .padding(horizontal = MirrorDimens.ScreenHorizontal - 6.dp, vertical = 2.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MirrorColors.Surface1)
                        .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
                    else -> Modifier
                },
            )
            .semantics {
                if (rowStateDesc.isNotEmpty()) stateDescription = rowStateDesc
            }
            .clickable(onClick = onClick)
            .padding(
                horizontal = if (highlighted || isCurrent) 8.dp else MirrorDimens.ScreenHorizontal,
                vertical = 8.dp,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(when {
                        LocalConfiguration.current.screenWidthDp < 360 || onCastClick != null -> 84.dp
                        LocalConfiguration.current.screenWidthDp < 420 -> 104.dp
                        else -> 126.dp
                    })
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
                    ScaleProgressBar(
                        progress = frac,
                        color = if (watched) MirrorColors.TextSecondary else MirrorColors.Accent,
                        trackColor = Color(0x44FFFFFF),
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .height(3.dp),
                    )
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
                    if (isCurrent) add("Current")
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
                            color = when {
                                isCurrent -> MirrorColors.Accent
                                watched -> MirrorColors.Success
                                else -> MirrorColors.TextSecondary
                            },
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
                    val dlSummary = downloadStatusInlineSummary(download, downloadMetrics)
                    if (download.needsOtpVerification) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 48.dp)
                                .clickable(onClick = onResumeDownload),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = dlSummary,
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(color = dlColor),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Text(
                            text = dlSummary,
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(color = dlColor),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            if (onCastClick != null) {
                IconButton(onClick = onCastClick, modifier = Modifier.size(48.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.CastConnected,
                        contentDescription = "Play episode on TV",
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }

            if (showDownloadAction) {
                DownloadStatusButton(
                    entry = download,
                    metrics = downloadMetrics,
                    onStartDownload = onDownloadClick,
                    onPause = onPauseDownload,
                    onResume = onResumeDownload,
                    onManage = onManageDownload,
                    modifier = Modifier.size(48.dp),
                )
            }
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
