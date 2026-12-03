package com.personal.mirror.tv

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.update.InstallApkResult
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.player.TvPlayerActivity
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvOtpDialog
import com.personal.mirror.tv.ui.screens.TvDetailScreen
import com.personal.mirror.tv.ui.screens.TvHomeScreen
import com.personal.mirror.tv.ui.screens.TvLibraryScreen
import com.personal.mirror.tv.ui.screens.TvRemoteScreen
import com.personal.mirror.tv.ui.screens.TvSearchScreen
import com.personal.mirror.tv.ui.screens.TvSettingsScreen
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import kotlinx.coroutines.launch

private enum class TvNavDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.CollectionsBookmark),
    REMOTE("Phone", Icons.Rounded.CastConnected),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private data class TvDetailRoute(val ott: Ott, val id: String)

class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TvMirrorTheme {
                TvRoot()
            }
        }
    }
}

@Composable
private fun TvRoot() {
    val app = TvMirrorApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentDest by rememberSaveable { mutableStateOf(TvNavDestination.HOME) }
    var selectedOtt by rememberSaveable { mutableStateOf(Ott.NF) }
    val detailStack = remember { mutableStateListOf<TvDetailRoute>() }

    val bookmarks by app.local.bookmarks.collectAsState()
    val watchHistory by app.local.watchHistory.collectAsState()
    val recentSearches by app.local.recentSearches.collectAsState()
    val userToken by app.prefs.userToken.collectAsState()
    val updateState by app.updater.state.collectAsState()

    val castRunning by app.castController.isRunning.collectAsState()
    val pairedClients by app.castController.pairedClients.collectAsState()

    var showOtpDialog by remember { mutableStateOf(false) }
    var pendingPlay by remember { mutableStateOf<PlayRequest?>(null) }
    var otpImageUrl by remember { mutableStateOf<String?>(null) }
    var otpLoading by remember { mutableStateOf(false) }
    var otpSubmitting by remember { mutableStateOf(false) }
    var otpError by remember { mutableStateOf<String?>(null) }

    fun loadOtpImage() {
        otpLoading = true
        otpError = null
        scope.launch {
            runCatching { app.api.loginImage() }
                .onSuccess { otpImageUrl = it }
                .onFailure { otpError = it.message ?: "Unable to fetch OTP image" }
            otpLoading = false
        }
    }

    fun requestOtp(forPlay: PlayRequest? = null) {
        pendingPlay = forPlay
        showOtpDialog = true
        loadOtpImage()
    }

    fun launchPlayer(req: PlayRequest, bypassTokenGate: Boolean = false) {
        if (!bypassTokenGate && app.prefs.currentToken().isBlank()) {
            requestOtp(forPlay = req)
            return
        }
        context.startActivity(TvPlayerActivity.createIntent(context, req))
    }

    // Listen for Phone -> TV cast commands!
    LaunchedEffect(Unit) {
        app.castController.incomingPlay.collect { cmd ->
            Toast.makeText(context, "Playing from Phone: ${cmd.title}", Toast.LENGTH_SHORT).show()
            launchPlayer(cmd.toPlayRequest(), bypassTokenGate = false)
        }
    }

    LaunchedEffect(Unit) {
        app.castController.notifications.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    LaunchedEffect(Unit) {
        if (app.prefs.currentAutoUpdate()) {
            app.updater.checkForUpdate(silent = true)
        }
    }

    fun resolveNextInBackground(entry: WatchHistoryEntry) {
        scope.launch {
            when (
                val res = resolveNextEpisodeFromApi(
                    api = app.api,
                    ott = entry.ott,
                    titleId = entry.titleId,
                    lastSeasonId = entry.lastSeasonId,
                    lastSeasonNum = entry.lastSeasonNum,
                    lastContentId = entry.lastContentId,
                    lastEpisodeNum = entry.lastEpisodeNum,
                )
            ) {
                is NextEpisodeResolution.Next -> app.local.updateNextEpisodeAsync(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    expectedLastContentId = entry.lastContentId,
                    next = res.ref,
                    seriesFinished = false,
                )
                NextEpisodeResolution.SeriesFinished -> app.local.updateNextEpisodeAsync(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    expectedLastContentId = entry.lastContentId,
                    next = null,
                    seriesFinished = true,
                )
                NextEpisodeResolution.Unknown -> Unit
            }
        }
    }

    fun resumeHistory(entry: WatchHistoryEntry) {
        val completed = TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
        if (!entry.isSeries) {
            launchPlayer(
                PlayRequest(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    title = entry.title,
                    isSeries = false,
                    poster = entry.poster,
                    backdrop = entry.backdrop,
                    contentId = entry.lastContentId,
                    seasonId = "",
                    seasonNum = 0,
                    episodeNum = 0,
                    episodeTitle = "",
                    stillUrl = entry.backdrop.ifBlank { entry.poster },
                    startPositionMs = if (completed) 0L else entry.positionMs,
                ),
            )
            return
        }
        if (!completed) {
            launchPlayer(
                PlayRequest(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    title = entry.title,
                    isSeries = true,
                    poster = entry.poster,
                    backdrop = entry.backdrop,
                    contentId = entry.lastContentId,
                    seasonId = entry.lastSeasonId,
                    seasonNum = entry.lastSeasonNum,
                    episodeNum = entry.lastEpisodeNum,
                    episodeTitle = entry.lastEpisodeTitle,
                    stillUrl = entry.backdrop.ifBlank { entry.poster },
                    startPositionMs = entry.positionMs,
                ),
            )
            return
        }
        if (entry.nextContentId.isNotEmpty()) {
            launchPlayer(
                PlayRequest(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    title = entry.title,
                    isSeries = true,
                    poster = entry.poster,
                    backdrop = entry.backdrop,
                    contentId = entry.nextContentId,
                    seasonId = entry.nextSeasonId,
                    seasonNum = entry.nextSeasonNum,
                    episodeNum = entry.nextEpisodeNum,
                    episodeTitle = entry.nextEpisodeTitle,
                    stillUrl = entry.nextStillUrl.ifBlank { entry.backdrop.ifBlank { entry.poster } },
                    startPositionMs = 0L,
                ),
            )
            return
        }
        detailStack.add(TvDetailRoute(entry.ott, entry.titleId))
    }

    BackHandler(enabled = detailStack.isNotEmpty() || currentDest != TvNavDestination.HOME) {
        if (detailStack.isNotEmpty()) {
            detailStack.removeAt(detailStack.lastIndex)
        } else {
            currentDest = TvNavDestination.HOME
        }
    }

    val topDetail = detailStack.lastOrNull()
    if (topDetail != null) {
        val isBookmarked = bookmarks.any { it.ott == topDetail.ott && it.titleId == topDetail.id }
        val hist = watchHistory.firstOrNull { it.ott == topDetail.ott && it.titleId == topDetail.id }
        TvDetailScreen(
            ott = topDetail.ott,
            titleId = topDetail.id,
            api = app.api,
            local = app.local,
            isBookmarked = isBookmarked,
            historyEntry = hist,
            onBack = { detailStack.removeAt(detailStack.lastIndex) },
            onToggleBookmark = { d -> scope.launch { app.local.toggleBookmark(d) } },
            onPlay = { req -> launchPlayer(req) },
            onOpenRelated = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
        )
    } else {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(TvColors.Canvas),
        ) {
            TvNavigationRail(
                current = currentDest,
                castRunning = castRunning,
                onSelect = { currentDest = it },
            )
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when (currentDest) {
                    TvNavDestination.HOME -> TvHomeScreen(
                        api = app.api,
                        selectedOtt = selectedOtt,
                        onSelectOtt = { selectedOtt = it },
                        continueWatching = watchHistory,
                        bookmarks = bookmarks,
                        hasToken = userToken.isNotBlank(),
                        castRunning = castRunning,
                        pairedPhoneCount = pairedClients.size,
                        onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                        onResumeHistory = ::resumeHistory,
                        onResolveNextEpisode = ::resolveNextInBackground,
                        onToggleHeroBookmark = { slide ->
                            scope.launch {
                                val detail = runCatching { app.api.title(slide.ott, slide.id) }.getOrNull()
                                if (detail != null) {
                                    app.local.toggleBookmark(detail)
                                } else {
                                    app.local.toggleBookmarkSimple(
                                        ott = slide.ott,
                                        titleId = slide.id,
                                        title = "Saved Title",
                                        isSeries = false,
                                        poster = slide.img,
                                        backdrop = slide.img,
                                        rating = slide.rating,
                                    )
                                }
                            }
                        },
                        onOpenRemote = { currentDest = TvNavDestination.REMOTE },
                        onOpenOtp = { requestOtp() },
                    )

                    TvNavDestination.SEARCH -> TvSearchScreen(
                        api = app.api,
                        recentSearches = recentSearches,
                        onRecordSearch = { q -> scope.launch { app.local.recordSearch(q) } },
                        onClearSearches = { scope.launch { app.local.clearSearchHistory() } },
                        onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                    )

                    TvNavDestination.LIBRARY -> TvLibraryScreen(
                        bookmarks = bookmarks,
                        history = watchHistory,
                        onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                        onResumeHistory = ::resumeHistory,
                        onClearHistory = { scope.launch { app.local.clearHistory() } },
                    )

                    TvNavDestination.REMOTE -> TvRemoteScreen(
                        castController = app.castController,
                    )

                    TvNavDestination.SETTINGS -> TvSettingsScreen(
                        prefs = app.prefs,
                        streamingProfile = app.streamingProfile,
                        updateState = updateState,
                        onOpenOtp = { requestOtp() },
                        onCheckUpdates = { scope.launch { app.updater.checkForUpdate(silent = false) } },
                        onDownloadUpdate = { info -> scope.launch { app.updater.downloadUpdate(info) } },
                        onInstallUpdate = { file ->
                            when (app.updater.installApk(context, file)) {
                                InstallApkResult.LAUNCHED -> Unit
                                InstallApkResult.NEEDS_PERMISSION -> Toast.makeText(
                                    context,
                                    "Allow Mirror TV to install unknown apps, then try again",
                                    Toast.LENGTH_LONG,
                                ).show()
                                InstallApkResult.FAILED -> Toast.makeText(
                                    context,
                                    "Could not launch APK installer",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    )
                }
            }
        }
    }

    if (showOtpDialog) {
        TvOtpDialog(
            imageUrl = otpImageUrl,
            loadingImage = otpLoading,
            submitting = otpSubmitting,
            error = otpError,
            onRefreshImage = { loadOtpImage() },
            onSubmit = { code ->
                otpSubmitting = true
                otpError = null
                scope.launch {
                    runCatching { app.api.login(code) }
                        .onSuccess { token ->
                            app.prefs.saveToken(token)
                            showOtpDialog = false
                            val toPlay = pendingPlay
                            pendingPlay = null
                            if (toPlay != null) {
                                launchPlayer(toPlay, bypassTokenGate = true)
                            }
                        }
                        .onFailure { err ->
                            otpError = err.message ?: "Invalid OTP code"
                        }
                    otpSubmitting = false
                }
            },
            onDismiss = {
                showOtpDialog = false
                pendingPlay = null
            },
        )
    }
}

@Composable
private fun TvNavigationRail(
    current: TvNavDestination,
    castRunning: Boolean,
    onSelect: (TvNavDestination) -> Unit,
) {
    Column(
        modifier = Modifier
            .width(TvDimens.RailWidth)
            .fillMaxHeight()
            .background(TvColors.RailBg)
            .border(width = 1.dp, color = TvColors.Hairline)
            .padding(vertical = 22.dp, horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        // Minimal Mirror TV emblem
        Box(
            modifier = Modifier
                .size(44.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(TvColors.Surface2)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "M",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = TvColors.Accent,
            )
        }

        Spacer(Modifier.height(10.dp))

        TvNavDestination.entries.forEach { dest ->
            val selected = current == dest
            TvFocusableSurface(
                onClick = { onSelect(dest) },
                modifier = Modifier
                    .width(66.dp)
                    .height(58.dp),
                shape = RoundedCornerShape(12.dp),
                backgroundColor = if (selected) TvColors.Surface2 else Color.Transparent,
                focusedBackgroundColor = TvColors.Surface3,
                borderColor = if (selected) TvColors.Accent else Color.Transparent,
                focusedBorderColor = TvColors.Accent,
                scaleOnFocus = 1.04f,
            ) { focused ->
                Box(modifier = Modifier.fillMaxSize()) {
                    Column(
                        modifier = Modifier.align(Alignment.Center),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = dest.icon,
                            contentDescription = dest.label,
                            tint = when {
                                selected || focused -> TvColors.Accent
                                else -> TvColors.TextSecondary
                            },
                            modifier = Modifier.size(22.dp),
                        )
                        Text(
                            text = dest.label,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (selected || focused) TvColors.TextPrimary else TvColors.TextTertiary,
                        )
                    }
                    if (dest == TvNavDestination.REMOTE && castRunning) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(TvColors.Success),
                        )
                    }
                }
            }
        }
    }
}
