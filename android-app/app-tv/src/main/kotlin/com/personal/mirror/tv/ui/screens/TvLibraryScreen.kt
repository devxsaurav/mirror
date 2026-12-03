package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.tv.ui.components.TvContinueWatchingCard
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens

private enum class LibraryTab { WATCHLIST, HISTORY }

@Composable
fun TvLibraryScreen(
    bookmarks: List<BookmarkEntry>,
    history: List<WatchHistoryEntry>,
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onClearHistory: () -> Unit,
) {
    var tab by remember { mutableStateOf(LibraryTab.WATCHLIST) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(
                start = TvDimens.OverscanHorizontal,
                end = TvDimens.OverscanHorizontal,
                top = TvDimens.OverscanVertical,
            ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = "Library", style = MaterialTheme.typography.headlineMedium)
                TvFilterChip(
                    label = "Watchlist (${bookmarks.size})",
                    selected = tab == LibraryTab.WATCHLIST,
                    onClick = { tab = LibraryTab.WATCHLIST },
                )
                TvFilterChip(
                    label = "History (${history.size})",
                    selected = tab == LibraryTab.HISTORY,
                    onClick = { tab = LibraryTab.HISTORY },
                )
            }

            if (tab == LibraryTab.HISTORY && history.isNotEmpty()) {
                TvFilterChip(
                    label = "Clear History",
                    selected = false,
                    onClick = onClearHistory,
                )
            }
        }

        when (tab) {
            LibraryTab.WATCHLIST -> {
                if (bookmarks.isEmpty()) {
                    TvStateMessage(
                        title = "Your Watchlist is empty",
                        subtitle = "Bookmark movies and shows from any catalog to find them quickly here.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(
                            items = bookmarks,
                            key = { "bm_${it.ott.code}_${it.titleId}" },
                        ) { item ->
                            TvPosterCard(
                                imageUrl = item.poster.ifBlank { item.backdrop },
                                title = item.title,
                                width = 144.dp,
                                height = 204.dp,
                                ott = item.ott,
                                onClick = { onOpenTitle(item.ott, item.titleId) },
                            )
                        }
                    }
                }
            }

            LibraryTab.HISTORY -> {
                if (history.isEmpty()) {
                    TvStateMessage(
                        title = "No watch history yet",
                        subtitle = "Movies and episodes you play on TV or cast from your phone appear here.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 236.dp),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(18.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(
                            items = history,
                            key = { "hist_${it.ott.code}_${it.titleId}" },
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
    }
}
