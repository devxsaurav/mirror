package com.personal.mirror.tv

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreDiscoveryLogic
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.Profile
import com.personal.mirror.tv.profile.TvAvatar
import com.personal.mirror.tv.profile.TvProfileGate
import com.personal.mirror.tv.profile.TvViewer
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.update.InstallApkResult
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.player.TvPlayerActivity
import com.personal.mirror.tv.player.TvVegaPlayerActivity
import com.personal.mirror.tv.ui.components.MirrorLogoMark
import com.personal.mirror.tv.ui.components.TvDiscoveryMoviePreviewDialog
import com.personal.mirror.tv.ui.components.TvHistoryActionDialog
import com.personal.mirror.tv.ui.components.TvOtpDialog
import com.personal.mirror.tv.ui.components.TvStatusBanner
import com.personal.mirror.tv.ui.components.rememberTvAnimationsEnabled
import com.personal.mirror.tv.ui.components.tvFocusRing
import com.personal.mirror.tv.ui.discovery.TvDiscoveryQueryKey
import com.personal.mirror.tv.ui.screens.LibraryTab
import com.personal.mirror.tv.ui.screens.TvDetailScreen
import com.personal.mirror.tv.ui.screens.TvExploreScreen
import com.personal.mirror.tv.ui.screens.TvHomeScreen
import com.personal.mirror.tv.ui.screens.TvLibraryScreen
import com.personal.mirror.tv.ui.screens.TvRemoteScreen
import com.personal.mirror.tv.ui.screens.TvSearchScreen
import com.personal.mirror.tv.ui.screens.TvSettingsScreen
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import com.personal.mirror.tv.ui.theme.TvPivotBringIntoViewSpec
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private enum class TvNavDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    EXPLORE("Movies", Icons.Rounded.Explore),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.CollectionsBookmark),
    REMOTE("Phone remote", Icons.Rounded.CastConnected),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private data class TvDetailRoute(val ott: Ott, val id: String)

private data class TvScrollPosition(val index: Int = 0, val offset: Int = 0)

class TvMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            TvMirrorTheme {
                TvProfileGate { viewer -> TvRoot(viewer) }
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun TvRoot(viewer: TvViewer) {
    val app = TvMirrorApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentDest by rememberSaveable { mutableStateOf(TvNavDestination.HOME) }
    var selectedOtt by rememberSaveable { mutableStateOf(Ott.NF) }
    val detailStack = remember { mutableStateListOf<TvDetailRoute>() }

    // Hoist pure scroll offsets (never LazyListState/LazyGridState instances) so switching tabs
    // or returning from Related titles preserves scroll & data without leaking pinned lazy items
    // across disposed compositions.
    val homeFeeds = remember { mutableStateMapOf<Ott, HomeFeed>() }
    val homeScrollPositions = remember { mutableStateMapOf<Ott, TvScrollPosition>() }
    var exploreGenre by rememberSaveable { mutableStateOf<String?>(null) }
    val exploreCache = remember { mutableStateMapOf<TvDiscoveryQueryKey, List<DiscoveryMovie>>() }
    val exploreCacheOrder = remember { mutableListOf<TvDiscoveryQueryKey>() }
    var exploreScrollPosition by remember { mutableStateOf(TvScrollPosition()) }
    var exploreGenreStripScrollPosition by remember { mutableStateOf(TvScrollPosition()) }
    val exploreShelfScrollPositions = remember { mutableStateMapOf<TvDiscoveryQueryKey, Pair<Int, Int>>() }
    var lastFocusedExploreCardKey by remember { mutableStateOf<String?>(null) }
    var pendingExploreRestoreCardKey by remember { mutableStateOf<String?>(null) }
    var previewDiscoveryMovie by remember { mutableStateOf<DiscoveryMovie?>(null) }
    var searchInitialQuery by rememberSaveable { mutableStateOf("") }
    var searchInitialQueryNonce by rememberSaveable { mutableIntStateOf(0) }
    var searchScrollPosition by remember { mutableStateOf(TvScrollPosition()) }
    var settingsScrollPosition by remember { mutableStateOf(TvScrollPosition()) }
    var libraryTab by rememberSaveable { mutableStateOf(LibraryTab.WATCHLIST) }
    var libraryFilterOtt by rememberSaveable { mutableStateOf<Ott?>(null) }
    val detailCache = remember { mutableStateMapOf<String, TitleDetail>() }
    val detailScrollPositions = remember { mutableMapOf<String, TvScrollPosition>() }
    var activeScrollToTop by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
    var activeScrollToTopOwner by remember { mutableStateOf<Any?>(null) }
    val animationsEnabled = rememberTvAnimationsEnabled()

    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var bannerNonce by remember { mutableIntStateOf(0) }
    var historyActionEntry by remember { mutableStateOf<WatchHistoryEntry?>(null) }
    var lastHistoryActionEntry by remember { mutableStateOf<WatchHistoryEntry?>(null) }
    if (historyActionEntry != null) {
        lastHistoryActionEntry = historyActionEntry
    }
    var pendingHistoryPostAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var lastPreviewMovie by remember { mutableStateOf<DiscoveryMovie?>(null) }
    if (previewDiscoveryMovie != null) {
        lastPreviewMovie = previewDiscoveryMovie
    }
    var pendingPreviewPostAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var lastDetail by remember { mutableStateOf<TvDetailRoute?>(null) }
    val topDetailInitial = detailStack.lastOrNull()
    if (topDetailInitial != null) {
        lastDetail = topDetailInitial
    }
    var lastHomeBackAtMs by remember { mutableLongStateOf(0L) }

    fun showBanner(msg: String) {
        bannerMessage = msg
        bannerNonce++
    }

    LaunchedEffect(bannerNonce) {
        if (bannerMessage != null) {
            delay(3_200L)
            bannerMessage = null
        }
    }

    val savedBookmarks by app.local.bookmarks.collectAsState()
    val savedHistory by app.local.watchHistory.collectAsState()
    val removals = remember { mutableStateMapOf<String, kotlinx.coroutines.Job>() }
    var undoKey by remember { mutableStateOf<String?>(null) }
    val bookmarks = savedBookmarks.filterNot { "list:${it.ott.code}:${it.titleId}" in removals }
    val watchHistory = savedHistory.filterNot { "history:${it.ott.code}:${it.titleId}" in removals }

    fun undoRemoval(key: String) {
        removals.remove(key)?.cancel()
        if (undoKey == key) undoKey = null
    }

    // Runs outside this composition: switching viewers during the countdown still removes the
    // item from the profile that asked (callers capture the owner first).
    fun deferRemoval(key: String, commit: suspend () -> Unit) {
        undoKey = key
        removals[key] = app.appScope.launch {
            delay(5_000L)
            if (undoKey == key) undoKey = null
            try {
                commit()
            } finally {
                removals.remove(key)
            }
        }
    }

    fun removeBookmark(ott: Ott, id: String) {
        val owner = app.local.captureOwner()
        deferRemoval("list:${ott.code}:$id") { app.local.removeBookmark(ott, id, owner) }
    }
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
                .onFailure { otpError = friendlyTvError(it, "Couldn't load the verification picture. Try again.") }
            otpLoading = false
        }
    }

    var pendingCastSessionId by remember { mutableStateOf("") }

    fun requestOtp(forPlay: PlayRequest? = null) {
        tokenAtOtpOpen = app.prefs.currentToken()
        pendingPlay = forPlay
        showOtpDialog = true
        app.castController.refreshLanAddresses()
        loadOtpImage()
    }

    fun launchPlayer(req: PlayRequest, bypassTokenGate: Boolean = false, castSessionId: String = "") {
        if (req.ott.embeddedOnly) {
            context.startActivity(TvVegaPlayerActivity.createIntent(context, req))
            return
        }
        if (!shouldBypassTvTokenGate(req.ott, bypassTokenGate) && app.prefs.currentToken().isBlank()) {
            pendingCastSessionId = castSessionId
            requestOtp(forPlay = req)
            return
        }
        context.startActivity(TvPlayerActivity.createIntent(context, req, castSessionId))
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
                launchPlayer(toPlay, bypassTokenGate = true, castSessionId = pendingCastSessionId)
            }
        }
    }

    // Listen for remote -> TV cast commands when TvPlayerActivity is not already foreground!
    // The gate has already decided whose cast this is.
    LaunchedEffect(viewer.pendingCast) {
        val cmd = viewer.pendingCast ?: return@LaunchedEffect
        viewer.onCastStarted()
        showBanner("Playing from Remote: ${cmd.title}")
        launchPlayer(cmd.toPlayRequest(), castSessionId = cmd.sessionId)
    }

    LaunchedEffect(Unit) {
        app.castController.notifications.collect { msg ->
            showBanner(msg)
        }
    }

    LaunchedEffect(Unit) {
        if (app.prefs.currentAutoUpdate()) {
            app.updater.checkForUpdate(silent = true)
        }
    }

    fun resolveNextInBackground(entry: WatchHistoryEntry) {
        val owner = app.local.captureOwner()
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
                    owner = owner,
                )
                NextEpisodeResolution.SeriesFinished -> app.local.updateNextEpisodeAsync(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    expectedLastContentId = entry.lastContentId,
                    next = null,
                    seriesFinished = true,
                    owner = owner,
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
        val owner = app.local.captureOwner()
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
                        owner = owner,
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
                        owner = owner,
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
    val contentEntryFocusRequesters = remember {
        TvNavDestination.entries.associateWith { FocusRequester() }
    }
    val contentGroupFocusRequester = remember { FocusRequester() }
    var railHasFocus by remember { mutableStateOf(false) }
    var contentFocusNonce by remember { mutableIntStateOf(0) }
    var preferRestoreFocus by remember { mutableStateOf(false) }
    var wasDetailOpen by remember { mutableStateOf(false) }

    val topDetail = detailStack.lastOrNull()

    suspend fun focusActiveContent(preferRestore: Boolean) {
        withFrameNanos { }
        val entry = contentEntryFocusRequesters[currentDest]
        val ok = if (preferRestore) {
            runCatching { contentGroupFocusRequester.requestFocus(FocusDirection.Enter) }.getOrDefault(false) ||
                runCatching { entry?.requestFocus(FocusDirection.Enter) == true }.getOrDefault(false)
        } else {
            runCatching { entry?.requestFocus(FocusDirection.Enter) == true }.getOrDefault(false) ||
                runCatching { contentGroupFocusRequester.requestFocus(FocusDirection.Enter) }.getOrDefault(false)
        }
        if (!ok) {
            // If entryFocusRequester was scrolled off-screen inside a LazyColumn, scroll back to top and focus it.
            activeScrollToTop?.invoke()
            withFrameNanos { }
            val focusedEntry = runCatching { entry?.requestFocus(FocusDirection.Enter) == true }.getOrDefault(false)
            if (!focusedEntry) {
                runCatching { contentGroupFocusRequester.requestFocus(FocusDirection.Enter) }
            }
        }
    }

    // Selecting a destination in the sidebar hands focus cleanly into that screen's content.
    // Keyed strictly on contentFocusNonce so BackHandler switching currentDest back to HOME
    // leaves focus on the Home rail item instead of hijacking it into content.
    LaunchedEffect(contentFocusNonce) {
        if (contentFocusNonce > 0 && topDetail == null) {
            focusActiveContent(preferRestore = preferRestoreFocus)
        }
    }

    // Returning from a full-screen Detail overlay restores focus cleanly into the active screen.
    LaunchedEffect(topDetail != null) {
        val nowOpen = topDetail != null
        if (wasDetailOpen && !nowOpen) {
            if (currentDest == TvNavDestination.EXPLORE && lastFocusedExploreCardKey != null) {
                pendingExploreRestoreCardKey = lastFocusedExploreCardKey
            }
            focusActiveContent(preferRestore = true)
        }
        wasDetailOpen = nowOpen
    }

    LaunchedEffect(railHasFocus) {
        if (railHasFocus) {
            pendingExploreRestoreCardKey = null
        }
    }

    BackHandler(enabled = true) {
        val pendingUndo = undoKey
        when {
            pendingUndo != null -> undoRemoval(pendingUndo)
            detailStack.isNotEmpty() -> {
                val removed = detailStack.removeAt(detailStack.lastIndex)
                val key = "${removed.ott.code}:${removed.id}"
                if (detailStack.none { "${it.ott.code}:${it.id}" == key }) {
                    detailScrollPositions.remove(key)
                }
            }
            !railHasFocus -> {
                // Pressing Back from content moves focus cleanly into the active sidebar item (standard TV UX)
                runCatching { railFocusRequesters[currentDest]?.requestFocus() }
            }
            currentDest != TvNavDestination.HOME -> {
                currentDest = TvNavDestination.HOME
                runCatching { railFocusRequesters[TvNavDestination.HOME]?.requestFocus() }
            }
            else -> {
                val now = SystemClock.elapsedRealtime()
                if (isWithinDoubleBackWindow(lastHomeBackAtMs, now)) {
                    (context as? ComponentActivity)?.finish()
                } else {
                    lastHomeBackAtMs = now
                    showBanner("Press Back again to exit Mirror TV")
                }
            }
        }
    }

    // IMPORTANT: Never write `canFocus = true` in an ancestor focusProperties block — that overrides
    // `canFocus = false` on descendant LazyColumn/LazyRow/focusGroup nodes and turns scroll containers
    // into focus black holes! Only block focus when the Detail overlay is open, and place it outside
    // the inner focusRestorer group so saved focus state is preserved across Detail open/close.
    val blockBackgroundFocus = if (topDetail != null) {
        Modifier.focusProperties { canFocus = false }
    } else {
        Modifier
    }

    CompositionLocalProvider(LocalBringIntoViewSpec provides TvPivotBringIntoViewSpec) {
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .onPreviewKeyEvent { keyEvent ->
                if (
                    keyEvent.type == KeyEventType.KeyDown &&
                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_SEARCH &&
                    !showOtpDialog &&
                    historyActionEntry == null &&
                    previewDiscoveryMovie == null
                ) {
                    detailStack.clear()
                    currentDest = TvNavDestination.SEARCH
                    preferRestoreFocus = false
                    contentFocusNonce++
                    true
                } else {
                    false
                }
            },
    ) {
        // Content layer sits to the right of the collapsed rail width so expanding the rail
        // overlays smoothly without ever reflowing or jittering movie rows.
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = TvDimens.RailCollapsedWidth)
                .then(blockBackgroundFocus),
        ) {
            // Animate destination switches with a crisp 180ms enter / 130ms exit fade while keeping
            // each tab's focusRestorer group keyed per destination and only attaching the active
            // contentGroupFocusRequester to the current destination.
            AnimatedContent(
                targetState = currentDest,
                transitionSpec = {
                    val enterDur = motionDurationMs(animationsEnabled, TvMotion.NAV_ENTER_MS)
                    val exitDur = motionDurationMs(animationsEnabled, TvMotion.NAV_EXIT_MS)
                    if (enterDur == 0 && exitDur == 0) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(tween(enterDur)) togetherWith fadeOut(tween(exitDur))
                    }
                },
                label = "tv_destination_fade",
            ) { dest ->
                val isActiveDest = dest == currentDest
                val scrollOwner = remember(dest) { Any() }
                Box(
                    modifier = if (isActiveDest) {
                        Modifier
                            .fillMaxSize()
                            .focusRequester(contentGroupFocusRequester)
                            .focusRestorer()
                            .focusGroup()
                    } else {
                        Modifier
                            .fillMaxSize()
                            .focusProperties { canFocus = false }
                    },
                ) {
                    when (dest) {
                        TvNavDestination.HOME -> {
                            val initialPos = homeScrollPositions[selectedOtt] ?: TvScrollPosition()
                            val homeListState = remember {
                                LazyListState(
                                    firstVisibleItemIndex = initialPos.index,
                                    firstVisibleItemScrollOffset = initialPos.offset,
                                )
                            }
                            var lastSavedOtt by remember { mutableStateOf(selectedOtt) }
                            LaunchedEffect(selectedOtt) {
                                if (lastSavedOtt != selectedOtt) {
                                    homeScrollPositions[lastSavedOtt] = TvScrollPosition(
                                        homeListState.firstVisibleItemIndex,
                                        homeListState.firstVisibleItemScrollOffset,
                                    )
                                    lastSavedOtt = selectedOtt
                                    val target = homeScrollPositions[selectedOtt] ?: TvScrollPosition()
                                    if (
                                        homeListState.firstVisibleItemIndex != target.index ||
                                        homeListState.firstVisibleItemScrollOffset != target.offset
                                    ) {
                                        homeListState.scrollToItem(target.index, target.offset)
                                    }
                                }
                            }
                            DisposableEffect(homeListState, isActiveDest) {
                                if (isActiveDest) {
                                    activeScrollToTopOwner = scrollOwner
                                    activeScrollToTop = { homeListState.scrollToItem(0) }
                                }
                                onDispose {
                                    homeScrollPositions[lastSavedOtt] = TvScrollPosition(
                                        homeListState.firstVisibleItemIndex,
                                        homeListState.firstVisibleItemScrollOffset,
                                    )
                                    if (activeScrollToTopOwner === scrollOwner) {
                                        activeScrollToTop = null
                                        activeScrollToTopOwner = null
                                    }
                                }
                            }
                            TvHomeScreen(
                                api = app.api,
                                selectedOtt = selectedOtt,
                                onSelectOtt = { selectedOtt = it },
                                cachedFeed = homeFeeds[selectedOtt],
                                onFeedLoaded = { ott, loaded -> homeFeeds[ott] = loaded },
                                listState = homeListState,
                                continueWatching = watchHistory,
                                bookmarks = bookmarks,
                                hasToken = userToken.isNotBlank(),
                                allowInitialAutoFocus = isActiveDest && !railHasFocus && topDetail == null,
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.HOME),
                                onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                                onResumeHistory = ::resumeHistory,
                                onOpenHistoryActions = { historyActionEntry = it },
                                onResolveNextEpisode = ::resolveNextInBackground,
                                onToggleHeroBookmark = { slide ->
                                    val owner = app.local.captureOwner()
                                    scope.launch {
                                        val key = "list:${slide.ott.code}:${slide.id}"
                                        if (key in removals) {
                                            undoRemoval(key)
                                        } else if (app.local.isBookmarked(slide.ott, slide.id)) {
                                            removeBookmark(slide.ott, slide.id)
                                        } else {
                                            val detail = runCatching { app.api.title(slide.ott, slide.id) }.getOrNull()
                                            if (detail != null) {
                                                app.local.toggleBookmark(detail, owner)
                                                showBanner("Saved \"${detail.title}\" to Watchlist")
                                            } else {
                                                showBanner("Couldn't load title details to save")
                                            }
                                        }
                                    }
                                },
                                onOpenAuth = { requestOtp() },
                            )
                        }

                        TvNavDestination.EXPLORE -> {
                            val exploreListState = remember {
                                LazyListState(
                                    firstVisibleItemIndex = exploreScrollPosition.index,
                                    firstVisibleItemScrollOffset = exploreScrollPosition.offset,
                                )
                            }
                            val exploreGenreStripState = remember {
                                LazyListState(
                                    firstVisibleItemIndex = exploreGenreStripScrollPosition.index,
                                    firstVisibleItemScrollOffset = exploreGenreStripScrollPosition.offset,
                                )
                            }
                            DisposableEffect(exploreListState, exploreGenreStripState, isActiveDest) {
                                if (isActiveDest) {
                                    activeScrollToTopOwner = scrollOwner
                                    activeScrollToTop = {
                                        exploreListState.scrollToItem(0)
                                        exploreGenreStripState.scrollToItem(0)
                                    }
                                }
                                onDispose {
                                    exploreScrollPosition = TvScrollPosition(
                                        exploreListState.firstVisibleItemIndex,
                                        exploreListState.firstVisibleItemScrollOffset,
                                    )
                                    exploreGenreStripScrollPosition = TvScrollPosition(
                                        exploreGenreStripState.firstVisibleItemIndex,
                                        exploreGenreStripState.firstVisibleItemScrollOffset,
                                    )
                                    if (activeScrollToTopOwner === scrollOwner) {
                                        activeScrollToTop = null
                                        activeScrollToTopOwner = null
                                    }
                                }
                            }
                            TvExploreScreen(
                                selectedGenre = exploreGenre,
                                onGenreChange = { next ->
                                    if (next != exploreGenre) {
                                        exploreGenre = next
                                        lastFocusedExploreCardKey = null
                                        pendingExploreRestoreCardKey = null
                                    }
                                },
                                cachedMovies = exploreCache,
                                onMoviesLoaded = { key, list ->
                                    ExploreDiscoveryLogic.putBoundedCache(
                                        cache = exploreCache,
                                        accessOrder = exploreCacheOrder,
                                        key = key,
                                        value = list,
                                    )
                                },
                                listState = exploreListState,
                                genreStripListState = exploreGenreStripState,
                                shelfScrollPositions = exploreShelfScrollPositions,
                                onSaveShelfScrollPosition = { key, idx, offset ->
                                    exploreShelfScrollPositions[key] = idx to offset
                                },
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.EXPLORE),
                                railFocusRequester = railFocusRequesters.getValue(TvNavDestination.EXPLORE),
                                restoreCardKey = pendingExploreRestoreCardKey.takeIf {
                                    isActiveDest && !railHasFocus && topDetail == null && previewDiscoveryMovie == null
                                },
                                onCardFocused = { cardKey -> lastFocusedExploreCardKey = cardKey },
                                onRestoreCardConsumed = { pendingExploreRestoreCardKey = null },
                                onSelectMovie = { movie -> previewDiscoveryMovie = movie },
                            )
                        }

                        TvNavDestination.SEARCH -> {
                            val searchGridState = remember {
                                LazyGridState(
                                    firstVisibleItemIndex = searchScrollPosition.index,
                                    firstVisibleItemScrollOffset = searchScrollPosition.offset,
                                )
                            }
                            DisposableEffect(searchGridState, isActiveDest) {
                                if (isActiveDest) {
                                    activeScrollToTopOwner = scrollOwner
                                    activeScrollToTop = { searchGridState.scrollToItem(0) }
                                }
                                onDispose {
                                    searchScrollPosition = TvScrollPosition(
                                        searchGridState.firstVisibleItemIndex,
                                        searchGridState.firstVisibleItemScrollOffset,
                                    )
                                    if (activeScrollToTopOwner === scrollOwner) {
                                        activeScrollToTop = null
                                        activeScrollToTopOwner = null
                                    }
                                }
                            }
                            TvSearchScreen(
                                api = app.api,
                                recentSearches = recentSearches,
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.SEARCH),
                                railFocusRequester = railFocusRequesters.getValue(TvNavDestination.SEARCH),
                                gridState = searchGridState,
                                initialQuery = searchInitialQuery,
                                initialQueryNonce = searchInitialQueryNonce,
                                onRecordSearch = { q -> scope.launch { app.local.recordSearch(q) } },
                                onClearSearches = { scope.launch { app.local.clearSearchHistory() } },
                                onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                            )
                        }

                        TvNavDestination.LIBRARY -> TvLibraryScreen(
                            bookmarks = bookmarks,
                            history = watchHistory,
                            tab = libraryTab,
                            onTabChange = { libraryTab = it },
                            filterOtt = libraryFilterOtt,
                            onFilterOttChange = { libraryFilterOtt = it },
                            entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.LIBRARY),
                            onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                            onResumeHistory = ::resumeHistory,
                            onOpenHistoryActions = { historyActionEntry = it },
                            profileName = viewer.profile.name,
                            onClearHistory = {
                                val owner = app.local.captureOwner()
                                scope.launch { app.local.clearHistory(owner) }
                            },
                            onBrowseHome = {
                                currentDest = TvNavDestination.HOME
                                preferRestoreFocus = false
                                contentFocusNonce++
                            },
                        )

                        TvNavDestination.REMOTE -> TvRemoteScreen(
                            castController = app.castController,
                            entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.REMOTE),
                        )

                        TvNavDestination.SETTINGS -> {
                            val settingsListState = remember {
                                LazyListState(
                                    firstVisibleItemIndex = settingsScrollPosition.index,
                                    firstVisibleItemScrollOffset = settingsScrollPosition.offset,
                                )
                            }
                            DisposableEffect(settingsListState, isActiveDest) {
                                if (isActiveDest) {
                                    activeScrollToTopOwner = scrollOwner
                                    activeScrollToTop = { settingsListState.scrollToItem(0) }
                                }
                                onDispose {
                                    settingsScrollPosition = TvScrollPosition(
                                        settingsListState.firstVisibleItemIndex,
                                        settingsListState.firstVisibleItemScrollOffset,
                                    )
                                    if (activeScrollToTopOwner === scrollOwner) {
                                        activeScrollToTop = null
                                        activeScrollToTopOwner = null
                                    }
                                }
                            }
                            TvSettingsScreen(
                                prefs = app.prefs,
                                castController = app.castController,
                                discord = app.discord,
                                streamingProfile = app.streamingProfile,
                                updateState = updateState,
                                listState = settingsListState,
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.SETTINGS),
                                railFocusRequester = railFocusRequesters.getValue(TvNavDestination.SETTINGS),
                                onOpenOtp = { requestOtp() },
                                profile = viewer.profile,
                                onSwitchProfile = viewer.onSwitchProfile,
                                onManageProfiles = viewer.onManageProfiles,
                                onOpenRemote = {
                                    currentDest = TvNavDestination.REMOTE
                                    preferRestoreFocus = false
                                    contentFocusNonce++
                                },
                                onClearCaches = {
                                    app.api.clearCache()
                                    MovieDiscovery.clearCache()
                                    homeFeeds.clear()
                                    exploreCache.clear()
                                    exploreCacheOrder.clear()
                                    detailCache.clear()
                                    app.clearImageMemoryForPlayback()
                                    showBanner("Catalog & image cache cleared")
                                },
                                onResetApiConfig = {
                                    app.prefs.resetApiConfig()
                                    app.api.clearCache()
                                    homeFeeds.clear()
                                    detailCache.clear()
                                    showBanner("Custom server reset to default")
                                },
                                onInspectEndpoint = { url -> showBanner("Server: $url") },
                                onCheckUpdates = { scope.launch { app.updater.checkForUpdate(silent = false) } },
                                onDownloadUpdate = { info -> scope.launch { app.updater.downloadUpdate(info) } },
                                onInstallUpdate = { file ->
                                    when (app.updater.installApk(context, file)) {
                                        InstallApkResult.LAUNCHED -> Unit
                                        InstallApkResult.NEEDS_PERMISSION -> showBanner(
                                            "Allow Mirror TV to install unknown apps, then try again",
                                        )
                                        InstallApkResult.FAILED -> showBanner("Could not launch APK installer")
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }

        // Subtle scrim when sidebar rail is expanded over content
        AnimatedVisibility(
            visible = railHasFocus && topDetail == null,
            enter = if (animationsEnabled) fadeIn(tween(TvMotion.OVERLAY_ENTER_MS)) else EnterTransition.None,
            exit = if (animationsEnabled) fadeOut(tween(TvMotion.OVERLAY_EXIT_MS)) else ExitTransition.None,
        ) {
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
            animationsEnabled = animationsEnabled,
            castRunning = castRunning,
            pairedPhoneCount = pairedClients.size,
            needsOtp = userToken.isBlank(),
            focusRequesters = railFocusRequesters,
            contentGroupFocusRequester = contentGroupFocusRequester,
            canFocus = topDetail == null,
            profile = viewer.profile,
            onSwitchProfile = viewer.onSwitchProfile,
            onFocusStateChanged = { railHasFocus = it },
            onSelect = { dest ->
                val sameDest = dest == currentDest
                currentDest = dest
                preferRestoreFocus = sameDest
                contentFocusNonce++
            },
            modifier = Modifier.align(Alignment.CenterStart),
        )

        AnimatedVisibility(
            visible = topDetail != null,
            enter = if (animationsEnabled) {
                fadeIn(tween(TvMotion.NAV_ENTER_MS)) + scaleIn(
                    initialScale = 0.985f,
                    animationSpec = tween(TvMotion.NAV_ENTER_MS),
                )
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                fadeOut(tween(TvMotion.NAV_EXIT_MS)) + scaleOut(
                    targetScale = 0.99f,
                    animationSpec = tween(TvMotion.NAV_EXIT_MS),
                )
            } else {
                ExitTransition.None
            },
        ) {
            val displayedDetail = topDetail ?: lastDetail ?: return@AnimatedVisibility
            Box(
                modifier = if (topDetail == null) {
                    Modifier.fillMaxSize().focusProperties { canFocus = false }
                } else {
                    Modifier.fillMaxSize()
                },
            ) {
                AnimatedContent(
                    targetState = displayedDetail,
                    contentKey = { "${it.ott.code}:${it.id}" },
                    transitionSpec = {
                        val enterDur = motionDurationMs(animationsEnabled, TvMotion.NAV_ENTER_MS)
                        val exitDur = motionDurationMs(animationsEnabled, TvMotion.NAV_EXIT_MS)
                        if (enterDur == 0 && exitDur == 0) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else {
                            fadeIn(tween(enterDur)) togetherWith fadeOut(tween(exitDur))
                        }
                    },
                    label = "tv_detail_route_fade",
                ) { detailRoute ->
                    val routeKey = "${detailRoute.ott.code}:${detailRoute.id}"
                    val isBookmarked = bookmarks.any { it.ott == detailRoute.ott && it.titleId == detailRoute.id }
                    val hist = watchHistory.firstOrNull { it.ott == detailRoute.ott && it.titleId == detailRoute.id }
                    val savedDetailPos = detailScrollPositions[routeKey] ?: TvScrollPosition()
                    val detailListState = remember(routeKey) {
                        LazyListState(
                            firstVisibleItemIndex = savedDetailPos.index,
                            firstVisibleItemScrollOffset = savedDetailPos.offset,
                        )
                    }
                    DisposableEffect(routeKey, detailListState) {
                        onDispose {
                            if (detailStack.any { "${it.ott.code}:${it.id}" == routeKey }) {
                                detailScrollPositions[routeKey] = TvScrollPosition(
                                    detailListState.firstVisibleItemIndex,
                                    detailListState.firstVisibleItemScrollOffset,
                                )
                            } else {
                                detailScrollPositions.remove(routeKey)
                            }
                        }
                    }
                    TvDetailScreen(
                        ott = detailRoute.ott,
                        titleId = detailRoute.id,
                        api = app.api,
                        local = app.local,
                        prefs = app.prefs,
                        initialDetail = detailCache[routeKey],
                        onDetailLoaded = { loaded -> detailCache[routeKey] = loaded },
                        listState = detailListState,
                        isBookmarked = isBookmarked,
                        historyEntry = hist,
                        onBack = {
                            if (detailStack.isNotEmpty()) {
                                val removed = detailStack.removeAt(detailStack.lastIndex)
                                val removedKey = "${removed.ott.code}:${removed.id}"
                                if (detailStack.none { "${it.ott.code}:${it.id}" == removedKey }) {
                                    detailScrollPositions.remove(removedKey)
                                }
                            }
                        },
                        onToggleBookmark = { d ->
                        val key = "list:${d.ott.code}:${d.id}"
                        when {
                            key in removals -> undoRemoval(key)
                            isBookmarked -> removeBookmark(d.ott, d.id)
                            else -> {
                                val owner = app.local.captureOwner()
                                scope.launch { app.local.toggleBookmark(d, owner) }
                            }
                        }
                    },
                        onPlay = { req -> launchPlayer(req) },
                        onOpenRelated = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = bannerMessage != null || undoKey != null,
            enter = if (animationsEnabled) fadeIn(tween(TvMotion.OVERLAY_ENTER_MS)) else EnterTransition.None,
            exit = if (animationsEnabled) fadeOut(tween(TvMotion.OVERLAY_EXIT_MS)) else ExitTransition.None,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(
                    start = TvDimens.OverscanHorizontal,
                    end = TvDimens.OverscanHorizontal,
                    bottom = TvDimens.OverscanVertical + 8.dp,
                ),
        ) {
            val message = when {
                undoKey?.startsWith("list:") == true -> "Removed from Watchlist · Press Back to undo"
                undoKey != null -> "Removed from History · Press Back to undo"
                else -> bannerMessage
            }
            message?.let { msg ->
                TvStatusBanner(message = msg)
            }
        }
    }
    }

    lastPreviewMovie?.let { movie ->
        TvDiscoveryMoviePreviewDialog(
            visible = previewDiscoveryMovie != null,
            movie = movie,
            api = app.api,
            onOpenMirrorTitle = { ott, id ->
                pendingPreviewPostAction = null
                previewDiscoveryMovie = null
                detailStack.add(TvDetailRoute(ott, id))
            },
            onOpenManualSearch = { query ->
                pendingPreviewPostAction = null
                previewDiscoveryMovie = null
                searchInitialQuery = query
                searchInitialQueryNonce++
                currentDest = TvNavDestination.SEARCH
                preferRestoreFocus = false
                contentFocusNonce++
            },
            onDismiss = {
                pendingPreviewPostAction = {
                    if (currentDest == TvNavDestination.EXPLORE && lastFocusedExploreCardKey != null) {
                        pendingExploreRestoreCardKey = lastFocusedExploreCardKey
                    }
                    scope.launch { focusActiveContent(preferRestore = true) }
                }
                previewDiscoveryMovie = null
            },
            onAfterExit = {
                val action = pendingPreviewPostAction
                pendingPreviewPostAction = null
                action?.invoke()
            },
        )
    }

    lastHistoryActionEntry?.let { entry ->
        TvHistoryActionDialog(
            visible = historyActionEntry != null,
            entry = entry,
            onResume = {
                pendingHistoryPostAction = null
                resumeHistory(entry)
            },
            onViewDetails = {
                pendingHistoryPostAction = null
                detailStack.add(TvDetailRoute(entry.ott, entry.titleId))
            },
            onRemove = {
                pendingHistoryPostAction = {
                    scope.launch {
                        focusActiveContent(preferRestore = true)
                    }
                }
                val owner = app.local.captureOwner()
                deferRemoval("history:${entry.ott.code}:${entry.titleId}") {
                    // Skip if this viewer has watched it again since asking.
                    if (
                        !app.local.isCurrent(owner) ||
                        app.local.getWatchHistoryEntry(entry.ott, entry.titleId, owner)?.updatedAt == entry.updatedAt
                    ) {
                        app.local.removeHistory(entry.ott, entry.titleId, owner)
                    }
                }
            },
            onHideFromContinueWatching = {
                pendingHistoryPostAction = {
                    scope.launch {
                        focusActiveContent(preferRestore = true)
                    }
                }
                val owner = app.local.captureOwner()
                scope.launch { app.local.hideFromContinueWatching(entry.ott, entry.titleId, owner) }
                showBanner("Hidden from Continue Watching. It stays in History.")
            },
            loadEpisodeProgress = { app.local.getEpisodeProgressMap(entry.ott, entry.titleId) },
            onDismiss = { historyActionEntry = null },
            onAfterExit = {
                val action = pendingHistoryPostAction
                pendingHistoryPostAction = null
                action?.invoke()
            },
        )
    }

    val lanAddr = lanAddresses.firstOrNull()?.let { ip ->
        if (boundPort > 0) "$ip:$boundPort" else ip
    } ?: "Same Wi-Fi"
    val pairingQrUrl = remember(lanAddresses, boundPort, currentPin, tvDeviceName, castRunning) {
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
        visible = showOtpDialog,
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
                        otpError = friendlyTvError(err, "That code didn't match. Try again.")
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

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun TvNavigationRail(
    current: TvNavDestination,
    expanded: Boolean,
    animationsEnabled: Boolean = true,
    castRunning: Boolean,
    pairedPhoneCount: Int,
    needsOtp: Boolean,
    focusRequesters: Map<TvNavDestination, FocusRequester>,
    contentGroupFocusRequester: FocusRequester,
    canFocus: Boolean,
    profile: Profile,
    onSwitchProfile: () -> Unit,
    onFocusStateChanged: (Boolean) -> Unit,
    onSelect: (TvNavDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val railWidth by animateDpAsState(
        targetValue = if (expanded) TvDimens.RailExpandedWidth else TvDimens.RailCollapsedWidth,
        animationSpec = if (animationsEnabled) tween(durationMillis = TvMotion.RAIL_WIDTH_MS) else snap(),
        label = "railWidth",
    )

    val blockRailFocus = if (!canFocus) {
        Modifier.focusProperties { this.canFocus = false }
    } else {
        Modifier
    }

    Column(
        modifier = modifier
            .width(railWidth)
            .fillMaxHeight()
            .background(if (expanded) TvColors.RailExpandedBg else TvColors.RailBg)
            .onFocusChanged { onFocusStateChanged(it.hasFocus) }
            .then(blockRailFocus)
            .padding(
                start = 16.dp,
                end = 10.dp,
                top = TvDimens.OverscanVertical,
                bottom = TvDimens.OverscanVertical,
            ),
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

        // One group for destinations and profile, so Left from content lands on the current tab.
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .focusProperties {
                    onEnter = {
                        if (requestedFocusDirection == FocusDirection.Left) {
                            val target = focusRequesters[current]
                            if (target != null) {
                                runCatching { target.requestFocus() }
                            }
                        }
                    }
                }
                .focusGroup(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                TvNavDestination.entries.forEachIndexed { idx, dest ->
                    val selected = current == dest
                    val interactionSource = remember { MutableInteractionSource() }
                    val focused by interactionSource.collectIsFocusedAsState()
                    val requester = focusRequesters[dest] ?: remember { FocusRequester() }

                    val subtitle = when (dest) {
                        TvNavDestination.REMOTE -> when {
                            !castRunning -> "Off"
                            pairedPhoneCount > 0 -> "$pairedPhoneCount paired"
                            else -> null
                        }
                        TvNavDestination.SETTINGS -> if (needsOtp) "Verification needed" else null
                        else -> null
                    }
                    // T7: Show an amber dot only when playback is blocked (verification needed).
                    val dotColor = when {
                        dest == TvNavDestination.SETTINGS && needsOtp -> TvColors.Accent
                        else -> null
                    }
                    val itemShape = RoundedCornerShape(11.dp)

                    // Unified TV focus rule:
                    // - Focused: 2.5dp white outer ring + slight scale (no solid white fill)
                    // - Selected (unfocused): subtle grey fill + check (expanded) or left tick (collapsed)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp)
                            .graphicsLayer {
                                if (focused) {
                                    scaleX = 1.02f
                                    scaleY = 1.02f
                                }
                            }
                            .focusRequester(requester)
                            .focusProperties {
                                left = FocusRequester.Cancel
                                right = contentGroupFocusRequester
                                if (idx == 0) up = FocusRequester.Cancel
                            }
                            .onPreviewKeyEvent { keyEvent ->
                                if (
                                    keyEvent.type == KeyEventType.KeyDown &&
                                    keyEvent.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT &&
                                    !selected
                                ) {
                                    // Pressing Right on a highlighted rail destination switches directly into it
                                    onSelect(dest)
                                    true
                                } else {
                                    false
                                }
                            }
                            .semantics(mergeDescendants = true) {
                                contentDescription = dest.label
                                role = Role.Tab
                                this.selected = selected
                                if (subtitle != null) {
                                    stateDescription = subtitle
                                }
                            }
                            .tvFocusRing(
                                focused = focused,
                                shape = itemShape,
                                color = TvColors.FocusRing,
                            )
                            .clip(itemShape)
                            .background(
                                when {
                                    selected -> TvColors.Surface3
                                    focused -> TvColors.Surface2
                                    else -> Color.Transparent
                                },
                            )
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                role = Role.Tab,
                                onClick = { onSelect(dest) },
                            )
                            .padding(horizontal = if (expanded) 12.dp else 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (expanded) Arrangement.Start else Arrangement.Center,
                    ) {
                        // Subtle active indicator bar only when selected & collapsed
                        if (selected && !focused && !expanded) {
                            Box(
                                modifier = Modifier
                                    .width(3.dp)
                                    .height(20.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(TvColors.TextPrimary),
                            )
                            Spacer(Modifier.width(8.dp))
                        } else if (!expanded) {
                            Spacer(Modifier.width(11.dp))
                        }

                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = dest.icon,
                                contentDescription = null,
                                tint = when {
                                    selected || focused -> TvColors.TextPrimary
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
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .clearAndSetSemantics {},
                            ) {
                                Text(
                                    text = dest.label,
                                    style = MaterialTheme.typography.labelLarge.copy(
                                        fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                                    ),
                                    color = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (subtitle != null) {
                                    Text(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = dotColor ?: TvColors.TextTertiary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = TvColors.TextPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.weight(1f))
            TvFocusableSurface(
                onClick = onSwitchProfile,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .focusProperties {
                        left = FocusRequester.Cancel
                        down = FocusRequester.Cancel
                        right = contentGroupFocusRequester
                    },
                shape = RoundedCornerShape(11.dp),
                backgroundColor = Color.Transparent,
                borderColor = Color.Transparent,
                scaleOnFocus = 1.02f,
                contentDescription = "Switch profile, watching as ${profile.name}",
            ) {
                Row(
                    modifier = Modifier.align(if (expanded) Alignment.CenterStart else Alignment.Center)
                        .padding(horizontal = if (expanded) 8.dp else 0.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvAvatar(profile.avatarId, profile.name, 32.dp)
                    if (expanded) {
                        Text(
                            text = profile.name,
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
