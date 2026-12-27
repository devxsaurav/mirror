package com.personal.mirror.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreDiscoveryLogic
import com.personal.mirror.data.discovery.ExploreShelfKind
import com.personal.mirror.data.discovery.ExploreShelfSpec
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.ui.components.DiscoveryInlineMessageCard
import com.personal.mirror.ui.components.DiscoveryMovieCard
import com.personal.mirror.ui.components.DiscoveryMoviePreviewSheet
import com.personal.mirror.ui.components.DiscoveryRailShimmer
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.discovery.DiscoveryQueryKey
import com.personal.mirror.ui.discovery.DiscoveryRequestGate
import com.personal.mirror.ui.discovery.MovieDiscoveryLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private enum class ShelfContent { LOADING, ERROR, EMPTY, MOVIES }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExploreScreen(
    api: NetMirrorClient,
    selectedGenre: String?,
    onGenreChange: (String?) -> Unit,
    cachedMovies: Map<DiscoveryQueryKey, List<DiscoveryMovie>>,
    onMoviesLoaded: (DiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    isOnline: Boolean,
    listState: LazyListState = rememberLazyListState(),
    genreStripListState: LazyListState = rememberLazyListState(),
    shelfScrollPositions: Map<DiscoveryQueryKey, Pair<Int, Int>> = emptyMap(),
    onSaveShelfScrollPosition: (DiscoveryQueryKey, Int, Int) -> Unit = { _, _, _ -> },
    onOpenTitle: (Ott, String) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenSearchWithQuery: (String) -> Unit,
    contentPadding: PaddingValues,
) {
    val genres = remember { MovieDiscoveryLogic.genreChoices(MovieDiscovery.genres) }
    val normalizedGenre = remember(selectedGenre) {
        ExploreDiscoveryLogic.normalizeSelectedGenre(selectedGenre, MovieDiscovery.genres)
    }
    val shelves = remember(normalizedGenre) {
        ExploreDiscoveryLogic.buildShelves(normalizedGenre, MovieDiscovery.genres)
    }
    val loadSemaphore = remember { Semaphore(ExploreDiscoveryLogic.MAX_CONCURRENT_SHELF_LOADS) }

    val animationsEnabled = rememberAnimationsEnabled()
    var refreshNonce by remember { mutableIntStateOf(0) }
    var refreshingShelves by remember { mutableIntStateOf(0) }
    var previewMovie by remember { mutableStateOf<DiscoveryMovie?>(null) }

    // Deduplicate stacked genre shelves against Trending, Highly rated, and earlier genre shelves.
    val rawMoviesByShelfId by remember(shelves, cachedMovies) {
        derivedStateOf {
            buildMap<String, List<DiscoveryMovie>> {
                for (shelf in shelves) {
                    val key = DiscoveryQueryKey(shelf.mode, shelf.genre)
                    cachedMovies[key]?.let { put(shelf.id, it) }
                }
            }
        }
    }
    val displayedMoviesByShelfId = remember(shelves, rawMoviesByShelfId) {
        ExploreDiscoveryLogic.deduplicateShelves(shelves, rawMoviesByShelfId)
    }

    // Only reset vertical scroll when the user actively changes the genre filter (never on Detail return).
    var lastGenre by remember { mutableStateOf(normalizedGenre) }
    LaunchedEffect(normalizedGenre) {
        if (lastGenre != normalizedGenre) {
            lastGenre = normalizedGenre
            runCatching { listState.scrollToItem(0) }
            if (normalizedGenre == null) {
                runCatching { genreStripListState.scrollToItem(0) }
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas)
            .statusBarsPadding(),
    ) {
        // Header + accessible genre filter strip
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = MirrorDimens.ScreenHorizontal),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "Movies",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = if (normalizedGenre == null) {
                            "Worldwide movies"
                        } else {
                            "$normalizedGenre · Worldwide movies"
                        },
                        style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextTertiary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (normalizedGenre != null) {
                        val clearDescription = ExploreDiscoveryLogic.clearGenreFilterDescription(normalizedGenre)
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 40.dp)
                                .clip(RoundedCornerShape(20.dp))
                                .background(MirrorColors.Surface2)
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(20.dp))
                                .semantics {
                                    contentDescription = clearDescription
                                }
                                .clickable(role = Role.Button) { onGenreChange(null) }
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = null,
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(15.dp),
                            )
                            Text(
                                text = ExploreDiscoveryLogic.CLEAR_GENRE_FILTER_LABEL,
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = MirrorColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                softWrap = false,
                                modifier = Modifier.clearAndSetSemantics {},
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenSearch,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.Surface1)
                            .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Search,
                            contentDescription = "Search Mirror catalog",
                            tint = MirrorColors.TextPrimary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }

            // Accessible horizontal genre filter chips (All default)
            LazyRow(
                state = genreStripListState,
                contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.selectableGroup(),
            ) {
                items(
                    items = genres,
                    key = { it ?: "__all__" },
                ) { genre ->
                    val active = genre == normalizedGenre
                    val label = genre ?: "All"
                    val chipShape = RoundedCornerShape(10.dp)
                    Box(
                        modifier = Modifier
                            .clip(chipShape)
                            .background(
                                animateColorAsState(
                                    targetValue = if (active) MirrorColors.ActionPrimaryBg else MirrorColors.Surface1,
                                    animationSpec = if (animationsEnabled) tween(180) else snap(),
                                    label = "genreChip",
                                ).value,
                            )
                            .border(
                                width = 0.75.dp,
                                color = if (active) MirrorColors.ActionPrimaryBg else MirrorColors.Hairline,
                                shape = chipShape,
                            )
                            .selectable(
                                selected = active,
                                role = Role.RadioButton,
                                onClick = { if (!active) onGenreChange(genre) },
                            )
                            .defaultMinSize(minHeight = 40.dp)
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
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

        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)

        PullToRefreshBox(
            isRefreshing = refreshingShelves > 0,
            onRefresh = {
                refreshNonce++
            },
            modifier = Modifier.weight(1f),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    top = 14.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(20.dp),
            ) {
                items(
                    items = shelves,
                    key = { it.id },
                ) { shelf ->
                    val queryKey = DiscoveryQueryKey(shelf.mode, shelf.genre)
                    Box(modifier = if (animationsEnabled) Modifier.animateItem() else Modifier) {
                        ExploreShelfSection(
                            shelf = shelf,
                            queryKey = queryKey,
                            rawCachedMovies = cachedMovies[queryKey],
                            displayedMovies = displayedMoviesByShelfId[shelf.id],
                            selectedGenre = normalizedGenre,
                            isOnline = isOnline,
                            refreshNonce = refreshNonce,
                            onRefreshDelta = { refreshingShelves += it },
                            loadSemaphore = loadSemaphore,
                            initialScrollPosition = shelfScrollPositions[queryKey] ?: (0 to 0),
                            onSaveScrollPosition = { idx, offset ->
                                onSaveShelfScrollPosition(queryKey, idx, offset)
                            },
                            onMoviesLoaded = onMoviesLoaded,
                            onSelectMovie = { previewMovie = it },
                            onResetGenre = { onGenreChange(null) },
                        )
                    }
                }

                if (normalizedGenre != null) {
                    item(key = "genre_filter_reset_footer") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                                .clip(RoundedCornerShape(12.dp))
                                .background(MirrorColors.Surface1)
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Filtering rankings by $normalizedGenre",
                                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(
                                onClick = { onGenreChange(null) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            ) {
                                Text(
                                    text = "Show all genres",
                                    style = MaterialTheme.typography.labelMedium.copy(
                                        color = MirrorColors.Accent,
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
}

@Composable
private fun ExploreShelfSection(
    shelf: ExploreShelfSpec,
    queryKey: DiscoveryQueryKey,
    rawCachedMovies: List<DiscoveryMovie>?,
    displayedMovies: List<DiscoveryMovie>?,
    selectedGenre: String?,
    isOnline: Boolean,
    refreshNonce: Int,
    onRefreshDelta: (Int) -> Unit,
    loadSemaphore: Semaphore,
    initialScrollPosition: Pair<Int, Int>,
    onSaveScrollPosition: (Int, Int) -> Unit,
    onMoviesLoaded: (DiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    onSelectMovie: (DiscoveryMovie) -> Unit,
    onResetGenre: () -> Unit,
) {
    val requestGate = remember(queryKey) { DiscoveryRequestGate() }
    var retryNonce by remember(queryKey) { mutableIntStateOf(0) }
    var lastHandledRetryNonce by remember(queryKey) { mutableIntStateOf(0) }
    var lastHandledRefreshNonce by remember(queryKey) { mutableIntStateOf(refreshNonce) }
    var loading by remember(queryKey) { mutableStateOf(rawCachedMovies == null) }
    var errorMessage by remember(queryKey) { mutableStateOf<String?>(null) }
    var lastOnline by remember(queryKey) { mutableStateOf(isOnline) }

    val rowListState = remember(queryKey) {
        LazyListState(
            firstVisibleItemIndex = initialScrollPosition.first,
            firstVisibleItemScrollOffset = initialScrollPosition.second,
        )
    }

    DisposableEffect(queryKey, rowListState) {
        onDispose {
            onSaveScrollPosition(
                rowListState.firstVisibleItemIndex,
                rowListState.firstVisibleItemScrollOffset,
            )
        }
    }

    // Auto-retry this shelf independently when connectivity returns after an offline error.
    LaunchedEffect(isOnline) {
        if (!lastOnline && isOnline && errorMessage != null) {
            retryNonce++
        }
        lastOnline = isOnline
    }

    LaunchedEffect(queryKey, retryNonce, refreshNonce) {
        val pullRefresh = refreshNonce != lastHandledRefreshNonce
        val forceRefresh = pullRefresh || retryNonce != lastHandledRetryNonce
        lastHandledRefreshNonce = refreshNonce
        lastHandledRetryNonce = retryNonce

        if (rawCachedMovies != null && !forceRefresh) {
            loading = false
            errorMessage = null
            return@LaunchedEffect
        }

        val token = requestGate.nextToken()
        if (!isOnline && rawCachedMovies == null) {
            loading = false
            errorMessage = "Connect to browse movie picks."
            return@LaunchedEffect
        }

        loading = true
        errorMessage = null

        if (pullRefresh) onRefreshDelta(1)
        val result = try {
            loadSemaphore.withPermit {
                try {
                    Result.success(
                        MovieDiscovery.movies(
                            mode = queryKey.mode,
                            genre = queryKey.genre,
                            forceRefresh = forceRefresh,
                        ),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
        } finally {
            if (pullRefresh) onRefreshDelta(-1)
        }

        if (!requestGate.isLatest(token)) return@LaunchedEffect

        result
            .onSuccess { list ->
                onMoviesLoaded(queryKey, list)
                errorMessage = null
            }
            .onFailure { err ->
                if (rawCachedMovies == null) {
                    errorMessage = if (!isOnline || MovieDiscoveryLogic.isNetworkLikeError(err)) {
                        "Connect to browse movie picks."
                    } else {
                        friendlyErrorMessage(err.message, "Couldn't load ${shelf.title.lowercase()}. Try again.")
                    }
                }
            }
        loading = false
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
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
                text = shelf.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 10.dp)
                    .semantics { heading() },
            )
            Text(
                text = shelf.subtitle,
                style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        val movies = displayedMovies ?: rawCachedMovies
        val content = when {
            loading && movies == null -> ShelfContent.LOADING
            errorMessage != null && movies == null -> ShelfContent.ERROR
            movies != null && movies.isEmpty() -> ShelfContent.EMPTY
            movies != null -> ShelfContent.MOVIES
            else -> ShelfContent.LOADING
        }
        Crossfade(
            targetState = content,
            animationSpec = if (rememberAnimationsEnabled()) tween(200) else snap(),
            label = "shelfContent",
        ) { content ->
            when (content) {
                ShelfContent.LOADING -> {
                    DiscoveryRailShimmer()
                }

                ShelfContent.ERROR -> {
                    DiscoveryInlineMessageCard(
                        title = if (!isOnline) "You're offline" else "Couldn't load ${shelf.title}",
                        subtitle = errorMessage.orEmpty(),
                        primaryActionLabel = "Retry",
                        onPrimaryAction = { retryNonce++ },
                    )
                }

                ShelfContent.EMPTY -> {
                    val emptyTitle = when (shelf.kind) {
                        ExploreShelfKind.TOP_RATED -> if (selectedGenre != null) {
                            "No 7.0+ picks in $selectedGenre"
                        } else {
                            "No 7.0+ picks right now"
                        }
                        ExploreShelfKind.TRENDING -> if (selectedGenre != null) {
                            "No movies in $selectedGenre"
                        } else {
                            "No trending picks right now"
                        }
                        ExploreShelfKind.GENRE -> "No ${shelf.title} picks right now"
                    }
                    val emptySubtitle = if (shelf.mode == DiscoveryMode.TOP_RATED) {
                        "None of the popular movies in this sample scored 7.0 or higher."
                    } else {
                        "Try another genre or refresh."
                    }
                    val actionLabel = if (selectedGenre != null) {
                        ExploreDiscoveryLogic.CLEAR_GENRE_FILTER_LABEL
                    } else {
                        "Retry"
                    }
                    val actionContentDescription = selectedGenre?.let {
                        ExploreDiscoveryLogic.clearGenreFilterDescription(it)
                    }
                    DiscoveryInlineMessageCard(
                        title = emptyTitle,
                        subtitle = emptySubtitle,
                        primaryActionLabel = actionLabel,
                        onPrimaryAction = {
                            if (selectedGenre != null) onResetGenre() else retryNonce++
                        },
                        primaryActionContentDescription = actionContentDescription,
                    )
                }

                ShelfContent.MOVIES -> {
                    val items = movies.orEmpty()
                    LazyRow(
                        state = rowListState,
                        contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
                    ) {
                        itemsIndexed(
                            items = items,
                            key = { idx, movie -> "${shelf.id}_${movie.imdbId}_$idx" },
                        ) { idx, movie ->
                            DiscoveryMovieCard(
                                movie = movie,
                                index = idx,
                                total = items.size,
                                onClick = { onSelectMovie(movie) },
                            )
                        }
                    }
                }
            }
        }
    }
}
