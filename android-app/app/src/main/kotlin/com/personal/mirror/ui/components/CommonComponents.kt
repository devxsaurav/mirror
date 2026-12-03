package com.personal.mirror.ui.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.personal.mirror.BuildConfig
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.TrackLogic
import java.io.File
import com.personal.mirror.player.TrackPrefs
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle

@Composable
fun OttDotBadge(
    ott: Ott,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC111116))
            .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
            .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(CircleShape)
                .background(MirrorColors.ottDot(ott)),
        )
        Text(
            text = if (compact) ott.shortLabel else ott.displayName,
            style = MaterialTheme.typography.labelSmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun PosterCard(
    imageUrl: String,
    contentDescriptionText: String,
    isPortrait: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    ottBadge: Ott? = null,
    titleBelow: String? = null,
) {
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    Column(
        modifier = modifier
            .width(if (isPortrait) MirrorDimens.PortraitPosterWidth else MirrorDimens.LandscapePosterWidth)
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isPortrait) MirrorDimens.PortraitPosterHeight else MirrorDimens.LandscapePosterHeight)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = contentDescriptionText,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (ottBadge != null) {
                OttDotBadge(
                    ott = ottBadge,
                    compact = true,
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp),
                )
            }
        }
        if (!titleBelow.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = titleBelow,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContinueWatchingCard(
    entry: WatchHistoryEntry,
    onResume: () -> Unit,
    onOpenDetails: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    isDownloaded: Boolean = false,
) {
    val isUpNext = entry.isSeries && TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
    val progress = if (isUpNext) 0f else TrackLogic.progressFraction(entry.positionMs, entry.durationMs)
    val badgeText = if (isUpNext) "Up next" else TrackLogic.remainingLabel(entry.positionMs, entry.durationMs)
    val imageUrl = entry.backdrop.ifEmpty { entry.poster }
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)

    Column(
        modifier = modifier
            .width(214.dp)
            .clip(shape)
            .combinedClickable(
                onClick = onResume,
                onLongClick = onLongPress,
            ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            AsyncImage(
                model = imageUrl,
                contentDescription = if (isUpNext) "Play next episode of ${entry.title}" else "Resume ${entry.title}",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.55f to Color(0x22000000),
                            1f to Color(0xCC0B0B0D),
                        ),
                    ),
            )
            OttDotBadge(
                ott = entry.ott,
                compact = true,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp),
            )
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (isDownloaded) {
                    Box(
                        modifier = Modifier
                            .size(26.dp)
                            .clip(CircleShape)
                            .background(Color(0xCC111116))
                            .border(0.5.dp, MirrorColors.Accent.copy(alpha = 0.6f), CircleShape),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = "Available offline",
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                }
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(0xCC111116))
                        .border(0.5.dp, Color(0x44F3F2EE), CircleShape)
                        .clickable(onClick = onOpenDetails),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Info,
                        contentDescription = "Details for ${entry.title}",
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color(0xB80B0B0D))
                    .border(0.75.dp, Color(0x55F3F2EE), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MirrorColors.TextPrimary,
                    modifier = Modifier.size(22.dp),
                )
            }
            if (badgeText.isNotEmpty()) {
                Text(
                    text = badgeText,
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = if (isUpNext) MirrorColors.Accent else MirrorColors.TextPrimary,
                        fontWeight = if (isUpNext) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 8.dp, bottom = 9.dp),
                )
            }
            // Progress bar flush at the bottom edge of thumbnail (omitted for unstarted Up Next episodes).
            if (!isUpNext) {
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
                            .background(MirrorColors.Accent),
                    )
                }
            }
        }
        Spacer(Modifier.height(7.dp))
        Text(
            text = entry.title,
            style = MaterialTheme.typography.bodySmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        val sub = when {
            isUpNext && entry.nextEpisodeNum > 0 -> {
                val sTag = if (entry.nextSeasonNum > 0) "S${entry.nextSeasonNum} · " else ""
                "Up next · ${sTag}E${entry.nextEpisodeNum}"
            }
            isUpNext && entry.lastEpisodeNum > 0 -> {
                val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} · " else ""
                "Watched ${sTag}E${entry.lastEpisodeNum} · Next up"
            }
            entry.isSeries && entry.lastEpisodeNum > 0 -> {
                val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} · " else ""
                val epTag = "E${entry.lastEpisodeNum}"
                val posTag = if (entry.durationMs > 0) {
                    " · ${TrackLogic.formatTimeMs(entry.positionMs)}"
                } else {
                    ""
                }
                "$sTag$epTag$posTag"
            }
            entry.durationMs > 0 -> {
                "${TrackLogic.formatTimeMs(entry.positionMs)} / ${TrackLogic.formatTimeMs(entry.durationMs)}"
            }
            else -> entry.ott.displayName
        }
        Text(
            text = sub,
            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                color = MirrorColors.TextSecondary,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = MirrorDimens.PosterRadius,
) {
    val transition = rememberInfiniteTransition(label = "shimmer")
    val alpha by transition.animateFloat(
        initialValue = 0.45f,
        targetValue = 0.85f,
        animationSpec = infiniteRepeatable(
            animation = tween(900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "shimmerAlpha",
    )
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .background(MirrorColors.Surface2.copy(alpha = alpha)),
    )
}

@Composable
fun StateMessageBlock(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(actionLabel, style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtpBottomSheet(
    imageUrl: String?,
    isLoadingImage: Boolean,
    isSubmitting: Boolean,
    errorMessage: String?,
    onRefreshImage: () -> Unit,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var code by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Unlock Playback",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "Enter the 6-digit code shown below to activate streaming for this device.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MirrorColors.Surface2)
                    .border(1.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    isLoadingImage -> CircularProgressIndicator(
                        color = MirrorColors.TextPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp),
                    )
                    !imageUrl.isNullOrBlank() -> AsyncImage(
                        model = imageUrl,
                        contentDescription = "OTP code image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> TextButton(onClick = onRefreshImage) {
                        Text("Tap to reload code image", color = MirrorColors.Accent)
                    }
                }
            }

            OutlinedTextField(
                value = code,
                onValueChange = { if (it.length <= 12) code = it.filter { ch -> ch.isLetterOrDigit() } },
                label = { Text("OTP Code") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (code.isNotBlank() && !isSubmitting) onSubmit(code)
                    },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "OTP code input" },
            )

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Danger),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onRefreshImage,
                    enabled = !isSubmitting,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    modifier = Modifier.height(48.dp),
                ) {
                    Text("Reload", color = MirrorColors.TextPrimary)
                }
                Button(
                    onClick = { onSubmit(code) },
                    enabled = code.isNotBlank() && !isSubmitting,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.ActionPrimaryBg,
                        contentColor = MirrorColors.ActionPrimaryFg,
                        disabledContainerColor = MirrorColors.Surface3,
                        disabledContentColor = MirrorColors.TextTertiary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            color = MirrorColors.ActionPrimaryFg,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Text(
                            text = "Activate & Play",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = if (code.isNotBlank()) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsBottomSheet(
    apiConfig: ApiConfig,
    trackPrefs: TrackPrefs,
    downloadPrefs: DownloadPrefs,
    autoUpdate: Boolean,
    updateState: UpdateState,
    hasToken: Boolean,
    onSaveApiConfig: (ApiConfig) -> Unit,
    onResetApiConfig: () -> Unit,
    onToggleAutoNext: (Boolean) -> Unit,
    onSelectStreamQuality: (Int) -> Unit,
    onUpdateDownloadPrefs: ((DownloadPrefs) -> DownloadPrefs) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onCheckForUpdate: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    onClearToken: () -> Unit,
    onOpenOtp: () -> Unit,
    onClearHistory: () -> Unit,
    onClearSearchHistory: () -> Unit,
    onClearCatalogCache: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var baseUrl by remember(apiConfig) { mutableStateOf(apiConfig.baseUrl) }
    var requestedWith by remember(apiConfig) { mutableStateOf(apiConfig.requestedWith) }
    var referer by remember(apiConfig) { mutableStateOf(apiConfig.streamReferer) }
    var savedNotice by remember { mutableStateOf<String?>(null) }
    var storageNotice by remember { mutableStateOf<String?>(null) }
    var confirmClearHistory by remember { mutableStateOf(false) }
    val hasCustomEndpoint = apiConfig.baseUrl != ApiConfig.DEFAULT_BASE_URL ||
        apiConfig.requestedWith != ApiConfig.DEFAULT_REQUESTED_WITH ||
        apiConfig.streamReferer != ApiConfig.DEFAULT_STREAM_REFERER
    var endpointExpanded by remember { mutableStateOf(hasCustomEndpoint) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text("Settings", style = MaterialTheme.typography.titleLarge)

            // Playback section
            Text("PLAYBACK", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Auto-play next episode", style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextPrimary))
                    Text("10-second countdown at episode end", style = MaterialTheme.typography.bodySmall)
                }
                Switch(
                    checked = trackPrefs.autoNext,
                    onCheckedChange = onToggleAutoNext,
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MirrorColors.Canvas,
                        checkedTrackColor = MirrorColors.Accent,
                    ),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Default streaming quality", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0, 480, 720, 1080, 9999).forEach { h ->
                        val selected = trackPrefs.maxHeight == h
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface2)
                                .border(
                                    0.75.dp,
                                    if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { onSelectStreamQuality(h) }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = TrackLogic.qualityPrefLabel(h),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) MirrorColors.Accent else MirrorColors.TextSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            val prefSummary = buildString {
                append("Audio: ${trackPrefs.preferredAudio ?: "Default"}")
                append("  ·  Subtitles: ${if (trackPrefs.subtitlesOff) "Off" else trackPrefs.preferredSubtitle ?: "Auto"}")
                append("  ·  Quality: ${TrackLogic.qualityPrefLabel(trackPrefs.maxHeight)}")
            }
            Text(prefSummary, style = MaterialTheme.typography.bodySmall)

            HorizontalDivider(color = MirrorColors.Hairline)

            // Downloads section
            Text("OFFLINE DOWNLOADS", style = MaterialTheme.typography.labelSmall)
            SettingsSwitchRow(
                title = "Wi-Fi only downloads",
                subtitle = "Pause downloads automatically on mobile data",
                checked = downloadPrefs.wifiOnly,
                onCheckedChange = { enabled -> onUpdateDownloadPrefs { it.copy(wifiOnly = enabled) } },
            )
            SettingsSwitchRow(
                title = "Save MP4 to Movies/Mirror",
                subtitle = "Accessible outside Mirror in Gallery, Files, and VLC",
                checked = downloadPrefs.exportToGallery,
                onCheckedChange = { enabled -> onUpdateDownloadPrefs { it.copy(exportToGallery = enabled) } },
            )
            SettingsSwitchRow(
                title = "Auto-delete watched downloads",
                subtitle = "Remove completed videos automatically after finishing",
                checked = downloadPrefs.autoDeleteWatched,
                onCheckedChange = { enabled -> onUpdateDownloadPrefs { it.copy(autoDeleteWatched = enabled) } },
            )
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Default download quality", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0, 480, 720, 1080, 9999).forEach { h ->
                        val selected = downloadPrefs.defaultQualityHeight == h
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface2)
                                .border(
                                    0.75.dp,
                                    if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { onUpdateDownloadPrefs { it.copy(defaultQualityHeight = h) } }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = DownloadFormatters.qualityPrefLabel(h),
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) MirrorColors.Accent else MirrorColors.TextSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Simultaneous downloads", style = MaterialTheme.typography.bodySmall)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    listOf(1, 2, 3).forEach { count ->
                        val selected = downloadPrefs.maxConcurrentDownloads == count
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface2)
                                .border(
                                    0.75.dp,
                                    if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                                    RoundedCornerShape(8.dp),
                                )
                                .clickable { onUpdateDownloadPrefs { it.copy(maxConcurrentDownloads = count) } }
                                .padding(vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "$count at once",
                                style = MaterialTheme.typography.labelSmall.copy(
                                    color = if (selected) MirrorColors.Accent else MirrorColors.TextSecondary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                maxLines = 1,
                            )
                        }
                    }
                }
            }

            HorizontalDivider(color = MirrorColors.Hairline)

            // Session Token section
            Text("STREAMING SESSION", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (hasToken) "Session token active" else "Not activated yet",
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = if (hasToken) MirrorColors.Accent else MirrorColors.TextSecondary,
                    ),
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (hasToken) {
                        TextButton(onClick = onClearToken) {
                            Text("Clear", color = MirrorColors.TextSecondary)
                        }
                    }
                    TextButton(onClick = onOpenOtp) {
                        Text(if (hasToken) "Refresh OTP" else "Enter OTP", color = MirrorColors.TextPrimary)
                    }
                }
            }

            HorizontalDivider(color = MirrorColors.Hairline)

            // API Overrides (collapsed by default unless customized)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .animateContentSize(tween(180)),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { endpointExpanded = !endpointExpanded }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text("BACKEND OVERRIDE", style = MaterialTheme.typography.labelSmall)
                        Text(
                            text = if (hasCustomEndpoint) "Custom · ${apiConfig.baseUrl}" else "Default endpoint",
                            style = MaterialTheme.typography.bodySmall.copy(
                                color = if (hasCustomEndpoint) MirrorColors.Accent else MirrorColors.TextTertiary,
                            ),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Icon(
                        imageVector = if (endpointExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = if (endpointExpanded) "Collapse backend override" else "Expand backend override",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }

                if (endpointExpanded) {
                    OutlinedTextField(
                        value = baseUrl,
                        onValueChange = { baseUrl = it },
                        label = { Text("Base URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MirrorColors.Accent,
                            unfocusedBorderColor = MirrorColors.Hairline,
                            focusedTextColor = MirrorColors.TextPrimary,
                            unfocusedTextColor = MirrorColors.TextPrimary,
                        ),
                    )
                    OutlinedTextField(
                        value = requestedWith,
                        onValueChange = { requestedWith = it },
                        label = { Text("x-requested-with header") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MirrorColors.Accent,
                            unfocusedBorderColor = MirrorColors.Hairline,
                            focusedTextColor = MirrorColors.TextPrimary,
                            unfocusedTextColor = MirrorColors.TextPrimary,
                        ),
                    )
                    OutlinedTextField(
                        value = referer,
                        onValueChange = { referer = it },
                        label = { Text("Stream Referer") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MirrorColors.Accent,
                            unfocusedBorderColor = MirrorColors.Hairline,
                            focusedTextColor = MirrorColors.TextPrimary,
                            unfocusedTextColor = MirrorColors.TextPrimary,
                        ),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                onResetApiConfig()
                                baseUrl = ApiConfig.DEFAULT_BASE_URL
                                requestedWith = ApiConfig.DEFAULT_REQUESTED_WITH
                                referer = ApiConfig.DEFAULT_STREAM_REFERER
                                savedNotice = "Restored defaults"
                            },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        ) {
                            Text("Reset", color = MirrorColors.TextSecondary)
                        }
                        Button(
                            onClick = {
                                onSaveApiConfig(
                                    apiConfig.copy(
                                        baseUrl = baseUrl,
                                        requestedWith = requestedWith,
                                        streamReferer = referer,
                                    ),
                                )
                                savedNotice = "Saved"
                            },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Save Endpoint", color = MirrorColors.ActionPrimaryFg)
                        }
                    }
                    if (savedNotice != null) {
                        Text(savedNotice!!, style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Accent))
                    }
                }
            }

            HorizontalDivider(color = MirrorColors.Hairline)

            // App Updates (GitHub Releases)
            Text("APP UPDATES", style = MaterialTheme.typography.labelSmall)
            SettingsSwitchRow(
                title = "Auto-check for updates",
                subtitle = "Check GitHub Releases automatically on app launch",
                checked = autoUpdate,
                onCheckedChange = onToggleAutoUpdate,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(MirrorDimens.ControlRadius))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = when (updateState) {
                                is UpdateState.Available -> "Mirror v${updateState.info.latestVersion} available"
                                is UpdateState.Downloading -> "Downloading v${updateState.info.latestVersion}…"
                                is UpdateState.Downloaded -> "Mirror v${updateState.info.latestVersion} ready"
                                is UpdateState.Checking -> "Checking GitHub Releases…"
                                is UpdateState.UpToDate -> "Mirror v${updateState.currentVersion} is up to date"
                                is UpdateState.Error -> "Update check failed"
                                UpdateState.Idle -> "Mirror v${BuildConfig.VERSION_NAME}"
                            },
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = if (updateState is UpdateState.Available || updateState is UpdateState.Downloaded) {
                                    MirrorColors.Accent
                                } else {
                                    MirrorColors.TextPrimary
                                },
                                fontWeight = FontWeight.Medium,
                            ),
                        )
                        val detailLine = when (updateState) {
                            is UpdateState.Available -> updateState.info.apkName
                                ?.let { "$it${updateState.info.apkSize?.takeIf { s -> s > 0 }?.let { s -> " · ${formatUpdateBytes(s)}" } ?: ""}" }
                                ?: "View release on GitHub"
                            is UpdateState.Downloading -> buildString {
                                append(formatUpdateBytes(updateState.downloadedBytes))
                                if (updateState.totalBytes > 0L) {
                                    append(" / ${formatUpdateBytes(updateState.totalBytes)} (${(updateState.progress * 100).toInt()}%)")
                                }
                            }
                            is UpdateState.Downloaded -> "Tap Install APK to upgrade"
                            is UpdateState.Error -> updateState.message
                            else -> "github.com/ksaurav24/mirror"
                        }
                        Text(
                            text = detailLine,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    when (updateState) {
                        is UpdateState.Checking -> {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                        is UpdateState.Downloading -> {
                            Text(
                                text = "${(updateState.progress * 100).toInt()}%",
                                style = TabularNumberStyle.copy(color = MirrorColors.Accent),
                            )
                        }
                        is UpdateState.Downloaded -> {
                            Button(
                                onClick = { onInstallUpdate(updateState.apkFile) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                            ) {
                                Text("Install APK", color = MirrorColors.ActionPrimaryFg)
                            }
                        }
                        is UpdateState.Available -> {
                            if (updateState.info.apkUrl != null) {
                                Button(
                                    onClick = { onDownloadUpdate(updateState.info) },
                                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MirrorColors.ActionPrimaryBg,
                                        contentColor = MirrorColors.ActionPrimaryFg,
                                    ),
                                ) {
                                    Text("Download", color = MirrorColors.ActionPrimaryFg)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onOpenReleaseUrl(updateState.info.releaseUrl) },
                                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                ) {
                                    Text("Release", color = MirrorColors.TextPrimary)
                                }
                            }
                        }
                        else -> {
                            OutlinedButton(
                                onClick = onCheckForUpdate,
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            ) {
                                Text("Check", color = MirrorColors.TextPrimary)
                            }
                        }
                    }
                }
                if (updateState is UpdateState.Downloading) {
                    LinearProgressIndicator(
                        progress = { updateState.progress },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape),
                        color = MirrorColors.Accent,
                        trackColor = MirrorColors.Surface3,
                    )
                }
            }

            HorizontalDivider(color = MirrorColors.Hairline)

            // Data management
            Text("STORAGE", style = MaterialTheme.typography.labelSmall)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = {
                        onClearCatalogCache()
                        storageNotice = "Catalog cache cleared"
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Clear Cache", color = MirrorColors.TextPrimary, maxLines = 1)
                }
                OutlinedButton(
                    onClick = {
                        onClearSearchHistory()
                        storageNotice = "Search history cleared"
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Clear Searches", color = MirrorColors.TextPrimary, maxLines = 1)
                }
            }
            OutlinedButton(
                onClick = { confirmClearHistory = true },
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Clear Watch History", color = MirrorColors.Danger)
            }
            if (storageNotice != null) {
                Text(storageNotice!!, style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Accent))
            }

            Text(
                text = "Mirror is an independent client (UI, desktop app & APK). All media/catalog APIs are third-party services outside our control.",
                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextTertiary),
            )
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
                        storageNotice = "Watch history cleared"
                    },
                ) {
                    Text("Clear History", color = MirrorColors.Danger)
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
fun UpdateBanner(
    state: UpdateState,
    onDownload: (UpdateInfo) -> Unit,
    onInstall: (File) -> Unit,
    onOpenRelease: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val info = when (state) {
        is UpdateState.Available -> state.info
        is UpdateState.Downloading -> state.info
        is UpdateState.Downloaded -> state.info
        else -> return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = when (state) {
                        is UpdateState.Downloading -> "Downloading Mirror v${info.latestVersion}…"
                        is UpdateState.Downloaded -> "Mirror v${info.latestVersion} ready to install"
                        else -> "Mirror v${info.latestVersion} available"
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = MirrorColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = when (state) {
                    is UpdateState.Downloading -> {
                        if (state.totalBytes > 0L) {
                            "${formatUpdateBytes(state.downloadedBytes)} / ${formatUpdateBytes(state.totalBytes)} (${(state.progress * 100).toInt()}%)"
                        } else {
                            formatUpdateBytes(state.downloadedBytes)
                        }
                    }
                    is UpdateState.Downloaded -> "Tap Install to update the APK"
                    else -> info.apkName ?: "New release on GitHub"
                }
                Text(
                    text = sub,
                    style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when (state) {
                    is UpdateState.Available -> {
                        if (info.apkUrl != null) {
                            Button(
                                onClick = { onDownload(info) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                            ) {
                                Text("Update", color = MirrorColors.ActionPrimaryFg)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onOpenRelease(info.releaseUrl) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            ) {
                                Text("Release", color = MirrorColors.TextPrimary)
                            }
                        }
                    }
                    is UpdateState.Downloaded -> {
                        Button(
                            onClick = { onInstall(state.apkFile) },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                        ) {
                            Text("Install", color = MirrorColors.ActionPrimaryFg)
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text(
                            text = "${(state.progress * 100).toInt()}%",
                            style = TabularNumberStyle.copy(color = MirrorColors.Accent),
                        )
                    }
                    else -> {}
                }
                if (state !is UpdateState.Downloading) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(32.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update banner",
                            tint = MirrorColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (state is UpdateState.Downloading) {
            LinearProgressIndicator(
                progress = { state.progress },
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
                color = MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
            )
        }
    }
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.1f MB", mb)
}

@Composable
private fun SettingsSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(Modifier.weight(1f).padding(end = 8.dp)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextPrimary))
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = SwitchDefaults.colors(
                checkedThumbColor = MirrorColors.Canvas,
                checkedTrackColor = MirrorColors.Accent,
            ),
        )
    }
}
