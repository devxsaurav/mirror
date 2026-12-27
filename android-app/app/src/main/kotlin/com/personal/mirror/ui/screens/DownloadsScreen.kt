package com.personal.mirror.ui.screens

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.delay
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.components.SmoothDownloadProgressBar
import androidx.compose.animation.AnimatedVisibility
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.LiveDownloadMetrics
import com.personal.mirror.data.download.StorageStats
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.ScaleProgressBar
import com.personal.mirror.ui.components.SessionExpiredDownloadBanner
import com.personal.mirror.ui.components.StateMessageBlock
import com.personal.mirror.ui.components.downloadStatusInlineSummary
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import java.io.File

private data class CompletedSeriesGroup(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val posterModel: Any,
    val episodes: List<DownloadEntry>,
    val totalBytes: Long,
    val latestUpdatedAt: Long,
)

@Composable
fun DownloadsScreen(
    downloads: List<DownloadEntry>,
    liveMetrics: Map<String, LiveDownloadMetrics>,
    watchHistory: List<WatchHistoryEntry>,
    downloadPrefs: DownloadPrefs,
    storageStats: StorageStats,
    onPlayDownload: (DownloadEntry, List<EpisodeItem>) -> Unit,
    onOpenExternal: (DownloadEntry) -> Unit,
    onManageDownload: (DownloadEntry) -> Unit,
    onPause: (DownloadEntry) -> Unit,
    onResume: (DownloadEntry) -> Unit,
    onCancelOrDelete: (DownloadEntry) -> Unit,
    onDeleteSeries: (Ott, String) -> Unit,
    onPauseAll: () -> Unit,
    onResumeAll: () -> Unit,
    onToggleWifiOnly: (Boolean) -> Unit,
    onVerifyOtp: () -> Unit,
    onBrowseHome: () -> Unit,
    contentPadding: PaddingValues,
) {
    val needsAttentionItems = remember(downloads) {
        downloads.filter { it.status == DownloadStatus.FAILED || it.needsOtpVerification }
            .sortedByDescending { it.updatedAt }
    }

    val queueItems = remember(downloads) {
        downloads.filter {
            it.status != DownloadStatus.COMPLETED &&
                it.status != DownloadStatus.FAILED &&
                !it.needsOtpVerification
        }
            .sortedWith(
                compareBy<DownloadEntry> {
                    when {
                        it.status.isActive -> 0
                        it.status == DownloadStatus.QUEUED -> 1
                        it.status.isWaiting -> 2
                        it.status == DownloadStatus.PAUSED -> 3
                        else -> 4
                    }
                }.thenBy { it.createdAt },
            )
    }

    val completedItems = remember(downloads) {
        downloads.filter { it.status == DownloadStatus.COMPLETED }
    }

    val completedMovies = remember(completedItems) {
        completedItems.filter { !it.isSeries }.sortedByDescending { it.updatedAt }
    }

    val completedSeries = remember(completedItems) {
        completedItems
            .filter { it.isSeries }
            .groupBy { "${it.ott.code}:${it.titleId}" }
            .values
            .map { eps ->
                val sorted = eps.sortedWith(compareBy<DownloadEntry> { it.seasonNum }.thenBy { it.episodeNum })
                val first = sorted.first()
                CompletedSeriesGroup(
                    ott = first.ott,
                    titleId = first.titleId,
                    title = first.title,
                    posterModel = first.localPosterPath.takeIf { it.isNotBlank() && File(it).exists() }
                        ?.let { File(it) } ?: first.backdrop.ifBlank { first.poster },
                    episodes = sorted,
                    totalBytes = sorted.sumOf { it.downloadedBytes },
                    latestUpdatedAt = sorted.maxOf { it.updatedAt },
                )
            }
            .sortedByDescending { it.latestUpdatedAt }
    }

    val expandedSeries = remember { mutableStateMapOf<String, Boolean>() }
    var pendingDeleteSeries by remember { mutableStateOf<CompletedSeriesGroup?>(null) }
    var pendingCancelEntry by remember { mutableStateOf<DownloadEntry?>(null) }

    val animationsEnabled = rememberAnimationsEnabled()
    // Placement springs would trail a group that is still resizing, so pause them while it does.
    var groupToggles by remember { mutableIntStateOf(0) }
    var groupResizing by remember { mutableStateOf(false) }
    LaunchedEffect(groupToggles) {
        if (groupToggles > 0) {
            groupResizing = true
            delay(400)
            groupResizing = false
        }
    }
    fun LazyItemScope.itemMotion(): Modifier = when {
        !animationsEnabled -> Modifier
        groupResizing -> Modifier.animateItem(placementSpec = null)
        else -> Modifier.animateItem()
    }

    fun requestCancelOrDelete(entry: DownloadEntry) {
        if (entry.status != DownloadStatus.COMPLETED && entry.progressFraction > 0.10f) {
            pendingCancelEntry = entry
        } else {
            onCancelOrDelete(entry)
        }
    }

    val hasActiveOrQueued = queueItems.any { it.status.isPendingOrActive || it.status.isWaiting }
    val hasResumable = (queueItems + needsAttentionItems).any { it.status.isResumable }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas)
            .statusBarsPadding(),
    ) {
        // Header
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MirrorDimens.ScreenHorizontal)
                .padding(top = 12.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text("Downloads", style = MaterialTheme.typography.headlineMedium)

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // Quick Wi-Fi only toggle chip
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (downloadPrefs.wifiOnly) MirrorColors.AccentMuted else MirrorColors.Surface1)
                        .border(
                            0.75.dp,
                            if (downloadPrefs.wifiOnly) MirrorColors.Accent else MirrorColors.Hairline,
                            RoundedCornerShape(8.dp),
                        )
                        .clickable { onToggleWifiOnly(!downloadPrefs.wifiOnly) }
                        .padding(horizontal = 9.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = "Wi-Fi only",
                        tint = if (downloadPrefs.wifiOnly) MirrorColors.Accent else MirrorColors.TextSecondary,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = "Wi-Fi only",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = if (downloadPrefs.wifiOnly) MirrorColors.Accent else MirrorColors.TextSecondary,
                        ),
                    )
                }

                if (hasActiveOrQueued) {
                    TextButton(onClick = onPauseAll) {
                        Text("Pause All", color = MirrorColors.TextSecondary)
                    }
                } else if (hasResumable) {
                    TextButton(onClick = onResumeAll) {
                        Text("Resume All", color = MirrorColors.Accent)
                    }
                }
            }
        }

        if (downloads.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = contentPadding.calculateBottomPadding()),
                contentAlignment = Alignment.Center,
            ) {
                StateMessageBlock(
                    title = "No offline downloads yet",
                    subtitle = "Save movies or whole seasons from any title page to watch offline.",
                    actionLabel = "Browse Home",
                    actionIcon = Icons.Rounded.Home,
                    onAction = onBrowseHome,
                )
            }
        } else {
            val otpPausedCount = remember(needsAttentionItems) {
                needsAttentionItems.count { it.needsOtpVerification }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = MirrorDimens.ScreenHorizontal,
                    end = MirrorDimens.ScreenHorizontal,
                    top = 4.dp,
                    bottom = contentPadding.calculateBottomPadding() + 24.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // Storage card
                item(key = "storage_card") {
                    Box(modifier = itemMotion(), propagateMinConstraints = true) {
                        StorageMeterCard(
                            stats = storageStats,
                            exportToGallery = downloadPrefs.exportToGallery,
                        )
                    }
                }

                if (otpPausedCount > 0) {
                    item(key = "otp_expired_banner") {
                        Box(modifier = itemMotion(), propagateMinConstraints = true) {
                            SessionExpiredDownloadBanner(
                                pausedCount = otpPausedCount,
                                onVerify = onVerifyOtp,
                            )
                        }
                    }
                }

                // Needs attention (failed or verification needed) kept separate from Offline library
                if (needsAttentionItems.isNotEmpty()) {
                    item(key = "attention_header") {
                        Text(
                            text = "Needs attention (${needsAttentionItems.size})",
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                color = MirrorColors.Accent,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = itemMotion().padding(top = 6.dp),
                        )
                    }
                    items(
                        items = needsAttentionItems,
                        key = { "attn_${it.key}" },
                    ) { entry ->
                        Box(modifier = itemMotion(), propagateMinConstraints = true) {
                            ActiveDownloadCard(
                                entry = entry,
                                metrics = liveMetrics[entry.key],
                                onPause = { onPause(entry) },
                                onResume = { onResume(entry) },
                                onCancel = { requestCancelOrDelete(entry) },
                                onVerifyOtp = onVerifyOtp,
                                onManage = { onManageDownload(entry) },
                            )
                        }
                    }
                }

                // Active / Queued / Paused downloads
                if (queueItems.isNotEmpty()) {
                    item(key = "queue_header") {
                        Text(
                            text = "Queue (${queueItems.size})",
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                color = MirrorColors.TextSecondary,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = itemMotion().padding(top = 6.dp),
                        )
                    }
                    items(
                        items = queueItems,
                        key = { "q_${it.key}" },
                    ) { entry ->
                        Box(modifier = itemMotion(), propagateMinConstraints = true) {
                            ActiveDownloadCard(
                                entry = entry,
                                metrics = liveMetrics[entry.key],
                                onPause = { onPause(entry) },
                                onResume = { onResume(entry) },
                                onCancel = { requestCancelOrDelete(entry) },
                                onVerifyOtp = onVerifyOtp,
                                onManage = { onManageDownload(entry) },
                            )
                        }
                    }
                }

                // Completed Movies & Series
                if (completedMovies.isNotEmpty() || completedSeries.isNotEmpty()) {
                    item(key = "completed_header") {
                        Text(
                            text = "Offline library (${completedItems.size})",
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                color = MirrorColors.TextSecondary,
                                fontWeight = FontWeight.SemiBold,
                            ),
                            modifier = itemMotion().padding(top = if (queueItems.isNotEmpty() || needsAttentionItems.isNotEmpty()) 10.dp else 4.dp),
                        )
                    }

                    // Completed Series Groups
                    items(
                        items = completedSeries,
                        key = { "series_${it.ott.code}_${it.titleId}" },
                    ) { group ->
                        val groupKey = "${group.ott.code}:${group.titleId}"
                        val isExpanded = expandedSeries[groupKey] ?: (completedSeries.size == 1)
                        Box(modifier = itemMotion(), propagateMinConstraints = true) {
                            CompletedSeriesCard(
                                group = group,
                                expanded = isExpanded,
                                onToggleExpand = {
                                    groupToggles++
                                    groupResizing = true
                                    expandedSeries[groupKey] = !isExpanded
                                },
                                onPlayEpisode = { ep ->
                                    val epQueue = group.episodes
                                        .filter { ep.ott != Ott.ANIME || it.seasonId == ep.seasonId }
                                        .map { d ->
                                        EpisodeItem(
                                            id = d.contentId,
                                            num = d.episodeNum,
                                            title = d.episodeTitle,
                                            desc = "",
                                            runtime = d.runtime,
                                            still = d.localPosterPath.ifBlank { d.stillUrl },
                                        )
                                    }
                                    onPlayDownload(ep, epQueue)
                                },
                                onOpenExternal = onOpenExternal,
                                onManageEpisode = onManageDownload,
                                onDeleteSeries = { pendingDeleteSeries = group },
                            )
                        }
                    }

                    // Completed Movies
                    items(
                        items = completedMovies,
                        key = { "movie_${it.key}" },
                    ) { movie ->
                        val hist = watchHistory.firstOrNull { it.ott == movie.ott && it.titleId == movie.titleId }
                        Box(modifier = itemMotion(), propagateMinConstraints = true) {
                            CompletedMovieCard(
                                entry = movie,
                                history = hist,
                                onPlay = { onPlayDownload(movie, emptyList()) },
                                onOpenExternal = { onOpenExternal(movie) },
                                onManage = { onManageDownload(movie) },
                            )
                        }
                    }
                }
            }
        }
    }

    pendingDeleteSeries?.let { group ->
        val count = group.episodes.size
        val sizeText = DownloadFormatters.formatBytes(group.totalBytes)
        AlertDialog(
            onDismissRequest = { pendingDeleteSeries = null },
            containerColor = MirrorColors.Surface1,
            shape = RoundedCornerShape(MirrorDimens.SheetRadius),
            title = {
                Text(
                    text = "Delete $count ${if (count == 1) "episode" else "episodes"}?",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = if ((com.personal.mirror.ui.profiles.LocalProfileUi.current?.profileCount ?: 1) > 1) {
                        "Delete this download for all profiles on this device? This frees $sizeText from ${group.title}."
                    } else {
                        "This frees $sizeText from ${group.title}."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingDeleteSeries = null }) {
                    Text("Cancel", color = MirrorColors.TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDeleteSeries = null
                        onDeleteSeries(group.ott, group.titleId)
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.Danger,
                        contentColor = MirrorColors.DangerFg,
                    ),
                ) {
                    Text("Delete", color = MirrorColors.DangerFg)
                }
            },
        )
    }

    pendingCancelEntry?.let { entry ->
        val downloadedText = DownloadFormatters.formatBytes(entry.downloadedBytes)
        AlertDialog(
            onDismissRequest = { pendingCancelEntry = null },
            containerColor = MirrorColors.Surface1,
            shape = RoundedCornerShape(MirrorDimens.SheetRadius),
            title = {
                Text(
                    text = "Cancel download?",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = "${(entry.progressFraction * 100f).toInt()}% ($downloadedText) of ${entry.title} will be removed.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingCancelEntry = null }) {
                    Text("Keep", color = MirrorColors.TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCancelEntry = null
                        onCancelOrDelete(entry)
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.Danger,
                        contentColor = MirrorColors.DangerFg,
                    ),
                ) {
                    Text("Cancel download", color = MirrorColors.DangerFg)
                }
            },
        )
    }
}

@Composable
private fun StorageMeterCard(
    stats: StorageStats,
    exportToGallery: Boolean,
) {
    val total = stats.totalDeviceBytes.coerceAtLeast(1L)
    val usedDeviceFrac = ((total - stats.freeDeviceBytes).toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val mirrorFrac = (stats.usedByMirrorBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Mirror: ${DownloadFormatters.formatBytes(stats.usedByMirrorBytes)}",
                style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
            )
            Text(
                text = "${DownloadFormatters.formatBytes(stats.freeDeviceBytes)} free",
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextSecondary,
                ),
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(CircleShape)
                .background(MirrorColors.Surface3),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = usedDeviceFrac
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .background(MirrorColors.TextTertiary.copy(alpha = 0.45f)),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = mirrorFrac.coerceAtLeast(if (stats.usedByMirrorBytes > 0L) 0.02f else 0f)
                        transformOrigin = TransformOrigin(0f, 0.5f)
                    }
                    .background(MirrorColors.Accent),
            )
        }
        Text(
            text = if (exportToGallery) {
                "Saved as MP4 in Movies/Mirror · Playable in Mirror, Gallery, or VLC"
            } else {
                "Saved in Mirror app storage · Playable offline"
            },
            style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextSecondary),
        )
    }
}

@Composable
private fun ActiveDownloadCard(
    entry: DownloadEntry,
    metrics: LiveDownloadMetrics?,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onVerifyOtp: () -> Unit,
    onManage: () -> Unit,
) {
    val thumbModel: Any = remember(entry.localPosterPath, entry.stillUrl, entry.backdrop, entry.poster) {
        entry.localPosterPath.takeIf { it.isNotBlank() && File(it).exists() }?.let { File(it) }
            ?: entry.stillUrl.ifBlank { entry.backdrop.ifBlank { entry.poster } }
    }
    val progress = if (entry.status == DownloadStatus.MUXING && metrics != null && metrics.muxProgressPercent > 0) {
        0.95f + (metrics.muxProgressPercent / 100f) * 0.05f
    } else {
        entry.progressFraction
    }
    val remainingBytes = (entry.estimatedBytes - entry.downloadedBytes).coerceAtLeast(0L)
    val eta = if (entry.status == DownloadStatus.DOWNLOADING) {
        DownloadFormatters.formatEta(metrics?.etaSeconds(remainingBytes))
    } else {
        ""
    }
    val needsOtp = entry.needsOtpVerification

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onManage)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MirrorColors.Surface2),
            ) {
                AsyncImage(
                    model = thumbModel,
                    contentDescription = entry.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = entry.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = buildString {
                    if (entry.displayEpisodeTag.isNotEmpty()) {
                        append(entry.displayEpisodeTag)
                        if (entry.episodeTitle.isNotBlank()) append(" — ${entry.episodeTitle}")
                        append(" · ")
                    }
                    append(entry.qualityLabel)
                    if (entry.audioLang.isNotBlank()) append(" · ${entry.audioLang}")
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val statusColor = when {
                    needsOtp -> MirrorColors.Accent
                    entry.status == DownloadStatus.FAILED -> MirrorColors.Danger
                    entry.status.isActive -> MirrorColors.Accent
                    else -> MirrorColors.TextSecondary
                }
                val statusText = buildString {
                    append(downloadStatusInlineSummary(entry, metrics))
                    if (eta.isNotEmpty()) append(" · $eta")
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = statusColor,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                when {
                    needsOtp -> {
                        IconButton(onClick = onVerifyOtp) {
                            Icon(
                                imageVector = Icons.Rounded.Key,
                                contentDescription = "Verify playback",
                                tint = MirrorColors.Accent,
                            )
                        }
                    }
                    entry.status.isPendingOrActive && entry.status != DownloadStatus.MUXING -> {
                        IconButton(onClick = onPause) {
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause",
                                tint = MirrorColors.TextPrimary,
                            )
                        }
                    }
                    entry.status.isResumable -> {
                        IconButton(onClick = onResume) {
                            Icon(
                                imageVector = if (entry.status == DownloadStatus.FAILED) Icons.Rounded.Refresh else Icons.Rounded.PlayArrow,
                                contentDescription = "Resume",
                                tint = MirrorColors.Accent,
                            )
                        }
                    }
                }
                IconButton(onClick = onCancel) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Cancel",
                        tint = MirrorColors.TextSecondary,
                    )
                }
            }
        }

        // Progress bar + bytes ratio
        if (entry.status == DownloadStatus.RESOLVING) {
            LinearProgressIndicator(
                color = MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(CircleShape),
            )
        } else {
            SmoothDownloadProgressBar(
                progress = progress,
                color = if (entry.status == DownloadStatus.FAILED && !needsOtp) MirrorColors.Danger else MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(3.dp)
                    .clip(CircleShape),
            )
        }

        if (entry.downloadedBytes > 0L || entry.estimatedBytes > 0L) {
            val bytesText = buildString {
                append(DownloadFormatters.formatBytes(entry.downloadedBytes))
                if (entry.estimatedBytes > 0L) {
                    append(" / ~${DownloadFormatters.formatBytes(entry.estimatedBytes)}")
                }
                if (entry.totalSegments > 0) {
                    append(" · ${entry.completedSegments}/${entry.totalSegments} chunks")
                }
            }
            Text(
                text = bytesText,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
            )
        }
    }
}

@Composable
private fun CompletedMovieCard(
    entry: DownloadEntry,
    history: WatchHistoryEntry?,
    onPlay: () -> Unit,
    onOpenExternal: () -> Unit,
    onManage: () -> Unit,
) {
    val thumbModel: Any = remember(entry.localPosterPath, entry.backdrop, entry.poster) {
        entry.localPosterPath.takeIf { it.isNotBlank() && File(it).exists() }?.let { File(it) }
            ?: entry.backdrop.ifBlank { entry.poster }
    }
    val frac = if (history != null) TrackLogic.progressFraction(history.positionMs, history.durationMs) else 0f

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .clickable(onClick = onPlay)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .width(114.dp)
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(7.dp))
                .background(MirrorColors.Surface2),
        ) {
            AsyncImage(
                model = thumbModel,
                contentDescription = entry.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(Color(0xB80B0B0D)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = "Play offline",
                    tint = MirrorColors.TextPrimary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (frac > 0.01f) {
                ScaleProgressBar(
                    progress = frac,
                    color = MirrorColors.Accent,
                    trackColor = Color(0x44FFFFFF),
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.dp),
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                append(entry.qualityLabel)
                if (entry.downloadedBytes > 0L) append(" · ${DownloadFormatters.formatBytes(entry.downloadedBytes)}")
                if (entry.isMp4) append(" · MP4")
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.Accent,
                ),
            )
            if (entry.audioLang.isNotBlank()) {
                Text(
                    text = entry.audioLang,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            if (entry.isMp4) {
                IconButton(onClick = onOpenExternal) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                        contentDescription = "Open in external player",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
            IconButton(onClick = onManage) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "More options",
                    tint = MirrorColors.TextSecondary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun CompletedSeriesCard(
    group: CompletedSeriesGroup,
    expanded: Boolean,
    onToggleExpand: () -> Unit,
    onPlayEpisode: (DownloadEntry) -> Unit,
    onOpenExternal: (DownloadEntry) -> Unit,
    onManageEpisode: (DownloadEntry) -> Unit,
    onDeleteSeries: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggleExpand)
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .width(96.dp)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(7.dp))
                    .background(MirrorColors.Surface2),
            ) {
                AsyncImage(
                    model = group.posterModel,
                    contentDescription = group.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val countLabel = "${group.episodes.size} episode${if (group.episodes.size == 1) "" else "s"}"
                Text(
                    text = "$countLabel · ${DownloadFormatters.formatBytes(group.totalBytes)}",
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.Accent,
                    ),
                )
            }

            var menuExpanded by remember { mutableStateOf(false) }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "Series options",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = MirrorColors.Surface2,
                ) {
                    DropdownMenuItem(
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = null,
                                tint = MirrorColors.Danger,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        text = {
                            Text(
                                text = "Delete all episodes",
                                color = MirrorColors.Danger,
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            onDeleteSeries()
                        },
                    )
                }
            }
            val animationsEnabled = rememberAnimationsEnabled()
            val chevronRotation = animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = if (animationsEnabled) tween(220) else snap(),
                label = "seriesChevron",
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = MirrorColors.TextSecondary,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .size(22.dp)
                    .graphicsLayer { rotationZ = chevronRotation.value },
            )
        }

        val expandMotion = rememberAnimationsEnabled()
        AnimatedVisibility(
            visible = expanded,
            enter = if (expandMotion) expandVertically(tween(250)) + fadeIn(tween(200)) else EnterTransition.None,
            exit = if (expandMotion) shrinkVertically(tween(220)) + fadeOut(tween(150)) else ExitTransition.None,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MirrorColors.Canvas.copy(alpha = 0.4f))
                    .then(if (expandMotion) Modifier.animateContentSize() else Modifier)
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                group.episodes.forEach { ep ->
                    key(ep.key) {
                        val epThumb: Any = remember(ep.localPosterPath, ep.stillUrl, ep.backdrop) {
                            ep.localPosterPath.takeIf { it.isNotBlank() && File(it).exists() }?.let { File(it) }
                                ?: ep.stillUrl.ifBlank { ep.backdrop }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MirrorColors.Surface2.copy(alpha = 0.65f))
                                .clickable { onPlayEpisode(ep) }
                                .padding(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(78.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(5.dp))
                                    .background(MirrorColors.Surface3),
                            ) {
                                AsyncImage(
                                    model = epThumb,
                                    contentDescription = ep.episodeTitle,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                Icon(
                                    imageVector = Icons.Rounded.PlayArrow,
                                    contentDescription = null,
                                    tint = MirrorColors.TextPrimary,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(18.dp),
                                )
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                val epHeading = if (ep.episodeTitle.isNotBlank()) {
                                    "${ep.displayEpisodeTag} · ${ep.episodeTitle}"
                                } else {
                                    ep.displayEpisodeTag.ifBlank { "Episode" }
                                }
                                Text(
                                    text = epHeading,
                                    style = MaterialTheme.typography.bodySmall.copy(
                                        color = MirrorColors.TextPrimary,
                                        fontWeight = FontWeight.Medium,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val epMeta = buildString {
                                    append(ep.qualityLabel)
                                    if (ep.ott == Ott.ANIME && ep.audioLang.isNotBlank()) append(" · ${ep.audioLang}")
                                    if (ep.downloadedBytes > 0L) append(" · ${DownloadFormatters.formatBytes(ep.downloadedBytes)}")
                                    if (ep.isMp4) append(" · MP4")
                                }
                                Text(
                                    text = epMeta,
                                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                                )
                            }

                            if (ep.isMp4) {
                                IconButton(
                                    onClick = { onOpenExternal(ep) },
                                    modifier = Modifier.size(44.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                        contentDescription = "Open externally",
                                        tint = MirrorColors.TextSecondary,
                                        modifier = Modifier.size(17.dp),
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onManageEpisode(ep) },
                                modifier = Modifier.size(44.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreVert,
                                    contentDescription = "Options",
                                    tint = MirrorColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
