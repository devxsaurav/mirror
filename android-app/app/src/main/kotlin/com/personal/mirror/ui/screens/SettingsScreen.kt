package com.personal.mirror.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CleaningServices
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.PlayCircleOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Storage
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material.icons.rounded.Tune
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.annotation.ExperimentalCoilApi
import coil.imageLoader
import com.personal.mirror.BuildConfig
import com.personal.mirror.cast.SavedTvDevice
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.data.download.StorageStats
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.SkipMode
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.player.TrackPrefs
import com.personal.mirror.ui.components.DiscordMarkIcon
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private val SettingsEaseOut = CubicBezierEasing(0.23f, 1f, 0.32f, 1f)
private val CardRadius = 14.dp
private const val GITHUB_REPO_URL = "https://github.com/devxsaurav/mirror"

private enum class ActivePicker {
    AUDIO_LANGUAGE,
    SUBTITLE_LANGUAGE,
    DOWNLOAD_QUALITY,
}

private enum class ConfirmAction {
    SIGN_OUT_TOKEN,
    CLEAR_SEARCH_HISTORY,
    CLEAR_WATCH_HISTORY,
    DISCARD_ENDPOINT_EDITS,
}

@OptIn(ExperimentalCoilApi::class)
@Composable
fun SettingsScreen(
    initialRoute: SettingsRoute = SettingsRoute.HUB,
    apiConfig: ApiConfig,
    trackPrefs: TrackPrefs,
    downloadPrefs: DownloadPrefs,
    storageStats: StorageStats,
    autoUpdate: Boolean,
    updateState: UpdateState,
    hasToken: Boolean,
    activeTv: SavedTvDevice?,
    isTvReachable: Boolean,
    watchHistoryCount: Int,
    recentSearchesCount: Int,
    onSaveApiConfig: (ApiConfig) -> Unit,
    onResetApiConfig: () -> Unit,
    onUpdateTrackPrefs: ((TrackPrefs) -> TrackPrefs) -> Unit,
    onUpdateDownloadPrefs: ((DownloadPrefs) -> DownloadPrefs) -> Unit,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onCheckForUpdate: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    onClearToken: () -> Unit,
    onOpenOtp: () -> Unit,
    onOpenCast: () -> Unit,
    onOpenDownloads: () -> Unit,
    onClearHistory: () -> Unit,
    onClearSearchHistory: () -> Unit,
    onClearCatalogCache: () -> Unit,
    onBack: () -> Unit,
    showRootBackButton: Boolean = true,
    contentBottomPadding: Dp = 0.dp,
    discordInviteAvailable: Boolean = true,
    onOpenDiscord: () -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    var currentRoute by rememberSaveable { mutableStateOf(initialRoute) }
    var activePicker by remember { mutableStateOf<ActivePicker?>(null) }
    var confirmAction by remember { mutableStateOf<ConfirmAction?>(null) }

    // Endpoint form state held at screen level so back-navigation can guard unsaved changes cleanly.
    var baseUrlDraft by remember(apiConfig) { mutableStateOf(apiConfig.baseUrl) }
    var requestedWithDraft by remember(apiConfig) { mutableStateOf(apiConfig.requestedWith) }
    var refererDraft by remember(apiConfig) { mutableStateOf(apiConfig.streamReferer) }

    val endpointDirty = baseUrlDraft.trim() != apiConfig.baseUrl.trim() ||
        requestedWithDraft.trim() != apiConfig.requestedWith.trim() ||
        refererDraft.trim() != apiConfig.streamReferer.trim()
    val isCustomEndpoint = remember(apiConfig) { SettingsCatalog.isCustomApiConfig(apiConfig) }

    // Real disk cache measurement (Coil image cache)
    var imageCacheBytes by remember { mutableLongStateOf(0L) }
    var clearingCache by remember { mutableStateOf(false) }

    suspend fun refreshCacheSize() {
        imageCacheBytes = withContext(Dispatchers.IO) {
            directorySizeBytes(File(context.cacheDir, "image_cache"))
        }
    }

    LaunchedEffect(Unit) {
        refreshCacheSize()
    }

    fun showToastMessage(message: String) {
        scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(
                message = message,
                duration = SnackbarDuration.Short,
            )
        }
    }

    fun navigateBack() {
        if (currentRoute == SettingsRoute.NETWORK && endpointDirty) {
            confirmAction = ConfirmAction.DISCARD_ENDPOINT_EDITS
            return
        }
        if (currentRoute != SettingsRoute.HUB) {
            currentRoute = SettingsRoute.HUB
        } else {
            onBack()
        }
    }

    BackHandler(enabled = showRootBackButton || currentRoute != SettingsRoute.HUB, onBack = ::navigateBack)

    Scaffold(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = contentBottomPadding),
        containerColor = MirrorColors.Canvas,
        topBar = {
            SettingsTopBar(
                route = currentRoute,
                showRootBackButton = showRootBackButton,
                isCustomEndpoint = isCustomEndpoint,
                isEndpointDirty = endpointDirty,
                isTvConnected = activeTv != null && isTvReachable,
                activeTvName = activeTv?.name,
                onOpenCast = onOpenCast,
                onBack = ::navigateBack,
            )
        },
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .then(if (contentBottomPadding == 0.dp) Modifier.navigationBarsPadding() else Modifier)
                    .imePadding()
                    .padding(horizontal = MirrorDimens.ScreenHorizontal, vertical = 12.dp),
            ) { data ->
                Snackbar(
                    containerColor = MirrorColors.Surface2,
                    contentColor = MirrorColors.TextPrimary,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.border(
                        0.75.dp,
                        MirrorColors.Hairline,
                        RoundedCornerShape(12.dp),
                    ),
                ) {
                    Text(
                        text = data.visuals.message,
                        style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextPrimary),
                    )
                }
            }
        },
    ) { innerPadding ->
        AnimatedContent(
            targetState = currentRoute,
            transitionSpec = {
                val forward = targetState != SettingsRoute.HUB
                val enterOffset = if (forward) { width: Int -> width / 6 } else { width: Int -> -width / 6 }
                val exitOffset = if (forward) { width: Int -> -width / 10 } else { width: Int -> width / 10 }
                (slideInHorizontally(tween(220, easing = SettingsEaseOut), enterOffset) +
                    fadeIn(tween(180, easing = SettingsEaseOut))) togetherWith
                    (slideOutHorizontally(tween(180, easing = SettingsEaseOut), exitOffset) +
                        fadeOut(tween(140, easing = SettingsEaseOut)))
            },
            label = "settings_route_transition",
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) { route ->
            when (route) {
                SettingsRoute.HUB -> SettingsHubContent(
                    trackPrefs = trackPrefs,
                    downloadPrefs = downloadPrefs,
                    storageStats = storageStats,
                    apiConfig = apiConfig,
                    autoUpdate = autoUpdate,
                    updateState = updateState,
                    hasToken = hasToken,
                    activeTv = activeTv,
                    isTvReachable = isTvReachable,
                    imageCacheBytes = imageCacheBytes,
                    watchHistoryCount = watchHistoryCount,
                    recentSearchesCount = recentSearchesCount,
                    onOpenRoute = { currentRoute = it },
                    onOpenOtp = onOpenOtp,
                    onRequestSignOut = { confirmAction = ConfirmAction.SIGN_OUT_TOKEN },
                    onOpenCast = onOpenCast,
                    onDownloadUpdate = onDownloadUpdate,
                    onInstallUpdate = onInstallUpdate,
                    onOpenReleaseUrl = onOpenReleaseUrl,
                    discordInviteAvailable = discordInviteAvailable,
                    onOpenDiscord = onOpenDiscord,
                )

                SettingsRoute.PLAYBACK -> PlaybackSettingsContent(
                    trackPrefs = trackPrefs,
                    onUpdateTrackPrefs = onUpdateTrackPrefs,
                    onResetDefaults = {
                        onUpdateTrackPrefs {
                            it.copy(
                                maxHeight = 0,
                                playbackSpeed = 1.0f,
                                autoNext = true,
                                introSkipMode = SkipMode.MANUAL,
                                outroSkipMode = SkipMode.MANUAL,
                            )
                        }
                        showToastMessage("Playback defaults restored")
                    },
                )

                SettingsRoute.AUDIO_SUBTITLES -> AudioSubtitlesSettingsContent(
                    trackPrefs = trackPrefs,
                    onOpenAudioPicker = { activePicker = ActivePicker.AUDIO_LANGUAGE },
                    onOpenSubtitlePicker = { activePicker = ActivePicker.SUBTITLE_LANGUAGE },
                    onSelectSubtitleSize = { sz ->
                        onUpdateTrackPrefs { it.copy(subtitleSize = sz) }
                    },
                    onSelectSubtitleStyle = { st ->
                        onUpdateTrackPrefs { it.copy(subtitleStyle = st) }
                    },
                )

                SettingsRoute.DOWNLOADS -> DownloadsSettingsContent(
                    downloadPrefs = downloadPrefs,
                    storageStats = storageStats,
                    onUpdateDownloadPrefs = onUpdateDownloadPrefs,
                    onOpenQualityPicker = { activePicker = ActivePicker.DOWNLOAD_QUALITY },
                )

                SettingsRoute.NETWORK -> NetworkSettingsContent(
                    baseUrl = baseUrlDraft,
                    requestedWith = requestedWithDraft,
                    referer = refererDraft,
                    isDirty = endpointDirty,
                    isCustomSaved = isCustomEndpoint,
                    activeTv = activeTv,
                    onBaseUrlChange = { baseUrlDraft = it },
                    onRequestedWithChange = { requestedWithDraft = it },
                    onRefererChange = { refererDraft = it },
                    onSave = {
                        onSaveApiConfig(
                            apiConfig.copy(
                                baseUrl = baseUrlDraft.trim(),
                                requestedWith = requestedWithDraft.trim(),
                                streamReferer = refererDraft.trim(),
                            ),
                        )
                        showToastMessage("Endpoint saved")
                    },
                    onReset = {
                        onResetApiConfig()
                        baseUrlDraft = ApiConfig.DEFAULT_BASE_URL
                        requestedWithDraft = ApiConfig.DEFAULT_REQUESTED_WITH
                        refererDraft = ApiConfig.DEFAULT_STREAM_REFERER
                        showToastMessage("Restored default endpoint")
                    },
                )

                SettingsRoute.STORAGE -> StoragePrivacySettingsContent(
                    storageStats = storageStats,
                    imageCacheBytes = imageCacheBytes,
                    clearingCache = clearingCache,
                    recentSearchesCount = recentSearchesCount,
                    watchHistoryCount = watchHistoryCount,
                    onOpenDownloads = {
                        onBack()
                        onOpenDownloads()
                    },
                    onClearCache = {
                        if (clearingCache) return@StoragePrivacySettingsContent
                        clearingCache = true
                        scope.launch {
                            onClearCatalogCache()
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    context.imageLoader.memoryCache?.clear()
                                    context.imageLoader.diskCache?.clear()
                                }
                                runCatching {
                                    File(context.cacheDir, "image_cache").deleteRecursively()
                                }
                            }
                            refreshCacheSize()
                            clearingCache = false
                            showToastMessage("Artwork & catalog cache cleared")
                        }
                    },
                    onRequestClearSearches = { confirmAction = ConfirmAction.CLEAR_SEARCH_HISTORY },
                    onRequestClearHistory = { confirmAction = ConfirmAction.CLEAR_WATCH_HISTORY },
                )

                SettingsRoute.UPDATES -> UpdatesAboutSettingsContent(
                    autoUpdate = autoUpdate,
                    updateState = updateState,
                    onToggleAutoUpdate = onToggleAutoUpdate,
                    onCheckForUpdate = onCheckForUpdate,
                    onDownloadUpdate = onDownloadUpdate,
                    onInstallUpdate = onInstallUpdate,
                    onOpenReleaseUrl = onOpenReleaseUrl,
                    discordInviteAvailable = discordInviteAvailable,
                    onOpenDiscord = onOpenDiscord,
                )
            }
        }
    }

    // Picker Sheets (5+ mutually exclusive options)
    when (activePicker) {
        ActivePicker.AUDIO_LANGUAGE -> SettingsOptionPickerSheet(
            title = "Preferred Audio Language",
            options = SettingsCatalog.audioLanguages,
            selectedValue = TrackLogic.normalizeLangCode(trackPrefs.audioLang),
            onSelect = { code ->
                onUpdateTrackPrefs { it.copy(audioLang = code) }
                activePicker = null
            },
            onDismiss = { activePicker = null },
        )

        ActivePicker.SUBTITLE_LANGUAGE -> SettingsOptionPickerSheet(
            title = "Preferred Subtitle Language",
            options = SettingsCatalog.subtitleLanguages,
            selectedValue = if (trackPrefs.subtitlesOff) "off" else TrackLogic.normalizeLangCode(trackPrefs.subtitleLang),
            onSelect = { code ->
                onUpdateTrackPrefs { it.copy(subtitleLang = code) }
                activePicker = null
            },
            onDismiss = { activePicker = null },
        )

        ActivePicker.DOWNLOAD_QUALITY -> SettingsOptionPickerSheet(
            title = "Default Download Quality",
            options = SettingsCatalog.downloadQualities,
            selectedValue = downloadPrefs.defaultQualityHeight,
            onSelect = { height ->
                onUpdateDownloadPrefs { it.copy(defaultQualityHeight = height) }
                activePicker = null
            },
            onDismiss = { activePicker = null },
        )

        null -> Unit
    }

    // Confirmation Dialogs for destructive / lossy actions
    when (confirmAction) {
        ConfirmAction.SIGN_OUT_TOKEN -> SettingsConfirmDialog(
            title = "Sign out of streaming session?",
            body = "You'll need to enter a 6-digit OTP code before streaming or starting new downloads. Existing offline downloads stay playable.",
            confirmLabel = "Sign Out",
            destructive = true,
            onConfirm = {
                confirmAction = null
                onClearToken()
                showToastMessage("Signed out of streaming session")
            },
            onDismiss = { confirmAction = null },
        )

        ConfirmAction.CLEAR_SEARCH_HISTORY -> SettingsConfirmDialog(
            title = "Clear recent searches?",
            body = "Removes all $recentSearchesCount saved search ${if (recentSearchesCount == 1) "term" else "terms"} from this device.",
            confirmLabel = "Clear Searches",
            destructive = true,
            onConfirm = {
                confirmAction = null
                onClearSearchHistory()
                showToastMessage("Search history cleared")
            },
            onDismiss = { confirmAction = null },
        )

        ConfirmAction.CLEAR_WATCH_HISTORY -> SettingsConfirmDialog(
            title = "Clear watch history?",
            body = "Permanently removes all $watchHistoryCount ${if (watchHistoryCount == 1) "title" else "titles"} from Watch History and Continue Watching. Bookmarks and downloads won't be affected.",
            confirmLabel = "Clear History",
            destructive = true,
            onConfirm = {
                confirmAction = null
                onClearHistory()
                showToastMessage("Watch history cleared")
            },
            onDismiss = { confirmAction = null },
        )

        ConfirmAction.DISCARD_ENDPOINT_EDITS -> SettingsConfirmDialog(
            title = "Discard unsaved changes?",
            body = "Your edits to the backend endpoint haven't been saved yet.",
            confirmLabel = "Discard",
            destructive = true,
            onConfirm = {
                confirmAction = null
                baseUrlDraft = apiConfig.baseUrl
                requestedWithDraft = apiConfig.requestedWith
                refererDraft = apiConfig.streamReferer
                currentRoute = SettingsRoute.HUB
            },
            onDismiss = { confirmAction = null },
        )

        null -> Unit
    }
}

@Composable
private fun SettingsTopBar(
    route: SettingsRoute,
    showRootBackButton: Boolean,
    isCustomEndpoint: Boolean,
    isEndpointDirty: Boolean,
    isTvConnected: Boolean,
    activeTvName: String?,
    onOpenCast: () -> Unit,
    onBack: () -> Unit,
) {
    val showBack = route != SettingsRoute.HUB || showRootBackButton
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MirrorColors.Canvas)
            .statusBarsPadding(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = if (showBack) 6.dp else MirrorDimens.ScreenHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f),
            ) {
                if (showBack) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = if (route == SettingsRoute.HUB) "Close settings" else "Back to settings",
                            tint = MirrorColors.TextPrimary,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Spacer(Modifier.width(4.dp))
                }
                Text(
                    text = route.title,
                    style = if (route == SettingsRoute.HUB && !showBack) {
                        MaterialTheme.typography.headlineMedium
                    } else {
                        MaterialTheme.typography.titleLarge
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }

            if (route == SettingsRoute.HUB) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(end = if (showBack) 10.dp else 0.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .background(MirrorColors.Surface1)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(8.dp))
                            .padding(horizontal = 9.dp, vertical = 4.dp),
                    ) {
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                color = MirrorColors.TextSecondary,
                            ),
                        )
                    }
                    IconButton(
                        onClick = onOpenCast,
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(if (isTvConnected) MirrorColors.AccentMuted else MirrorColors.Surface1)
                            .border(
                                0.75.dp,
                                if (isTvConnected) MirrorColors.Accent else MirrorColors.Hairline,
                                CircleShape,
                            ),
                    ) {
                        Icon(
                            imageVector = if (isTvConnected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                            contentDescription = if (isTvConnected && !activeTvName.isNullOrBlank()) {
                                "Mirror TV connected: $activeTvName"
                            } else if (isTvConnected) {
                                "Mirror TV connected"
                            } else {
                                "Connect to Mirror TV"
                            },
                            tint = if (isTvConnected) MirrorColors.Accent else MirrorColors.TextPrimary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            } else if (route == SettingsRoute.NETWORK && (isEndpointDirty || isCustomEndpoint)) {
                Box(
                    modifier = Modifier
                        .padding(end = 10.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(MirrorColors.AccentMuted)
                        .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(8.dp))
                        .padding(horizontal = 9.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = if (isEndpointDirty) "Unsaved" else "Custom",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MirrorColors.Accent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                }
            }
        }
        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
    }
}

// ============================================================================
// 1. SETTINGS HUB
// ============================================================================

@Composable
private fun SettingsHubContent(
    trackPrefs: TrackPrefs,
    downloadPrefs: DownloadPrefs,
    storageStats: StorageStats,
    apiConfig: ApiConfig,
    autoUpdate: Boolean,
    updateState: UpdateState,
    hasToken: Boolean,
    activeTv: SavedTvDevice?,
    isTvReachable: Boolean,
    imageCacheBytes: Long,
    watchHistoryCount: Int,
    recentSearchesCount: Int,
    onOpenRoute: (SettingsRoute) -> Unit,
    onOpenOtp: () -> Unit,
    onRequestSignOut: () -> Unit,
    onOpenCast: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    discordInviteAvailable: Boolean,
    onOpenDiscord: () -> Unit,
) {
    val isCustomEndpoint = remember(apiConfig) { SettingsCatalog.isCustomApiConfig(apiConfig) }
    val hasActionableUpdate = updateState is UpdateState.Available ||
        updateState is UpdateState.Downloading ||
        updateState is UpdateState.Downloaded

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Urgent Update Callout (only shown when actionable)
        if (hasActionableUpdate) {
            item(key = "hub_update_callout") {
                HubUpdateCalloutCard(
                    updateState = updateState,
                    onDownload = onDownloadUpdate,
                    onInstall = onInstallUpdate,
                    onOpenRelease = onOpenReleaseUrl,
                    onOpenDetails = { onOpenRoute(SettingsRoute.UPDATES) },
                )
            }
        }

        // P0: Streaming Session Status Card
        item(key = "hub_session_card") {
            StreamingSessionCard(
                hasToken = hasToken,
                activeTv = activeTv,
                isTvReachable = isTvReachable,
                onOpenOtp = onOpenOtp,
                onRequestSignOut = onRequestSignOut,
            )
        }

        // P0: Quick-access Mirror TV & Cast Card (relocated accessibly above the fold)
        item(key = "hub_cast_card") {
            MirrorTvCastCard(
                activeTv = activeTv,
                isTvReachable = isTvReachable,
                onOpenCast = onOpenCast,
            )
        }

        // Group 1: Playback & Media
        item(key = "hub_group_media") {
            SettingsSectionGroup(label = "PLAYBACK & MEDIA") {
                SettingsNavRow(
                    icon = Icons.Rounded.PlayCircleOutline,
                    title = "Playback & Quality",
                    summary = SettingsCatalog.playbackSummary(trackPrefs),
                    onClick = { onOpenRoute(SettingsRoute.PLAYBACK) },
                )
                SettingsInsetDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Subtitles,
                    title = "Audio & Subtitles",
                    summary = SettingsCatalog.audioSubtitlesSummary(trackPrefs),
                    onClick = { onOpenRoute(SettingsRoute.AUDIO_SUBTITLES) },
                )
                SettingsInsetDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Download,
                    title = "Offline Downloads",
                    summary = SettingsCatalog.downloadsSummary(downloadPrefs, storageStats),
                    onClick = { onOpenRoute(SettingsRoute.DOWNLOADS) },
                )
            }
        }

        // Group 2: Network
        item(key = "hub_group_network") {
            SettingsSectionGroup(label = "NETWORK") {
                SettingsNavRow(
                    icon = Icons.Rounded.Tune,
                    title = "Server & Endpoint",
                    summary = SettingsCatalog.endpointHostSummary(apiConfig),
                    summaryColor = if (isCustomEndpoint) MirrorColors.Accent else MirrorColors.TextSecondary,
                    statusDotColor = if (isCustomEndpoint) MirrorColors.Accent else null,
                    onClick = { onOpenRoute(SettingsRoute.NETWORK) },
                )
            }
        }

        // Group 3: Storage & App
        item(key = "hub_group_app") {
            val updateHighlight = updateState is UpdateState.Available || updateState is UpdateState.Downloaded
            val updateError = updateState is UpdateState.Error
            SettingsSectionGroup(label = "DATA & APP") {
                SettingsNavRow(
                    icon = Icons.Rounded.Storage,
                    title = "Storage & Privacy",
                    summary = SettingsCatalog.storageSummary(
                        cacheBytes = imageCacheBytes,
                        historyCount = watchHistoryCount,
                        searchCount = recentSearchesCount,
                    ),
                    onClick = { onOpenRoute(SettingsRoute.STORAGE) },
                )
                SettingsInsetDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.SystemUpdate,
                    iconTint = if (updateHighlight) MirrorColors.Accent else MirrorColors.TextPrimary,
                    title = "Updates & About",
                    summary = SettingsCatalog.updatesSummary(
                        updateState = updateState,
                        currentVersion = BuildConfig.VERSION_NAME,
                        autoUpdate = autoUpdate,
                    ),
                    summaryColor = when {
                        updateHighlight -> MirrorColors.Accent
                        updateError -> MirrorColors.Danger
                        else -> MirrorColors.TextSecondary
                    },
                    statusDotColor = when {
                        updateHighlight -> MirrorColors.Accent
                        updateError -> MirrorColors.Danger
                        else -> null
                    },
                    onClick = { onOpenRoute(SettingsRoute.UPDATES) },
                )
                SettingsInsetDivider()
                SettingsNavRow(
                    icon = DiscordMarkIcon,
                    iconTint = if (discordInviteAvailable) Color(0xFFA5AEFF) else MirrorColors.TextTertiary,
                    title = "Mirror Discord",
                    summary = if (discordInviteAvailable) {
                        "Updates, recommendations, movie talks & bug reports"
                    } else {
                        "Invite link unavailable"
                    },
                    onClick = onOpenDiscord,
                )
            }
        }

        item(key = "hub_footer") {
            Text(
                text = "Mirror v${BuildConfig.VERSION_NAME} · Independent client",
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextTertiary,
                ),
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun MirrorTvCastCard(
    activeTv: SavedTvDevice?,
    isTvReachable: Boolean,
    onOpenCast: () -> Unit,
) {
    val connected = activeTv != null && isTvReachable
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardRadius))
            .background(MirrorColors.Surface1)
            .border(
                width = 0.75.dp,
                color = if (connected) MirrorColors.Accent.copy(alpha = 0.5f) else MirrorColors.Hairline,
                shape = RoundedCornerShape(CardRadius),
            )
            .clickable(role = Role.Button, onClick = onOpenCast)
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(38.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (connected) MirrorColors.AccentMuted else MirrorColors.Surface2)
                .border(
                    0.75.dp,
                    if (connected) MirrorColors.Accent.copy(alpha = 0.45f) else MirrorColors.Hairline,
                    RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = if (connected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                contentDescription = null,
                tint = if (connected) MirrorColors.Accent else MirrorColors.TextPrimary,
                modifier = Modifier.size(19.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = "Mirror TV & Cast",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    connected -> "${activeTv!!.name} · Connected"
                    activeTv != null -> "${activeTv.name} · Tap to reconnect"
                    else -> "Pair or control Android TV"
                },
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (connected) MirrorColors.Accent else MirrorColors.TextSecondary,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(100.dp))
                .background(if (connected) MirrorColors.Success.copy(alpha = 0.14f) else MirrorColors.Surface2)
                .border(
                    0.75.dp,
                    if (connected) MirrorColors.Success.copy(alpha = 0.35f) else MirrorColors.Hairline,
                    RoundedCornerShape(100.dp),
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Text(
                text = if (connected) "Remote" else if (activeTv != null) "Saved" else "Pair",
                style = MaterialTheme.typography.labelSmall.copy(
                    color = if (connected) MirrorColors.Success else MirrorColors.TextPrimary,
                    fontWeight = FontWeight.SemiBold,
                ),
            )
        }
    }
}

@Composable
private fun StreamingSessionCard(
    hasToken: Boolean,
    activeTv: SavedTvDevice?,
    isTvReachable: Boolean,
    onOpenOtp: () -> Unit,
    onRequestSignOut: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardRadius))
            .background(MirrorColors.Surface1)
            .border(
                width = 0.75.dp,
                color = if (hasToken) MirrorColors.Hairline else MirrorColors.Accent.copy(alpha = 0.45f),
                shape = RoundedCornerShape(CardRadius),
            )
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (hasToken) MirrorColors.Surface2 else MirrorColors.AccentMuted)
                        .border(
                            0.75.dp,
                            if (hasToken) MirrorColors.Hairline else MirrorColors.Accent.copy(alpha = 0.4f),
                            RoundedCornerShape(10.dp),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Key,
                        contentDescription = null,
                        tint = if (hasToken) MirrorColors.TextPrimary else MirrorColors.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = "Streaming Session",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    val detail = when {
                        hasToken && activeTv != null && isTvReachable ->
                            "Active · syncs with ${activeTv.name}"
                        hasToken ->
                            "Streaming & downloads unlocked"
                        else ->
                            "Enter 6-digit OTP to unlock playback"
                    }
                    Text(
                        text = detail,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Spacer(Modifier.width(8.dp))

            // Explicit status pill (never color alone)
            Row(
                modifier = Modifier
                    .clip(RoundedCornerShape(100.dp))
                    .background(
                        if (hasToken) MirrorColors.Success.copy(alpha = 0.14f) else MirrorColors.AccentMuted,
                    )
                    .padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(if (hasToken) MirrorColors.Success else MirrorColors.Accent),
                )
                Text(
                    text = if (hasToken) "Active" else "Locked",
                    style = MaterialTheme.typography.labelSmall.copy(
                        color = if (hasToken) MirrorColors.Success else MirrorColors.Accent,
                        fontWeight = FontWeight.SemiBold,
                    ),
                )
            }
        }

        if (hasToken) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenOtp,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MirrorColors.Surface2,
                        contentColor = MirrorColors.TextPrimary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(44.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "Refresh OTP",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                    )
                }
                OutlinedButton(
                    onClick = onRequestSignOut,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    border = BorderStroke(0.75.dp, MirrorColors.Danger.copy(alpha = 0.35f)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MirrorColors.DangerMuted,
                        contentColor = MirrorColors.Danger,
                    ),
                    modifier = Modifier.height(44.dp),
                ) {
                    Text(
                        text = "Sign Out",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.Danger),
                    )
                }
            }
        } else {
            Button(
                onClick = onOpenOtp,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(46.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Key,
                    contentDescription = null,
                    modifier = Modifier.size(17.dp),
                )
                Spacer(Modifier.width(7.dp))
                Text(
                    text = "Enter OTP to Unlock",
                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                )
            }
        }
    }
}

@Composable
private fun HubUpdateCalloutCard(
    updateState: UpdateState,
    onDownload: (UpdateInfo) -> Unit,
    onInstall: (File) -> Unit,
    onOpenRelease: (String) -> Unit,
    onOpenDetails: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(CardRadius))
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.5f), RoundedCornerShape(CardRadius))
            .clickable(onClick = onOpenDetails)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.weight(1f),
            ) {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(MirrorColors.AccentMuted),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SystemUpdate,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = when (updateState) {
                            is UpdateState.Available -> "Mirror v${updateState.info.latestVersion} available"
                            is UpdateState.Downloading -> "Downloading v${updateState.info.latestVersion}…"
                            is UpdateState.Downloaded -> "Mirror v${updateState.info.latestVersion} ready"
                            else -> "Update available"
                        },
                        style = MaterialTheme.typography.titleMedium.copy(color = MirrorColors.Accent),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val sub = when (updateState) {
                        is UpdateState.Available -> updateState.info.apkSize
                            ?.takeIf { it > 0L }
                            ?.let { "${DownloadFormatters.formatBytes(it)} · Tap for release notes" }
                            ?: "Tap to view release"
                        is UpdateState.Downloading -> buildString {
                            append(DownloadFormatters.formatBytes(updateState.downloadedBytes))
                            if (updateState.totalBytes > 0L) {
                                append(" / ${DownloadFormatters.formatBytes(updateState.totalBytes)}")
                            }
                        }
                        is UpdateState.Downloaded -> "Tap Install to upgrade"
                        else -> ""
                    }
                    if (sub.isNotBlank()) {
                        Text(
                            text = sub,
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            Spacer(Modifier.width(8.dp))

            when (updateState) {
                is UpdateState.Available -> {
                    Button(
                        onClick = {
                            if (updateState.info.apkUrl != null) {
                                onDownload(updateState.info)
                            } else {
                                onOpenRelease(updateState.info.releaseUrl)
                            }
                        },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MirrorColors.ActionPrimaryBg,
                            contentColor = MirrorColors.ActionPrimaryFg,
                        ),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text(
                            text = if (updateState.info.apkUrl != null) "Download" else "Open",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MirrorColors.ActionPrimaryFg,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                }

                is UpdateState.Downloaded -> {
                    Button(
                        onClick = { onInstall(updateState.apkFile) },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MirrorColors.ActionPrimaryBg,
                            contentColor = MirrorColors.ActionPrimaryFg,
                        ),
                        modifier = Modifier.height(40.dp),
                    ) {
                        Text(
                            text = "Install",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = MirrorColors.ActionPrimaryFg,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                }

                is UpdateState.Downloading -> {
                    Text(
                        text = "${(updateState.progress * 100).toInt()}%",
                        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle).copy(
                            color = MirrorColors.Accent,
                        ),
                    )
                }

                else -> Unit
            }
        }

        if (updateState is UpdateState.Downloading) {
            LinearProgressIndicator(
                progress = { updateState.progress },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(4.dp)
                    .clip(CircleShape),
                color = MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
            )
        }
    }
}

// ============================================================================
// 2. PLAYBACK & QUALITY
// ============================================================================

@Composable
private fun PlaybackSettingsContent(
    trackPrefs: TrackPrefs,
    onUpdateTrackPrefs: ((TrackPrefs) -> TrackPrefs) -> Unit,
    onResetDefaults: () -> Unit,
) {
    val isCustomized = trackPrefs.maxHeight != 0 ||
        trackPrefs.playbackSpeed != 1.0f ||
        !trackPrefs.autoNext ||
        trackPrefs.introSkipMode != SkipMode.MANUAL ||
        trackPrefs.outroSkipMode != SkipMode.MANUAL

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "playback_streaming") {
            SettingsSectionGroup(label = "VIDEO STREAMING") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Streaming quality",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = if (trackPrefs.maxHeight == 0) {
                                "Adapts automatically to your network speed"
                            } else {
                                "Caps playback resolution at ${trackPrefs.maxHeight}p"
                            },
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
                        )
                    }
                    SettingsSegmentedRow(
                        options = SettingsCatalog.videoQualities,
                        selectedValue = trackPrefs.maxHeight,
                        onSelect = { height ->
                            onUpdateTrackPrefs { it.copy(maxHeight = height) }
                        },
                    )
                }

                SettingsInsetDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = "Default playback speed",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = SettingsCatalog.formatSpeed(trackPrefs.playbackSpeed),
                            style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                color = if (trackPrefs.playbackSpeed == 1.0f) MirrorColors.TextSecondary else MirrorColors.Accent,
                            ),
                        )
                    }
                    SettingsSegmentedRow(
                        options = SettingsCatalog.playbackSpeeds,
                        selectedValue = trackPrefs.playbackSpeed,
                        onSelect = { speed ->
                            onUpdateTrackPrefs { it.copy(playbackSpeed = speed) }
                        },
                    )
                }
            }
        }

        item(key = "playback_up_next") {
            val skipOptions = remember {
                SkipMode.entries.map { SettingsOption(it, it.label) }
            }
            SettingsSectionGroup(label = "EPISODES") {
                SettingsToggleRow(
                    title = "Auto-play next episode",
                    subtitle = "Starts a 10-second countdown at episode end",
                    checked = trackPrefs.autoNext,
                    onCheckedChange = { enabled ->
                        onUpdateTrackPrefs { it.copy(autoNext = enabled) }
                    },
                )
                SettingsInsetDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Intro & outro skip",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = when (trackPrefs.introSkipMode) {
                                SkipMode.MANUAL -> "Shows a Skip button when anime intros or outros are detected"
                                SkipMode.AUTO -> "Automatically skips detected intros and outros"
                                SkipMode.OFF -> "Disables intro and outro skip prompts"
                            },
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    SettingsSegmentedRow(
                        options = skipOptions,
                        selectedValue = trackPrefs.introSkipMode,
                        onSelect = { mode ->
                            onUpdateTrackPrefs {
                                it.copy(introSkipMode = mode, outroSkipMode = mode)
                            }
                        },
                    )
                }
            }
        }

        if (isCustomized) {
            item(key = "playback_reset") {
                OutlinedButton(
                    onClick = onResetDefaults,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = MirrorColors.Surface1,
                        contentColor = MirrorColors.TextSecondary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = "Reset Playback Defaults",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextSecondary),
                    )
                }
            }
        }
    }
}

// ============================================================================
// 3. AUDIO & SUBTITLES (with Live Cinema Subtitle Preview)
// ============================================================================

@Composable
private fun AudioSubtitlesSettingsContent(
    trackPrefs: TrackPrefs,
    onOpenAudioPicker: () -> Unit,
    onOpenSubtitlePicker: () -> Unit,
    onSelectSubtitleSize: (SubtitleSize) -> Unit,
    onSelectSubtitleStyle: (SubtitleStyle) -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Signature Element: Live Cinema Subtitle Preview
        item(key = "sub_live_preview") {
            SubtitleCinemaPreviewCard(trackPrefs = trackPrefs)
        }

        // Language preferences (Picker sheets for 5+ choices)
        item(key = "sub_languages") {
            SettingsSectionGroup(label = "DEFAULT TRACKS") {
                SettingsValueRow(
                    title = "Preferred audio language",
                    value = SettingsCatalog.audioLanguageLabel(trackPrefs.audioLang),
                    onClick = onOpenAudioPicker,
                )
                SettingsInsetDivider()
                SettingsValueRow(
                    title = "Preferred subtitles",
                    value = SettingsCatalog.subtitleLanguageLabel(trackPrefs.subtitleLang),
                    valueColor = if (trackPrefs.subtitlesOff) MirrorColors.TextTertiary else MirrorColors.TextPrimary,
                    onClick = onOpenSubtitlePicker,
                )
            }
        }

        // Subtitle Appearance (3-option segmented controls)
        item(key = "sub_appearance") {
            SettingsSectionGroup(label = "SUBTITLE APPEARANCE") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Text size",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    SettingsSegmentedRow(
                        options = SubtitleSize.entries.map { SettingsOption(it, it.label) },
                        selectedValue = trackPrefs.subtitleSize,
                        onSelect = onSelectSubtitleSize,
                    )
                }

                SettingsInsetDivider()

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = "Caption background",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    SettingsSegmentedRow(
                        options = SubtitleStyle.entries.map { SettingsOption(it, it.label) },
                        selectedValue = trackPrefs.subtitleStyle,
                        onSelect = onSelectSubtitleStyle,
                    )
                }
            }
        }
    }
}

@Composable
private fun SubtitleCinemaPreviewCard(trackPrefs: TrackPrefs) {
    val previewFontSp = when (trackPrefs.subtitleSize) {
        SubtitleSize.SMALL -> 13.sp
        SubtitleSize.MEDIUM -> 16.sp
        SubtitleSize.LARGE -> 19.sp
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(142.dp)
            .clip(RoundedCornerShape(CardRadius))
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF17161B),
                        Color(0xFF0C0C10),
                        Color(0xFF060608),
                    ),
                ),
            )
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(CardRadius))
            .padding(14.dp),
    ) {
        // Subtle cinema metadata tag in top-start
        Row(
            modifier = Modifier.align(Alignment.TopStart),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(if (trackPrefs.subtitlesOff) MirrorColors.TextTertiary else MirrorColors.Accent),
            )
            Text(
                text = if (trackPrefs.subtitlesOff) {
                    "SUBTITLES OFF BY DEFAULT"
                } else {
                    "PREVIEW · ${trackPrefs.subtitleSize.label.uppercase()} · ${trackPrefs.subtitleStyle.label.uppercase()}"
                },
                style = MaterialTheme.typography.labelSmall.copy(
                    color = MirrorColors.TextTertiary,
                    letterSpacing = 0.7.sp,
                ),
            )
        }

        // Bottom-centered rendered subtitle matching PlayerActivity styling
        val sampleModifier = when (trackPrefs.subtitleStyle) {
            SubtitleStyle.SHADOW -> Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
            SubtitleStyle.PILL -> Modifier
                .clip(RoundedCornerShape(100.dp))
                .background(Color(0xBF000000))
                .padding(horizontal = 14.dp, vertical = 6.dp)
            SubtitleStyle.BOX -> Modifier
                .clip(RoundedCornerShape(4.dp))
                .background(Color(0xDC000000))
                .padding(horizontal = 12.dp, vertical = 5.dp)
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 8.dp)
                .then(sampleModifier),
        ) {
            Text(
                text = "We used to look up at the sky and wonder.",
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = previewFontSp,
                    lineHeight = (previewFontSp.value * 1.32f).sp,
                    fontWeight = FontWeight.Medium,
                    color = if (trackPrefs.subtitlesOff) {
                        MirrorColors.TextTertiary
                    } else {
                        MirrorColors.TextPrimary
                    },
                    shadow = if (trackPrefs.subtitleStyle == SubtitleStyle.SHADOW) {
                        Shadow(
                            color = Color(0xEE000000),
                            offset = Offset(0f, 2f),
                            blurRadius = 6f,
                        )
                    } else {
                        null
                    },
                ),
                textAlign = TextAlign.Center,
            )
        }
    }
}

// ============================================================================
// 4. OFFLINE DOWNLOADS
// ============================================================================

@Composable
private fun DownloadsSettingsContent(
    downloadPrefs: DownloadPrefs,
    storageStats: StorageStats,
    onUpdateDownloadPrefs: ((DownloadPrefs) -> DownloadPrefs) -> Unit,
    onOpenQualityPicker: () -> Unit,
) {
    val total = storageStats.totalDeviceBytes.coerceAtLeast(1L)
    val mirrorFrac = (storageStats.usedByMirrorBytes.toFloat() / total.toFloat()).coerceIn(0f, 1f)
    val usedDeviceFrac = ((total - storageStats.freeDeviceBytes).toFloat() / total.toFloat()).coerceIn(0f, 1f)

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Compact Storage Snapshot Strip
        item(key = "dl_storage_strip") {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(CardRadius))
                    .background(MirrorColors.Surface1)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(CardRadius))
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${DownloadFormatters.formatBytes(storageStats.usedByMirrorBytes)} used by Mirror",
                        style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle),
                    )
                    Text(
                        text = "${DownloadFormatters.formatBytes(storageStats.freeDeviceBytes)} free",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle),
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(MirrorColors.Surface3),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(usedDeviceFrac)
                            .height(5.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.TextTertiary.copy(alpha = 0.45f)),
                    )
                    if (storageStats.usedByMirrorBytes > 0L) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(mirrorFrac.coerceAtLeast(0.02f))
                                .height(5.dp)
                                .clip(CircleShape)
                                .background(MirrorColors.Accent),
                        )
                    }
                }
            }
        }

        // Quality & Concurrency
        item(key = "dl_quality_speed") {
            SettingsSectionGroup(label = "QUALITY & QUEUE") {
                SettingsValueRow(
                    title = "Default download quality",
                    value = SettingsCatalog.downloadQualityLongLabel(downloadPrefs.defaultQualityHeight),
                    onClick = onOpenQualityPicker,
                )
                SettingsInsetDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Simultaneous downloads",
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = "Maximum episodes or movies downloaded at once",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    SettingsSegmentedRow(
                        options = SettingsCatalog.concurrencyOptions.map {
                            SettingsOption(it.value, "${it.value} at once")
                        },
                        selectedValue = downloadPrefs.maxConcurrentDownloads,
                        onSelect = { count ->
                            onUpdateDownloadPrefs { it.copy(maxConcurrentDownloads = count) }
                        },
                    )
                }
            }
        }

        // Network & Storage toggles
        item(key = "dl_behavior") {
            SettingsSectionGroup(label = "NETWORK & FILES") {
                SettingsToggleRow(
                    title = "Wi-Fi only downloads",
                    subtitle = "Pauses active downloads automatically on mobile data",
                    checked = downloadPrefs.wifiOnly,
                    onCheckedChange = { enabled ->
                        onUpdateDownloadPrefs { it.copy(wifiOnly = enabled) }
                    },
                )
                SettingsInsetDivider()
                SettingsToggleRow(
                    title = "Save MP4 to Movies/Mirror",
                    subtitle = "Play downloaded videos outside Mirror in Gallery or VLC",
                    checked = downloadPrefs.exportToGallery,
                    onCheckedChange = { enabled ->
                        onUpdateDownloadPrefs { it.copy(exportToGallery = enabled) }
                    },
                )
                SettingsInsetDivider()
                SettingsToggleRow(
                    title = "Auto-delete watched downloads",
                    subtitle = "Deletes completed files automatically after you finish them",
                    checked = downloadPrefs.autoDeleteWatched,
                    onCheckedChange = { enabled ->
                        onUpdateDownloadPrefs { it.copy(autoDeleteWatched = enabled) }
                    },
                )
            }
        }
    }
}

// ============================================================================
// 5. SERVER & ENDPOINT (Isolated Deferred-Submit Form)
// ============================================================================

@Composable
private fun NetworkSettingsContent(
    baseUrl: String,
    requestedWith: String,
    referer: String,
    isDirty: Boolean,
    isCustomSaved: Boolean,
    activeTv: SavedTvDevice?,
    onBaseUrlChange: (String) -> Unit,
    onRequestedWithChange: (String) -> Unit,
    onRefererChange: (String) -> Unit,
    onSave: () -> Unit,
    onReset: () -> Unit,
) {
    val focusManager = LocalFocusManager.current
    val baseUrlError = remember(baseUrl) { SettingsCatalog.validateUrlField(baseUrl, "Base URL") }
    val refererError = remember(referer) { SettingsCatalog.validateUrlField(referer, "Stream Referer") }
    val requestedWithError = if (requestedWith.isBlank()) "Header value is required" else null
    val formValid = baseUrlError == null && refererError == null && requestedWithError == null
    val isCurrentlyDefault = baseUrl.trim() == ApiConfig.DEFAULT_BASE_URL &&
        requestedWith.trim() == ApiConfig.DEFAULT_REQUESTED_WITH &&
        referer.trim() == ApiConfig.DEFAULT_STREAM_REFERER

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "net_note") {
            val noteText = buildString {
                if (isCustomSaved) {
                    append("Custom endpoint override is active. ")
                } else {
                    append("Only change these if upstream domains or headers rotate. ")
                }
                if (activeTv != null) {
                    append("Saving clears catalog cache and syncs to ${activeTv.name}.")
                } else {
                    append("Saving clears the catalog cache immediately.")
                }
            }
            Text(
                text = noteText,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = if (isCustomSaved) MirrorColors.Accent else MirrorColors.TextSecondary,
                ),
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }

        item(key = "net_form") {
            SettingsSectionGroup(label = "ENDPOINT CONFIGURATION") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SettingsTextField(
                        value = baseUrl,
                        onValueChange = onBaseUrlChange,
                        label = "Base URL",
                        errorMessage = baseUrlError,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Next,
                    )
                    SettingsTextField(
                        value = requestedWith,
                        onValueChange = onRequestedWithChange,
                        label = "x-requested-with Header",
                        errorMessage = requestedWithError,
                        keyboardType = KeyboardType.Ascii,
                        imeAction = ImeAction.Next,
                    )
                    SettingsTextField(
                        value = referer,
                        onValueChange = onRefererChange,
                        label = "Stream Referer",
                        errorMessage = refererError,
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                        onDone = {
                            focusManager.clearFocus()
                            if (isDirty && formValid) onSave()
                        },
                    )

                    Spacer(Modifier.height(2.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedButton(
                            onClick = {
                                focusManager.clearFocus()
                                onReset()
                            },
                            enabled = !isCurrentlyDefault || isCustomSaved,
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                            colors = ButtonDefaults.outlinedButtonColors(
                                containerColor = MirrorColors.Surface2,
                                contentColor = MirrorColors.TextPrimary,
                                disabledContainerColor = MirrorColors.Surface1,
                                disabledContentColor = MirrorColors.TextTertiary,
                            ),
                            modifier = Modifier.height(48.dp),
                        ) {
                            Text("Reset Defaults")
                        }
                        Button(
                            onClick = {
                                focusManager.clearFocus()
                                onSave()
                            },
                            enabled = isDirty && formValid,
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
                            Text(
                                text = "Save Endpoint",
                                style = MaterialTheme.typography.labelLarge.copy(
                                    color = if (isDirty && formValid) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// 6. STORAGE & PRIVACY
// ============================================================================

@Composable
private fun StoragePrivacySettingsContent(
    storageStats: StorageStats,
    imageCacheBytes: Long,
    clearingCache: Boolean,
    recentSearchesCount: Int,
    watchHistoryCount: Int,
    onOpenDownloads: () -> Unit,
    onClearCache: () -> Unit,
    onRequestClearSearches: () -> Unit,
    onRequestClearHistory: () -> Unit,
) {
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Safe Cache & Downloads section
        item(key = "storage_cache") {
            SettingsSectionGroup(label = "STORAGE & CACHE") {
                SettingsActionRow(
                    icon = Icons.Rounded.CleaningServices,
                    title = "Artwork & catalog cache",
                    subtitle = if (imageCacheBytes > 0L) {
                        "${DownloadFormatters.formatBytes(imageCacheBytes)} on disk · Re-downloads as you browse"
                    } else {
                        "In-memory feed & poster cache"
                    },
                    actionLabel = if (clearingCache) "Clearing…" else "Clear",
                    actionEnabled = !clearingCache,
                    onAction = onClearCache,
                )
                SettingsInsetDivider()
                SettingsNavRow(
                    icon = Icons.Rounded.Download,
                    title = "Downloaded videos",
                    summary = if (storageStats.usedByMirrorBytes > 0L) {
                        "${DownloadFormatters.formatBytes(storageStats.usedByMirrorBytes)} used · Manage in Downloads"
                    } else {
                        "No offline downloads"
                    },
                    onClick = onOpenDownloads,
                )
            }
        }

        // Isolated Destructive Activity Zone
        item(key = "storage_privacy") {
            SettingsSectionGroup(label = "LOCAL ACTIVITY") {
                SettingsActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = "Recent searches",
                    subtitle = if (recentSearchesCount > 0) {
                        "$recentSearchesCount saved ${if (recentSearchesCount == 1) "search" else "searches"}"
                    } else {
                        "No recent searches"
                    },
                    actionLabel = "Clear",
                    actionEnabled = recentSearchesCount > 0,
                    destructive = true,
                    onAction = onRequestClearSearches,
                )
                SettingsInsetDivider()
                SettingsActionRow(
                    icon = Icons.Rounded.DeleteOutline,
                    title = "Watch history",
                    subtitle = if (watchHistoryCount > 0) {
                        "$watchHistoryCount ${if (watchHistoryCount == 1) "title" else "titles"} · Also clears Continue Watching"
                    } else {
                        "No watch history"
                    },
                    actionLabel = "Clear",
                    actionEnabled = watchHistoryCount > 0,
                    destructive = true,
                    onAction = onRequestClearHistory,
                )
            }
        }
    }
}

// ============================================================================
// 7. UPDATES & ABOUT
// ============================================================================

@Composable
private fun UpdatesAboutSettingsContent(
    autoUpdate: Boolean,
    updateState: UpdateState,
    onToggleAutoUpdate: (Boolean) -> Unit,
    onCheckForUpdate: () -> Unit,
    onDownloadUpdate: (UpdateInfo) -> Unit,
    onInstallUpdate: (File) -> Unit,
    onOpenReleaseUrl: (String) -> Unit,
    discordInviteAvailable: Boolean,
    onOpenDiscord: () -> Unit,
) {
    var notesExpanded by remember { mutableStateOf(false) }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(
            start = MirrorDimens.ScreenHorizontal,
            end = MirrorDimens.ScreenHorizontal,
            top = 16.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        item(key = "upd_main") {
            SettingsSectionGroup(label = "APP UPDATES") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp),
                        ) {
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
                                style = MaterialTheme.typography.titleMedium.merge(TabularNumberStyle).copy(
                                    color = when (updateState) {
                                        is UpdateState.Available, is UpdateState.Downloaded -> MirrorColors.Accent
                                        is UpdateState.Error -> MirrorColors.Danger
                                        else -> MirrorColors.TextPrimary
                                    },
                                ),
                            )
                            val detailLine = when (updateState) {
                                is UpdateState.Available -> updateState.info.apkName
                                    ?.let { name ->
                                        val size = updateState.info.apkSize?.takeIf { it > 0L }
                                            ?.let { " · ${DownloadFormatters.formatBytes(it)}" }
                                            .orEmpty()
                                        "$name$size"
                                    } ?: "Available on GitHub Releases"
                                is UpdateState.Downloading -> buildString {
                                    append(DownloadFormatters.formatBytes(updateState.downloadedBytes))
                                    if (updateState.totalBytes > 0L) {
                                        append(" / ${DownloadFormatters.formatBytes(updateState.totalBytes)} (${(updateState.progress * 100).toInt()}%)")
                                    }
                                }
                                is UpdateState.Downloaded -> "Tap Install Update to upgrade this app"
                                is UpdateState.Error -> updateState.message
                                else -> "Checks releases on github.com/devxsaurav/mirror"
                            }
                            Text(
                                text = detailLine,
                                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
                            )
                        }

                        if (updateState is UpdateState.Checking) {
                            CircularProgressIndicator(
                                color = MirrorColors.Accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                    }

                    if (updateState is UpdateState.Downloading) {
                        LinearProgressIndicator(
                            progress = { updateState.progress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(5.dp)
                                .clip(CircleShape),
                            color = MirrorColors.Accent,
                            trackColor = MirrorColors.Surface3,
                        )
                    }

                    // Primary Update Action
                    when (updateState) {
                        is UpdateState.Available -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (updateState.info.apkUrl != null) {
                                    Button(
                                        onClick = { onDownloadUpdate(updateState.info) },
                                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MirrorColors.ActionPrimaryBg,
                                            contentColor = MirrorColors.ActionPrimaryFg,
                                        ),
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(46.dp),
                                    ) {
                                        Text(
                                            text = "Download v${updateState.info.latestVersion}",
                                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                                        )
                                    }
                                    OutlinedButton(
                                        onClick = { onOpenReleaseUrl(updateState.info.releaseUrl) },
                                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                        border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                                        colors = ButtonDefaults.outlinedButtonColors(
                                            containerColor = MirrorColors.Surface2,
                                            contentColor = MirrorColors.TextPrimary,
                                        ),
                                        modifier = Modifier.height(46.dp),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                            contentDescription = "Open GitHub release",
                                            modifier = Modifier.size(17.dp),
                                        )
                                    }
                                } else {
                                    Button(
                                        onClick = { onOpenReleaseUrl(updateState.info.releaseUrl) },
                                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MirrorColors.ActionPrimaryBg,
                                            contentColor = MirrorColors.ActionPrimaryFg,
                                        ),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(46.dp),
                                    ) {
                                        Text(
                                            text = "Open Release on GitHub",
                                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                                        )
                                    }
                                }
                            }
                        }

                        is UpdateState.Downloaded -> {
                            Button(
                                onClick = { onInstallUpdate(updateState.apkFile) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                Text(
                                    text = "Install Update",
                                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg),
                                )
                            }
                        }

                        is UpdateState.Downloading, is UpdateState.Checking -> Unit

                        else -> {
                            OutlinedButton(
                                onClick = onCheckForUpdate,
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                                colors = ButtonDefaults.outlinedButtonColors(
                                    containerColor = MirrorColors.Surface2,
                                    contentColor = MirrorColors.TextPrimary,
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(46.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                )
                                Spacer(Modifier.width(7.dp))
                                Text(
                                    text = if (updateState is UpdateState.Error) "Retry Update Check" else "Check for Updates",
                                    style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                                )
                            }
                        }
                    }

                    // Expandable Release Notes when available
                    val notes = when (updateState) {
                        is UpdateState.Available -> updateState.info.releaseNotes
                        is UpdateState.Downloaded -> updateState.info.releaseNotes
                        else -> ""
                    }.trim()
                    if (notes.isNotBlank()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MirrorColors.Surface2)
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp)),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { notesExpanded = !notesExpanded }
                                    .padding(horizontal = 12.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Release notes",
                                    style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
                                )
                                Icon(
                                    imageVector = if (notesExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                                    contentDescription = if (notesExpanded) "Collapse release notes" else "Expand release notes",
                                    tint = MirrorColors.TextSecondary,
                                    modifier = Modifier.size(18.dp),
                                )
                            }
                            AnimatedVisibility(visible = notesExpanded) {
                                Text(
                                    text = notes,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier
                                        .padding(horizontal = 12.dp)
                                        .padding(bottom = 12.dp),
                                )
                            }
                        }
                    }
                }

                SettingsInsetDivider()

                SettingsToggleRow(
                    title = "Auto-check on launch",
                    subtitle = "Check GitHub Releases automatically when Mirror starts",
                    checked = autoUpdate,
                    onCheckedChange = onToggleAutoUpdate,
                )
            }
        }

        item(key = "upd_about") {
            SettingsSectionGroup(label = "ABOUT") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Version", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodyMedium.merge(TabularNumberStyle),
                    )
                }
                SettingsInsetDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clickable { onOpenReleaseUrl(GITHUB_REPO_URL) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("GitHub repository", style = MaterialTheme.typography.titleMedium)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = "devxsaurav/mirror",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open GitHub repository",
                            tint = MirrorColors.TextTertiary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                SettingsInsetDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .defaultMinSize(minHeight = 52.dp)
                        .clickable(role = Role.Button, onClick = onOpenDiscord)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text("Discord community", style = MaterialTheme.typography.titleMedium)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = if (discordInviteAvailable) "Join server" else "Unavailable",
                            style = MaterialTheme.typography.bodyMedium.copy(
                                color = if (discordInviteAvailable) MirrorColors.TextSecondary else MirrorColors.TextTertiary,
                            ),
                        )
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = "Open Discord community invitation",
                            tint = MirrorColors.TextTertiary,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                SettingsInsetDivider()
                Text(
                    text = "Mirror is an independent client. All media and catalog APIs are third-party services outside our control.",
                    style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextTertiary),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                )
            }
        }
    }
}

// ============================================================================
// REUSABLE SETTINGS PRIMITIVES
// ============================================================================

@Composable
private fun SettingsSectionGroup(
    label: String,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
                color = MirrorColors.TextTertiary,
            ),
            modifier = Modifier
                .padding(start = 6.dp)
                .semantics { heading() },
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(CardRadius))
                .background(MirrorColors.Surface1)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(CardRadius)),
            content = content,
        )
    }
}

@Composable
private fun SettingsInsetDivider() {
    HorizontalDivider(
        thickness = 0.75.dp,
        color = MirrorColors.Hairline,
        modifier = Modifier.padding(horizontal = 16.dp),
    )
}

@Composable
private fun SettingsNavRow(
    icon: ImageVector,
    title: String,
    summary: String,
    onClick: () -> Unit,
    iconTint: Color = MirrorColors.TextPrimary,
    summaryColor: Color = MirrorColors.TextSecondary,
    statusDotColor: Color? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MirrorColors.Surface2)
                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(19.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(statusDotColor),
                    )
                }
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(
                        color = summaryColor,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Icon(
            imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
            contentDescription = null,
            tint = MirrorColors.TextTertiary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun SettingsValueRow(
    title: String,
    value: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    valueColor: Color = MirrorColors.TextPrimary,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = valueColor,
                    fontWeight = FontWeight.Medium,
                ),
            )
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.KeyboardArrowRight,
                contentDescription = null,
                tint = MirrorColors.TextTertiary,
                modifier = Modifier.size(19.dp),
            )
        }
    }
}

@Composable
private fun SettingsToggleRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 60.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 14.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
        Switch(
            checked = checked,
            onCheckedChange = null, // Handled by parent toggleable row for full-row accessibility
            colors = SwitchDefaults.colors(
                checkedThumbColor = MirrorColors.Canvas,
                checkedTrackColor = MirrorColors.Accent,
                checkedBorderColor = Color.Transparent,
                uncheckedThumbColor = MirrorColors.TextSecondary,
                uncheckedTrackColor = MirrorColors.Surface3,
                uncheckedBorderColor = MirrorColors.Hairline,
            ),
        )
    }
}

@Composable
private fun SettingsActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    actionLabel: String,
    actionEnabled: Boolean = true,
    destructive: Boolean = false,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(if (destructive && actionEnabled) MirrorColors.DangerMuted else MirrorColors.Surface2)
                .border(
                    0.75.dp,
                    if (destructive && actionEnabled) MirrorColors.Danger.copy(alpha = 0.35f) else MirrorColors.Hairline,
                    RoundedCornerShape(10.dp),
                ),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = when {
                    !actionEnabled -> MirrorColors.TextTertiary
                    destructive -> MirrorColors.Danger
                    else -> MirrorColors.TextPrimary
                },
                modifier = Modifier.size(18.dp),
            )
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle),
            )
        }

        OutlinedButton(
            onClick = onAction,
            enabled = actionEnabled,
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
            border = BorderStroke(
                0.75.dp,
                when {
                    !actionEnabled -> MirrorColors.Hairline
                    destructive -> MirrorColors.Danger.copy(alpha = 0.4f)
                    else -> MirrorColors.Hairline
                },
            ),
            colors = ButtonDefaults.outlinedButtonColors(
                containerColor = when {
                    !actionEnabled -> MirrorColors.Surface1
                    destructive -> MirrorColors.DangerMuted
                    else -> MirrorColors.Surface2
                },
                contentColor = if (destructive) MirrorColors.Danger else MirrorColors.TextPrimary,
                disabledContainerColor = MirrorColors.Surface1,
                disabledContentColor = MirrorColors.TextTertiary,
            ),
            modifier = Modifier.height(40.dp),
        ) {
            Text(
                text = actionLabel,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontSize = 13.sp,
                    color = when {
                        !actionEnabled -> MirrorColors.TextTertiary
                        destructive -> MirrorColors.Danger
                        else -> MirrorColors.TextPrimary
                    },
                ),
            )
        }
    }
}

@Composable
private fun <T> SettingsSegmentedRow(
    options: List<SettingsOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
) {
    // Concentric radius: outer 10dp, padding 3dp, inner 7dp.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectableGroup()
            .clip(RoundedCornerShape(10.dp))
            .background(MirrorColors.Canvas)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        options.forEach { option ->
            val selected = option.value == selectedValue
            Box(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 42.dp)
                    .clip(RoundedCornerShape(7.dp))
                    .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
                    .then(
                        if (selected) {
                            Modifier.border(
                                0.75.dp,
                                MirrorColors.Accent.copy(alpha = 0.65f),
                                RoundedCornerShape(7.dp),
                            )
                        } else {
                            Modifier
                        },
                    )
                    .selectable(
                        selected = selected,
                        role = Role.RadioButton,
                        onClick = { onSelect(option.value) },
                    )
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = option.label,
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                        color = if (selected) MirrorColors.Accent else MirrorColors.TextSecondary,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun SettingsTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    errorMessage: String?,
    keyboardType: KeyboardType,
    imeAction: ImeAction,
    onDone: (() -> Unit)? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            label = { Text(label) },
            isError = errorMessage != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = keyboardType,
                imeAction = imeAction,
                autoCorrectEnabled = false,
            ),
            keyboardActions = KeyboardActions(
                onDone = { onDone?.invoke() },
            ),
            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
            colors = OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MirrorColors.Canvas,
                unfocusedContainerColor = MirrorColors.Canvas,
                errorContainerColor = MirrorColors.Canvas,
                focusedBorderColor = MirrorColors.Accent,
                unfocusedBorderColor = MirrorColors.Hairline,
                errorBorderColor = MirrorColors.Danger,
                focusedTextColor = MirrorColors.TextPrimary,
                unfocusedTextColor = MirrorColors.TextPrimary,
                focusedLabelColor = MirrorColors.Accent,
                unfocusedLabelColor = MirrorColors.TextSecondary,
                errorLabelColor = MirrorColors.Danger,
                cursorColor = MirrorColors.Accent,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .semantics { contentDescription = label },
        )
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Danger),
                modifier = Modifier.padding(start = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SettingsOptionPickerSheet(
    title: String,
    options: List<SettingsOption<T>>,
    selectedValue: T,
    onSelect: (T) -> Unit,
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
                .padding(bottom = 16.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 12.dp),
            )
            HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup(),
                contentPadding = PaddingValues(vertical = 6.dp),
            ) {
                items(options) { option ->
                    val selected = option.value == selectedValue
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .defaultMinSize(minHeight = 52.dp)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = { onSelect(option.value) },
                            )
                            .background(if (selected) MirrorColors.AccentMuted.copy(alpha = 0.14f) else Color.Transparent)
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = option.label,
                                style = MaterialTheme.typography.titleMedium.copy(
                                    color = if (selected) MirrorColors.Accent else MirrorColors.TextPrimary,
                                ),
                            )
                            if (!option.description.isNullOrBlank()) {
                                Text(
                                    text = option.description,
                                    style = MaterialTheme.typography.bodySmall,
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
            }
        }
    }
}

@Composable
private fun SettingsConfirmDialog(
    title: String,
    body: String,
    confirmLabel: String,
    destructive: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(16.dp),
        title = {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
            )
        },
        text = {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
            )
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel", color = MirrorColors.TextSecondary)
            }
        },
        confirmButton = {
            Button(
                onClick = onConfirm,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (destructive) MirrorColors.Danger else MirrorColors.ActionPrimaryBg,
                    contentColor = if (destructive) MirrorColors.TextPrimary else MirrorColors.ActionPrimaryFg,
                ),
            ) {
                Text(
                    text = confirmLabel,
                    style = MaterialTheme.typography.labelLarge.copy(
                        color = if (destructive) MirrorColors.TextPrimary else MirrorColors.ActionPrimaryFg,
                    ),
                )
            }
        },
    )
}

private fun directorySizeBytes(dir: File): Long {
    if (!dir.exists()) return 0L
    if (dir.isFile) return dir.length()
    var total = 0L
    dir.walkTopDown().forEach { f ->
        if (f.isFile) total += f.length()
    }
    return total
}
