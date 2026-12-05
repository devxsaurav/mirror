package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveSeriesPrimaryCta
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.accessiblePosterLabel
import com.personal.mirror.tv.resolveQueueForSeriesCta
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvDetailScreen(
    ott: Ott,
    titleId: String,
    api: NetMirrorClient,
    local: LocalRepository,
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
    var detail by remember(ott, titleId) { mutableStateOf(initialDetail) }
    var loading by remember(ott, titleId) { mutableStateOf(initialDetail == null) }
    var error by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var retryNonce by remember(ott, titleId) { mutableIntStateOf(0) }

    var selectedSeason by remember(ott, titleId) { mutableStateOf<SeasonInfo?>(null) }
    var episodes by remember(ott, titleId) { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    var nextPage by remember(ott, titleId) { mutableStateOf<Int?>(null) }
    var loadingEpisodes by remember(ott, titleId) { mutableStateOf(false) }
    var seasonError by remember(ott, titleId) { mutableStateOf<String?>(null) }
    var epProgressMap by remember(ott, titleId) { mutableStateOf<Map<String, EpisodeProgressEntry>>(emptyMap()) }
    var seasonLoadJob by remember(ott, titleId) { mutableStateOf<Job?>(null) }
    var pendingFocusEpisodeId by remember(ott, titleId) { mutableStateOf<String?>(null) }
    val newEpisodeFocus = remember(ott, titleId) { FocusRequester() }

    fun loadSeason(d: TitleDetail, season: SeasonInfo) {
        seasonLoadJob?.cancel()
        selectedSeason = season
        seasonError = null
        if (season.id == d.selectedSeasonId && d.episodes != null) {
            episodes = d.episodes!!.items
            nextPage = d.episodes!!.nextPage
            loadingEpisodes = false
            return
        }
        episodes = emptyList()
        nextPage = null
        loadingEpisodes = true
        seasonLoadJob = scope.launch {
            runCatching { api.season(d.ott, season.id, page = 1) }
                .onSuccess { page ->
                    if (selectedSeason?.id == season.id) {
                        episodes = page.items
                        nextPage = page.nextPage
                    }
                }
                .onFailure { err ->
                    if (selectedSeason?.id == season.id) {
                        seasonError = err.message ?: "Unable to load episodes"
                    }
                }
            if (selectedSeason?.id == season.id) {
                loadingEpisodes = false
            }
        }
    }

    fun loadMoreEpisodes(d: TitleDetail, season: SeasonInfo, pageNum: Int) {
        if (loadingEpisodes) return
        loadingEpisodes = true
        seasonError = null
        seasonLoadJob = scope.launch {
            runCatching { api.season(d.ott, season.id, page = pageNum) }
                .onSuccess { page ->
                    if (selectedSeason?.id == season.id) {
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
                    if (selectedSeason?.id == season.id) {
                        seasonError = err.message ?: "Unable to load more episodes"
                    }
                }
            if (selectedSeason?.id == season.id) {
                loadingEpisodes = false
            }
        }
    }

    LaunchedEffect(ott, titleId, retryNonce) {
        epProgressMap = local.getEpisodeProgressMap(ott, titleId)
        val cached = detail
        if (cached != null && retryNonce == 0) {
            loading = false
            if (cached.isSeries && cached.seasons.isNotEmpty() && selectedSeason == null) {
                val prefSeasonId = historyEntry?.lastSeasonId?.takeIf { it.isNotBlank() }
                    ?: cached.selectedSeasonId.takeIf { it.isNotBlank() }
                val initial = cached.seasons.firstOrNull { it.id == prefSeasonId } ?: cached.seasons.first()
                loadSeason(cached, initial)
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
                    val prefSeasonId = historyEntry?.lastSeasonId?.takeIf { it.isNotBlank() }
                        ?: d.selectedSeasonId.takeIf { it.isNotBlank() }
                    val initial = d.seasons.firstOrNull { it.id == prefSeasonId } ?: d.seasons.first()
                    loadSeason(d, initial)
                }
            }
            .onFailure { error = it.message ?: "Unable to load title details" }
        loading = false
    }

    LaunchedEffect(pendingFocusEpisodeId, episodes.size) {
        if (pendingFocusEpisodeId != null) {
            withFrameNanos { }
            runCatching { newEpisodeFocus.requestFocus() }
            pendingFocusEpisodeId = null
        }
    }

    LaunchedEffect(historyEntry?.updatedAt) {
        epProgressMap = local.getEpisodeProgressMap(ott, titleId)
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
                    title = "Failed to load details",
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
    val context = LocalContext.current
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

    fun playEpisode(ep: EpisodeItem, season: SeasonInfo) {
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
                seasonId = season.id,
                seasonNum = season.number,
                episodeNum = ep.num,
                episodeTitle = ep.title,
                stillUrl = ep.still.ifBlank { d.backdrop },
                startPositionMs = startPos,
                queue = episodes,
            ),
        )
    }

    val seriesCta = remember(d.isSeries, selectedSeason, episodes, historyEntry, epProgressMap) {
        if (!d.isSeries) {
            null
        } else {
            resolveSeriesPrimaryCta(
                selectedSeason = selectedSeason ?: d.seasons.firstOrNull(),
                episodes = episodes,
                historyEntry = historyEntry,
                episodeProgress = epProgressMap,
                defaultStillUrl = d.backdrop.ifBlank { d.poster },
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

                    val meta = listOfNotNull(
                        d.year.takeIf { it.isNotBlank() },
                        d.runtime.takeIf { it.isNotBlank() },
                        if (d.isSeries && d.seasons.isNotEmpty()) {
                            if (d.seasons.size == 1) "1 Season" else "${d.seasons.size} Seasons"
                        } else {
                            null
                        },
                        d.quality.takeIf { it.isNotBlank() },
                    ).joinToString("  ·  ")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(TvColors.ottDot(d.ott)),
                        )
                        Text(
                            text = d.ott.displayName.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(color = TvColors.TextPrimary),
                        )
                        if (d.rating.isNotBlank()) {
                            Text(
                                text = d.rating,
                                style = MaterialTheme.typography.labelSmall.copy(color = TvColors.TextSecondary),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(Color(0x26FFFFFF))
                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                        if (meta.isNotBlank()) {
                            Text(text = meta, style = MaterialTheme.typography.labelMedium, color = TvColors.TextSecondary)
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
                                            selectedSeasonId = selectedSeason?.id,
                                            ctaSeasonId = cta.seasonId,
                                            loadedEpisodes = episodes,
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

        // Series Seasons & Episodes
        if (d.isSeries && d.seasons.isNotEmpty()) {
            item(key = "seasons") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                        val season = selectedSeason ?: d.seasons.first()
                        TvStateMessage(
                            title = "Could not load ${season.label}",
                            subtitle = seasonError.orEmpty(),
                            actionLabel = "Retry",
                            onAction = { loadSeason(d, season) },
                            liveAnnounce = true,
                        )
                    } else if (episodes.isNotEmpty()) {
                        val season = selectedSeason ?: d.seasons.first()
                        androidx.compose.runtime.key(season.id) {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                                modifier = Modifier
                                    .focusRestorer()
                                    .focusGroup(),
                            ) {
                                itemsIndexed(episodes, key = { idx, ep -> "ep_${idx}_${ep.id}" }) { _, ep ->
                                    val prog = epProgressMap[ep.id]
                                    TvEpisodeCard(
                                        episode = ep,
                                        progress = prog,
                                        fallbackImg = d.backdrop.ifBlank { d.poster },
                                        onClick = { playEpisode(ep, season) },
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
                                            onClick = { loadMoreEpisodes(d, season, nextPage!!) },
                                            modifier = Modifier
                                                .width(160.dp)
                                                .height(142.dp),
                                            focusedBackgroundColor = TvColors.ActionPrimaryBg,
                                            role = Role.Button,
                                            contentDescription = if (loadingEpisodes) "Loading more episodes" else "Load more episodes",
                                        ) { focused ->
                                            Box(
                                                modifier = Modifier.fillMaxSize(),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                if (loadingEpisodes) {
                                                    CircularProgressIndicator(
                                                        color = if (focused) TvColors.ActionPrimaryFg else TvColors.Accent,
                                                        modifier = Modifier.size(24.dp),
                                                    )
                                                } else {
                                                    Text(
                                                        text = "Load More\nEpisodes",
                                                        style = MaterialTheme.typography.labelLarge,
                                                        color = if (focused) TvColors.ActionPrimaryFg else TvColors.Accent,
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
                                title = "",
                                contentDescription = accessiblePosterLabel(
                                    title = "",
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
    }
}

@Composable
private fun TvEpisodeCard(
    episode: EpisodeItem,
    progress: EpisodeProgressEntry?,
    fallbackImg: String,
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
    val accessibleTitle = remember(episode.num, episode.title, episode.runtime, completed, ratio) {
        buildString {
            append("Episode ${episode.num}")
            if (episode.title.isNotBlank()) append(": ${episode.title}")
            if (episode.runtime.isNotBlank()) append(", ${episode.runtime}")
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
                .height(140.dp),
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
                            .fillMaxWidth(ratio)
                            .height(3.5.dp)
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
