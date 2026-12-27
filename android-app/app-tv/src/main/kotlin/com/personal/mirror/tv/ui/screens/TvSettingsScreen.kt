package com.personal.mirror.tv.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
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
import androidx.compose.ui.graphics.Brush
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
import com.personal.mirror.data.local.Profile
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.SkipMode
import com.personal.mirror.player.StreamingProfile
import com.personal.mirror.player.SubtitleColor
import com.personal.mirror.player.SubtitleFont
import com.personal.mirror.player.SubtitlePosition
import com.personal.mirror.tv.ui.components.TvSubtitleText
import com.personal.mirror.tv.ui.components.subtitleAlignment
import androidx.compose.ui.text.AnnotatedString
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.SubtitleWeight
import com.personal.mirror.tv.BuildConfig
import com.personal.mirror.tv.TV_AUDIO_LANGUAGE_OPTIONS
import com.personal.mirror.tv.TvMotion
import com.personal.mirror.tv.formatPairedAgo
import com.personal.mirror.tv.remote.TvCastController
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.discord.TvDiscordPresence
import com.personal.mirror.tv.ui.components.TvDiscordLinkDialog
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.rememberTvAnimationsEnabled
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
    discord: TvDiscordPresence,
    streamingProfile: StreamingProfile,
    updateState: UpdateState,
    listState: LazyListState = rememberLazyListState(),
    entryFocusRequester: FocusRequester,
    railFocusRequester: FocusRequester,
    profile: Profile,
    onSwitchProfile: () -> Unit,
    onManageProfiles: () -> Unit,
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
    val discordState by discord.state.collectAsState()
    var confirmClearToken by remember { mutableStateOf(false) }
    var confirmRevokeAll by remember { mutableStateOf(false) }
    var clientToRevoke by remember { mutableStateOf<PairedMobileClient?>(null) }
    var lastClientToRevoke by remember { mutableStateOf<PairedMobileClient?>(null) }
    if (clientToRevoke != null) {
        lastClientToRevoke = clientToRevoke
    }
    var advancedExpanded by remember { mutableStateOf(false) }
    val animationsEnabled = rememberTvAnimationsEnabled()
    val autoNextFocus = remember { FocusRequester() }
    val updateActionFocus = remember { FocusRequester() }

    val qualities = remember { listOf(0 to "Auto", 9999 to "Best", 1080 to "1080p", 720 to "720p", 480 to "480p") }
    val speeds = remember { listOf(0.75f to "0.75×", 1.0f to "1.0×", 1.25f to "1.25×", 1.5f to "1.5×", 2.0f to "2.0×") }
    val audioOpts = remember { TV_AUDIO_LANGUAGE_OPTIONS }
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
            }
        }

        // 1. Playback verification
        item(key = "sec_session") {
            SettingsSectionLabel("Playback verification")
        }
        item(key = "row_session") {
            SettingsCardRow(
                position = SettingsCardPosition.SINGLE,
                title = "Playback verification",
                detail = if (userToken.isNotBlank()) "Verified" else "Verification needed",
                statusDotColor = if (userToken.isNotBlank()) TvColors.Success else TvColors.Accent,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = if (userToken.isNotBlank()) "Verify again" else "Verify playback",
                        icon = Icons.Rounded.Key,
                        primary = userToken.isBlank(),
                        onClick = onOpenOtp,
                        modifier = Modifier
                            .focusRequester(entryFocusRequester)
                            .then(leftToRail),
                    )
                    if (userToken.isNotBlank()) {
                        TvActionButton(
                            label = "Clear verification",
                            danger = true,
                            onClick = { confirmClearToken = true },
                        )
                    }
                }
            }
        }

        item(key = "sec_profile") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("Profiles")
        }
        item(key = "row_profile") {
            SettingsCardRow(
                position = SettingsCardPosition.SINGLE,
                title = "Watching as ${profile.name}",
                detail = "Each profile keeps its own watchlist, history and playback choices",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(label = "Switch profile", onClick = onSwitchProfile, modifier = leftToRail)
                    TvActionButton(label = "Manage profiles", onClick = onManageProfiles)
                }
            }
        }

        // 2. Playback & Tracks (each row is its own LazyColumn item for crisp D-pad scrolling)
        item(key = "sec_playback") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("Playback and quality")
        }
        item(key = "row_quality") {
            SettingsCardRow(
                position = SettingsCardPosition.TOP,
                title = "Max video quality",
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
                title = "Playback speed",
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
                title = "Audio language",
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
        // T4: Separate Skip intro and Skip outro rows so neither overwrites the other.
        item(key = "row_skip_intro") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Skip intro",
                detail = "Show a button, skip automatically, or turn off",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkipMode.entries.forEachIndexed { idx, mode ->
                        TvFilterChip(
                            label = mode.label,
                            selected = trackPrefs.introSkipMode == mode,
                            onClick = {
                                prefs.updateTrackPrefs { it.copy(introSkipMode = mode) }
                            },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                }
            }
        }
        item(key = "row_skip_outro") {
            SettingsCardRow(
                position = SettingsCardPosition.MIDDLE,
                title = "Skip outro",
                detail = "Show a button, skip automatically, or turn off",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SkipMode.entries.forEachIndexed { idx, mode ->
                        TvFilterChip(
                            label = mode.label,
                            selected = trackPrefs.outroSkipMode == mode,
                            onClick = {
                                prefs.updateTrackPrefs { it.copy(outroSkipMode = mode) }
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
                title = "Auto-play next episode",
                detail = "Plays the next episode after 10 seconds",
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
            SettingsSectionLabel("Subtitles")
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
                subtitleHeightPercent = trackPrefs.subtitleHeightPercent,
                leftToRail = leftToRail,
                onSelectLang = { code -> prefs.updateTrackPrefs { it.copy(subtitleLang = code) } },
                onSelectSize = { sz -> prefs.updateTrackPrefs { it.copy(subtitleSize = sz) } },
                onSelectStyle = { st -> prefs.updateTrackPrefs { it.copy(subtitleStyle = st) } },
                onSelectFont = { font -> prefs.updateTrackPrefs { it.copy(subtitleFont = font) } },
                onSelectColor = { color -> prefs.updateTrackPrefs { it.copy(subtitleColor = color) } },
                onSelectWeight = { weight -> prefs.updateTrackPrefs { it.copy(subtitleWeight = weight) } },
                onSelectPosition = { pos -> prefs.updateTrackPrefs { it.copy(subtitlePosition = pos, customSubtitleHeightPercent = null) } },
                onNudgeHeight = { delta ->
                    prefs.updateTrackPrefs {
                        it.copy(customSubtitleHeightPercent = (it.subtitleHeightPercent + delta).coerceIn(0, 100))
                    }
                },
                onResetAppearance = { prefs.updateTrackPrefs { it.resetSubtitleAppearance() } },
            )
        }

        // 3. Paired devices
        item(key = "sec_paired") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel(
                if (pairedClients.isEmpty()) "Paired devices" else "Paired devices (${pairedClients.size})",
            )
        }
        if (pairedClients.isEmpty()) {
            item(key = "row_paired_empty") {
                SettingsCardRow(
                    position = SettingsCardPosition.SINGLE,
                    title = "No devices paired",
                    detail = "Open Phone remote to scan the QR code or pair with the 4-digit PIN.",
                ) {
                    TvActionButton(
                        label = "Pair device",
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

        if (discord.available) {
            item(key = "sec_discord") {
                Spacer(Modifier.height(20.dp))
                SettingsSectionLabel("Discord")
            }
            item(key = "row_discord") {
                SettingsCardRow(
                    position = if (discordState.linked) SettingsCardPosition.TOP else SettingsCardPosition.SINGLE,
                    title = "Rich Presence",
                    detail = discordState.message
                        ?: if (discordState.linked) {
                            "Connected. Shows what this TV is playing on your Discord profile"
                        } else {
                            "Show what this TV is playing on your Discord profile"
                        },
                    statusDotColor = if (discordState.linked) TvColors.Success else null,
                ) {
                    TvActionButton(
                        label = if (discordState.linked) "Disconnect" else "Connect Discord",
                        danger = discordState.linked,
                        onClick = { if (discordState.linked) discord.unlink() else discord.link() },
                        modifier = leftToRail,
                    )
                }
            }
            if (discordState.linked) {
                item(key = "row_discord_private") {
                    SettingsCardRow(
                        position = SettingsCardPosition.MIDDLE,
                        title = "Private session",
                        detail = "Hides your status until you turn this off",
                    ) {
                        SettingsOnOff(discordState.privateSession, leftToRail, discord::setPrivateSession)
                    }
                }
                item(key = "row_discord_spoilers") {
                    SettingsCardRow(
                        position = SettingsCardPosition.BOTTOM,
                        title = "Spoiler-free",
                        detail = "Leaves out episode titles",
                    ) {
                        SettingsOnOff(discordState.spoilerFree, leftToRail, discord::setSpoilerFree)
                    }
                }
            }
        }

        // 4. App, cache & updates
        item(key = "sec_updates") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("App and updates")
        }
        item(key = "row_updates") {
            val statusText = when (updateState) {
                is UpdateState.Idle -> "Version ${BuildConfig.VERSION_NAME}"
                is UpdateState.Checking -> "Checking for updates…"
                is UpdateState.UpToDate -> "Up to date (${updateState.currentVersion})"
                is UpdateState.Available -> "Mirror ${updateState.info.latestVersion} is ready."
                is UpdateState.Downloading -> "Downloading… ${(updateState.progress * 100).toInt()}%"
                is UpdateState.Downloaded -> "Mirror ${updateState.info.latestVersion} is ready to install."
                is UpdateState.Error -> updateState.message
            }
            SettingsCardRow(
                position = SettingsCardPosition.TOP,
                title = "Mirror TV updates",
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
                        is UpdateState.Available -> "Download ${updateState.info.latestVersion}"
                        is UpdateState.Downloaded -> "Install update"
                        else -> "Check updates"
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
                        label = if (autoUpdate) "Auto-check: On" else "Auto-check: Off",
                        selected = autoUpdate,
                        onClick = { prefs.setAutoUpdate(!autoUpdate) },
                    )
                }
            }
        }
        item(key = "row_cache") {
            SettingsCardRow(
                position = SettingsCardPosition.BOTTOM,
                title = "Catalog and image cache",
                detail = "Clear saved posters and refresh home rows",
            ) {
                TvActionButton(
                    label = "Clear cache",
                    icon = Icons.Rounded.CleaningServices,
                    onClick = onClearCaches,
                    modifier = leftToRail,
                )
            }
        }

        // 5. Advanced (closed by default per A1)
        item(key = "sec_advanced") {
            Spacer(Modifier.height(20.dp))
            SettingsSectionLabel("Advanced")
        }
        item(key = "row_advanced_toggle") {
            SettingsCardRow(
                position = if (advancedExpanded) SettingsCardPosition.TOP else SettingsCardPosition.SINGLE,
                title = "Advanced",
                detail = "Custom server and app info",
            ) {
                TvActionButton(
                    label = if (advancedExpanded) "Hide" else "Show",
                    icon = if (advancedExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                    onClick = { advancedExpanded = !advancedExpanded },
                    modifier = leftToRail,
                )
            }
        }
        item(key = "row_advanced_body") {
            AnimatedVisibility(
                visible = advancedExpanded,
                enter = if (animationsEnabled) {
                    fadeIn(tween(TvMotion.OVERLAY_ENTER_MS)) + expandVertically(tween(TvMotion.OVERLAY_ENTER_MS))
                } else {
                    EnterTransition.None
                },
                exit = if (animationsEnabled) {
                    fadeOut(tween(TvMotion.OVERLAY_EXIT_MS)) + shrinkVertically(tween(TvMotion.OVERLAY_EXIT_MS))
                } else {
                    ExitTransition.None
                },
            ) {
                Column {
                    SettingsCardRow(
                        position = SettingsCardPosition.MIDDLE,
                        title = "Custom server",
                        detail = apiConfig.baseUrl,
                    ) {
                        if (isCustomApi) {
                            TvActionButton(
                                label = "Reset default",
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
                    SettingsCardRow(
                        position = SettingsCardPosition.BOTTOM,
                        title = "Playback diagnostics",
                        detail = "v${BuildConfig.VERSION_NAME} · ${streamingProfile.name} · ${streamingProfile.minBufferMs / 1000}–${streamingProfile.maxBufferMs / 1000}s buffer (${streamingProfile.targetBufferBytes / (1024 * 1024)} MB cap)",
                    ) { }
                }
            }
        }
    }

    TvDiscordLinkDialog(
        visible = discordState.linking,
        code = discordState.code,
        onCancel = discord::cancelLink,
    )
    TvConfirmDialog(
        visible = confirmClearToken,
        title = "Clear playback verification?",
        message = "You'll need to verify playback again before streaming.",
        confirmLabel = "Clear",
        onConfirm = {
            prefs.clearToken()
        },
        onAfterConfirm = {
            runCatching { entryFocusRequester.requestFocus() }
        },
        onDismiss = { confirmClearToken = false },
    )

    TvConfirmDialog(
        visible = confirmRevokeAll,
        title = "Revoke All Paired Devices?",
        message = "All ${pairedClients.size} paired devices will need to scan the QR code or enter the PIN again.",
        confirmLabel = "Revoke All",
        onConfirm = {
            castController.revokeAllClients()
        },
        onAfterConfirm = {
            // Paired rows unmount -> move focus to a nearby surviving control
            if (runCatching { updateActionFocus.requestFocus() }.isFailure) {
                if (runCatching { autoNextFocus.requestFocus() }.isFailure) {
                    runCatching { entryFocusRequester.requestFocus() }
                }
            }
        },
        onDismiss = { confirmRevokeAll = false },
    )

    lastClientToRevoke?.let { client ->
        TvConfirmDialog(
            visible = clientToRevoke != null,
            title = "Remove ${client.name}?",
            message = "This device will be disconnected and will need to pair again to control this TV.",
            confirmLabel = "Remove",
            onConfirm = {
                castController.revokeClient(client.token)
            },
            onAfterConfirm = {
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
            fontWeight = FontWeight.SemiBold,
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

@Composable
private fun SettingsOnOff(on: Boolean, leftToRail: Modifier, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TvFilterChip(label = "On", selected = on, onClick = { onChange(true) }, modifier = leftToRail)
        TvFilterChip(label = "Off", selected = !on, onClick = { onChange(false) })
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
    subtitleHeightPercent: Int,
    leftToRail: Modifier,
    onSelectLang: (String) -> Unit,
    onSelectSize: (SubtitleSize) -> Unit,
    onSelectStyle: (SubtitleStyle) -> Unit,
    onSelectFont: (SubtitleFont) -> Unit,
    onSelectColor: (SubtitleColor) -> Unit,
    onSelectWeight: (SubtitleWeight) -> Unit,
    onSelectPosition: (SubtitlePosition) -> Unit,
    onNudgeHeight: (Int) -> Unit,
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
                            selected = subtitleHeightPercent == pos.heightPercent,
                            onClick = { onSelectPosition(pos) },
                            modifier = if (idx == 0) leftToRail else Modifier,
                        )
                    }
                    TvFilterChip(label = "Lower", selected = false, onClick = { onNudgeHeight(-5) })
                    TvFilterChip(label = "Higher", selected = false, onClick = { onNudgeHeight(5) })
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
                    subtitleHeightPercent = subtitleHeightPercent,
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
                    subtitleHeightPercent = subtitleHeightPercent,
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
    subtitleHeightPercent: Int,
    modifier: Modifier = Modifier,
) {
    val fontFamily = remember(subtitleFont) { subtitleFontFamily(subtitleFont) }
    val fontWeight = remember(subtitleWeight) { FontWeight(subtitleWeight.value.coerceIn(1, 1000)) }
    val textColor = remember(subtitleColor) { Color(subtitleColor.argb) }
    val previewFontSp = subtitleSize.fontSp * 0.9f
    val summary = "${subtitleSize.label} · ${subtitleStyle.label} · ${subtitleFont.label} · ${subtitleColor.label} · ${subtitleWeight.label}"

    Column(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = "Subtitle preview: $summary, $subtitleHeightPercent% up"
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
                text = "Preview",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                ),
                color = TvColors.TextTertiary,
            )
            Text(
                text = "$subtitleHeightPercent% up",
                style = MaterialTheme.typography.labelSmall,
                color = TvColors.TextSecondary,
            )
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(166.dp)
                .clip(RoundedCornerShape(10.dp))
                // Bright enough to tell a shadow or outline from plain text.
                .background(Brush.linearGradient(listOf(Color(0xFF3E5470), Color(0xFFA8977A))))
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            TvSubtitleText(
                text = AnnotatedString("Sample subtitle text"),
                subtitleStyle = subtitleStyle,
                style = MaterialTheme.typography.titleMedium.copy(
                    color = textColor,
                    fontSize = previewFontSp.sp,
                    lineHeight = (previewFontSp * 1.28f).sp,
                    fontFamily = fontFamily,
                    fontWeight = fontWeight,
                ),
                modifier = Modifier.align(subtitleAlignment(subtitleHeightPercent)),
                maxLines = 2,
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
        focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
        borderColor = if (selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.RadioButton,
        selected = selected,
    ) { focused ->
        val contentColor = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary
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
                    modifier = Modifier.size(14.dp),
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
        focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
        borderColor = if (selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.RadioButton,
        selected = selected,
    ) { focused ->
        val contentColor = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary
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
                    modifier = Modifier.size(14.dp),
                )
            }
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(swatchColor)
                    .border(
                        width = 1.dp,
                        color = Color(0x55FFFFFF),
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
