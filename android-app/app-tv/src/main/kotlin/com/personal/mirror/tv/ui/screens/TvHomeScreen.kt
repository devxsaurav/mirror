package com.personal.mirror.tv.ui.screens

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.personal.mirror.data.api.HeroSlide
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.accessiblePosterLabel
import com.personal.mirror.tv.shouldAutoRotateHero
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvContinueWatchingCard
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvMovieDiscoverySection
import com.personal.mirror.tv.ui.components.TvOttSegmentedBar
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.discovery.TvDiscoveryQueryKey
import com.personal.mirror.tv.ui.discovery.TvMovieDiscoveryLogic
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvHomeScreen(
    api: NetMirrorClient,
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    cachedFeed: HomeFeed? = null,
    onFeedLoaded: (Ott, HomeFeed) -> Unit = { _, _ -> },
    listState: LazyListState = rememberLazyListState(),
    discoveryMode: DiscoveryMode = DiscoveryMode.TRENDING,
    onDiscoveryModeChange: (DiscoveryMode) -> Unit = {},
    discoveryGenre: String? = null,
    onDiscoveryGenreChange: (String?) -> Unit = {},
    discoveryCache: Map<TvDiscoveryQueryKey, List<DiscoveryMovie>> = emptyMap(),
    onDiscoveryMoviesLoaded: (TvDiscoveryQueryKey, List<DiscoveryMovie>) -> Unit = { _, _ -> },
    discoveryRowListState: LazyListState = rememberLazyListState(),
    onSelectDiscoveryMovie: (DiscoveryMovie) -> Unit = {},
    continueWatching: List<WatchHistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    hasToken: Boolean,
    allowInitialAutoFocus: Boolean,
    entryFocusRequester: FocusRequester,
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onOpenHistoryActions: (WatchHistoryEntry) -> Unit = {},
    onResolveNextEpisode: (WatchHistoryEntry) -> Unit,
    onToggleHeroBookmark: (HeroSlide) -> Unit,
    onOpenAuth: () -> Unit,
) {
    val context = LocalContext.current
    val talkBackEnabled = remember(context) {
        val am = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
        am?.isTouchExplorationEnabled == true
    }
    var feed by remember(selectedOtt) { mutableStateOf(cachedFeed) }
    var loading by remember(selectedOtt) { mutableStateOf(cachedFeed == null) }
    var error by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var heroIndex by remember(selectedOtt) { mutableIntStateOf(0) }
    val resolvedKeys = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var hasAutoFocusedHero by remember { mutableStateOf(false) }
    var topBarHasFocus by remember { mutableStateOf(false) }
    var discoveryRefreshNonce by remember { mutableIntStateOf(0) }

    fun load(force: Boolean) {
        val targetOtt = selectedOtt
        loadJob?.cancel()
        loadJob = scope.launch {
            if (force || feed == null) loading = true
            error = null
            runCatching { api.home(targetOtt, forceRefresh = force) }
                .onSuccess {
                    onFeedLoaded(targetOtt, it)
                    if (selectedOtt == targetOtt) {
                        feed = it
                        heroIndex = 0
                    }
                }
                .onFailure {
                    if (selectedOtt == targetOtt) {
                        error = it.message ?: "Unable to load catalog"
                    }
                }
            if (selectedOtt == targetOtt) {
                loading = false
            }
        }
    }

    LaunchedEffect(selectedOtt) {
        if (cachedFeed != null && feed == null) {
            feed = cachedFeed
            loading = false
        }
        if (feed == null) {
            load(force = false)
        }
    }

    // Place initial D-pad focus directly on the Hero "Watch" CTA once catalog loads
    // (unless the user is already interacting with the sidebar rail or top OTT switcher bar).
    LaunchedEffect(feed) {
        if (!hasAutoFocusedHero && allowInitialAutoFocus && !topBarHasFocus && feed?.slider?.isNotEmpty() == true) {
            hasAutoFocusedHero = true
            runCatching { entryFocusRequester.requestFocus() }
        }
    }

    val activeContinue = remember(continueWatching) {
        continueWatching.filter { isContinueWatchingVisible(it) }.take(14)
    }

    LaunchedEffect(activeContinue) {
        activeContinue.forEach { entry ->
            if (
                entry.isSeries &&
                TrackLogic.isCompleted(entry.positionMs, entry.durationMs) &&
                entry.nextContentId.isEmpty() &&
                !entry.seriesFinished
            ) {
                val key = "${entry.ott.code}:${entry.titleId}:${entry.lastContentId}"
                if (resolvedKeys.add(key)) {
                    onResolveNextEpisode(entry)
                }
            }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(bottom = 52.dp),
        verticalArrangement = Arrangement.spacedBy(TvDimens.SectionGap),
    ) {
        val currentFeed = feed

        // Full-bleed Cinema Hero Stage with ONE stable HomeTopOverlayBar slot outside the
        // loading/loaded branch so switching Netflix <-> Prime <-> Hotstar NEVER unmounts
        // the focused OTT switcher or drops D-pad focus.
        item(key = "hero_stage") {
            val visibleSlides = remember(currentFeed?.slider) { currentFeed?.slider.orEmpty().take(6) }
            val hasSlides = currentFeed != null && visibleSlides.isNotEmpty()
            var heroCtaFocused by remember { mutableStateOf(false) }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(if (hasSlides || loading) 374.dp else 280.dp),
            ) {
                when {
                    hasSlides -> {
                        val safeIdx = heroIndex.coerceIn(0, visibleSlides.lastIndex)
                        val slide = visibleSlides[safeIdx]
                        val bookmarked = bookmarks.any { it.ott == slide.ott && it.titleId == slide.id }

                        LaunchedEffect(
                            selectedOtt,
                            visibleSlides.size,
                            heroIndex,
                            heroCtaFocused,
                            topBarHasFocus,
                            listState.firstVisibleItemIndex,
                            talkBackEnabled,
                        ) {
                            if (
                                shouldAutoRotateHero(
                                    slideCount = visibleSlides.size,
                                    heroCtaFocused = heroCtaFocused,
                                    topBarHasFocus = topBarHasFocus,
                                    firstVisibleItemIndex = listState.firstVisibleItemIndex,
                                    talkBackEnabled = talkBackEnabled,
                                )
                            ) {
                                delay(10_000L)
                                heroIndex = (heroIndex + 1) % visibleSlides.size
                            }
                        }

                        TvCinemaHeroBackdropAndSpotlight(
                            slides = visibleSlides,
                            activeIndex = safeIdx,
                            isBookmarked = bookmarked,
                            primaryFocusRequester = entryFocusRequester,
                            onSpotlightFocusChanged = { heroCtaFocused = it },
                            onPrevSlide = {
                                heroIndex = if (safeIdx == 0) visibleSlides.lastIndex else safeIdx - 1
                            },
                            onNextSlide = { heroIndex = (safeIdx + 1) % visibleSlides.size },
                            onOpen = { onOpenTitle(slide.ott, slide.id) },
                            onToggleBookmark = { onToggleHeroBookmark(slide) },
                        )
                    }

                    loading && currentFeed == null -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 64.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
                        ) {
                            CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp)
                            Text(
                                text = "Loading ${selectedOtt.displayName}…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = TvColors.TextSecondary,
                            )
                        }
                    }

                    error != null && currentFeed == null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            TvStateMessage(
                                title = "Couldn't load ${selectedOtt.displayName}",
                                subtitle = error.orEmpty(),
                                actionLabel = "Retry",
                                onAction = { load(force = true) },
                                liveAnnounce = true,
                            )
                        }
                    }
                }

                // Single, stable overlay bar: NEVER unmounted across OTT switches or loading states.
                HomeTopOverlayBar(
                    selectedOtt = selectedOtt,
                    onSelectOtt = onSelectOtt,
                    hasToken = hasToken,
                    isLoading = loading,
                    onRefresh = {
                        load(force = true)
                        if (TvMovieDiscoveryLogic.shouldShowTvMovieDiscovery(selectedOtt)) {
                            discoveryRefreshNonce++
                        }
                    },
                    onOpenAuth = onOpenAuth,
                    selectedOttFocusRequester = if (!hasSlides) entryFocusRequester else null,
                    heroDownFocusRequester = if (hasSlides) entryFocusRequester else null,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .onFocusChanged { topBarHasFocus = it.hasFocus }
                        .padding(
                            horizontal = TvDimens.OverscanHorizontal,
                            vertical = TvDimens.OverscanVertical,
                        ),
                )
            }
        }

        if (currentFeed == null) return@LazyColumn

        // Continue Watching Rail (cross-OTT)
        if (activeContinue.isNotEmpty()) {
            item(key = "continue_watching") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = TvDimens.OverscanHorizontal),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Continue Watching",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "${activeContinue.size} in progress · Hold OK for options",
                            style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                            color = TvColors.TextTertiary,
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(
                            horizontal = TvDimens.OverscanHorizontal,
                            vertical = 8.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        modifier = Modifier
                            .focusRestorer()
                            .focusGroup(),
                    ) {
                        items(
                            items = activeContinue,
                            key = { "cw_${it.ott.code}_${it.titleId}" },
                        ) { entry ->
                            TvContinueWatchingCard(
                                entry = entry,
                                onClick = { onResumeHistory(entry) },
                                onLongClick = { onOpenHistoryActions(entry) },
                            )
                        }
                    }
                }
            }
        }

        // Global Movie Discovery (non-anime Home, right after Continue Watching and before catalog rails)
        if (TvMovieDiscoveryLogic.shouldShowTvMovieDiscovery(selectedOtt)) {
            item(key = "movie_discovery") {
                TvMovieDiscoverySection(
                    mode = discoveryMode,
                    selectedGenre = discoveryGenre,
                    cachedMovies = discoveryCache,
                    onModeChange = onDiscoveryModeChange,
                    onGenreChange = onDiscoveryGenreChange,
                    onMoviesLoaded = onDiscoveryMoviesLoaded,
                    onSelectMovie = onSelectDiscoveryMovie,
                    refreshNonce = discoveryRefreshNonce,
                    rowListState = discoveryRowListState,
                )
            }
        }

        // Catalog Carousels
        itemsIndexed(
            items = currentFeed.rows,
            key = { idx, row -> "${selectedOtt.code}_row_${idx}_${row.title}" },
        ) { rowIdx, row ->
            if (row.items.isEmpty()) return@itemsIndexed
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TvDimens.OverscanHorizontal),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = row.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { heading() },
                    )
                    Text(
                        text = "${row.items.size} titles",
                        style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                        color = TvColors.TextTertiary,
                    )
                }
                LazyRow(
                    contentPadding = PaddingValues(
                        horizontal = TvDimens.OverscanHorizontal,
                        vertical = 8.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                    modifier = Modifier
                        .focusRestorer()
                        .focusGroup(),
                ) {
                    itemsIndexed(
                        items = row.items,
                        key = { itemIdx, item -> "${selectedOtt.code}_${rowIdx}_${itemIdx}_${item.id}" },
                    ) { itemIdx, item ->
                        TvPosterCard(
                            imageUrl = item.poster,
                            title = item.title,
                            contentDescription = accessiblePosterLabel(
                                title = item.title,
                                rowTitle = row.title,
                                index = itemIdx,
                                total = row.items.size,
                            ),
                            width = if (row.isPortrait) TvDimens.PortraitWidth else TvDimens.LandscapeWidth,
                            height = if (row.isPortrait) TvDimens.PortraitHeight else TvDimens.LandscapeHeight,
                            onClick = { onOpenTitle(item.ott, item.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeTopOverlayBar(
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    hasToken: Boolean,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onOpenAuth: () -> Unit,
    selectedOttFocusRequester: FocusRequester? = null,
    heroDownFocusRequester: FocusRequester? = null,
    modifier: Modifier = Modifier,
) {
    val downToHero = if (heroDownFocusRequester != null) {
        Modifier.focusProperties { down = heroDownFocusRequester }
    } else {
        Modifier
    }

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TvOttSegmentedBar(
                selectedOtt = selectedOtt,
                onSelectOtt = onSelectOtt,
                selectedFocusRequester = selectedOttFocusRequester,
            )
            TvFocusableSurface(
                onClick = onRefresh,
                modifier = Modifier
                    .size(42.dp)
                    .then(downToHero),
                shape = CircleShape,
                backgroundColor = TvColors.GlassBg,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = TvColors.Hairline,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.05f,
                role = Role.Button,
                contentDescription = if (isLoading) "Refreshing catalog" else "Refresh catalog",
            ) { focused ->
                if (isLoading) {
                    CircularProgressIndicator(
                        color = if (focused) TvColors.ActionPrimaryFg else TvColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(16.dp),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextSecondary,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .size(18.dp),
                    )
                }
            }
        }

        // Only surface a single understated sign-in chip when streaming isn't unlocked yet
        // and the active catalog requires a NetMirror token (Anime is 100% keyless).
        if (com.personal.mirror.tv.shouldShowTvSignInChip(hasToken, selectedOtt)) {
            TvFocusableSurface(
                onClick = onOpenAuth,
                modifier = Modifier
                    .height(38.dp)
                    .then(downToHero),
                shape = RoundedCornerShape(10.dp),
                backgroundColor = TvColors.GlassBg,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = TvColors.Hairline,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.03f,
                role = Role.Button,
            ) { focused ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.LockOpen,
                        contentDescription = null,
                        tint = if (focused) TvColors.ActionPrimaryFg else TvColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = "Sign in to stream",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvCinemaHeroBackdropAndSpotlight(
    slides: List<HeroSlide>,
    activeIndex: Int,
    isBookmarked: Boolean,
    primaryFocusRequester: FocusRequester,
    onSpotlightFocusChanged: (Boolean) -> Unit,
    onPrevSlide: () -> Unit,
    onNextSlide: () -> Unit,
    onOpen: () -> Unit,
    onToggleBookmark: () -> Unit,
) {
    val context = LocalContext.current
    val slide = slides[activeIndex]

    Box(modifier = Modifier.fillMaxSize()) {
        // Full-bleed edge-to-edge backdrop artwork
        AsyncImage(
            model = remember(slide.img) {
                ImageRequest.Builder(context)
                    .data(slide.img)
                    .size(1280, 720)
                    .scale(Scale.FILL)
                    .build()
            },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )

        // Top vignette so the floating OTT switcher reads effortlessly on bright artwork
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0xCC09090B), Color.Transparent),
                    ),
                ),
        )

        // Left-to-right cinema vignette for editorial title readability
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        0.0f to Color(0xFA09090B),
                        0.38f to Color(0xCC09090B),
                        0.68f to Color(0x3809090B),
                        1.0f to Color.Transparent,
                    ),
                ),
        )

        // Bottom cinema melt seamlessly into TvColors.Canvas (zero hard box cutoff)
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0.0f to Color.Transparent,
                        0.55f to Color(0x2809090B),
                        0.85f to Color(0xCC09090B),
                        1.0f to TvColors.Canvas,
                    ),
                ),
        )

        // Bottom-left focal spotlight info & CTA cluster
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.62f)
                .onFocusChanged { onSpotlightFocusChanged(it.hasFocus) }
                .padding(
                    start = TvDimens.OverscanHorizontal,
                    end = 24.dp,
                    bottom = 18.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "FEATURED",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        color = TvColors.Accent,
                    ),
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(TvColors.AccentMuted)
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
                if (slide.rating.isNotBlank()) {
                    Text(
                        text = slide.rating,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = TvColors.TextSecondary,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color(0x26FFFFFF))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                    )
                }
            }

            if (slide.logo.isNotBlank()) {
                AsyncImage(
                    model = remember(slide.logo) {
                        ImageRequest.Builder(context)
                            .data(slide.logo)
                            .size(480, 140)
                            .build()
                    },
                    contentDescription = slide.title.ifBlank { "Featured on ${slide.ott.displayName}" },
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier
                        .height(62.dp)
                        .fillMaxWidth(0.78f),
                )
            } else if (slide.title.isNotBlank()) {
                Text(
                    text = slide.title,
                    style = MaterialTheme.typography.headlineLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            if (slide.desc.isNotBlank()) {
                Text(
                    text = slide.desc,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TvColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvActionButton(
                    label = "Watch",
                    icon = Icons.Rounded.PlayArrow,
                    primary = true,
                    onClick = onOpen,
                    modifier = Modifier.focusRequester(primaryFocusRequester),
                )
                TvActionButton(
                    label = if (isBookmarked) "Saved" else "Watchlist",
                    icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    onClick = onToggleBookmark,
                )
                if (slides.size > 1) {
                    TvFocusableSurface(
                        onClick = onPrevSlide,
                        modifier = Modifier.size(44.dp),
                        shape = CircleShape,
                        backgroundColor = Color(0x881C1C24),
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.Hairline,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.05f,
                        role = Role.Button,
                        contentDescription = "Previous featured title",
                    ) { focused ->
                        Icon(
                            imageVector = Icons.Rounded.ChevronLeft,
                            contentDescription = null,
                            tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(22.dp),
                        )
                    }
                    TvFocusableSurface(
                        onClick = onNextSlide,
                        modifier = Modifier.size(44.dp),
                        shape = CircleShape,
                        backgroundColor = Color(0x881C1C24),
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.Hairline,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.05f,
                        role = Role.Button,
                        contentDescription = "Next featured title",
                    ) { focused ->
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(22.dp),
                        )
                    }
                }
            }
        }

        // Subtle non-focusable slide progress dots + counter bottom-right
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(horizontal = TvDimens.OverscanHorizontal, vertical = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${activeIndex + 1} / ${slides.size}",
                    style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                    color = TvColors.TextTertiary,
                )
                Spacer(Modifier.width(4.dp))
                slides.forEachIndexed { idx, _ ->
                    val selected = idx == activeIndex
                    Box(
                        modifier = Modifier
                            .width(if (selected) 24.dp else 7.dp)
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(if (selected) TvColors.TextPrimary else Color(0x55FFFFFF)),
                    )
                }
            }
        }
    }
}
