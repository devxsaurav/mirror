package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreDiscoveryLogic
import com.personal.mirror.data.discovery.ExploreShelfKind
import com.personal.mirror.data.discovery.ExploreShelfSpec
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvDiscoveryInlineCard
import com.personal.mirror.tv.ui.components.TvDiscoveryLoadingRail
import com.personal.mirror.tv.ui.components.TvDiscoveryMovieCard
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.discovery.TvDiscoveryQueryKey
import com.personal.mirror.tv.ui.discovery.TvDiscoveryRequestGate
import com.personal.mirror.tv.ui.discovery.TvMovieDiscoveryLogic
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvExploreScreen(
    selectedGenre: String?,
    onGenreChange: (String?) -> Unit,
    cachedMovies: Map<TvDiscoveryQueryKey, List<DiscoveryMovie>>,
    onMoviesLoaded: (TvDiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    genreStripListState: LazyListState = rememberLazyListState(),
    shelfScrollPositions: Map<TvDiscoveryQueryKey, Pair<Int, Int>> = emptyMap(),
    onSaveShelfScrollPosition: (TvDiscoveryQueryKey, Int, Int) -> Unit = { _, _, _ -> },
    entryFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    restoreCardKey: String? = null,
    onCardFocused: (String) -> Unit = {},
    onRestoreCardConsumed: () -> Unit = {},
    onSelectMovie: (DiscoveryMovie) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val genres = remember { TvMovieDiscoveryLogic.genreChoices(MovieDiscovery.genres) }
    val normalizedGenre = remember(selectedGenre) {
        ExploreDiscoveryLogic.normalizeSelectedGenre(selectedGenre, MovieDiscovery.genres)
    }
    val shelves = remember(normalizedGenre) {
        TvMovieDiscoveryLogic.buildExploreShelves(normalizedGenre, MovieDiscovery.genres)
    }
    val loadSemaphore = remember { Semaphore(ExploreDiscoveryLogic.MAX_CONCURRENT_SHELF_LOADS) }
    val leftToRail = remember(railFocusRequester) {
        Modifier.focusProperties { left = railFocusRequester }
    }

    var refreshNonce by remember { mutableIntStateOf(0) }

    val rawMoviesByShelfId = remember(shelves, cachedMovies.toMap()) {
        buildMap<String, List<DiscoveryMovie>> {
            for (shelf in shelves) {
                val key = TvDiscoveryQueryKey(shelf.mode, shelf.genre)
                cachedMovies[key]?.let { put(shelf.id, it) }
            }
        }
    }
    val displayedMoviesByShelfId = remember(shelves, rawMoviesByShelfId) {
        TvMovieDiscoveryLogic.deduplicateExploreShelves(shelves, rawMoviesByShelfId)
    }

    // Reset vertical scroll only when the genre filter actively changes (never on Detail return).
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

    fun resetToAllGenres() {
        onGenreChange(null)
        scope.launch {
            runCatching { listState.scrollToItem(0) }
            runCatching { genreStripListState.scrollToItem(0) }
            withFrameNanos { }
            withFrameNanos { }
            runCatching { entryFocusRequester.requestFocus() }
        }
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(top = 20.dp, bottom = 44.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Compact header with Explore title, honest caption, optional Reset chip, and Refresh
        item(key = "explore_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = TvDimens.OverscanHorizontal),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Text(
                        text = "Explore",
                        style = MaterialTheme.typography.headlineMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    Text(
                        text = if (normalizedGenre == null) {
                            "Worldwide movies"
                        } else {
                            "$normalizedGenre · Worldwide movies"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = TvColors.TextTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Row(
                    modifier = Modifier
                        .focusRestorer()
                        .focusGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (normalizedGenre != null) {
                        val clearDescription = ExploreDiscoveryLogic.clearGenreFilterDescription(normalizedGenre)
                        TvFocusableSurface(
                            onClick = ::resetToAllGenres,
                            modifier = Modifier
                                .height(38.dp)
                                .then(leftToRail),
                            shape = RoundedCornerShape(9.dp),
                            backgroundColor = TvColors.Surface2,
                            focusedBackgroundColor = TvColors.ActionPrimaryBg,
                            borderColor = TvColors.Hairline,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.03f,
                            role = Role.Button,
                            contentDescription = clearDescription,
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = null,
                                    tint = if (focused) TvColors.ActionPrimaryFg else TvColors.Accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = ExploreDiscoveryLogic.CLEAR_GENRE_FILTER_LABEL,
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                                    maxLines = 1,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                        }
                    }

                    TvFocusableSurface(
                        onClick = { refreshNonce++ },
                        modifier = Modifier
                            .size(38.dp)
                            .then(if (normalizedGenre == null) leftToRail else Modifier),
                        shape = CircleShape,
                        backgroundColor = TvColors.GlassBg,
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.Hairline,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.05f,
                        role = Role.Button,
                        contentDescription = "Refresh Explore",
                    ) { focused ->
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
        }

        // Stable accessible genre filter row (All default)
        item(key = "explore_genres") {
            LazyRow(
                state = genreStripListState,
                contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .focusRestorer()
                    .focusGroup(),
            ) {
                itemsIndexed(
                    items = genres,
                    key = { _, g -> g ?: "__all__" },
                ) { idx, genre ->
                    val selected = genre == normalizedGenre
                    val chipModifier = Modifier
                        .then(if (idx == 0) leftToRail else Modifier)
                        .then(if (selected) Modifier.focusRequester(entryFocusRequester) else Modifier)
                    TvFilterChip(
                        label = genre ?: "All",
                        selected = selected,
                        onClick = { if (!selected) onGenreChange(genre) },
                        modifier = chipModifier,
                    )
                }
            }
        }

        // Separate Trending and Highly rated shelves visible together, then stacked genre shelves below
        itemsIndexed(
            items = shelves,
            key = { _, shelf -> shelf.id },
        ) { _, shelf ->
            val queryKey = TvDiscoveryQueryKey(shelf.mode, shelf.genre)
            TvExploreShelfSection(
                shelf = shelf,
                queryKey = queryKey,
                rawCachedMovies = cachedMovies[queryKey],
                displayedMovies = displayedMoviesByShelfId[shelf.id],
                selectedGenre = normalizedGenre,
                refreshNonce = refreshNonce,
                loadSemaphore = loadSemaphore,
                initialScrollPosition = shelfScrollPositions[queryKey] ?: (0 to 0),
                onSaveScrollPosition = { idx, offset ->
                    onSaveShelfScrollPosition(queryKey, idx, offset)
                },
                railFocusRequester = railFocusRequester,
                restoreCardKey = restoreCardKey,
                onCardFocused = onCardFocused,
                onRestoreCardConsumed = onRestoreCardConsumed,
                onMoviesLoaded = onMoviesLoaded,
                onSelectMovie = onSelectMovie,
                onResetGenre = ::resetToAllGenres,
            )
        }

        if (normalizedGenre != null) {
            item(key = "tv_explore_reset_footer") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = TvDimens.OverscanHorizontal)
                        .clip(RoundedCornerShape(12.dp))
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Showing $normalizedGenre across Trending and Highly rated",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 16.dp),
                    )
                    TvActionButton(
                        label = "Show all genres",
                        onClick = ::resetToAllGenres,
                        modifier = leftToRail,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvExploreShelfSection(
    shelf: ExploreShelfSpec,
    queryKey: TvDiscoveryQueryKey,
    rawCachedMovies: List<DiscoveryMovie>?,
    displayedMovies: List<DiscoveryMovie>?,
    selectedGenre: String?,
    refreshNonce: Int,
    loadSemaphore: Semaphore,
    initialScrollPosition: Pair<Int, Int>,
    onSaveScrollPosition: (Int, Int) -> Unit,
    railFocusRequester: FocusRequester,
    restoreCardKey: String?,
    onCardFocused: (String) -> Unit,
    onRestoreCardConsumed: () -> Unit,
    onMoviesLoaded: (TvDiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    onSelectMovie: (DiscoveryMovie) -> Unit,
    onResetGenre: () -> Unit,
) {
    val context = LocalContext.current
    val requestGate = remember(queryKey) { TvDiscoveryRequestGate() }
    var retryNonce by remember(queryKey) { mutableIntStateOf(0) }
    var lastHandledRetryNonce by remember(queryKey) { mutableIntStateOf(0) }
    var lastHandledRefreshNonce by remember(queryKey) { mutableIntStateOf(refreshNonce) }
    var loading by remember(queryKey) { mutableStateOf(rawCachedMovies == null) }
    var errorState by remember(queryKey) { mutableStateOf<Pair<String, Boolean>?>(null) }

    val rowListState = remember(queryKey) {
        LazyListState(
            firstVisibleItemIndex = initialScrollPosition.first,
            firstVisibleItemScrollOffset = initialScrollPosition.second,
        )
    }
    val leftToRail = remember(railFocusRequester) {
        Modifier.focusProperties { left = railFocusRequester }
    }

    DisposableEffect(queryKey, rowListState) {
        onDispose {
            onSaveScrollPosition(
                rowListState.firstVisibleItemIndex,
                rowListState.firstVisibleItemScrollOffset,
            )
        }
    }

    LaunchedEffect(queryKey, retryNonce, refreshNonce) {
        val forceRefresh = refreshNonce != lastHandledRefreshNonce || retryNonce != lastHandledRetryNonce
        lastHandledRefreshNonce = refreshNonce
        lastHandledRetryNonce = retryNonce

        if (rawCachedMovies != null && !forceRefresh) {
            loading = false
            errorState = null
            return@LaunchedEffect
        }

        val token = requestGate.nextToken()
        val online = TvMovieDiscoveryLogic.isNetworkOnline(context)
        if (!online && rawCachedMovies == null) {
            loading = false
            errorState = "Connect to browse movie picks." to true
            return@LaunchedEffect
        }

        loading = true
        errorState = null

        val result = loadSemaphore.withPermit {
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

        if (!requestGate.isLatest(token)) return@LaunchedEffect

        result
            .onSuccess { list ->
                onMoviesLoaded(queryKey, list)
                errorState = null
            }
            .onFailure { err ->
                if (rawCachedMovies == null) {
                    val offlineLike = !TvMovieDiscoveryLogic.isNetworkOnline(context) ||
                        TvMovieDiscoveryLogic.isNetworkLikeError(err)
                    val msg = if (offlineLike) {
                        "Connect to browse movie picks."
                    } else {
                        err.message?.takeIf { it.isNotBlank() } ?: "Couldn't load ${shelf.title.lowercase()}."
                    }
                    errorState = msg to offlineLike
                }
            }
        loading = false
    }

    val movies = displayedMovies ?: rawCachedMovies

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvDimens.OverscanHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = shelf.title,
                style = MaterialTheme.typography.titleLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
                    .semantics { heading() },
            )
            val countSuffix = movies?.takeIf { it.isNotEmpty() }?.let { " · ${it.size} movies" }.orEmpty()
            Text(
                text = shelf.subtitle + countSuffix,
                style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                color = TvColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        when {
            loading && movies == null -> {
                TvDiscoveryLoadingRail()
            }

            errorState != null && movies == null -> {
                val (msg, offline) = errorState!!
                TvDiscoveryInlineCard(
                    title = if (offline) "You're offline" else "Couldn't load ${shelf.title}",
                    subtitle = msg,
                    actionLabel = "Retry",
                    actionIcon = Icons.Rounded.Refresh,
                    onAction = { retryNonce++ },
                    actionModifier = leftToRail,
                )
            }

            movies != null && movies.isEmpty() -> {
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
                TvDiscoveryInlineCard(
                    title = emptyTitle,
                    subtitle = emptySubtitle,
                    actionLabel = actionLabel,
                    actionIcon = if (selectedGenre != null) Icons.Rounded.Close else Icons.Rounded.Refresh,
                    onAction = {
                        if (selectedGenre != null) onResetGenre() else retryNonce++
                    },
                    actionModifier = leftToRail,
                    actionContentDescription = actionContentDescription,
                )
            }

            movies != null -> {
                LazyRow(
                    state = rowListState,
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
                        items = movies,
                        key = { idx, movie -> "${shelf.id}_${movie.imdbId}_$idx" },
                    ) { idx, movie ->
                        val cardKey = "${shelf.id}:${movie.imdbId}"
                        val restoreRequester = if (cardKey == restoreCardKey) {
                            remember(cardKey) { FocusRequester() }
                        } else {
                            null
                        }
                        if (restoreRequester != null) {
                            LaunchedEffect(restoreCardKey) {
                                withFrameNanos { }
                                val ok = runCatching { restoreRequester.requestFocus() }.getOrDefault(false)
                                if (ok) {
                                    onRestoreCardConsumed()
                                }
                            }
                        }
                        val cardMod = Modifier
                            .then(if (idx == 0) leftToRail else Modifier)
                            .then(if (restoreRequester != null) Modifier.focusRequester(restoreRequester) else Modifier)
                        TvDiscoveryMovieCard(
                            movie = movie,
                            index = idx,
                            total = movies.size,
                            onClick = {
                                onCardFocused(cardKey)
                                onSelectMovie(movie)
                            },
                            modifier = cardMod,
                            onFocused = { onCardFocused(cardKey) },
                        )
                    }
                }
            }

            else -> {
                TvDiscoveryLoadingRail()
            }
        }
    }
}
