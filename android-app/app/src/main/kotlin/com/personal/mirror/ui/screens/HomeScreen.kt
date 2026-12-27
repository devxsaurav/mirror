package com.personal.mirror.ui.screens

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.CatalogRow
import com.personal.mirror.data.api.HeroSlide
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.AnimeArtwork
import com.personal.mirror.ui.components.AnimeCompactRankRow
import com.personal.mirror.ui.components.AnimeFilteredHeader
import com.personal.mirror.ui.components.AnimeHomeFilterStrip
import com.personal.mirror.ui.components.AnimePosterCard
import com.personal.mirror.ui.components.CommunityHomeCard
import com.personal.mirror.ui.components.ContinueWatchingCard
import com.personal.mirror.ui.components.MirrorImage
import com.personal.mirror.ui.components.PosterCard
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.pressScale
import com.personal.mirror.ui.components.rememberAnimationsEnabled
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
    continueWatching: List<WatchHistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    downloadedContentKeys: Set<String> = emptySet(),
    isOnline: Boolean = true,
    onOpenDownloads: () -> Unit = {},
    onOpenTitle: (Ott, String) -> Unit,
    onPlayHero: (HeroSlide) -> Unit = { slide -> onOpenTitle(slide.ott, slide.id) },
    heroLoadingKey: String? = null,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onRemoveHistory: (WatchHistoryEntry) -> Unit,
    onResolveNextEpisode: (WatchHistoryEntry) -> Unit = {},
    onToggleHeroBookmark: (HeroSlide) -> Unit,
    onOpenSearch: () -> Unit,
    showCommunityCard: Boolean = false,
    communityInviteUrl: String? = null,
    onJoinCommunityDiscord: (String) -> Unit = {},
    onJoinCommunityTelegram: () -> Unit = {},
    onDismissCommunityCard: () -> Unit = {},
    contentPadding: PaddingValues,
) {
    var feed by remember(selectedOtt) { mutableStateOf(cachedFeed) }
    var loading by remember(selectedOtt) { mutableStateOf(cachedFeed == null) }
    var refreshing by remember { mutableStateOf(false) }
    var error by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var actionTarget by remember { mutableStateOf<WatchHistoryEntry?>(null) }
    var animeFilter by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var showAllFavourites by remember(selectedOtt) { mutableStateOf(false) }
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

    val animePosters = remember(feed) {
        feed?.rows.orEmpty().flatMap { it.items }
            .filter { it.ott == Ott.ANIME && it.poster.isNotBlank() }
            .associate { it.id to it.poster }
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
            onRefresh = { load(force = true) },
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
                                listState = listState,
                                bookmarks = bookmarks,
                                heroLoadingKey = heroLoadingKey,
                                onOpenTitle = { slide -> onOpenTitle(slide.ott, slide.id) },
                                onPlayHero = onPlayHero,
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
                                        catalogPoster = animePosters[entry.titleId],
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

                // Dismissible community prompt shown only after 3rd completed playback
                if (showCommunityCard) {
                    item(key = "community_home_card") {
                        CommunityHomeCard(
                            inviteUrl = communityInviteUrl,
                            onJoinDiscord = onJoinCommunityDiscord,
                            onJoinTelegram = onJoinCommunityTelegram,
                            onDismiss = onDismissCommunityCard,
                            modifier = Modifier.padding(top = 20.dp),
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
                                friendlyErrorMessage(error, "Check your connection and try again.")
                            },
                            actionLabel = if (offlineHasDownloads) "Open Downloads" else "Try again",
                            actionIcon = null,
                            onAction = if (offlineHasDownloads) onOpenDownloads else { { load(force = true) } },
                        )
                    }
                }

                // Loading rows skeleton
                if (loading && feed == null) {
                    items(4) { idx ->
                        RowShimmer(isPortrait = idx == 1, isAnime = selectedOtt == Ott.ANIME)
                    }
                }

                // Catalog rows (HiAnime-inspired layout for Anime; standard shelves for NF/PV/HS)
                val currentFeed = feed
                val rows = currentFeed?.rows.orEmpty()
                if (selectedOtt == Ott.ANIME && currentFeed != null && rows.isNotEmpty()) {
                    val animeFilterChips = AnimeEpisodeUxLogic.animeHomeFilterChips(currentFeed)
                    if (animeFilterChips.isNotEmpty()) {
                        item(key = "anime_filter_strip") {
                            AnimeHomeFilterStrip(
                                filters = animeFilterChips,
                                selectedFilter = animeFilter,
                                onSelectFilter = { animeFilter = it },
                                modifier = Modifier.padding(top = 18.dp),
                            )
                        }
                    }

                    val activeFilter = animeFilter
                    if (activeFilter != null) {
                        val filteredItems = AnimeEpisodeUxLogic.filterAnimeHomeItems(currentFeed, activeFilter)
                        item(key = "anime_filtered_header") {
                            AnimeFilteredHeader(
                                filterLabel = activeFilter,
                                count = filteredItems.size,
                                onClear = { animeFilter = null },
                                modifier = Modifier.padding(top = 18.dp, bottom = 10.dp),
                            )
                        }
                        if (filteredItems.isEmpty()) {
                            item(key = "anime_filtered_empty") {
                                StateMessageBlock(
                                    title = "No matches in $activeFilter",
                                    subtitle = "Clear this filter or search the full anime catalog.",
                                    actionLabel = "Clear filter",
                                    onAction = { animeFilter = null },
                                )
                            }
                        } else {
                            itemsIndexed(
                                items = filteredItems,
                                key = { _, item -> "anime_flt_${item.id}" },
                            ) { idx, item ->
                                AnimeCompactRankRow(
                                    item = item,
                                    rank = idx + 1,
                                    onClick = { onOpenTitle(item.ott, item.id) },
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                            }
                            item(key = "anime_search_more") {
                                OutlinedButton(
                                    onClick = onOpenSearch,
                                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 10.dp)
                                        .height(44.dp),
                                ) {
                                    Text(
                                        text = "Search all anime",
                                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                                    )
                                }
                            }
                        }
                    } else {
                        rows.forEachIndexed { rowIdx, row ->
                            val isFavouritesRow = row.title.contains("favourite", ignoreCase = true) ||
                                row.title.contains("favorite", ignoreCase = true) ||
                                rowIdx == 2
                            val isTrendingRow = row.title.contains("trending", ignoreCase = true) || rowIdx == 0
                            val isAiringRow = row.title.contains("airing", ignoreCase = true)

                            if (isFavouritesRow && row.items.isNotEmpty()) {
                                val displayedFavs = if (showAllFavourites) row.items else row.items.take(10)
                                item(key = "anime_fav_header_${row.title}") {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = MirrorDimens.ScreenHorizontal)
                                            .padding(top = MirrorDimens.SectionGap, bottom = 10.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                    ) {
                                        Text(
                                            text = row.title,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "Top ${displayedFavs.size}",
                                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                                color = MirrorColors.TextTertiary,
                                            ),
                                        )
                                    }
                                }
                                itemsIndexed(
                                    items = displayedFavs,
                                    key = { _, item -> "anime_fav_${item.id}" },
                                ) { idx, item ->
                                    AnimeCompactRankRow(
                                        item = item,
                                        rank = idx + 1,
                                        onClick = { onOpenTitle(item.ott, item.id) },
                                        modifier = Modifier.padding(bottom = 8.dp),
                                    )
                                }
                                if (row.items.size > 10) {
                                    item(key = "anime_fav_toggle") {
                                        OutlinedButton(
                                            onClick = { showAllFavourites = !showAllFavourites },
                                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 6.dp)
                                                .height(44.dp),
                                        ) {
                                            Text(
                                                text = if (showAllFavourites) "Show top 10" else "Show all ${row.items.size}",
                                                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                                                    color = MirrorColors.TextPrimary,
                                                ),
                                            )
                                        }
                                    }
                                }
                            } else {
                                item(key = "anime_row_${row.title}_${row.items.firstOrNull()?.id}") {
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
                                            itemsIndexed(
                                                items = row.items,
                                                key = { _, item -> "${row.title}_${item.id}" },
                                            ) { idx, item ->
                                                AnimePosterCard(
                                                    item = item,
                                                    rank = if (isTrendingRow) idx + 1 else null,
                                                    showAiringBadge = isAiringRow,
                                                    onClick = { onOpenTitle(item.ott, item.id) },
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                } else {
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
        val animate = rememberAnimationsEnabled()
        val tabBounds = remember { mutableStateMapOf<Ott, Rect>() }
        val pill = remember { Animatable(Rect.Zero, Rect.VectorConverter) }
        val target = tabBounds[selectedOtt]
        LaunchedEffect(target, animate) {
            if (target == null) return@LaunchedEffect
            if (pill.value == Rect.Zero || !animate) {
                pill.snapTo(target)
            } else {
                pill.animateTo(target, spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessMediumLow))
            }
        }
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
                    .padding(3.dp)
                    .drawBehind {
                        val bounds = pill.value
                        drawRoundRect(
                            color = MirrorColors.ActionPrimaryBg,
                            topLeft = bounds.topLeft,
                            size = bounds.size,
                            cornerRadius = CornerRadius(9.dp.toPx()),
                        )
                    },
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Ott.entries.forEach { ott ->
                    val active = ott == selectedOtt
                    val labelColor by animateColorAsState(
                        targetValue = if (active) MirrorColors.ActionPrimaryFg else MirrorColors.TextSecondary,
                        animationSpec = if (animate) tween(180) else snap(),
                        label = "providerLabel",
                    )
                    Box(
                        modifier = Modifier
                            .onPlaced { tabBounds[ott] = Rect(it.positionInParent(), it.size.toSize()) }
                            .clip(RoundedCornerShape(9.dp))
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
                                color = labelColor,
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
        com.personal.mirror.ui.profiles.ProfileChip()
    }
}

@Composable
private fun HeroCarousel(
    slides: List<HeroSlide>,
    listState: LazyListState,
    bookmarks: List<BookmarkEntry>,
    heroLoadingKey: String? = null,
    onOpenTitle: (HeroSlide) -> Unit,
    onPlayHero: (HeroSlide) -> Unit,
    onToggleBookmark: (HeroSlide) -> Unit,
) {
    val visibleSlides = remember(slides) { slides.take(6) }
    val pagerState = rememberPagerState(pageCount = { visibleSlides.size })
    val heroHeight = rememberHeroHeight()
    val animate = rememberAnimationsEnabled()

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(heroHeight)
            .clipToBounds(),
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
                    .clipToBounds()
                    .clickable { onOpenTitle(slide) },
            ) {
                // Scroll and pager positions are read in the layer block only.
                val parallax = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        if (animate) {
                            val pageOffset = pagerState.currentPage - page + pagerState.currentPageOffsetFraction
                            translationX = pageOffset * size.width * 0.12f
                            if (listState.firstVisibleItemIndex == 0) {
                                translationY = listState.firstVisibleItemScrollOffset * 0.3f
                            }
                        }
                    }
                if (slide.ott == Ott.ANIME) {
                    AnimeArtwork(slide.img, "", "Featured anime", parallax)
                } else {
                    MirrorImage(slide.img, "Featured title", parallax)
                }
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
                    if (slide.ott == Ott.ANIME) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "#${page + 1} Spotlight",
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                    color = MirrorColors.Accent,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(Color(0xB80B0B0D))
                                    .border(0.5.dp, MirrorColors.Accent.copy(alpha = 0.55f), RoundedCornerShape(5.dp))
                                    .padding(horizontal = 7.dp, vertical = 2.dp),
                            )
                            val fmt = AnimeEpisodeUxLogic.formatAnimeFormatLabel(slide.format)
                            val status = AnimeEpisodeUxLogic.formatAnimeStatusLabel(slide.status)
                            if (fmt.isNotEmpty()) {
                                Text(
                                    text = fmt,
                                    style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextPrimary),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0x991C1C22))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            if (status.isNotEmpty() || slide.episodeCount > 0) {
                                val epBadge = listOfNotNull(
                                    status.takeIf { it.isNotEmpty() },
                                    slide.episodeCount.takeIf { it > 0 }?.let { "Ep $it" },
                                ).joinToString(" · ")
                                Text(
                                    text = epBadge,
                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                        color = MirrorColors.TextSecondary,
                                    ),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(5.dp))
                                        .background(Color(0x991C1C22))
                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    if (slide.logo.isNotEmpty()) {
                        HeroLogo(logo = slide.logo, title = slide.title)
                    } else if (slide.title.isNotEmpty()) {
                        Text(
                            text = slide.title,
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (slide.rating.isNotEmpty()) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0x991C1C22))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        ) {
                            if (slide.ott == Ott.ANIME) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(12.dp),
                                )
                            }
                            Text(
                                text = slide.rating,
                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                    color = MirrorColors.TextPrimary,
                                ),
                            )
                        }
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
                    if (slide.ott == Ott.ANIME && slide.genres.isNotEmpty()) {
                        Text(
                            text = slide.genres.take(3).joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MirrorColors.TextSecondary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val isPlayingHero = heroLoadingKey == "${slide.ott.code}:${slide.id}"
                        Button(
                            onClick = { if (!isPlayingHero) onPlayHero(slide) },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 0.dp),
                            modifier = Modifier.height(44.dp),
                        ) {
                            if (isPlayingHero) {
                                CircularProgressIndicator(
                                    color = MirrorColors.ActionPrimaryFg,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp),
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "Watch",
                                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                            )
                        }

                        val bookmarkInteraction = remember { MutableInteractionSource() }
                        val bookmarkTint by animateColorAsState(
                            targetValue = if (bookmarked) MirrorColors.Accent else MirrorColors.TextPrimary,
                            animationSpec = if (animate) tween(180) else snap(),
                            label = "watchlistTint",
                        )
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .pressScale(bookmarkInteraction, 0.9f)
                                .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                                .background(Color(0xCC1C1C22))
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius))
                                .clickable(
                                    interactionSource = bookmarkInteraction,
                                    indication = LocalIndication.current,
                                    role = Role.Button,
                                ) { onToggleBookmark(slide) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = if (bookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                contentDescription = if (bookmarked) "Remove from watchlist" else "Add to watchlist",
                                tint = bookmarkTint,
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
                        animationSpec = if (animate) tween(180) else snap(),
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
            itemsIndexed(
                items = row.items,
                key = { _, item -> "${item.ott.code}_${item.id}" },
            ) { idx, item ->
                PosterCard(
                    imageUrl = item.poster,
                    contentDescriptionText = item.title.ifBlank { "Item ${idx + 1} of ${row.items.size}" },
                    isPortrait = row.isPortrait,
                    titleBelow = item.title.takeIf { it.isNotBlank() },
                    onClick = { onOpenTitle(item) },
                )
            }
        }
    }
}

@Composable
private fun rememberHeroHeight(): Dp =
    (LocalConfiguration.current.screenHeightDp * 0.56f).dp.coerceIn(360.dp, 460.dp)

/** Title art with a placeholder while loading and the plain title if the art fails. */
@Composable
private fun HeroLogo(logo: String, title: String) {
    var loading by remember(logo) { mutableStateOf(true) }
    var failed by remember(logo) { mutableStateOf(false) }
    val context = LocalContext.current
    val animate = rememberAnimationsEnabled()
    val request = remember(context, logo, animate) {
        ImageRequest.Builder(context).data(logo).crossfade(if (animate) 220 else 0).build()
    }
    Box(
        modifier = Modifier
            .height(54.dp)
            .fillMaxWidth(0.72f),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (loading) ShimmerBox(Modifier.width(180.dp).height(32.dp), 6.dp)
        AsyncImage(
            model = request,
            contentDescription = title.ifBlank { null },
            contentScale = ContentScale.Fit,
            alignment = Alignment.CenterStart,
            onSuccess = { loading = false },
            onError = {
                loading = false
                failed = true
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (failed && title.isNotBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun HeroShimmer() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(rememberHeroHeight())
            .background(Brush.verticalGradient(0f to MirrorColors.Surface1, 1f to MirrorColors.Canvas))
            .semantics { contentDescription = "Loading catalog" },
    ) {
        // Mirrors the loaded hero: logo, rating, two description lines, actions and pager dots.
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .padding(bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ShimmerBox(Modifier.width(200.dp).height(44.dp), 6.dp)
            ShimmerBox(Modifier.width(48.dp).height(18.dp), 4.dp)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                ShimmerBox(Modifier.fillMaxWidth().height(14.dp), 4.dp)
                ShimmerBox(Modifier.fillMaxWidth(0.68f).height(14.dp), 4.dp)
            }
            Row(
                modifier = Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ShimmerBox(Modifier.width(112.dp).height(44.dp), MirrorDimens.ControlRadius)
                ShimmerBox(Modifier.size(44.dp), MirrorDimens.ControlRadius)
            }
        }
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            repeat(4) { i ->
                ShimmerBox(Modifier.width(if (i == 0) 18.dp else 6.dp).height(3.dp), 2.dp)
            }
        }
    }
}

@Composable
private fun RowShimmer(isPortrait: Boolean, isAnime: Boolean) {
    val width = when {
        isAnime -> 120.dp
        isPortrait -> MirrorDimens.PortraitPosterWidth
        else -> MirrorDimens.LandscapePosterWidth
    }
    val height = when {
        isAnime -> 176.dp
        isPortrait -> MirrorDimens.PortraitPosterHeight
        else -> MirrorDimens.LandscapePosterHeight
    }
    Column(
        modifier = Modifier.padding(top = MirrorDimens.SectionGap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ShimmerBox(
            modifier = Modifier
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .width(140.dp)
                .height(20.dp),
            cornerRadius = 4.dp,
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
            userScrollEnabled = false,
        ) {
            items(4) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ShimmerBox(Modifier.width(width).height(height))
                    ShimmerBox(Modifier.width(width * 0.72f).height(14.dp), 4.dp)
                    if (isAnime) ShimmerBox(Modifier.width(width * 0.45f).height(12.dp), 4.dp)
                }
            }
        }
    }
}
