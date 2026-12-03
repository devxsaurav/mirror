package com.personal.mirror.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.cast.CastControlAction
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
 * Compact floating mini-bar shown above the bottom navigation bar whenever a paired TV
 * is actively playing or paused, giving one-tap play/pause and remote sheet access.
 */
@Composable
fun CastMiniBar(
    tv: SavedTvDevice,
    status: CastPlaybackStatus,
    onTogglePlayPause: () -> Unit,
    onOpenRemote: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MirrorColors.Surface2)
            .clickable(onClick = onOpenRemote)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(MirrorColors.AccentMuted),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = MirrorColors.Accent,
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
            val subtitle = buildString {
                append(tv.name)
                if (status.episodeLabel.isNotBlank()) append(" · ${status.episodeLabel}")
                else if (status.state == CastPlaybackStatus.STATE_BUFFERING) append(" · Buffering…")
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.Accent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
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
    onPlaySent: (tvName: String) -> Unit,
    onToast: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val discovered by castManager.discoveredTvs.collectAsState()
    val saved by castManager.savedTvs.collectAsState()
    val activeTv by castManager.activeTv.collectAsState()
    val status by castManager.tvStatus.collectAsState()
    val reachable by castManager.reachable.collectAsState()
    val scanning by castManager.isScanning.collectAsState()

    var showDevicePicker by remember(activeTv, pendingPlay) {
        mutableStateOf(activeTv == null || pendingPlay != null)
    }
    var pairingTarget by remember { mutableStateOf<DiscoveredTv?>(null) }
    var pinInput by remember { mutableStateOf("") }
    var pairingBusy by remember { mutableStateOf(false) }
    var pairingError by remember { mutableStateOf<String?>(null) }

    var showManualIp by remember { mutableStateOf(false) }
    var manualHost by remember { mutableStateOf("") }
    var manualPort by remember { mutableStateOf(CastProtocol.DEFAULT_PORT.toString()) }
    var manualProbing by remember { mutableStateOf(false) }
    var manualError by remember { mutableStateOf<String?>(null) }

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
                                pendingPlay != null -> "Play on Mirror TV"
                                activeTv != null && !showDevicePicker -> activeTv!!.name
                                else -> "Connect to Mirror TV"
                            },
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (pendingPlay != null) {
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MirrorColors.Surface2)
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(14.dp))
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
                                text = if (status.isActive) status.title.ifBlank { "Playing on TV" } else "Ready to cast",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val sub = when {
                                !reachable -> "Not reachable at ${tv.host}:${tv.port} — open Mirror TV"
                                status.episodeLabel.isNotBlank() -> status.episodeLabel
                                status.isActive -> status.state.replaceFirstChar { it.uppercase() }
                                else -> "${tv.host}:${tv.port} · Pick any title to play on TV"
                            }
                            Text(
                                text = sub,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (!reachable) MirrorColors.Danger else MirrorColors.TextSecondary,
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
                                        scope.launch {
                                            castManager.sendControl(CastControlAction.SEEK, positionMs = targetMs)
                                        }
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
                                onClick = {
                                    scope.launch { castManager.sendControl(CastControlAction.SEEK_DELTA, deltaMs = -10_000L) }
                                },
                            ) {
                                Icon(Icons.Rounded.Replay10, contentDescription = "Back 10s", tint = MirrorColors.TextPrimary)
                            }

                            Box(
                                modifier = Modifier
                                    .size(52.dp)
                                    .clip(CircleShape)
                                    .background(MirrorColors.ActionPrimaryBg)
                                    .clickable {
                                        scope.launch { castManager.sendControl(CastControlAction.TOGGLE_PLAY_PAUSE) }
                                    },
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
                                onClick = {
                                    scope.launch { castManager.sendControl(CastControlAction.SEEK_DELTA, deltaMs = 10_000L) }
                                },
                            ) {
                                Icon(Icons.Rounded.Forward10, contentDescription = "Forward 10s", tint = MirrorColors.TextPrimary)
                            }

                            if (status.hasNext) {
                                IconButton(
                                    onClick = {
                                        scope.launch { castManager.sendControl(CastControlAction.NEXT) }
                                    },
                                ) {
                                    Icon(Icons.Rounded.SkipNext, contentDescription = "Next Episode", tint = MirrorColors.TextPrimary)
                                }
                            }

                            IconButton(
                                onClick = {
                                    scope.launch { castManager.sendControl(CastControlAction.STOP) }
                                },
                            ) {
                                Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = MirrorColors.Danger)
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
                                Text(if (pairingBusy) "Pairing…" else "Pair TV")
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

                // Nearby TVs discovered via NSD
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Nearby Mirror TVs", style = MaterialTheme.typography.labelLarge)
                    if (scanning) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                            Text("Scanning Wi-Fi…", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }

                if (discovered.isEmpty()) {
                    Text(
                        text = "No TVs found yet. Make sure Mirror TV is open on the same Wi-Fi network, or connect by IP below.",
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
                                    pairingTarget = tv
                                    pinInput = ""
                                    pairingError = null
                                }
                            },
                        )
                    }
                }

                // Saved TVs not currently in NSD results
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

                // Manual IP fallback
                HorizontalDivider(color = MirrorColors.Hairline)
                if (!showManualIp) {
                    TextButton(
                        onClick = { showManualIp = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Connect manually by TV IP address", color = MirrorColors.TextSecondary)
                    }
                } else {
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
                                            val existing = saved.firstOrNull { it.deviceId == info.deviceId }
                                            if (existing != null && info.paired) {
                                                castManager.selectSavedTv(existing.copy(host = host, port = port))
                                                if (pendingPlay != null) dispatchPendingPlayIfAny(existing) else showDevicePicker = false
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
                            Text(if (manualProbing) "Connecting…" else "Connect to TV")
                        }
                    }
                }
            }
        }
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
