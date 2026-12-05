package com.personal.mirror.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Audiotrack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Dialpad
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.LinkOff
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SwapHoriz
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.WifiFind
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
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
import com.personal.mirror.cast.TvCastClient
import com.personal.mirror.cast.TvTokenSyncState
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

private val MirrorEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val ArtworkInsetBorder = Color(0x1AFFFFFF)

private sealed interface CastSheetRoute {
    data object Remote : CastSheetRoute
    data class RemoteTracks(val tab: RemoteTrackTab) : CastSheetRoute
    data object DevicePicker : CastSheetRoute
    data class PinEntry(val tv: DiscoveredTv) : CastSheetRoute
    data class QrConfirm(val payload: CastPairingPayload) : CastSheetRoute
    data object ManualIp : CastSheetRoute
}

private enum class RemoteTrackTab(val label: String) {
    AUDIO("Audio"),
    SUBTITLES("Subtitles"),
    QUALITY("Quality"),
}

/**
 * Compact Now-Playing bar docked above the bottom navigation bar (and DetailScreen) whenever
 * a paired TV is playing, paused, buffering, syncing session, or needs sign-in/recovery.
 *
 * Intentionally excludes a Stop button on the compact bar to prevent accidental kills while
 * tapping Play/Pause — tapping the bar opens the full TV Controller where Stop is safely isolated.
 */
@Composable
fun CastMiniBar(
    tv: SavedTvDevice,
    status: CastPlaybackStatus,
    tokenSyncState: TvTokenSyncState = TvTokenSyncState.IDLE,
    onTogglePlayPause: () -> Unit,
    onOpenRemote: () -> Unit,
    onUnlockTv: (() -> Unit)? = null,
    onDismissError: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    var displayPositionMs by remember(status.contentId, status.positionMs) {
        mutableLongStateOf(status.positionMs)
    }
    LaunchedEffect(status.contentId, status.positionMs, status.state, status.durationMs) {
        displayPositionMs = status.positionMs
        if (status.state == CastPlaybackStatus.STATE_PLAYING && status.durationMs > 0L) {
            while (isActive && displayPositionMs < status.durationMs) {
                delay(1_000L)
                displayPositionMs = (displayPositionMs + 1_000L).coerceAtMost(status.durationMs)
            }
        }
    }

    val progress = if (status.durationMs > 0L && status.isActive) {
        (displayPositionMs.toFloat() / status.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }

    val isAutoSyncing = status.state == CastPlaybackStatus.STATE_OTP_REQUIRED &&
        tokenSyncState == TvTokenSyncState.AUTO_SYNCING
    val needsPhoneSignIn = status.state == CastPlaybackStatus.STATE_OTP_REQUIRED && !isAutoSyncing
    val isHardError = status.state == CastPlaybackStatus.STATE_ERROR
    val artworkUrl = status.backdrop.ifBlank { status.poster }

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
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Compact artwork thumbnail (falls back cleanly to TV icon)
            CastArtworkThumb(
                imageUrl = artworkUrl,
                isError = isHardError,
                width = 48.dp,
                height = 34.dp,
                cornerRadius = 7.dp,
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val titleText = when {
                    isAutoSyncing -> "Unlocking ${tv.name}…"
                    needsPhoneSignIn -> "Sign in to watch on ${tv.name}"
                    else -> status.title.ifBlank { tv.name }
                }
                Text(
                    text = titleText,
                    style = MaterialTheme.typography.labelLarge,
                    color = MirrorColors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (status.isActive) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(
                                    if (status.state == CastPlaybackStatus.STATE_PAUSED) {
                                        MirrorColors.TextTertiary
                                    } else {
                                        MirrorColors.Accent
                                    },
                                ),
                        )
                    }
                    val subtitle = when {
                        isAutoSyncing -> "Syncing your session automatically"
                        needsPhoneSignIn -> "Verify once on your phone"
                        isHardError -> status.errorMessage.ifBlank { "${tv.name} · Playback failed" }
                        status.state == CastPlaybackStatus.STATE_BUFFERING -> "${tv.name} · Buffering…"
                        status.state == CastPlaybackStatus.STATE_PAUSED -> buildString {
                            append(tv.name)
                            if (status.episodeLabel.isNotBlank()) append(" · ${status.episodeLabel}")
                            append(" · Paused")
                        }
                        else -> buildString {
                            append(tv.name)
                            if (status.episodeLabel.isNotBlank()) append(" · ${status.episodeLabel}")
                        }
                    }
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            isHardError -> MirrorColors.Danger
                            isAutoSyncing || needsPhoneSignIn -> MirrorColors.Accent
                            else -> MirrorColors.TextSecondary
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            when {
                isAutoSyncing -> {
                    CircularProgressIndicator(
                        color = MirrorColors.Accent,
                        strokeWidth = 2.dp,
                        modifier = Modifier
                            .padding(end = 6.dp)
                            .size(18.dp),
                    )
                }

                needsPhoneSignIn -> {
                    if (onUnlockTv != null) {
                        Box(
                            modifier = Modifier
                                .defaultMinSize(minHeight = 36.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(MirrorColors.ActionPrimaryBg)
                                .clickable(role = Role.Button, onClick = onUnlockTv)
                                .padding(horizontal = 12.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Sign in",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    color = MirrorColors.ActionPrimaryFg,
                                    fontWeight = FontWeight.SemiBold,
                                ),
                            )
                        }
                    }
                    if (onDismissError != null) {
                        IconButton(
                            onClick = onDismissError,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss sign-in prompt",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                isHardError -> {
                    if (onDismissError != null) {
                        IconButton(
                            onClick = onDismissError,
                            modifier = Modifier.size(44.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss TV error",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }

                status.isActive -> {
                    val isPlaying = status.state == CastPlaybackStatus.STATE_PLAYING
                    val isBuffering = status.state == CastPlaybackStatus.STATE_BUFFERING
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.Surface3)
                            .clickable(role = Role.Button, onClick = onTogglePlayPause)
                            .semantics {
                                contentDescription = if (isPlaying) "Pause ${tv.name}" else "Play on ${tv.name}"
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = MirrorColors.TextPrimary,
                                modifier = Modifier
                                    .size(22.dp)
                                    .offset(x = if (isPlaying) 0.dp else 1.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Unified TV Controller & Pairing Bottom Sheet.
 *
 * Uses focused single-task sub-views via AnimatedContent:
 * - Remote: cinema playback controller (scrubber, centered transport deck, 3-tile stream dock)
 * - RemoteTracks: clean vertical selector for Audio / Subtitles / Quality (zero pill clouds)
 * - DevicePicker: QR hero + unified "Your TVs" / "Nearby TVs" + quiet fallback tools
 * - PinEntry: 4-digit obsidian PIN cells matching Mirror TV, with auto-submit on 4th digit
 * - QrConfirm: clean 1-tap pairing confirmation card
 * - ManualIp: focused IP:port entry with keyboard action support
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastControlBottomSheet(
    castManager: MobileCastManager,
    pendingPlay: PlayRequest?,
    initialQrPairing: CastPairingPayload? = null,
    onClearInitialQrPairing: () -> Unit = {},
    initialErrorMessage: String? = null,
    onClearInitialError: () -> Unit = {},
    onNeedMobileOtp: () -> Unit = {},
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
    val tokenSyncState by castManager.tokenSyncState.collectAsState()

    var route by remember {
        mutableStateOf<CastSheetRoute>(
            when {
                initialQrPairing != null -> CastSheetRoute.QrConfirm(initialQrPairing)
                activeTv == null || pendingPlay != null -> CastSheetRoute.DevicePicker
                else -> CastSheetRoute.Remote
            },
        )
    }

    var sheetErrorBanner by remember(initialErrorMessage) { mutableStateOf(initialErrorMessage) }
    var qrScanningBusy by remember { mutableStateOf(false) }

    LaunchedEffect(activeTv) {
        if (activeTv == null && (route is CastSheetRoute.Remote || route is CastSheetRoute.RemoteTracks)) {
            route = CastSheetRoute.DevicePicker
        }
    }

    LaunchedEffect(initialQrPairing) {
        if (initialQrPairing != null) {
            route = CastSheetRoute.QrConfirm(initialQrPairing)
        }
    }

    val isPickerFamily = route is CastSheetRoute.DevicePicker ||
        route is CastSheetRoute.PinEntry ||
        route is CastSheetRoute.QrConfirm ||
        route is CastSheetRoute.ManualIp

    // Run LAN discovery (NSD + UDP) only while pairing/picking devices.
    DisposableEffect(isPickerFamily) {
        if (isPickerFamily) {
            castManager.startDiscovery()
        } else {
            castManager.stopDiscovery()
        }
        onDispose { castManager.stopDiscovery() }
    }

    // Pause MainActivity's 4s poll while this sheet polls at 2.5s.
    val remoteVisible = activeTv != null && !isPickerFamily
    DisposableEffect(remoteVisible) {
        castManager.setRemoteSheetActive(remoteVisible)
        onDispose { castManager.setRemoteSheetActive(false) }
    }

    LaunchedEffect(activeTv, remoteVisible) {
        if (activeTv != null && remoteVisible) {
            while (isActive) {
                castManager.refreshStatus()
                delay(2_500L)
            }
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
                        route = CastSheetRoute.QrConfirm(parsed)
                    } else {
                        onToast("Not a Mirror TV QR code")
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
                            "QR scanner is downloading — try again shortly, or use your camera app"
                        } else {
                            "QR scanner unavailable — use your phone's camera or enter the TV IP"
                        },
                    )
                }
        }.onFailure {
            qrScanningBusy = false
            onToast("QR scanner unavailable — use your phone's camera or enter the TV IP")
        }
    }

    fun dispatchPendingPlayIfAny(tv: SavedTvDevice) {
        val req = pendingPlay ?: return
        scope.launch {
            castManager.castPlay(req)
                .onSuccess {
                    sheetErrorBanner = null
                    onClearInitialError()
                    onPlaySent(tv.name)
                    route = CastSheetRoute.Remote
                }
                .onFailure { err ->
                    val msg = err.message ?: "Could not reach ${tv.name}"
                    sheetErrorBanner = msg
                    onToast(msg)
                }
        }
    }

    fun handleUnlockTv(tv: SavedTvDevice) {
        // If auto-sync already proved the phone's token is missing or expired, go straight to OTP sign-in!
        if (tokenSyncState == TvTokenSyncState.NEEDS_PHONE_OTP) {
            onNeedMobileOtp()
            return
        }
        scope.launch {
            castManager.syncTokenToTv()
                .onSuccess {
                    delay(450L)
                    castManager.refreshStatus()
                    if (castManager.tvStatus.value.state == CastPlaybackStatus.STATE_OTP_REQUIRED) {
                        onNeedMobileOtp()
                    } else {
                        onToast("Unlocked ${tv.name}")
                    }
                }
                .onFailure {
                    onNeedMobileOtp()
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
                .navigationBarsPadding()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (!sheetErrorBanner.isNullOrBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MirrorColors.DangerMuted)
                        .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.5f), RoundedCornerShape(12.dp))
                        .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = sheetErrorBanner!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.Danger,
                        modifier = Modifier.weight(1f),
                    )
                    IconButton(
                        onClick = {
                            sheetErrorBanner = null
                            onClearInitialError()
                        },
                        modifier = Modifier.size(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss error",
                            tint = MirrorColors.Danger,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = route,
                transitionSpec = {
                    fadeIn(tween(180, easing = MirrorEaseOut)) togetherWith
                        fadeOut(tween(130, easing = MirrorEaseOut))
                },
                label = "castSheetRoute",
            ) { currentRoute ->
                when (currentRoute) {
                    CastSheetRoute.Remote -> {
                        val tv = activeTv
                        if (tv != null) {
                            TvRemoteControllerView(
                                tv = tv,
                                status = status,
                                reachable = reachable,
                                tokenSyncState = tokenSyncState,
                                pendingPlay = pendingPlay,
                                onSwitchTv = { route = CastSheetRoute.DevicePicker },
                                onRetryConnection = { scope.launch { castManager.refreshStatus() } },
                                onPlayPending = { dispatchPendingPlayIfAny(tv) },
                                onUnlockTv = { handleUnlockTv(tv) },
                                onDismissError = { castManager.clearErrorStatus() },
                                onOpenTrackTab = { tab -> route = CastSheetRoute.RemoteTracks(tab) },
                                onControl = { action, pos, delta, value ->
                                    scope.launch {
                                        castManager.sendControl(action, pos, delta, value)
                                            .onFailure { err ->
                                                onToast(err.message ?: "Could not reach ${tv.name}")
                                            }
                                    }
                                },
                                onDisconnect = {
                                    castManager.disconnectTv()
                                    route = CastSheetRoute.DevicePicker
                                },
                            )
                        }
                    }

                    is CastSheetRoute.RemoteTracks -> {
                        val tv = activeTv
                        if (tv != null) {
                            TvTrackPickerView(
                                initialTab = currentRoute.tab,
                                status = status,
                                onBack = { route = CastSheetRoute.Remote },
                                onSelectAudio = { trackId ->
                                    scope.launch {
                                        castManager.sendControl(CastControlAction.SET_AUDIO, value = trackId)
                                            .onFailure { onToast(it.message ?: "Could not reach ${tv.name}") }
                                    }
                                    route = CastSheetRoute.Remote
                                },
                                onSelectSubtitle = { subValue ->
                                    scope.launch {
                                        castManager.sendControl(CastControlAction.SET_SUBTITLE, value = subValue)
                                            .onFailure { onToast(it.message ?: "Could not reach ${tv.name}") }
                                    }
                                    route = CastSheetRoute.Remote
                                },
                                onSelectQuality = { height ->
                                    scope.launch {
                                        castManager.sendControl(CastControlAction.SET_QUALITY, value = height.toString())
                                            .onFailure { onToast(it.message ?: "Could not reach ${tv.name}") }
                                    }
                                    route = CastSheetRoute.Remote
                                },
                            )
                        }
                    }

                    CastSheetRoute.DevicePicker -> {
                        TvDevicePickerView(
                            savedTvs = saved,
                            discoveredTvs = discovered,
                            activeTv = activeTv,
                            activeReachable = reachable,
                            pendingPlay = pendingPlay,
                            isScanning = scanning,
                            qrScanningBusy = qrScanningBusy,
                            subnetScanProgress = subnetScanProgress,
                            lastSubnetScanFound = lastSubnetScanFound,
                            onOpenRemote = { route = CastSheetRoute.Remote },
                            onScanQr = { launchQrScanner() },
                            onSelectSavedTv = { savedTv ->
                                castManager.selectSavedTv(savedTv)
                                if (pendingPlay != null) {
                                    dispatchPendingPlayIfAny(savedTv)
                                } else {
                                    route = CastSheetRoute.Remote
                                }
                            },
                            onDisconnectActive = { castManager.disconnectTv() },
                            onForgetTv = { deviceId -> castManager.forgetTv(deviceId) },
                            onSelectDiscoveredUnpaired = { tv -> route = CastSheetRoute.PinEntry(tv) },
                            onStartSubnetScan = { castManager.startSubnetScan() },
                            onStopSubnetScan = { castManager.stopSubnetScan() },
                            onOpenManualIp = { route = CastSheetRoute.ManualIp },
                        )
                    }

                    is CastSheetRoute.PinEntry -> {
                        TvPinEntryView(
                            target = currentRoute.tv,
                            onBack = { route = CastSheetRoute.DevicePicker },
                            onScanQrInstead = { launchQrScanner() },
                            onSubmitPin = { pin ->
                                castManager.pairTv(currentRoute.tv.host, currentRoute.tv.port, pin)
                            },
                            onPaired = { savedTv ->
                                onToast("Connected to ${savedTv.name}")
                                if (pendingPlay != null) {
                                    dispatchPendingPlayIfAny(savedTv)
                                } else {
                                    route = CastSheetRoute.Remote
                                }
                            },
                        )
                    }

                    is CastSheetRoute.QrConfirm -> {
                        TvQrConfirmView(
                            payload = currentRoute.payload,
                            onCancel = {
                                onClearInitialQrPairing()
                                route = if (activeTv != null && pendingPlay == null) {
                                    CastSheetRoute.Remote
                                } else {
                                    CastSheetRoute.DevicePicker
                                }
                            },
                            onConfirm = { pinOverride ->
                                castManager.pairFromPayload(currentRoute.payload, pinOverride)
                            },
                            onPaired = { savedTv ->
                                onClearInitialQrPairing()
                                onToast("Connected to ${savedTv.name}")
                                if (pendingPlay != null) {
                                    dispatchPendingPlayIfAny(savedTv)
                                } else {
                                    route = CastSheetRoute.Remote
                                }
                            },
                        )
                    }

                    CastSheetRoute.ManualIp -> {
                        TvManualIpView(
                            onBack = { route = CastSheetRoute.DevicePicker },
                            onProbe = { host, port -> castManager.probeTv(host, port) },
                            findSavedById = { id -> castManager.findSavedById(id) },
                            onAlreadyPaired = { savedTv ->
                                castManager.selectSavedTv(savedTv)
                                if (pendingPlay != null) {
                                    dispatchPendingPlayIfAny(savedTv)
                                } else {
                                    route = CastSheetRoute.Remote
                                }
                            },
                            onNeedsPin = { discoveredTv ->
                                route = CastSheetRoute.PinEntry(discoveredTv)
                            },
                        )
                    }
                }
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  1. CINEMA TV CONTROLLER (ACTIVE + IDLE + OFFLINE + AUTO-SYNC RECOVERY)     */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvRemoteControllerView(
    tv: SavedTvDevice,
    status: CastPlaybackStatus,
    reachable: Boolean,
    tokenSyncState: TvTokenSyncState,
    pendingPlay: PlayRequest?,
    onSwitchTv: () -> Unit,
    onRetryConnection: () -> Unit,
    onPlayPending: () -> Unit,
    onUnlockTv: () -> Unit,
    onDismissError: () -> Unit,
    onOpenTrackTab: (RemoteTrackTab) -> Unit,
    onControl: (action: CastControlAction, positionMs: Long, deltaMs: Long, value: String) -> Unit,
    onDisconnect: () -> Unit,
) {
    val isAutoSyncing = tokenSyncState == TvTokenSyncState.AUTO_SYNCING
    val needsOtpUnlock = status.state == CastPlaybackStatus.STATE_OTP_REQUIRED && !isAutoSyncing

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Compact Device Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = tv.name,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    val dotColor = when {
                        !reachable -> MirrorColors.Danger
                        status.isActive -> MirrorColors.Accent
                        else -> MirrorColors.Success
                    }
                    val stateLabel = when {
                        !reachable -> "Offline"
                        isAutoSyncing -> "Syncing session…"
                        needsOtpUnlock -> "Sign-in needed"
                        status.state == CastPlaybackStatus.STATE_PLAYING -> "Playing on TV"
                        status.state == CastPlaybackStatus.STATE_PAUSED -> "Paused on TV"
                        status.state == CastPlaybackStatus.STATE_BUFFERING -> "Buffering…"
                        else -> "Connected"
                    }
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(dotColor),
                    )
                    Text(
                        text = stateLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (!reachable) MirrorColors.Danger else MirrorColors.TextSecondary,
                    )
                }
            }

            Row(
                modifier = Modifier
                    .defaultMinSize(minHeight = 40.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                    .clickable(role = Role.Button, onClick = onSwitchTv)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.SwapHoriz,
                    contentDescription = null,
                    tint = MirrorColors.TextSecondary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = "Switch",
                    style = MaterialTheme.typography.labelMedium,
                    color = MirrorColors.TextPrimary,
                )
            }
        }

        // Calm auto-sync notice (replaces jarring manual token buttons)
        if (isAutoSyncing) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(MirrorColors.AccentMuted)
                    .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.45f), RoundedCornerShape(12.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    color = MirrorColors.Accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = "Syncing your session to ${tv.name}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MirrorColors.TextPrimary,
                )
            }
        }

        // Only shown when automatic sync couldn't unlock the TV (phone itself needs OTP)
        if (needsOtpUnlock) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.65f), RoundedCornerShape(14.dp))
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
                            imageVector = Icons.Rounded.LockOpen,
                            contentDescription = null,
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Sign in to unlock TV",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Verify once on your phone — ${tv.name} starts playing automatically.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextSecondary,
                        )
                    }
                }
                Button(
                    onClick = onUnlockTv,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.ActionPrimaryBg,
                        contentColor = MirrorColors.ActionPrimaryFg,
                    ),
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = "Sign in",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                    )
                }
            }
        }

        // Offline recovery state
        if (!reachable) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(14.dp))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Can't reach ${tv.name}",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Open Mirror TV on your TV and check both devices are on the same Wi-Fi.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.TextSecondary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Button(
                        onClick = onRetryConnection,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MirrorColors.ActionPrimaryBg,
                            contentColor = MirrorColors.ActionPrimaryFg,
                        ),
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Retry",
                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                        )
                    }
                    OutlinedButton(
                        onClick = onSwitchTv,
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .weight(1f)
                            .height(46.dp),
                    ) {
                        Text("Switch TV", color = MirrorColors.TextPrimary)
                    }
                }
            }
        } else if (status.state == CastPlaybackStatus.STATE_ERROR) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MirrorColors.DangerMuted)
                    .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.55f), RoundedCornerShape(14.dp))
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = status.title.ifBlank { "Playback failed on TV" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MirrorColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = status.errorMessage.ifBlank { "Try playing this title again." },
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.Danger,
                    )
                }
                TextButton(onClick = onDismissError) {
                    Text("Dismiss", color = MirrorColors.TextPrimary)
                }
            }
        }

        // ACTIVE PLAYBACK CONTROLLER
        if (status.isActive && reachable) {
            var scrubbing by remember(status.contentId) { mutableStateOf(false) }
            var scrubFraction by remember(status.contentId) { mutableFloatStateOf(0f) }
            var showRemaining by remember { mutableStateOf(false) }
            var displayPositionMs by remember(status.contentId, status.positionMs) {
                mutableLongStateOf(status.positionMs)
            }

            // Smooth 1s local tick interpolation between 2.5s LAN status polls
            LaunchedEffect(status.contentId, status.positionMs, status.state, status.durationMs, scrubbing) {
                displayPositionMs = status.positionMs
                if (!scrubbing && status.state == CastPlaybackStatus.STATE_PLAYING && status.durationMs > 0L) {
                    while (isActive && displayPositionMs < status.durationMs) {
                        delay(1_000L)
                        displayPositionMs = (displayPositionMs + 1_000L).coerceAtMost(status.durationMs)
                    }
                }
            }

            // Now Playing Hero Strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(MirrorColors.Surface2)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CastArtworkThumb(
                    imageUrl = status.backdrop.ifBlank { status.poster },
                    isError = false,
                    width = 88.dp,
                    height = 54.dp,
                    cornerRadius = 8.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Text(
                        text = status.title.ifBlank { "Now Playing" },
                        style = MaterialTheme.typography.titleMedium,
                        color = MirrorColors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (status.episodeLabel.isNotBlank()) {
                        Text(
                            text = status.episodeLabel,
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else if (status.state == CastPlaybackStatus.STATE_BUFFERING) {
                        Text(
                            text = "Loading stream…",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.Accent,
                        )
                    }
                }
            }

            // Cinema Timeline Scrubber
            if (status.durationMs > 0L) {
                val liveFraction = (displayPositionMs.toFloat() / status.durationMs.toFloat()).coerceIn(0f, 1f)
                val shownMs = if (scrubbing) (scrubFraction * status.durationMs).toLong() else displayPositionMs
                val remainingMs = (status.durationMs - shownMs).coerceAtLeast(0L)

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Slider(
                        value = if (scrubbing) scrubFraction else liveFraction,
                        onValueChange = {
                            scrubbing = true
                            scrubFraction = it
                        },
                        onValueChangeFinished = {
                            val targetMs = (scrubFraction * status.durationMs).toLong()
                            displayPositionMs = targetMs
                            scrubbing = false
                            onControl(CastControlAction.SEEK, targetMs, 0L, "")
                        },
                        colors = SliderDefaults.colors(
                            thumbColor = MirrorColors.TextPrimary,
                            activeTrackColor = MirrorColors.Accent,
                            inactiveTrackColor = MirrorColors.Surface3,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics { contentDescription = "TV playback timeline" },
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = TrackLogic.formatTimeMs(shownMs),
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                            color = MirrorColors.TextSecondary,
                        )
                        Text(
                            text = if (showRemaining) {
                                "-${TrackLogic.formatTimeMs(remainingMs)}"
                            } else {
                                TrackLogic.formatTimeMs(status.durationMs)
                            },
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle),
                            color = MirrorColors.TextSecondary,
                            modifier = Modifier.clickable { showRemaining = !showRemaining },
                        )
                    }
                }
            }

            // Symmetrical Centered Primary Transport Deck (-10s · Play/Pause · +10s)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RemoteTactileCircleButton(
                    size = 54.dp,
                    backgroundColor = MirrorColors.Surface2,
                    borderColor = MirrorColors.Hairline,
                    contentDescriptionText = "Rewind 10 seconds",
                    onClick = { onControl(CastControlAction.SEEK_DELTA, 0L, -10_000L, "") },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Replay10,
                        contentDescription = null,
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                }

                val isPlaying = status.state == CastPlaybackStatus.STATE_PLAYING
                val isBuffering = status.state == CastPlaybackStatus.STATE_BUFFERING
                RemoteTactileCircleButton(
                    size = 68.dp,
                    backgroundColor = MirrorColors.ActionPrimaryBg,
                    borderColor = null,
                    contentDescriptionText = if (isPlaying) "Pause playback" else "Resume playback",
                    onClick = { onControl(CastControlAction.TOGGLE_PLAY_PAUSE, 0L, 0L, "") },
                ) {
                    if (isBuffering) {
                        CircularProgressIndicator(
                            color = MirrorColors.ActionPrimaryFg,
                            strokeWidth = 2.5.dp,
                            modifier = Modifier.size(26.dp),
                        )
                    } else {
                        Icon(
                            imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            tint = MirrorColors.ActionPrimaryFg,
                            modifier = Modifier
                                .size(34.dp)
                                .offset(x = if (isPlaying) 0.dp else 1.5.dp),
                        )
                    }
                }

                RemoteTactileCircleButton(
                    size = 54.dp,
                    backgroundColor = MirrorColors.Surface2,
                    borderColor = MirrorColors.Hairline,
                    contentDescriptionText = "Forward 10 seconds",
                    onClick = { onControl(CastControlAction.SEEK_DELTA, 0L, 10_000L, "") },
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Forward10,
                        contentDescription = null,
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }

            // Dedicated Next Episode Row (only when available; keeps transport deck perfectly balanced)
            if (status.hasNext) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MirrorColors.Surface2)
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                        .clickable(role = Role.Button) { onControl(CastControlAction.NEXT, 0L, 0L, "") }
                        .padding(horizontal = 14.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = "Play Next Episode",
                        style = MaterialTheme.typography.labelLarge,
                        color = MirrorColors.TextPrimary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                        contentDescription = null,
                        tint = MirrorColors.TextTertiary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            // Stream Controls Dock (1x3 balanced dock replacing all inline pill rows)
            val activeAudioLabel = status.audioTracks.firstOrNull { it.selected }?.label
                ?.substringBefore(" (")
                ?: if (status.audioTracks.size <= 1) "Default" else "Audio"
            val activeSubLabel = status.subtitleTracks
                .firstOrNull { it.id == status.activeSubtitleId }
                ?.label
                ?.substringBefore(" (")
                ?: "Off"
            val activeQualityLabel = if (status.maxHeight > 0) "${status.maxHeight}p" else "Auto"
            val audioEnabled = status.audioTracks.size > 1
            val subsEnabled = status.subtitleTracks.isNotEmpty()

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StreamDockTile(
                    icon = Icons.Rounded.Audiotrack,
                    title = "Audio",
                    value = activeAudioLabel,
                    highlighted = false,
                    enabled = audioEnabled,
                    onClick = { onOpenTrackTab(RemoteTrackTab.AUDIO) },
                    modifier = Modifier.weight(1f),
                )
                StreamDockTile(
                    icon = Icons.Rounded.Subtitles,
                    title = "Subtitles",
                    value = if (subsEnabled) activeSubLabel else "None",
                    highlighted = subsEnabled && status.activeSubtitleId.isNotBlank(),
                    enabled = subsEnabled,
                    onClick = { onOpenTrackTab(RemoteTrackTab.SUBTITLES) },
                    modifier = Modifier.weight(1f),
                )
                StreamDockTile(
                    icon = Icons.Rounded.HighQuality,
                    title = "Quality",
                    value = activeQualityLabel,
                    highlighted = status.maxHeight > 0,
                    enabled = true,
                    onClick = { onOpenTrackTab(RemoteTrackTab.QUALITY) },
                    modifier = Modifier.weight(1f),
                )
            }
        } else if (reachable && !needsOtpUnlock && status.state != CastPlaybackStatus.STATE_ERROR) {
            // Connected & Idle on TV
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
                            imageVector = Icons.Rounded.Tv,
                            contentDescription = null,
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = if (pendingPlay != null) pendingPlay.title else "Ready on ${tv.name}",
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (pendingPlay != null) {
                                "Tap below to start playing on your TV."
                            } else {
                                "Pick any movie or show in Mirror to play on your TV."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextSecondary,
                        )
                    }
                }
                if (pendingPlay != null) {
                    Button(
                        onClick = onPlayPending,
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
                            imageVector = Icons.Rounded.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Play on ${tv.name}",
                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }

        // Isolated Utility Footer (destructive Stop & Disconnect cleanly separated from transport)
        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = if (status.isActive && reachable) Arrangement.SpaceBetween else Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (status.isActive && reachable) {
                TextButton(
                    onClick = { onControl(CastControlAction.STOP, 0L, 0L, "") },
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Stop,
                        contentDescription = null,
                        tint = MirrorColors.Danger,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Stop Playback",
                        style = MaterialTheme.typography.labelMedium,
                        color = MirrorColors.Danger,
                    )
                }
            }

            TextButton(
                onClick = onDisconnect,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.LinkOff,
                    contentDescription = null,
                    tint = MirrorColors.TextSecondary,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Disconnect",
                    style = MaterialTheme.typography.labelMedium,
                    color = MirrorColors.TextSecondary,
                )
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  2. PLAYBACK OPTIONS SUB-VIEW (CLEAN VERTICAL LISTS, ZERO PILL SOUP)        */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvTrackPickerView(
    initialTab: RemoteTrackTab,
    status: CastPlaybackStatus,
    onBack: () -> Unit,
    onSelectAudio: (String) -> Unit,
    onSelectSubtitle: (String) -> Unit,
    onSelectQuality: (Int) -> Unit,
) {
    var activeTab by remember(initialTab) { mutableStateOf(initialTab) }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SheetSubHeader(
            title = "Playback Options",
            onBack = onBack,
            trailing = {
                TextButton(onClick = onBack) {
                    Text("Done", color = MirrorColors.Accent, style = MaterialTheme.typography.labelLarge)
                }
            },
        )

        // Balanced 3-segment switcher
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(11.dp))
                .background(MirrorColors.Surface2)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(11.dp))
                .padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            RemoteTrackTab.entries.forEach { tab ->
                val selected = tab == activeTab
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 38.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
                        .clickable(role = Role.Tab) { activeTab = tab }
                        .padding(vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = if (selected) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                        maxLines = 1,
                    )
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (activeTab) {
                RemoteTrackTab.AUDIO -> {
                    if (status.audioTracks.isEmpty()) {
                        Text(
                            text = "No alternate audio tracks available for this title.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextTertiary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        status.audioTracks.forEach { track ->
                            TrackOptionRow(
                                label = track.label,
                                selected = track.selected,
                                onClick = { onSelectAudio(track.id) },
                            )
                        }
                    }
                }

                RemoteTrackTab.SUBTITLES -> {
                    if (status.subtitleTracks.isEmpty()) {
                        Text(
                            text = "No subtitles available for this title.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextTertiary,
                            modifier = Modifier.padding(vertical = 12.dp),
                        )
                    } else {
                        TrackOptionRow(
                            label = "Off",
                            selected = status.activeSubtitleId.isBlank(),
                            onClick = { onSelectSubtitle("off") },
                        )
                        status.subtitleTracks.forEach { sub ->
                            TrackOptionRow(
                                label = sub.label,
                                selected = sub.id == status.activeSubtitleId,
                                onClick = { onSelectSubtitle(sub.id) },
                            )
                        }
                    }
                }

                RemoteTrackTab.QUALITY -> {
                    listOf(
                        0 to "Auto (Recommended)",
                        1080 to "1080p HD",
                        720 to "720p HD",
                        480 to "480p SD",
                    ).forEach { (height, label) ->
                        TrackOptionRow(
                            label = label,
                            selected = status.maxHeight == height,
                            onClick = { onSelectQuality(height) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TrackOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 48.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (selected) MirrorColors.AccentMuted else MirrorColors.Surface2)
            .border(
                width = 0.75.dp,
                color = if (selected) MirrorColors.Accent else MirrorColors.Hairline,
                shape = RoundedCornerShape(11.dp),
            )
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = MirrorColors.TextPrimary,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (selected) {
            Spacer(Modifier.width(8.dp))
            Icon(
                imageVector = Icons.Rounded.Check,
                contentDescription = "Selected",
                tint = MirrorColors.Accent,
                modifier = Modifier.size(18.dp),
            )
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  3. TV DEVICE PICKER (UNIFIED SAVED + NEARBY + INSTANT QR HERO)             */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvDevicePickerView(
    savedTvs: List<SavedTvDevice>,
    discoveredTvs: List<DiscoveredTv>,
    activeTv: SavedTvDevice?,
    activeReachable: Boolean,
    pendingPlay: PlayRequest?,
    isScanning: Boolean,
    qrScanningBusy: Boolean,
    subnetScanProgress: Float?,
    lastSubnetScanFound: Int?,
    onOpenRemote: () -> Unit,
    onScanQr: () -> Unit,
    onSelectSavedTv: (SavedTvDevice) -> Unit,
    onDisconnectActive: () -> Unit,
    onForgetTv: (String) -> Unit,
    onSelectDiscoveredUnpaired: (DiscoveredTv) -> Unit,
    onStartSubnetScan: () -> Unit,
    onStopSubnetScan: () -> Unit,
    onOpenManualIp: () -> Unit,
) {
    val discoveredIds = remember(discoveredTvs) { discoveredTvs.map { it.deviceId }.toSet() }
    val savedIds = remember(savedTvs) { savedTvs.map { it.deviceId }.toSet() }
    val unpairedNearby = remember(discoveredTvs, savedIds) {
        discoveredTvs.filter { it.deviceId !in savedIds }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        // Clean Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = if (pendingPlay != null) "Play on TV" else "Connect to TV",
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
            if (activeTv != null) {
                TextButton(onClick = onOpenRemote) {
                    Text("Remote", color = MirrorColors.Accent, style = MaterialTheme.typography.labelLarge)
                }
            }
        }

        // Primary Hero CTA: Scan TV QR Code
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Button(
                onClick = onScanQr,
                enabled = !qrScanningBusy,
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                    disabledContainerColor = MirrorColors.Surface3,
                    disabledContentColor = MirrorColors.TextTertiary,
                ),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp),
            ) {
                if (qrScanningBusy) {
                    CircularProgressIndicator(
                        color = MirrorColors.ActionPrimaryFg,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Opening Scanner…",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                    )
                } else {
                    Icon(
                        imageVector = Icons.Rounded.QrCodeScanner,
                        contentDescription = null,
                        tint = MirrorColors.ActionPrimaryFg,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "Scan TV QR Code",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                    )
                }
            }
            Text(
                text = "Open Phone Remote on Mirror TV to scan or view the 4-digit PIN.",
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.TextTertiary,
            )
        }

        // Unified "Your TVs" (saved TVs never jump between sections!)
        if (savedTvs.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "YOUR TVS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    ),
                    color = MirrorColors.TextTertiary,
                )
                savedTvs.forEach { tv ->
                    val isSelected = activeTv?.deviceId == tv.deviceId
                    val isOnline = tv.deviceId in discoveredIds || (isSelected && activeReachable)
                    SavedTvRowItem(
                        tv = tv,
                        isSelected = isSelected,
                        isOnline = isOnline,
                        onClick = { onSelectSavedTv(tv) },
                        onDisconnect = if (isSelected) onDisconnectActive else null,
                        onForget = { onForgetTv(tv.deviceId) },
                    )
                }
            }
        }

        // Unpaired "Nearby TVs"
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "NEARBY TVS",
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.8.sp,
                    ),
                    color = MirrorColors.TextTertiary,
                )
                if (isScanning || subnetScanProgress != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        CircularProgressIndicator(
                            color = MirrorColors.Accent,
                            strokeWidth = 1.75.dp,
                            modifier = Modifier.size(12.dp),
                        )
                        Text(
                            text = "Searching",
                            style = MaterialTheme.typography.labelSmall,
                            color = MirrorColors.TextSecondary,
                        )
                    }
                }
            }

            if (unpairedNearby.isEmpty()) {
                if (savedTvs.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(MirrorColors.Surface2)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 14.dp, vertical = 14.dp),
                    ) {
                        Text(
                            text = "No TVs found on Wi-Fi yet. Keep Mirror TV open on the same network.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextSecondary,
                        )
                    }
                } else {
                    Text(
                        text = "No new TVs nearby.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.TextTertiary,
                    )
                }
            } else {
                unpairedNearby.forEach { tv ->
                    NearbyTvRowItem(
                        tv = tv,
                        onClick = { onSelectDiscoveredUnpaired(tv) },
                    )
                }
            }
        }

        // Quiet Fallback Tools (1x2 balanced footer or inline scan progress)
        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)

        if (subnetScanProgress != null) {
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
                        text = "Scanning Wi-Fi… ${(subnetScanProgress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                        color = MirrorColors.TextPrimary,
                    )
                    TextButton(
                        onClick = onStopSubnetScan,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Text("Stop", color = MirrorColors.Accent, style = MaterialTheme.typography.labelMedium)
                    }
                }
                LinearProgressIndicator(
                    progress = { subnetScanProgress.coerceIn(0f, 1f) },
                    color = MirrorColors.Accent,
                    trackColor = MirrorColors.Surface3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    OutlinedButton(
                        onClick = onStartSubnetScan,
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.WifiFind,
                            contentDescription = null,
                            tint = MirrorColors.TextSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Scan Wi-Fi",
                            style = MaterialTheme.typography.labelMedium,
                            color = MirrorColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                    OutlinedButton(
                        onClick = onOpenManualIp,
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Dialpad,
                            contentDescription = null,
                            tint = MirrorColors.TextSecondary,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Enter IP",
                            style = MaterialTheme.typography.labelMedium,
                            color = MirrorColors.TextPrimary,
                            maxLines = 1,
                        )
                    }
                }

                if (lastSubnetScanFound == 0 && unpairedNearby.isEmpty() && savedTvs.isEmpty()) {
                    Text(
                        text = "No TV responded on this Wi-Fi network. Try Scan TV QR Code or Enter IP.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MirrorColors.TextTertiary,
                    )
                }
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  4. FOCUSED 4-DIGIT PIN ENTRY VIEW (MATCHES TV PIN TILES + AUTO-SUBMIT)     */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvPinEntryView(
    target: DiscoveredTv,
    onBack: () -> Unit,
    onScanQrInstead: () -> Unit,
    onSubmitPin: suspend (String) -> Result<SavedTvDevice>,
    onPaired: (SavedTvDevice) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var pin by remember(target.deviceId) { mutableStateOf("") }
    var busy by remember(target.deviceId) { mutableStateOf(false) }
    var error by remember(target.deviceId) { mutableStateOf<String?>(null) }

    fun submit(code: String) {
        if (busy || code.length != 4) return
        busy = true
        error = null
        scope.launch {
            onSubmitPin(code)
                .onSuccess { savedTv ->
                    busy = false
                    onPaired(savedTv)
                }
                .onFailure { err ->
                    busy = false
                    error = err.message ?: "Incorrect PIN. Check your TV screen and try again."
                    pin = ""
                }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SheetSubHeader(
            title = "Pair with ${target.name}",
            onBack = onBack,
        )

        Text(
            text = "Enter the 4-digit PIN shown under Phone Remote on your TV.",
            style = MaterialTheme.typography.bodySmall,
            color = MirrorColors.TextSecondary,
        )

        PinCodeInputCells(
            pin = pin,
            isError = !error.isNullOrBlank(),
            enabled = !busy,
            onPinChange = { next ->
                pin = next
                error = null
                if (next.length == 4) {
                    submit(next)
                }
            },
            onDone = { submit(pin) },
        )

        if (busy) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    color = MirrorColors.Accent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Connecting to ${target.name}…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MirrorColors.TextSecondary,
                )
            }
        } else if (!error.isNullOrBlank()) {
            Text(
                text = error!!,
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.Danger,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Button(
            onClick = { submit(pin) },
            enabled = pin.length == 4 && !busy,
            colors = ButtonDefaults.buttonColors(
                containerColor = MirrorColors.ActionPrimaryBg,
                contentColor = MirrorColors.ActionPrimaryFg,
                disabledContainerColor = MirrorColors.Surface3,
                disabledContentColor = MirrorColors.TextTertiary,
            ),
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            Text(
                text = if (busy) "Pairing…" else "Pair TV",
                style = MaterialTheme.typography.labelLarge.copy(
                    color = if (pin.length == 4 && !busy) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                ),
            )
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onScanQrInstead, enabled = !busy) {
                Icon(
                    imageVector = Icons.Rounded.QrCodeScanner,
                    contentDescription = null,
                    tint = MirrorColors.Accent,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "Scan QR code instead",
                    style = MaterialTheme.typography.labelMedium,
                    color = MirrorColors.Accent,
                )
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  5. FOCUSED 1-TAP QR / DEEP-LINK CONFIRMATION VIEW                          */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvQrConfirmView(
    payload: CastPairingPayload,
    onCancel: () -> Unit,
    onConfirm: suspend (pinOverride: String?) -> Result<SavedTvDevice>,
    onPaired: (SavedTvDevice) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hasValidPin = payload.pin.length == 4
    var forceManualPin by remember(payload) { mutableStateOf(!hasValidPin) }
    var pinOverride by remember(payload) { mutableStateOf("") }
    var busy by remember(payload) { mutableStateOf(false) }
    var error by remember(payload) { mutableStateOf<String?>(null) }

    val effectivePin = if (!forceManualPin && pinOverride.isEmpty()) payload.pin else pinOverride

    fun submit(override: String? = null) {
        val pinToUse = override ?: if (forceManualPin) pinOverride else null
        val checkPin = pinToUse ?: payload.pin
        if (busy || checkPin.length != 4) return
        busy = true
        error = null
        scope.launch {
            onConfirm(pinToUse)
                .onSuccess { savedTv ->
                    busy = false
                    onPaired(savedTv)
                }
                .onFailure { err ->
                    busy = false
                    val msg = err.message ?: "Could not pair with ${payload.deviceName}"
                    error = msg
                    if (msg.contains("PIN", ignoreCase = true)) {
                        forceManualPin = true
                        pinOverride = ""
                    }
                }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        SheetSubHeader(
            title = "Confirm Pairing",
            onBack = onCancel,
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(MirrorColors.Surface2)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(14.dp))
                .padding(18.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(MirrorColors.AccentMuted),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tv,
                    contentDescription = null,
                    tint = MirrorColors.Accent,
                    modifier = Modifier.size(26.dp),
                )
            }
            Text(
                text = payload.deviceName,
                style = MaterialTheme.typography.titleLarge,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "${payload.primaryHost}:${payload.port}",
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
                color = MirrorColors.TextTertiary,
            )

            if (!forceManualPin) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(MirrorColors.Surface3)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.Success),
                    )
                    Text(
                        text = "PIN verified from QR",
                        style = MaterialTheme.typography.labelSmall,
                        color = MirrorColors.TextPrimary,
                    )
                }
            }
        }

        if (forceManualPin) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Enter the current 4-digit PIN shown on ${payload.deviceName}:",
                    style = MaterialTheme.typography.bodySmall,
                    color = MirrorColors.TextSecondary,
                )
                PinCodeInputCells(
                    pin = pinOverride,
                    isError = !error.isNullOrBlank(),
                    enabled = !busy,
                    onPinChange = { next ->
                        pinOverride = next
                        error = null
                        if (next.length == 4) {
                            submit(override = next)
                        }
                    },
                    onDone = { submit(override = pinOverride) },
                )
            }
        }

        if (!error.isNullOrBlank()) {
            Text(
                text = error!!,
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.Danger,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }

        Button(
            onClick = { submit() },
            enabled = !busy && effectivePin.length == 4,
            colors = ButtonDefaults.buttonColors(
                containerColor = MirrorColors.ActionPrimaryBg,
                contentColor = MirrorColors.ActionPrimaryFg,
                disabledContainerColor = MirrorColors.Surface3,
                disabledContentColor = MirrorColors.TextTertiary,
            ),
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp),
        ) {
            if (busy) {
                CircularProgressIndicator(
                    color = MirrorColors.ActionPrimaryFg,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Connecting…",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            } else {
                Text(
                    text = "Connect & Pair",
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = if (effectivePin.length == 4) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                    ),
                )
            }
        }

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            TextButton(onClick = onCancel, enabled = !busy) {
                Text("Cancel", color = MirrorColors.TextSecondary)
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  6. FOCUSED MANUAL IP VIEW                                                  */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun TvManualIpView(
    onBack: () -> Unit,
    onProbe: suspend (host: String, port: Int) -> Result<com.personal.mirror.cast.CastDeviceInfo>,
    findSavedById: (String) -> SavedTvDevice?,
    onAlreadyPaired: (SavedTvDevice) -> Unit,
    onNeedsPin: (DiscoveredTv) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var hostInput by remember { mutableStateOf("") }
    var portInput by remember { mutableStateOf(CastProtocol.DEFAULT_PORT.toString()) }
    var probing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun attemptConnect() {
        if (probing) return
        val rawHost = hostInput.trim()
        if (rawHost.isBlank()) {
            error = "Enter your TV's IP address"
            return
        }
        val rawPort = portInput.trim().ifEmpty { CastProtocol.DEFAULT_PORT.toString() }.toIntOrNull()
        if (rawPort == null || rawPort !in 1..65535) {
            error = "Port must be between 1 and 65535"
            return
        }
        val parsed = TvCastClient.parseHostAndPort(rawHost, rawPort)
        if (parsed == null) {
            error = "Enter a valid IP (e.g. 192.168.1.42)"
            return
        }
        val (host, port) = parsed
        hostInput = host
        portInput = port.toString()
        probing = true
        error = null
        scope.launch {
            onProbe(host, port)
                .onSuccess { info ->
                    probing = false
                    val existing = findSavedById(info.deviceId)
                    if (existing != null && info.paired) {
                        onAlreadyPaired(existing)
                    } else {
                        onNeedsPin(
                            DiscoveredTv(
                                deviceId = info.deviceId.ifBlank { "$host:$port" },
                                name = info.deviceName.ifBlank { "Mirror TV" },
                                host = host,
                                port = port,
                                isManual = true,
                            ),
                        )
                    }
                }
                .onFailure { err ->
                    probing = false
                    error = err.message ?: "Could not reach TV at $host:$port"
                }
        }
    }

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        SheetSubHeader(
            title = "Connect by IP",
            onBack = onBack,
        )

        Text(
            text = "Find your TV's IP address under Phone Remote in Mirror TV.",
            style = MaterialTheme.typography.bodySmall,
            color = MirrorColors.TextSecondary,
        )

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(
                value = hostInput,
                onValueChange = { hostInput = it; error = null },
                label = { Text("TV IP address") },
                placeholder = { Text("192.168.1.42", color = MirrorColors.TextTertiary) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { attemptConnect() }),
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                modifier = Modifier.weight(2f),
            )
            OutlinedTextField(
                value = portInput,
                onValueChange = { portInput = it.filter { c -> c.isDigit() }.take(5); error = null },
                label = { Text("Port") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Go,
                ),
                keyboardActions = KeyboardActions(onGo = { attemptConnect() }),
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                modifier = Modifier.weight(1f),
            )
        }

        if (!error.isNullOrBlank()) {
            Text(
                text = error!!,
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.Danger,
            )
        }

        Button(
            onClick = { attemptConnect() },
            enabled = !probing && hostInput.isNotBlank(),
            colors = ButtonDefaults.buttonColors(
                containerColor = MirrorColors.ActionPrimaryBg,
                contentColor = MirrorColors.ActionPrimaryFg,
                disabledContainerColor = MirrorColors.Surface3,
                disabledContentColor = MirrorColors.TextTertiary,
            ),
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp),
        ) {
            if (probing) {
                CircularProgressIndicator(
                    color = MirrorColors.ActionPrimaryFg,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = "Connecting…",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            } else {
                Text(
                    text = "Connect",
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = if (hostInput.isNotBlank()) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                    ),
                )
            }
        }
    }
}

/* ─────────────────────────────────────────────────────────────────────────── */
/*  REUSABLE PRIMITIVES                                                        */
/* ─────────────────────────────────────────────────────────────────────────── */

@Composable
private fun SheetSubHeader(
    title: String,
    onBack: () -> Unit,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .size(44.dp)
                .clip(CircleShape)
                .background(MirrorColors.Surface2),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "Back",
                tint = MirrorColors.TextPrimary,
                modifier = Modifier.size(20.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            trailing()
        }
    }
}

@Composable
private fun CastArtworkThumb(
    imageUrl: String,
    isError: Boolean,
    width: Dp,
    height: Dp,
    cornerRadius: Dp,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = Modifier
            .size(width = width, height = height)
            .clip(shape)
            .background(if (isError) MirrorColors.DangerMuted else MirrorColors.Surface3)
            .border(0.75.dp, ArtworkInsetBorder, shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.Rounded.Tv,
            contentDescription = null,
            tint = if (isError) MirrorColors.Danger else MirrorColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
        if (imageUrl.isNotBlank() && !isError) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun RemoteTactileCircleButton(
    size: Dp,
    backgroundColor: Color,
    borderColor: Color?,
    contentDescriptionText: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val pressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed) 0.94f else 1f,
        animationSpec = tween(durationMillis = 120, easing = MirrorEaseOut),
        label = "remotePressScale",
    )

    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(CircleShape)
            .background(backgroundColor)
            .then(
                if (borderColor != null) Modifier.border(0.75.dp, borderColor, CircleShape)
                else Modifier,
            )
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = contentDescriptionText },
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun StreamDockTile(
    icon: ImageVector,
    title: String,
    value: String,
    highlighted: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentAlpha = if (enabled) 1f else 0.45f
    Column(
        modifier = modifier
            .defaultMinSize(minHeight = 64.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (highlighted && enabled) MirrorColors.AccentMuted else MirrorColors.Surface2)
            .border(
                width = 0.75.dp,
                color = if (highlighted && enabled) MirrorColors.Accent.copy(alpha = 0.65f) else MirrorColors.Hairline,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp)
            .semantics {
                contentDescription = "$title, current: $value"
            },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = when {
                !enabled -> MirrorColors.TextTertiary.copy(alpha = contentAlpha)
                highlighted -> MirrorColors.Accent
                else -> MirrorColors.TextPrimary
            },
            modifier = Modifier.size(19.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelSmall,
            color = MirrorColors.TextTertiary.copy(alpha = contentAlpha),
            maxLines = 1,
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = when {
                !enabled -> MirrorColors.TextTertiary.copy(alpha = contentAlpha)
                highlighted -> MirrorColors.Accent
                else -> MirrorColors.TextPrimary
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PinCodeInputCells(
    pin: String,
    isError: Boolean,
    enabled: Boolean,
    onPinChange: (String) -> Unit,
    onDone: () -> Unit,
) {
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        delay(120L)
        runCatching { focusRequester.requestFocus() }
    }

    BasicTextField(
        value = pin,
        onValueChange = { raw ->
            if (enabled) {
                onPinChange(raw.filter { it.isDigit() }.take(4))
            }
        },
        enabled = enabled,
        singleLine = true,
        cursorBrush = SolidColor(Color.Transparent),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(onDone = { onDone() }),
        modifier = Modifier
            .fillMaxWidth()
            .focusRequester(focusRequester)
            .semantics { contentDescription = "4-digit TV pairing PIN" },
        decorationBox = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                for (index in 0 until 4) {
                    val char = pin.getOrNull(index)
                    val isCurrent = enabled && (index == pin.length || (pin.length == 4 && index == 3))
                    val borderColor = when {
                        isError -> MirrorColors.Danger
                        isCurrent -> MirrorColors.Accent
                        char != null -> MirrorColors.Hairline.copy(alpha = 0.9f)
                        else -> MirrorColors.Hairline
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(64.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MirrorColors.Canvas)
                            .border(
                                width = if (isCurrent || isError) 1.5.dp else 0.75.dp,
                                color = borderColor,
                                shape = RoundedCornerShape(12.dp),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = char?.toString() ?: "",
                            style = TabularNumberStyle.copy(
                                fontSize = 28.sp,
                                fontWeight = FontWeight.Bold,
                                color = MirrorColors.TextPrimary,
                            ),
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun SavedTvRowItem(
    tv: SavedTvDevice,
    isSelected: Boolean,
    isOnline: Boolean,
    onClick: () -> Unit,
    onDisconnect: (() -> Unit)?,
    onForget: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(if (isSelected) MirrorColors.AccentMuted else MirrorColors.Surface2)
            .border(
                width = 0.75.dp,
                color = if (isSelected) MirrorColors.Accent.copy(alpha = 0.7f) else MirrorColors.Hairline,
                shape = RoundedCornerShape(12.dp),
            )
            .clickable(role = Role.Button, onClick = onClick)
            .padding(start = 12.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (isSelected) MirrorColors.Accent.copy(alpha = 0.2f) else MirrorColors.Surface3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = if (isSelected) MirrorColors.Accent else MirrorColors.TextPrimary,
                modifier = Modifier.size(20.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = tv.name,
                style = MaterialTheme.typography.labelLarge,
                color = MirrorColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (isOnline) MirrorColors.Success else MirrorColors.TextTertiary),
                )
                Text(
                    text = when {
                        isSelected && isOnline -> "Connected"
                        isSelected -> "Selected · Offline"
                        isOnline -> "Online · Tap to connect"
                        else -> "Paired"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (isSelected && isOnline) MirrorColors.Accent else MirrorColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        if (isSelected) {
            Icon(
                imageVector = Icons.Rounded.CheckCircle,
                contentDescription = "Active TV",
                tint = MirrorColors.Accent,
                modifier = Modifier.size(18.dp),
            )
        }

        Box {
            IconButton(
                onClick = { menuOpen = true },
                modifier = Modifier.size(44.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "Options for ${tv.name}",
                    tint = MirrorColors.TextTertiary,
                    modifier = Modifier.size(20.dp),
                )
            }
            DropdownMenu(
                expanded = menuOpen,
                onDismissRequest = { menuOpen = false },
                containerColor = MirrorColors.Surface2,
            ) {
                if (onDisconnect != null) {
                    DropdownMenuItem(
                        text = { Text("Disconnect", color = MirrorColors.TextPrimary) },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Rounded.LinkOff,
                                contentDescription = null,
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(18.dp),
                            )
                        },
                        onClick = {
                            menuOpen = false
                            onDisconnect()
                        },
                    )
                }
                DropdownMenuItem(
                    text = { Text("Forget TV", color = MirrorColors.Danger) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            tint = MirrorColors.Danger,
                            modifier = Modifier.size(18.dp),
                        )
                    },
                    onClick = {
                        menuOpen = false
                        onForget()
                    },
                )
            }
        }
    }
}

@Composable
private fun NearbyTvRowItem(
    tv: DiscoveredTv,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 58.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MirrorColors.Surface3),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Rounded.Tv,
                contentDescription = null,
                tint = MirrorColors.TextSecondary,
                modifier = Modifier.size(20.dp),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = tv.name,
                style = MaterialTheme.typography.labelLarge,
                color = MirrorColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = "Tap to pair with 4-digit PIN",
                style = MaterialTheme.typography.bodySmall,
                color = MirrorColors.TextSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MirrorColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}
