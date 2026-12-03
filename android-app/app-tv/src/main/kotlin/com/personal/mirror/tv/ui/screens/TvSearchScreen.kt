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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.UnifiedSearchResult
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.delay

@Composable
fun TvSearchScreen(
    api: NetMirrorClient,
    recentSearches: List<String>,
    onRecordSearch: (String) -> Unit,
    onClearSearches: () -> Unit,
    onOpenTitle: (Ott, String) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    var filterOtt by remember { mutableStateOf<Ott?>(null) }
    var result by remember { mutableStateOf<UnifiedSearchResult?>(null) }
    var searching by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query) {
        val clean = query.trim()
        if (clean.length < 2) {
            result = null
            error = null
            searching = false
            return@LaunchedEffect
        }
        delay(350L)
        searching = true
        error = null
        runCatching { api.unifiedSearch(clean) }
            .onSuccess { res ->
                result = res
                if (res.items.isNotEmpty()) {
                    onRecordSearch(clean)
                }
            }
            .onFailure { error = it.message ?: "Search failed" }
        searching = false
    }

    val filteredItems = remember(result, filterOtt) {
        val items = result?.items.orEmpty()
        if (filterOtt == null) items else items.filter { it.ott == filterOtt }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(
                start = TvDimens.OverscanHorizontal,
                end = TvDimens.OverscanHorizontal,
                top = TvDimens.OverscanVertical,
            ),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text(text = "Search", style = MaterialTheme.typography.headlineMedium)

        // Search input row
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(50.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(TvColors.Surface1)
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null,
                    tint = TvColors.TextSecondary,
                    modifier = Modifier.size(22.dp),
                )
                Box(modifier = Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(
                            text = "Search movies & shows across Netflix, Prime, Hotstar… (or cast from phone)",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TvColors.TextTertiary,
                        )
                    }
                    BasicTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        textStyle = MaterialTheme.typography.titleMedium.copy(color = TvColors.TextPrimary),
                        cursorBrush = SolidColor(TvColors.Accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = {
                            if (query.trim().length >= 2) onRecordSearch(query.trim())
                        }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (searching) {
                    CircularProgressIndicator(
                        color = TvColors.Accent,
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                    )
                }
            }

            if (query.isNotEmpty()) {
                TvFocusableSurface(
                    onClick = { query = "" },
                    modifier = Modifier.size(50.dp),
                    shape = RoundedCornerShape(12.dp),
                    scaleOnFocus = 1.03f,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Clear search",
                        tint = TvColors.TextPrimary,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        // OTT filter chips when results exist
        if (result != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvFilterChip(
                    label = "All (${result!!.items.size})",
                    selected = filterOtt == null,
                    onClick = { filterOtt = null },
                )
                Ott.entries.forEach { ott ->
                    val count = result!!.countsByOtt[ott] ?: 0
                    if (count > 0) {
                        TvFilterChip(
                            label = "${ott.displayName} ($count)",
                            selected = filterOtt == ott,
                            dotColor = TvColors.ottDot(ott),
                            onClick = { filterOtt = if (filterOtt == ott) null else ott },
                        )
                    }
                }
            }
        } else if (recentSearches.isNotEmpty()) {
            // Recent searches strip
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(text = "Recent Searches", style = MaterialTheme.typography.titleMedium)
                    TvFilterChip(
                        label = "Clear History",
                        selected = false,
                        onClick = onClearSearches,
                    )
                }
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(recentSearches, key = { it }) { recent ->
                        TvFocusableSurface(
                            onClick = { query = recent },
                            modifier = Modifier.height(40.dp),
                            shape = RoundedCornerShape(20.dp),
                            scaleOnFocus = 1.02f,
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.History,
                                    contentDescription = null,
                                    tint = TvColors.TextSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(text = recent, style = MaterialTheme.typography.labelMedium, color = TvColors.TextPrimary)
                            }
                        }
                    }
                }
            }
        }

        when {
            error != null -> TvStateMessage(title = "Search error", subtitle = error.orEmpty())
            result != null && filteredItems.isEmpty() -> TvStateMessage(
                title = "No results found",
                subtitle = "Try a different keyword or switch platform filter.",
            )
            filteredItems.isNotEmpty() -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 148.dp),
                    contentPadding = PaddingValues(bottom = 32.dp),
                    horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.weight(1f),
                ) {
                    items(
                        items = filteredItems,
                        key = { "${it.ott.code}_${it.id}" },
                    ) { item ->
                        TvPosterCard(
                            imageUrl = item.poster,
                            title = item.title,
                            width = 144.dp,
                            height = 204.dp,
                            ott = item.ott,
                            onClick = { onOpenTitle(item.ott, item.id) },
                        )
                    }
                }
            }
            else -> {
                Spacer(Modifier.height(24.dp))
                TvStateMessage(
                    title = "Search across Netflix, Prime & Hotstar",
                    subtitle = "Tip: You can also search on your phone in Mirror Mobile and tap \"Play on TV\" for faster typing.",
                )
            }
        }
    }
}
