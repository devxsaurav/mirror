package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.cast.PairedMobileClient
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.SkipMode
import com.personal.mirror.player.StreamingProfile
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.tv.BuildConfig
import com.personal.mirror.tv.formatPairedAgo
import com.personal.mirror.tv.remote.TvCastController
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import java.io.File
import kotlin.math.abs

private enum class SettingsCardPosition { SINGLE, TOP, MIDDLE, BOTTOM }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvSettingsScreen(
    prefs: AppPrefs,
    castController: TvCastController,
    streamingProfile: StreamingProfile,
    updateState: UpdateState,
    listState: LazyListState = rememberLazyListState(),
    entryFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    onOpenOtp: () -> Unit,
    onOpenRemote: () -> Unit = {},
    onClearCaches: () -> Unit,
    onResetApiConfig: () -> Unit,
    onInspectEndpoint: (String) -> Unit = {},
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
) {
    val leftToRail = remember(railFocusRequester) {
        Modifier.focusProperties { left = railFocusRequester }
    }
    val userToken by prefs.userToken.collectAsState()
    val trackPrefs by prefs.trackPrefs.collectAsState()
    val autoUpdate by prefs.autoUpdate.collectAsState()
    val apiConfig by prefs.apiConfig.collectAsState()
    val pairedClients by castController.pairedClients.collectAsState()
    var confirmClearToken by remember { mutableStateOf(false) }
    var confirmRevokeAll by remember { mutableStateOf(false) }
    var clientToRevoke by remember { mutableStateOf<PairedMobileClient?>(null) }
    val autoNextFocus = remember { FocusRequester() }
    val updateActionFocus = remember { FocusRequester() }

    val qualities = remember { listOf(0 to "Auto", 9999 to "Best", 1080 to "1080p", 720 to "720p", 480 to "480p") }
    val speeds = remember { listOf(0.75f to "0.75×", 1.0f to "1.0×", 1.25f to "1.25×", 1.5f to "1.5×", 2.0f to "2.0×") }
    val audioOpts = remember { listOf("" to "Default", "en" to "English", "hi" to "Hindi", "ta" to "Tamil", "te" to "Telugu") }
    val subOpts = remember { listOf("" to "Auto", "en" to "English", "hi" to "Hindi", "off" to "Off") }
    val isCustomApi = apiConfig != ApiConfig()

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(
            start = TvDimens.OverscanHorizontal,
            end = TvDimens.OverscanHorizontal,
            top = TvDimens.OverscanVertical,
            bottom = 56.dp,
        ),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Settings",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME} · ${streamingProfile.name} · ${streamingProfile.minBufferMs / 1000}–${streamingProfile.maxBufferMs / 1000}s buffer (${streamingProfile.targetBufferBytes / (1024 * 1024)} MB cap)",
                    style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                    color = TvColors.TextTertiary,
                )
            }
        }

        // 1. Streaming Session
        item(key = "sec_session") {
            SettingsSectionLabel("STREAMING SESSION")
        }
        item(key = "row_session") {
            SettingsCardRow(
                position = SettingsCardPosition.SINGLE,
                title = "Playback Access",
                detail = if (userToken.isNotBlank()) {
                    "Signed in · syncs automatically from paired devices"
                } else {
                    "Sign in with Mirror Mobile/Desktop or 6-digit OTP"
                },
                statusDotColor = if (userToken.isNotBlank()) TvColors.Success else TvColors.Accent,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = if (userToken.isNotBlank()) "Refresh Session" else "Sign In",
                        icon = Icons.Rounded.Key,
                        primary = userToken.isBlank(),
                        onClick = onOpenOtp,
                        modifier = Modifier
                            .focusRequester(entryFocusRequester)
                            .then(leftToRail),
                    )
                    if (userToken.isNotBlank()) {
                        TvActionButton(
                            label = "Sign Out",
                            danger = true,
                            onClick = { confirmClearToken = true },
                        )
                    }
                }
            }
        }

        // 2. Playback & Tracks (each row is its own LazyColumn item for crisp D-pad scrolling)
        item(key = "sec_playback") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("PLAYBACK & QUALITY")
        }
        item(key = "row_quality") {
            SettingsCardRow(
                position = SettingsCardPosition.TOP,
                title = "Max Video Quality",
                detail = "Auto adapts to network speed; Best locks highest stream",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    qualities.forEachIndexed { idx, (height, label) ->
                        TvFilterChip(
                            label = label,
                            selected = trackPrefs.maxHeight == height,
                            onClick = { prefs.updateTrackPrefs { it.copy(maxHeight = height) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_speed") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Playback Speed",
                detail = "Default speed for movies and episodes",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    speeds.forEachIndexed { idx, (spd, label) ->
                        TvFilterChip(
                            label = label,
                            selected = abs(trackPrefs.playbackSpeed - spd) < 0.01f,
                            onClick = { prefs.updateTrackPrefs { it.copy(playbackSpeed = spd) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_audio") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Audio Language",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    audioOpts.forEachIndexed { idx, (code, label) ->
                        TvFilterChip(
                            label = label,
                            selected = trackPrefs.audioLang.equals(code, ignoreCase = true),
                            onClick = { prefs.updateTrackPrefs { it.copy(audioLang = code) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_subs") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Subtitles",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    subOpts.forEachIndexed { idx, (code, label) ->
                        TvFilterChip(
                            label = label,
                            selected = trackPrefs.subtitleLang.equals(code, ignoreCase = true),
                            onClick = { prefs.updateTrackPrefs { it.copy(subtitleLang = code) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_sub_size") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Subtitle Size",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SubtitleSize.entries.forEachIndexed { idx, sz ->
                        TvFilterChip(
                            label = sz.label,
                            selected = trackPrefs.subtitleSize == sz,
                            onClick = { prefs.updateTrackPrefs { it.copy(subtitleSize = sz) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_sub_style") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Subtitle Style",
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SubtitleStyle.entries.forEachIndexed { idx, st ->
                        TvFilterChip(
                            label = st.label,
                            selected = trackPrefs.subtitleStyle == st,
                            onClick = { prefs.updateTrackPrefs { it.copy(subtitleStyle = st) } },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_skip_intro") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Intro & Outro Skip",
                detail = "Show skip pill or auto-skip intros and outros when detected",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkipMode.entries.forEachIndexed { idx, mode ->
                        val active = trackPrefs.introSkipMode == mode
                        TvFilterChip(
                            label = mode.label,
                            selected = active,
                            onClick = {
                                prefs.updateTrackPrefs {
                                    it.copy(introSkipMode = mode, outroSkipMode = mode)
                                }
                            },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_autonext") {
            SettingsCardRow(
                position = SettingsCardPosition.BOTTOM,
                title = "Auto-Play Next Episode",
                detail = "10-second Up Next countdown when an episode ends",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TvFilterChip(
                        label = "On",
                        selected = trackPrefs.autoNext,
                        onClick = { prefs.updateTrackPrefs { it.copy(autoNext = true) } },
                        modifier = Modifier
                            .focusRequester(autoNextFocus)
                            .then(leftToRail),
                    )
                    TvFilterChip(
                        label = "Off",
                        selected = !trackPrefs.autoNext,
                        onClick = { prefs.updateTrackPrefs { it.copy(autoNext = false) } },
                    )
                }
            }
        }

        // 3. Paired Devices (LAN Remote management)
        item(key = "sec_paired") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel(
                if (pairedClients.isEmpty()) "PAIRED DEVICES" else "PAIRED DEVICES (${pairedClients.size})",
            )
        }
        if (pairedClients.isEmpty()) {
            item(key = "row_paired_empty") {
                SettingsCardRow(
                    position = SettingsCardPosition.SINGLE,
                    title = "No devices paired",
                    detail = "Open Phone Remote to scan the QR code or pair with the 4-digit PIN.",
                ) {
                    TvActionButton(
                        label = "Pair Device",
                        icon = Icons.Rounded.CastConnected,
                        onClick = onOpenRemote,
                        modifier = leftToRail,
                    )
                }
            }
        } else {
            val hasRevokeAll = pairedClients.size > 1
            itemsIndexed(
                items = pairedClients,
                key = { _, c -> "paired_${c.token}" },
            ) { idx, client ->
                val pos = when {
                    pairedClients.size == 1 -> SettingsCardPosition.SINGLE
                    idx == 0 -> SettingsCardPosition.TOP
                    idx == pairedClients.lastIndex && !hasRevokeAll -> SettingsCardPosition.BOTTOM
                    else -> SettingsCardPosition.MIDDLE
                }
                SettingsCardRow(
                    position = pos,
                    title = client.name,
                    detail = formatPairedAgo(client.pairedAt),
                    statusDotColor = TvColors.Success,
                ) {
                    TvActionButton(
                        label = "Remove",
                        icon = Icons.Rounded.DeleteOutline,
                        danger = true,
                        onClick = { clientToRevoke = client },
                        modifier = leftToRail,
                    )
                }
            }
            if (hasRevokeAll) {
                item(key = "row_revoke_all") {
                    SettingsCardRow(
                        position = SettingsCardPosition.BOTTOM,
                        title = "Revoke All Paired Devices",
                        detail = "Disconnect all ${pairedClients.size} devices and require re-pairing",
                    ) {
                        TvActionButton(
                            label = "Revoke All",
                            danger = true,
                            onClick = { confirmRevokeAll = true },
                            modifier = leftToRail,
                        )
                    }
                }
            }
        }

        // 4. App, Storage & Updates
        item(key = "sec_updates") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("APP, CACHE & UPDATES")
        }
        item(key = "row_updates") {
            val statusText = when (updateState) {
                is UpdateState.Idle -> "Current version v${BuildConfig.VERSION_NAME}"
                is UpdateState.Checking -> "Checking GitHub Releases…"
                is UpdateState.UpToDate -> "Up to date (v${updateState.currentVersion})"
                is UpdateState.Available -> "Update v${updateState.info.latestVersion} available"
                is UpdateState.Downloading -> "Downloading… ${(updateState.progress * 100).toInt()}%"
                is UpdateState.Downloaded -> "v${updateState.info.latestVersion} ready to install"
                is UpdateState.Error -> updateState.message
            }
            SettingsCardRow(
                position = SettingsCardPosition.TOP,
                title = "Mirror TV Updates",
                detail = statusText,
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Keep the update button focusable while Checking/Downloading (no-op click)
                    // so D-pad focus never drops mid-action.
                    val actionLabel = when (updateState) {
                        is UpdateState.Checking -> "Checking…"
                        is UpdateState.Downloading -> "${(updateState.progress * 100).toInt()}%"
                        is UpdateState.Available -> "Download v${updateState.info.latestVersion}"
                        is UpdateState.Downloaded -> "Install Update"
                        else -> "Check Updates"
                    }
                    val actionPrimary = updateState is UpdateState.Available || updateState is UpdateState.Downloaded
                    TvActionButton(
                        label = actionLabel,
                        icon = Icons.Rounded.SystemUpdate,
                        primary = actionPrimary,
                        stateDescription = when (updateState) {
                            is UpdateState.Checking -> "Checking for updates"
                            is UpdateState.Downloading -> "Downloading update"
                            else -> null
                        },
                        onClick = {
                            when (updateState) {
                                is UpdateState.Available -> onDownloadUpdate(updateState.info)
                                is UpdateState.Downloaded -> onInstallUpdate(updateState.apkFile)
                                is UpdateState.Checking, is UpdateState.Downloading -> Unit
                                else -> onCheckUpdates()
                            }
                        },
                        modifier = Modifier
                            .focusRequester(updateActionFocus)
                            .then(leftToRail),
                    )
                    TvFilterChip(
                        label = if (autoUpdate) "Auto-Check: On" else "Auto-Check: Off",
                        selected = autoUpdate,
                        onClick = { prefs.setAutoUpdate(!autoUpdate) },
                    )
                }
            }
        }
        item(key = "row_cache") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Catalog & Image Cache",
                detail = "Clear cached posters and refresh home feeds",
            ) {
                TvActionButton(
                    label = "Clear Cache",
                    icon = Icons.Rounded.CleaningServices,
                    onClick = onClearCaches,
                    modifier = leftToRail,
                )
            }
        }
        item(key = "row_endpoint") {
            SettingsCardRow(
                position = SettingsCardPosition.BOTTOM,
                title = "Upstream API Endpoint",
                detail = apiConfig.baseUrl,
            ) {
                if (isCustomApi) {
                    TvActionButton(
                        label = "Reset Default",
                        icon = Icons.Rounded.RestartAlt,
                        onClick = onResetApiConfig,
                        modifier = leftToRail,
                    )
                } else {
                    TvFilterChip(
                        label = "Default",
                        selected = true,
                        onClick = { onInspectEndpoint(apiConfig.baseUrl) },
                        modifier = leftToRail,
                    )
                }
            }
        }
    }

    if (confirmClearToken) {
        TvConfirmDialog(
            title = "Sign Out of Playback Session?",
            message = "You will need to verify OTP or sync from a paired device before streaming.",
            confirmLabel = "Sign Out",
            onConfirm = {
                prefs.clearToken()
                // Sign Out button unmounts immediately -> move focus cleanly to Sign In button
                runCatching { entryFocusRequester.requestFocus() }
            },
            onDismiss = { confirmClearToken = false },
        )
    }

    if (confirmRevokeAll) {
        TvConfirmDialog(
            title = "Revoke All Paired Devices?",
            message = "All ${pairedClients.size} paired devices will need to scan the QR code or enter the PIN again.",
            confirmLabel = "Revoke All",
            onConfirm = {
                castController.revokeAllClients()
                // Paired rows unmount -> move focus to a nearby surviving control
                if (runCatching { updateActionFocus.requestFocus() }.isFailure) {
                    if (runCatching { autoNextFocus.requestFocus() }.isFailure) {
                        runCatching { entryFocusRequester.requestFocus() }
                    }
                }
            },
            onDismiss = { confirmRevokeAll = false },
        )
    }

    clientToRevoke?.let { client ->
        TvConfirmDialog(
            title = "Remove ${client.name}?",
            message = "This device will be disconnected and will need to pair again to control this TV.",
            confirmLabel = "Remove",
            onConfirm = {
                castController.revokeClient(client.token)
                if (runCatching { updateActionFocus.requestFocus() }.isFailure) {
                    if (runCatching { autoNextFocus.requestFocus() }.isFailure) {
                        runCatching { entryFocusRequester.requestFocus() }
                    }
                }
            },
            onDismiss = { clientToRevoke = null },
        )
    }
}

@Composable
private fun SettingsSectionLabel(label: String) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.1.sp,
        ),
        color = TvColors.TextTertiary,
        modifier = Modifier
            .padding(start = 4.dp, bottom = 8.dp)
            .semantics { heading() },
    )
}

@Composable
private fun SettingsCardRow(
    position: SettingsCardPosition,
    title: String,
    detail: String? = null,
    statusDotColor: Color? = null,
    control: @Composable () -> Unit,
) {
    val shape: Shape = when (position) {
        SettingsCardPosition.SINGLE -> RoundedCornerShape(14.dp)
        SettingsCardPosition.TOP -> RoundedCornerShape(topStart = 14.dp, topEnd = 14.dp)
        SettingsCardPosition.MIDDLE -> RoundedCornerShape(0.dp)
        SettingsCardPosition.BOTTOM -> RoundedCornerShape(bottomStart = 14.dp, bottomEnd = 14.dp)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TvColors.Surface1)
            .border(1.dp, TvColors.HairlineSubtle, shape),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 16.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (statusDotColor != null) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(statusDotColor),
                        )
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (!detail.isNullOrBlank()) {
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            control()
        }
        if (position == SettingsCardPosition.TOP || position == SettingsCardPosition.MIDDLE) {
            HorizontalDivider(
                color = TvColors.HairlineSubtle,
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}
