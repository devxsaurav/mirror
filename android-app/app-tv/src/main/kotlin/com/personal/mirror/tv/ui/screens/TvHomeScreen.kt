package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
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
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.launch

@Composable
fun TvHomeScreen(
    api: NetMirrorClient,
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    continueWatching: List<WatchHistoryEntry>,
    bookmarks: List<BookmarkEntry>,
    hasToken: Boolean,
    castRunning: Boolean,
    pairedPhoneCount: Int,
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onResolveNextEpisode: (WatchHistoryEntry) -> Unit,
    onToggleHeroBookmark: (HeroSlide) -> Unit,
    onOpenRemote: () -> Unit,
    onOpenOtp: () -> Unit,
) {
    var feed by remember(selectedOtt) { mutableStateOf<HomeFeed?>(null) }
    var loading by remember(selectedOtt) { mutableStateOf(true) }
    var error by remember(selectedOtt) { mutableStateOf<String?>(null) }
    var heroIndex by remember(selectedOtt) { mutableIntStateOf(0) }
    val resolvedKeys = remember { mutableSetOf<String>() }
    val scope = rememberCoroutineScope()

    fun load(force: Boolean) {
        scope.launch {
            if (force || feed == null) loading = true
            error = null
            runCatching { api.home(selectedOtt, forceRefresh = force) }
                .onSuccess {
                    feed = it
                    heroIndex = 0
                }
                .onFailure { error = it.message ?: "Unable to load catalog" }
            loading = false
        }
    }

    LaunchedEffect(selectedOtt) {
        load(force = false)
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
        contentPadding = PaddingValues(
            top = TvDimens.OverscanVertical,
            bottom = 44.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(TvDimens.SectionGap),
    ) {
        // Top OTT Switcher + Phone Remote & Token Status Bar
        item(key = "top_bar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TvDimens.OverscanHorizontal),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Ott.entries.forEach { ott ->
                        TvFilterChip(
                            label = ott.displayName,
                            selected = selectedOtt == ott,
                            dotColor = TvColors.ottDot(ott),
                            onClick = { onSelectOtt(ott) },
                        )
                    }
                    TvFocusableSurface(
                        onClick = { load(force = true) },
                        modifier = Modifier.size(38.dp),
                        shape = CircleShape,
                        scaleOnFocus = 1.05f,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = "Refresh catalog",
                            tint = TvColors.TextSecondary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(18.dp),
                        )
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (!hasToken) {
                        TvFocusableSurface(
                            onClick = onOpenOtp,
                            modifier = Modifier.height(36.dp),
                            shape = RoundedCornerShape(18.dp),
                            backgroundColor = TvColors.AccentMuted,
                            borderColor = TvColors.Accent,
                            scaleOnFocus = 1.02f,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = null,
                                    tint = TvColors.Accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Verify OTP",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TvColors.Accent,
                                )
                            }
                        }
                    }

                    TvFocusableSurface(
                        onClick = onOpenRemote,
                        modifier = Modifier.height(36.dp),
                        shape = RoundedCornerShape(18.dp),
                        backgroundColor = TvColors.Surface1,
                        borderColor = if (castRunning) TvColors.Hairline else TvColors.Danger,
                        scaleOnFocus = 1.02f,
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.CastConnected,
                                contentDescription = null,
                                tint = if (castRunning) TvColors.Success else TvColors.TextTertiary,
                                modifier = Modifier.size(16.dp),
                            )
                            Text(
                                text = when {
                                    !castRunning -> "Remote Off"
                                    pairedPhoneCount > 0 -> "Phone Ready ($pairedPhoneCount)"
                                    else -> "Pair Phone"
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextPrimary,
                            )
                        }
                    }
                }
            }
        }

        // Loading / Error state
        if (loading && feed == null) {
            item(key = "loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(260.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(color = TvColors.Accent, strokeWidth = 3.dp)
                }
            }
            return@LazyColumn
        }

        if (error != null && feed == null) {
            item(key = "error") {
                TvStateMessage(
                    title = "Couldn't load ${selectedOtt.displayName}",
                    subtitle = error.orEmpty(),
                    actionLabel = "Retry",
                    onAction = { load(force = true) },
                )
            }
            return@LazyColumn
        }

        val currentFeed = feed ?: return@LazyColumn

        // Compact Spotlight Hero Banner (flat scrim, zero blur for cheap TV GPUs)
        if (currentFeed.slider.isNotEmpty()) {
            item(key = "hero_${selectedOtt.code}") {
                val safeIdx = heroIndex.coerceIn(0, currentFeed.slider.lastIndex)
                val slide = currentFeed.slider[safeIdx]
                val bookmarked = bookmarks.any { it.ott == slide.ott && it.titleId == slide.id }
                TvHeroSpotlight(
                    slides = currentFeed.slider.take(6),
                    activeIndex = safeIdx,
                    isBookmarked = bookmarked,
                    onSelectSlide = { heroIndex = it },
                    onOpen = { onOpenTitle(slide.ott, slide.id) },
                    onToggleBookmark = { onToggleHeroBookmark(slide) },
                )
            }
        }

        // Continue Watching Rail (cross-OTT)
        if (activeContinue.isNotEmpty()) {
            item(key = "continue_watching") {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = "Continue Watching",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(horizontal = TvDimens.OverscanHorizontal),
                    )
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
private fun TvHeroSpotlight(
    slides: List<HeroSlide>,
    activeIndex: Int,
    isBookmarked: Boolean,
    onSelectSlide: (Int) -> Unit,
    onOpen: () -> Unit,
    onToggleBookmark: () -> Unit,
) {
    val context = LocalContext.current
    val slide = slides[activeIndex]

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TvDimens.OverscanHorizontal)
            .height(240.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(TvColors.Surface1)
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(14.dp)),
    ) {
        AsyncImage(
            model = remember(slide.img) {
                ImageRequest.Builder(context)
                    .data(slide.img)
                    .size(960, 420)
                    .scale(Scale.FILL)
                    .build()
            },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Left-to-right obsidian gradient for effortless 10-foot contrast
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(
                    Brush.horizontalGradient(
                        colors = listOf(Color(0xF00B0B0D), Color(0xBB0B0B0D), Color(0x220B0B0D)),
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(0.62f)
                .padding(horizontal = 28.dp, vertical = 20.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(TvColors.ottDot(slide.ott)),
                )
                Text(
                    text = slide.ott.displayName,
                    style = MaterialTheme.typography.labelMedium,
                    color = TvColors.TextPrimary,
                )
                if (slide.rating.isNotBlank()) {
                    Text(
                        text = "· ${slide.rating}",
                        style = MaterialTheme.typography.labelMedium,
                        color = TvColors.TextSecondary,
                    )
                }
            }

            if (slide.logo.isNotBlank()) {
                AsyncImage(
                    model = remember(slide.logo) {
                        ImageRequest.Builder(context)
                            .data(slide.logo)
                            .size(400, 120)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Fit,
                    alignment = Alignment.CenterStart,
                    modifier = Modifier
                        .height(52.dp)
                        .fillMaxWidth(0.75f),
                )
            }

            if (slide.desc.isNotBlank()) {
                Text(
                    text = slide.desc,
                    style = MaterialTheme.typography.bodySmall,
                    color = TvColors.TextSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    label = "Open & Play",
                    icon = Icons.Rounded.PlayArrow,
                    primary = true,
                    onClick = onOpen,
                )
                TvActionButton(
                    label = if (isBookmarked) "Saved" else "Watchlist",
                    icon = if (isBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    onClick = onToggleBookmark,
                )
            }
        }

        // Slide switcher pills on bottom-right
        if (slides.size > 1) {
            Row(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                slides.forEachIndexed { idx, _ ->
                    val selected = idx == activeIndex
                    TvFocusableSurface(
                        onClick = { onSelectSlide(idx) },
                        modifier = Modifier
                            .width(if (selected) 28.dp else 18.dp)
                            .height(10.dp),
                        shape = RoundedCornerShape(5.dp),
                        backgroundColor = if (selected) TvColors.Accent else Color(0x66FFFFFF),
                        focusedBackgroundColor = TvColors.Accent,
                        borderColor = Color.Transparent,
                        focusedBorderColor = TvColors.TextPrimary,
                        scaleOnFocus = 1.1f,
                    ) {}
                }
            }
        }
    }
}
