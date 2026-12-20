package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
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
import com.personal.mirror.player.SubtitleColor
import com.personal.mirror.player.SubtitleFont
import com.personal.mirror.player.SubtitlePosition
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.SubtitleWeight
import com.personal.mirror.tv.BuildConfig
import com.personal.mirror.tv.formatPairedAgo
import com.personal.mirror.tv.remote.TvCastController
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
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

        // 3. Subtitles & Appearance (side-by-side studio card keeps preview visible while adjusting)
        item(key = "sec_subtitles") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("SUBTITLES")
        }
        item(key = "row_subtitles_studio") {
            SubtitleSettingsCard(
                subOpts = subOpts,
                subtitleLang = trackPrefs.subtitleLang,
                subtitleSize = trackPrefs.subtitleSize,
                subtitleStyle = trackPrefs.subtitleStyle,
                subtitleFont = trackPrefs.subtitleFont,
                subtitleColor = trackPrefs.subtitleColor,
                subtitleWeight = trackPrefs.subtitleWeight,
                subtitlePosition = trackPrefs.subtitlePosition,
                leftToRail = leftToRail,
                onSelectLang = { code -> prefs.updateTrackPrefs { it.copy(subtitleLang = code) } },
                onSelectSize = { sz -> prefs.updateTrackPrefs { it.copy(subtitleSize = sz) } },
                onSelectStyle = { st -> prefs.updateTrackPrefs { it.copy(subtitleStyle = st) } },
                onSelectFont = { font -> prefs.updateTrackPrefs { it.copy(subtitleFont = font) } },
                onSelectColor = { color -> prefs.updateTrackPrefs { it.copy(subtitleColor = color) } },
                onSelectWeight = { weight -> prefs.updateTrackPrefs { it.copy(subtitleWeight = weight) } },
                onSelectPosition = { pos -> prefs.updateTrackPrefs { it.copy(subtitlePosition = pos) } },
                onResetAppearance = { prefs.updateTrackPrefs { it.resetSubtitleAppearance() } },
            )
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleSettingsCard(
    subOpts: List<Pair<String, String>>,
    subtitleLang: String,
    subtitleSize: SubtitleSize,
    subtitleStyle: SubtitleStyle,
    subtitleFont: SubtitleFont,
    subtitleColor: SubtitleColor,
    subtitleWeight: SubtitleWeight,
    subtitlePosition: SubtitlePosition,
    leftToRail: Modifier,
    onSelectLang: (String) -> Unit,
    onSelectSize: (SubtitleSize) -> Unit,
    onSelectStyle: (SubtitleStyle) -> Unit,
    onSelectFont: (SubtitleFont) -> Unit,
    onSelectColor: (SubtitleColor) -> Unit,
    onSelectWeight: (SubtitleWeight) -> Unit,
    onSelectPosition: (SubtitlePosition) -> Unit,
    onResetAppearance: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(TvColors.Surface1)
            .border(1.dp, TvColors.HairlineSubtle, shape)
            .padding(horizontal = 20.dp, vertical = 14.dp),
    ) {
        val sideBySide = maxWidth >= 640.dp
        val controls: @Composable (Modifier) -> Unit = { mod ->
            Column(
                modifier = mod,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SubtitleControlRow(label = "Language") {
                    subOpts.forEachIndexed { idx, (code, label) ->
                        SubtitleOptionChip(
                            label = label,
                            selected = subtitleLang.equals(code, ignoreCase = true),
                            onClick = { onSelectLang(code) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Size") {
                    SubtitleSize.entries.forEachIndexed { idx, sz ->
                        SubtitleOptionChip(
                            label = sz.label,
                            selected = subtitleSize == sz,
                            onClick = { onSelectSize(sz) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Style") {
                    SubtitleStyle.entries.forEachIndexed { idx, st ->
                        SubtitleOptionChip(
                            label = st.label,
                            selected = subtitleStyle == st,
                            onClick = { onSelectStyle(st) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Font") {
                    SubtitleFont.entries.forEachIndexed { idx, font ->
                        SubtitleOptionChip(
                            label = font.label,
                            selected = subtitleFont == font,
                            onClick = { onSelectFont(font) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Color") {
                    SubtitleColor.entries.forEachIndexed { idx, color ->
                        SubtitleColorChip(
                            label = color.label,
                            swatchColor = Color(color.argb),
                            selected = subtitleColor == color,
                            onClick = { onSelectColor(color) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Weight") {
                    SubtitleWeight.entries.forEachIndexed { idx, weight ->
                        SubtitleOptionChip(
                            label = weight.label,
                            selected = subtitleWeight == weight,
                            onClick = { onSelectWeight(weight) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                SubtitleControlRow(label = "Position") {
                    SubtitlePosition.entries.forEachIndexed { idx, pos ->
                        SubtitleOptionChip(
                            label = pos.label,
                            selected = subtitlePosition == pos,
                            onClick = { onSelectPosition(pos) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Restore default appearance",
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.TextSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 12.dp),
                    )
                    TvActionButton(
                        label = "Reset",
                        icon = Icons.Rounded.RestartAlt,
                        onClick = onResetAppearance,
                        modifier = leftToRail,
                    )
                }
            }
        }

        if (sideBySide) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                SubtitlePreviewPanel(
                    subtitleSize = subtitleSize,
                    subtitleStyle = subtitleStyle,
                    subtitleFont = subtitleFont,
                    subtitleColor = subtitleColor,
                    subtitleWeight = subtitleWeight,
                    subtitlePosition = subtitlePosition,
                    modifier = Modifier.width(268.dp),
                )
                controls(Modifier.weight(1f))
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SubtitlePreviewPanel(
                    subtitleSize = subtitleSize,
                    subtitleStyle = subtitleStyle,
                    subtitleFont = subtitleFont,
                    subtitleColor = subtitleColor,
                    subtitleWeight = subtitleWeight,
                    subtitlePosition = subtitlePosition,
                    modifier = Modifier.fillMaxWidth(),
                )
                controls(Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SubtitleControlRow(
    label: String,
    chips: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = TvColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(72.dp),
        )
        FlowRow(
            modifier = Modifier
                .weight(1f)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(7.dp),
            verticalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            chips()
        }
    }
}

@Composable
private fun SubtitlePreviewPanel(
    subtitleSize: SubtitleSize,
    subtitleStyle: SubtitleStyle,
    subtitleFont: SubtitleFont,
    subtitleColor: SubtitleColor,
    subtitleWeight: SubtitleWeight,
    subtitlePosition: SubtitlePosition,
    modifier: Modifier = Modifier,
) {
    val fontFamily = remember(subtitleFont) { subtitleFontFamily(subtitleFont) }
    val fontWeight = remember(subtitleWeight) { FontWeight(subtitleWeight.value.coerceIn(1, 1000)) }
    val textColor = remember(subtitleColor) { Color(subtitleColor.argb) }
    val previewFontSp = subtitleSize.fontSp * 0.9f
    val bgModifier = when (subtitleStyle) {
        SubtitleStyle.SHADOW -> Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        SubtitleStyle.PILL -> Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 12.dp, vertical = 4.dp)
        SubtitleStyle.BOX -> Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC000000))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    }
    val summary = "${subtitleSize.label} · ${subtitleStyle.label} · ${subtitleFont.label} · ${subtitleColor.label} · ${subtitleWeight.label}"
    val positionHint = if (subtitlePosition == SubtitlePosition.LOWER) {
        "Raised sits at ~75% height"
    } else {
        null
    }

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Subtitle preview: $summary, position ${subtitlePosition.label}"
        },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Header stays outside the preview screen so TOP subtitles never overlap labels.
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "PREVIEW",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.0.sp,
                ),
                color = TvColors.TextTertiary,
            )
            Text(
                text = subtitlePosition.label,
                style = MaterialTheme.typography.labelSmall,
                color = TvColors.TextSecondary,
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(166.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(Color(0xFF0A0A0E))
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            val lowerBottomPad = this.maxHeight * 0.25f
            val subAlignment: Alignment
            val subPosMod = when (subtitlePosition) {
                SubtitlePosition.TOP -> {
                    subAlignment = Alignment.TopCenter
                    Modifier
                }
                SubtitlePosition.CENTER -> {
                    subAlignment = Alignment.Center
                    Modifier
                }
                SubtitlePosition.LOWER -> {
                    subAlignment = Alignment.BottomCenter
                    Modifier.padding(bottom = lowerBottomPad)
                }
                SubtitlePosition.BOTTOM -> {
                    subAlignment = Alignment.BottomCenter
                    Modifier
                }
            }
            Text(
                text = "Sample subtitle text",
                fontSize = previewFontSp.sp,
                fontFamily = fontFamily,
                fontWeight = fontWeight,
                color = textColor,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleMedium.copy(
                    lineHeight = (previewFontSp * 1.28f).sp,
                    shadow = Shadow(
                        color = Color.Black,
                        offset = Offset(2f, 2f),
                        blurRadius = if (subtitleStyle == SubtitleStyle.SHADOW) 8f else 5f,
                    ),
                ),
                modifier = Modifier
                    .align(subAlignment)
                    .then(subPosMod)
                    .then(bgModifier),
            )
        }
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = summary,
                style = MaterialTheme.typography.labelSmall,
                color = TvColors.TextTertiary,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (positionHint != null) {
                Text(
                    text = positionHint,
                    style = MaterialTheme.typography.labelSmall,
                    color = TvColors.TextTertiary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SubtitleOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface1,
        focusedBackgroundColor = TvColors.ActionPrimaryBg,
        borderColor = if (selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.RadioButton,
        selected = selected,
    ) { focused ->
        val contentColor = when {
            focused -> TvColors.ActionPrimaryFg
            selected -> TvColors.TextPrimary
            else -> TvColors.TextSecondary
        }
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun SubtitleColorChip(
    label: String,
    swatchColor: Color,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface1,
        focusedBackgroundColor = TvColors.ActionPrimaryBg,
        borderColor = if (selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.RadioButton,
        selected = selected,
    ) { focused ->
        val contentColor = when {
            focused -> TvColors.ActionPrimaryFg
            selected -> TvColors.TextPrimary
            else -> TvColors.TextSecondary
        }
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(13.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(
                        width = 1.dp,
                        color = if (focused) Color(0x9909090B) else Color(0x55FFFFFF),
                        shape = CircleShape,
                    ),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

private fun subtitleFontFamily(font: SubtitleFont): FontFamily = when (font) {
    SubtitleFont.SANS -> FontFamily.SansSerif
    SubtitleFont.SERIF -> FontFamily.Serif
    SubtitleFont.MONO -> FontFamily.Monospace
}
