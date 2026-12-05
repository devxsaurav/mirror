package com.personal.mirror.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.ui.components.OttDotBadge
import com.personal.mirror.ui.components.ShimmerBox
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.delay

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    api: NetMirrorClient,
    recentSearches: List<String>,
    onRecordSearch: (String) -> Unit,
    onDeleteSearch: (String) -> Unit,
    onClearSearches: () -> Unit,
    onOpenTitle: (Ott, String) -> Unit,
    onOpenSettings: () -> Unit = {},
    hasUpdateBadge: Boolean = false,
    isTvConnected: Boolean = false,
    onOpenCast: () -> Unit = {},
    contentPadding: PaddingValues,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var filterOtt by rememberSaveable { mutableStateOf<Ott?>(null) }
    var retryNonce by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<UnifiedSearchResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val focusManager = LocalFocusManager.current

    LaunchedEffect(query, retryNonce) {
        val trimmed = query.trim()
        if (trimmed.length < 2) {
            result = null
            error = null
            searching = false
            filterOtt = null
            return@LaunchedEffect
        }
        searching = true
        error = null
        delay(380)
        runCatching { api.unifiedSearch(trimmed) }
            .onSuccess { res ->
                result = res
                if (filterOtt != null && (res.countsByOtt[filterOtt] ?: 0) == 0) {
                    filterOtt = null
                }
                if (res.items.isNotEmpty()) onRecordSearch(trimmed)
            }
            .onFailure {
                error = it.message ?: "Search failed"
            }
        searching = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas)
            .statusBarsPadding(),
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
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Search", style = MaterialTheme.typography.headlineMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    IconButton(
                        onClick = onOpenCast,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(if (isTvConnected) MirrorColors.AccentMuted else MirrorColors.Surface1)
                            .border(
                                0.75.dp,
                                if (isTvConnected) MirrorColors.Accent else MirrorColors.Hairline,
                                CircleShape,
                            ),
                    ) {
                        Icon(
                            imageVector = if (isTvConnected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                            contentDescription = if (isTvConnected) "Mirror TV connected" else "Connect to Mirror TV",
                            tint = if (isTvConnected) MirrorColors.Accent else MirrorColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Box {
                        IconButton(
                            onClick = onOpenSettings,
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MirrorColors.Surface1)
                                .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Settings,
                                contentDescription = if (hasUpdateBadge) "Settings — update available" else "Settings",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        if (hasUpdateBadge) {
                            Box(
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(2.dp)
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.Accent),
                            )
                        }
                    }
                }
            }

            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        "Movies & shows across Netflix, Prime, Hotstar",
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
                        query.isNotEmpty() -> IconButton(onClick = { query = "" }) {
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
                        if (query.trim().length >= 2) onRecordSearch(query.trim())
                    },
                ),
                shape = RoundedCornerShape(12.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = MirrorColors.Surface1,
                    unfocusedContainerColor = MirrorColors.Surface1,
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            // Platform filter chips (shown once query has results)
            val counts = result?.countsByOtt.orEmpty()
            if (result != null && result!!.items.isNotEmpty()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    FilterChipItem(
                        label = "All",
                        count = result!!.items.size,
                        dotColor = null,
                        selected = filterOtt == null,
                        onClick = { filterOtt = null },
                    )
                    Ott.entries.forEach { ott ->
                        val count = counts[ott] ?: 0
                        if (count > 0) {
                            FilterChipItem(
                                label = ott.displayName.substringBefore(" "),
                                count = count,
                                dotColor = MirrorColors.ottDot(ott),
                                selected = filterOtt == ott,
                                onClick = { filterOtt = if (filterOtt == ott) null else ott },
                            )
                        }
                    }
                }
            }
        }

        val filteredItems = remember(result, filterOtt) {
            val all = result?.items.orEmpty()
            if (filterOtt == null) all else all.filter { it.ott == filterOtt }
        }

        when {
            query.trim().length < 2 -> {
                if (recentSearches.isEmpty()) {
                    StateMessageBlock(
                        title = "One search for all three catalogs",
                        subtitle = "Type at least two letters to search Netflix, Prime Video, and Hotstar together.",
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
                            Text("RECENT", style = MaterialTheme.typography.labelSmall)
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
                                            query = item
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

            error != null -> {
                StateMessageBlock(
                    title = "Search failed",
                    subtitle = error ?: "Check your connection and try again.",
                    actionLabel = "Retry",
                    onAction = { retryNonce++ },
                )
            }

            searching && filteredItems.isEmpty() -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(
                        start = MirrorDimens.ScreenHorizontal,
                        end = MirrorDimens.ScreenHorizontal,
                        top = 6.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    userScrollEnabled = false,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(6) {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 10f),
                            )
                            ShimmerBox(
                                modifier = Modifier
                                    .fillMaxWidth(0.72f)
                                    .height(13.dp),
                                cornerRadius = 4.dp,
                            )
                        }
                    }
                }
            }

            !searching && result != null && filteredItems.isEmpty() -> {
                StateMessageBlock(
                    title = "No matches for \"${result!!.query}\"",
                    subtitle = if (filterOtt != null) {
                        "Try switching the filter back to All platforms."
                    } else {
                        "Try another spelling or a shorter keyword."
                    },
                    actionLabel = if (filterOtt != null) "Show All Platforms" else null,
                    onAction = if (filterOtt != null) ({ filterOtt = null }) else null,
                )
            }

            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(
                        start = MirrorDimens.ScreenHorizontal,
                        end = MirrorDimens.ScreenHorizontal,
                        top = 6.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        items = filteredItems,
                        key = { "${it.ott.code}:${it.id}" },
                    ) { item ->
                        SearchResultCard(
                            item = item,
                            onClick = { onOpenTitle(item.ott, item.id) },
                        )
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
    dotColor: Color?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(if (selected) MirrorColors.Surface3 else MirrorColors.Surface1)
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                shape = RoundedCornerShape(9.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(dotColor),
            )
        }
        Text(
            text = "$label · $count",
            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun SearchResultCard(
    item: SearchItem,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            AsyncImage(
                model = item.poster,
                contentDescription = item.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            OttDotBadge(
                ott = item.ott,
                compact = true,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
            )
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
