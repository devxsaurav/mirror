package com.personal.mirror.tv

import android.os.Bundle
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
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
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.update.InstallApkResult
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.player.TvPlayerActivity
import com.personal.mirror.tv.ui.components.MirrorLogoMark
import com.personal.mirror.tv.ui.components.TvDiscoveryMoviePreviewDialog
import com.personal.mirror.tv.ui.components.TvHistoryActionDialog
import com.personal.mirror.tv.ui.components.TvOtpDialog
import com.personal.mirror.tv.ui.components.TvStatusBanner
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
    EXPLORE("Explore", Icons.Rounded.Explore),
    SEARCH("Search", Icons.Rounded.Search),
    LIBRARY("Library", Icons.Rounded.CollectionsBookmark),
    REMOTE("Phone Remote", Icons.Rounded.CastConnected),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private data class TvDetailRoute(val ott: Ott, val id: String)

private data class TvScrollPosition(val index: Int = 0, val offset: Int = 0)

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

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
private fun TvRoot() {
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

    var bannerMessage by remember { mutableStateOf<String?>(null) }
    var bannerNonce by remember { mutableIntStateOf(0) }
    var historyActionEntry by remember { mutableStateOf<WatchHistoryEntry?>(null) }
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
        if (!shouldBypassTvTokenGate(req.ott, bypassTokenGate) && app.prefs.currentToken().isBlank()) {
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
            showBanner("Playing from Remote: ${cmd.title}")
            launchPlayer(cmd.toPlayRequest(), bypassTokenGate = false)
        }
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
        when {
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
            // Key the focusRestorer group per destination so switching tabs cleanly detaches
            // the previous tab's FocusRestorerNode and releases its pinned-child handles.
            // Never pass a lazy item's entryFocusRequester as fallback: once item 0 scrolls
            // off-screen (e.g. Prime Video series rows below the hero/movie rows), Compose's
            // FocusRestorerNode.onEnter invokes fallback.requestFocus() outside runCatching and
            // crashes with "FocusRequester is not initialized". Default fallback lets Compose
            // focus the nearest visible child at the current scroll position cleanly.
            key(currentDest) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .focusRequester(contentGroupFocusRequester)
                        .focusRestorer()
                        .focusGroup(),
                ) {
                    when (currentDest) {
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
                            DisposableEffect(homeListState) {
                                activeScrollToTop = { homeListState.scrollToItem(0) }
                                onDispose {
                                    homeScrollPositions[lastSavedOtt] = TvScrollPosition(
                                        homeListState.firstVisibleItemIndex,
                                        homeListState.firstVisibleItemScrollOffset,
                                    )
                                    activeScrollToTop = null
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
                                allowInitialAutoFocus = !railHasFocus && topDetail == null,
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.HOME),
                                onOpenTitle = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                                onResumeHistory = ::resumeHistory,
                                onOpenHistoryActions = { historyActionEntry = it },
                                onResolveNextEpisode = ::resolveNextInBackground,
                                onToggleHeroBookmark = { slide ->
                                    scope.launch {
                                        if (app.local.isBookmarked(slide.ott, slide.id)) {
                                            app.local.removeBookmark(slide.ott, slide.id)
                                            showBanner("Removed from Watchlist")
                                        } else {
                                            val detail = runCatching { app.api.title(slide.ott, slide.id) }.getOrNull()
                                            if (detail != null) {
                                                app.local.toggleBookmark(detail)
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
                            DisposableEffect(exploreListState, exploreGenreStripState) {
                                activeScrollToTop = {
                                    exploreListState.scrollToItem(0)
                                    exploreGenreStripState.scrollToItem(0)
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
                                    activeScrollToTop = null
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
                                    !railHasFocus && topDetail == null && previewDiscoveryMovie == null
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
                            DisposableEffect(searchGridState) {
                                activeScrollToTop = { searchGridState.scrollToItem(0) }
                                onDispose {
                                    searchScrollPosition = TvScrollPosition(
                                        searchGridState.firstVisibleItemIndex,
                                        searchGridState.firstVisibleItemScrollOffset,
                                    )
                                    activeScrollToTop = null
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
                            onClearHistory = { scope.launch { app.local.clearHistory() } },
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
                            DisposableEffect(settingsListState) {
                                activeScrollToTop = { settingsListState.scrollToItem(0) }
                                onDispose {
                                    settingsScrollPosition = TvScrollPosition(
                                        settingsListState.firstVisibleItemIndex,
                                        settingsListState.firstVisibleItemScrollOffset,
                                    )
                                    activeScrollToTop = null
                                }
                            }
                            TvSettingsScreen(
                                prefs = app.prefs,
                                castController = app.castController,
                                streamingProfile = app.streamingProfile,
                                updateState = updateState,
                                listState = settingsListState,
                                entryFocusRequester = contentEntryFocusRequesters.getValue(TvNavDestination.SETTINGS),
                                railFocusRequester = railFocusRequesters.getValue(TvNavDestination.SETTINGS),
                                onOpenOtp = { requestOtp() },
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
                                    showBanner("API endpoint reset to default")
                                },
                                onInspectEndpoint = { url -> showBanner("Endpoint: $url") },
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
            contentGroupFocusRequester = contentGroupFocusRequester,
            canFocus = topDetail == null,
            onFocusStateChanged = { railHasFocus = it },
            onSelect = { dest ->
                val sameDest = dest == currentDest
                currentDest = dest
                preferRestoreFocus = sameDest
                contentFocusNonce++
            },
            modifier = Modifier.align(Alignment.CenterStart),
        )

        if (topDetail != null) {
            val routeKey = "${topDetail.ott.code}:${topDetail.id}"
            key(detailStack.size, topDetail.ott, topDetail.id) {
                val isBookmarked = bookmarks.any { it.ott == topDetail.ott && it.titleId == topDetail.id }
                val hist = watchHistory.firstOrNull { it.ott == topDetail.ott && it.titleId == topDetail.id }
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
                    ott = topDetail.ott,
                    titleId = topDetail.id,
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
                    onToggleBookmark = { d -> scope.launch { app.local.toggleBookmark(d) } },
                    onPlay = { req -> launchPlayer(req) },
                    onOpenRelated = { ott, id -> detailStack.add(TvDetailRoute(ott, id)) },
                )
            }
        }

        bannerMessage?.let { msg ->
            TvStatusBanner(
                message = msg,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(
                        start = TvDimens.OverscanHorizontal,
                        end = TvDimens.OverscanHorizontal,
                        bottom = TvDimens.OverscanVertical + 8.dp,
                    ),
            )
        }
    }
    }

    previewDiscoveryMovie?.let { movie ->
        TvDiscoveryMoviePreviewDialog(
            movie = movie,
            api = app.api,
            onOpenMirrorTitle = { ott, id ->
                previewDiscoveryMovie = null
                detailStack.add(TvDetailRoute(ott, id))
            },
            onOpenManualSearch = { query ->
                previewDiscoveryMovie = null
                searchInitialQuery = query
                searchInitialQueryNonce++
                currentDest = TvNavDestination.SEARCH
                preferRestoreFocus = false
                contentFocusNonce++
            },
            onDismiss = {
                previewDiscoveryMovie = null
                if (currentDest == TvNavDestination.EXPLORE && lastFocusedExploreCardKey != null) {
                    pendingExploreRestoreCardKey = lastFocusedExploreCardKey
                }
                scope.launch { focusActiveContent(preferRestore = true) }
            },
        )
    }

    historyActionEntry?.let { entry ->
        TvHistoryActionDialog(
            entry = entry,
            onResume = { resumeHistory(entry) },
            onViewDetails = { detailStack.add(TvDetailRoute(entry.ott, entry.titleId)) },
            onRemove = {
                scope.launch {
                    app.local.removeHistory(entry.ott, entry.titleId)
                    showBanner("Removed \"${entry.title}\" from history")
                    focusActiveContent(preferRestore = true)
                }
            },
            onDismiss = { historyActionEntry = null },
        )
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
    contentGroupFocusRequester: FocusRequester,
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

        Column(
            modifier = Modifier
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
                        .focusProperties {
                            left = FocusRequester.Cancel
                            right = contentGroupFocusRequester
                            if (idx == 0) up = FocusRequester.Cancel
                            if (idx == TvNavDestination.entries.lastIndex) down = FocusRequester.Cancel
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
                            role = Role.Tab,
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
                            contentDescription = null,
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
