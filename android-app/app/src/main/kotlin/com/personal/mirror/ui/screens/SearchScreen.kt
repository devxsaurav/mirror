package com.personal.mirror.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.ui.components.MirrorImage
import com.personal.mirror.ui.components.PosterSource
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.posterClick
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.delay

private enum class SearchContent { IDLE, ERROR, FAILED, EMPTY, RESULTS }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    api: NetMirrorClient,
    recentSearches: List<String>,
    onRecordSearch: (String) -> Unit,
    onDeleteSearch: (String) -> Unit,
    onClearSearches: () -> Unit,
    onOpenTitle: (Ott, String) -> Unit,
    onBack: (() -> Unit)? = null,
    initialQuery: String = "",
    onQueryChanged: (String) -> Unit = {},
    contentPadding: PaddingValues,
) {
    var query by rememberSaveable { mutableStateOf(initialQuery) }
    var filterOtt by rememberSaveable { mutableStateOf<Ott?>(null) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var searchState by remember { mutableStateOf(SearchUiState()) }
    val listState = rememberLazyListState()
    val focusManager = LocalFocusManager.current
    val availablePlatforms = remember(api) { orderSearchPlatforms(api.searchPlatforms()) }
    val trimmedQuery = query.trim()

    val animationsEnabled = rememberAnimationsEnabled()

    fun updateQuery(next: String) {
        query = next
        onQueryChanged(next)
    }

    LaunchedEffect(trimmedQuery, retryNonce) {
        val nextState = beginSearch(searchState, trimmedQuery)
        searchState = nextState
        if (nextState.activeQuery.isEmpty()) {
            filterOtt = null
            return@LaunchedEffect
        }
        val requestId = nextState.activeRequestId
        val requestQuery = nextState.activeQuery
        delay(380L)
        val finalResult = api.unifiedSearch(requestQuery) { partial ->
            if (isCurrentSearchUpdate(searchState, requestId, requestQuery, partial)) {
                filterOtt = resolveFilterAfterSearchUpdate(filterOtt, partial)
                searchState = applySearchUpdate(
                    state = searchState,
                    requestId = requestId,
                    query = requestQuery,
                    snapshot = partial,
                    isFinal = false,
                )
            }
        }
        if (isCurrentSearchUpdate(searchState, requestId, requestQuery, finalResult)) {
            filterOtt = resolveFilterAfterSearchUpdate(filterOtt, finalResult)
        }
        val updatedState = applySearchUpdate(
            state = searchState,
            requestId = requestId,
            query = requestQuery,
            snapshot = finalResult,
            isFinal = true,
        )
        searchState = updatedState
        if (shouldRecordSearch(updatedState, requestId, requestQuery, finalResult)) {
            onRecordSearch(requestQuery)
        }
    }

    val result = searchState.result
    val searching = searchState.searching
    val error = searchState.error
    val providerRows = remember(availablePlatforms, result, searching, filterOtt) {
        buildSearchProviderRows(
            platforms = availablePlatforms,
            result = result,
            searching = searching,
            filterOtt = filterOtt,
        )
    }
    val onlyFailedRows = providerRows.isNotEmpty() && providerRows.all { it.status == SearchRowStatus.FAILED }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas)
            .statusBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .padding(top = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.Surface1)
                            .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "Back",
                            tint = MirrorColors.TextPrimary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
                Text("Search", style = MaterialTheme.typography.headlineMedium)
            }

            // The caret marks focus, so the field only lifts slightly instead of drawing a thick outline.
            val searchInteraction = remember { MutableInteractionSource() }
            val searchFocused by searchInteraction.collectIsFocusedAsState()
            val searchContainer by animateColorAsState(
                targetValue = if (searchFocused) MirrorColors.Surface2 else MirrorColors.Surface1,
                animationSpec = if (animationsEnabled) tween(150) else snap(),
                label = "searchContainer",
            )
            val searchBorder by animateColorAsState(
                targetValue = if (searchFocused) MirrorColors.Surface3 else MirrorColors.Hairline,
                animationSpec = if (animationsEnabled) tween(150) else snap(),
                label = "searchBorder",
            )
            val searchShape = RoundedCornerShape(12.dp)
            TextField(
                value = query,
                onValueChange = ::updateQuery,
                placeholder = {
                    Text(
                        "Movies, shows & anime across all catalogs",
                        style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextTertiary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MirrorColors.TextSecondary,
                    )
                },
                trailingIcon = {
                    when {
                        searching -> CircularProgressIndicator(
                            color = MirrorColors.Accent,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                        query.isNotEmpty() -> IconButton(onClick = { updateQuery("") }) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Clear search",
                                tint = MirrorColors.TextSecondary,
                            )
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = {
                        focusManager.clearFocus()
                        if (trimmedQuery.length >= MIN_SEARCH_QUERY_LENGTH) onRecordSearch(trimmedQuery)
                    },
                ),
                interactionSource = searchInteraction,
                shape = searchShape,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = searchContainer,
                    unfocusedContainerColor = searchContainer,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .border(0.75.dp, searchBorder, searchShape),
            )

            // Platform filter chips ordered Netflix -> Prime Video -> others.
            val counts = result?.countsByOtt.orEmpty()
            if (result != null && result.items.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChipItem(
                        label = "All",
                        count = result.items.size,
                        selected = filterOtt == null,
                        onClick = { filterOtt = null },
                    )
                    availablePlatforms.forEach { ott ->
                        val count = counts[ott] ?: 0
                        if (count > 0 || filterOtt == ott) {
                            FilterChipItem(
                                label = ott.displayName.substringBefore(" "),
                                count = count,
                                selected = filterOtt == ott,
                                onClick = { filterOtt = if (filterOtt == ott) null else ott },
                            )
                        }
                    }
                }
            }
        }

        val content = when {
            trimmedQuery.length < MIN_SEARCH_QUERY_LENGTH -> SearchContent.IDLE
            error != null -> SearchContent.ERROR
            onlyFailedRows -> SearchContent.FAILED
            !searching && result != null && providerRows.isEmpty() -> SearchContent.EMPTY
            else -> SearchContent.RESULTS
        }
        Crossfade(
            targetState = content,
            animationSpec = if (animationsEnabled) tween(180) else snap(),
            modifier = Modifier.fillMaxSize(),
            label = "searchContent",
        ) { content ->
            when (content) {
                SearchContent.IDLE -> {
                    if (recentSearches.isEmpty()) {
                        StateMessageBlock(
                            title = "One search for all four catalogs",
                            subtitle = "Type at least two letters to search Netflix, Prime Video, Hotstar, and Anime together.",
                        )
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text("Recent", style = MaterialTheme.typography.labelMedium)
                                TextButton(onClick = onClearSearches) {
                                    Text("Clear", color = MirrorColors.TextSecondary)
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                recentSearches.forEach { item ->
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MirrorColors.Surface1)
                                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                                            .clickable {
                                                updateQuery(item)
                                                focusManager.clearFocus()
                                            }
                                            .padding(start = 10.dp, end = 2.dp, top = 3.dp, bottom = 3.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.History,
                                            contentDescription = null,
                                            tint = MirrorColors.TextTertiary,
                                            modifier = Modifier.size(15.dp),
                                        )
                                        Text(
                                            text = item,
                                            style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextPrimary),
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(44.dp)
                                                .clip(CircleShape)
                                                .clickable { onDeleteSearch(item) },
                                            contentAlignment = Alignment.Center,
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.Close,
                                                contentDescription = "Remove $item",
                                                tint = MirrorColors.TextTertiary,
                                                modifier = Modifier.size(15.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                SearchContent.ERROR -> {
                    StateMessageBlock(
                        title = "Search failed",
                        subtitle = friendlyErrorMessage(error, "Couldn't search right now. Try again."),
                        actionLabel = "Try again",
                        onAction = { retryNonce++ },
                    )
                }

                SearchContent.FAILED -> {
                    val failedOtts = providerRows.map { it.ott }
                    StateMessageBlock(
                        title = "Search failed",
                        subtitle = formatFailedProvidersMessage(failedOtts),
                        actionLabel = "Retry",
                        onAction = { retryNonce++ },
                    )
                }

                SearchContent.EMPTY -> {
                    StateMessageBlock(
                        title = "No matches for \"${result?.query.orEmpty()}\"",
                        subtitle = if (filterOtt != null) {
                            "Try switching the filter back to All platforms."
                        } else {
                            "Try another spelling or a shorter keyword."
                        },
                        actionLabel = if (filterOtt != null) "Show All Platforms" else null,
                        onAction = if (filterOtt != null) ({ filterOtt = null }) else null,
                    )
                }

                SearchContent.RESULTS -> {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            top = 6.dp,
                            bottom = contentPadding.calculateBottomPadding() + 24.dp,
                        ),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(
                            items = providerRows,
                            key = { "provider_${it.ott.code}" },
                        ) { row ->
                            Box(modifier = if (animationsEnabled) Modifier.animateItem() else Modifier) {
                                SearchProviderRowSection(
                                    row = row,
                                    onOpenTitle = { item ->
                                        if (searchState.activeQuery.length >= MIN_SEARCH_QUERY_LENGTH &&
                                            searchState.activeQuery == trimmedQuery
                                        ) {
                                            onRecordSearch(searchState.activeQuery)
                                        }
                                        onOpenTitle(item.ott, item.id)
                                    },
                                    onRetry = { retryNonce++ },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChipItem(
    label: String,
    count: Int,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .defaultMinSize(minHeight = 40.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(
                animateColorAsState(
                    targetValue = if (selected) MirrorColors.Surface3 else MirrorColors.Surface1,
                    animationSpec = if (rememberAnimationsEnabled()) tween(150) else snap(),
                    label = "filterChip",
                ).value,
            )
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.Surface3 else MirrorColors.Hairline,
                shape = RoundedCornerShape(9.dp),
            )
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (count > 0) "$label · $count" else label,
            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun SearchProviderRowSection(
    row: SearchProviderRow,
    onOpenTitle: (SearchItem) -> Unit,
    onRetry: () -> Unit,
) {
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
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f, fill = false),
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(MirrorColors.ottDot(row.ott)),
                )
                Text(
                    text = row.ott.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            when (row.status) {
                SearchRowStatus.LOADED -> Text(
                    text = "${row.items.size}",
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextTertiary,
                    ),
                    maxLines = 1,
                )
                SearchRowStatus.LOADING -> Text(
                    text = "Searching…",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MirrorColors.TextTertiary,
                    ),
                    maxLines = 1,
                )
                SearchRowStatus.FAILED -> Text(
                    text = "Unavailable",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = MirrorColors.Danger,
                    ),
                    maxLines = 1,
                )
            }
        }

        Crossfade(
            targetState = row.status,
            animationSpec = if (rememberAnimationsEnabled()) tween(180) else snap(),
            label = "providerRow",
        ) { status ->
            when (status) {
                SearchRowStatus.LOADED -> {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
                    ) {
                        items(
                            items = row.items,
                            key = { "${it.ott.code}:${it.id}" },
                        ) { item ->
                            SearchProviderCard(
                                item = item,
                                usePortraitLayout = row.isPortrait,
                                onClick = { onOpenTitle(item) },
                            )
                        }
                    }
                }
                SearchRowStatus.LOADING -> {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(MirrorDimens.CardGap),
                    ) {
                        items(
                            count = row.skeletonCount,
                            key = { idx -> "skeleton_${row.ott.code}_$idx" },
                        ) {
                            SearchSkeletonCard(isPortrait = row.isPortrait)
                        }
                    }
                }
                SearchRowStatus.FAILED -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MirrorDimens.ScreenHorizontal)
                            .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                            .background(MirrorColors.Surface1)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius))
                            .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Couldn't load ${row.ott.displayName}.",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = MirrorColors.TextSecondary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onRetry,
                            modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                        ) {
                            Text(
                                text = "Retry",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    color = MirrorColors.Accent,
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
private fun SearchSkeletonCard(isPortrait: Boolean) {
    val cardWidth = if (isPortrait) MirrorDimens.PortraitPosterWidth else MirrorDimens.LandscapePosterWidth
    val cardHeight = if (isPortrait) MirrorDimens.PortraitPosterHeight else MirrorDimens.LandscapePosterHeight
    Column(modifier = Modifier.width(cardWidth)) {
        ShimmerBox(
            modifier = Modifier
                .fillMaxWidth()
                .height(cardHeight),
            cornerRadius = MirrorDimens.PosterRadius,
        )
        Spacer(Modifier.height(6.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(16.dp),
            contentAlignment = Alignment.CenterStart,
        ) {
            ShimmerBox(
                modifier = Modifier
                    .fillMaxWidth(0.72f)
                    .height(12.dp),
                cornerRadius = 4.dp,
            )
        }
    }
}

@Composable
private fun SearchProviderCard(
    item: SearchItem,
    usePortraitLayout: Boolean,
    onClick: () -> Unit,
) {
    val source = remember(item.poster) { PosterSource() }
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    val cardWidth = if (usePortraitLayout) MirrorDimens.PortraitPosterWidth else MirrorDimens.LandscapePosterWidth
    val cardHeight = if (usePortraitLayout) MirrorDimens.PortraitPosterHeight else MirrorDimens.LandscapePosterHeight
    Column(
        modifier = Modifier
            .width(cardWidth)
            .clip(shape)
            .posterClick(source, onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(cardHeight)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            if (!usePortraitLayout && item.isPortrait) {
                AsyncImage(
                    model = item.poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .fillMaxSize()
                        .alpha(0.22f),
                )
                AsyncImage(
                    model = item.poster,
                    contentDescription = item.title,
                    contentScale = ContentScale.Fit,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(vertical = 2.dp),
                )
            } else {
                MirrorImage(
                    source = source,
                    model = item.poster,
                    contentDescription = item.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = item.title,
            style = MaterialTheme.typography.bodySmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
