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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.ui.components.TvContinueWatchingCard
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvPosterCard
import com.personal.mirror.tv.ui.components.TvStateMessage
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle

enum class LibraryTab { WATCHLIST, HISTORY }

internal fun lastWatchedLabel(updatedAt: Long): String =
    "Last watched " + java.text.DateFormat
        .getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
        .format(java.util.Date(updatedAt))

@Composable
fun TvLibraryScreen(
    bookmarks: List<BookmarkEntry>,
    history: List<WatchHistoryEntry>,
    tab: LibraryTab = LibraryTab.WATCHLIST,
    onTabChange: (LibraryTab) -> Unit = {},
    filterOtt: Ott? = null,
    onFilterOttChange: (Ott?) -> Unit = {},
    entryFocusRequester: FocusRequester,
    onOpenTitle: (Ott, String) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onOpenHistoryActions: (WatchHistoryEntry) -> Unit = {},
    profileName: String,
    onClearHistory: () -> Unit,
    onBrowseHome: () -> Unit = {},
) {
    var confirmClearHistory by remember { mutableStateOf(false) }

    val availableOtts = remember(tab, bookmarks, history) {
        val set = when (tab) {
            LibraryTab.WATCHLIST -> bookmarks.map { it.ott }.toSet()
            LibraryTab.HISTORY -> history.map { it.ott }.toSet()
        }
        Ott.entries.filter { it in set }
    }
    val effectiveOtt = filterOtt?.takeIf { it in availableOtts }

    val visibleBookmarks = remember(bookmarks, effectiveOtt) {
        if (effectiveOtt == null) bookmarks else bookmarks.filter { it.ott == effectiveOtt }
    }
    val visibleHistory = remember(history, effectiveOtt) {
        if (effectiveOtt == null) history else history.filter { it.ott == effectiveOtt }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(top = TvDimens.OverscanVertical),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvDimens.OverscanHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                Text(
                    text = "Library",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )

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
                        val tabMod = Modifier
                            .height(36.dp)
                            .then(
                                if (selected) {
                                    Modifier.focusRequester(entryFocusRequester)
                                } else {
                                    Modifier
                                },
                            )
                        TvFocusableSurface(
                            onClick = { onTabChange(itemTab) },
                            modifier = tabMod,
                            shape = RoundedCornerShape(8.dp),
                            backgroundColor = if (selected) TvColors.Surface3 else Color.Transparent,
                            focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
                            borderColor = Color.Transparent,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.02f,
                            role = Role.Tab,
                            selected = selected,
                        ) { focused ->
                            val contentColor = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary
                            Row(
                                modifier = Modifier
                                    .fillMaxHeight()
                                    .padding(horizontal = 15.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (selected) {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = contentColor,
                                        modifier = Modifier.size(14.dp),
                                    )
                                }
                                Text(
                                    text = label,
                                    style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle).copy(
                                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = contentColor,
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

        if (availableOtts.size > 1) {
            Row(
                modifier = Modifier.padding(horizontal = TvDimens.OverscanHorizontal),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                TvFilterChip(
                    label = "All",
                    selected = effectiveOtt == null,
                    onClick = { onFilterOttChange(null) },
                )
                availableOtts.forEach { ott ->
                    TvFilterChip(
                        label = ott.displayName,
                        selected = effectiveOtt == ott,
                        onClick = { onFilterOttChange(if (effectiveOtt == ott) null else ott) },
                    )
                }
            }
        }

        when (tab) {
            LibraryTab.WATCHLIST -> {
                if (visibleBookmarks.isEmpty()) {
                    TvStateMessage(
                        title = "Watchlist is empty",
                        subtitle = "Save movies and shows from any catalog to find them here.",
                        actionLabel = "Browse Home",
                        onAction = onBrowseHome,
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 148.dp),
                        contentPadding = PaddingValues(
                            start = TvDimens.OverscanHorizontal,
                            end = TvDimens.OverscanHorizontal,
                            top = 8.dp,
                            bottom = 36.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(
                            items = visibleBookmarks,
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
                if (visibleHistory.isEmpty()) {
                    TvStateMessage(
                        title = "No watch history yet",
                        subtitle = "Movies and episodes played on TV or cast from your phone appear here.",
                    )
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(minSize = 236.dp),
                        contentPadding = PaddingValues(
                            start = TvDimens.OverscanHorizontal,
                            end = TvDimens.OverscanHorizontal,
                            top = 8.dp,
                            bottom = 36.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(TvDimens.CardGap),
                        verticalArrangement = Arrangement.spacedBy(20.dp),
                        modifier = Modifier.weight(1f),
                    ) {
                        items(
                            items = visibleHistory,
                            key = { "hist_${it.ott.code}_${it.titleId}" },
                        ) { entry ->
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TvContinueWatchingCard(
                                    entry = entry,
                                    onClick = { onResumeHistory(entry) },
                                    onLongClick = { onOpenHistoryActions(entry) },
                                )
                                Text(
                                    text = lastWatchedLabel(entry.updatedAt),
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    TvConfirmDialog(
        visible = confirmClearHistory,
        title = "Clear $profileName’s history?",
        message = "This removes Continue Watching, resume positions and watched markers for " +
            "$profileName only. Watchlists and other profiles stay as they are.",
        confirmLabel = "Clear History",
        onConfirm = {
            onClearHistory()
        },
        onAfterConfirm = {
            // Clear History button unmounts once history is empty — restore focus to active tab cleanly
            runCatching { entryFocusRequester.requestFocus() }
        },
        onDismiss = { confirmClearHistory = false },
    )
}
