package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Key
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.cast.PairedMobileClient
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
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

@Composable
fun TvSettingsScreen(
    prefs: AppPrefs,
    castController: TvCastController,
    streamingProfile: StreamingProfile,
    updateState: UpdateState,
    onOpenOtp: () -> Unit,
    onCheckUpdates: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
) {
    val userToken by prefs.userToken.collectAsState()
    val trackPrefs by prefs.trackPrefs.collectAsState()
    val autoUpdate by prefs.autoUpdate.collectAsState()
    val apiConfig by prefs.apiConfig.collectAsState()
    val pairedClients by castController.pairedClients.collectAsState()
    var confirmClearToken by remember { mutableStateOf(false) }
    var confirmRevokeAll by remember { mutableStateOf(false) }
    var clientToRevoke by remember { mutableStateOf<PairedMobileClient?>(null) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(
            horizontal = TvDimens.OverscanHorizontal,
            vertical = TvDimens.OverscanVertical,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "header") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Settings", style = MaterialTheme.typography.headlineMedium)
                Text(
                    text = "v${BuildConfig.VERSION_NAME} · ${streamingProfile.name} · ${streamingProfile.targetBufferBytes / (1024 * 1024)} MB cap",
                    style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                    color = TvColors.TextTertiary,
                )
            }
        }

        // 1. Streaming Session
        item(key = "session") {
            SettingsGroup(sectionLabel = "STREAMING SESSION") {
                SettingsRow(
                    title = "Playback Access",
                    detail = if (userToken.isNotBlank()) "Signed in · syncs automatically from Mirror Mobile" else "Sign in with Mirror Mobile or 6-digit OTP",
                    statusDotColor = if (userToken.isNotBlank()) TvColors.Success else TvColors.Accent,
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionButton(
                            label = if (userToken.isNotBlank()) "Refresh Session" else "Sign In",
                            icon = Icons.Rounded.Key,
                            primary = userToken.isBlank(),
                            onClick = onOpenOtp,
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
        }

        // 2. Playback & Tracks (clean horizontal divided rows: label left, controls right)
        item(key = "playback") {
            val qualities = listOf(0 to "Auto", 1080 to "1080p", 720 to "720p", 480 to "480p")
            val audioOpts = listOf("" to "Default", "en" to "English", "hi" to "Hindi")
            val subOpts = listOf("" to "Auto", "en" to "English", "hi" to "Hindi", "off" to "Off")

            SettingsGroup(sectionLabel = "PLAYBACK") {
                SettingsRow(
                    title = "Max Video Quality",
                    detail = "720p recommended on 1 GB sticks",
                ) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        qualities.forEach { (height, label) ->
                            TvFilterChip(
                                label = label,
                                selected = trackPrefs.maxHeight == height,
                                onClick = { prefs.updateTrackPrefs { it.copy(maxHeight = height) } },
                            )
                        }
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                SettingsRow(title = "Audio Language") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        audioOpts.forEach { (code, label) ->
                            TvFilterChip(
                                label = label,
                                selected = trackPrefs.audioLang.equals(code, ignoreCase = true),
                                onClick = { prefs.updateTrackPrefs { it.copy(audioLang = code) } },
                            )
                        }
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                SettingsRow(title = "Subtitles") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        subOpts.forEach { (code, label) ->
                            TvFilterChip(
                                label = label,
                                selected = trackPrefs.subtitleLang.equals(code, ignoreCase = true),
                                onClick = { prefs.updateTrackPrefs { it.copy(subtitleLang = code) } },
                            )
                        }
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                SettingsRow(title = "Subtitle Size") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubtitleSize.entries.forEach { sz ->
                            TvFilterChip(
                                label = sz.label,
                                selected = trackPrefs.subtitleSize == sz,
                                onClick = { prefs.updateTrackPrefs { it.copy(subtitleSize = sz) } },
                            )
                        }
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                SettingsRow(title = "Subtitle Style") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SubtitleStyle.entries.forEach { st ->
                            TvFilterChip(
                                label = st.label,
                                selected = trackPrefs.subtitleStyle == st,
                                onClick = { prefs.updateTrackPrefs { it.copy(subtitleStyle = st) } },
                            )
                        }
                    }
                }
                HorizontalDivider(color = TvColors.HairlineSubtle)
                SettingsRow(title = "Auto-Play Next Episode") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TvFilterChip(
                            label = "On",
                            selected = trackPrefs.autoNext,
                            onClick = { prefs.updateTrackPrefs { it.copy(autoNext = true) } },
                        )
                        TvFilterChip(
                            label = "Off",
                            selected = !trackPrefs.autoNext,
                            onClick = { prefs.updateTrackPrefs { it.copy(autoNext = false) } },
                        )
                    }
                }
            }
        }

        // 3. Paired Phones (LAN Phone Remote management)
        item(key = "paired_phones") {
            SettingsGroup(
                sectionLabel = if (pairedClients.isEmpty()) "PAIRED PHONES" else "PAIRED PHONES (${pairedClients.size})",
            ) {
                if (pairedClients.isEmpty()) {
                    SettingsRow(
                        title = "No phones paired",
                        detail = "Open Phone Remote to scan the QR code or pair with the 4-digit PIN.",
                    ) {}
                } else {
                    pairedClients.forEachIndexed { idx, client ->
                        if (idx > 0) {
                            HorizontalDivider(color = TvColors.HairlineSubtle)
                        }
                        SettingsRow(
                            title = client.name,
                            detail = formatPairedAgo(client.pairedAt),
                            statusDotColor = TvColors.Success,
                        ) {
                            TvActionButton(
                                label = "Remove",
                                icon = Icons.Rounded.DeleteOutline,
                                danger = true,
                                onClick = { clientToRevoke = client },
                            )
                        }
                    }
                    if (pairedClients.size > 1) {
                        HorizontalDivider(color = TvColors.HairlineSubtle)
                        SettingsRow(
                            title = "Revoke All Paired Phones",
                            detail = "Disconnect all ${pairedClients.size} phones and require re-pairing",
                        ) {
                            TvActionButton(
                                label = "Revoke All",
                                danger = true,
                                onClick = { confirmRevokeAll = true },
                            )
                        }
                    }
                }
            }
        }

        // 4. Updates & Upstream Endpoint
        item(key = "updates") {
            val statusText = when (updateState) {
                is UpdateState.Idle -> "Endpoint: ${apiConfig.baseUrl}"
                is UpdateState.Checking -> "Checking GitHub Releases…"
                is UpdateState.UpToDate -> "Up to date (v${updateState.currentVersion})"
                is UpdateState.Available -> "Update v${updateState.info.latestVersion} available"
                is UpdateState.Downloading -> "Downloading… ${(updateState.progress * 100).toInt()}%"
                is UpdateState.Downloaded -> "v${updateState.info.latestVersion} ready to install"
                is UpdateState.Error -> updateState.message
            }
            SettingsGroup(sectionLabel = "APP & UPDATES") {
                SettingsRow(
                    title = "Mirror TV Updates",
                    detail = statusText,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        when (updateState) {
                            is UpdateState.Checking -> TvActionButton(
                                label = "Checking…",
                                icon = Icons.Rounded.SystemUpdate,
                                enabled = false,
                                onClick = {},
                            )
                            is UpdateState.Downloading -> TvActionButton(
                                label = "${(updateState.progress * 100).toInt()}%",
                                icon = Icons.Rounded.SystemUpdate,
                                enabled = false,
                                onClick = {},
                            )
                            is UpdateState.Available -> TvActionButton(
                                label = "Download v${updateState.info.latestVersion}",
                                icon = Icons.Rounded.SystemUpdate,
                                primary = true,
                                onClick = { onDownloadUpdate(updateState.info) },
                            )
                            is UpdateState.Downloaded -> TvActionButton(
                                label = "Install Update",
                                icon = Icons.Rounded.SystemUpdate,
                                primary = true,
                                onClick = { onInstallUpdate(updateState.apkFile) },
                            )
                            else -> TvActionButton(
                                label = "Check Updates",
                                icon = Icons.Rounded.SystemUpdate,
                                onClick = onCheckUpdates,
                            )
                        }
                        TvFilterChip(
                            label = if (autoUpdate) "Auto-Check: On" else "Auto-Check: Off",
                            selected = autoUpdate,
                            onClick = { prefs.setAutoUpdate(!autoUpdate) },
                        )
                    }
                }
            }
        }
    }

    if (confirmClearToken) {
        TvConfirmDialog(
            title = "Sign Out of Playback Session?",
            message = "You will need to verify OTP or sync from Mirror Mobile before streaming.",
            confirmLabel = "Sign Out",
            onConfirm = { prefs.clearToken() },
            onDismiss = { confirmClearToken = false },
        )
    }

    if (confirmRevokeAll) {
        TvConfirmDialog(
            title = "Revoke All Paired Phones?",
            message = "All ${pairedClients.size} paired phones will need to scan the QR code or enter the PIN again.",
            confirmLabel = "Revoke All",
            onConfirm = { castController.revokeAllClients() },
            onDismiss = { confirmRevokeAll = false },
        )
    }

    clientToRevoke?.let { client ->
        TvConfirmDialog(
            title = "Remove ${client.name}?",
            message = "This phone will be disconnected and will need to pair again to control this TV.",
            confirmLabel = "Remove",
            onConfirm = { castController.revokeClient(client.token) },
            onDismiss = { clientToRevoke = null },
        )
    }
}

@Composable
private fun SettingsGroup(
    sectionLabel: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = sectionLabel,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.1.sp,
            ),
            color = TvColors.TextTertiary,
            modifier = Modifier.padding(start = 4.dp),
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(14.dp))
                .padding(horizontal = 20.dp, vertical = 6.dp),
        ) {
            content()
        }
    }
}

@Composable
private fun SettingsRow(
    title: String,
    detail: String? = null,
    statusDotColor: androidx.compose.ui.graphics.Color? = null,
    control: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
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
                Text(text = title, style = MaterialTheme.typography.titleMedium)
            }
            if (!detail.isNullOrBlank()) {
                Text(text = detail, style = MaterialTheme.typography.bodySmall, color = TvColors.TextSecondary)
            }
        }
        control()
    }
}
