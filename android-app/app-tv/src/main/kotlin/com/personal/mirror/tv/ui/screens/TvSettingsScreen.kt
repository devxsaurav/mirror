package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.StreamingProfile
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.tv.BuildConfig
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import java.io.File

@Composable
fun TvSettingsScreen(
    prefs: AppPrefs,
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
        contentPadding = PaddingValues(
            horizontal = TvDimens.OverscanHorizontal,
            vertical = TvDimens.OverscanVertical,
        ),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        item(key = "title") {
            Text(text = "Settings", style = MaterialTheme.typography.headlineMedium)
        }

        // 1. Account & Playback Token
        item(key = "token") {
            SettingsCard(
                title = "Playback Session (OTP)",
                subtitle = if (userToken.isNotBlank()) {
                    "Active token saved. You can refresh anytime or sync from Mirror Mobile."
                } else {
                    "No token yet. Verify via OTP keypad or send from Mirror Mobile."
                },
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        label = if (userToken.isNotBlank()) "Refresh OTP Token" else "Enter OTP Code",
                        icon = Icons.Rounded.Key,
                        primary = userToken.isBlank(),
                        onClick = onOpenOtp,
                    )
                    if (userToken.isNotBlank()) {
                        TvActionButton(
                            label = "Clear Token",
                            onClick = { prefs.clearToken() },
                        )
                    }
                }
            }
        }

        // 2. Playback Quality & Low-Resource Cap
        item(key = "quality") {
            val qualities = listOf(0 to "Auto", 1080 to "1080p", 720 to "720p (Low-RAM friendly)", 480 to "480p")
            SettingsCard(
                title = "Video Quality & Resource Profile",
                subtitle = "Active profile: ${streamingProfile.name} · Buffer cap: ${streamingProfile.targetBufferBytes / (1024 * 1024)} MB · Disk media cache: Off (protects TV flash)",
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    qualities.forEach { (height, label) ->
                        TvFilterChip(
                            label = label,
                            selected = trackPrefs.maxHeight == height,
                            onClick = { prefs.updateTrackPrefs { it.copy(maxHeight = height) } },
                        )
                    }
                }
            }
        }

        // 3. Audio, Subtitles & Auto-Next
        item(key = "tracks") {
            val audioOpts = listOf("" to "Default", "en" to "English", "hi" to "Hindi")
            val subOpts = listOf("en" to "English", "hi" to "Hindi", "off" to "Off")
            SettingsCard(
                title = "Audio, Subtitles & Playback",
                subtitle = "Defaults applied automatically when playback starts.",
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Audio:", style = MaterialTheme.typography.labelMedium)
                        audioOpts.forEach { (code, label) ->
                            TvFilterChip(
                                label = label,
                                selected = trackPrefs.audioLang.equals(code, ignoreCase = true),
                                onClick = { prefs.updateTrackPrefs { it.copy(audioLang = code) } },
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Subtitles:", style = MaterialTheme.typography.labelMedium)
                        subOpts.forEach { (code, label) ->
                            TvFilterChip(
                                label = label,
                                selected = trackPrefs.subtitleLang.equals(code, ignoreCase = true),
                                onClick = { prefs.updateTrackPrefs { it.copy(subtitleLang = code) } },
                            )
                        }
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text("Subtitle Size:", style = MaterialTheme.typography.labelMedium)
                        SubtitleSize.entries.forEach { sz ->
                            TvFilterChip(
                                label = sz.label,
                                selected = trackPrefs.subtitleSize == sz,
                                onClick = { prefs.updateTrackPrefs { it.copy(subtitleSize = sz) } },
                            )
                        }
                        TvFilterChip(
                            label = if (trackPrefs.autoNext) "Auto-Next: On" else "Auto-Next: Off",
                            selected = trackPrefs.autoNext,
                            onClick = { prefs.updateTrackPrefs { it.copy(autoNext = !it.autoNext) } },
                        )
                    }
                }
            }
        }

        // 4. App Updates & Info
        item(key = "updates") {
            val statusText = when (updateState) {
                is UpdateState.Idle -> "Mirror TV v${BuildConfig.VERSION_NAME} · Endpoint: ${apiConfig.baseUrl}"
                is UpdateState.Checking -> "Checking GitHub Releases for TV updates…"
                is UpdateState.UpToDate -> "You're on the latest Mirror TV version (v${updateState.currentVersion})"
                is UpdateState.Available -> "Mirror TV v${updateState.info.latestVersion} is available!"
                is UpdateState.Downloading -> "Downloading update… ${(updateState.progress * 100).toInt()}%"
                is UpdateState.Downloaded -> "Mirror TV v${updateState.info.latestVersion} downloaded and ready to install."
                is UpdateState.Error -> "Update check failed: ${updateState.message}"
            }
            SettingsCard(
                title = "App Updates",
                subtitle = statusText,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (updateState) {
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
                            label = "Check for Updates",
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

@Composable
private fun SettingsCard(
    title: String,
    subtitle: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(TvColors.Surface1)
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(14.dp))
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            Text(text = subtitle, style = MaterialTheme.typography.bodySmall, color = TvColors.TextSecondary)
        }
        content()
    }
}
