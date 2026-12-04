package com.personal.mirror.tv

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.update.InstallApkResult
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.player.TvPlayerActivity
import com.personal.mirror.tv.ui.components.MirrorLogoMark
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
    REMOTE("Phone Remote", Icons.Rounded.CastConnected),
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

@OptIn(ExperimentalComposeUiApi::class)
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
    val currentPin by app.castController.currentPin.collectAsState()
    val boundPort by app.castController.boundPort.collectAsState()
    val lanAddresses by app.castController.lanAddresses.collectAsState()
    val tvDeviceName by app.castController.deviceName.collectAsState()

    var showOtpDialog by remember { mutableStateOf(false) }
    var tokenAtOtpOpen by remember { mutableStateOf("") }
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
        tokenAtOtpOpen = app.prefs.currentToken()
        pendingPlay = forPlay
        showOtpDialog = true
        app.castController.refreshLanAddresses()
        loadOtpImage()
    }

    fun launchPlayer(req: PlayRequest, bypassTokenGate: Boolean = false) {
        if (!bypassTokenGate && app.prefs.currentToken().isBlank()) {
            requestOtp(forPlay = req)
            return
        }
        context.startActivity(TvPlayerActivity.createIntent(context, req))
    }

    // Auto-unlock OTP dialog and resume pending playback the moment Mirror Mobile syncs a NEW token!
    // Comparing against tokenAtOtpOpen ensures "Refresh Session" (with an existing expired token)
    // does not immediately self-dismiss before the user can verify or sync a fresh token.
    LaunchedEffect(showOtpDialog, userToken) {
        if (shouldAutoDismissOtpDialog(showOtpDialog, userToken, tokenAtOtpOpen)) {
            showOtpDialog = false
            val toPlay = pendingPlay
            pendingPlay = null
            if (toPlay != null) {
                launchPlayer(toPlay, bypassTokenGate = true)
            }
        }
    }

    // Listen for remote -> TV cast commands when TvPlayerActivity is not already foreground!
    LaunchedEffect(Unit) {
        app.castController.incomingPlay.collect { cmd ->
            if (app.castController.isPlayerForeground) return@collect
            Toast.makeText(context, "Playing from Remote: ${cmd.title}", Toast.LENGTH_SHORT).show()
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
        if (entry.seriesFinished) {
            detailStack.add(TvDetailRoute(entry.ott, entry.titleId))
            return
        }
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
                is NextEpisodeResolution.Next -> {
                    app.local.updateNextEpisodeAsync(
                        ott = entry.ott,
                        titleId = entry.titleId,
                        expectedLastContentId = entry.lastContentId,
                        next = res.ref,
                        seriesFinished = false,
                    )
                    launchPlayer(
                        PlayRequest(
                            ott = entry.ott,
                            titleId = entry.titleId,
                            title = entry.title,
                            isSeries = true,
                            poster = entry.poster,
                            backdrop = entry.backdrop,
                            contentId = res.ref.contentId,
                            seasonId = res.ref.seasonId,
                            seasonNum = res.ref.seasonNum,
                            episodeNum = res.ref.episodeNum,
                            episodeTitle = res.ref.episodeTitle,
                            stillUrl = res.ref.stillUrl.ifBlank { entry.backdrop.ifBlank { entry.poster } },
                            startPositionMs = 0L,
                            queue = res.queue,
                        ),
                    )
                }
                NextEpisodeResolution.SeriesFinished -> {
                    app.local.updateNextEpisodeAsync(
                        ott = entry.ott,
                        titleId = entry.titleId,
                        expectedLastContentId = entry.lastContentId,
                        next = null,
                        seriesFinished = true,
                    )
                    detailStack.add(TvDetailRoute(entry.ott, entry.titleId))
                }
                NextEpisodeResolution.Unknown -> {
                    detailStack.add(TvDetailRoute(entry.ott, entry.titleId))
                }
            }
        }
    }

    val railFocusRequesters = remember {
        TvNavDestination.entries.associateWith { FocusRequester() }
    }
    var railHasFocus by remember { mutableStateOf(false) }

    BackHandler(enabled = detailStack.isNotEmpty() || !railHasFocus || currentDest != TvNavDestination.HOME) {
        when {
            detailStack.isNotEmpty() -> detailStack.removeAt(detailStack.lastIndex)
            !railHasFocus -> {
                // Pressing Back from content moves focus cleanly into the active sidebar item (standard TV UX)
                runCatching { railFocusRequesters[currentDest]?.requestFocus() }
            }
            currentDest != TvNavDestination.HOME -> {
                currentDest = TvNavDestination.HOME
                runCatching { railFocusRequesters[TvNavDestination.HOME]?.requestFocus() }
            }
        }
    }

    val topDetail = detailStack.lastOrNull()
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas),
    ) {
        // Content layer sits to the right of the collapsed rail width so expanding the rail
        // overlays smoothly without ever reflowing or jittering movie rows.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = TvDimens.RailCollapsedWidth)
                .focusProperties { canFocus = topDetail == null },
        ) {
            when (currentDest) {
                TvNavDestination.HOME -> TvHomeScreen(
                    api = app.api,
                    selectedOtt = selectedOtt,
                    onSelectOtt = { selectedOtt = it },
                    continueWatching = watchHistory,
                    bookmarks = bookmarks,
                    hasToken = userToken.isNotBlank(),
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
                    onOpenAuth = { requestOtp() },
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
                    castController = app.castController,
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

        // Subtle scrim when sidebar rail is expanded over content
        if (railHasFocus && topDetail == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to Color(0xCC09090B),
                            0.38f to Color(0x8809090B),
                            0.72f to Color.Transparent,
                        ),
                    ),
            )
        }

        // Focus-expanding Cinema Navigation Rail
        TvNavigationRail(
            current = currentDest,
            expanded = railHasFocus,
            castRunning = castRunning,
            pairedPhoneCount = pairedClients.size,
            needsOtp = userToken.isBlank(),
            focusRequesters = railFocusRequesters,
            canFocus = topDetail == null,
            onFocusStateChanged = { railHasFocus = it },
            onSelect = { currentDest = it },
            modifier = Modifier.align(Alignment.CenterStart),
        )

        if (topDetail != null) {
            key(topDetail.ott, topDetail.id) {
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
            }
        }
    }

    if (showOtpDialog) {
        val lanAddr = lanAddresses.firstOrNull()?.let { ip ->
            if (boundPort > 0) "$ip:$boundPort" else ip
        } ?: "Same Wi-Fi"
        val pairingQrUrl = remember(lanAddresses, boundPort, currentPin, tvDeviceName) {
            if (castRunning && lanAddresses.isNotEmpty() && boundPort > 0 && currentPin.length == 4) {
                CastPairingUri.buildQrUrl(
                    hosts = lanAddresses,
                    port = boundPort,
                    pin = currentPin,
                    deviceId = app.castController.store.deviceId,
                    deviceName = tvDeviceName,
                )
            } else {
                ""
            }
        }
        TvOtpDialog(
            imageUrl = otpImageUrl,
            loadingImage = otpLoading,
            submitting = otpSubmitting,
            error = otpError,
            pairingPin = currentPin,
            pairingAddress = lanAddr,
            pairingQrUrl = pairingQrUrl,
            castRunning = castRunning,
            onRefreshImage = { loadOtpImage() },
            onSubmit = { code ->
                otpSubmitting = true
                otpError = null
                scope.launch {
                    runCatching { app.api.login(code) }
                        .onSuccess { token ->
                            app.prefs.saveToken(token)
                            app.castController.clearPlaybackStatus()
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
                app.castController.clearPlaybackStatus()
            },
        )
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvNavigationRail(
    current: TvNavDestination,
    expanded: Boolean,
    castRunning: Boolean,
    pairedPhoneCount: Int,
    needsOtp: Boolean,
    focusRequesters: Map<TvNavDestination, FocusRequester>,
    canFocus: Boolean,
    onFocusStateChanged: (Boolean) -> Unit,
    onSelect: (TvNavDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val railWidth by animateDpAsState(
        targetValue = if (expanded) TvDimens.RailExpandedWidth else TvDimens.RailCollapsedWidth,
        animationSpec = tween(durationMillis = 170),
        label = "railWidth",
    )

    Column(
        modifier = modifier
            .width(railWidth)
            .fillMaxHeight()
            .background(if (expanded) TvColors.RailExpandedBg else TvColors.RailBg)
            .onFocusChanged { onFocusStateChanged(it.hasFocus) }
            .focusProperties {
                this.canFocus = canFocus
                onEnter = {
                    val target = focusRequesters[current]
                    if (target != null) {
                        target.requestFocus()
                    }
                }
            }
            .padding(vertical = 24.dp, horizontal = 12.dp),
        horizontalAlignment = if (expanded) Alignment.Start else Alignment.CenterHorizontally,
    ) {
        // Authentic Mirror Cinema Aperture Brand Mark (never a raw "M" box)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = if (expanded) 8.dp else 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
        ) {
            MirrorLogoMark(size = 38.dp)
            if (expanded) {
                Spacer(Modifier.width(12.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = "Mirror",
                        style = MaterialTheme.typography.titleLarge.copy(
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.4).sp,
                        ),
                        color = TvColors.TextPrimary,
                        maxLines = 1,
                    )
                    Text(
                        text = "TV",
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontWeight = FontWeight.Bold,
                            color = TvColors.Accent,
                        ),
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .background(TvColors.AccentMuted)
                            .padding(horizontal = 5.dp, vertical = 1.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(28.dp))

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TvNavDestination.entries.forEach { dest ->
                val selected = current == dest
                val interactionSource = remember { MutableInteractionSource() }
                val focused by interactionSource.collectIsFocusedAsState()
                val requester = focusRequesters[dest] ?: remember { FocusRequester() }

                val subtitle = when (dest) {
                    TvNavDestination.REMOTE -> when {
                        !castRunning -> "Off"
                        pairedPhoneCount > 0 -> "$pairedPhoneCount paired"
                        else -> "Pair phone"
                    }
                    TvNavDestination.SETTINGS -> if (needsOtp) "Sign in needed" else null
                    else -> null
                }
                val dotColor = when {
                    dest == TvNavDestination.REMOTE && castRunning && pairedPhoneCount > 0 -> TvColors.Success
                    dest == TvNavDestination.REMOTE && castRunning -> TvColors.Accent
                    dest == TvNavDestination.SETTINGS && needsOtp -> TvColors.Accent
                    else -> null
                }

                // Clear separation of states:
                // - Focused: solid high-contrast alabaster pill with dark icon & text
                // - Selected (unfocused): subtle 3dp amber left tick + white icon, ZERO loud outline!
                // - Default: clean icon on transparent canvas
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .focusRequester(requester)
                        .clip(RoundedCornerShape(11.dp))
                        .background(
                            when {
                                focused -> TvColors.ActionPrimaryBg
                                selected -> Color(0x14FFFFFF)
                                else -> Color.Transparent
                            },
                        )
                        .clickable(
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = { onSelect(dest) },
                        )
                        .padding(horizontal = if (expanded) 12.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
                ) {
                    // Subtle active indicator bar only when selected & NOT focused
                    if (selected && !focused && !expanded) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .height(20.dp)
                                .clip(RoundedCornerShape(2.dp))
                                .background(TvColors.Accent),
                        )
                        Spacer(Modifier.width(8.dp))
                    } else if (!expanded) {
                        Spacer(Modifier.width(11.dp))
                    }

                    Box(contentAlignment = Alignment.TopEnd) {
                        Icon(
                            imageVector = dest.icon,
                            contentDescription = dest.label,
                            tint = when {
                                focused -> TvColors.ActionPrimaryFg
                                selected -> TvColors.TextPrimary
                                else -> TvColors.TextTertiary
                            },
                            modifier = Modifier.size(22.dp),
                        )
                        if (dotColor != null && !expanded) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(dotColor),
                            )
                        }
                    }

                    if (!expanded) {
                        Spacer(Modifier.width(11.dp))
                    } else {
                        Spacer(Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = dest.label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                                ),
                                color = when {
                                    focused -> TvColors.ActionPrimaryFg
                                    selected -> TvColors.TextPrimary
                                    else -> TvColors.TextSecondary
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (subtitle != null) {
                                Text(
                                    text = subtitle,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = when {
                                        focused -> TvColors.ActionPrimaryFg.copy(alpha = 0.72f)
                                        dotColor != null -> dotColor
                                        else -> TvColors.TextTertiary
                                    },
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (selected && !focused) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(TvColors.Accent),
                            )
                        }
                    }
                }
            }
        }
    }
}
