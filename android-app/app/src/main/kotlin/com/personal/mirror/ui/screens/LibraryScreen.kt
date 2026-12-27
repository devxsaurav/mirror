package com.personal.mirror.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.EpisodeProgressEntry
import com.personal.mirror.ui.profiles.LocalProfileUi
import com.personal.mirror.ui.profiles.ProfileChip
import android.text.format.DateUtils
import androidx.compose.animation.animateContentSize
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.runtime.produceState
import com.personal.mirror.data.mal.MalImportedEntry
import com.personal.mirror.data.mal.MalWatchStatus
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.MirrorImage
import com.personal.mirror.ui.components.PosterSource
import com.personal.mirror.ui.components.ScaleProgressBar
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.posterClick
import com.personal.mirror.ui.components.remainingTimeLabel
import com.personal.mirror.ui.components.rememberAnimationsEnabled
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
    episodeProgress: suspend (WatchHistoryEntry) -> Map<String, EpisodeProgressEntry> = { emptyMap() },
    onOpenSearch: () -> Unit = {},
    onBrowseHome: () -> Unit = {},
    contentPadding: PaddingValues,
    malImported: List<MalImportedEntry> = emptyList(),
    onOpenMalImport: () -> Unit = {},
    onRemoveMalImported: (MalImportedEntry) -> Unit = {},
    onClearMalImported: () -> Unit = {},
    selectedTabOverride: Int? = null,
    onConsumeTabOverride: () -> Unit = {},
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) } // 0 = Bookmarks, 1 = History, 2 = MAL Imported
    var malStatusFilter by rememberSaveable { mutableIntStateOf(0) } // 0 = All, 1 = Watching, 2 = Completed
    var confirmClearHistory by remember { mutableStateOf(false) }
    var confirmClearMalImported by remember { mutableStateOf(false) }
    var confirmRemoveHistory by remember { mutableStateOf<WatchHistoryEntry?>(null) }
    val profileName = LocalProfileUi.current?.active?.name ?: "this profile"

    LaunchedEffect(selectedTabOverride, malImported.isNotEmpty()) {
        if (selectedTabOverride != null) {
            selectedTab = if (selectedTabOverride == 2 && malImported.isEmpty()) 0 else selectedTabOverride.coerceIn(0, 2)
            onConsumeTabOverride()
        } else if (selectedTab == 2 && malImported.isEmpty()) {
            selectedTab = 0
        }
    }

    val animationsEnabled = rememberAnimationsEnabled()

    val showClearAction = (selectedTab == 1 && history.isNotEmpty()) ||
        (selectedTab == 2 && malImported.isNotEmpty())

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
                    ProfileChip()
                    if (selectedTab == 1 && history.isNotEmpty()) {
                        TextButton(onClick = { confirmClearHistory = true }) {
                            Text("Clear All", color = MirrorColors.TextSecondary)
                        }
                    } else if (selectedTab == 2 && malImported.isNotEmpty()) {
                        TextButton(onClick = { confirmClearMalImported = true }) {
                            Text("Clear All", color = MirrorColors.TextSecondary)
                        }
                    }
                    if (showClearAction) {
                        IconButton(
                            onClick = onOpenMalImport,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MirrorColors.Surface1)
                                .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = "Import MyAnimeList export",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    } else {
                        Row(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(MirrorColors.Surface1)
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(22.dp))
                                .clickable(role = Role.Button, onClick = onOpenMalImport)
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = null,
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(17.dp),
                            )
                            Text(
                                text = "Import MAL",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = MirrorColors.TextPrimary,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                                maxLines = 1,
                                softWrap = false,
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
                            contentDescription = "Search catalog",
                            tint = MirrorColors.TextPrimary,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }

            // Segmented control: Bookmarks / History (/ MAL when imported entries exist)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(MirrorColors.Surface1)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(11.dp))
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                SegmentButton(
                    label = "Watchlist (${bookmarks.size})",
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
                if (malImported.isNotEmpty()) {
                    SegmentButton(
                        label = "MAL (${malImported.size})",
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        Crossfade(
            targetState = selectedTab,
            animationSpec = if (animationsEnabled) tween(180) else snap(),
            modifier = Modifier.fillMaxSize(),
            label = "libraryTab",
        ) { tab ->
            if (tab == 0) {
                if (bookmarks.isEmpty()) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        StateMessageBlock(
                            title = "Your watchlist is empty",
                            subtitle = "Save movies and series from Home, Search, or any title page, or import your MyAnimeList export.",
                            actionLabel = "Browse Home",
                            actionIcon = Icons.Rounded.Home,
                            onAction = onBrowseHome,
                        )
                        OutlinedButton(
                            onClick = onOpenMalImport,
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = MirrorColors.Surface1,
                                contentColor = MirrorColors.TextPrimary,
                            ),
                            modifier = Modifier.height(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.UploadFile,
                                contentDescription = null,
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "Import from MyAnimeList",
                                style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                            )
                        }
                    }
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(160.dp),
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
                            Box(
                                modifier = if (animationsEnabled) Modifier.animateItem() else Modifier,
                                propagateMinConstraints = true,
                            ) {
                                BookmarkCard(
                                    entry = item,
                                    onClick = { onOpenTitle(item.ott, item.titleId) },
                                    onRemove = { onRemoveBookmark(item) },
                                )
                            }
                        }
                    }
                }
            } else if (tab == 1) {
                if (history.isEmpty()) {
                    StateMessageBlock(
                        title = "Nothing watched yet",
                        subtitle = "Everything you play is tracked here with exact resume timestamps.",
                        actionLabel = "Browse Home",
                        actionIcon = Icons.Rounded.Home,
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
                            Box(
                                modifier = if (animationsEnabled) Modifier.animateItem() else Modifier,
                                propagateMinConstraints = true,
                            ) {
                                HistoryRowCard(
                                    entry = entry,
                                    onResume = { onResumeHistory(entry) },
                                    onOpenDetail = { onOpenTitle(entry.ott, entry.titleId) },
                                    onRemove = { confirmRemoveHistory = entry },
                                    episodeProgress = episodeProgress,
                                )
                            }
                        }
                    }
                }
            } else {
                val watchingCount = remember(malImported) {
                    malImported.count { it.status == MalWatchStatus.WATCHING }
                }
                val completedCount = remember(malImported) {
                    malImported.count { it.status == MalWatchStatus.COMPLETED }
                }
                val filteredImported = remember(malImported, malStatusFilter) {
                    when (malStatusFilter) {
                        1 -> malImported.filter { it.status == MalWatchStatus.WATCHING }
                        2 -> malImported.filter { it.status == MalWatchStatus.COMPLETED }
                        else -> malImported
                    }
                }

                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MirrorDimens.ScreenHorizontal)
                            .padding(bottom = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        MalFilterChip(
                            label = "All (${malImported.size})",
                            selected = malStatusFilter == 0,
                            onClick = { malStatusFilter = 0 },
                        )
                        MalFilterChip(
                            label = "Watching ($watchingCount)",
                            selected = malStatusFilter == 1,
                            onClick = { malStatusFilter = 1 },
                        )
                        MalFilterChip(
                            label = "Completed ($completedCount)",
                            selected = malStatusFilter == 2,
                            onClick = { malStatusFilter = 2 },
                        )
                    }

                    Text(
                        text = "Imported from MyAnimeList · Local Watch History is unchanged",
                        style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                        modifier = Modifier
                            .padding(horizontal = MirrorDimens.ScreenHorizontal)
                            .padding(bottom = 8.dp),
                    )

                    if (filteredImported.isEmpty()) {
                        StateMessageBlock(
                            title = "No titles in this filter",
                            subtitle = "Switch filters or import another MyAnimeList export.",
                            actionLabel = "Show All",
                            onAction = { malStatusFilter = 0 },
                        )
                    } else {
                        LazyColumn(
                            contentPadding = PaddingValues(
                                start = MirrorDimens.ScreenHorizontal,
                                end = MirrorDimens.ScreenHorizontal,
                                top = 4.dp,
                                bottom = contentPadding.calculateBottomPadding() + 24.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            modifier = Modifier.fillMaxSize(),
                        ) {
                            items(
                                items = filteredImported,
                                key = { "mal:${it.anilistId}" },
                            ) { entry ->
                                Box(
                                    modifier = if (animationsEnabled) Modifier.animateItem() else Modifier,
                                    propagateMinConstraints = true,
                                ) {
                                    MalImportedRowCard(
                                        entry = entry,
                                        onOpenDetail = { onOpenTitle(Ott.ANIME, entry.anilistId) },
                                        onRemove = { onRemoveMalImported(entry) },
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    confirmRemoveHistory?.let { entry ->
        AlertDialog(
            onDismissRequest = { confirmRemoveHistory = null },
            containerColor = MirrorColors.Surface1,
            title = { Text("Remove from History?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "This also resets $profileName's resume position and watched markers for ${entry.title}. Your Watchlist keeps it.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemoveHistory = null
                    onRemoveHistory(entry)
                }) { Text("Remove", color = MirrorColors.Danger) }
            },
            dismissButton = {
                TextButton(onClick = { confirmRemoveHistory = null }) {
                    Text("Cancel", color = MirrorColors.TextSecondary)
                }
            },
        )
    }

    if (confirmClearHistory) {
        AlertDialog(
            onDismissRequest = { confirmClearHistory = false },
            containerColor = MirrorColors.Surface1,
            title = { Text("Clear $profileName's history?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "This removes $profileName's watched titles, resume positions and watched markers. Other profiles and the Watchlist aren't affected.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearHistory = false
                        onClearHistory()
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.Danger,
                        contentColor = MirrorColors.DangerFg,
                    ),
                ) {
                    Text("Clear all", color = MirrorColors.DangerFg)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearHistory = false }) {
                    Text("Cancel", color = MirrorColors.TextSecondary)
                }
            },
        )
    }

    if (confirmClearMalImported) {
        AlertDialog(
            onDismissRequest = { confirmClearMalImported = false },
            containerColor = MirrorColors.Surface1,
            title = { Text("Clear imported MAL list?", style = MaterialTheme.typography.titleMedium) },
            text = {
                Text(
                    "This removes imported Watching and Completed anime entries. Your Watchlist and local Watch History stay untouched.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        confirmClearMalImported = false
                        onClearMalImported()
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.Danger,
                        contentColor = MirrorColors.DangerFg,
                    ),
                ) {
                    Text("Clear all", color = MirrorColors.DangerFg)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmClearMalImported = false }) {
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
            .defaultMinSize(minHeight = 38.dp)
            .clip(RoundedCornerShape(8.dp))
            .background(
                animateColorAsState(
                    targetValue = if (selected) MirrorColors.Surface3 else Color.Transparent,
                    animationSpec = if (rememberAnimationsEnabled()) tween(180) else snap(),
                    label = "segment",
                ).value,
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun MalFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .defaultMinSize(minHeight = 36.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(
                animateColorAsState(
                    targetValue = if (selected) MirrorColors.Surface3 else MirrorColors.Surface1,
                    animationSpec = if (rememberAnimationsEnabled()) tween(180) else snap(),
                    label = "malChip",
                ).value,
            )
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.Accent.copy(alpha = 0.6f) else MirrorColors.Hairline,
                shape = RoundedCornerShape(18.dp),
            )
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 7.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun MalImportedRowCard(
    entry: MalImportedEntry,
    onOpenDetail: () -> Unit,
    onRemove: () -> Unit,
) {
    val isWatching = entry.status == MalWatchStatus.WATCHING
    val badgeBg = if (isWatching) MirrorColors.AccentMuted else MirrorColors.Success.copy(alpha = 0.16f)
    val badgeFg = if (isWatching) MirrorColors.Accent else MirrorColors.Success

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
                .width(52.dp)
                .height(74.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(MirrorColors.Surface2),
        ) {
            AsyncImage(
                model = entry.poster.ifEmpty { entry.backdrop },
                contentDescription = entry.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(badgeBg)
                        .padding(horizontal = 7.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = entry.status.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = badgeFg,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
                Text(
                    text = entry.episodeProgressLabel(),
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextPrimary,
                    ),
                    maxLines = 1,
                )
            }

            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )

            val meta = buildList {
                if (entry.year.isNotEmpty()) add(entry.year)
                if (entry.malScore > 0) add("MAL ${entry.malScore}/10")
            }.joinToString(" · ")
            if (meta.isNotEmpty()) {
                Text(
                    text = meta,
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextTertiary,
                    ),
                    maxLines = 1,
                )
            }
        }

        IconButton(
            onClick = onRemove,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Rounded.DeleteOutline,
                contentDescription = "Remove ${entry.title} from imported MAL list",
                tint = MirrorColors.TextTertiary,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun BookmarkCard(
    entry: BookmarkEntry,
    onClick: () -> Unit,
    onRemove: () -> Unit,
) {
    val source = remember(entry.poster) { PosterSource() }
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .posterClick(source, onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 10f)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            MirrorImage(
                source = source,
                model = entry.poster.ifEmpty { entry.backdrop },
                contentDescription = entry.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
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
                        contentDescription = "Remove from watchlist",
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
    episodeProgress: suspend (WatchHistoryEntry) -> Map<String, EpisodeProgressEntry>,
) {
    val progress = TrackLogic.progressFraction(entry.positionMs, entry.durationMs)
    val completed = TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
    var expanded by rememberSaveable(entry.ott, entry.titleId) { mutableStateOf(false) }
    val episodes by produceState(emptyList<EpisodeProgressEntry>(), expanded, entry.updatedAt) {
        if (expanded) {
            value = episodeProgress(entry).values.sortedWith(compareBy({ it.seasonNum }, { it.episodeNum }))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
            .animateContentSize(),
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
            ScaleProgressBar(
                progress = progress.coerceAtLeast(0.03f),
                color = if (completed) MirrorColors.TextSecondary else MirrorColors.Accent,
                trackColor = Color(0x44FFFFFF),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .height(3.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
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
            val timeLine = if (completed) {
                "Watched"
            } else {
                remainingTimeLabel(entry.positionMs, entry.durationMs).ifEmpty {
                    TrackLogic.formatTimeMs(entry.positionMs)
                }
            }
            Text(
                text = timeLine,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextTertiary,
                ),
            )
            Text(
                text = if (System.currentTimeMillis() - entry.updatedAt < DateUtils.MINUTE_IN_MILLIS) {
                    "Last watched just now"
                } else {
                    "Last watched " + DateUtils.getRelativeTimeSpanString(
                        entry.updatedAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                    )
                },
                style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
            )
        }

        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Remove from history",
                    tint = MirrorColors.TextTertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
            if (entry.isSeries) {
                IconButton(onClick = { expanded = !expanded }) {
                    Icon(
                        imageVector = if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (expanded) "Hide episode progress" else "Show episode progress",
                        tint = MirrorColors.TextSecondary,
                    )
                }
            }
        }
    }
    if (expanded) {
        episodes.forEach { episode ->
            val done = TrackLogic.isCompleted(episode.positionMs, episode.durationMs)
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
                Text(
                    text = buildString {
                        if (episode.seasonNum > 0) append("S${episode.seasonNum} · ")
                        append("E${episode.episodeNum}")
                        if (episode.episodeTitle.isNotEmpty()) append(" — ${episode.episodeTitle}")
                        append(if (done) " · Watched" else " · ${TrackLogic.formatTimeMs(episode.positionMs)}")
                    },
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                ScaleProgressBar(
                    progress = if (done) 1f else TrackLogic.progressFraction(episode.positionMs, episode.durationMs),
                    color = if (done) MirrorColors.TextSecondary else MirrorColors.Accent,
                    trackColor = Color(0x44FFFFFF),
                    modifier = Modifier.padding(top = 4.dp).fillMaxWidth().height(3.dp),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
    }
    }
}
