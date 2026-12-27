package com.personal.mirror.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import com.personal.mirror.player.TrackLogic
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.download.DownloadAudioOption
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadProbeResult
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.LiveDownloadMetrics
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle

/** Eases between reported progress values. Read `.value` only in draw/layer lambdas. */
@Composable
private fun rememberSmoothProgress(progress: Float): State<Float> = animateFloatAsState(
    targetValue = progress,
    animationSpec = if (rememberAnimationsEnabled()) tween(450, easing = LinearOutSlowInEasing) else snap(),
    label = "downloadProgress",
)

/** Like ScaleProgressBar, but glides between updates without recomposing on each frame. */
@Composable
fun SmoothDownloadProgressBar(
    progress: Float,
    color: Color,
    trackColor: Color,
    modifier: Modifier = Modifier,
) {
    val shown = rememberSmoothProgress(progress.coerceIn(0f, 1f))
    Box(modifier = modifier.background(trackColor)) {
        Box(
            modifier = Modifier
                .matchParentSize()
                .graphicsLayer {
                    scaleX = shown.value
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .background(color),
        )
    }
}

/**
 * Compact 44dp circular download status/action control used on episode rows and movie headers.
 */
@Composable
fun DownloadStatusButton(
    entry: DownloadEntry?,
    metrics: LiveDownloadMetrics?,
    onStartDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onManage: (DownloadEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = entry?.status
    val clickAction: () -> Unit = {
        when (status) {
            null -> onStartDownload()
            DownloadStatus.DOWNLOADING, DownloadStatus.RESOLVING, DownloadStatus.QUEUED -> onPause()
            DownloadStatus.MUXING -> onManage(entry)
            DownloadStatus.PAUSED, DownloadStatus.WAITING_WIFI, DownloadStatus.WAITING_NETWORK, DownloadStatus.FAILED -> onResume()
            DownloadStatus.COMPLETED -> onManage(entry)
        }
    }

    key(entry?.key) {
        Box(
            modifier = modifier
                .size(44.dp)
                .clip(CircleShape)
                .clickable(onClick = clickAction),
            contentAlignment = Alignment.Center,
        ) {
            // Keyed on the status kind, so progress ticks never restart the fade.
            Crossfade(
                targetState = status to (entry?.needsOtpVerification == true),
                animationSpec = if (rememberAnimationsEnabled()) tween(180) else snap(),
                label = "downloadStatus",
            ) { (status, needsOtp) ->
                Box(modifier = Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                    when {
                        needsOtp -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.AccentMuted)
                                    .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.7f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Key,
                                    contentDescription = "Verify playback to resume",
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }

                        status == null -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.Surface2)
                                    .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Download,
                                    contentDescription = "Download",
                                    tint = MirrorColors.TextPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                        }

                        status == DownloadStatus.QUEUED -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.Surface2)
                                    .border(0.75.dp, MirrorColors.Hairline, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Schedule,
                                    contentDescription = "Queued",
                                    tint = MirrorColors.TextSecondary,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }

                        status == DownloadStatus.RESOLVING -> {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                trackColor = MirrorColors.Surface3,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(32.dp),
                            )
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(14.dp),
                            )
                        }

                        status == DownloadStatus.DOWNLOADING || status == DownloadStatus.MUXING -> {
                            val frac = if (status == DownloadStatus.MUXING && metrics != null && metrics.muxProgressPercent > 0) {
                                0.95f + (metrics.muxProgressPercent / 100f) * 0.05f
                            } else {
                                (entry?.progressFraction ?: 0f).coerceIn(0.03f, 0.99f)
                            }
                            val shown = rememberSmoothProgress(frac)
                            CircularProgressIndicator(
                                progress = { shown.value },
                                color = MirrorColors.Accent,
                                trackColor = MirrorColors.Surface3,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(34.dp),
                            )
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = "Pause download",
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier.size(15.dp),
                            )
                        }

                        status == DownloadStatus.PAUSED -> {
                            val frac = (entry?.progressFraction ?: 0f).coerceIn(0f, 0.99f)
                            CircularProgressIndicator(
                                progress = { frac },
                                color = MirrorColors.TextSecondary,
                                trackColor = MirrorColors.Surface3,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(34.dp),
                            )
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = "Resume download",
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(17.dp),
                            )
                        }

                        status == DownloadStatus.WAITING_WIFI || status == DownloadStatus.WAITING_NETWORK -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.Surface2)
                                    .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.5f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Wifi,
                                    contentDescription = "Waiting for network",
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }

                        status == DownloadStatus.FAILED -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.Danger.copy(alpha = 0.16f))
                                    .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.6f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = "Retry download",
                                    tint = MirrorColors.Danger,
                                    modifier = Modifier.size(17.dp),
                                )
                            }
                        }

                        status == DownloadStatus.COMPLETED -> {
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.AccentMuted)
                                    .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.6f), CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DownloadDone,
                                    contentDescription = "Downloaded",
                                    tint = MirrorColors.Accent,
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

/**
 * Small cinema-amber offline badge shown near titles and cards when media is saved locally.
 */
@Composable
fun DownloadedBadgePill(
    label: String = "Downloaded",
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(MirrorColors.AccentMuted)
            .border(0.5.dp, MirrorColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(6.dp))
            .padding(horizontal = 7.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.DownloadDone,
            contentDescription = null,
            tint = MirrorColors.Accent,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                color = MirrorColors.Accent,
                fontWeight = FontWeight.SemiBold,
            ),
            maxLines = 1,
        )
    }
}

fun downloadStatusInlineSummary(
    entry: DownloadEntry,
    metrics: LiveDownloadMetrics?,
): String {
    if (entry.needsOtpVerification) {
        return DownloadEntry.SESSION_EXPIRED_ERROR
    }
    return when (entry.status) {
        DownloadStatus.QUEUED -> "Queued"
        DownloadStatus.RESOLVING -> "Preparing…"
        DownloadStatus.DOWNLOADING -> {
            val pct = (entry.progressFraction * 100f).toInt().coerceIn(0, 99)
            val spd = DownloadFormatters.formatSpeed(metrics?.bytesPerSecond ?: 0L)
            if (spd.isNotEmpty()) "Downloading $pct% · $spd" else "Downloading $pct%"
        }
        DownloadStatus.MUXING -> {
            val pct = metrics?.muxProgressPercent ?: 0
            if (pct > 0) "Finishing download… $pct%" else "Finishing download…"
        }
        DownloadStatus.PAUSED -> {
            val pct = (entry.progressFraction * 100f).toInt().coerceIn(0, 99)
            if (pct > 0) "Paused · $pct%" else "Paused"
        }
        DownloadStatus.WAITING_WIFI -> "Waiting for Wi-Fi"
        DownloadStatus.WAITING_NETWORK -> "Waiting for network"
        DownloadStatus.FAILED -> friendlyErrorMessage(entry.errorMessage, "Download failed. Try again.")
        DownloadStatus.COMPLETED -> buildString {
            append("Downloaded · ${entry.qualityLabel}")
            if (entry.downloadedBytes > 0L) {
                append(" · ${DownloadFormatters.formatBytes(entry.downloadedBytes)}")
            }
        }
    }
}

/**
 * Compact actionable banner shown whenever one or more downloads paused for an expired playback session.
 * Verifying once resumes all paused downloads automatically.
 */
@Composable
fun SessionExpiredDownloadBanner(
    pausedCount: Int,
    onVerify: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.AccentMuted)
            .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.55f), RoundedCornerShape(10.dp))
            .clickable(onClick = onVerify)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(MirrorColors.Accent.copy(alpha = 0.2f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Key,
                contentDescription = null,
                tint = MirrorColors.Accent,
                modifier = Modifier.size(17.dp),
            )
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = "Verification needed",
                style = MaterialTheme.typography.labelLarge.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
            Text(
                text = if (pausedCount <= 1) {
                    "Verify playback once to resume this download."
                } else {
                    "Verify playback once to resume $pausedCount paused downloads."
                },
                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .background(MirrorColors.Accent)
                .padding(horizontal = 12.dp, vertical = 7.dp),
        ) {
            Text(
                text = "Verify",
                style = MaterialTheme.typography.labelMedium.copy(
                    color = MirrorColors.Canvas,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}

/**
 * Bottom sheet for choosing quality (with estimated sizes) & audio language before downloading
 * a movie, episode, or whole season.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DownloadOptionsBottomSheet(
    title: String,
    subtitle: String,
    episodeCount: Int,
    defaultQualityHeight: Int,
    freeStorageBytes: Long,
    exportToGallery: Boolean,
    /** Languages to preselect; empty selects every language. */
    initialLanguages: List<String> = emptyList(),
    /** The separate version of this anime that can be saved as well ("dubbed", "subtitled"). */
    otherEdition: String? = null,
    probe: suspend () -> Result<DownloadProbeResult>,
    onConfirm: (DownloadSheetChoice) -> Unit,
    onNeedOtp: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var loading by remember { mutableStateOf(true) }
    var probeResult by remember { mutableStateOf<DownloadProbeResult?>(null) }
    var probeError by remember { mutableStateOf<String?>(null) }

    val fallbackHeights = listOf(1080, 720, 480)
    var selectedHeight by remember {
        mutableIntStateOf(if (defaultQualityHeight > 0 && defaultQualityHeight < 9999) defaultQualityHeight else 720)
    }
    var selectedLangs by remember { mutableStateOf(emptySet<String>()) }
    var showAdvanced by remember { mutableStateOf(false) }
    var includeOther by remember { mutableStateOf(false) }
    var rememberDefault by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        loading = true
        probeError = null
        probeResult = null
        val res = probe()
        res.onSuccess { data ->
            probeResult = data
            val heights = data.qualities.map { it.height }.filter { it > 0 }
            if (heights.isNotEmpty()) {
                selectedHeight = when {
                    defaultQualityHeight >= 9999 -> heights.max()
                    defaultQualityHeight in heights -> defaultQualityHeight
                    heights.any { it <= selectedHeight } -> heights.filter { it <= selectedHeight }.max()
                    else -> heights.min()
                }
            } else if (data.qualities.isNotEmpty()) {
                selectedHeight = data.qualities.first().height
            }
            val all = data.audioTracks.map { it.lang }.toSet()
            selectedLangs = all.filter { lang -> initialLanguages.any { TrackLogic.matchesLanguage(lang, "", it) || it == lang } }
                .toSet().ifEmpty { all }
        }.onFailure { err ->
            if (err is com.personal.mirror.data.api.NetMirrorException.NoToken) {
                onDismiss()
                onNeedOtp()
                return@LaunchedEffect
            }
            probeError = err.message
        }
        loading = false
    }

    val languages = probeResult?.audioTracks.orEmpty()
    val audioBytes = languages.filter { it.lang in selectedLangs }.sumOf { it.bytes }
    val multiplier = episodeCount.coerceAtLeast(1) * if (includeOther) 2 else 1
    val totalBytes = probeResult?.qualities?.firstOrNull { it.height == selectedHeight }
        ?.estimatedBytes?.takeIf { it > 0L }?.let { (it + audioBytes) * multiplier } ?: 0L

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
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }

            // Quality selection
            Text("Video quality", style = MaterialTheme.typography.labelSmall)
            if (loading) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.padding(vertical = 8.dp),
                ) {
                    CircularProgressIndicator(
                        color = MirrorColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Text("Checking available qualities & size…", style = MaterialTheme.typography.bodySmall)
                }
            } else {
                val options = probeResult?.qualities?.takeIf { it.isNotEmpty() }
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (options != null) {
                        options.forEach { opt ->
                            val active = opt.height == selectedHeight
                            val bytes = opt.estimatedBytes.takeIf { it > 0L }?.plus(audioBytes) ?: 0L
                            val estLabel = when {
                                bytes <= 0L -> ""
                                episodeCount > 1 -> "${DownloadFormatters.formatBytes(bytes)} each"
                                else -> DownloadFormatters.formatBytes(bytes)
                            }
                            QualityChoiceRow(
                                label = opt.label,
                                detail = estLabel,
                                selected = active,
                                onClick = { selectedHeight = opt.height },
                            )
                        }
                    } else {
                        if (!probeError.isNullOrBlank()) {
                            Text(
                                text = "Couldn’t check qualities. Using default options.",
                                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Danger),
                            )
                        }
                        fallbackHeights.forEach { h ->
                            QualityChoiceRow(
                                label = "${h}p",
                                detail = if (h == 1080) "High clarity" else if (h == 720) "Balanced size" else "Data saver",
                                selected = selectedHeight == h,
                                onClick = { selectedHeight = h },
                            )
                        }
                    }
                }
            }

            if (!loading) {
                val audioSummary = when {
                    probeResult == null -> "All available"
                    languages.isEmpty() -> "Included in the video"
                    selectedLangs.size < languages.size || languages.size <= 3 ->
                        languages.filter { it.lang in selectedLangs }.joinToString(", ") { it.label }
                    else -> "All ${languages.size} languages"
                }
                Text(
                    text = "Audio: $audioSummary" +
                        if (languages.size > 1 && audioBytes > 0L) " · ${DownloadFormatters.formatBytes(audioBytes)}" else "",
                    style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                )
            }

            val separateEdition = otherEdition?.takeIf { !loading && languages.size <= 1 }
            if (languages.size > 1 || separateEdition != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClickLabel = if (showAdvanced) "Collapse" else "Expand") { showAdvanced = !showAdvanced }
                        .heightIn(min = 48.dp),
                ) {
                    Text("Advanced options", style = MaterialTheme.typography.labelLarge)
                    Icon(
                        imageVector = if (showAdvanced) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            if (showAdvanced && languages.size > 1) {
                Column {
                    languages.forEach { track ->
                        val on = track.lang in selectedLangs
                        // A download needs at least one language.
                        val locked = on && selectedLangs.size == 1
                        AdvancedCheckRow(
                            label = track.label,
                            detail = if (track.bytes > 0L) DownloadFormatters.formatBytes(track.bytes) else "",
                            checked = on,
                            enabled = !locked,
                            onChange = { selectedLangs = if (it) selectedLangs + track.lang else selectedLangs - track.lang },
                        )
                    }
                }
            }
            if (showAdvanced && separateEdition != null) {
                AdvancedCheckRow(
                    label = "Also save the $separateEdition version",
                    detail = "About twice the space",
                    checked = includeOther,
                    onChange = { includeOther = it },
                )
            }

            // Subtitle & destination info
            val subCount = probeResult?.subtitleCount ?: 0
            val infoLine = buildString {
                if (exportToGallery) append("Saves MP4 to Movies/Mirror")
                else append("Saves to app storage")
                if (subCount > 0) append(" · Includes $subCount subtitle${if (subCount == 1) "" else "s"}")
                if (freeStorageBytes > 0L) append(" · ${DownloadFormatters.formatBytes(freeStorageBytes)} free")
            }
            Text(
                text = infoLine,
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
            )

            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { rememberDefault = !rememberDefault },
            ) {
                Checkbox(
                    checked = rememberDefault,
                    onCheckedChange = { rememberDefault = it },
                    colors = CheckboxDefaults.colors(
                        checkedColor = MirrorColors.Accent,
                        checkmarkColor = MirrorColors.Canvas,
                    ),
                )
                Text(
                    text = "Set ${if (selectedHeight > 0) "${selectedHeight}p" else "this"} as my default download quality",
                    style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextPrimary),
                )
            }

            Button(
                onClick = {
                    val everything = languages.isEmpty() || selectedLangs.size == languages.size
                    onConfirm(
                        DownloadSheetChoice(
                            qualityHeight = selectedHeight,
                            audioLangs = if (everything) emptyList() else languages.map { it.lang }.filter { it in selectedLangs },
                            languagesKnown = languages.isNotEmpty(),
                            includeOtherEdition = includeOther,
                            rememberQuality = rememberDefault,
                        ),
                    )
                },
                enabled = !loading,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = (if (episodeCount > 1) "Download $episodeCount episodes" else "Download") +
                        if (totalBytes > 0L) " · ${DownloadFormatters.formatBytes(totalBytes)}" else "",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            }
        }
    }
}

/** What the user picked in [DownloadOptionsBottomSheet]. */
data class DownloadSheetChoice(
    val qualityHeight: Int,
    /** Languages to keep; empty keeps every language. */
    val audioLangs: List<String>,
    /** False when languages couldn't be listed, so there is no choice worth remembering. */
    val languagesKnown: Boolean,
    val includeOtherEdition: Boolean,
    val rememberQuality: Boolean,
)

@Composable
private fun AdvancedCheckRow(
    label: String,
    detail: String,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .heightIn(min = 48.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(
                checkedColor = MirrorColors.Accent,
                checkmarkColor = MirrorColors.Canvas,
            ),
            modifier = Modifier.padding(end = 12.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(text = detail, style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle))
    }
}

@Composable
private fun QualityChoiceRow(
    label: String,
    detail: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface2)
            .border(
                0.75.dp,
                if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                RoundedCornerShape(10.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column {
            Text(
                text = label,
                style = MaterialTheme.typography.titleMedium.copy(
                    color = if (selected) MirrorColors.Accent else MirrorColors.TextPrimary,
                ),
            )
            if (detail.isNotBlank()) {
                Text(
                    text = detail,
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                        color = MirrorColors.TextSecondary,
                    ),
                )
            }
        }
        if (selected) {
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Selected",
                tint = MirrorColors.Accent,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/**
 * Action sheet for managing an individual download (play offline, open in VLC/external app,
 * share MP4, pause/resume, verify OTP, or delete).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadItemActionSheet(
    entry: DownloadEntry,
    onDownloadNext: () -> Unit,
    onPlayOffline: () -> Unit,
    onOpenExternal: () -> Unit,
    onShareFile: () -> Unit,
    onOpenDetails: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onVerifyOtp: () -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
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
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            val heading = if (entry.displayEpisodeTag.isNotEmpty()) {
                "${entry.title} · ${entry.displayEpisodeTag}"
            } else {
                entry.title
            }
            Text(
                text = heading,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            val meta = buildString {
                append(entry.qualityLabel)
                if (entry.audioLang.isNotBlank()) append(" · ${entry.audioLang}")
                if (entry.downloadedBytes > 0L) append(" · ${DownloadFormatters.formatBytes(entry.downloadedBytes)}")
                if (entry.status == DownloadStatus.COMPLETED && entry.publicFilePath.isNotBlank()) {
                    append("\n${entry.publicFilePath}")
                }
                if (entry.missingAudio.isNotBlank()) append("\nMissing audio: ${entry.missingAudio}")
            }
            Text(
                text = meta,
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
            )

            Spacer(Modifier.height(8.dp))
            HorizontalDivider(color = MirrorColors.Hairline)
            Spacer(Modifier.height(4.dp))

            when (entry.status) {
                DownloadStatus.COMPLETED -> {
                    SheetActionRow(Icons.Rounded.PlayArrow, "Play Offline in Mirror", MirrorColors.TextPrimary) {
                        onDismiss()
                        onPlayOffline()
                    }
                    if (entry.isMp4) {
                        SheetActionRow(Icons.AutoMirrored.Rounded.OpenInNew, "Open in External Player (VLC / Gallery)", MirrorColors.TextPrimary) {
                            onDismiss()
                            onOpenExternal()
                        }
                        SheetActionRow(Icons.Rounded.Share, "Share Video File", MirrorColors.TextPrimary) {
                            onDismiss()
                            onShareFile()
                        }
                    }
                    SheetActionRow(Icons.Rounded.Info, "View Title Details", MirrorColors.TextSecondary) {
                        onDismiss()
                        onOpenDetails()
                    }
                    SheetActionRow(Icons.Rounded.DeleteOutline, "Delete Download", MirrorColors.Danger) {
                        onDismiss()
                        onDelete()
                    }
                }

                DownloadStatus.DOWNLOADING, DownloadStatus.RESOLVING, DownloadStatus.QUEUED -> {
                    if (entry.status == DownloadStatus.QUEUED) {
                        SheetActionRow(Icons.Rounded.Download, "Download next", MirrorColors.TextPrimary) {
                            onDismiss()
                            onDownloadNext()
                        }
                    }
                    SheetActionRow(Icons.Rounded.Pause, "Pause Download", MirrorColors.TextPrimary) {
                        onDismiss()
                        onPause()
                    }
                    SheetActionRow(Icons.Rounded.Close, "Cancel & Remove", MirrorColors.Danger) {
                        onDismiss()
                        onDelete()
                    }
                }

                DownloadStatus.MUXING -> {
                    SheetActionRow(Icons.Rounded.Info, "Finishing download…", MirrorColors.TextSecondary) {
                        onDismiss()
                    }
                    SheetActionRow(Icons.Rounded.Close, "Cancel & remove", MirrorColors.Danger) {
                        onDismiss()
                        onDelete()
                    }
                }

                DownloadStatus.PAUSED, DownloadStatus.WAITING_WIFI, DownloadStatus.WAITING_NETWORK, DownloadStatus.FAILED -> {
                    if (entry.needsOtpVerification) {
                        SheetActionRow(Icons.Rounded.Key, "Verify playback & resume", MirrorColors.Accent) {
                            onDismiss()
                            onVerifyOtp()
                        }
                    } else {
                        SheetActionRow(Icons.Rounded.PlayArrow, if (entry.status == DownloadStatus.FAILED) "Try again" else "Resume download", MirrorColors.Accent) {
                            onDismiss()
                            onResume()
                        }
                    }
                    SheetActionRow(Icons.Rounded.DeleteOutline, "Cancel & remove", MirrorColors.Danger) {
                        onDismiss()
                        onDelete()
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetActionRow(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(21.dp),
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                color = tint,
                fontWeight = FontWeight.Medium,
            ),
        )
    }
}
