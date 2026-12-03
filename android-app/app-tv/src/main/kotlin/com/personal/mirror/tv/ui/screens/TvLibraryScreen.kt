package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.ui.components.TvContinueWatchingCard
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle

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
    var confirmClearHistory by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(
                start = TvDimens.OverscanHorizontal,
                end = TvDimens.OverscanHorizontal,
                top = TvDimens.OverscanVertical,
            ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(text = "Library", style = MaterialTheme.typography.headlineMedium)

                // Unified segmented switcher matching Home's OTT bar
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(11.dp))
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(11.dp))
                        .padding(4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    listOf(
                        LibraryTab.WATCHLIST to "Watchlist (${bookmarks.size})",
                        LibraryTab.HISTORY to "History (${history.size})",
                    ).forEach { (itemTab, label) ->
                        val selected = tab == itemTab
                        TvFocusableSurface(
                            onClick = { tab = itemTab },
                            modifier = Modifier.height(34.dp),
                            shape = RoundedCornerShape(8.dp),
                            backgroundColor = if (selected) Color(0x26FFFFFF) else Color.Transparent,
                            focusedBackgroundColor = TvColors.ActionPrimaryBg,
                            borderColor = Color.Transparent,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.0f,
                        ) { focused ->
                            Box(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 16.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle).copy(
                                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = when {
                                        focused -> TvColors.ActionPrimaryFg
                                        selected -> TvColors.TextPrimary
                                        else -> TvColors.TextSecondary
                                    },
                                )
                            }
                        }
                    }
                }
            }

            if (tab == LibraryTab.HISTORY && history.isNotEmpty()) {
                TvActionButton(
                    label = "Clear History",
                    danger = true,
                    onClick = { confirmClearHistory = true },
                )
            }
        }

        when (tab) {
            LibraryTab.WATCHLIST -> {
                if (bookmarks.isEmpty()) {
                    TvStateMessage(
                        title = "Watchlist is empty",
                        subtitle = "Save movies and shows from any catalog to find them here.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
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
                        subtitle = "Movies and episodes played on TV or cast from your phone appear here.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 236.dp),
                        contentPadding = PaddingValues(bottom = 36.dp),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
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

    if (confirmClearHistory) {
        TvConfirmDialog(
            title = "Clear Watch History?",
            message = "This removes all Continue Watching progress and episode history on this TV.",
            confirmLabel = "Clear History",
            onConfirm = onClearHistory,
            onDismiss = { confirmClearHistory = false },
        )
    }
}
