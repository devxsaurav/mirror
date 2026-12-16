package com.personal.mirror.ui.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.CatalogRow
import com.personal.mirror.data.api.HeroSlide
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.ContinueWatchingCard
import com.personal.mirror.ui.components.DiscoveryMoviePreviewSheet
import com.personal.mirror.ui.components.MovieDiscoverySection
import com.personal.mirror.ui.components.PosterCard
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.discovery.DiscoveryQueryKey
import com.personal.mirror.ui.discovery.MovieDiscoveryLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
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
    discoveryCache: Map<DiscoveryQueryKey, List<DiscoveryMovie>> = emptyMap(),
    onDiscoveryMoviesLoaded: (DiscoveryQueryKey, List<DiscoveryMovie>) -> Unit = { _, _ -> },
    discoveryRowListState: LazyListState = rememberLazyListState(),
    continueWatching: List<WatchHistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    downloadedContentKeys: Set<String> = emptySet(),
    isOnline: Boolean = true,
    onOpenDownloads: () -> Unit = {},
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onRemoveHistory: (WatchHistoryEntry) -> Unit,
    onResolveNextEpisode: (WatchHistoryEntry) -> Unit = {},
    onToggleHeroBookmark: (HeroSlide) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSearchWithQuery: (String) -> Unit = { onOpenSearch() },
    contentPadding: PaddingValues,
) {
    var feed by remember(selectedOtt) { mutableStateOf(cachedFeed) }
    var loading by remember(selectedOtt) { mutableStateOf(cachedFeed == null) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var actionTarget by remember { mutableStateOf<WatchHistoryEntry?>(null) }
    var previewMovie by remember { mutableStateOf<DiscoveryMovie?>(null) }
    var discoveryRefreshNonce by remember { mutableIntStateOf(0) }
    val resolvedKeys = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()

    fun load(force: Boolean) {
        val targetOtt = selectedOtt
        scope.launch {
            if (force) refreshing = true else if (feed == null) loading = true
            error = null
            runCatching { api.home(targetOtt, forceRefresh = force) }
                .onSuccess { loaded ->
                    onFeedLoaded(targetOtt, loaded)
                    if (selectedOtt == targetOtt) {
                        feed = loaded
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
            refreshing = false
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

    val activeContinue = remember(continueWatching) {
        continueWatching.filter { isContinueWatchingVisible(it) }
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

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas),
    ) {
        PullToRefreshBox(
            isRefreshing = refreshing,
            onRefresh = {
                load(force = true)
                if (MovieDiscoveryLogic.shouldShowMovieDiscovery(selectedOtt)) {
                    discoveryRefreshNonce++
                }
            },
            modifier = Modifier.fillMaxSize(),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding() + 24.dp),
            ) {
                // Hero or shimmer
                item(key = "hero_${selectedOtt.code}") {
                    when {
                        loading && feed == null -> HeroShimmer()
                        feed != null && feed!!.slider.isNotEmpty() -> {
                            HeroCarousel(
                                slides = feed!!.slider,
                                bookmarks = bookmarks,
                                onOpenTitle = { slide -> onOpenTitle(slide.ott, slide.id) },
                                onToggleBookmark = onToggleHeroBookmark,
                            )
                        }
                        else -> Spacer(
                            Modifier
                                .statusBarsPadding()
                                .height(68.dp),
                        )
                    }
                }

                // Continue Watching rail (global across all OTTs)
                if (activeContinue.isNotEmpty()) {
                    item(key = "continue_watching") {
                        Column(
                            modifier = Modifier.padding(top = 20.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = MirrorDimens.ScreenHorizontal),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Continue Watching",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = "${activeContinue.size}",
                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                        color = MirrorColors.TextTertiary,
                                    ),
                                )
                            }
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(
                                    items = activeContinue,
                                    key = { "${it.ott.code}:${it.titleId}" },
                                ) { entry ->
                                    val targetContentId = if (
                                        entry.isSeries &&
                                        TrackLogic.isCompleted(entry.positionMs, entry.durationMs) &&
                                        entry.nextContentId.isNotEmpty()
                                    ) {
                                        entry.nextContentId
                                    } else {
                                        entry.lastContentId
                                    }
                                    val offlineReady = DownloadEntry.downloadKey(entry.ott, targetContentId) in downloadedContentKeys
                                    ContinueWatchingCard(
                                        entry = entry,
                                        onResume = { onResumeHistory(entry) },
                                        onOpenDetails = { onOpenTitle(entry.ott, entry.titleId) },
                                        onLongPress = { actionTarget = entry },
                                        onRemove = { onRemoveHistory(entry) },
                                        isDownloaded = offlineReady,
                                    )
                                }
                            }
                        }
                    }
                }

                // Global Movie Discovery section (non-anime Home, right after Continue Watching)
                if (MovieDiscoveryLogic.shouldShowMovieDiscovery(selectedOtt)) {
                    item(key = "movie_discovery") {
                        MovieDiscoverySection(
                            mode = discoveryMode,
                            selectedGenre = discoveryGenre,
                            cachedMovies = discoveryCache,
                            onModeChange = onDiscoveryModeChange,
                            onGenreChange = onDiscoveryGenreChange,
                            onMoviesLoaded = onDiscoveryMoviesLoaded,
                            onSelectMovie = { movie -> previewMovie = movie },
                            isOnline = isOnline,
                            refreshNonce = discoveryRefreshNonce,
                            rowListState = discoveryRowListState,
                        )
                    }
                }

                // Error state (with offline shortcut when downloads are available)
                if (error != null && feed == null) {
                    item(key = "error") {
                        val offlineHasDownloads = !isOnline && downloadedContentKeys.isNotEmpty()
                        StateMessageBlock(
                            title = if (!isOnline) "You're offline" else "Couldn't reach catalog",
                            subtitle = if (offlineHasDownloads) {
                                "Your saved movies and episodes are ready to watch in Downloads."
                            } else {
                                error ?: "Check your connection or endpoint settings."
                            },
                            actionLabel = if (offlineHasDownloads) "Open Downloads" else "Retry",
                            onAction = if (offlineHasDownloads) onOpenDownloads else { { load(force = true) } },
                        )
                    }
                }

                // Loading rows skeleton
                if (loading && feed == null) {
                    items(4) { idx ->
                        RowShimmer(isPortrait = idx == 1)
                    }
                }

                // Catalog rows
                val rows = feed?.rows.orEmpty()
                items(
                    items = rows,
                    key = { "${selectedOtt.code}_${it.title}_${it.items.firstOrNull()?.id}" },
                ) { row ->
                    CatalogRowSection(
                        row = row,
                        onOpenTitle = { item -> onOpenTitle(item.ott, item.id) },
                    )
                }
            }
        }

        // Top floating OTT switcher + Search action
        TopOttHeader(
            selectedOtt = selectedOtt,
            onSelectOtt = onSelectOtt,
            onOpenSearch = onOpenSearch,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth(),
        )
    }

    previewMovie?.let { movie ->
        DiscoveryMoviePreviewSheet(
            movie = movie,
            api = api,
            isOnline = isOnline,
            onOpenMirrorTitle = { ott, id ->
                previewMovie = null
                onOpenTitle(ott, id)
            },
            onOpenManualSearch = { query ->
                previewMovie = null
                onOpenSearchWithQuery(query)
            },
            onDismiss = { previewMovie = null },
        )
    }

    actionTarget?.let { target ->
        ModalBottomSheet(
            onDismissRequest = { actionTarget = null },
            containerColor = MirrorColors.Surface1,
            shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 8.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(target.title, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(6.dp))
                TextButton(
                    onClick = {
                        actionTarget = null
                        onOpenTitle(target.ott, target.titleId)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Go to Title Details",
                        color = MirrorColors.TextPrimary,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                TextButton(
                    onClick = {
                        actionTarget = null
                        onRemoveHistory(target)
                    },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        "Remove from Continue Watching",
                        color = MirrorColors.Danger,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

@Composable
private fun TopOttHeader(
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    onOpenSearch: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .background(
                Brush.verticalGradient(
                    0f to Color(0xD80B0B0D),
                    0.75f to Color(0x880B0B0D),
                    1f to Color.Transparent,
                ),
            )
            .statusBarsPadding()
            .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.weight(1f),
            contentAlignment = Alignment.CenterStart,
        ) {
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC131317))
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                    .horizontalScroll(rememberScrollState())
                    .selectableGroup()
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Ott.entries.forEach { ott ->
                    val active = ott == selectedOtt
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(9.dp))
                            .background(if (active) MirrorColors.ActionPrimaryBg else Color.Transparent)
                            .selectable(
                                selected = active,
                                role = Role.Tab,
                                onClick = { onSelectOtt(ott) },
                            )
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = ott.displayName.substringBefore(" "),
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (active) MirrorColors.ActionPrimaryFg else MirrorColors.TextSecondary,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }

        IconButton(
            onClick = onOpenSearch,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(Color(0xCC131317))
                .border(0.75.dp, MirrorColors.Hairline, CircleShape),
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "Search catalog",
                tint = MirrorColors.TextPrimary,
                modifier = Modifier.size(21.dp),
            )
        }
    }
}

@Composable
private fun HeroCarousel(
    slides: List<HeroSlide>,
    bookmarks: List<BookmarkEntry>,
    onOpenTitle: (HeroSlide) -> Unit,
    onToggleBookmark: (HeroSlide) -> Unit,
) {
    val visibleSlides = remember(slides) { slides.take(6) }
    val pagerState = rememberPagerState(pageCount = { visibleSlides.size })
    val heroHeight = (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(360.dp, 460.dp)

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight),
    ) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxSize(),
        ) { page ->
            val slide = visibleSlides[page]
            val bookmarked = bookmarks.any { it.ott == slide.ott && it.titleId == slide.id }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { onOpenTitle(slide) },
            ) {
                AsyncImage(
                    model = slide.img,
                    contentDescription = "Featured title",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
                // Multi-stop bottom & top scrim so artwork bleeds naturally into Canvas.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                0f to Color(0x880B0B0D),
                                0.30f to Color.Transparent,
                                0.58f to Color(0x550B0B0D),
                                0.86f to Color(0xDD0B0B0D),
                                1f to MirrorColors.Canvas,
                            ),
                        ),
                )

                Column(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .padding(horizontal = MirrorDimens.ScreenHorizontal)
                        .padding(bottom = 26.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (slide.logo.isNotEmpty()) {
                        AsyncImage(
                            model = slide.logo,
                            contentDescription = slide.title.ifBlank { null },
                            contentScale = ContentScale.Fit,
                            alignment = Alignment.CenterStart,
                            modifier = Modifier
                                .height(54.dp)
                                .fillMaxWidth(0.72f),
                        )
                    } else if (slide.title.isNotEmpty()) {
                        Text(
                            text = slide.title,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (slide.rating.isNotEmpty()) {
                        Text(
                            text = slide.rating,
                            style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextPrimary),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0x991C1C22))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                    if (slide.desc.isNotEmpty()) {
                        Text(
                            text = slide.desc,
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MirrorColors.TextPrimary.copy(alpha = 0.85f),
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Button(
                            onClick = { onOpenTitle(slide) },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                            modifier = Modifier.height(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Watch",
                                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                                .background(Color(0xCC1C1C22))
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius))
                                .clickable { onToggleBookmark(slide) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                contentDescription = if (bookmarked) "Remove bookmark" else "Bookmark title",
                                tint = if (bookmarked) MirrorColors.Accent else MirrorColors.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                }
            }
        }

        // Minimal pager indicators
        if (visibleSlides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                repeat(visibleSlides.size) { i ->
                    val selected = i == pagerState.currentPage
                    val dotWidth by animateDpAsState(
                        targetValue = if (selected) 18.dp else 6.dp,
                        animationSpec = tween(180),
                        label = "heroIndicatorWidth",
                    )
                    Box(
                        modifier = Modifier
                            .height(3.dp)
                            .width(dotWidth)
                            .clip(CircleShape)
                            .background(
                                if (selected) MirrorColors.TextPrimary
                                else MirrorColors.TextTertiary.copy(alpha = 0.45f),
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun CatalogRowSection(
    row: CatalogRow,
    onOpenTitle: (com.personal.mirror.data.api.PosterItem) -> Unit,
) {
    Column(
        modifier = Modifier.padding(top = MirrorDimens.SectionGap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = row.title,
            style = MaterialTheme.typography.titleMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = MirrorDimens.ScreenHorizontal),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
        ) {
            items(
                items = row.items,
                key = { "${it.ott.code}_${it.id}" },
            ) { item ->
                PosterCard(
                    imageUrl = item.poster,
                    contentDescriptionText = item.title.ifBlank { row.title },
                    isPortrait = row.isPortrait,
                    titleBelow = item.title.takeIf { it.isNotBlank() },
                    onClick = { onOpenTitle(item) },
                )
            }
        }
    }
}

@Composable
private fun HeroShimmer() {
    val heroHeight = (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(360.dp, 460.dp)
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .background(MirrorColors.Surface1),
    ) {
        ShimmerBox(
            modifier = Modifier
                .fillMaxSize(),
            cornerRadius = 0.dp,
        )
    }
}

@Composable
private fun RowShimmer(isPortrait: Boolean) {
    Column(
        modifier = Modifier.padding(top = MirrorDimens.SectionGap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ShimmerBox(
            modifier = Modifier
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .width(140.dp)
                .height(16.dp),
            cornerRadius = 4.dp,
        )
        Row(
            modifier = Modifier.padding(horizontal = MirrorDimens.ScreenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
        ) {
            repeat(3) {
                ShimmerBox(
                    modifier = Modifier
                        .width(if (isPortrait) MirrorDimens.PortraitPosterWidth else MirrorDimens.LandscapePosterWidth)
                        .height(if (isPortrait) MirrorDimens.PortraitPosterHeight else MirrorDimens.LandscapePosterHeight),
                )
            }
        }
    }
}
