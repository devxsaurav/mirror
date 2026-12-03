package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvContinueWatchingCard
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvOttSegmentedBar
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun TvHomeScreen(
    api: NetMirrorClient,
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    continueWatching: List<WatchHistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    hasToken: Boolean,
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onResolveNextEpisode: (WatchHistoryEntry) -> Unit,
    onToggleHeroBookmark: (HeroSlide) -> Unit,
    onOpenAuth: () -> Unit,
) {
    var feed by remember(selectedOtt) { mutableStateOf<HomeFeed?>(null) }
    var loading by remember(selectedOtt) { mutableStateOf(true) }
    var error by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var heroIndex by remember(selectedOtt) { mutableIntStateOf(0) }
    val resolvedKeys = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()
    var loadJob by remember { mutableStateOf<Job?>(null) }
    val heroPrimaryFocus = remember { FocusRequester() }
    var hasAutoFocusedHero by remember { mutableStateOf(false) }

    fun load(force: Boolean) {
        val targetOtt = selectedOtt
        loadJob?.cancel()
        loadJob = scope.launch {
            if (force || feed == null) loading = true
            error = null
            runCatching { api.home(targetOtt, forceRefresh = force) }
                .onSuccess {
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
        load(force = false)
    }

    // Place initial D-pad focus directly on the Hero "Watch" CTA once catalog loads
    // so the user lands in content rather than stranded on the sidebar.
    LaunchedEffect(feed) {
        if (!hasAutoFocusedHero && feed?.slider?.isNotEmpty() == true) {
            hasAutoFocusedHero = true
            runCatching { heroPrimaryFocus.requestFocus() }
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
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(bottom = 52.dp),
        verticalArrangement = Arrangement.spacedBy(TvDimens.SectionGap),
    ) {
        val currentFeed = feed

        // Full-bleed Cinema Hero Stage with floating glass OTT switcher overlaid cleanly at top
        item(key = "hero_stage_${selectedOtt.code}") {
            if (loading && currentFeed == null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HomeTopOverlayBar(
                        selectedOtt = selectedOtt,
                        onSelectOtt = onSelectOtt,
                        hasToken = hasToken,
                        onRefresh = { load(force = true) },
                        onOpenAuth = onOpenAuth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = TvDimens.OverscanHorizontal,
                                vertical = TvDimens.OverscanVertical,
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(280.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp)
                    }
                }
            } else if (error != null && currentFeed == null) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HomeTopOverlayBar(
                        selectedOtt = selectedOtt,
                        onSelectOtt = onSelectOtt,
                        hasToken = hasToken,
                        onRefresh = { load(force = true) },
                        onOpenAuth = onOpenAuth,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(
                                horizontal = TvDimens.OverscanHorizontal,
                                vertical = TvDimens.OverscanVertical,
                            ),
                    )
                    TvStateMessage(
                        title = "Couldn't load ${selectedOtt.displayName}",
                        subtitle = error.orEmpty(),
                        actionLabel = "Retry",
                        onAction = { load(force = true) },
                    )
                }
            } else if (currentFeed != null && currentFeed.slider.isNotEmpty()) {
                val visibleSlides = remember(currentFeed.slider) { currentFeed.slider.take(6) }
                val safeIdx = heroIndex.coerceIn(0, visibleSlides.lastIndex)
                val slide = visibleSlides[safeIdx]
                val bookmarked = bookmarks.any { it.ott == slide.ott && it.titleId == slide.id }

                LaunchedEffect(selectedOtt, visibleSlides.size) {
                    if (visibleSlides.size > 1) {
                        while (true) {
                            delay(10_000L)
                            heroIndex = (heroIndex + 1) % visibleSlides.size
                        }
                    }
                }

                TvCinemaHeroStage(
                    selectedOtt = selectedOtt,
                    onSelectOtt = onSelectOtt,
                    hasToken = hasToken,
                    onRefresh = { load(force = true) },
                    onOpenAuth = onOpenAuth,
                    slides = visibleSlides,
                    activeIndex = safeIdx,
                    isBookmarked = bookmarked,
                    primaryFocusRequester = heroPrimaryFocus,
                    onNextSlide = { heroIndex = (safeIdx + 1) % visibleSlides.size },
                    onOpen = { onOpenTitle(slide.ott, slide.id) },
                    onToggleBookmark = { onToggleHeroBookmark(slide) },
                )
            } else {
                HomeTopOverlayBar(
                    selectedOtt = selectedOtt,
                    onSelectOtt = onSelectOtt,
                    hasToken = hasToken,
                    onRefresh = { load(force = true) },
                    onOpenAuth = onOpenAuth,
                    modifier = Modifier
                        .fillMaxWidth()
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
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = TvDimens.OverscanHorizontal),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "Continue Watching",
                            style = MaterialTheme.typography.titleLarge,
                        )
                    }
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                    ) {
                        items(
                            items = activeContinue,
                            key = { "cw_${it.ott.code}_${it.titleId}" },
                        ) { entry ->
                            TvContinueWatchingCard(
                                entry = entry,
                                onClick = { onResumeHistory(entry) },
                            )
                        }
                    }
                }
            }
        }

        // Catalog Carousels
        itemsIndexed(
            items = currentFeed.rows,
            key = { idx, row -> "${selectedOtt.code}_row_${idx}_${row.title}" },
        ) { rowIdx, row ->
            if (row.items.isEmpty()) return@itemsIndexed
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = row.title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.padding(horizontal = TvDimens.OverscanHorizontal),
                )
                LazyRow(
                    contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal),
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                ) {
                    itemsIndexed(
                        items = row.items,
                        key = { itemIdx, item -> "${selectedOtt.code}_${rowIdx}_${itemIdx}_${item.id}" },
                    ) { _, item ->
                        TvPosterCard(
                            imageUrl = item.poster,
                            title = "",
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
    onRefresh: () -> Unit,
    onOpenAuth: () -> Unit,
    modifier: Modifier = Modifier,
) {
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
            )
            TvFocusableSurface(
                onClick = onRefresh,
                modifier = Modifier.size(42.dp),
                shape = CircleShape,
                backgroundColor = TvColors.GlassBg,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = TvColors.Hairline,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.05f,
            ) { focused ->
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "Refresh catalog",
                    tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextSecondary,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(18.dp),
                )
            }
        }

        // Only surface a single understated sign-in chip when streaming isn't unlocked yet
        if (!hasToken) {
            TvFocusableSurface(
                onClick = onOpenAuth,
                modifier = Modifier.height(38.dp),
                shape = RoundedCornerShape(10.dp),
                backgroundColor = TvColors.GlassBg,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = TvColors.Hairline,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.03f,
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
private fun TvCinemaHeroStage(
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    hasToken: Boolean,
    onRefresh: () -> Unit,
    onOpenAuth: () -> Unit,
    slides: List<HeroSlide>,
    activeIndex: Int,
    isBookmarked: Boolean,
    primaryFocusRequester: FocusRequester,
    onNextSlide: () -> Unit,
    onOpen: () -> Unit,
    onToggleBookmark: () -> Unit,
) {
    val context = LocalContext.current
    val slide = slides[activeIndex]

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(368.dp),
    ) {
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

        // Top floating OTT segmented bar + refresh (+ optional sign-in chip)
        HomeTopOverlayBar(
            selectedOtt = selectedOtt,
            onSelectOtt = onSelectOtt,
            hasToken = hasToken,
            onRefresh = onRefresh,
            onOpenAuth = onOpenAuth,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .padding(
                    horizontal = TvDimens.OverscanHorizontal,
                    vertical = TvDimens.OverscanVertical,
                ),
        )

        // Bottom-left focal spotlight info & CTA cluster
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth(0.60f)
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
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(TvColors.ottDot(slide.ott)),
                )
                Text(
                    text = slide.ott.displayName.uppercase(),
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.Bold,
                        color = TvColors.TextPrimary,
                    ),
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
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier
                        .height(62.dp)
                        .fillMaxWidth(0.78f),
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
                horizontalArrangement = Arrangement.spacedBy(12.dp),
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
                        onClick = onNextSlide,
                        modifier = Modifier.size(44.dp),
                        shape = CircleShape,
                        backgroundColor = Color(0x881C1C24),
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.Hairline,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.05f,
                    ) { focused ->
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = "Next featured title",
                            tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(22.dp),
                        )
                    }
                }
            }
        }

        // Subtle non-focusable slide progress dots bottom-right
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(horizontal = TvDimens.OverscanHorizontal, vertical = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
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
