package com.personal.mirror.ui.components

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
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.ui.discovery.DiscoveryMatchCandidate
import com.personal.mirror.ui.discovery.DiscoveryQueryKey
import com.personal.mirror.ui.discovery.DiscoveryRequestGate
import com.personal.mirror.ui.discovery.DiscoverySearchOutcome
import com.personal.mirror.ui.discovery.MovieDiscoveryLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.CancellationException

@Composable
fun MovieDiscoverySection(
    mode: DiscoveryMode,
    selectedGenre: String?,
    cachedMovies: Map<DiscoveryQueryKey, List<DiscoveryMovie>>,
    onModeChange: (DiscoveryMode) -> Unit,
    onGenreChange: (String?) -> Unit,
    onMoviesLoaded: (DiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    onSelectMovie: (DiscoveryMovie) -> Unit,
    isOnline: Boolean,
    refreshNonce: Int = 0,
    rowListState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val activeKey = remember(mode, selectedGenre) { DiscoveryQueryKey(mode, selectedGenre) }
    val genres = remember { MovieDiscoveryLogic.genreChoices(MovieDiscovery.genres) }
    val requestGate = remember { DiscoveryRequestGate() }
    var retryNonce by remember { mutableIntStateOf(0) }
    var loadingKey by remember { mutableStateOf<DiscoveryQueryKey?>(null) }
    var errorForKey by remember { mutableStateOf<Pair<DiscoveryQueryKey, String>?>(null) }
    var lastHandledRetryNonce by remember { mutableIntStateOf(0) }
    var lastHandledRefreshNonce by remember { mutableIntStateOf(refreshNonce) }
    var lastOnline by remember { mutableStateOf(isOnline) }

    val moviesForActiveKey = cachedMovies[activeKey]
    val isLoadingActive = loadingKey == activeKey && moviesForActiveKey == null
    val activeError = errorForKey?.takeIf { it.first == activeKey }?.second

    // Auto-retry when connectivity comes back after an offline failure.
    LaunchedEffect(isOnline) {
        if (!lastOnline && isOnline && activeError != null) {
            retryNonce++
        }
        lastOnline = isOnline
    }

    LaunchedEffect(activeKey, retryNonce, refreshNonce) {
        val forceRefresh = refreshNonce != lastHandledRefreshNonce || retryNonce != lastHandledRetryNonce
        lastHandledRefreshNonce = refreshNonce
        lastHandledRetryNonce = retryNonce
        val cached = cachedMovies[activeKey]
        if (cached != null && !forceRefresh) {
            if (loadingKey == activeKey) loadingKey = null
            if (errorForKey?.first == activeKey) errorForKey = null
            return@LaunchedEffect
        }

        val token = requestGate.nextToken()
        if (!isOnline && cached == null) {
            loadingKey = null
            errorForKey = activeKey to "Connect to browse movie picks."
            return@LaunchedEffect
        }

        loadingKey = activeKey
        if (errorForKey?.first == activeKey) errorForKey = null

        val result = try {
            Result.success(MovieDiscovery.movies(activeKey.mode, activeKey.genre))
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }

        if (!requestGate.isLatest(token)) return@LaunchedEffect

        result
            .onSuccess { list ->
                onMoviesLoaded(activeKey, list)
                if (errorForKey?.first == activeKey) errorForKey = null
            }
            .onFailure { err ->
                if (cached == null) {
                    val msg = if (!isOnline || MovieDiscoveryLogic.isNetworkLikeError(err)) {
                        "Connect to browse movie picks."
                    } else {
                        err.message?.takeIf { it.isNotBlank() } ?: "Couldn't load movie picks."
                    }
                    errorForKey = activeKey to msg
                }
            }
        if (loadingKey == activeKey) {
            loadingKey = null
        }
    }

    var lastScrolledKey by remember { mutableStateOf(activeKey) }
    LaunchedEffect(activeKey) {
        if (lastScrolledKey != activeKey) {
            lastScrolledKey = activeKey
            runCatching { rowListState.scrollToItem(0) }
        }
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(top = MirrorDimens.SectionGap),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MirrorDimens.ScreenHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Discover Movies",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = MovieDiscoveryLogic.modeSubtitle(mode),
                style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Mode switcher (Trending / Highly rated)
        Row(
            modifier = Modifier
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .clip(RoundedCornerShape(10.dp))
                .background(MirrorColors.Surface1)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                .selectableGroup()
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            DiscoveryMode.entries.forEach { option ->
                val active = option == mode
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(if (active) MirrorColors.ActionPrimaryBg else Color.Transparent)
                        .selectable(
                            selected = active,
                            role = Role.Tab,
                            onClick = { if (!active) onModeChange(option) },
                        )
                        .defaultMinSize(minHeight = 34.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = MovieDiscoveryLogic.modeLabel(option),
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

        // Scrollable genre filter row including All
        LazyRow(
            contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.selectableGroup(),
        ) {
            items(
                items = genres,
                key = { it ?: "__all__" },
            ) { genre ->
                val active = genre == selectedGenre
                val label = genre ?: "All"
                val chipShape = RoundedCornerShape(8.dp)
                Box(
                    modifier = Modifier
                        .clip(chipShape)
                        .background(if (active) MirrorColors.Surface3 else MirrorColors.Surface1)
                        .border(
                            width = 0.75.dp,
                            color = if (active) Color(0x4DFFFFFF) else MirrorColors.Hairline,
                            shape = chipShape,
                        )
                        .selectable(
                            selected = active,
                            role = Role.RadioButton,
                            onClick = { if (!active) onGenreChange(genre) },
                        )
                        .defaultMinSize(minHeight = 36.dp)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            color = if (active) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }

        // Movie rail / loading / offline / empty states
        when {
            isLoadingActive -> {
                DiscoveryRailShimmer()
            }

            activeError != null && moviesForActiveKey == null -> {
                DiscoveryInlineMessageCard(
                    title = if (!isOnline) "You're offline" else "Couldn't load movies",
                    subtitle = activeError,
                    primaryActionLabel = "Retry",
                    onPrimaryAction = { retryNonce++ },
                )
            }

            moviesForActiveKey != null && moviesForActiveKey.isEmpty() -> {
                val emptyTitle = if (mode == DiscoveryMode.TOP_RATED) {
                    if (selectedGenre != null) "No 7.0+ picks in $selectedGenre" else "No 7.0+ picks right now"
                } else {
                    if (selectedGenre != null) "No movies in $selectedGenre" else "No movie picks right now"
                }
                val emptySub = if (mode == DiscoveryMode.TOP_RATED) {
                    "None of the popular movies in this sample scored 7.0 or higher."
                } else {
                    "Try another genre or refresh."
                }
                DiscoveryInlineMessageCard(
                    title = emptyTitle,
                    subtitle = emptySub,
                    primaryActionLabel = when {
                        selectedGenre != null -> "All genres"
                        mode == DiscoveryMode.TOP_RATED -> "Show Trending"
                        else -> "Retry"
                    },
                    onPrimaryAction = {
                        when {
                            selectedGenre != null -> onGenreChange(null)
                            mode == DiscoveryMode.TOP_RATED -> onModeChange(DiscoveryMode.TRENDING)
                            else -> retryNonce++
                        }
                    },
                )
            }

            moviesForActiveKey != null -> {
                LazyRow(
                    state = rowListState,
                    contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                    horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
                ) {
                    itemsIndexed(
                        items = moviesForActiveKey,
                        key = { idx, movie -> "${activeKey.mode.name}_${activeKey.genre ?: "all"}_${movie.imdbId}_$idx" },
                    ) { idx, movie ->
                        DiscoveryMovieCard(
                            movie = movie,
                            index = idx,
                            total = moviesForActiveKey.size,
                            onClick = { onSelectMovie(movie) },
                        )
                    }
                }
            }

            else -> {
                DiscoveryRailShimmer()
            }
        }
    }
}

@Composable
private fun DiscoveryMovieCard(
    movie: DiscoveryMovie,
    index: Int,
    total: Int,
    onClick: () -> Unit,
) {
    val posterShape = RoundedCornerShape(MirrorDimens.PosterRadius)
    val scoreText = remember(movie.imdbRating) { MovieDiscoveryLogic.formatImdbScore(movie.imdbRating) }
    val yearText = movie.year.trim()
    val accessibleLabel = remember(movie, index, total) {
        MovieDiscoveryLogic.accessibleMovieLabel(movie, index, total)
    }

    Column(
        modifier = Modifier
            .width(MirrorDimens.PortraitPosterWidth)
            .clip(posterShape)
            .semantics(mergeDescendants = true) {
                contentDescription = accessibleLabel
            }
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(MirrorDimens.PortraitPosterHeight)
                .clip(posterShape)
                .background(MirrorColors.Surface2)
                .border(0.5.dp, MirrorColors.Hairline, posterShape),
        ) {
            AsyncImage(
                model = movie.poster,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = movie.title,
            style = MaterialTheme.typography.bodySmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
        if (yearText.isNotEmpty() || scoreText != null) {
            Spacer(Modifier.height(2.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.clearAndSetSemantics {},
            ) {
                if (yearText.isNotEmpty()) {
                    Text(
                        text = yearText,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextTertiary,
                        ),
                        maxLines = 1,
                    )
                }
                if (yearText.isNotEmpty() && scoreText != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                    )
                }
                if (scoreText != null) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(11.dp),
                    )
                    Text(
                        text = scoreText,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextSecondary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoveryRailShimmer() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal),
        horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
    ) {
        repeat(3) {
            Column(
                modifier = Modifier.width(MirrorDimens.PortraitPosterWidth),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(MirrorDimens.PortraitPosterHeight),
                )
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.85f)
                        .height(12.dp),
                    cornerRadius = 4.dp,
                )
                ShimmerBox(
                    modifier = Modifier
                        .fillMaxWidth(0.55f)
                        .height(10.dp),
                    cornerRadius = 4.dp,
                )
            }
        }
    }
}

@Composable
private fun DiscoveryInlineMessageCard(
    title: String,
    subtitle: String,
    primaryActionLabel: String,
    onPrimaryAction: () -> Unit,
) {
    val cardShape = RoundedCornerShape(12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MirrorDimens.ScreenHorizontal)
            .clip(cardShape)
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, cardShape)
            .padding(horizontal = 14.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        OutlinedButton(
            onClick = onPrimaryAction,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            modifier = Modifier.height(36.dp),
        ) {
            Text(
                text = primaryActionLabel,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
                maxLines = 1,
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DiscoveryMoviePreviewSheet(
    movie: DiscoveryMovie,
    api: NetMirrorClient,
    isOnline: Boolean,
    onOpenMirrorTitle: (Ott, String) -> Unit,
    onOpenManualSearch: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val searchGate = remember { DiscoveryRequestGate() }
    var retryNonce by remember { mutableIntStateOf(0) }
    var searching by remember(movie.imdbId) { mutableStateOf(true) }
    var outcome by remember(movie.imdbId) { mutableStateOf<DiscoverySearchOutcome?>(null) }
    var expandOverview by remember(movie.imdbId) { mutableStateOf(false) }
    var lastOnline by remember { mutableStateOf(isOnline) }

    LaunchedEffect(isOnline) {
        if (!lastOnline && isOnline && outcome is DiscoverySearchOutcome.Error) {
            retryNonce++
        }
        lastOnline = isOnline
    }

    LaunchedEffect(movie.imdbId, retryNonce) {
        val token = searchGate.nextToken()
        if (!isOnline) {
            searching = false
            outcome = DiscoverySearchOutcome.Error(
                message = "Reconnect to check availability on Mirror.",
                isOffline = true,
            )
            return@LaunchedEffect
        }

        searching = true
        outcome = null

        val computed = try {
            val primaryResult = api.unifiedSearch(movie.title)
            var ranked = MovieDiscoveryLogic.rankMirrorMatches(movie, primaryResult)
            if (ranked is DiscoverySearchOutcome.Empty && primaryResult.items.isEmpty()) {
                val fallback = MovieDiscoveryLogic.fallbackSearchQuery(movie.title)
                if (fallback != null) {
                    val fallbackResult = api.unifiedSearch(fallback)
                    ranked = MovieDiscoveryLogic.rankMirrorMatches(movie, fallbackResult)
                }
            }
            ranked
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val offlineLike = !isOnline || MovieDiscoveryLogic.isNetworkLikeError(t)
            DiscoverySearchOutcome.Error(
                message = if (offlineLike) {
                    "Reconnect to check availability on Mirror."
                } else {
                    t.message?.takeIf { it.isNotBlank() } ?: "Couldn't search Mirror right now."
                },
                isOffline = offlineLike,
            )
        }

        if (!searchGate.isLatest(token)) return@LaunchedEffect
        outcome = computed
        searching = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Movie header: portrait art + title, year, IMDb rating, genres
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                val posterShape = RoundedCornerShape(MirrorDimens.PosterRadius)
                Box(
                    modifier = Modifier
                        .width(92.dp)
                        .height(138.dp)
                        .clip(posterShape)
                        .background(MirrorColors.Surface2)
                        .border(0.75.dp, MirrorColors.Hairline, posterShape),
                ) {
                    AsyncImage(
                        model = movie.poster,
                        contentDescription = movie.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = movie.title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val imdbLabel = remember(movie.imdbRating) {
                        MovieDiscoveryLogic.formatDetailImdbLabel(movie.imdbRating)
                    }
                    val yearText = movie.year.trim()
                    if (yearText.isNotEmpty() || imdbLabel != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (yearText.isNotEmpty()) {
                                Text(
                                    text = yearText,
                                    style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                                        color = MirrorColors.TextSecondary,
                                    ),
                                )
                            }
                            if (yearText.isNotEmpty() && imdbLabel != null) {
                                Text("·", style = MaterialTheme.typography.bodySmall)
                            }
                            if (imdbLabel != null) {
                                Icon(
                                    imageVector = Icons.Rounded.Star,
                                    contentDescription = null,
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(13.dp),
                                )
                                Text(
                                    text = imdbLabel,
                                    style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                                        color = MirrorColors.TextPrimary,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                )
                            }
                        }
                    }
                    val visibleGenres = remember(movie.genres) {
                        movie.genres.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(4)
                    }
                    if (visibleGenres.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            visibleGenres.forEach { genre ->
                                Text(
                                    text = genre,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = MirrorColors.TextSecondary,
                                    ),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(MirrorColors.Surface2)
                                        .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    }
                }
            }

            if (movie.overview.isNotBlank()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = movie.overview.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = if (expandOverview) Int.MAX_VALUE else 4,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (movie.overview.length > 180) {
                        Text(
                            text = if (expandOverview) "Show less" else "Read more",
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = MirrorColors.Accent,
                                fontWeight = FontWeight.Medium,
                            ),
                            modifier = Modifier
                                .clickable { expandOverview = !expandOverview }
                                .padding(vertical = 2.dp),
                        )
                    }
                }
            }

            HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)

            Text(
                text = "Available on Mirror",
                style = MaterialTheme.typography.titleMedium,
            )

            when {
                searching -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MirrorColors.Surface2)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            color = MirrorColors.Accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Searching Mirror for \"${movie.title}\"…",
                            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                outcome is DiscoverySearchOutcome.SingleExact -> {
                    val exact = outcome as DiscoverySearchOutcome.SingleExact
                    MirrorMatchRowCard(
                        candidate = exact.primary,
                        isPrimaryMatch = true,
                        onClick = { onOpenMirrorTitle(exact.primary.item.ott, exact.primary.item.id) },
                    )
                    Button(
                        onClick = { onOpenMirrorTitle(exact.primary.item.ott, exact.primary.item.id) },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MirrorColors.ActionPrimaryBg,
                            contentColor = MirrorColors.ActionPrimaryFg,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Open on ${exact.primary.item.ott.displayName}",
                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                        )
                    }
                    if (exact.others.isNotEmpty()) {
                        Text(
                            text = "Other matches",
                            style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextTertiary),
                            modifier = Modifier.padding(top = 4.dp),
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            exact.others.take(4).forEach { alt ->
                                MirrorMatchRowCard(
                                    candidate = alt,
                                    isPrimaryMatch = false,
                                    onClick = { onOpenMirrorTitle(alt.item.ott, alt.item.id) },
                                )
                            }
                        }
                    }
                    PartialFailureFooter(
                        failedOtts = exact.failedOtts,
                        onRetry = { retryNonce++ },
                    )
                }

                outcome is DiscoverySearchOutcome.Ambiguous -> {
                    val amb = outcome as DiscoverySearchOutcome.Ambiguous
                    Text(
                        text = if (amb.hasExactMatches) {
                            "Multiple matches found — choose one to open."
                        } else {
                            "No exact match. Choose a closest title or search Mirror."
                        },
                        style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        amb.candidates.take(6).forEach { cand ->
                            MirrorMatchRowCard(
                                candidate = cand,
                                isPrimaryMatch = false,
                                onClick = { onOpenMirrorTitle(cand.item.ott, cand.item.id) },
                            )
                        }
                    }
                    if (!amb.hasExactMatches) {
                        OutlinedButton(
                            onClick = { onOpenManualSearch(movie.title) },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Search,
                                contentDescription = null,
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Search Mirror manually",
                                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                            )
                        }
                    }
                    PartialFailureFooter(
                        failedOtts = amb.failedOtts,
                        onRetry = { retryNonce++ },
                    )
                }

                outcome is DiscoverySearchOutcome.Empty -> {
                    val empty = outcome as DiscoverySearchOutcome.Empty
                    val failedNote = if (empty.failedOtts.isNotEmpty()) {
                        " Couldn't check ${empty.failedOtts.joinToString(", ") { it.displayName }}."
                    } else {
                        ""
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MirrorColors.Surface2)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Not found on Mirror",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MirrorColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                        Text(
                            text = "No matching title for \"${movie.title}\" across Netflix, Prime Video, or Hotstar.$failedNote",
                            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            OutlinedButton(
                                onClick = { onOpenManualSearch(movie.title) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(42.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Search,
                                    contentDescription = null,
                                    tint = MirrorColors.TextPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = "Search Mirror",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = MirrorColors.TextPrimary,
                                        fontWeight = FontWeight.SemiBold,
                                    ),
                                )
                            }
                            TextButton(
                                onClick = { retryNonce++ },
                                modifier = Modifier.height(42.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    tint = MirrorColors.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("Retry", color = MirrorColors.TextPrimary)
                            }
                        }
                    }
                }

                outcome is DiscoverySearchOutcome.Error -> {
                    val err = outcome as DiscoverySearchOutcome.Error
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MirrorColors.Surface2)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                            .padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = if (err.isOffline) "You're offline" else "Search unavailable",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = MirrorColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                        Text(
                            text = err.message,
                            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                        )
                        OutlinedButton(
                            onClick = { retryNonce++ },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            modifier = Modifier.height(40.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = null,
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Retry",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = MirrorColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MirrorMatchRowCard(
    candidate: DiscoveryMatchCandidate,
    isPrimaryMatch: Boolean,
    onClick: () -> Unit,
) {
    val item: SearchItem = candidate.item
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (isPrimaryMatch) MirrorColors.Surface3 else MirrorColors.Surface2)
            .border(
                width = 0.75.dp,
                color = if (isPrimaryMatch) Color(0x3DFFFFFF) else MirrorColors.Hairline,
                shape = shape,
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val thumbW = if (item.isPortrait) 44.dp else 72.dp
        val thumbH = if (item.isPortrait) 64.dp else 44.dp
        AsyncImage(
            model = item.poster,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(thumbW)
                .height(thumbH)
                .clip(RoundedCornerShape(6.dp))
                .background(MirrorColors.Surface1),
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.title.ifBlank { "Untitled" },
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                ),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OttDotBadge(ott = item.ott)
                if (isPrimaryMatch) {
                    Text(
                        text = "Exact match",
                        style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.Success),
                    )
                }
            }
        }
        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MirrorColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun PartialFailureFooter(
    failedOtts: Set<Ott>,
    onRetry: () -> Unit,
) {
    if (failedOtts.isEmpty()) return
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Couldn't check ${failedOtts.joinToString(", ") { it.displayName }}.",
            style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
            modifier = Modifier.weight(1f),
        )
        TextButton(onClick = onRetry) {
            Text("Retry", style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.Accent))
        }
    }
}
