package com.personal.mirror.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.WifiFind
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
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import com.personal.mirror.cast.CastControlAction
import com.personal.mirror.cast.CastPairingPayload
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.cast.CastProtocol
import com.personal.mirror.cast.DiscoveredTv
import com.personal.mirror.cast.MobileCastManager
import com.personal.mirror.cast.SavedTvDevice
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Compact floating mini-bar shown above the bottom navigation bar (and DetailScreen) whenever a
 * paired TV is actively playing, paused, buffering, or reporting an error.
 */
@Composable
fun CastMiniBar(
    tv: SavedTvDevice,
    status: CastPlaybackStatus,
    onTogglePlayPause: () -> Unit,
    onStop: () -> Unit,
    onOpenRemote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val progress = if (status.durationMs > 0L && status.isActive) {
        (status.positionMs.toFloat() / status.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(MirrorColors.Surface2),
    ) {
        if (progress > 0f) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .background(MirrorColors.Surface3),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .height(2.dp)
                        .background(MirrorColors.Accent),
                )
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenRemote)
                .padding(horizontal = 14.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(if (status.isError) MirrorColors.Danger.copy(alpha = 0.2f) else MirrorColors.AccentMuted),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = if (status.isError) MirrorColors.Danger else MirrorColors.Accent,
                    modifier = Modifier.size(18.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = status.title.ifBlank { tv.name },
                    style = MaterialTheme.typography.labelLarge,
                    color = MirrorColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val subtitle = when {
                    status.isError -> status.errorMessage.ifBlank { "${tv.name} · Playback error" }
                    else -> buildString {
                        append(tv.name)
                        if (status.episodeLabel.isNotBlank()) append(" · ${status.episodeLabel}")
                        else if (status.state == CastPlaybackStatus.STATE_BUFFERING) append(" · Buffering…")
                    }
                }
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.isError) MirrorColors.Danger else MirrorColors.Accent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (status.isActive) {
                IconButton(onClick = onTogglePlayPause) {
                    Icon(
                        imageVector = if (status.state == CastPlaybackStatus.STATE_PLAYING) {
                            Icons.Rounded.Pause
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = "Play or Pause TV",
                        tint = MirrorColors.TextPrimary,
                    )
                }
                IconButton(onClick = onStop) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = "Stop TV playback",
                        tint = MirrorColors.TextSecondary,
                    )
                }
            }
        }
    }
}

/**
 * Unified TV Device Picker, 4-digit PIN Pairing, Mini-Remote, and OTP Token Sync sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastControlBottomSheet(
    castManager: MobileCastManager,
    pendingPlay: PlayRequest?,
    initialQrPairing: CastPairingPayload? = null,
    onClearInitialQrPairing: () -> Unit = {},
    onPlaySent: (tvName: String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val discovered by castManager.discoveredTvs.collectAsState()
    val saved by castManager.savedTvs.collectAsState()
    val activeTv by castManager.activeTv.collectAsState()
    val status by castManager.tvStatus.collectAsState()
    val reachable by castManager.reachable.collectAsState()
    val scanning by castManager.isScanning.collectAsState()
    val subnetScanProgress by castManager.subnetScanProgress.collectAsState()
    val lastSubnetScanFound by castManager.lastSubnetScanFound.collectAsState()

    var showDevicePicker by remember {
        mutableStateOf(activeTv == null || pendingPlay != null || initialQrPairing != null)
    }
    LaunchedEffect(activeTv) {
        if (activeTv == null) showDevicePicker = true
    }
    var confirmQrTarget by remember { mutableStateOf(initialQrPairing) }
    var qrPinOverride by remember { mutableStateOf("") }
    var qrPairingBusy by remember { mutableStateOf(false) }
    var qrPairingError by remember { mutableStateOf<String?>(null) }
    var qrScanningBusy by remember { mutableStateOf(false) }

    var pairingTarget by remember { mutableStateOf<DiscoveredTv?>(null) }
    var pinInput by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }

    var showManualIp by remember { mutableStateOf(false) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(CastProtocol.DEFAULT_PORT.toString()) }
    var manualProbing by remember { mutableStateOf(false) }
    var manualError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(initialQrPairing) {
        if (initialQrPairing != null) {
            confirmQrTarget = initialQrPairing
            qrPinOverride = ""
            qrPairingError = null
            pairingTarget = null
            showDevicePicker = true
        }
    }

    fun launchQrScanner() {
        if (qrScanningBusy) return
        qrScanningBusy = true
        val options = GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()
        runCatching {
            GmsBarcodeScanning.getClient(context, options)
                .startScan()
                .addOnSuccessListener { barcode ->
                    qrScanningBusy = false
                    val parsed = CastPairingUri.parse(barcode.rawValue)
                    if (parsed != null) {
                        confirmQrTarget = parsed
                        qrPinOverride = ""
                        qrPairingError = null
                        pairingTarget = null
                        showManualIp = false
                    } else {
                        onToast("That doesn't look like a Mirror TV QR code")
                    }
                }
                .addOnCanceledListener {
                    qrScanningBusy = false
                }
                .addOnFailureListener { err ->
                    qrScanningBusy = false
                    val detail = err.localizedMessage?.takeIf { it.isNotBlank() }
                    onToast(
                        if (detail != null && detail.contains("download", ignoreCase = true)) {
                            "QR scanner is downloading — try again in a moment, or use your camera app"
                        } else {
                            "In-app QR scanner unavailable. Use your phone's camera or enter the TV IP."
                        },
                    )
                }
        }.onFailure {
            qrScanningBusy = false
            onToast("In-app QR scanner unavailable. Use your phone's camera or enter the TV IP.")
        }
    }

    // Scan LAN only while sheet is open
    DisposableEffect(Unit) {
        castManager.startDiscovery()
        onDispose { castManager.stopDiscovery() }
    }

    // Poll TV playback status every 2.5s while remote controls are visible
    LaunchedEffect(activeTv, showDevicePicker) {
        if (activeTv != null && !showDevicePicker) {
            while (isActive) {
                castManager.refreshStatus()
                delay(2_500L)
            }
        }
    }

    fun dispatchPendingPlayIfAny(tv: SavedTvDevice) {
        val req = pendingPlay ?: return
        scope.launch {
            castManager.castPlay(req)
                .onSuccess {
                    onPlaySent(tv.name)
                    showDevicePicker = false
                }
                .onFailure { err ->
                    onToast(err.message ?: "Could not reach ${tv.name}")
                }
        }
    }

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
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            // Sheet header
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (activeTv != null) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                        contentDescription = null,
                        tint = if (activeTv != null) MirrorColors.Accent else MirrorColors.TextPrimary,
                    )
                    Column {
                        Text(
                            text = when {
                                pendingPlay != null && showDevicePicker -> "Play on Mirror TV"
                                activeTv != null && !showDevicePicker -> activeTv!!.name
                                else -> "Connect to Mirror TV"
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (pendingPlay != null && showDevicePicker) {
                            Text(
                                text = pendingPlay.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = MirrorColors.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (activeTv != null) {
                    TextButton(onClick = { showDevicePicker = !showDevicePicker }) {
                        Text(
                            text = if (showDevicePicker) "Remote" else "Switch TV",
                            color = MirrorColors.Accent,
                        )
                    }
                }
            }

            // ACTIVE TV REMOTE VIEW
            if (activeTv != null && !showDevicePicker) {
                val tv = activeTv!!
                fun dispatchControl(
                    action: CastControlAction,
                    positionMs: Long = 0L,
                    deltaMs: Long = 0L,
                    value: String = "",
                ) {
                    scope.launch {
                        castManager.sendControl(action, positionMs, deltaMs, value)
                            .onFailure { err ->
                                onToast(err.message ?: "Could not reach ${tv.name}")
                            }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MirrorColors.Surface2)
                        .border(
                            0.75.dp,
                            if (status.isError) MirrorColors.Danger else MirrorColors.Hairline,
                            RoundedCornerShape(14.dp),
                        )
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = when {
                                    status.isActive -> status.title.ifBlank { "Playing on TV" }
                                    status.state == CastPlaybackStatus.STATE_OTP_REQUIRED -> "TV Login Required"
                                    status.state == CastPlaybackStatus.STATE_ERROR -> status.title.ifBlank { "Playback Error on TV" }
                                    else -> "Ready to cast"
                                },
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                !reachable -> "Not reachable at ${tv.host}:${tv.port} — open Mirror TV"
                                status.isError -> status.errorMessage.ifBlank { "TV failed to play this title" }
                                status.isActive && status.episodeLabel.isNotBlank() -> status.episodeLabel
                                status.isActive -> status.state.replaceFirstChar { it.uppercase() }
                                else -> "${tv.host}:${tv.port} · Pick any title to play on TV"
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (!reachable || status.isError) MirrorColors.Danger else MirrorColors.TextSecondary,
                            )
                        }
                    }

                    if (status.isActive) {
                        var scrubbing by remember { mutableStateOf(false) }
                        var scrubFraction by remember { mutableFloatStateOf(0f) }
                        val liveFraction = if (status.durationMs > 0L) {
                            (status.positionMs.toFloat() / status.durationMs.toFloat()).coerceIn(0f, 1f)
                        } else {
                            0f
                        }

                        if (status.durationMs > 0L) {
                            Column {
                                Slider(
                                    value = if (scrubbing) scrubFraction else liveFraction,
                                    onValueChange = {
                                        scrubbing = true
                                        scrubFraction = it
                                    },
                                    onValueChangeFinished = {
                                        val targetMs = (scrubFraction * status.durationMs).toLong()
                                        scrubbing = false
                                        dispatchControl(CastControlAction.SEEK, positionMs = targetMs)
                                    },
                                    colors = SliderDefaults.colors(
                                        thumbColor = MirrorColors.Accent,
                                        activeTrackColor = MirrorColors.Accent,
                                        inactiveTrackColor = MirrorColors.Surface3,
                                    ),
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    val shownMs = if (scrubbing) (scrubFraction * status.durationMs).toLong() else status.positionMs
                                    Text(
                                        TrackLogic.formatTimeMs(shownMs),
                                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                                    )
                                    Text(
                                        TrackLogic.formatTimeMs(status.durationMs),
                                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                                    )
                                }
                            }
                        }

                        // Remote transport buttons
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = { dispatchControl(CastControlAction.SEEK_DELTA, deltaMs = -10_000L) },
                            ) {
                                Icon(Icons.Rounded.Replay10, contentDescription = "Back 10s", tint = MirrorColors.TextPrimary)
                            }

                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.ActionPrimaryBg)
                                    .clickable { dispatchControl(CastControlAction.TOGGLE_PLAY_PAUSE) },
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = if (status.state == CastPlaybackStatus.STATE_PLAYING) {
                                        Icons.Rounded.Pause
                                    } else {
                                        Icons.Rounded.PlayArrow
                                    },
                                    contentDescription = "Play/Pause",
                                    tint = MirrorColors.ActionPrimaryFg,
                                    modifier = Modifier.size(28.dp),
                                )
                            }

                            IconButton(
                                onClick = { dispatchControl(CastControlAction.SEEK_DELTA, deltaMs = 10_000L) },
                            ) {
                                Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10s", tint = MirrorColors.TextPrimary)
                            }

                            if (status.hasNext) {
                                IconButton(
                                    onClick = { dispatchControl(CastControlAction.NEXT) },
                                ) {
                                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next Episode", tint = MirrorColors.TextPrimary)
                                }
                            }

                            IconButton(
                                onClick = { dispatchControl(CastControlAction.STOP) },
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = MirrorColors.Danger)
                            }
                        }

                        // Remote Audio / Subtitles / Quality controls
                        HorizontalDivider(color = MirrorColors.Hairline)

                        // Quality cap row
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text("Quality", style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextSecondary)
                            Row(
                                modifier = Modifier.horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf(0 to "Auto", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (h, label) ->
                                    RemoteChoiceChip(
                                        label = label,
                                        selected = status.maxHeight == h,
                                        onClick = { dispatchControl(CastControlAction.SET_QUALITY, value = h.toString()) },
                                    )
                                }
                            }
                        }

                        if (status.audioTracks.size > 1) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Audio", style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextSecondary)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    status.audioTracks.forEach { track ->
                                        RemoteChoiceChip(
                                            label = track.label,
                                            selected = track.selected,
                                            onClick = { dispatchControl(CastControlAction.SET_AUDIO, value = track.id) },
                                        )
                                    }
                                }
                            }
                        }

                        if (status.subtitleTracks.isNotEmpty()) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Subtitles", style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextSecondary)
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    RemoteChoiceChip(
                                        label = "Off",
                                        selected = status.activeSubtitleId.isBlank(),
                                        onClick = { dispatchControl(CastControlAction.SET_SUBTITLE, value = "off") },
                                    )
                                    status.subtitleTracks.forEach { sub ->
                                        RemoteChoiceChip(
                                            label = sub.label,
                                            selected = sub.id == status.activeSubtitleId,
                                            onClick = { dispatchControl(CastControlAction.SET_SUBTITLE, value = sub.id) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Quick actions: Sync OTP token & Disconnect
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = {
                            scope.launch {
                                castManager.syncTokenToTv()
                                    .onSuccess { onToast("Login token synced to ${tv.name}") }
                                    .onFailure { onToast(it.message ?: "Failed to sync token") }
                            }
                        },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Key,
                            contentDescription = null,
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Sync Login Token", color = MirrorColors.TextPrimary, maxLines = 1)
                    }

                    OutlinedButton(
                        onClick = {
                            castManager.disconnectTv()
                            showDevicePicker = true
                        },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.LinkOff,
                            contentDescription = null,
                            tint = MirrorColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("Disconnect", color = MirrorColors.TextSecondary)
                    }
                }
            } else {
                // DEVICE DISCOVERY & PAIRING VIEW

                // 1-Tap QR / Deep-Link Confirmation Card
                confirmQrTarget?.let { target ->
                    val hasValidPin = target.pin.length == 4
                    val effectivePin = if (hasValidPin && qrPinOverride.isEmpty()) target.pin else qrPinOverride
                    val needsManualPin = !hasValidPin || (qrPairingError?.contains("PIN", ignoreCase = true) == true)

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MirrorColors.Surface2)
                            .border(1.dp, MirrorColors.Accent, RoundedCornerShape(14.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.AccentMuted),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.QrCode2,
                                    contentDescription = null,
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(22.dp),
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Confirm TV Pairing",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MirrorColors.TextPrimary,
                                )
                                Text(
                                    text = "${target.deviceName} · ${target.primaryHost}:${target.port}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MirrorColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }

                        if (!needsManualPin) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MirrorColors.Surface3)
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = null,
                                    tint = MirrorColors.Accent,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = if (target.hosts.size > 1) {
                                        "PIN included · ${target.hosts.size} TV addresses ready"
                                    } else {
                                        "PIN included · Ready for 1-tap pairing"
                                    },
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MirrorColors.TextPrimary,
                                )
                            }
                        } else {
                            OutlinedTextField(
                                value = qrPinOverride,
                                onValueChange = { raw ->
                                    qrPinOverride = raw.filter { it.isDigit() }.take(4)
                                    qrPairingError = null
                                },
                                label = { Text("Enter 4-digit PIN on TV") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = MirrorColors.Accent,
                                    unfocusedBorderColor = MirrorColors.Hairline,
                                    focusedTextColor = MirrorColors.TextPrimary,
                                    unfocusedTextColor = MirrorColors.TextPrimary,
                                ),
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }

                        if (!qrPairingError.isNullOrBlank()) {
                            Text(
                                text = qrPairingError!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MirrorColors.Danger,
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = {
                                    qrPairingBusy = true
                                    qrPairingError = null
                                    scope.launch {
                                        castManager.pairFromPayload(
                                            payload = target,
                                            pinOverride = if (qrPinOverride.isNotEmpty()) qrPinOverride else null,
                                        )
                                            .onSuccess { savedTv ->
                                                confirmQrTarget = null
                                                qrPinOverride = ""
                                                onClearInitialQrPairing()
                                                onToast("Paired with ${savedTv.name}")
                                                if (pendingPlay != null) {
                                                    dispatchPendingPlayIfAny(savedTv)
                                                } else {
                                                    showDevicePicker = false
                                                }
                                            }
                                            .onFailure { err ->
                                                qrPairingError = err.message ?: "Could not pair with ${target.deviceName}"
                                            }
                                        qrPairingBusy = false
                                    }
                                },
                                enabled = !qrPairingBusy && effectivePin.length == 4,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                modifier = Modifier.weight(1f),
                            ) {
                                if (qrPairingBusy) {
                                    CircularProgressIndicator(
                                        color = MirrorColors.ActionPrimaryFg,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "Pairing…",
                                        color = MirrorColors.ActionPrimaryFg,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                } else {
                                    Text(
                                        text = "Pair TV",
                                        color = MirrorColors.ActionPrimaryFg,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                    )
                                }
                            }
                            TextButton(
                                onClick = {
                                    confirmQrTarget = null
                                    qrPinOverride = ""
                                    qrPairingError = null
                                    onClearInitialQrPairing()
                                },
                                enabled = !qrPairingBusy,
                            ) {
                                Text("Cancel", color = MirrorColors.TextSecondary)
                            }
                        }
                    }
                }

                // Inline 4-digit PIN prompt when pairing a newly selected TV
                pairingTarget?.let { target ->
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(MirrorColors.Surface2)
                            .border(1.dp, MirrorColors.Accent, RoundedCornerShape(14.dp))
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = "Pair with ${target.name}",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Open Phone Remote on Mirror TV and enter the 4-digit PIN shown on screen.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        OutlinedTextField(
                            value = pinInput,
                            onValueChange = { raw ->
                                pinInput = raw.filter { it.isDigit() }.take(4)
                                pairingError = null
                            },
                            label = { Text("4-digit PIN") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = MirrorColors.Accent,
                                unfocusedBorderColor = MirrorColors.Hairline,
                                focusedTextColor = MirrorColors.TextPrimary,
                                unfocusedTextColor = MirrorColors.TextPrimary,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        if (!pairingError.isNullOrBlank()) {
                            Text(pairingError!!, style = MaterialTheme.typography.bodySmall, color = MirrorColors.Danger)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(
                                onClick = {
                                    pairingBusy = true
                                    pairingError = null
                                    scope.launch {
                                        castManager.pairTv(target.host, target.port, pinInput)
                                            .onSuccess { savedTv ->
                                                pairingTarget = null
                                                pinInput = ""
                                                onToast("Paired with ${savedTv.name}")
                                                if (pendingPlay != null) {
                                                    dispatchPendingPlayIfAny(savedTv)
                                                } else {
                                                    showDevicePicker = false
                                                }
                                            }
                                            .onFailure { err ->
                                                pairingError = err.message ?: "Pairing failed"
                                            }
                                        pairingBusy = false
                                    }
                                },
                                enabled = pinInput.length == 4 && !pairingBusy,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                modifier = Modifier.weight(1f),
                            ) {
                                Text(
                                    text = if (pairingBusy) "Pairing…" else "Pair TV",
                                    color = MirrorColors.ActionPrimaryFg,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                            TextButton(onClick = {
                                pairingTarget = null
                                pinInput = ""
                                pairingError = null
                            }) {
                                Text("Cancel", color = MirrorColors.TextSecondary)
                            }
                        }
                    }
                }

                // Primary instant-connect CTA: Scan QR Code
                if (confirmQrTarget == null && pairingTarget == null) {
                    Button(
                        onClick = { launchQrScanner() },
                        enabled = !qrScanningBusy,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MirrorColors.ActionPrimaryBg,
                            contentColor = MirrorColors.ActionPrimaryFg,
                        ),
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCodeScanner,
                            contentDescription = null,
                            tint = MirrorColors.ActionPrimaryFg,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = if (qrScanningBusy) "Opening Scanner…" else "Scan TV QR Code",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MirrorColors.ActionPrimaryFg,
                                fontWeight = FontWeight.SemiBold,
                            ),
                        )
                    }
                }

                // Nearby TVs discovered via NSD, UDP broadcast, or Wi-Fi subnet scan
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Nearby Mirror TVs", style = MaterialTheme.typography.labelLarge)
                    if (scanning || subnetScanProgress != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                            Text("Searching…", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (discovered.isEmpty()) {
                    Text(
                        text = "Open Mirror TV on the same Wi-Fi, or scan its QR code above.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.TextTertiary,
                    )
                } else {
                    discovered.forEach { tv ->
                        val existing = saved.firstOrNull { it.deviceId == tv.deviceId }
                        TvRowItem(
                            name = tv.name,
                            subtitle = if (existing != null) "Paired · ${tv.host}:${tv.port}" else "Tap to pair · ${tv.host}:${tv.port}",
                            isSelected = activeTv?.deviceId == tv.deviceId,
                            onClick = {
                                if (existing != null) {
                                    castManager.selectSavedTv(existing)
                                    if (pendingPlay != null) {
                                        dispatchPendingPlayIfAny(existing)
                                    } else {
                                        showDevicePicker = false
                                    }
                                } else {
                                    confirmQrTarget = null
                                    pairingTarget = tv
                                    pinInput = ""
                                    pairingError = null
                                }
                            },
                        )
                    }
                }

                // Saved TVs not currently in discovery results
                val extraSaved = saved.filter { s -> discovered.none { it.deviceId == s.deviceId } }
                if (extraSaved.isNotEmpty()) {
                    HorizontalDivider(color = MirrorColors.Hairline)
                    Text("Paired TVs", style = MaterialTheme.typography.labelLarge)
                    extraSaved.forEach { tv ->
                        TvRowItem(
                            name = tv.name,
                            subtitle = "${tv.host}:${tv.port}",
                            isSelected = activeTv?.deviceId == tv.deviceId,
                            onForget = { castManager.forgetTv(tv.deviceId) },
                            onClick = {
                                castManager.selectSavedTv(tv)
                                if (pendingPlay != null) {
                                    dispatchPendingPlayIfAny(tv)
                                } else {
                                    showDevicePicker = false
                                }
                            },
                        )
                    }
                }

                // Fallback tools: Deep Wi-Fi Subnet Scan + Manual IP
                HorizontalDivider(color = MirrorColors.Hairline)

                val scanProgress = subnetScanProgress
                if (scanProgress != null) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MirrorColors.Surface2)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "Scanning Wi-Fi network… ${(scanProgress * 100).toInt()}%",
                                style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                                color = MirrorColors.TextPrimary,
                            )
                            TextButton(
                                onClick = { castManager.stopSubnetScan() },
                                modifier = Modifier.height(30.dp),
                            ) {
                                Text("Stop", color = MirrorColors.Accent, style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        LinearProgressIndicator(
                            progress = { scanProgress.coerceIn(0f, 1f) },
                            color = MirrorColors.Accent,
                            trackColor = MirrorColors.Surface3,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = { castManager.startSubnetScan() },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.WifiFind,
                                contentDescription = null,
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("Scan Wi-Fi", color = MirrorColors.TextPrimary, maxLines = 1)
                        }
                        OutlinedButton(
                            onClick = { showManualIp = !showManualIp },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Edit,
                                contentDescription = null,
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(17.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = if (showManualIp) "Hide IP" else "Manual IP",
                                color = MirrorColors.TextPrimary,
                                maxLines = 1,
                            )
                        }
                    }

                    if (lastSubnetScanFound == 0 && discovered.isEmpty()) {
                        Text(
                            text = "Wi-Fi scan finished — no TV responded. Try Scan TV QR Code or Manual IP.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextTertiary,
                        )
                    }
                }

                if (showManualIp) {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Manual TV Address", style = MaterialTheme.typography.labelLarge)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = manualHost,
                                onValueChange = { manualHost = it; manualError = null },
                                label = { Text("TV IP (e.g. 192.168.1.42)") },
                                singleLine = true,
                                modifier = Modifier.weight(2f),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = MirrorColors.Accent,
                                    unfocusedBorderColor = MirrorColors.Hairline,
                                    focusedTextColor = MirrorColors.TextPrimary,
                                    unfocusedTextColor = MirrorColors.TextPrimary,
                                ),
                            )
                            OutlinedTextField(
                                value = manualPort,
                                onValueChange = { manualPort = it.filter { c -> c.isDigit() }.take(5) },
                                label = { Text("Port") },
                                singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedBorderColor = MirrorColors.Accent,
                                    unfocusedBorderColor = MirrorColors.Hairline,
                                    focusedTextColor = MirrorColors.TextPrimary,
                                    unfocusedTextColor = MirrorColors.TextPrimary,
                                ),
                            )
                        }
                        if (!manualError.isNullOrBlank()) {
                            Text(manualError!!, style = MaterialTheme.typography.bodySmall, color = MirrorColors.Danger)
                        }
                        Button(
                            onClick = {
                                val host = manualHost.trim()
                                val port = manualPort.toIntOrNull() ?: CastProtocol.DEFAULT_PORT
                                if (host.isBlank()) {
                                    manualError = "Enter the TV's IP address"
                                    return@Button
                                }
                                manualProbing = true
                                manualError = null
                                scope.launch {
                                    castManager.probeTv(host, port)
                                        .onSuccess { info ->
                                            val updatedSaved = castManager.findSavedById(info.deviceId)
                                            if (updatedSaved != null && info.paired) {
                                                castManager.selectSavedTv(updatedSaved)
                                                if (pendingPlay != null) dispatchPendingPlayIfAny(updatedSaved) else showDevicePicker = false
                                            } else {
                                                pairingTarget = DiscoveredTv(
                                                    deviceId = info.deviceId.ifBlank { "$host:$port" },
                                                    name = info.deviceName.ifBlank { "Mirror TV" },
                                                    host = host,
                                                    port = port,
                                                    isManual = true,
                                                )
                                                pinInput = ""
                                                pairingError = null
                                            }
                                        }
                                        .onFailure { err ->
                                            manualError = err.message ?: "Could not reach TV at $host:$port"
                                        }
                                    manualProbing = false
                                }
                            },
                            enabled = !manualProbing,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.Surface3,
                                contentColor = MirrorColors.TextPrimary,
                            ),
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = if (manualProbing) "Connecting…" else "Connect to TV",
                                color = MirrorColors.TextPrimary,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteChoiceChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface3)
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                shape = RoundedCornerShape(16.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (selected) MirrorColors.Accent else MirrorColors.TextPrimary,
            maxLines = 1,
        )
    }
}

@Composable
private fun TvRowItem(
    name: String,
    subtitle: String,
    isSelected: Boolean,
    onForget: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) MirrorColors.AccentMuted else MirrorColors.Surface2)
            .border(
                width = 0.75.dp,
                color = if (isSelected) MirrorColors.Accent else MirrorColors.Hairline,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(
            imageVector = Icons.Rounded.Tv,
            contentDescription = null,
            tint = if (isSelected) MirrorColors.Accent else MirrorColors.TextSecondary,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = name,
                style = MaterialTheme.typography.labelLarge,
                color = MirrorColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (onForget != null) {
            IconButton(onClick = onForget, modifier = Modifier.size(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "Forget TV",
                    tint = MirrorColors.TextTertiary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
