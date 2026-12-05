package com.personal.mirror.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BookmarkRemove
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.OttDotBadge
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle

@Composable
fun LibraryScreen(
    bookmarks: List<BookmarkEntry>,
    history: List<WatchHistoryEntry>,
    onOpenTitle: (Ott, String) -> Unit,
    onRemoveBookmark: (BookmarkEntry) -> Unit,
    onResumeHistory: (WatchHistoryEntry) -> Unit,
    onRemoveHistory: (WatchHistoryEntry) -> Unit,
    onClearHistory: () -> Unit,
    onOpenSettings: () -> Unit = {},
    hasUpdateBadge: Boolean = false,
    isTvConnected: Boolean = false,
    onOpenCast: () -> Unit = {},
    onBrowseHome: () -> Unit = {},
    contentPadding: PaddingValues,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Bookmarks, 1 = History
    var confirmClearHistory by remember { mutableStateOf(false) }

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
                .padding(top = 12.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Library", style = MaterialTheme.typography.headlineMedium)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (selectedTab == 1 && history.isNotEmpty()) {
                        TextButton(onClick = { confirmClearHistory = true }) {
                            Text("Clear All", color = MirrorColors.TextSecondary)
                        }
                    }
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

            // Segmented control: Bookmarks / History
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(MirrorColors.Surface1)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(11.dp))
                    .padding(3.dp),
            ) {
                SegmentButton(
                    label = "Bookmarks (${bookmarks.size})",
                    selected = selectedTab == 0,
                    onClick = { selectedTab = 0 },
                    modifier = Modifier.weight(1f),
                )
                SegmentButton(
                    label = "History (${history.size})",
                    selected = selectedTab == 1,
                    onClick = { selectedTab = 1 },
                    modifier = Modifier.weight(1f),
                )
            }
        }

        if (selectedTab == 0) {
            if (bookmarks.isEmpty()) {
                StateMessageBlock(
                    title = "No bookmarks yet",
                    subtitle = "Save movies and series from Home, Search, or any title page to build your list.",
                    actionLabel = "Browse Home",
                    onAction = onBrowseHome,
                )
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(2),
                    contentPadding = PaddingValues(
                        start = MirrorDimens.ScreenHorizontal,
                        end = MirrorDimens.ScreenHorizontal,
                        top = 4.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        items = bookmarks,
                        key = { "${it.ott.code}:${it.titleId}" },
                    ) { item ->
                        BookmarkCard(
                            entry = item,
                            onClick = { onOpenTitle(item.ott, item.titleId) },
                            onRemove = { onRemoveBookmark(item) },
                        )
                    }
                }
            }
        } else {
            if (history.isEmpty()) {
                StateMessageBlock(
                    title = "Nothing watched yet",
                    subtitle = "Everything you play is tracked here with exact resume timestamps.",
                    actionLabel = "Browse Home",
                    onAction = onBrowseHome,
                )
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = MirrorDimens.ScreenHorizontal,
                        end = MirrorDimens.ScreenHorizontal,
                        top = 4.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.fillMaxSize(),
                ) {
                    items(
                        items = history,
                        key = { "${it.ott.code}:${it.titleId}" },
                    ) { entry ->
                        HistoryRowCard(
                            entry = entry,
                            onResume = { onResumeHistory(entry) },
                            onOpenDetail = { onOpenTitle(entry.ott, entry.titleId) },
                            onRemove = { onRemoveHistory(entry) },
                        )
                    }
                }
            }
        }
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            containerColor = MirrorColors.Surface1,
            title = { Text("Clear watch history?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "This removes all watched titles and saved resume timestamps from Library and Continue Watching.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmClearHistory = false
                        onClearHistory()
                    },
                ) {
                    Text("Clear All", color = MirrorColors.Danger)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("Cancel", color = MirrorColors.TextSecondary)
                }
            },
        )
    }
}

@Composable
private fun SegmentButton(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
        )
    }
}

@Composable
private fun BookmarkCard(
    entry: BookmarkEntry,
    onClick: () -> Unit,
    onRemove: () -> Unit,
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
                model = entry.poster.ifEmpty { entry.backdrop },
                contentDescription = entry.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            OttDotBadge(
                ott = entry.ott,
                compact = true,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(6.dp),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onRemove),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xB80B0B0D)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.BookmarkRemove,
                        contentDescription = "Remove bookmark",
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodySmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val meta = listOfNotNull(
            entry.year.takeIf { it.isNotEmpty() },
            if (entry.isSeries) "Series" else "Movie",
        ).joinToString(" · ")
        if (meta.isNotEmpty()) {
            Text(text = meta, style = MaterialTheme.typography.labelSmall)
        }
    }
}

@Composable
private fun HistoryRowCard(
    entry: WatchHistoryEntry,
    onResume: () -> Unit,
    onOpenDetail: () -> Unit,
    onRemove: () -> Unit,
) {
    val progress = TrackLogic.progressFraction(entry.positionMs, entry.durationMs)
    val completed = TrackLogic.isCompleted(entry.positionMs, entry.durationMs)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
            .clickable(onClick = onOpenDetail)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(124.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(6.dp))
                .background(MirrorColors.Surface2)
                .clickable(onClick = onResume),
        ) {
            AsyncImage(
                model = entry.backdrop.ifEmpty { entry.poster },
                contentDescription = "Resume ${entry.title}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(Color(0xBB0B0B0D)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MirrorColors.TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp)
                    .background(Color(0x44FFFFFF)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress.coerceAtLeast(0.03f))
                        .height(3.dp)
                        .background(if (completed) MirrorColors.TextSecondary else MirrorColors.Accent),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OttDotBadge(ott = entry.ott, compact = true)
                if (completed) {
                    val statusLabel = if (entry.isSeries && entry.nextEpisodeNum > 0) {
                        val sTag = if (entry.nextSeasonNum > 0) "S${entry.nextSeasonNum} · " else ""
                        "Up next · ${sTag}E${entry.nextEpisodeNum}"
                    } else {
                        "Watched"
                    }
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.Accent),
                    )
                }
            }
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.isSeries && entry.lastEpisodeNum > 0) {
                val epLine = buildString {
                    if (entry.lastSeasonNum > 0) append("S${entry.lastSeasonNum} · ")
                    append("E${entry.lastEpisodeNum}")
                    if (entry.lastEpisodeTitle.isNotEmpty()) append(" — ${entry.lastEpisodeTitle}")
                }
                Text(
                    text = epLine,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            val timeLine = if (entry.durationMs > 0) {
                "${TrackLogic.formatTimeMs(entry.positionMs)} / ${TrackLogic.formatTimeMs(entry.durationMs)}"
            } else {
                TrackLogic.formatTimeMs(entry.positionMs)
            }
            Text(
                text = timeLine,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextTertiary,
                ),
            )
        }

        IconButton(onClick = onRemove) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove from history",
                tint = MirrorColors.TextTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}
