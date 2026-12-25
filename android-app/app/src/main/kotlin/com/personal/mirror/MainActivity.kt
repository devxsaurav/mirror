package com.personal.mirror

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CollectionsBookmark
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.personal.mirror.cast.CastControlAction
import com.personal.mirror.cast.CastPairingPayload
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.cast.TvTokenSyncState
import com.personal.mirror.data.CommunityConfig
import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.data.discovery.DiscoveryMovie
import com.personal.mirror.data.discovery.ExploreDiscoveryLogic
import com.personal.mirror.data.discovery.MovieDiscovery
import com.personal.mirror.data.download.DownloadAudioOption
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.download.DownloadForegroundService
import com.personal.mirror.data.download.DownloadStatus
import com.personal.mirror.data.download.EnqueueDownloadSpec
import com.personal.mirror.data.download.PublicMediaStorage
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.isContinueWatchingVisible
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.mal.MalImportRuntime
import com.personal.mirror.data.update.InstallApkResult
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.PlayerActivity
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.components.CastControlBottomSheet
import com.personal.mirror.ui.components.CastMiniBar
import com.personal.mirror.ui.components.DiscordInviteBottomSheet
import com.personal.mirror.ui.components.DownloadItemActionSheet
import com.personal.mirror.ui.components.DownloadOptionsBottomSheet
import com.personal.mirror.ui.components.MalImportBottomSheet
import com.personal.mirror.ui.components.OtpBottomSheet
import com.personal.mirror.ui.components.UpdateBanner
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.discovery.DiscoveryQueryKey
import com.personal.mirror.ui.screens.DetailScreen
import com.personal.mirror.ui.screens.DownloadsScreen
import com.personal.mirror.ui.screens.ExploreScreen
import com.personal.mirror.ui.screens.HomeScreen
import com.personal.mirror.ui.screens.LibraryScreen
import com.personal.mirror.ui.screens.PlayRequest
import com.personal.mirror.ui.screens.SearchScreen
import com.personal.mirror.ui.screens.SettingsRoute
import com.personal.mirror.ui.screens.SettingsScreen
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.MirrorTheme
import com.personal.mirror.widget.WidgetAction
import com.personal.mirror.widget.WidgetDataFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class MainTab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Rounded.Home),
    EXPLORE("Movies", Icons.Rounded.Explore),
    DOWNLOADS("Downloads", Icons.Rounded.Download),
    LIBRARY("Library", Icons.Rounded.CollectionsBookmark),
    SETTINGS("Settings", Icons.Rounded.Settings),
}

private data class DetailRoute(val ott: Ott, val id: String)

private data class HomeScrollPosition(val index: Int = 0, val offset: Int = 0)

private sealed class PendingDownloadRequest {
    data class Movie(val detail: TitleDetail) : PendingDownloadRequest()
    data class Episode(
        val detail: TitleDetail,
        val season: SeasonInfo,
        val episode: EpisodeItem,
    ) : PendingDownloadRequest()

    data class Season(
        val detail: TitleDetail,
        val season: SeasonInfo,
        val loadedEpisodes: List<EpisodeItem>,
    ) : PendingDownloadRequest()
}

class MainActivity : ComponentActivity() {
    private var openDownloadsNonce by mutableIntStateOf(0)
    private var pendingDeepLinkPair by mutableStateOf<CastPairingPayload?>(null)
    private var deepLinkPairNonce by mutableIntStateOf(0)
    private var pendingWidgetAction by mutableStateOf<WidgetAction?>(null)
    private var widgetActionNonce by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIncomingIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )
        setContent {
            MirrorTheme {
                MirrorRoot(
                    openDownloadsNonce = openDownloadsNonce,
                    pendingDeepLinkPair = pendingDeepLinkPair,
                    deepLinkPairNonce = deepLinkPairNonce,
                    onConsumeDeepLinkPair = { pendingDeepLinkPair = null },
                    pendingWidgetAction = pendingWidgetAction,
                    widgetActionNonce = widgetActionNonce,
                    onConsumeWidgetAction = { pendingWidgetAction = null },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(DownloadForegroundService.EXTRA_OPEN_DOWNLOADS, false)) {
            openDownloadsNonce++
        }
        val parsed = CastPairingUri.parse(intent.dataString)
        if (parsed != null) {
            pendingDeepLinkPair = parsed
            deepLinkPairNonce++
        }
        val widgetAction = WidgetDataFormatter.parseWidgetAction(
            openTab = intent.getStringExtra(EXTRA_OPEN_TAB),
            detailOtt = intent.getStringExtra(EXTRA_OPEN_DETAIL_OTT),
            detailTitleId = intent.getStringExtra(EXTRA_OPEN_DETAIL_TITLE_ID),
            resumeOtt = intent.getStringExtra(EXTRA_RESUME_OTT),
            resumeTitleId = intent.getStringExtra(EXTRA_RESUME_TITLE_ID),
            resumeLatest = intent.getBooleanExtra(EXTRA_RESUME_LATEST, false),
        )
        if (widgetAction != null) {
            pendingWidgetAction = widgetAction
            widgetActionNonce++
            clearWidgetExtras(intent)
        }
    }

    private fun clearWidgetExtras(intent: Intent) {
        intent.removeExtra(EXTRA_OPEN_TAB)
        intent.removeExtra(EXTRA_OPEN_DETAIL_OTT)
        intent.removeExtra(EXTRA_OPEN_DETAIL_TITLE_ID)
        intent.removeExtra(EXTRA_RESUME_OTT)
        intent.removeExtra(EXTRA_RESUME_TITLE_ID)
        intent.removeExtra(EXTRA_RESUME_LATEST)
    }

    companion object {
        const val EXTRA_OPEN_TAB = "com.personal.mirror.extra.OPEN_TAB"
        const val EXTRA_OPEN_DETAIL_OTT = "com.personal.mirror.extra.OPEN_DETAIL_OTT"
        const val EXTRA_OPEN_DETAIL_TITLE_ID = "com.personal.mirror.extra.OPEN_DETAIL_TITLE_ID"
        const val EXTRA_RESUME_OTT = "com.personal.mirror.extra.RESUME_OTT"
        const val EXTRA_RESUME_TITLE_ID = "com.personal.mirror.extra.RESUME_TITLE_ID"
        const val EXTRA_RESUME_LATEST = "com.personal.mirror.extra.RESUME_LATEST"
    }
}

@Composable
private fun MirrorRoot(
    openDownloadsNonce: Int,
    pendingDeepLinkPair: CastPairingPayload?,
    deepLinkPairNonce: Int,
    onConsumeDeepLinkPair: () -> Unit,
    pendingWidgetAction: WidgetAction?,
    widgetActionNonce: Int,
    onConsumeWidgetAction: () -> Unit,
) {
    val app = MirrorApp.instance
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var currentTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var selectedOtt by rememberSaveable { mutableStateOf(Ott.NF) }
    var showSearch by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    val detailStack = remember { mutableStateListOf<DetailRoute>() }

    // Preserve Home feeds, Explore shelves, and scroll offsets across Detail, Search, and tab navigation.
    val homeFeeds = remember { mutableStateMapOf<Ott, HomeFeed>() }
    val homeScrollPositions = remember { mutableStateMapOf<Ott, HomeScrollPosition>() }
    var exploreGenre by rememberSaveable { mutableStateOf<String?>(null) }
    val exploreCache = remember { mutableStateMapOf<DiscoveryQueryKey, List<DiscoveryMovie>>() }
    val exploreCacheOrder = remember { mutableListOf<DiscoveryQueryKey>() }
    var exploreScrollPosition by remember { mutableStateOf(HomeScrollPosition()) }
    var exploreGenreStripScrollPosition by remember { mutableStateOf(HomeScrollPosition()) }
    val exploreShelfScrollPositions = remember { mutableStateMapOf<DiscoveryQueryKey, Pair<Int, Int>>() }

    val discordInviteUrl = remember { CommunityConfig.validDiscordInviteUrl() }
    val showCommunityHomeCard by app.prefs.communityPromptVisible.collectAsState()
    var showDiscordInvite by rememberSaveable { mutableStateOf(false) }
    var heroLoadingKey by remember { mutableStateOf<String?>(null) }
    var pendingCancelDownload by remember { mutableStateOf<DownloadEntry?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val animationsEnabled = rememberAnimationsEnabled()

    val pendingRemovedHistoryJobs = remember { mutableStateMapOf<String, Job>() }
    val pendingRemovedBookmarkJobs = remember { mutableStateMapOf<String, Job>() }

    val bookmarks by app.local.bookmarks.collectAsState()
    val watchHistory by app.local.watchHistory.collectAsState()
    val visibleBookmarks = remember(bookmarks, pendingRemovedBookmarkJobs.keys.toSet()) {
        bookmarks.filterNot { "${it.ott.code}:${it.titleId}" in pendingRemovedBookmarkJobs }
    }
    val visibleWatchHistory = remember(watchHistory, pendingRemovedHistoryJobs.keys.toSet()) {
        watchHistory.filterNot { "${it.ott.code}:${it.titleId}" in pendingRemovedHistoryJobs }
    }
    val recentSearches by app.local.recentSearches.collectAsState()
    val malImportController = remember { MalImportRuntime.controller(app) }
    val malImported by malImportController.importRepository.entries.collectAsState()
    val malImportUiState by malImportController.uiState.collectAsState()
    var showMalImportSheet by rememberSaveable { mutableStateOf(false) }
    var libraryTabOverride by remember { mutableStateOf<Int?>(null) }

    val malDocumentPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri != null) {
            showMalImportSheet = true
            malImportController.startImportFromStream {
                app.contentResolver.openInputStream(uri)
            }
        }
    }
    val apiConfig by app.prefs.apiConfig.collectAsState()
    val trackPrefs by app.prefs.trackPrefs.collectAsState()
    val downloadPrefs by app.prefs.downloadPrefs.collectAsState()
    val autoUpdate by app.prefs.autoUpdate.collectAsState()
    val userToken by app.prefs.userToken.collectAsState()
    val updateState by app.updater.state.collectAsState()
    var updateBannerDismissed by remember { mutableStateOf(false) }

    val activeTv by app.cast.activeTv.collectAsState()
    val tvStatus by app.cast.tvStatus.collectAsState()
    val tvReachable by app.cast.reachable.collectAsState()
    val tvTokenSyncState by app.cast.tokenSyncState.collectAsState()
    var showCastSheet by remember { mutableStateOf(false) }
    var pendingCastPlay by remember { mutableStateOf<PlayRequest?>(null) }
    var activeQrPairing by remember { mutableStateOf<CastPairingPayload?>(null) }
    var castSheetError by remember { mutableStateOf<String?>(null) }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Open Cast sheet with 1-tap confirmation whenever a `mirror://pair?...` deep link arrives
    LaunchedEffect(deepLinkPairNonce, pendingDeepLinkPair) {
        val payload = pendingDeepLinkPair ?: return@LaunchedEffect
        activeQrPairing = payload
        pendingCastPlay = null
        castSheetError = null
        showCastSheet = true
        onConsumeDeepLinkPair()
    }

    // Keep CastMiniBar & TV status live whenever the mobile app is foregrounded
    // (skips polling while CastControlBottomSheet's faster 2.5s remote poll is active).
    LaunchedEffect(activeTv, lifecycleOwner) {
        if (activeTv != null) {
            lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    if (!app.cast.isRemoteSheetActive.value) {
                        app.cast.refreshStatus()
                    }
                    delay(4_000L)
                }
            }
        }
    }

    LaunchedEffect(Unit) {
        app.cast.events.collect { msg ->
            Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
        }
    }

    val downloads by app.downloads.downloads.collectAsState()
    val liveMetrics by app.downloads.liveMetrics.collectAsState()
    val isOnline by app.downloads.isOnline.collectAsState()

    val downloadsByKey = remember(downloads) { downloads.associateBy { it.key } }
    val completedKeys = remember(downloads) {
        downloads.asSequence()
            .filter { it.status == DownloadStatus.COMPLETED }
            .map { it.key }
            .toSet()
    }
    val activeDownloadCount = remember(downloads) {
        downloads.count { it.status.isPendingOrActive }
    }
    val storageStats = remember(downloads) { app.downloads.storageStats() }

    LaunchedEffect(openDownloadsNonce) {
        if (openDownloadsNonce > 0) {
            detailStack.clear()
            showSearch = false
            currentTab = MainTab.DOWNLOADS
        }
    }

    LaunchedEffect(Unit) {
        if (app.prefs.currentAutoUpdate()) {
            app.updater.checkForUpdate(silent = true)
        }
    }

    fun handleInstallApk(apkFile: java.io.File) {
        when (app.updater.installApk(context, apkFile)) {
            InstallApkResult.LAUNCHED -> Unit
            InstallApkResult.NEEDS_PERMISSION -> {
                Toast.makeText(
                    context,
                    "Allow Mirror to install apps, then tap Install again",
                    Toast.LENGTH_LONG,
                ).show()
            }
            InstallApkResult.FAILED -> {
                Toast.makeText(context, "Could not launch APK installer", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun openReleaseInBrowser(url: String) {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        }
    }

    fun openCommunityLink(url: String): Boolean {
        val valid = if (url == CommunityConfig.TELEGRAM_URL) url else CommunityConfig.validDiscordInviteUrl(url) ?: return false
        return runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(valid)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    fun openTelegram(): Boolean {
        val opened = openCommunityLink(CommunityConfig.TELEGRAM_URL)
        if (!opened) Toast.makeText(context, "Open t.me/getmirror in your browser", Toast.LENGTH_LONG).show()
        return opened
    }

    fun copyDiscordInviteLink(url: String) {
        runCatching {
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Mirror Discord Invite", url))
            Toast.makeText(context, "Discord invite link copied", Toast.LENGTH_SHORT).show()
        }.onFailure {
            Toast.makeText(context, "Could not copy invite link", Toast.LENGTH_SHORT).show()
        }
    }

    // Download sheets state
    var pendingDownloadSheet by remember { mutableStateOf<PendingDownloadRequest?>(null) }
    var pendingDownloadAfterOtp by remember { mutableStateOf<PendingDownloadRequest?>(null) }
    var manageDownloadTarget by remember { mutableStateOf<DownloadEntry?>(null) }

    // Inline OTP Sheet state (triggered on online Play, Cast, or Download when no token exists, or manually from Settings)
    var showOtpSheet by remember { mutableStateOf(false) }
    var pendingPlay by remember { mutableStateOf<PlayRequest?>(null) }
    var pendingCastAfterOtp by remember { mutableStateOf<PlayRequest?>(null) }
    var otpImageUrl by remember { mutableStateOf<String?>(null) }
    var otpLoadingImage by remember { mutableStateOf(false) }
    var otpSubmitting by remember { mutableStateOf(false) }
    var otpError by remember { mutableStateOf<String?>(null) }

    // Runtime permissions requested politely on first download (Notifications on API 33+, Storage on API <= 28)
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) { /* Proceed regardless; PublicMediaStorage falls back cleanly if denied. */ }

    fun ensureDownloadPermissions() {
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.POST_NOTIFICATIONS)
                }
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) {
                    add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                }
            }
        }
        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        }
    }

    fun scheduleRemoval(
        pending: MutableMap<String, Job>,
        key: String,
        message: String,
        commit: suspend () -> Unit,
    ) {
        pending.remove(key)?.cancel()
        pending[key] = scope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result = kotlinx.coroutines.withTimeoutOrNull(5_000L) {
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Indefinite,
                )
            }
            try {
                if (result != SnackbarResult.ActionPerformed) commit()
            } finally {
                pending.remove(key)
            }
        }
    }

    fun removeHistoryWithUndo(entry: WatchHistoryEntry) {
        scheduleRemoval(pendingRemovedHistoryJobs, "${entry.ott.code}:${entry.titleId}", "Removed from Continue Watching") {
            if (app.local.getWatchHistoryEntry(entry.ott, entry.titleId)?.updatedAt == entry.updatedAt) {
                app.local.removeHistory(entry.ott, entry.titleId)
            }
        }
    }

    fun removeBookmarkWithUndo(ott: Ott, titleId: String, title: String) {
        scheduleRemoval(pendingRemovedBookmarkJobs, "${ott.code}:$titleId", "Removed \"$title\" from Watchlist") {
            app.local.removeBookmark(ott, titleId)
        }
    }

    fun loadOtpImage() {
        otpLoadingImage = true
        otpError = null
        scope.launch {
            runCatching { app.api.loginImage() }
                .onSuccess { otpImageUrl = it }
                .onFailure { otpError = friendlyErrorMessage(it.message, "Couldn't load the verification picture. Try again.") }
            otpLoadingImage = false
        }
    }

    fun requestOtp(
        forPlay: PlayRequest? = null,
        forCast: PlayRequest? = null,
        forDownload: PendingDownloadRequest? = null,
    ) {
        pendingPlay = forPlay
        pendingCastAfterOtp = forCast
        pendingDownloadAfterOtp = forDownload
        showOtpSheet = true
        loadOtpImage()
    }

    fun startDownloadFlow(req: PendingDownloadRequest) {
        val reqOtt = when (req) {
            is PendingDownloadRequest.Movie -> req.detail.ott
            is PendingDownloadRequest.Episode -> req.detail.ott
            is PendingDownloadRequest.Season -> req.detail.ott
        }
        if (reqOtt.requiresToken && app.prefs.currentToken().isBlank()) {
            requestOtp(forDownload = req)
            return
        }
        ensureDownloadPermissions()
        pendingDownloadSheet = req
    }

    fun launchPlayer(req: PlayRequest) {
        // Offline-first & keyless anime: bypass OTP token gate when media is downloaded locally
        // or belongs to a keyless catalog (such as Anime).
        val hasLocalDownload = app.downloads.findCompleted(req.ott, req.contentId) != null
        if (!hasLocalDownload && req.ott.requiresToken && app.prefs.currentToken().isBlank()) {
            requestOtp(forPlay = req)
            return
        }
        context.startActivity(PlayerActivity.createIntent(context, req))
    }

    fun castToTv(req: PlayRequest) {
        if (req.ott.requiresToken && app.prefs.currentToken().isBlank()) {
            requestOtp(forCast = req)
            return
        }
        val tv = activeTv
        if (tv == null) {
            castSheetError = null
            pendingCastPlay = req
            showCastSheet = true
            return
        }
        scope.launch {
            app.cast.castPlay(req)
                .onSuccess {
                    castSheetError = null
                    Toast.makeText(context, "Playing \"${req.title}\" on ${tv.name}", Toast.LENGTH_SHORT).show()
                }
                .onFailure { err ->
                    val msg = friendlyErrorMessage(err.message, "Couldn’t reach ${tv.name}. Check your TV and try again.")
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                    castSheetError = msg
                    pendingCastPlay = req
                    showCastSheet = true
                }
        }
    }

    fun unlockTvFromMiniBar() {
        val tv = activeTv ?: return
        if (tvTokenSyncState == TvTokenSyncState.NEEDS_PHONE_OTP) {
            requestOtp()
            return
        }
        scope.launch {
            app.cast.syncTokenToTv()
                .onSuccess {
                    delay(450L)
                    app.cast.refreshStatus()
                    if (app.cast.tvStatus.value.state == com.personal.mirror.cast.CastPlaybackStatus.STATE_OTP_REQUIRED) {
                        requestOtp()
                    } else {
                        Toast.makeText(context, "Unlocked ${tv.name}", Toast.LENGTH_SHORT).show()
                    }
                }
                .onFailure {
                    requestOtp()
                }
        }
    }

    fun playDownloadedEntry(entry: DownloadEntry, queue: List<EpisodeItem>) {
        scope.launch {
            val epProg = if (entry.isSeries) {
                app.local.getEpisodeProgress(entry.ott, entry.contentId)
            } else {
                null
            }
            val hist = app.local.getWatchHistoryEntry(entry.ott, entry.titleId)
                ?: watchHistory.firstOrNull { it.ott == entry.ott && it.titleId == entry.titleId }
            val startPos = com.personal.mirror.data.local.PlaybackResumeResolver.resolveDownloadedStartPositionMs(
                isSeries = entry.isSeries,
                contentId = entry.contentId,
                watchHistory = hist,
                episodeProgress = epProg,
            )
            launchPlayer(
                PlayRequest(
                    ott = entry.ott,
                    titleId = entry.titleId,
                    title = entry.title,
                    isSeries = entry.isSeries,
                    poster = entry.poster,
                    backdrop = entry.backdrop,
                    contentId = entry.contentId,
                    seasonId = entry.seasonId,
                    seasonNum = entry.seasonNum,
                    episodeNum = entry.episodeNum,
                    episodeTitle = entry.episodeTitle,
                    stillUrl = entry.localPosterPath.ifBlank { entry.stillUrl.ifBlank { entry.backdrop } },
                    startPositionMs = startPos,
                    queue = queue,
                ),
            )
        }
    }

    fun openExternal(entry: DownloadEntry) {
        val opened = PublicMediaStorage.openInExternalPlayer(context, entry)
        if (!opened) {
            Toast.makeText(context, "No external video player found for this file", Toast.LENGTH_SHORT).show()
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
                    stillUrl = entry.backdrop.ifEmpty { entry.poster },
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
                    stillUrl = entry.backdrop.ifEmpty { entry.poster },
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
                    stillUrl = entry.nextStillUrl.ifEmpty { entry.backdrop.ifEmpty { entry.poster } },
                    startPositionMs = 0L,
                ),
            )
            return
        }

        if (entry.seriesFinished) {
            detailStack.add(DetailRoute(entry.ott, entry.titleId))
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
                            stillUrl = res.ref.stillUrl.ifEmpty { entry.backdrop.ifEmpty { entry.poster } },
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
                    detailStack.add(DetailRoute(entry.ott, entry.titleId))
                }
                NextEpisodeResolution.Unknown -> {
                    detailStack.add(DetailRoute(entry.ott, entry.titleId))
                }
            }
        }
    }

    // Handle Home Screen Widget deep-links & 1-tap Resume actions
    LaunchedEffect(widgetActionNonce) {
        val action = pendingWidgetAction ?: return@LaunchedEffect
        onConsumeWidgetAction()
        when (action) {
            is WidgetAction.OpenTab -> {
                detailStack.clear()
                if (action.tabKey == WidgetDataFormatter.TAB_SEARCH) {
                    showSearch = true
                } else {
                    showSearch = false
                    currentTab = when (action.tabKey) {
                        WidgetDataFormatter.TAB_DOWNLOADS -> MainTab.DOWNLOADS
                        WidgetDataFormatter.TAB_LIBRARY -> MainTab.LIBRARY
                        else -> MainTab.HOME
                    }
                }
            }
            is WidgetAction.OpenDetail -> {
                val target = DetailRoute(action.ott, action.titleId)
                if (detailStack.lastOrNull() != target) {
                    detailStack.add(target)
                }
            }
            is WidgetAction.ResumeItem -> {
                val entry = app.local.getWatchHistoryEntry(action.ott, action.titleId)
                    ?: app.local.watchHistory.value
                        .firstOrNull { it.ott == action.ott && it.titleId == action.titleId }
                if (entry != null) {
                    resumeHistory(entry)
                } else {
                    val target = DetailRoute(action.ott, action.titleId)
                    if (detailStack.lastOrNull() != target) {
                        detailStack.add(target)
                    }
                }
            }
            WidgetAction.ResumeLatest -> {
                val latest = app.local.watchHistory.value
                    .firstOrNull { isContinueWatchingVisible(it) }
                    ?: withContext(Dispatchers.IO) {
                        runCatching { app.database.getAllWatchHistory() }
                            .getOrDefault(emptyList())
                            .firstOrNull { isContinueWatchingVisible(it) }
                    }
                if (latest != null) {
                    resumeHistory(latest)
                } else {
                    detailStack.clear()
                    showSearch = false
                    currentTab = MainTab.HOME
                }
            }
        }
    }

    fun playHeroSlide(slide: com.personal.mirror.data.api.HeroSlide) {
        val existingHistory = visibleWatchHistory.firstOrNull { it.ott == slide.ott && it.titleId == slide.id }
        if (existingHistory != null) {
            resumeHistory(existingHistory)
            return
        }
        val key = "${slide.ott.code}:${slide.id}"
        if (heroLoadingKey == key) return
        heroLoadingKey = key
        scope.launch {
            try {
                val detail = runCatching { app.api.title(slide.ott, slide.id) }.getOrNull()
                if (detail == null) {
                    detailStack.add(DetailRoute(slide.ott, slide.id))
                    return@launch
                }
                if (!detail.isSeries) {
                    launchPlayer(
                        PlayRequest(
                            ott = detail.ott,
                            titleId = detail.id,
                            title = detail.title,
                            isSeries = false,
                            poster = detail.poster,
                            backdrop = detail.backdrop,
                            contentId = detail.id,
                            seasonId = "",
                            seasonNum = 0,
                            episodeNum = 0,
                            episodeTitle = "",
                            stillUrl = detail.backdrop,
                            startPositionMs = 0L,
                        ),
                    )
                } else {
                    val season = detail.seasons.minByOrNull { it.number } ?: detail.seasons.firstOrNull()
                    val firstEp = detail.episodes?.items?.firstOrNull()
                        ?: season?.let { s -> runCatching { app.api.season(detail.ott, s.id, page = 1) }.getOrNull()?.items?.firstOrNull() }
                    if (season != null && firstEp != null) {
                        val queue = detail.episodes?.items.orEmpty().ifEmpty { listOf(firstEp) }
                        launchPlayer(
                            PlayRequest(
                                ott = detail.ott,
                                titleId = detail.id,
                                title = detail.title,
                                isSeries = true,
                                poster = detail.poster,
                                backdrop = detail.backdrop,
                                contentId = firstEp.id,
                                seasonId = detail.selectedSeasonId.ifBlank { season.id },
                                seasonNum = season.number,
                                episodeNum = firstEp.num,
                                episodeTitle = firstEp.title,
                                stillUrl = firstEp.still.ifBlank { detail.backdrop },
                                startPositionMs = 0L,
                                queue = queue,
                            ),
                        )
                    } else {
                        detailStack.add(DetailRoute(slide.ott, slide.id))
                    }
                }
            } finally {
                if (heroLoadingKey == key) heroLoadingKey = null
            }
        }
    }

    BackHandler(enabled = detailStack.isNotEmpty() || showSearch || currentTab != MainTab.HOME) {
        when {
            detailStack.isNotEmpty() -> detailStack.removeAt(detailStack.lastIndex)
            showSearch -> showSearch = false
            else -> currentTab = MainTab.HOME
        }
    }

    val topDetail = detailStack.lastOrNull()
    val overlayOpen = topDetail != null || showSearch
    var lastDetail by remember { mutableStateOf<DetailRoute?>(null) }
    if (topDetail != null) {
        lastDetail = topDetail
    }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(showSearch, topDetail != null) {
        if (!showSearch || topDetail != null) {
            focusManager.clearFocus(force = true)
        }
    }

    val navEnterDur = if (animationsEnabled) 180 else 0
    val navExitDur = if (animationsEnabled) 130 else 0

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MirrorColors.Canvas),
    ) {
        Scaffold(
            modifier = if (overlayOpen) {
                Modifier.semantics { hideFromAccessibility() }
            } else {
                Modifier
            },
            containerColor = MirrorColors.Canvas,
            snackbarHost = {
                if (!overlayOpen) SnackbarHost(hostState = snackbarHostState) { data ->
                    val actionLabel = data.visuals.actionLabel
                    Snackbar(
                        containerColor = MirrorColors.Surface2,
                        contentColor = MirrorColors.TextPrimary,
                        actionContentColor = MirrorColors.Accent,
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        modifier = Modifier
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(MirrorDimens.ControlRadius)),
                        action = if (actionLabel != null) {
                            {
                                TextButton(onClick = { data.performAction() }) {
                                    Text(actionLabel, color = MirrorColors.Accent, fontWeight = FontWeight.SemiBold)
                                }
                            }
                        } else {
                            null
                        },
                    ) {
                        Text(
                            text = data.visuals.message,
                            style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextPrimary),
                        )
                    }
                }
            },
            bottomBar = {
                Column(modifier = Modifier.fillMaxWidth()) {
                    // N5: Update banner shown on Home only (Settings keeps its update card, no duplicate dot).
                    if (currentTab == MainTab.HOME && !updateBannerDismissed && (
                            updateState is UpdateState.Available ||
                                updateState is UpdateState.Downloading ||
                                updateState is UpdateState.Downloaded
                            )
                    ) {
                        UpdateBanner(
                            state = updateState,
                            onDownload = { info -> scope.launch { app.updater.downloadUpdate(info) } },
                            onInstall = { file -> handleInstallApk(file) },
                            onOpenRelease = { url -> openReleaseInBrowser(url) },
                            onDismiss = { updateBannerDismissed = true },
                        )
                    }
                    if (activeTv != null && (tvStatus.isActive || tvStatus.isError)) {
                        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
                        CastMiniBar(
                            tv = activeTv!!,
                            status = tvStatus,
                            tokenSyncState = tvTokenSyncState,
                            onTogglePlayPause = {
                                scope.launch {
                                    app.cast.sendControl(CastControlAction.TOGGLE_PLAY_PAUSE)
                                        .onFailure { Toast.makeText(context, friendlyErrorMessage(it.message, "Couldn’t reach your TV. Try again."), Toast.LENGTH_SHORT).show() }
                                }
                            },
                            onOpenRemote = {
                                pendingCastPlay = null
                                castSheetError = null
                                showCastSheet = true
                            },
                            onUnlockTv = { unlockTvFromMiniBar() },
                            onDismissError = { app.cast.clearErrorStatus() },
                        )
                    }
                    MirrorBottomBar(
                        current = currentTab,
                        activeDownloadCount = activeDownloadCount,
                        hasUpdateBadge = false,
                        animationsEnabled = animationsEnabled,
                        onSelect = { currentTab = it },
                    )
                }
            },
        ) { innerPadding ->
            AnimatedContent(
                targetState = currentTab,
                transitionSpec = {
                    if (navEnterDur == 0 && navExitDur == 0) {
                        EnterTransition.None togetherWith ExitTransition.None
                    } else {
                        fadeIn(tween(navEnterDur)) togetherWith fadeOut(tween(navExitDur))
                    }
                },
                label = "main_tab_fade",
            ) { tab ->
            when (tab) {
                MainTab.HOME -> {
                    val initialHomePos = homeScrollPositions[selectedOtt] ?: HomeScrollPosition()
                    val homeListState = remember {
                        LazyListState(
                            firstVisibleItemIndex = initialHomePos.index,
                            firstVisibleItemScrollOffset = initialHomePos.offset,
                        )
                    }
                    var lastSavedOtt by remember { mutableStateOf(selectedOtt) }
                    LaunchedEffect(selectedOtt) {
                        if (lastSavedOtt != selectedOtt) {
                            homeScrollPositions[lastSavedOtt] = HomeScrollPosition(
                                index = homeListState.firstVisibleItemIndex,
                                offset = homeListState.firstVisibleItemScrollOffset,
                            )
                            lastSavedOtt = selectedOtt
                            val target = homeScrollPositions[selectedOtt] ?: HomeScrollPosition()
                            if (
                                homeListState.firstVisibleItemIndex != target.index ||
                                homeListState.firstVisibleItemScrollOffset != target.offset
                            ) {
                                homeListState.scrollToItem(target.index, target.offset)
                            }
                        }
                    }
                    DisposableEffect(homeListState) {
                        onDispose {
                            homeScrollPositions[lastSavedOtt] = HomeScrollPosition(
                                index = homeListState.firstVisibleItemIndex,
                                offset = homeListState.firstVisibleItemScrollOffset,
                            )
                        }
                    }
                    HomeScreen(
                        api = app.api,
                        selectedOtt = selectedOtt,
                        onSelectOtt = { selectedOtt = it },
                        cachedFeed = homeFeeds[selectedOtt],
                        onFeedLoaded = { ott, loaded -> homeFeeds[ott] = loaded },
                        listState = homeListState,
                        continueWatching = visibleWatchHistory,
                        bookmarks = visibleBookmarks,
                        downloadedContentKeys = completedKeys,
                        isOnline = isOnline,
                        onOpenDownloads = { currentTab = MainTab.DOWNLOADS },
                        onOpenTitle = { ott, id -> detailStack.add(DetailRoute(ott, id)) },
                        onPlayHero = ::playHeroSlide,
                        heroLoadingKey = heroLoadingKey,
                        onResumeHistory = ::resumeHistory,
                        onRemoveHistory = { entry -> removeHistoryWithUndo(entry) },
                        onResolveNextEpisode = ::resolveNextInBackground,
                        onToggleHeroBookmark = { slide ->
                            val existing = visibleBookmarks.firstOrNull { it.ott == slide.ott && it.titleId == slide.id }
                            val pending = pendingRemovedBookmarkJobs.remove("${slide.ott.code}:${slide.id}")
                            if (pending != null) {
                                pending.cancel()
                            } else if (existing != null) {
                                removeBookmarkWithUndo(existing.ott, existing.titleId, existing.title)
                            } else {
                                scope.launch {
                                    val detail = runCatching { app.api.title(slide.ott, slide.id) }.getOrNull()
                                    if (detail != null) {
                                        app.local.toggleBookmark(detail)
                                    } else {
                                        // N6: Do not save fallback "Saved Title" when lookup fails.
                                        Toast.makeText(
                                            context,
                                            "Couldn't save this. Try again.",
                                            Toast.LENGTH_SHORT,
                                        ).show()
                                    }
                                }
                            }
                        },
                        onOpenSearch = { showSearch = true },
                        showCommunityCard = showCommunityHomeCard,
                        communityInviteUrl = discordInviteUrl,
                        onJoinCommunityDiscord = { url -> openCommunityLink(url) },
                        onJoinCommunityTelegram = { openTelegram() },
                        onDismissCommunityCard = { app.prefs.dismissCommunityHomeCard() },
                        contentPadding = innerPadding,
                    )
                }

                MainTab.EXPLORE -> {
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
                        onDispose {
                            exploreScrollPosition = HomeScrollPosition(
                                index = exploreListState.firstVisibleItemIndex,
                                offset = exploreListState.firstVisibleItemScrollOffset,
                            )
                            exploreGenreStripScrollPosition = HomeScrollPosition(
                                index = exploreGenreStripState.firstVisibleItemIndex,
                                offset = exploreGenreStripState.firstVisibleItemScrollOffset,
                            )
                        }
                    }
                    ExploreScreen(
                        api = app.api,
                        selectedGenre = exploreGenre,
                        onGenreChange = { exploreGenre = it },
                        cachedMovies = exploreCache,
                        onMoviesLoaded = { key, movies ->
                            ExploreDiscoveryLogic.putBoundedCache(
                                cache = exploreCache,
                                accessOrder = exploreCacheOrder,
                                key = key,
                                value = movies,
                            )
                        },
                        isOnline = isOnline,
                        listState = exploreListState,
                        genreStripListState = exploreGenreStripState,
                        shelfScrollPositions = exploreShelfScrollPositions,
                        onSaveShelfScrollPosition = { key, idx, offset ->
                            exploreShelfScrollPositions[key] = idx to offset
                        },
                        onOpenTitle = { ott, id -> detailStack.add(DetailRoute(ott, id)) },
                        onOpenSearch = { showSearch = true },
                        onOpenSearchWithQuery = { q ->
                            searchQuery = q
                            showSearch = true
                        },
                        contentPadding = innerPadding,
                    )
                }

                MainTab.DOWNLOADS -> DownloadsScreen(
                    downloads = downloads,
                    liveMetrics = liveMetrics,
                    watchHistory = watchHistory,
                    downloadPrefs = downloadPrefs,
                    storageStats = storageStats,
                    onPlayDownload = ::playDownloadedEntry,
                    onOpenExternal = ::openExternal,
                    onManageDownload = { manageDownloadTarget = it },
                    onPause = { app.downloads.pause(it.ott, it.contentId) },
                    onResume = { entry ->
                        if (entry.needsOtpVerification) {
                            requestOtp()
                        } else {
                            app.downloads.resume(entry.ott, entry.contentId)
                        }
                    },
                    onCancelOrDelete = { app.downloads.delete(it.ott, it.contentId) },
                    onDeleteSeries = { ott, titleId -> app.downloads.deleteSeriesDownloads(ott, titleId) },
                    onPauseAll = { app.downloads.pauseAll() },
                    onResumeAll = {
                        val resumable = downloads.filter { it.status.isResumable }
                        if (resumable.isNotEmpty() && resumable.all { it.needsOtpVerification }) {
                            requestOtp()
                        } else {
                            app.downloads.resumeAll()
                        }
                    },
                    onToggleWifiOnly = { enabled ->
                        app.prefs.updateDownloadPrefs { it.copy(wifiOnly = enabled) }
                    },
                    onVerifyOtp = { requestOtp() },
                    onBrowseHome = { currentTab = MainTab.HOME },
                    contentPadding = innerPadding,
                )

                MainTab.LIBRARY -> LibraryScreen(
                    bookmarks = visibleBookmarks,
                    history = visibleWatchHistory,
                    onOpenTitle = { ott, id -> detailStack.add(DetailRoute(ott, id)) },
                    onRemoveBookmark = { entry ->
                        removeBookmarkWithUndo(entry.ott, entry.titleId, entry.title)
                    },
                    onResumeHistory = ::resumeHistory,
                    onRemoveHistory = { entry ->
                        removeHistoryWithUndo(entry)
                    },
                    onClearHistory = { scope.launch { app.local.clearHistory() } },
                    onOpenSearch = { showSearch = true },
                    onBrowseHome = { currentTab = MainTab.HOME },
                    contentPadding = innerPadding,
                    malImported = malImported,
                    onOpenMalImport = {
                        malImportController.reset()
                        showMalImportSheet = true
                    },
                    onRemoveMalImported = { entry ->
                        scope.launch { malImportController.importRepository.remove(entry.anilistId) }
                    },
                    onClearMalImported = {
                        scope.launch { malImportController.importRepository.clearAll() }
                    },
                    selectedTabOverride = libraryTabOverride,
                    onConsumeTabOverride = { libraryTabOverride = null },
                )

                MainTab.SETTINGS -> SettingsScreen(
                    initialRoute = SettingsRoute.HUB,
                    apiConfig = apiConfig,
                    trackPrefs = trackPrefs,
                    downloadPrefs = downloadPrefs,
                    storageStats = storageStats,
                    autoUpdate = autoUpdate,
                    updateState = updateState,
                    hasToken = userToken.isNotBlank(),
                    activeTv = activeTv,
                    isTvReachable = tvReachable,
                    watchHistoryCount = watchHistory.size,
                    recentSearchesCount = recentSearches.size,
                    onSaveApiConfig = { cfg ->
                        app.prefs.updateApiConfig(cfg)
                        app.api.clearCache()
                        if (activeTv != null) {
                            scope.launch { app.cast.syncApiConfigToTv() }
                        }
                    },
                    onResetApiConfig = {
                        app.prefs.resetApiConfig()
                        app.api.clearCache()
                        if (activeTv != null) {
                            scope.launch { app.cast.syncApiConfigToTv() }
                        }
                    },
                    onUpdateTrackPrefs = { updater ->
                        app.prefs.updateTrackPrefs(updater)
                    },
                    onUpdateDownloadPrefs = { updater ->
                        app.prefs.updateDownloadPrefs(updater)
                    },
                    onToggleAutoUpdate = { enabled ->
                        app.prefs.setAutoUpdate(enabled)
                    },
                    onCheckForUpdate = {
                        updateBannerDismissed = false
                        scope.launch { app.updater.checkForUpdate(silent = false) }
                    },
                    onDownloadUpdate = { info ->
                        scope.launch { app.updater.downloadUpdate(info) }
                    },
                    onInstallUpdate = { file -> handleInstallApk(file) },
                    onOpenReleaseUrl = { url -> openReleaseInBrowser(url) },
                    onClearToken = { app.prefs.clearToken() },
                    onOpenOtp = {
                        requestOtp()
                    },
                    onOpenCast = {
                        pendingCastPlay = null
                        castSheetError = null
                        showCastSheet = true
                    },
                    onOpenDownloads = {
                        detailStack.clear()
                        currentTab = MainTab.DOWNLOADS
                    },
                    onClearHistory = { scope.launch { app.local.clearHistory() } },
                    onClearSearchHistory = { scope.launch { app.local.clearSearchHistory() } },
                    onClearCatalogCache = {
                        app.api.clearCache()
                        MovieDiscovery.clearCache()
                        homeFeeds.clear()
                        exploreCache.clear()
                        exploreCacheOrder.clear()
                    },
                    onBack = { currentTab = MainTab.HOME },
                    showRootBackButton = false,
                    contentBottomPadding = innerPadding.calculateBottomPadding(),
                    discordInviteAvailable = discordInviteUrl != null,
                    onOpenDiscord = { showDiscordInvite = true },
                    onOpenTelegram = { openTelegram() },
                )
            }
            }
        }

        AnimatedVisibility(
            visible = showSearch,
            enter = if (animationsEnabled) {
                fadeIn(tween(navEnterDur)) + slideInVertically(tween(navEnterDur)) { it / 24 }
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                fadeOut(tween(navExitDur)) + slideOutVertically(tween(navExitDur)) { it / 24 }
            } else {
                ExitTransition.None
            },
        ) {
            val showSearchCastMiniBar = activeTv != null && (tvStatus.isActive || tvStatus.isError)
            val searchInteractive = showSearch && topDetail == null
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MirrorColors.Canvas)
                    .then(if (topDetail != null) Modifier.semantics { hideFromAccessibility() } else Modifier)
                    .then(
                        if (!searchInteractive) {
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    SearchScreen(
                        api = app.api,
                        recentSearches = recentSearches,
                        onRecordSearch = { q -> scope.launch { app.local.recordSearch(q) } },
                        onDeleteSearch = { q -> scope.launch { app.local.deleteSearch(q) } },
                        onClearSearches = { scope.launch { app.local.clearSearchHistory() } },
                        onOpenTitle = { ott, id -> detailStack.add(DetailRoute(ott, id)) },
                        onBack = { showSearch = false },
                        initialQuery = searchQuery,
                        onQueryChanged = { searchQuery = it },
                        contentPadding = if (showSearchCastMiniBar) {
                            PaddingValues()
                        } else {
                            WindowInsets.navigationBars.asPaddingValues()
                        },
                    )
                }
                if (showSearchCastMiniBar) {
                    HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
                    CastMiniBar(
                        tv = activeTv!!,
                        status = tvStatus,
                        tokenSyncState = tvTokenSyncState,
                        onTogglePlayPause = {
                            scope.launch {
                                app.cast.sendControl(CastControlAction.TOGGLE_PLAY_PAUSE)
                                    .onFailure { Toast.makeText(context, friendlyErrorMessage(it.message, "Couldn’t reach your TV. Try again."), Toast.LENGTH_SHORT).show() }
                            }
                        },
                        onOpenRemote = {
                            pendingCastPlay = null
                            castSheetError = null
                            showCastSheet = true
                        },
                        onUnlockTv = { unlockTvFromMiniBar() },
                        onDismissError = { app.cast.clearErrorStatus() },
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = topDetail != null,
            enter = if (animationsEnabled) {
                fadeIn(tween(navEnterDur)) + slideInVertically(tween(navEnterDur)) { it / 24 }
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                fadeOut(tween(navExitDur)) + slideOutVertically(tween(navExitDur)) { it / 24 }
            } else {
                ExitTransition.None
            },
        ) {
            val displayedDetail = topDetail ?: lastDetail ?: return@AnimatedVisibility
            val detailInteractive = topDetail != null
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MirrorColors.Canvas)
                    .then(
                        if (!detailInteractive) {
                            Modifier.pointerInput(Unit) {
                                awaitPointerEventScope {
                                    while (true) {
                                        awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    ),
            ) {
                Box(modifier = Modifier.weight(1f)) {
                    AnimatedContent(
                        targetState = displayedDetail,
                        contentKey = { "${it.ott.code}:${it.id}" },
                        transitionSpec = {
                            if (navEnterDur == 0 && navExitDur == 0) {
                                EnterTransition.None togetherWith ExitTransition.None
                            } else {
                                fadeIn(tween(navEnterDur)) togetherWith fadeOut(tween(navExitDur))
                            }
                        },
                        label = "detail_route_fade",
                    ) { route ->
                        val isBookmarked = visibleBookmarks.any { it.ott == route.ott && it.titleId == route.id }
                        val hist = watchHistory.firstOrNull { it.ott == route.ott && it.titleId == route.id }
                        DetailScreen(
                            ott = route.ott,
                            titleId = route.id,
                            api = app.api,
                            local = app.local,
                            prefs = app.prefs,
                            isBookmarked = isBookmarked,
                            historyEntry = hist,
                            downloadsByKey = downloadsByKey,
                            liveMetrics = liveMetrics,
                            onBack = {
                                if (detailStack.isNotEmpty()) {
                                    detailStack.removeAt(detailStack.lastIndex)
                                }
                            },
                            onToggleBookmark = { detail ->
                                val pending = pendingRemovedBookmarkJobs.remove("${route.ott.code}:${route.id}")
                                when {
                                    pending != null -> pending.cancel()
                                    isBookmarked -> removeBookmarkWithUndo(route.ott, route.id, detail.title)
                                    else -> scope.launch { app.local.toggleBookmark(detail) }
                                }
                            },
                            onPlay = { req -> launchPlayer(req) },
                            isTvConnected = activeTv != null && tvReachable,
                            onOpenCast = {
                                pendingCastPlay = null
                                showCastSheet = true
                            },
                            onCastPlay = { req -> castToTv(req) },
                            onOpenRelated = { ott, id -> detailStack.add(DetailRoute(ott, id)) },
                            onDownloadMovie = { detail ->
                                startDownloadFlow(PendingDownloadRequest.Movie(detail))
                            },
                            onDownloadEpisode = { detail, season, ep ->
                                startDownloadFlow(PendingDownloadRequest.Episode(detail, season, ep))
                            },
                            onDownloadSeason = { detail, season, loadedEps ->
                                startDownloadFlow(PendingDownloadRequest.Season(detail, season, loadedEps))
                            },
                            onPauseDownload = { entry -> app.downloads.pause(entry.ott, entry.contentId) },
                            onResumeDownload = { entry ->
                                if (entry.needsOtpVerification) {
                                    requestOtp()
                                } else {
                                    app.downloads.resume(entry.ott, entry.contentId)
                                }
                            },
                            onManageDownload = { entry -> manageDownloadTarget = entry },
                            onOpenExternalDownload = { entry -> openExternal(entry) },
                        )
                    }
                }
                if (activeTv != null && (tvStatus.isActive || tvStatus.isError)) {
                    HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
                    CastMiniBar(
                        tv = activeTv!!,
                        status = tvStatus,
                        tokenSyncState = tvTokenSyncState,
                        onTogglePlayPause = {
                            scope.launch {
                                app.cast.sendControl(CastControlAction.TOGGLE_PLAY_PAUSE)
                                    .onFailure { Toast.makeText(context, friendlyErrorMessage(it.message, "Couldn’t reach your TV. Try again."), Toast.LENGTH_SHORT).show() }
                            }
                        },
                        onOpenRemote = {
                            pendingCastPlay = null
                            castSheetError = null
                            showCastSheet = true
                        },
                        onUnlockTv = { unlockTvFromMiniBar() },
                        onDismissError = { app.cast.clearErrorStatus() },
                        modifier = Modifier.navigationBarsPadding(),
                    )
                }
            }
        }
        if (overlayOpen) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
            )
        }
    }

    // Download Quality & Audio Selection Sheet
    pendingDownloadSheet?.let { req ->
        val (sheetTitle, sheetSubtitle, epCount, probeOtt, probeContentId) = when (req) {
            is PendingDownloadRequest.Movie -> {
                Quintuple(req.detail.title, "Movie · ${req.detail.ott.displayName}", 1, req.detail.ott, req.detail.id)
            }
            is PendingDownloadRequest.Episode -> {
                val epLabel = "S${req.season.number} · E${req.episode.num}" +
                    if (req.episode.title.isNotBlank()) " — ${req.episode.title}" else ""
                Quintuple(req.detail.title, epLabel, 1, req.detail.ott, req.episode.id)
            }
            is PendingDownloadRequest.Season -> {
                val count = req.season.episodeCount.takeIf { it > 0 } ?: req.loadedEpisodes.size.coerceAtLeast(1)
                val probeId = req.loadedEpisodes.firstOrNull()?.id.orEmpty()
                Quintuple(
                    "Download ${req.season.label}",
                    "${req.detail.title} · $count episodes",
                    count,
                    req.detail.ott,
                    probeId,
                )
            }
        }

        val isAnime = probeOtt == Ott.ANIME
        val initialAnimeAudio = if (isAnime) {
            when (req) {
                is PendingDownloadRequest.Episode ->
                    AnimeCanonicalId.audioOf(req.episode.id) ?: AnimeCanonicalId.audioOf(req.season.id)
                is PendingDownloadRequest.Season ->
                    AnimeCanonicalId.audioOf(req.season.id) ?: AnimeCanonicalId.audioOf(probeContentId)
                is PendingDownloadRequest.Movie -> null
            } ?: AnimeCanonicalId.AUDIO_SUB
        } else {
            ""
        }
        val titleId = when (req) {
            is PendingDownloadRequest.Movie -> req.detail.id
            is PendingDownloadRequest.Episode -> req.detail.id
            is PendingDownloadRequest.Season -> req.detail.id
        }
        val showKey = "${probeOtt.code}:$titleId"
        val generalLanguages = if (downloadPrefs.preferredAudioOnly) {
            listOfNotNull(trackPrefs.preferredAudio?.takeIf { it.isNotBlank() })
        } else {
            emptyList()
        }

        DownloadOptionsBottomSheet(
            title = sheetTitle,
            subtitle = sheetSubtitle,
            episodeCount = epCount,
            defaultQualityHeight = downloadPrefs.defaultQualityHeight,
            freeStorageBytes = storageStats.freeDeviceBytes,
            exportToGallery = downloadPrefs.exportToGallery,
            initialLanguages = app.prefs.showAudioLangs(showKey) ?: generalLanguages,
            otherEdition = when {
                !isAnime -> null
                initialAnimeAudio == AnimeCanonicalId.AUDIO_DUB -> "subtitled"
                else -> "dubbed"
            },
            probe = {
                if (probeContentId.isBlank()) {
                    Result.failure(IllegalStateException("No episode to probe"))
                } else {
                    runCatching { app.downloads.probeOptions(probeOtt, probeContentId) }
                }
            },
            onConfirm = { choice ->
                pendingDownloadSheet = null
                val chosenHeight = choice.qualityHeight
                if (choice.rememberQuality && chosenHeight > 0) {
                    app.prefs.updateDownloadPrefs { it.copy(defaultQualityHeight = chosenHeight) }
                }
                if (choice.languagesKnown) app.prefs.rememberShowAudioLangs(showKey, choice.audioLangs)
                val otherAudio = if (initialAnimeAudio == AnimeCanonicalId.AUDIO_DUB) {
                    AnimeCanonicalId.AUDIO_SUB
                } else {
                    AnimeCanonicalId.AUDIO_DUB
                }
                val editions = when {
                    !isAnime -> listOf(trackPrefs.preferredAudio.orEmpty())
                    choice.includeOtherEdition -> listOf(initialAnimeAudio, otherAudio)
                    else -> listOf(initialAnimeAudio)
                }
                for (chosenAudio in editions) {
                when (req) {
                    is PendingDownloadRequest.Movie -> {
                        app.downloads.enqueue(
                            EnqueueDownloadSpec(
                                ott = req.detail.ott,
                                contentId = req.detail.id,
                                titleId = req.detail.id,
                                title = req.detail.title,
                                isSeries = false,
                                poster = req.detail.poster,
                                backdrop = req.detail.backdrop,
                                runtime = req.detail.runtime,
                                qualityHeight = chosenHeight,
                                audioLang = chosenAudio,
                                audioLangs = choice.audioLangs,
                            ),
                        )
                        Toast.makeText(context, "Added \"${req.detail.title}\" to Downloads", Toast.LENGTH_SHORT).show()
                    }
                    is PendingDownloadRequest.Episode -> {
                        val targetAnimeAudio = if (isAnime) {
                            AnimeCanonicalId.normalizeAudio(chosenAudio.ifBlank { initialAnimeAudio })
                        } else {
                            null
                        }
                        val targetContentId = if (targetAnimeAudio != null) {
                            AnimeCanonicalId.withAudio(req.episode.id, targetAnimeAudio)
                        } else {
                            req.episode.id
                        }
                        val targetSeasonId = if (targetAnimeAudio != null) {
                            AnimeCanonicalId.withAudio(req.season.id.ifBlank { targetContentId }, targetAnimeAudio)
                        } else {
                            req.season.id
                        }
                        val targetAudioLang = if (targetAnimeAudio != null) {
                            AnimeEpisodeUxLogic.audioLabel(targetAnimeAudio)
                        } else {
                            chosenAudio
                        }
                        app.downloads.enqueue(
                            EnqueueDownloadSpec(
                                ott = req.detail.ott,
                                contentId = targetContentId,
                                titleId = req.detail.id,
                                title = req.detail.title,
                                isSeries = true,
                                poster = req.detail.poster,
                                backdrop = req.detail.backdrop,
                                seasonId = targetSeasonId,
                                seasonNum = req.season.number,
                                episodeNum = req.episode.num,
                                episodeTitle = req.episode.title,
                                stillUrl = req.episode.still,
                                runtime = req.episode.runtime,
                                qualityHeight = chosenHeight,
                                audioLang = targetAudioLang,
                                audioLangs = choice.audioLangs,
                            ),
                        )
                        val editionSuffix = if (targetAnimeAudio != null) " (${AnimeEpisodeUxLogic.audioShortBadge(targetAnimeAudio)})" else ""
                        Toast.makeText(
                            context,
                            "Downloading S${req.season.number} · E${req.episode.num}$editionSuffix",
                            Toast.LENGTH_SHORT,
                        ).show()
                    }
                    is PendingDownloadRequest.Season -> {
                        val targetAnimeAudio = if (isAnime) {
                            AnimeCanonicalId.normalizeAudio(chosenAudio.ifBlank { initialAnimeAudio })
                        } else {
                            null
                        }
                        val targetSeason = if (targetAnimeAudio != null) {
                            req.season.copy(id = AnimeCanonicalId.withAudio(req.season.id, targetAnimeAudio))
                        } else {
                            req.season
                        }
                        val targetLoaded = if (targetAnimeAudio != null) {
                            AnimeEpisodeUxLogic.remapEpisodesToAudio(req.loadedEpisodes, targetAnimeAudio)
                        } else {
                            req.loadedEpisodes
                        }
                        val targetAudioLang = if (targetAnimeAudio != null) {
                            AnimeEpisodeUxLogic.audioLabel(targetAnimeAudio)
                        } else {
                            chosenAudio
                        }
                        Toast.makeText(context, "Queueing ${targetSeason.label}…", Toast.LENGTH_SHORT).show()
                        scope.launch {
                            try {
                                val result = app.downloads.enqueueSeason(
                                    detail = req.detail,
                                    season = targetSeason,
                                    alreadyLoadedEpisodes = targetLoaded,
                                    qualityHeight = chosenHeight,
                                    audioLang = targetAudioLang,
                                audioLangs = choice.audioLangs,
                                )
                                val msg = when {
                                    result.addedCount > 0 ->
                                        "Queued ${result.addedCount} episode${if (result.addedCount == 1) "" else "s"} from ${targetSeason.label}"
                                    result.totalCount == 0 ->
                                        "No episodes available in ${targetSeason.label}"
                                    else ->
                                        "All ${result.totalCount} episode${if (result.totalCount == 1) "" else "s"} in ${targetSeason.label} are already downloaded or queued"
                                }
                                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                val reason = t.message?.takeIf { it.isNotBlank() }
                                    ?: "Check your connection and try again."
                                Toast.makeText(
                                    context,
                                    "Couldn't queue ${targetSeason.label}: $reason",
                                    Toast.LENGTH_LONG,
                                ).show()
                            }
                        }
                    }
                }
                }
            },
            onNeedOtp = {
                requestOtp(forDownload = req)
            },
            onDismiss = { pendingDownloadSheet = null },
        )
    }

    // Download Item Management Action Sheet
    manageDownloadTarget?.let { target ->
        val latestTarget = downloadsByKey[target.key] ?: target
        DownloadItemActionSheet(
            entry = latestTarget,
            onDownloadNext = { app.downloads.downloadNext(latestTarget.ott, latestTarget.contentId) },
            onPlayOffline = {
                val epQueue = if (latestTarget.isSeries) {
                    app.downloads.completedEpisodesForTitle(latestTarget.ott, latestTarget.titleId)
                        .filter { latestTarget.ott != Ott.ANIME || it.seasonId == latestTarget.seasonId }
                        .map { d ->
                        EpisodeItem(
                            id = d.contentId,
                            num = d.episodeNum,
                            title = d.episodeTitle,
                            desc = "",
                            runtime = d.runtime,
                            still = d.localPosterPath.ifBlank { d.stillUrl },
                        )
                    }
                } else {
                    emptyList()
                }
                playDownloadedEntry(latestTarget, epQueue)
            },
            onOpenExternal = { openExternal(latestTarget) },
            onShareFile = {
                if (!PublicMediaStorage.shareDownloadedFile(context, latestTarget)) {
                    Toast.makeText(context, "Unable to share this file", Toast.LENGTH_SHORT).show()
                }
            },
            onOpenDetails = {
                detailStack.add(DetailRoute(latestTarget.ott, latestTarget.titleId))
            },
            onPause = { app.downloads.pause(latestTarget.ott, latestTarget.contentId) },
            onResume = {
                if (latestTarget.needsOtpVerification) {
                    requestOtp()
                } else {
                    app.downloads.resume(latestTarget.ott, latestTarget.contentId)
                }
            },
            onVerifyOtp = { requestOtp() },
            onDelete = {
                if (latestTarget.status != DownloadStatus.COMPLETED && latestTarget.progressFraction > 0.10f) {
                    pendingCancelDownload = latestTarget
                } else {
                    app.downloads.delete(latestTarget.ott, latestTarget.contentId)
                }
            },
            onDismiss = { manageDownloadTarget = null },
        )
    }

    pendingCancelDownload?.let { entry ->
        val downloadedText = com.personal.mirror.data.download.DownloadFormatters.formatBytes(entry.downloadedBytes)
        AlertDialog(
            onDismissRequest = { pendingCancelDownload = null },
            containerColor = MirrorColors.Surface1,
            shape = RoundedCornerShape(MirrorDimens.SheetRadius),
            title = {
                Text(
                    text = "Cancel download?",
                    style = MaterialTheme.typography.titleLarge,
                )
            },
            text = {
                Text(
                    text = "${(entry.progressFraction * 100f).toInt()}% ($downloadedText) of ${entry.title} will be removed.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            dismissButton = {
                TextButton(onClick = { pendingCancelDownload = null }) {
                    Text("Keep", color = MirrorColors.TextSecondary)
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingCancelDownload = null
                        app.downloads.delete(entry.ott, entry.contentId)
                    },
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.Danger,
                        contentColor = MirrorColors.DangerFg,
                    ),
                ) {
                    Text("Cancel download", color = MirrorColors.DangerFg)
                }
            },
        )
    }

    if (showOtpSheet) {
        OtpBottomSheet(
            imageUrl = otpImageUrl,
            isLoadingImage = otpLoadingImage,
            isSubmitting = otpSubmitting,
            errorMessage = otpError,
            onRefreshImage = { loadOtpImage() },
            onSubmit = { code ->
                otpSubmitting = true
                otpError = null
                scope.launch {
                    runCatching { app.api.login(code) }
                        .onSuccess { tok ->
                            app.prefs.saveToken(tok)
                            app.downloads.onTokenRefreshed()
                            app.cast.onMobileTokenUpdated()
                            showOtpSheet = false
                            val toPlay = pendingPlay
                            pendingPlay = null
                            val toCast = pendingCastAfterOtp
                            pendingCastAfterOtp = null
                            val toDownload = pendingDownloadAfterOtp
                            pendingDownloadAfterOtp = null
                            if (toCast != null) {
                                castToTv(toCast)
                            } else if (toPlay != null) {
                                context.startActivity(PlayerActivity.createIntent(context, toPlay))
                            } else if (toDownload != null) {
                                ensureDownloadPermissions()
                                pendingDownloadSheet = toDownload
                            }
                        }
                        .onFailure { err ->
                            otpError = friendlyErrorMessage(err.message, "That code didn't work. Try again.")
                        }
                    otpSubmitting = false
                }
            },
            onDismiss = {
                showOtpSheet = false
                pendingPlay = null
                pendingCastAfterOtp = null
                pendingDownloadAfterOtp = null
            },
        )
    }

    if (showDiscordInvite && !showOtpSheet && !showCastSheet) {
        DiscordInviteBottomSheet(
            inviteUrl = discordInviteUrl,
            onJoinTelegram = ::openTelegram,
            onJoinDiscord = { url -> openCommunityLink(url) },
            onCopyInviteLink = { url -> copyDiscordInviteLink(url) },
            onDismiss = { showDiscordInvite = false },
        )
    }

    if (showMalImportSheet) {
        MalImportBottomSheet(
            state = malImportUiState,
            onPickFile = {
                malDocumentPicker.launch(arrayOf("*/*"))
            },
            onTogglePlanToWatch = { checked ->
                malImportController.updateOptions { it.copy(includePlanToWatch = checked) }
            },
            onToggleWatching = { checked ->
                malImportController.updateOptions { it.copy(includeWatching = checked) }
            },
            onToggleCompleted = { checked ->
                malImportController.updateOptions { it.copy(includeCompleted = checked) }
            },
            onConfirmImport = {
                malImportController.confirmImport()
            },
            onRetryFailed = {
                malImportController.retryFailedLookups()
            },
            onCancelOperation = {
                malImportController.cancelActiveOperation()
            },
            onViewImportedList = {
                showMalImportSheet = false
                malImportController.reset()
                currentTab = MainTab.LIBRARY
                libraryTabOverride = 2
            },
            onDismiss = {
                showMalImportSheet = false
                malImportController.reset()
            },
        )
    }

    if (showCastSheet) {
        CastControlBottomSheet(
            castManager = app.cast,
            pendingPlay = pendingCastPlay,
            initialQrPairing = activeQrPairing,
            onClearInitialQrPairing = { activeQrPairing = null },
            initialErrorMessage = castSheetError,
            onClearInitialError = { castSheetError = null },
            onNeedMobileOtp = {
                val queuedCast = pendingCastPlay
                showCastSheet = false
                pendingCastPlay = null
                requestOtp(forCast = queuedCast)
            },
            onPlaySent = { tvName ->
                val title = pendingCastPlay?.title.orEmpty()
                pendingCastPlay = null
                castSheetError = null
                Toast.makeText(
                    context,
                    if (title.isNotBlank()) "Playing \"$title\" on $tvName" else "Sent to $tvName",
                    Toast.LENGTH_SHORT,
                ).show()
            },
            onToast = { msg ->
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            },
            onDismiss = {
                showCastSheet = false
                pendingCastPlay = null
                activeQrPairing = null
                castSheetError = null
            },
        )
    }
}

private data class Quintuple<A, B, C, D, E>(
    val first: A,
    val second: B,
    val third: C,
    val fourth: D,
    val fifth: E,
)

@Composable
private fun MirrorBottomBar(
    current: MainTab,
    activeDownloadCount: Int,
    hasUpdateBadge: Boolean,
    animationsEnabled: Boolean = true,
    onSelect: (MainTab) -> Unit,
) {
    val colorDur = if (animationsEnabled) 160 else 0
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(MirrorColors.Canvas.copy(alpha = 0.96f))
            .navigationBarsPadding(),
    ) {
        HorizontalDivider(thickness = 0.75.dp, color = MirrorColors.Hairline)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup()
                .padding(horizontal = 4.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MainTab.entries.forEach { tab ->
                val selected = tab == current
                val labelColor by animateColorAsState(
                    targetValue = if (selected) MirrorColors.TextPrimary else MirrorColors.TextTertiary,
                    animationSpec = tween(colorDur),
                    label = "navLabelColor",
                )
                val iconColor by animateColorAsState(
                    targetValue = if (selected) MirrorColors.Accent else MirrorColors.TextTertiary,
                    animationSpec = tween(colorDur),
                    label = "navIconColor",
                )
                val pillColor by animateColorAsState(
                    targetValue = if (selected) MirrorColors.AccentMuted else ComposeColor.Transparent,
                    animationSpec = tween(colorDur),
                    label = "navPillColor",
                )
                val tabDescription = when {
                    tab == MainTab.SETTINGS && hasUpdateBadge -> "Settings, update available"
                    tab == MainTab.DOWNLOADS && activeDownloadCount > 0 -> "Downloads, $activeDownloadCount active"
                    else -> tab.label
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 48.dp)
                        .semantics { contentDescription = tabDescription }
                        .selectable(
                            selected = selected,
                            role = Role.Tab,
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { onSelect(tab) },
                        )
                        .padding(vertical = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(3.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(14.dp))
                            .background(pillColor)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(contentAlignment = Alignment.TopEnd) {
                            Icon(
                                imageVector = tab.icon,
                                contentDescription = null,
                                tint = iconColor,
                                modifier = Modifier.size(22.dp),
                            )
                            if (tab == MainTab.DOWNLOADS && activeDownloadCount > 0) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = 7.dp, y = (-3).dp)
                                        .size(16.dp)
                                        .clip(CircleShape)
                                        .background(MirrorColors.Accent),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = if (activeDownloadCount > 9) "9+" else "$activeDownloadCount",
                                        style = MaterialTheme.typography.labelSmall.copy(
                                            color = MirrorColors.Canvas,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 9.sp,
                                        ),
                                    )
                                }
                            } else if (tab == MainTab.SETTINGS && hasUpdateBadge) {
                                Box(
                                    modifier = Modifier
                                        .offset(x = 4.dp, y = (-2).dp)
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(MirrorColors.Accent),
                                )
                            }
                        }
                    }
                    Text(
                        text = tab.label,
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = labelColor,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        maxLines = 1,
                        softWrap = false,
                    )
                }
            }
        }
    }
}
