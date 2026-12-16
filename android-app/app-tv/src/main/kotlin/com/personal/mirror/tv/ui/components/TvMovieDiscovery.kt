package com.personal.mirror.tv.ui.components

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
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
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
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.discovery.DiscoveryMode
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.tv.ui.discovery.TvDiscoveryMatchCandidate
import com.personal.mirror.tv.ui.discovery.TvDiscoveryQueryKey
import com.personal.mirror.tv.ui.discovery.TvDiscoveryRequestGate
import com.personal.mirror.tv.ui.discovery.TvDiscoverySearchOutcome
import com.personal.mirror.tv.ui.discovery.TvMovieDiscoveryLogic
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import kotlinx.coroutines.CancellationException

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvMovieDiscoverySection(
    mode: DiscoveryMode,
    selectedGenre: String?,
    cachedMovies: Map<TvDiscoveryQueryKey, List<DiscoveryMovie>>,
    onModeChange: (DiscoveryMode) -> Unit,
    onGenreChange: (String?) -> Unit,
    onMoviesLoaded: (TvDiscoveryQueryKey, List<DiscoveryMovie>) -> Unit,
    onSelectMovie: (DiscoveryMovie) -> Unit,
    refreshNonce: Int = 0,
    rowListState: LazyListState = rememberLazyListState(),
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val activeKey = remember(mode, selectedGenre) { TvDiscoveryQueryKey(mode, selectedGenre) }
    val genres = remember { TvMovieDiscoveryLogic.genreChoices(MovieDiscovery.genres) }
    val requestGate = remember { TvDiscoveryRequestGate() }

    var retryNonce by remember { mutableIntStateOf(0) }
    var lastHandledRetryNonce by remember { mutableIntStateOf(0) }
    var lastHandledRefreshNonce by remember { mutableIntStateOf(refreshNonce) }
    var loadingKey by remember { mutableStateOf<TvDiscoveryQueryKey?>(null) }
    var errorForKey by remember { mutableStateOf<Pair<TvDiscoveryQueryKey, Pair<String, Boolean>>?>(null) }

    val moviesForActiveKey = cachedMovies[activeKey]
    val isLoadingActive = loadingKey == activeKey && moviesForActiveKey == null
    val activeError = errorForKey?.takeIf { it.first == activeKey }?.second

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
        val online = TvMovieDiscoveryLogic.isNetworkOnline(context)
        if (!online && cached == null) {
            loadingKey = null
            errorForKey = activeKey to ("Connect to browse movie picks." to true)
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
                    val offlineLike = !TvMovieDiscoveryLogic.isNetworkOnline(context) ||
                        TvMovieDiscoveryLogic.isNetworkLikeError(err)
                    val msg = if (offlineLike) {
                        "Connect to browse movie picks."
                    } else {
                        err.message?.takeIf { it.isNotBlank() } ?: "Couldn't load movie picks."
                    }
                    errorForKey = activeKey to (msg to offlineLike)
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
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Title & honest source/sample caption
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvDimens.OverscanHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Discover Movies",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )
            val countSuffix = moviesForActiveKey?.takeIf { it.isNotEmpty() }?.let { " · ${it.size} movies" }.orEmpty()
            Text(
                text = TvMovieDiscoveryLogic.modeSubtitle(mode) + countSuffix,
                style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                color = TvColors.TextTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        // Mode switcher (stable outside loading/content branch so D-pad focus never drops)
        Row(
            modifier = Modifier
                .padding(horizontal = TvDimens.OverscanHorizontal)
                .clip(RoundedCornerShape(11.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(11.dp))
                .padding(4.dp)
                .focusRestorer()
                .focusGroup(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            DiscoveryMode.entries.forEach { option ->
                val active = option == mode
                TvFocusableSurface(
                    onClick = { if (!active) onModeChange(option) },
                    modifier = Modifier.height(34.dp),
                    shape = RoundedCornerShape(8.dp),
                    backgroundColor = if (active) Color(0x2EFFFFFF) else Color.Transparent,
                    focusedBackgroundColor = TvColors.ActionPrimaryBg,
                    borderColor = Color.Transparent,
                    focusedBorderColor = TvColors.FocusRing,
                    scaleOnFocus = 1.0f,
                    role = Role.Tab,
                    selected = active,
                ) { focused ->
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = TvMovieDiscoveryLogic.modeLabel(option),
                            style = MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (active || focused) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                            color = when {
                                focused -> TvColors.ActionPrimaryFg
                                active -> TvColors.TextPrimary
                                else -> TvColors.TextSecondary
                            },
                            maxLines = 1,
                        )
                    }
                }
            }
        }

        // Scrollable genre chip strip including All (stable outside loading/content branch)
        LazyRow(
            contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 2.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier
                .focusRestorer()
                .focusGroup(),
        ) {
            items(
                items = genres,
                key = { it ?: "__all__" },
            ) { genre ->
                TvFilterChip(
                    label = genre ?: "All",
                    selected = genre == selectedGenre,
                    onClick = { if (genre != selectedGenre) onGenreChange(genre) },
                )
            }
        }

        // Movie cards rail / loading / offline / empty state
        when {
            isLoadingActive -> {
                TvDiscoveryLoadingRail()
            }

            activeError != null && moviesForActiveKey == null -> {
                val (msg, offline) = activeError
                TvDiscoveryInlineCard(
                    title = if (offline) "You're offline" else "Couldn't load movies",
                    subtitle = msg,
                    actionLabel = "Retry",
                    actionIcon = Icons.Rounded.Refresh,
                    onAction = { retryNonce++ },
                )
            }

            moviesForActiveKey != null && moviesForActiveKey.isEmpty() -> {
                val emptyTitle = if (mode == DiscoveryMode.TOP_RATED) {
                    if (selectedGenre != null) "No 7.0+ picks in $selectedGenre" else "No 7.0+ picks right now"
                } else {
                    if (selectedGenre != null) "No movies in $selectedGenre" else "No movie picks right now"
                }
                val emptySubtitle = if (mode == DiscoveryMode.TOP_RATED) {
                    "None of the popular movies in this sample scored 7.0 or higher."
                } else {
                    "Try another genre or refresh."
                }
                TvDiscoveryInlineCard(
                    title = emptyTitle,
                    subtitle = emptySubtitle,
                    actionLabel = when {
                        selectedGenre != null -> "All genres"
                        mode == DiscoveryMode.TOP_RATED -> "Show Trending"
                        else -> "Retry"
                    },
                    actionIcon = null,
                    onAction = {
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
                        items = moviesForActiveKey,
                        key = { idx, movie -> "${activeKey.mode.name}_${activeKey.genre ?: "all"}_${movie.imdbId}_$idx" },
                    ) { idx, movie ->
                        TvDiscoveryMovieCard(
                            movie = movie,
                            index = idx,
                            total = moviesForActiveKey.size,
                            onClick = { onSelectMovie(movie) },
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

@Composable
private fun TvDiscoveryMovieCard(
    movie: DiscoveryMovie,
    index: Int,
    total: Int,
    onClick: () -> Unit,
) {
    val context = LocalContext.current
    val decodeW = remember { (TvDimens.PortraitWidth.value * 2f).toInt().coerceIn(160, 480) }
    val decodeH = remember { (TvDimens.PortraitHeight.value * 2f).toInt().coerceIn(120, 480) }
    val scoreText = remember(movie.imdbRating) { TvMovieDiscoveryLogic.formatImdbScore(movie.imdbRating) }
    val yearText = movie.year.trim()
    val label = remember(movie, index, total) {
        TvMovieDiscoveryLogic.accessibleMovieLabel(movie, index, total)
    }

    Column(
        modifier = Modifier.width(TvDimens.PortraitWidth),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TvFocusableSurface(
            onClick = onClick,
            modifier = Modifier
                .width(TvDimens.PortraitWidth)
                .height(TvDimens.PortraitHeight),
            shape = RoundedCornerShape(TvDimens.CardRadius),
            backgroundColor = TvColors.Surface1,
            focusedBackgroundColor = TvColors.Surface2,
            borderColor = TvColors.HairlineSubtle,
            focusedBorderColor = TvColors.FocusRing,
            doubleRingOnFocus = true,
            scaleOnFocus = 1.045f,
            role = Role.Button,
            contentDescription = label,
        ) { focused ->
            AsyncImage(
                model = remember(movie.poster) {
                    ImageRequest.Builder(context)
                        .data(movie.poster)
                        .size(decodeW, decodeH)
                        .scale(Scale.FILL)
                        .build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0x40000000)),
                                startY = 80f,
                            ),
                        ),
                )
            }
        }
        Text(
            text = movie.title,
            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
            color = TvColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
        if (yearText.isNotEmpty() || scoreText != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.clearAndSetSemantics {},
            ) {
                if (yearText.isNotEmpty()) {
                    Text(
                        text = yearText,
                        style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                        color = TvColors.TextTertiary,
                        maxLines = 1,
                    )
                }
                if (yearText.isNotEmpty() && scoreText != null) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.labelSmall,
                        color = TvColors.TextTertiary,
                    )
                }
                if (scoreText != null) {
                    Icon(
                        imageVector = Icons.Rounded.Star,
                        contentDescription = null,
                        tint = TvColors.Accent,
                        modifier = Modifier.size(12.dp),
                    )
                    Text(
                        text = scoreText,
                        style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle).copy(
                            fontWeight = FontWeight.SemiBold,
                        ),
                        color = TvColors.TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvDiscoveryLoadingRail() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TvDimens.OverscanHorizontal, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
    ) {
        repeat(5) {
            Column(
                modifier = Modifier.width(TvDimens.PortraitWidth),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .width(TvDimens.PortraitWidth)
                        .height(TvDimens.PortraitHeight)
                        .clip(RoundedCornerShape(TvDimens.CardRadius))
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(TvDimens.CardRadius)),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.8f)
                        .height(14.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(TvColors.Surface1),
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.5f)
                        .height(12.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(TvColors.Surface1),
                )
            }
        }
    }
}

@Composable
private fun TvDiscoveryInlineCard(
    title: String,
    subtitle: String,
    actionLabel: String,
    actionIcon: androidx.compose.ui.graphics.vector.ImageVector?,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = TvDimens.OverscanHorizontal, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(TvColors.Surface1)
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 20.dp, vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 16.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = TvColors.TextPrimary,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = TvColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        TvActionButton(
            label = actionLabel,
            icon = actionIcon,
            onClick = onAction,
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun TvDiscoveryMoviePreviewDialog(
    movie: DiscoveryMovie,
    api: NetMirrorClient,
    onOpenMirrorTitle: (Ott, String) -> Unit,
    onOpenManualSearch: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val searchGate = remember { TvDiscoveryRequestGate() }
    var retryNonce by remember { mutableIntStateOf(0) }
    var searching by remember(movie.imdbId) { mutableStateOf(true) }
    var outcome by remember(movie.imdbId) { mutableStateOf<TvDiscoverySearchOutcome?>(null) }

    val primaryActionFocus = remember(movie.imdbId) { FocusRequester() }
    val closeActionFocus = remember(movie.imdbId) { FocusRequester() }

    LaunchedEffect(movie.imdbId, retryNonce) {
        val token = searchGate.nextToken()
        if (!TvMovieDiscoveryLogic.isNetworkOnline(context)) {
            searching = false
            outcome = TvDiscoverySearchOutcome.Error(
                message = "Reconnect to check availability on Mirror.",
                isOffline = true,
            )
            return@LaunchedEffect
        }

        searching = true
        outcome = null

        val computed = try {
            val primaryResult = api.unifiedSearch(movie.title)
            var ranked = TvMovieDiscoveryLogic.rankMirrorMatches(movie, primaryResult)
            if (ranked is TvDiscoverySearchOutcome.Empty && primaryResult.items.isEmpty()) {
                val fallback = TvMovieDiscoveryLogic.fallbackSearchQuery(movie.title)
                if (fallback != null) {
                    val fallbackResult = api.unifiedSearch(fallback)
                    ranked = TvMovieDiscoveryLogic.rankMirrorMatches(movie, fallbackResult)
                }
            }
            ranked
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            val offlineLike = !TvMovieDiscoveryLogic.isNetworkOnline(context) ||
                TvMovieDiscoveryLogic.isNetworkLikeError(t)
            TvDiscoverySearchOutcome.Error(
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

    LaunchedEffect(searching, outcome) {
        withFrameNanos { }
        val target = if (searching) closeActionFocus else primaryActionFocus
        if (!runCatching { target.requestFocus() }.getOrDefault(false)) {
            runCatching { closeActionFocus.requestFocus() }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            modifier = Modifier
                .width(840.dp)
                .heightIn(min = 380.dp, max = 504.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(18.dp))
                .padding(22.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // Left: Movie preview metadata (poster, title, year, IMDb score, genres, overview)
            Column(
                modifier = Modifier
                    .weight(1.05f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    Box(
                        modifier = Modifier
                            .width(110.dp)
                            .height(165.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(TvColors.Surface2)
                            .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp)),
                    ) {
                        AsyncImage(
                            model = remember(movie.poster) {
                                ImageRequest.Builder(context)
                                    .data(movie.poster)
                                    .size(220, 330)
                                    .scale(Scale.FILL)
                                    .build()
                            },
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
                            style = MaterialTheme.typography.headlineMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() },
                        )
                        val imdbLabel = remember(movie.imdbRating) {
                            TvMovieDiscoveryLogic.formatDetailImdbLabel(movie.imdbRating)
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
                                        style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                                        color = TvColors.TextSecondary,
                                    )
                                }
                                if (yearText.isNotEmpty() && imdbLabel != null) {
                                    Text("·", style = MaterialTheme.typography.labelMedium, color = TvColors.TextTertiary)
                                }
                                if (imdbLabel != null) {
                                    Icon(
                                        imageVector = Icons.Rounded.Star,
                                        contentDescription = null,
                                        tint = TvColors.Accent,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = imdbLabel,
                                        style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle).copy(
                                            fontWeight = FontWeight.SemiBold,
                                        ),
                                        color = TvColors.TextPrimary,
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
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TvColors.TextSecondary,
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(TvColors.Surface2)
                                            .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(6.dp))
                                            .padding(horizontal = 8.dp, vertical = 3.dp),
                                    )
                                }
                            }
                        }
                    }
                }

                if (movie.overview.isNotBlank()) {
                    Text(
                        text = movie.overview.trim(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = TvColors.TextSecondary,
                        maxLines = 7,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            // Subtle vertical divider
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(340.dp)
                    .background(TvColors.Hairline),
            )

            // Right: Playable Mirror search results & actions
            Column(
                modifier = Modifier
                    .weight(1f)
                    .focusGroup(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Available on Mirror",
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.semantics { heading() },
                )

                when {
                    searching -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(TvColors.Surface2)
                                .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(10.dp))
                                .padding(horizontal = 14.dp, vertical = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator(
                                color = TvColors.Accent,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(20.dp),
                            )
                            Text(
                                text = "Searching Mirror for \"${movie.title}\"…",
                                style = MaterialTheme.typography.bodySmall,
                                color = TvColors.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }

                    outcome is TvDiscoverySearchOutcome.SingleExact -> {
                        val exact = outcome as TvDiscoverySearchOutcome.SingleExact
                        TvActionButton(
                            label = "Open on ${exact.primary.item.ott.displayName}",
                            icon = Icons.Rounded.PlayArrow,
                            primary = true,
                            onClick = { onOpenMirrorTitle(exact.primary.item.ott, exact.primary.item.id) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(primaryActionFocus),
                        )
                        TvMirrorMatchRow(
                            candidate = exact.primary,
                            isPrimaryMatch = true,
                            onClick = { onOpenMirrorTitle(exact.primary.item.ott, exact.primary.item.id) },
                        )
                        if (exact.others.isNotEmpty()) {
                            Text(
                                text = "Other matches",
                                style = MaterialTheme.typography.labelSmall,
                                color = TvColors.TextTertiary,
                            )
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 156.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(
                                    items = exact.others.take(4),
                                    key = { "${it.item.ott.code}_${it.item.id}" },
                                ) { alt ->
                                    TvMirrorMatchRow(
                                        candidate = alt,
                                        isPrimaryMatch = false,
                                        onClick = { onOpenMirrorTitle(alt.item.ott, alt.item.id) },
                                    )
                                }
                            }
                        }
                        if (exact.failedOtts.isNotEmpty()) {
                            Text(
                                text = "Couldn't check ${exact.failedOtts.joinToString(", ") { it.displayName }}.",
                                style = MaterialTheme.typography.labelSmall,
                                color = TvColors.TextTertiary,
                            )
                        }
                    }

                    outcome is TvDiscoverySearchOutcome.Ambiguous -> {
                        val amb = outcome as TvDiscoverySearchOutcome.Ambiguous
                        Text(
                            text = if (amb.hasExactMatches) {
                                "Multiple matches found — choose one."
                            } else {
                                "No exact match. Choose a closest title or search Mirror."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TvColors.TextSecondary,
                        )
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 236.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            itemsIndexed(
                                items = amb.candidates.take(6),
                                key = { _, cand -> "${cand.item.ott.code}_${cand.item.id}" },
                            ) { idx, cand ->
                                TvMirrorMatchRow(
                                    candidate = cand,
                                    isPrimaryMatch = false,
                                    onClick = { onOpenMirrorTitle(cand.item.ott, cand.item.id) },
                                    modifier = if (idx == 0) Modifier.focusRequester(primaryActionFocus) else Modifier,
                                )
                            }
                        }
                        if (!amb.hasExactMatches) {
                            TvActionButton(
                                label = "Search Mirror",
                                icon = Icons.Rounded.Search,
                                onClick = { onOpenManualSearch(movie.title) },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (amb.failedOtts.isNotEmpty()) {
                            Text(
                                text = "Couldn't check ${amb.failedOtts.joinToString(", ") { it.displayName }}.",
                                style = MaterialTheme.typography.labelSmall,
                                color = TvColors.TextTertiary,
                            )
                        }
                    }

                    outcome is TvDiscoverySearchOutcome.Empty -> {
                        val empty = outcome as TvDiscoverySearchOutcome.Empty
                        val failedNote = if (empty.failedOtts.isNotEmpty()) {
                            " Couldn't check ${empty.failedOtts.joinToString(", ") { it.displayName }}."
                        } else {
                            ""
                        }
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(TvColors.Surface2)
                                .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(10.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Not found on Mirror",
                                style = MaterialTheme.typography.titleSmall,
                                color = TvColors.TextPrimary,
                            )
                            Text(
                                text = "No matching title for \"${movie.title}\" across Netflix, Prime Video, or Hotstar.$failedNote",
                                style = MaterialTheme.typography.bodySmall,
                                color = TvColors.TextSecondary,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            TvActionButton(
                                label = "Search Mirror",
                                icon = Icons.Rounded.Search,
                                primary = true,
                                onClick = { onOpenManualSearch(movie.title) },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(primaryActionFocus),
                            )
                            TvActionButton(
                                label = "Retry",
                                icon = Icons.Rounded.Refresh,
                                onClick = { retryNonce++ },
                            )
                        }
                    }

                    outcome is TvDiscoverySearchOutcome.Error -> {
                        val err = outcome as TvDiscoverySearchOutcome.Error
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(TvColors.Surface2)
                                .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(10.dp))
                                .padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (err.isOffline) "You're offline" else "Search unavailable",
                                style = MaterialTheme.typography.titleSmall,
                                color = TvColors.TextPrimary,
                            )
                            Text(
                                text = err.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = TvColors.TextSecondary,
                            )
                        }
                        TvActionButton(
                            label = "Retry",
                            icon = Icons.Rounded.Refresh,
                            primary = true,
                            onClick = { retryNonce++ },
                            modifier = Modifier
                                .fillMaxWidth()
                                .focusRequester(primaryActionFocus),
                        )
                    }
                }

                Spacer(Modifier.height(2.dp))
                TvActionButton(
                    label = "Close",
                    icon = Icons.Rounded.Close,
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(closeActionFocus),
                )
            }
        }
    }
}

@Composable
private fun TvMirrorMatchRow(
    candidate: TvDiscoveryMatchCandidate,
    isPrimaryMatch: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val item: SearchItem = candidate.item
    val desc = buildString {
        append(item.title.ifBlank { "Untitled" })
        append(", ")
        append(item.ott.displayName)
        if (isPrimaryMatch) append(", exact match")
    }

    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        backgroundColor = if (isPrimaryMatch) TvColors.Surface3 else TvColors.Surface2,
        focusedBackgroundColor = TvColors.ActionPrimaryBg,
        borderColor = if (isPrimaryMatch) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.02f,
        role = Role.Button,
        contentDescription = desc,
    ) { focused ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val thumbW = if (item.isPortrait) 40.dp else 64.dp
            val thumbH = if (item.isPortrait) 58.dp else 40.dp
            AsyncImage(
                model = remember(item.poster) {
                    ImageRequest.Builder(context)
                        .data(item.poster)
                        .size(128, 128)
                        .scale(Scale.FILL)
                        .build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .width(thumbW)
                    .height(thumbH)
                    .clip(RoundedCornerShape(6.dp))
                    .background(TvColors.Surface1),
            )
            Column(
                modifier = Modifier
                    .weight(1f)
                    .clearAndSetSemantics {},
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = item.title.ifBlank { "Untitled" },
                    style = MaterialTheme.typography.labelLarge,
                    color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = item.ott.displayName,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (focused) TvColors.ActionPrimaryFg.copy(alpha = 0.78f) else TvColors.TextSecondary,
                    )
                    if (isPrimaryMatch) {
                        Text(
                            text = "· Exact match",
                            style = MaterialTheme.typography.labelSmall,
                            color = if (focused) TvColors.ActionPrimaryFg else TvColors.Success,
                        )
                    }
                }
            }
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextTertiary,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}
