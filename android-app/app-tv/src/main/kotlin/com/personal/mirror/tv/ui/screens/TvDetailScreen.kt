package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.anime.AnimePlaybackPrefs
import com.personal.mirror.data.anime.EpisodeJumpValidation
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.discovery.CastMember
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveSeriesPrimaryCta
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.accessiblePosterLabel
import com.personal.mirror.tv.friendlyTvError
import com.personal.mirror.tv.resolveEditionForSeason
import com.personal.mirror.tv.resolveInitialSeasonAndEdition
import com.personal.mirror.tv.resolveQueueForSeriesCta
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvEpisodeJumpDialog
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.ui.components.TvTitleCastRow
import com.personal.mirror.tv.ui.components.tvSanitizeCastMembers
import com.personal.mirror.tv.ui.discovery.TvMovieDiscoveryLogic
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvDetailScreen(
    ott: Ott,
    titleId: String,
    api: NetMirrorClient,
    local: LocalRepository,
    prefs: AppPrefs = TvMirrorApp.instance.prefs,
    initialDetail: TitleDetail? = null,
    onDetailLoaded: (TitleDetail) -> Unit = {},
    listState: LazyListState = rememberLazyListState(),
    isBookmarked: Boolean,
    historyEntry: WatchHistoryEntry?,
    onBack: () -> Unit,
    onToggleBookmark: (TitleDetail) -> Unit,
    onPlay: (PlayRequest) -> Unit,
    onOpenRelated: (Ott, String) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val animePrefs = remember(context) { AnimePlaybackPrefs.get(context) }
    val defaultAnimeAudio by animePrefs.defaultAudio.collectAsState()

    var detail by remember(ott, titleId) { mutableStateOf(initialDetail) }
    var imdbRating by remember(ott, titleId) { mutableStateOf<Double?>(null) }
    var castMembers by remember(ott, titleId) { mutableStateOf<List<CastMember>>(emptyList()) }
    val castStripOpen by prefs.castStripOpen.collectAsState()
    var loading by remember(ott, titleId) { mutableStateOf(initialDetail == null) }
    var error by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var retryNonce by remember(ott, titleId) { mutableIntStateOf(0) }

    var selectedSeason by remember(ott, titleId) { mutableStateOf<SeasonInfo?>(null) }
    var selectedSeasonId by remember(ott, titleId) { mutableStateOf("") }
    var episodes by remember(ott, titleId) { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    var firstLoadedPage by remember(ott, titleId) { mutableIntStateOf(1) }
    var firstEpisodeOfSeason by remember(ott, titleId) { mutableStateOf<EpisodeItem?>(null) }
    var nextPage by remember(ott, titleId) { mutableStateOf<Int?>(null) }
    var loadingEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var loadingEarlierEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var seasonError by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var epProgressMap by remember(ott, titleId) { mutableStateOf<Map<String, EpisodeProgressEntry>>(emptyMap()) }
    var seasonLoadJob by remember(ott, titleId) { mutableStateOf<Job?>(null) }
    var pendingFocusEpisodeId by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var highlightedEpisodeId by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var showJumpDialog by remember(ott, titleId) { mutableStateOf(false) }
    var jumpDialogWindowOpen by remember(ott, titleId) { mutableStateOf(false) }
    var jumpingToEpisode by remember(ott, titleId) { mutableStateOf(false) }
    var jumpError by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var restoreJumpButtonFocus by remember(ott, titleId) { mutableStateOf(false) }
    var lastJumpReleasedCount by remember(ott, titleId) { mutableStateOf(0) }
    val newEpisodeFocus = remember(ott, titleId) { FocusRequester() }
    val jumpButtonFocus = remember(ott, titleId) { FocusRequester() }

    fun loadSeason(
        d: TitleDetail,
        season: SeasonInfo,
        targetSeasonId: String = if (d.ott == Ott.ANIME) {
            AnimeEpisodeUxLogic.resolveSeasonIdForSelection(
                season = season,
                currentSeasonId = selectedSeasonId,
                defaultAudio = defaultAnimeAudio,
                historyEntry = historyEntry,
                episodeProgress = epProgressMap,
            )
        } else {
            resolveEditionForSeason(season, selectedSeasonId, defaultAnimeAudio)
        },
    ) {
        seasonLoadJob?.cancel()
        selectedSeason = season
        selectedSeasonId = targetSeasonId
        firstLoadedPage = 1
        firstEpisodeOfSeason = null
        highlightedEpisodeId = null
        jumpError = null
        seasonError = null
        if (targetSeasonId == d.selectedSeasonId && d.episodes != null) {
            episodes = d.episodes!!.items
            firstEpisodeOfSeason = d.episodes!!.items.firstOrNull()
            nextPage = d.episodes!!.nextPage
            loadingEpisodes = false
            return
        }
        if (
            d.ott == Ott.ANIME &&
            d.episodes != null &&
            AnimeEpisodeUxLogic.seasonMatchesId(season, d.selectedSeasonId)
        ) {
            val targetAudio = AnimeCanonicalId.audioOf(targetSeasonId) ?: defaultAnimeAudio
            val remapped = AnimeEpisodeUxLogic.remapEpisodesToAudio(d.episodes!!.items, targetAudio)
            episodes = remapped
            firstEpisodeOfSeason = remapped.firstOrNull()
            nextPage = d.episodes!!.nextPage
            loadingEpisodes = false
            return
        }
        episodes = emptyList()
        nextPage = null
        loadingEpisodes = true
        seasonLoadJob = scope.launch {
            runCatching { api.season(d.ott, targetSeasonId, page = 1) }
                .onSuccess { page ->
                    if (selectedSeasonId == targetSeasonId) {
                        episodes = page.items
                        firstEpisodeOfSeason = page.items.firstOrNull()
                        firstLoadedPage = 1
                        nextPage = page.nextPage
                    }
                }
                .onFailure { err ->
                    if (selectedSeasonId == targetSeasonId) {
                        seasonError = friendlyTvError(err, "Couldn't load episodes. Try again.")
                    }
                }
            if (selectedSeasonId == targetSeasonId) {
                loadingEpisodes = false
            }
        }
    }

    fun loadEarlierEpisodes(d: TitleDetail, seasonId: String) {
        if (loadingEarlierEpisodes || firstLoadedPage <= 1) return
        val prevPage = firstLoadedPage - 1
        loadingEarlierEpisodes = true
        seasonError = null
        seasonLoadJob = scope.launch {
            runCatching { api.season(d.ott, seasonId, page = prevPage) }
                .onSuccess { page ->
                    if (selectedSeasonId == seasonId && page.items.isNotEmpty()) {
                        val existing = episodes.map { it.id }.toSet()
                        val prepended = page.items.filterNot { it.id in existing }
                        episodes = prepended + episodes
                        firstLoadedPage = prevPage
                        if (prevPage == 1) {
                            firstEpisodeOfSeason = page.items.firstOrNull()
                        }
                        if (prepended.isNotEmpty()) {
                            pendingFocusEpisodeId = prepended.last().id
                        }
                    }
                }
                .onFailure { err ->
                    if (selectedSeasonId == seasonId) {
                        seasonError = friendlyTvError(err, "Couldn't load earlier episodes. Try again.")
                    }
                }
            if (selectedSeasonId == seasonId) {
                loadingEarlierEpisodes = false
            }
        }
    }

    fun loadMoreEpisodes(d: TitleDetail, seasonId: String, pageNum: Int) {
        if (loadingEpisodes) return
        loadingEpisodes = true
        seasonError = null
        seasonLoadJob = scope.launch {
            runCatching { api.season(d.ott, seasonId, page = pageNum) }
                .onSuccess { page ->
                    if (selectedSeasonId == seasonId) {
                        val existing = episodes.map { it.id }.toSet()
                        val appended = page.items.filterNot { it.id in existing }
                        episodes = episodes + appended
                        nextPage = page.nextPage
                        if (appended.isNotEmpty()) {
                            pendingFocusEpisodeId = appended.first().id
                        }
                    }
                }
                .onFailure { err ->
                    if (selectedSeasonId == seasonId) {
                        seasonError = friendlyTvError(err, "Couldn't load more episodes. Try again.")
                    }
                }
            if (selectedSeasonId == seasonId) {
                loadingEpisodes = false
            }
        }
    }

    fun submitEpisodeJump(d: TitleDetail, season: SeasonInfo, seasonId: String, rawInput: String) {
        val releasedCount = maxOf(season.episodeCount, episodes.maxOfOrNull { it.num } ?: 0)
        when (val validation = AnimeEpisodeUxLogic.validateEpisodeJump(rawInput, releasedCount)) {
            is EpisodeJumpValidation.Invalid -> {
                jumpError = validation.message
            }
            is EpisodeJumpValidation.Valid -> {
                jumpError = null
                val alreadyLoaded = episodes.firstOrNull { it.num == validation.episodeNum }
                if (alreadyLoaded != null) {
                    highlightedEpisodeId = alreadyLoaded.id
                    pendingFocusEpisodeId = alreadyLoaded.id
                    showJumpDialog = false
                    return
                }
                if (jumpingToEpisode) return
                jumpingToEpisode = true
                seasonLoadJob?.cancel()
                seasonLoadJob = scope.launch {
                    runCatching { api.season(d.ott, seasonId, page = validation.page) }
                        .onSuccess { page ->
                            if (selectedSeasonId == seasonId) {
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
                                    highlightedEpisodeId = targetEp.id
                                    pendingFocusEpisodeId = targetEp.id
                                    showJumpDialog = false
                                }
                            }
                        }
                        .onFailure { err ->
                            if (selectedSeasonId == seasonId) {
                                jumpError = friendlyTvError(err, "Couldn't load episode ${validation.episodeNum}.")
                            }
                        }
                    jumpingToEpisode = false
                }
            }
        }
    }

    LaunchedEffect(ott, titleId, retryNonce) {
        val progMap = local.getEpisodeProgressMap(ott, titleId)
        epProgressMap = progMap
        val cached = detail
        if (cached != null && retryNonce == 0) {
            loading = false
            if (cached.isSeries && cached.seasons.isNotEmpty() && selectedSeason == null) {
                val initial = if (cached.ott == Ott.ANIME) {
                    AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
                        seasons = cached.seasons,
                        historyEntry = historyEntry,
                        episodeProgress = progMap,
                        defaultAudio = defaultAnimeAudio,
                        detailSelectedSeasonId = cached.selectedSeasonId,
                    )
                } else {
                    val prefSeasonId = historyEntry?.lastSeasonId?.takeIf { it.isNotBlank() }
                        ?: cached.selectedSeasonId.takeIf { it.isNotBlank() }
                    resolveInitialSeasonAndEdition(cached.seasons, prefSeasonId, defaultAnimeAudio)
                }
                initial?.let { (season, activeId) ->
                    loadSeason(cached, season, activeId)
                }
            }
            return@LaunchedEffect
        }
        loading = true
        error = null
        runCatching { api.title(ott, titleId) }
            .onSuccess { d ->
                detail = d
                onDetailLoaded(d)
                if (d.isSeries && d.seasons.isNotEmpty()) {
                    val initial = if (d.ott == Ott.ANIME) {
                        AnimeEpisodeUxLogic.resolveInitialAnimeSeasonAndId(
                            seasons = d.seasons,
                            historyEntry = historyEntry,
                            episodeProgress = progMap,
                            defaultAudio = defaultAnimeAudio,
                            detailSelectedSeasonId = d.selectedSeasonId,
                        )
                    } else {
                        val prefSeasonId = historyEntry?.lastSeasonId?.takeIf { it.isNotBlank() }
                            ?: d.selectedSeasonId.takeIf { it.isNotBlank() }
                        resolveInitialSeasonAndEdition(d.seasons, prefSeasonId, defaultAnimeAudio)
                    }
                    initial?.let { (season, activeId) ->
                        loadSeason(d, season, activeId)
                    }
                }
            }
            .onFailure { error = friendlyTvError(it, "Couldn't load this title. Try again.") }
        loading = false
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
            castMembers = tvSanitizeCastMembers(resolved)
        }
    }

    LaunchedEffect(historyEntry?.updatedAt, defaultAnimeAudio) {
        val updatedProg = local.getEpisodeProgressMap(ott, titleId)
        epProgressMap = updatedProg
        val curSeason = selectedSeason
        if (ott == Ott.ANIME && curSeason != null) {
            val desiredId = AnimeEpisodeUxLogic.resolveActiveAnimeSeasonId(
                season = curSeason,
                historyEntry = historyEntry,
                episodeProgress = updatedProg,
                defaultAudio = defaultAnimeAudio,
            )
            if (desiredId.isNotBlank() && desiredId != selectedSeasonId) {
                val desiredAudio = AnimeCanonicalId.audioOf(desiredId) ?: defaultAnimeAudio
                selectedSeasonId = desiredId
                episodes = AnimeEpisodeUxLogic.remapEpisodesToAudio(episodes, desiredAudio)
                firstEpisodeOfSeason = firstEpisodeOfSeason?.let {
                    it.copy(id = AnimeCanonicalId.withAudio(it.id, desiredAudio))
                }
                highlightedEpisodeId = highlightedEpisodeId?.let {
                    AnimeCanonicalId.withAudio(it, desiredAudio)
                }
            }
        }
    }

    LaunchedEffect(restoreJumpButtonFocus, showJumpDialog, jumpDialogWindowOpen) {
        if (restoreJumpButtonFocus && !showJumpDialog && !jumpDialogWindowOpen) {
            withFrameNanos { }
            runCatching { jumpButtonFocus.requestFocus() }
            restoreJumpButtonFocus = false
        }
    }

    if (loading && detail == null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TvColors.Canvas),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator(color = TvColors.Accent)
        }
        return
    }

    if (error != null && detail == null) {
        val retryFocus = remember { FocusRequester() }
        LaunchedEffect(error) { runCatching { retryFocus.requestFocus() } }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TvColors.Canvas),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                TvStateMessage(
                    title = "Couldn't load this title",
                    subtitle = error.orEmpty(),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        label = "Retry",
                        primary = true,
                        onClick = { retryNonce++ },
                        modifier = Modifier.focusRequester(retryFocus),
                    )
                    TvActionButton(
                        label = "Go Back",
                        icon = Icons.AutoMirrored.Rounded.ArrowBack,
                        onClick = onBack,
                    )
                }
            }
        }
        return
    }

    val d = detail ?: return
    val primaryFocus = remember(d.id) { FocusRequester() }
    val secondaryFocus = remember(d.id) { FocusRequester() }
    var hasPlacedInitialFocus by remember(d.id) { mutableStateOf(false) }
    var secondaryCurrentlyFocused by remember(d.id) { mutableStateOf(false) }

    fun playMovie() {
        val resumePos = if (historyEntry != null && !TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)) {
            historyEntry.positionMs
        } else {
            0L
        }
        onPlay(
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
                stillUrl = d.backdrop.ifBlank { d.poster },
                startPositionMs = resumePos,
            ),
        )
    }

    val activeSeasonId = selectedSeasonId.ifBlank { selectedSeason?.id.orEmpty() }

    fun playEpisode(ep: EpisodeItem, season: SeasonInfo) {
        highlightedEpisodeId = null
        val prog = epProgressMap[ep.id]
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
                seasonId = activeSeasonId.ifBlank { season.id },
                seasonNum = season.number,
                episodeNum = ep.num,
                episodeTitle = ep.title,
                stillUrl = ep.still.ifBlank { d.backdrop },
                startPositionMs = startPos,
                queue = episodes,
            ),
        )
    }

    val ctaEpisodes = remember(episodes, firstLoadedPage, firstEpisodeOfSeason) {
        val firstEp = firstEpisodeOfSeason
        if (firstLoadedPage > 1 && firstEp != null && episodes.none { it.id == firstEp.id }) {
            listOf(firstEp) + episodes
        } else {
            episodes
        }
    }
    val seriesCta = remember(d.isSeries, selectedSeason, activeSeasonId, ctaEpisodes, historyEntry, epProgressMap) {
        if (!d.isSeries) {
            null
        } else {
            resolveSeriesPrimaryCta(
                selectedSeason = selectedSeason ?: d.seasons.firstOrNull(),
                episodes = ctaEpisodes,
                historyEntry = historyEntry,
                episodeProgress = epProgressMap,
                defaultStillUrl = d.backdrop.ifBlank { d.poster },
                selectedSeasonId = activeSeasonId,
            )
        }
    }

    val primaryCtaEnabled = !d.isSeries || seriesCta != null || episodes.isNotEmpty()
    LaunchedEffect(d.id, primaryCtaEnabled) {
        if (!hasPlacedInitialFocus) {
            hasPlacedInitialFocus = true
            if (primaryCtaEnabled) {
                runCatching { primaryFocus.requestFocus() }
            } else {
                runCatching { secondaryFocus.requestFocus() }
            }
        } else if (primaryCtaEnabled && secondaryCurrentlyFocused) {
            // Only promote focus from Watchlist -> Play if the user hasn't navigated away manually
            runCatching { primaryFocus.requestFocus() }
        }
    }
    val primaryCtaLabel = if (!d.isSeries) {
        if (historyEntry != null && historyEntry.positionMs > 15_000L && !TrackLogic.isCompleted(historyEntry.positionMs, historyEntry.durationMs)) {
            "Resume Movie"
        } else {
            "Play Movie"
        }
    } else if (seriesCta != null) {
        seriesCta.label
    } else if (loadingEpisodes) {
        "Loading Episodes…"
    } else if (episodes.isEmpty()) {
        "Not Released Yet"
    } else {
        "Play Episode 1"
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(bottom = 48.dp),
        verticalArrangement = Arrangement.spacedBy(22.dp),
    ) {
        // Backdrop cinema header
        item(key = "header") {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 320.dp),
            ) {
                val bg = d.backdrop.ifBlank { d.poster }
                AsyncImage(
                    model = remember(bg) {
                        ImageRequest.Builder(context)
                            .data(bg)
                            .size(1024, 576)
                            .scale(Scale.FILL)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.horizontalGradient(
                                colors = listOf(Color(0xF50B0B0D), Color(0xCC0B0B0D), Color(0x330B0B0D)),
                            ),
                        ),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, TvColors.Canvas),
                                startY = 180f,
                            ),
                        ),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth(0.76f)
                        .padding(horizontal = TvDimens.OverscanHorizontal, vertical = 22.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = d.title,
                        style = MaterialTheme.typography.headlineLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )

                    val immediateImdbRating = remember(d.ott, d.id, d.isSeries, d.title, d.year, d.imdbRating) {
                        MovieDiscovery.cachedImdbRating(d)
                    }
                    val effectiveImdbRating = imdbRating ?: immediateImdbRating
                    val metaLayout = TvMovieDiscoveryLogic.buildDetailMetaLayout(d, effectiveImdbRating)
                    val trailingMeta = metaLayout.trailingItems.joinToString("  ·  ")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = d.ott.displayName,
                            style = MaterialTheme.typography.labelSmall.copy(color = TvColors.TextPrimary),
                        )
                        if (metaLayout.certificate != null) {
                            Text(text = "·", style = MaterialTheme.typography.labelMedium, color = TvColors.TextTertiary)
                            Text(
                                text = metaLayout.certificate,
                                style = MaterialTheme.typography.labelSmall.copy(color = TvColors.TextSecondary),
                            )
                        }
                        if (metaLayout.year != null) {
                            Text(
                                text = metaLayout.year,
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                        }
                        if (metaLayout.imdbLabel != null) {
                            if (metaLayout.year != null) {
                                Text(text = "·", style = MaterialTheme.typography.labelMedium, color = TvColors.TextTertiary)
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = TvColors.Accent,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = metaLayout.imdbLabel,
                                    style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                                    color = TvColors.TextPrimary,
                                )
                            }
                        }
                        if (trailingMeta.isNotBlank()) {
                            if (metaLayout.year != null || metaLayout.imdbLabel != null) {
                                Text(text = "·", style = MaterialTheme.typography.labelMedium, color = TvColors.TextTertiary)
                            }
                            Text(text = trailingMeta, style = MaterialTheme.typography.labelMedium, color = TvColors.TextSecondary)
                        }
                    }

                    if (d.langs.isNotEmpty()) {
                        val langSummary = remember(d.langs) {
                            d.langs.map { it.label }.distinct().take(6).joinToString(" · ")
                        }
                        Text(
                            text = "Audio: $langSummary",
                            style = MaterialTheme.typography.labelSmall,
                            color = TvColors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (d.desc.isNotBlank()) {
                        Text(
                            text = d.desc,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TvColors.TextSecondary,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    Spacer(Modifier.height(4.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvActionButton(
                            label = primaryCtaLabel,
                            icon = Icons.Rounded.PlayArrow,
                            primary = true,
                            enabled = primaryCtaEnabled,
                            modifier = Modifier.focusRequester(primaryFocus),
                            onClick = {
                                if (!d.isSeries) {
                                    playMovie()
                                } else {
                                    val season = selectedSeason ?: d.seasons.firstOrNull()
                                    val cta = seriesCta
                                    if (cta != null) {
                                        val matchingQueue = resolveQueueForSeriesCta(
                                            selectedSeasonId = activeSeasonId,
                                            ctaSeasonId = cta.seasonId,
                                            loadedEpisodes = episodes,
                                            ctaContentId = cta.contentId,
                                        )
                                        onPlay(
                                            PlayRequest(
                                                ott = d.ott,
                                                titleId = d.id,
                                                title = d.title,
                                                isSeries = true,
                                                poster = d.poster,
                                                backdrop = d.backdrop,
                                                contentId = cta.contentId,
                                                seasonId = cta.seasonId,
                                                seasonNum = cta.seasonNum,
                                                episodeNum = cta.episodeNum,
                                                episodeTitle = cta.episodeTitle,
                                                stillUrl = cta.stillUrl.ifBlank { d.backdrop },
                                                startPositionMs = cta.startPositionMs,
                                                queue = matchingQueue,
                                            ),
                                        )
                                    } else {
                                        val firstEp = episodes.firstOrNull()
                                        if (firstEp != null && season != null) {
                                            playEpisode(firstEp, season)
                                        }
                                    }
                                }
                            },
                        )

                        TvActionButton(
                            label = if (isBookmarked) "In Watchlist" else "Add to Watchlist",
                            icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            onClick = { onToggleBookmark(d) },
                            modifier = Modifier
                                .focusRequester(secondaryFocus)
                                .onFocusChanged { secondaryCurrentlyFocused = it.isFocused },
                        )

                        TvActionButton(
                            label = "Back",
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            onClick = onBack,
                        )
                    }
                }
            }
        }

        // A3: For movies keep Cast above related; for series show Episodes, More like this, then Cast.
        if (!d.isSeries && castMembers.isNotEmpty()) {
            item(key = "cast_row") {
                TvTitleCastRow(
                    members = castMembers,
                    open = castStripOpen,
                    onToggle = { prefs.setCastStripOpen(!prefs.currentCastStripOpen()) },
                )
            }
        }

        // Series Seasons & Episodes
        if (d.isSeries && d.seasons.isNotEmpty()) {
            item(key = "seasons") {
                val activeSeason = selectedSeason ?: d.seasons.first()
                val seasonKey = activeSeasonId.ifBlank { activeSeason.id }
                val releasedCount = maxOf(activeSeason.episodeCount, episodes.maxOfOrNull { it.num } ?: 0)
                val showEpisodeJump = AnimeEpisodeUxLogic.shouldShowEpisodeJump(
                    ott = d.ott,
                    releasedEpisodeCount = releasedCount,
                    loadedEpisodeCount = episodes.size,
                    hasNextPage = nextPage != null,
                )
                val episodeRowState = remember(seasonKey) { LazyListState() }

                LaunchedEffect(pendingFocusEpisodeId, episodes, firstLoadedPage, showJumpDialog, jumpDialogWindowOpen) {
                    if (showJumpDialog || jumpDialogWindowOpen) return@LaunchedEffect
                    val targetId = pendingFocusEpisodeId ?: return@LaunchedEffect
                    val epIdx = episodes.indexOfFirst { it.id == targetId }
                    if (epIdx >= 0) {
                        val rowIdx = epIdx + if (firstLoadedPage > 1) 1 else 0
                        runCatching { episodeRowState.scrollToItem(rowIdx) }
                        withFrameNanos { }
                        withFrameNanos { }
                        runCatching { newEpisodeFocus.requestFocus() }
                        pendingFocusEpisodeId = null
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .focusRestorer()
                            .focusGroup(),
                    ) {
                        itemsIndexed(d.seasons, key = { idx, season -> "season_${idx}_${season.id}" }) { _, season ->
                            val chipLabel = if (season.episodeCount > 0) {
                                "${season.label} (${season.episodeCount})"
                            } else {
                                season.label
                            }
                            TvFilterChip(
                                label = chipLabel,
                                selected = selectedSeason?.id == season.id,
                                onClick = { loadSeason(d, season) },
                            )
                        }
                        if (d.ott == Ott.ANIME && activeSeason.editions.size > 1) {
                            val activeAudio = AnimeCanonicalId.audioOf(activeSeasonId) ?: defaultAnimeAudio
                            itemsIndexed(activeSeason.editions, key = { _, ed -> "edition_${ed.id}" }) { _, ed ->
                                TvFilterChip(
                                    label = if (ed.code.equals("dub", ignoreCase = true)) "Dub" else "Sub",
                                    selected = ed.code.equals(activeAudio, ignoreCase = true),
                                    onClick = { loadSeason(d, activeSeason, ed.id) },
                                )
                            }
                        }
                        if (showEpisodeJump) {
                            item(key = "jump_episode_btn") {
                                TvActionButton(
                                    label = "Jump to Ep #",
                                    onClick = {
                                        jumpError = null
                                        showJumpDialog = true
                                    },
                                    modifier = Modifier.focusRequester(jumpButtonFocus),
                                )
                            }
                        }
                    }

                    if (showEpisodeJump && episodes.isNotEmpty() && (firstLoadedPage > 1 || nextPage != null)) {
                        Text(
                            text = "Showing episodes ${episodes.first().num}–${episodes.last().num} of $releasedCount",
                            style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                            color = TvColors.TextTertiary,
                            modifier = Modifier
                                .padding(horizontal = TvDimens.OverscanHorizontal)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    if (loadingEpisodes && episodes.isEmpty()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            CircularProgressIndicator(color = TvColors.Accent, modifier = Modifier.size(28.dp))
                        }
                    } else if (seasonError != null && episodes.isEmpty()) {
                        TvStateMessage(
                            title = "Could not load ${activeSeason.label}",
                            subtitle = seasonError.orEmpty(),
                            actionLabel = "Retry",
                            onAction = { loadSeason(d, activeSeason, activeSeasonId.ifBlank { activeSeason.id }) },
                            liveAnnounce = true,
                        )
                    } else if (episodes.isEmpty()) {
                        TvStateMessage(
                            title = "No released episodes yet",
                            subtitle = "New episodes will appear automatically once they air.",
                        )
                    } else {
                        androidx.compose.runtime.key(seasonKey) {
                            LazyRow(
                                state = episodeRowState,
                                contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                                modifier = Modifier
                                    .focusRestorer()
                                    .focusGroup(),
                            ) {
                                if (firstLoadedPage > 1) {
                                    item(key = "load_earlier") {
                                        val prevRange = AnimeEpisodeUxLogic.episodeRangeForPage(
                                            page = firstLoadedPage - 1,
                                            releasedEpisodeCount = releasedCount,
                                        )
                                        TvFocusableSurface(
                                            onClick = { loadEarlierEpisodes(d, seasonKey) },
                                            modifier = Modifier
                                                .width(160.dp)
                                                .height(142.dp),
                                            focusedBackgroundColor = TvColors.Surface3,
                                            role = Role.Button,
                                            contentDescription = if (loadingEarlierEpisodes) {
                                                "Loading earlier episodes"
                                            } else {
                                                "Load earlier episodes ${prevRange.first} to ${prevRange.last}"
                                            },
                                        ) {
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (loadingEarlierEpisodes) {
                                                    CircularProgressIndicator(
                                                        color = TvColors.Accent,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                } else {
                                                    Text(
                                                        text = "Load Earlier\nEp ${prevRange.first}–${prevRange.last}",
                                                        style = MaterialTheme.typography.labelLarge.merge(TvTabularStyle),
                                                        color = TvColors.TextPrimary,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                                itemsIndexed(episodes, key = { idx, ep -> "ep_${idx}_${ep.id}" }) { _, ep ->
                                    val prog = epProgressMap[ep.id]
                                    TvEpisodeCard(
                                        episode = ep,
                                        progress = prog,
                                        fallbackImg = d.backdrop.ifBlank { d.poster },
                                        highlighted = ep.id == highlightedEpisodeId,
                                        onClick = { playEpisode(ep, activeSeason) },
                                        cardModifier = if (ep.id == pendingFocusEpisodeId) {
                                            Modifier.focusRequester(newEpisodeFocus)
                                        } else {
                                            Modifier
                                        },
                                    )
                                }
                                if (nextPage != null) {
                                    item(key = "load_more") {
                                        TvFocusableSurface(
                                            onClick = { loadMoreEpisodes(d, seasonKey, nextPage!!) },
                                            modifier = Modifier
                                                .width(160.dp)
                                                .height(142.dp),
                                            focusedBackgroundColor = TvColors.Surface3,
                                            role = Role.Button,
                                            contentDescription = if (loadingEpisodes) "Loading more episodes" else "Load more episodes",
                                        ) {
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (loadingEpisodes) {
                                                    CircularProgressIndicator(
                                                        color = TvColors.Accent,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                } else {
                                                    Text(
                                                        text = "Load More\nEpisodes",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = TvColors.TextPrimary,
                                                        textAlign = TextAlign.Center,
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // More Like This
        if (d.suggest.isNotEmpty()) {
            item(key = "related") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "More Like This",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier
                            .padding(horizontal = TvDimens.OverscanHorizontal)
                            .semantics { heading() },
                    )
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        modifier = Modifier
                            .focusRestorer()
                            .focusGroup(),
                    ) {
                        itemsIndexed(d.suggest, key = { idx, item -> "rel_${idx}_${item.id}" }) { idx, item ->
                            TvPosterCard(
                                imageUrl = item.poster,
                                title = item.title,
                                contentDescription = accessiblePosterLabel(
                                    title = item.title,
                                    rowTitle = "More Like This",
                                    index = idx,
                                    total = d.suggest.size,
                                ),
                                width = TvDimens.PortraitWidth,
                                height = TvDimens.PortraitHeight,
                                onClick = { onOpenRelated(item.ott, item.id) },
                            )
                        }
                    }
                }
            }
        }

        // A3: On series pages, Cast sits below More like this so Episodes appear above the fold.
        if (d.isSeries && castMembers.isNotEmpty()) {
            item(key = "cast_row") {
                TvTitleCastRow(
                    members = castMembers,
                    open = castStripOpen,
                    onToggle = { prefs.setCastStripOpen(!prefs.currentCastStripOpen()) },
                )
            }
        }
    }

    if (d.isSeries && d.seasons.isNotEmpty()) {
        val activeSeason = selectedSeason ?: d.seasons.first()
        val seasonKey = activeSeasonId.ifBlank { activeSeason.id }
        val releasedCount = maxOf(activeSeason.episodeCount, episodes.maxOfOrNull { it.num } ?: 0)
        if (showJumpDialog) {
            jumpDialogWindowOpen = true
            lastJumpReleasedCount = releasedCount
        }
        TvEpisodeJumpDialog(
            visible = showJumpDialog,
            releasedEpisodeCount = if (showJumpDialog) releasedCount else lastJumpReleasedCount,
            loading = jumpingToEpisode,
            error = jumpError,
            onClearError = { jumpError = null },
            onSubmit = { raw -> submitEpisodeJump(d, activeSeason, seasonKey, raw) },
            onDismiss = {
                showJumpDialog = false
                jumpError = null
                if (pendingFocusEpisodeId == null) {
                    restoreJumpButtonFocus = true
                }
            },
            onAfterExit = {
                jumpDialogWindowOpen = false
            },
        )
    }
}

@Composable
private fun TvEpisodeCard(
    episode: EpisodeItem,
    progress: EpisodeProgressEntry?,
    fallbackImg: String,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    cardModifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val thumb = episode.still.ifBlank { fallbackImg }
    val completed = progress != null && TrackLogic.isCompleted(progress.positionMs, progress.durationMs)
    val ratio = if (progress != null && progress.durationMs > 0L && !completed) {
        (progress.positionMs.toFloat() / progress.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val accessibleTitle = remember(episode.num, episode.title, episode.runtime, completed, ratio, highlighted) {
        buildString {
            append("Episode ${episode.num}")
            if (episode.title.isNotBlank()) append(": ${episode.title}")
            if (episode.runtime.isNotBlank()) append(", ${episode.runtime}")
            if (highlighted) append(", Jumped target")
            if (completed) append(", Watched")
            else if (ratio > 0f) append(", ${(ratio * 100).toInt()} percent watched")
        }
    }

    Column(
        modifier = Modifier.width(248.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TvFocusableSurface(
            onClick = onClick,
            modifier = cardModifier
                .width(248.dp)
                .height(140.dp)
                .then(
                    if (highlighted) {
                        Modifier.semantics { stateDescription = "Targeted episode ${episode.num}" }
                    } else {
                        Modifier
                    },
                ),
            borderColor = if (highlighted) TvColors.Accent else TvColors.HairlineSubtle,
            doubleRingOnFocus = true,
            role = Role.Button,
            contentDescription = accessibleTitle,
        ) { focused ->
            AsyncImage(
                model = remember(thumb) {
                    ImageRequest.Builder(context)
                        .data(thumb)
                        .size(496, 280)
                        .scale(Scale.FILL)
                        .build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC0B0B0D)),
                            startY = 80f,
                        ),
                    ),
            )
            if (completed) {
                Icon(
                    imageVector = Icons.Rounded.CheckCircle,
                    contentDescription = null,
                    tint = TvColors.Success,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(20.dp),
                )
            }
            if (focused) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(TvColors.ActionPrimaryBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = TvColors.ActionPrimaryFg,
                        modifier = Modifier.size(24.dp),
                    )
                }
            }
            if (episode.runtime.isNotBlank()) {
                Text(
                    text = episode.runtime,
                    style = MaterialTheme.typography.labelSmall,
                    color = TvColors.TextPrimary,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp)
                        .clearAndSetSemantics {}
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xBB0B0B0D))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            if (ratio > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color(0x55FFFFFF)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                scaleX = ratio
                            }
                            .background(TvColors.Accent),
                    )
                }
            }
        }
        Text(
            text = "E${episode.num} · ${episode.title.ifBlank { "Episode ${episode.num}" }}",
            style = MaterialTheme.typography.labelLarge,
            color = TvColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
        if (episode.desc.isNotBlank()) {
            Text(
                text = episode.desc,
                style = MaterialTheme.typography.bodySmall,
                color = TvColors.TextTertiary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}
