package com.personal.mirror.tv.player

import com.personal.mirror.player.StallTracker
import com.personal.mirror.player.FixedQuality
import android.os.SystemClock
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.accessibility.CaptioningManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Key
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.personal.mirror.cast.CastControlAction
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.cast.CastTrackItem
import com.personal.mirror.data.anime.AnimeAudioSwitchTracker
import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeConfig
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.anime.AnimePlaybackPrefs
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.local.NextEpisodeRef
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.PlaybackLaunchTarget
import com.personal.mirror.data.local.PlaybackResumeResolver
import com.personal.mirror.data.local.ProfileSession
import com.personal.mirror.data.local.SavedPlaybackState
import com.personal.mirror.data.local.findNextEpisodeInList
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.player.ExternalSubtitleTrack
import com.personal.mirror.player.NextEpisodePreloader
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.PlaybackPressure
import com.personal.mirror.player.SegmentSkipper
import com.personal.mirror.player.SkipSegmentKind
import com.personal.mirror.player.StreamRequestGuard
import com.personal.mirror.player.StreamingConfig
import com.personal.mirror.player.SubtitleColor
import com.personal.mirror.player.SubtitleFetcher
import com.personal.mirror.player.SubtitleFont
import com.personal.mirror.player.SubtitlePosition
import com.personal.mirror.player.WebVttParser
import com.personal.mirror.tv.ui.components.TvSubtitleText
import com.personal.mirror.tv.ui.components.subtitleAlignment
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.SubtitleWeight
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.player.VideoQualityOption
import com.personal.mirror.player.VideoTrackCandidate
import com.personal.mirror.player.VttCue
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.TvMotion
import com.personal.mirror.tv.acceleratedSeekDeltaMs
import com.personal.mirror.tv.friendlyTvError
import com.personal.mirror.tv.previousEpisodeInList
import com.personal.mirror.tv.shouldAutoDismissOtpDialog
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.components.TvOtpDialog
import com.personal.mirror.tv.ui.components.TvStatusBanner
import com.personal.mirror.tv.ui.components.rememberTvAnimationsEnabled
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import com.personal.mirror.tv.ui.theme.TvTabularStyle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

private data class TvTrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val lang: String,
    val selected: Boolean,
)

@OptIn(UnstableApi::class)
class TvPlayerActivity : ComponentActivity() {

    private lateinit var app: TvMirrorApp
    private lateinit var owner: ProfileSession
    private var castSessionId = ""

    /** Set for a cast nobody on the TV chose a viewer for. Nothing about it is saved. */
    private var historyOff = false
    private var exoPlayer: ExoPlayer? = null
    private lateinit var subtitleFetcher: SubtitleFetcher

    private var currentRequest by mutableStateOf<PlayRequest?>(null)
    private var isLoading by mutableStateOf(true)
    private var isBuffering by mutableStateOf(false)
    private var isPlaying by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var isOtpError by mutableStateOf(false)
    private var positionMs by mutableLongStateOf(0L)
    private var bufferedMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)

    private var osdVisible by mutableStateOf(true)
    private var showTracksDrawer by mutableStateOf(false)
    private var showEpisodesDrawer by mutableStateOf(false)
    private var resizeMode by mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT)
    private var playbackSpeed by mutableFloatStateOf(1.0f)
    private var seekBadgeText by mutableStateOf<String?>(null)
    private var quickSeekBarVisible by mutableStateOf(false)
    private var statusBannerText by mutableStateOf<String?>(null)
    private var seekAccumSec = 0
    private var pendingSeekTargetMs: Long? = null
    private var systemCaptionScale by mutableFloatStateOf(1.0f)
    private val consumedDownKeys = mutableSetOf<Int>()

    // In-player OTP recovery state (also auto-recovers when Phone syncs a fresh token)
    private var showOtpDialog by mutableStateOf(false)
    private var tokenAtOtpError by mutableStateOf("")
    private var otpImageUrl by mutableStateOf<String?>(null)
    private var otpLoading by mutableStateOf(false)
    private var otpSubmitting by mutableStateOf(false)
    private var otpError by mutableStateOf<String?>(null)

    private var audioTracks by mutableStateOf<List<TvTrackOption>>(emptyList())
    private var videoQualityOptions by mutableStateOf<List<VideoQualityOption>>(emptyList())
    private var autoVideoQuality by mutableStateOf(true)
    private var liveVideoHeight by mutableIntStateOf(0)
    private var externalSubTracks by mutableStateOf<List<ExternalSubtitleTrack>>(emptyList())
    private var subtitlesLoading by mutableStateOf(false)
    private var activeSubTrackId by mutableStateOf<String?>(null)
    private var subtitleOffsetMs by mutableStateOf(0L)
    private var activeSubCues by mutableStateOf<List<VttCue>>(emptyList())
    private var activeSubLines by mutableStateOf<List<String>>(emptyList())

    private val nextPreloader by lazy { NextEpisodePreloader(lifecycleScope) }

    private var nextEpisode by mutableStateOf<NextEpisodeRef?>(null)
    private var nextQueue by mutableStateOf<List<EpisodeItem>>(emptyList())
    private var upNextCountdown by mutableIntStateOf(-1)
    private var activeSkipSegment by mutableStateOf<SkipSegmentKind?>(null)
    private var currentProviderLabel by mutableStateOf("")

    private var initialLoadJob: Job? = null
    private var loadJob: Job? = null
    private var hideOsdJob: Job? = null
    private var seekBadgeJob: Job? = null
    private var seekCommitJob: Job? = null
    private var bannerJob: Job? = null
    private var subtitleLoadJob: Job? = null
    private var skipEnrichmentJob: Job? = null
    private var upNextJob: Job? = null

    private val segmentSkipper = SegmentSkipper()
    private var currentStream: StreamInfo? = null
    private var currentStreamHeaders: Map<String, String> = emptyMap()
    private var currentStreamUserAgent: String = ""
    private var skipEnrichedForContentId: String = ""
    private val animeFailedProviders = mutableListOf<String>()
    private val streamRequestGuard = StreamRequestGuard()
    private val animePrefs by lazy { AnimePlaybackPrefs.get(this) }
    private val animeAudioSwitchTracker = AnimeAudioSwitchTracker()

    private var lastRecoveredAtMs = 0L
    private var recoveryAttempts = 0
    private var hasAppliedInitialAudioPref = false
    private var hasAppliedInitialVideoPref = false
    private var hasPreparedCurrentStream = false
    private var pendingSeekMs = 0L
    private var awaitingInitialSeek = false
    private var initialSeekRetried = false
    private var initialSeekWaitTicks = 0
    private var lastKnownContentId = ""
    private var lastKnownPositionMs = 0L
    private var endedReported = false
    private var currentStreamReferer: String = ""
    private var sessionAudioLangOverride: String = ""
    private var sessionSubtitleLangOverride: String = ""
    private var playerViewRef: PlayerView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = TvMirrorApp.instance
        owner = app.local.captureOwner()
        castSessionId = savedInstanceState?.getString(STATE_CAST_SESSION)
            ?: intent.getStringExtra(EXTRA_CAST_SESSION).orEmpty()
        historyOff = savedInstanceState?.getBoolean(STATE_HISTORY_OFF) == true
        app.castController.privatePlayback.value = historyOff
        watchViewer(restored = savedInstanceState != null)
        app.clearImageMemoryForPlayback()

        // Isolate subtitle requests on the API OkHttpClient so VTT segment downloads NEVER
        // compete with HLS video/audio chunks on streamHttpClient's per-host connection slots.
        subtitleFetcher = SubtitleFetcher(app.httpClient)
        playbackSpeed = app.prefs.currentTrackPrefs().playbackSpeed
        systemCaptionScale = readSystemCaptionScale()

        val player = StreamingConfig.createExoPlayer(
            context = this,
            bandwidthMeter = app.bandwidthMeter,
            profile = app.streamingProfile,
        )
        // Disable Media3's internal HLS text renderer — NetMirror's WebVTT segments lack
        // X-TIMESTAMP-MAP and TvPlayerScreen renders external WebVTT directly in Compose.
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        exoPlayer = player
        attachPlayerListener(player)
        player.addListener(PlaybackPressure.listener(player))

        val initialReq = parseIntent(intent)
        val savedSnapshot = restoreSavedState(savedInstanceState)
        if (initialReq == null && savedSnapshot == null) {
            finish()
            return
        }

        val baseReq = savedSnapshot?.first ?: initialReq!!
        currentRequest = baseReq
        positionMs = baseReq.startPositionMs
        pendingSeekMs = baseReq.startPositionMs
        resetKnownPosition(baseReq.contentId, baseReq.startPositionMs)

        startForegroundLoops()
        resolveAndStartInitialPlayback(
            isRestoringInstance = savedInstanceState != null,
            intentReq = initialReq ?: baseReq,
            savedSnapshot = savedSnapshot,
        )

        setContent {
            TvMirrorTheme {
                val trackPrefs by app.prefs.trackPrefs.collectAsState()
                val castRunning by app.castController.isRunning.collectAsState()
                val currentPin by app.castController.currentPin.collectAsState()
                val boundPort by app.castController.boundPort.collectAsState()
                val lanAddresses by app.castController.lanAddresses.collectAsState()
                val tvDeviceName by app.castController.deviceName.collectAsState()

                TvPlayerScreen(
                    player = player,
                    request = currentRequest,
                    isLoading = isLoading,
                    isBuffering = isBuffering,
                    isPlaying = isPlaying,
                    errorMessage = errorMessage,
                    isOtpError = isOtpError,
                    positionMs = positionMs,
                    bufferedMs = bufferedMs,
                    durationMs = durationMs,
                    osdVisible = osdVisible,
                    quickSeekBarVisible = quickSeekBarVisible,
                    showTracksDrawer = showTracksDrawer,
                    showEpisodesDrawer = showEpisodesDrawer,
                    showOtpDialog = showOtpDialog,
                    statusBannerText = statusBannerText,
                    resizeMode = resizeMode,
                    playbackSpeed = playbackSpeed,
                    keepScreenOn = isPlaying || isLoading || isBuffering,
                    seekBadgeText = seekBadgeText,
                    subtitleLines = activeSubLines,
                    subtitleFontSp = trackPrefs.subtitleSize.fontSp * systemCaptionScale,
                    subtitleSize = trackPrefs.subtitleSize,
                    subtitleStyle = trackPrefs.subtitleStyle,
                    subtitlePosition = trackPrefs.subtitlePosition,
                    subtitleHeightOverride = trackPrefs.customSubtitleHeightPercent,
                    subtitleOffsetMs = subtitleOffsetMs,
                    subtitleWeight = trackPrefs.subtitleWeight,
                    subtitleColor = trackPrefs.subtitleColor,
                    subtitleFont = trackPrefs.subtitleFont,
                    audioTracks = audioTracks,
                    videoQualityOptions = videoQualityOptions,
                    autoVideoQuality = autoVideoQuality,
                    liveVideoHeight = liveVideoHeight,
                    subTracks = externalSubTracks,
                    subtitlesLoading = subtitlesLoading,
                    activeSubTrackId = activeSubTrackId,
                    maxHeight = trackPrefs.maxHeight,
                    nextEpisode = nextEpisode,
                    episodeQueue = nextQueue,
                    upNextCountdown = upNextCountdown,
                    activeSkipSegment = activeSkipSegment,
                    animeAudioCode = currentRequest?.takeIf { it.ott == Ott.ANIME }?.let { AnimeCanonicalId.audioOf(it.contentId) },
                    animeProviderLabel = currentProviderLabel,
                    onPlayerViewBound = { playerViewRef = it },
                    onTogglePlayPause = { togglePlayPause() },
                    onSeekDelta = { delta -> seekBy(delta, showFullOsd = true, commitImmediately = true) },
                    onScrubDelta = { delta -> seekBy(delta, showFullOsd = true, commitImmediately = false) },
                    onCommitScrub = { commitPendingSeek() },
                    onHideOsd = { osdVisible = false },
                    onSkipSegment = { skipActiveSegment() },
                    onDismissSkipSegment = { dismissActiveSkipSegment() },
                    onSwitchAnimeAudio = { code -> switchAnimeAudio(code) },
                    onOpenTracks = {
                        showEpisodesDrawer = false
                        showTracksDrawer = true
                        osdVisible = false
                    },
                    onCloseTracks = {
                        showTracksDrawer = false
                        showOsdTemporarily()
                    },
                    onOpenEpisodes = {
                        showTracksDrawer = false
                        showEpisodesDrawer = true
                        osdVisible = false
                    },
                    onCloseEpisodes = {
                        showEpisodesDrawer = false
                        showOsdTemporarily()
                    },
                    onSelectEpisode = { ep ->
                        showEpisodesDrawer = false
                        playEpisodeFromQueue(ep)
                    },
                    onSelectAudio = { selectAudioTrack(it) },
                    onSelectSubtitle = { selectSubtitleTrack(it, persist = true) },
                    onSelectSubSize = { sz -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleSize = sz) } },
                    onSelectSubStyle = { st -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleStyle = st) } },
                    onSelectSubFont = { f -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleFont = f) } },
                    onSelectSubColor = { c -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleColor = c) } },
                    onSelectSubWeight = { w -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleWeight = w) } },
                    onSelectSubPosition = { p -> app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitlePosition = p, customSubtitleHeightPercent = null) } },
                    onNudgeSubHeight = { delta ->
                        app.prefs.updateTrackPrefs(owner.profileId) {
                            it.copy(customSubtitleHeightPercent = (it.subtitleHeightPercent + delta).coerceIn(0, 100))
                        }
                    },
                    onChangeSubOffset = { changeSubtitleOffset(it) },
                    onResetSubAppearance = { app.prefs.updateTrackPrefs(owner.profileId) { it.resetSubtitleAppearance() } },
                    onSelectVideoQualityOption = { opt -> selectVideoQualityOption(opt) },
                    onSelectQuality = { applyMaxHeight(it) },
                    onSelectSpeed = { applyPlaybackSpeed(it) },
                    onSelectResizeMode = { resizeMode = it },
                    onPlayNextNow = { playNextEpisode() },
                    onCancelUpNext = {
                        cancelUpNext()
                        nextPreloader.cancel()
                    },
                    onOpenOtp = { openInPlayerOtp() },
                    onRetry = { currentRequest?.let { startPlayback(it.copy(startPositionMs = bestKnownPositionMs())) } },
                    onExit = { finish() },
                )

                val lanAddr = lanAddresses.firstOrNull()?.let { ip ->
                    if (boundPort > 0) "$ip:$boundPort" else ip
                } ?: "Same Wi-Fi"
                val pairingQrUrl = remember(castRunning, lanAddresses, boundPort, currentPin, tvDeviceName) {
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
                        lifecycleScope.launch {
                            runCatching { app.api.login(code) }
                                .onSuccess { token ->
                                    app.prefs.saveToken(token)
                                    showOtpDialog = false
                                    isOtpError = false
                                    errorMessage = null
                                    currentRequest?.let { req ->
                                        startPlayback(req.copy(startPositionMs = bestKnownPositionMs()))
                                    }
                                }
                                .onFailure { err ->
                                    otpError = friendlyTvError(err, "That code didn't match. Try again.")
                                }
                            otpSubmitting = false
                        }
                    },
                    onDismiss = { showOtpDialog = false },
                )
            }
        }
    }

    private fun updateKeepScreenOn() {
        val active = isPlaying || isLoading || isBuffering
        if (active) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        playerViewRef?.keepScreenOn = active
    }

    private fun openInPlayerOtp() {
        tokenAtOtpError = app.prefs.currentToken()
        showOtpDialog = true
        app.castController.refreshLanAddresses()
        loadOtpImage()
    }

    private fun loadOtpImage() {
        otpLoading = true
        otpError = null
        lifecycleScope.launch {
            runCatching { app.api.loginImage() }
                .onSuccess { otpImageUrl = it }
                .onFailure { otpError = friendlyTvError(it, "Couldn't load the verification picture. Try again.") }
            otpLoading = false
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_CAST_SESSION, castSessionId)
        outState.putBoolean(STATE_HISTORY_OFF, historyOff)
        val req = currentRequest ?: return
        val savedPos = bestKnownPositionMs()
        outState.putString(STATE_OTT, req.ott.code)
        outState.putString(STATE_TITLE_ID, req.titleId)
        outState.putString(STATE_TITLE, req.title)
        outState.putBoolean(STATE_IS_SERIES, req.isSeries)
        outState.putString(STATE_POSTER, req.poster)
        outState.putString(STATE_BACKDROP, req.backdrop)
        outState.putString(STATE_CONTENT_ID, req.contentId)
        outState.putString(STATE_SEASON_ID, req.seasonId)
        outState.putInt(STATE_SEASON_NUM, req.seasonNum)
        outState.putInt(STATE_EPISODE_NUM, req.episodeNum)
        outState.putString(STATE_EPISODE_TITLE, req.episodeTitle)
        outState.putString(STATE_STILL_URL, req.stillUrl)
        outState.putLong(STATE_POSITION_MS, savedPos)
        outState.putLong(STATE_SAVED_AT_MS, System.currentTimeMillis())
        if (req.audioLangOverride.isNotBlank()) outState.putString(STATE_AUDIO_OVERRIDE, req.audioLangOverride)
        if (req.subtitleLangOverride.isNotBlank()) outState.putString(STATE_SUB_OVERRIDE, req.subtitleLangOverride)
        val queueToSave = nextQueue.ifEmpty { req.queue }
        if (queueToSave.isNotEmpty()) {
            outState.putString(STATE_QUEUE_JSON, encodeQueue(queueToSave))
        }
    }

    private fun restoreSavedState(savedInstanceState: Bundle?): Pair<PlayRequest, SavedPlaybackState>? {
        savedInstanceState ?: return null
        val contentId = savedInstanceState.getString(STATE_CONTENT_ID)?.trim().orEmpty()
        if (contentId.isBlank()) return null
        val titleId = savedInstanceState.getString(STATE_TITLE_ID)?.trim().orEmpty().ifEmpty { contentId }
        val posMs = savedInstanceState.getLong(STATE_POSITION_MS, 0L).coerceAtLeast(0L)
        val savedAtMs = savedInstanceState.getLong(STATE_SAVED_AT_MS, 0L).coerceAtLeast(0L)
        val queue = decodeQueue(savedInstanceState.getString(STATE_QUEUE_JSON))
        val req = PlayRequest(
            ott = Ott.fromCode(savedInstanceState.getString(STATE_OTT)),
            titleId = titleId,
            title = savedInstanceState.getString(STATE_TITLE).orEmpty(),
            isSeries = savedInstanceState.getBoolean(STATE_IS_SERIES, false),
            poster = savedInstanceState.getString(STATE_POSTER).orEmpty(),
            backdrop = savedInstanceState.getString(STATE_BACKDROP).orEmpty(),
            contentId = contentId,
            seasonId = savedInstanceState.getString(STATE_SEASON_ID).orEmpty(),
            seasonNum = savedInstanceState.getInt(STATE_SEASON_NUM, 0),
            episodeNum = savedInstanceState.getInt(STATE_EPISODE_NUM, 0),
            episodeTitle = savedInstanceState.getString(STATE_EPISODE_TITLE).orEmpty(),
            stillUrl = savedInstanceState.getString(STATE_STILL_URL).orEmpty(),
            startPositionMs = posMs,
            queue = queue,
            audioLangOverride = savedInstanceState.getString(STATE_AUDIO_OVERRIDE).orEmpty(),
            subtitleLangOverride = savedInstanceState.getString(STATE_SUB_OVERRIDE).orEmpty(),
        )
        val savedState = SavedPlaybackState(
            contentId = contentId,
            seasonId = req.seasonId,
            seasonNum = req.seasonNum,
            episodeNum = req.episodeNum,
            episodeTitle = req.episodeTitle,
            stillUrl = req.stillUrl,
            positionMs = posMs,
            savedAtMs = savedAtMs,
        )
        return req to savedState
    }

    private fun resolveAndStartInitialPlayback(
        isRestoringInstance: Boolean,
        intentReq: PlayRequest,
        savedSnapshot: Pair<PlayRequest, SavedPlaybackState>?,
    ) {
        initialLoadJob?.cancel()
        initialLoadJob = lifecycleScope.launch {
            val baseMeta = savedSnapshot?.first ?: intentReq
            val savedState = savedSnapshot?.second
            val intentTarget = PlaybackLaunchTarget(
                contentId = intentReq.contentId,
                seasonId = intentReq.seasonId,
                seasonNum = intentReq.seasonNum,
                episodeNum = intentReq.episodeNum,
                episodeTitle = intentReq.episodeTitle,
                stillUrl = intentReq.stillUrl,
                startPositionMs = intentReq.startPositionMs,
                isSeries = intentReq.isSeries,
            )
            val dbHistory = if (baseMeta.titleId.isNotEmpty()) {
                app.local.getWatchHistoryEntry(baseMeta.ott, baseMeta.titleId, owner)
            } else {
                null
            }
            val candidateContentId = savedState?.contentId?.ifBlank { null } ?: intentReq.contentId
            val dbEpisodeProgress = if (baseMeta.isSeries) {
                val switchedEpisodeId = if (
                    isRestoringInstance &&
                    dbHistory != null &&
                    dbHistory.isSeries &&
                    dbHistory.lastContentId.isNotBlank() &&
                    dbHistory.lastContentId != candidateContentId &&
                    (savedState == null || dbHistory.updatedAt > savedState.savedAtMs) &&
                    !TrackLogic.isCompleted(dbHistory.positionMs, dbHistory.durationMs)
                ) {
                    dbHistory.lastContentId
                } else {
                    candidateContentId
                }
                if (switchedEpisodeId.isNotEmpty()) app.local.getEpisodeProgress(baseMeta.ott, switchedEpisodeId, owner) else null
            } else {
                null
            }

            val resolved = PlaybackResumeResolver.resolve(
                isRestoringInstance = isRestoringInstance,
                intentTarget = intentTarget,
                savedState = savedState,
                watchHistory = dbHistory,
                episodeProgress = dbEpisodeProgress,
                fallbackStillUrl = baseMeta.backdrop.ifBlank { baseMeta.poster },
            )
            val resolvedReq = baseMeta.copy(
                contentId = resolved.contentId,
                seasonId = resolved.seasonId,
                seasonNum = resolved.seasonNum,
                episodeNum = resolved.episodeNum,
                episodeTitle = resolved.episodeTitle,
                stillUrl = resolved.stillUrl,
                startPositionMs = resolved.startPositionMs,
            )
            startPlayback(resolvedReq)
        }
    }

    private fun resetKnownPosition(contentId: String, posMs: Long) {
        lastKnownContentId = contentId
        lastKnownPositionMs = posMs.coerceAtLeast(0L)
    }

    private fun recordKnownPosition(posMs: Long) {
        val contentId = currentRequest?.contentId.orEmpty()
        if (contentId.isEmpty()) return
        lastKnownContentId = contentId
        lastKnownPositionMs = posMs.coerceAtLeast(0L)
    }

    private fun bestKnownPositionMs(): Long {
        val player = exoPlayer
        val dur = player?.duration?.takeIf { it != C.TIME_UNSET && it > 0L } ?: durationMs
        val contentId = currentRequest?.contentId.orEmpty()
        val playerPos = if (player != null && hasPreparedCurrentStream && !awaitingInitialSeek) {
            player.currentPosition.coerceAtLeast(0L)
        } else {
            0L
        }
        val tracked = if (lastKnownContentId == contentId) lastKnownPositionMs else 0L
        val candidate = when {
            hasPreparedCurrentStream && !awaitingInitialSeek && playerPos > 0L -> playerPos
            hasPreparedCurrentStream && !awaitingInitialSeek && player != null && player.playbackState != Player.STATE_IDLE && tracked <= 0L -> 0L
            tracked > 0L -> tracked
            pendingSeekMs > 0L -> pendingSeekMs
            else -> positionMs.coerceAtLeast(0L)
        }
        return if (dur > 0L) candidate.coerceIn(0L, dur) else candidate.coerceAtLeast(0L)
    }

    /** Playback belongs to whoever started it, and ends when they are no longer signed in. */
    private fun watchViewer(restored: Boolean) {
        lifecycleScope.launch {
            app.local.isReady.first { it }
            val startedAs = app.local.session.value
            // A restored process has nobody unlocked: go back to the picker.
            if (restored && startedAs == null) finish()
            app.local.session.collect { if (it !== startedAs) finish() }
        }
        lifecycleScope.launch {
            combine(app.local.session, app.local.profiles) { session, profiles ->
                profiles.any { it.id == session?.profileId && it.isLocked }
            }.collect { locked ->
                if (locked) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.castController.isPlayerForeground = true
        updateKeepScreenOn()
        publishCastStatus()
    }

    override fun onStop() {
        app.castController.isPlayerForeground = false
        nextPreloader.cancel()
        saveProgressNow()
        app.castController.clearPlaybackStatus()
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        playerViewRef?.keepScreenOn = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        initialLoadJob?.cancel()
        setIntent(intent)
        val req = parseIntent(intent) ?: return
        saveProgressNow()
        castSessionId = intent.getStringExtra(EXTRA_CAST_SESSION).orEmpty()
        historyOff = false
        app.castController.privatePlayback.value = false
        streamRequestGuard.invalidate()
        loadJob?.cancel()
        resolveAndStartInitialPlayback(
            isRestoringInstance = false,
            intentReq = req,
            savedSnapshot = null,
        )
    }

    override fun onPause() {
        super.onPause()
        saveProgressNow()
        if (exoPlayer?.isPlaying == true) {
            exoPlayer?.pause()
            isPlaying = false
            osdVisible = true
        }
        updateKeepScreenOn()
    }

    private fun readSystemCaptionScale(): Float = runCatching {
        val cm = getSystemService(Context.CAPTIONING_SERVICE) as? CaptioningManager
        if (cm?.isEnabled == true) cm.fontScale.coerceIn(0.75f, 2.0f) else 1.0f
    }.getOrDefault(1.0f)

    private fun showPlayerBanner(message: String) {
        statusBannerText = message
        bannerJob?.cancel()
        bannerJob = lifecycleScope.launch {
            delay(2_600L)
            statusBannerText = null
        }
    }

    private fun toggleSubtitlesShortcut() {
        if (externalSubTracks.isEmpty()) {
            showPlayerBanner("No subtitles available")
            return
        }
        if (activeSubTrackId != null) {
            selectSubtitleTrack(null, persist = true)
            showPlayerBanner("Subtitles: Off")
        } else {
            val prefs = app.prefs.currentTrackPrefs()
            val preferred = prefs.preferredSubtitle
            val match = externalSubTracks.firstOrNull { t ->
                preferred != null && TrackLogic.matchesLanguage(t.lang, t.label, preferred)
            } ?: externalSubTracks.firstOrNull { it.isDefault } ?: externalSubTracks.first()
            selectSubtitleTrack(match, persist = true)
            showPlayerBanner("Subtitles: ${match.label}")
        }
    }

    private fun handlePreviousShortcut() {
        val player = exoPlayer ?: return
        val req = currentRequest
        if (positionMs > 5_000L || req == null || !req.isSeries) {
            awaitingInitialSeek = false
            pendingSeekMs = 0L
            player.seekTo(0L)
            positionMs = 0L
            recordKnownPosition(0L)
            showPlayerBanner("Restarted from beginning")
            return
        }
        val prev = previousEpisodeInList(nextQueue, req.contentId, req.episodeNum)
        if (prev != null) {
            playEpisodeFromQueue(prev)
        } else {
            awaitingInitialSeek = false
            pendingSeekMs = 0L
            player.seekTo(0L)
            positionMs = 0L
            recordKnownPosition(0L)
        }
    }

    override fun onDestroy() {
        commitPendingSeek()
        saveProgressNow()
        app.castController.clearPlaybackStatus()
        initialLoadJob?.cancel()
        streamRequestGuard.invalidate()
        loadJob?.cancel()
        subtitleLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        upNextJob?.cancel()
        seekCommitJob?.cancel()
        bannerJob?.cancel()
        playerViewRef = null
        nextPreloader.cancel()
        exoPlayer?.let(PlaybackPressure::release)
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (showOtpDialog) {
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_UP) {
            if (consumedDownKeys.remove(event.keyCode)) {
                if (
                    event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                    event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                    event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ||
                    event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
                ) {
                    commitPendingSeek()
                }
                return true
            }
            return super.dispatchKeyEvent(event)
        }
        if (event.action == KeyEvent.ACTION_DOWN) {
            var consumed = false
            val bareVideo = !osdVisible && !showTracksDrawer && !showEpisodesDrawer && upNextCountdown < 0 && errorMessage == null
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    playFromCurrentOrRestart()
                    showOsdTemporarily()
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    exoPlayer?.pause()
                    isPlaying = false
                    updateKeepScreenOn()
                    showOsdTemporarily()
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    saveProgressNow()
                    finish()
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(acceleratedSeekDeltaMs(-1, event.repeatCount), showFullOsd = osdVisible, commitImmediately = false)
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(acceleratedSeekDeltaMs(1, event.repeatCount), showFullOsd = osdVisible, commitImmediately = false)
                    consumed = true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (nextEpisode != null) {
                        playNextEpisode()
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    handlePreviousShortcut()
                    consumed = true
                }
                KeyEvent.KEYCODE_CAPTIONS -> {
                    toggleSubtitlesShortcut()
                    consumed = true
                }
                KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_GUIDE -> {
                    if (!showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
                        if (osdVisible) osdVisible = false else showOsdTemporarily()
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_MENU -> {
                    if (!showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
                        if (osdVisible) {
                            showEpisodesDrawer = false
                            showTracksDrawer = true
                            osdVisible = false
                        } else {
                            showOsdTemporarily()
                        }
                        consumed = true
                    }
                }
                // Direct cinema controls when OSD & drawers are hidden
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (bareVideo) {
                        if (activeSkipSegment != null) {
                            skipActiveSegment()
                        } else {
                            togglePlayPause()
                        }
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_SPACE -> {
                    if (bareVideo) {
                        togglePlayPause()
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_BACK -> {
                    if (bareVideo && activeSkipSegment != null) {
                        dismissActiveSkipSegment()
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (bareVideo) {
                        seekBy(acceleratedSeekDeltaMs(-1, event.repeatCount), showFullOsd = false, commitImmediately = false)
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (bareVideo) {
                        seekBy(acceleratedSeekDeltaMs(1, event.repeatCount), showFullOsd = false, commitImmediately = false)
                        consumed = true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (bareVideo) {
                        showOsdTemporarily()
                        consumed = true
                    }
                }
            }
            if (consumed) {
                consumedDownKeys.add(event.keyCode)
                return true
            }
            if (osdVisible && !showTracksDrawer && !showEpisodesDrawer) {
                showOsdTemporarily()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /**
     * Runs the status ticker, cast control/play collectors, notifications, and OTP auto-recovery
     * strictly while the player Activity is foreground (`STARTED`) so backgrounded players never
     * leak ticker ticks or resume hidden audio on remote commands.
     */
    private fun startForegroundLoops() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    app.castController.incomingControl.collect { cmd ->
                        handleCastControl(cmd)
                    }
                }
                launch {
                    app.castController.incomingPlay.collect { cmd ->
                        saveProgressNow()
                        val sameSender = cmd.sessionId.isNotBlank() && cmd.sessionId == castSessionId
                        val oneOpenProfile = app.local.profiles.value.singleOrNull()?.isLocked == false
                        if (!sameSender) historyOff = !oneOpenProfile
                        castSessionId = cmd.sessionId
                        app.castController.privatePlayback.value = historyOff
                        showPlayerBanner(
                            if (historyOff) {
                                "Playing from Remote without saving history"
                            } else {
                                "Playing from Remote: ${cmd.title}"
                            },
                        )
                        startPlayback(cmd.toPlayRequest())
                    }
                }
                launch {
                    app.castController.notifications.collect { msg ->
                        showPlayerBanner(msg)
                    }
                }
                launch {
                    app.prefs.userToken.collect { latestToken ->
                        if (isOtpError && shouldAutoDismissOtpDialog(true, latestToken, tokenAtOtpError)) {
                            showOtpDialog = false
                            isOtpError = false
                            errorMessage = null
                            currentRequest?.let { req ->
                                startPlayback(req.copy(startPositionMs = bestKnownPositionMs()))
                            }
                        }
                    }
                }
                launch {
                    // Separate from the 250 ms ticker below, which would show lines noticeably late.
                    while (isActive) {
                        refreshSubtitleLines()
                        delay(if (activeSubCues.isEmpty()) 250L else 80L)
                    }
                }
                launch {
                    var ticks = 0
                    while (isActive) {
                        val player = exoPlayer
                        if (player != null) {
                            val state = player.playbackState
                            val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
                            if (dur > 0L) durationMs = dur

                            if (state != Player.STATE_IDLE) {
                                val rawPos = player.currentPosition.coerceAtLeast(0L)
                                if (ticks % 4 == 0) updateNextPreload(player)
                                if (awaitingInitialSeek && pendingSeekMs > 5_000L) {
                                    val shortVideo = dur in 1L..5_000L
                                    val seekSettled = rawPos >= 2_000L || shortVideo
                                    if (state == Player.STATE_READY && !seekSettled) {
                                        initialSeekWaitTicks++
                                    }
                                    if (seekSettled || (state == Player.STATE_READY && initialSeekRetried && initialSeekWaitTicks >= 12)) {
                                        awaitingInitialSeek = false
                                        if (state == Player.STATE_READY && !hasPreparedCurrentStream) {
                                            hasPreparedCurrentStream = true
                                            positionMs = rawPos
                                            recordKnownPosition(rawPos)
                                            saveProgressNow()
                                        }
                                    }
                                } else if (hasPreparedCurrentStream) {
                                    stepDownAfterStall(player)
                                    val buf = player.bufferedPosition.coerceAtLeast(0L)
                                    if (pendingSeekTargetMs == null) {
                                        positionMs = rawPos
                                        recordKnownPosition(rawPos)
                                    }
                                    bufferedMs = buf
                                    // Guard against NetMirror's understated #EXTINF duration causing a 60s Media3 stall at stream end.
                                    if (player.isPlaying && dur > 0L && rawPos >= dur) {
                                        player.playWhenReady = false
                                        handlePlaybackEnded()
                                    }
                                    if (segmentSkipper.hasRanges() && dur > 0L && pendingSeekTargetMs == null) {
                                        val prompt = segmentSkipper.activePrompt(rawPos, dur)
                                        activeSkipSegment = prompt
                                        if (prompt != null && player.isPlaying && segmentSkipper.shouldAutoSkip(prompt)) {
                                            skipActiveSegment()
                                        }
                                    } else if (activeSkipSegment != null) {
                                        activeSkipSegment = null
                                    }
                                }
                            }
                            if (ticks % 4 == 0) {
                                publishCastStatus()
                            }
                            if (ticks > 0 && ticks % 40 == 0 && player.isPlaying && hasPreparedCurrentStream && !awaitingInitialSeek) {
                                saveProgressNow()
                            }
                        }
                        ticks++
                        delay(250L)
                    }
                }
            }
        }
    }

    private fun handleCastControl(cmd: com.personal.mirror.cast.CastControlCommand) {
        when (cmd.action) {
            CastControlAction.PLAY -> {
                playFromCurrentOrRestart()
                showOsdTemporarily()
                publishCastStatus()
            }
            CastControlAction.PAUSE -> {
                exoPlayer?.pause()
                isPlaying = false
                updateKeepScreenOn()
                showOsdTemporarily()
                publishCastStatus()
            }
            CastControlAction.TOGGLE_PLAY_PAUSE -> {
                togglePlayPause()
                publishCastStatus()
            }
            CastControlAction.SEEK -> {
                val player = exoPlayer
                val dur = player?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
                val clamped = cmd.positionMs.coerceAtLeast(0L).let { pos ->
                    if (dur > 0L) pos.coerceAtMost(dur) else pos
                }
                awaitingInitialSeek = false
                pendingSeekMs = clamped
                segmentSkipper.manualSeek(clamped)
                player?.seekTo(clamped)
                positionMs = clamped
                recordKnownPosition(clamped)
                showOsdTemporarily()
                publishCastStatus()
            }
            CastControlAction.SEEK_DELTA -> {
                seekBy(cmd.deltaMs, showFullOsd = false)
                publishCastStatus()
            }
            CastControlAction.NEXT -> {
                if (nextEpisode != null) playNextEpisode()
            }
            CastControlAction.STOP -> {
                saveProgressNow()
                finish()
            }
            CastControlAction.SET_AUDIO -> {
                val target = audioTracks.firstOrNull { "${it.groupIndex}:${it.trackIndex}" == cmd.value }
                    ?: audioTracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, cmd.value) }
                if (target != null) {
                    selectAudioTrack(target, persist = true)
                    publishCastStatus()
                }
            }
            CastControlAction.SET_SUBTITLE -> {
                if (cmd.value.isBlank() || cmd.value.equals("off", ignoreCase = true)) {
                    selectSubtitleTrack(null, persist = true)
                } else {
                    val target = externalSubTracks.firstOrNull { it.id == cmd.value }
                        ?: externalSubTracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, cmd.value) }
                    if (target != null) {
                        selectSubtitleTrack(target, persist = true)
                    }
                }
                publishCastStatus()
            }
            CastControlAction.SET_QUALITY -> {
                val height = cmd.value.toIntOrNull()
                if (height != null && height in listOf(0, 480, 720, 1080)) {
                    applyMaxHeight(height, persist = true)
                    publishCastStatus()
                }
            }
        }
    }

    private fun startPlayback(req: PlayRequest, isRecovery: Boolean = false) {
        streamRequestGuard.invalidate()
        loadJob?.cancel()
        subtitleLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        cancelUpNext()

        currentRequest = req
        isLoading = true
        errorMessage = null
        isOtpError = false
        showOtpDialog = false
        showEpisodesDrawer = false
        hasAppliedInitialAudioPref = false
        hasAppliedInitialVideoPref = false
        hasPreparedCurrentStream = false
        pendingSeekMs = req.startPositionMs.coerceAtLeast(0L)
        awaitingInitialSeek = pendingSeekMs > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        endedReported = false
        currentStream = null
        currentStreamReferer = ""
        currentStreamHeaders = emptyMap()
        currentStreamUserAgent = ""
        currentProviderLabel = ""
        activeSkipSegment = null
        skipEnrichedForContentId = ""
        segmentSkipper.reset()
        sessionAudioLangOverride = req.audioLangOverride
        sessionSubtitleLangOverride = req.subtitleLangOverride
        if (!isRecovery) {
            recoveryAttempts = 0
            animeFailedProviders.clear()
            if (req.ott == Ott.ANIME) {
                animeAudioSwitchTracker.onContentStarted(req.contentId)
            }
        }
        audioTracks = emptyList()
        videoQualityOptions = emptyList()
        autoVideoQuality = app.prefs.currentTrackPrefs().maxHeight <= 0
        liveVideoHeight = 0
        externalSubTracks = emptyList()
        subtitlesLoading = false
        activeSubTrackId = null
        activeSubCues = emptyList()
        activeSubLines = emptyList()
        subtitleOffsetMs = app.prefs.subtitleOffsetMs(req.ott, req.titleId)
        nextEpisode = null
        nextQueue = req.queue
        positionMs = pendingSeekMs
        bufferedMs = pendingSeekMs
        resetKnownPosition(req.contentId, pendingSeekMs)
        durationMs = 0L
        showOsdTemporarily()
        updateKeepScreenOn()

        val player = exoPlayer ?: return
        player.stop()
        player.clearMediaItems()
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setMinVideoSize(0, 0)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        player.playbackParameters = PlaybackParameters(playbackSpeed)

        val savedMaxH = app.prefs.currentTrackPrefs().maxHeight
        if (savedMaxH in 1..9998) {
            applyMaxHeight(savedMaxH, persist = false)
        }
        publishCastStatus()

        val prepared = if (isRecovery) {
            nextPreloader.cancel()
            null
        } else {
            nextPreloader.take(preloadKey(req.ott, req.contentId))
        }
        val requestToken = streamRequestGuard.begin(req.contentId, isAnimeRecovery = false)
        loadJob = lifecycleScope.launch {
            if (req.isSeries) {
                launch { resolveNextEpisodeFor(req) }
            }

            streamRequestGuard.execute(
                token = requestToken,
                currentContentId = { currentRequest?.contentId },
                block = { prepared ?: app.api.resolve(req.ott, req.contentId) },
                onSuccess = { stream ->
                    applyResolvedStream(req, stream)
                },
                onFailure = { err ->
                    if (req.ott == Ott.ANIME) {
                        animeAudioSwitchTracker.onPlaybackFailed(req.contentId)
                    }
                    isLoading = false
                    if (err is NetMirrorException.NoToken && req.ott.requiresToken) {
                        isOtpError = true
                        tokenAtOtpError = app.prefs.currentToken()
                        errorMessage = "Verification needed. Verify playback below or from a paired phone."
                    } else {
                        isOtpError = false
                        errorMessage = friendlyTvError(err, "This source isn't responding. Try again.")
                    }
                    updateKeepScreenOn()
                    publishCastStatus()
                },
            )
        }
    }

    private fun preloadKey(ott: Ott, contentId: String) = "${owner.profileId}|$ott|$contentId"

    /** Only resolves ahead: TV keeps no media cache, so no episode data is fetched or written. */
    private fun updateNextPreload(player: ExoPlayer) {
        val ott = currentRequest?.ott ?: return
        if (ott != Ott.ANIME) return nextPreloader.cancel()
        val nextId = nextEpisode?.contentId?.takeIf { app.prefs.currentTrackPrefs().autoNext }
        val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: 0L
        nextPreloader.update(
            key = nextId?.let { preloadKey(ott, it) },
            healthy = player.playWhenReady && player.playbackState == Player.STATE_READY &&
                NextEpisodePreloader.isHealthyNearEnd(player.currentPosition, dur, player.bufferedPosition),
            resolve = { app.api.resolve(ott, requireNotNull(nextId)) },
        )
    }

    private val stallTracker = StallTracker()

    /** False once a quality is picked; then the app no longer changes it. */
    private var autoFileQuality = true

    private fun applyResolvedStream(req: PlayRequest, resolved: StreamInfo) {
        val preferred = app.prefs.currentTrackPrefs().fixedHeight
        autoFileQuality = preferred == null
        val measured = StreamingConfig.measuredBitrate(app.bandwidthMeter)
        openStream(req, FixedQuality.start(resolved, preferred, measured))
    }

    /** Continues the same episode from another quality file of the same source. */
    private fun switchQualityFile(next: StreamInfo) {
        val req = currentRequest ?: return
        val player = exoPlayer ?: return
        if (next.url == currentStream?.url) return
        val keepPlaying = player.playWhenReady
        pendingSeekMs = bestKnownPositionMs()
        awaitingInitialSeek = pendingSeekMs > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        hasPreparedCurrentStream = false
        openStream(req, next)
        player.playWhenReady = keepPlaying
        showFileQualities()
    }

    private fun showFileQualities() {
        val stream = currentStream?.takeIf(FixedQuality::hasChoices) ?: return
        videoQualityOptions = FixedQuality.options(stream, autoFileQuality)
        autoVideoQuality = autoFileQuality
        if (stream.height > 0) liveVideoHeight = stream.height
    }

    private fun stepDownAfterStall(player: ExoPlayer) {
        val stream = currentStream ?: return
        if (!FixedQuality.hasChoices(stream) || !player.playWhenReady) return
        val steps = stallTracker.tick(player.playbackState == Player.STATE_BUFFERING, SystemClock.elapsedRealtime())
        if (steps == 0 || !autoFileQuality) return
        val next = FixedQuality.lower(stream, steps) ?: return
        showPlayerBanner("Slow connection · ${next.height}p")
        switchQualityFile(next)
    }

    private fun openStream(req: PlayRequest, stream: StreamInfo) {
        val player = exoPlayer ?: return
        stallTracker.reset()
        val cfg = app.prefs.currentApiConfig()
        val userAgent = if (req.ott == Ott.ANIME) AnimeConfig.BROWSER_USER_AGENT else cfg.userAgent
        val referer = stream.referer.ifBlank { if (req.ott == Ott.ANIME) "" else cfg.streamReferer }
        currentStream = stream
        currentStreamReferer = referer
        currentStreamHeaders = stream.headers
        currentStreamUserAgent = userAgent
        currentProviderLabel = stream.provider
        if (stream.provider.isNotBlank() && stream.provider !in animeFailedProviders) {
            // Track already-failed providers reported by the resolver too
            stream.failedProviders.forEach { fp ->
                if (fp.isNotBlank() && fp !in animeFailedProviders) animeFailedProviders.add(fp)
            }
        }

        val prefs = app.prefs.currentTrackPrefs()
        segmentSkipper.load(
            episodeKey = req.contentId,
            ranges = stream.skipRanges,
            introMode = prefs.introSkipMode,
            outroMode = prefs.outroSkipMode,
        )
        activeSkipSegment = null
        skipEnrichedForContentId = ""

        val source = StreamingConfig.createMediaSource(
            streamUrl = stream.url,
            referer = referer,
            userAgent = userAgent,
            streamHttpClient = if (req.ott == Ott.ANIME) {
                app.api.animePlaybackClient(app.streamHttpClient, stream)
            } else app.streamHttpClient,
            mediaCache = null, // Disabled on TV to avoid eMMC wear
            retryCount = app.streamingProfile.minLoadableRetryCount,
            headers = stream.headers,
            mimeType = stream.mimeType,
        )
        if (pendingSeekMs > 0L) {
            player.setMediaSource(source, pendingSeekMs)
        } else {
            player.setMediaSource(source)
        }
        player.prepare()
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        player.playWhenReady = true
        isLoading = false
        updateKeepScreenOn()

        // Give initial video + audio buffering a clean head start before fetching external subtitle
        // tracks or HLS subtitle playlists on the separate API HTTP client.
        val capturedContentId = req.contentId
        val capturedUrl = stream.url
        val capturedMime = stream.mimeType
        val directSubs = stream.subtitles
        lifecycleScope.launch {
            delay(if (directSubs.isNotEmpty() && !StreamingConfig.isHlsStream(capturedUrl, capturedMime)) 250L else 900L)
            if (currentRequest?.contentId != capturedContentId || currentStream?.url != capturedUrl) return@launch
            subtitlesLoading = true
            val hlsTracks = if (StreamingConfig.isHlsStream(capturedUrl, capturedMime)) {
                subtitleFetcher.fetchTracksFromMaster(capturedUrl, referer, userAgent, stream.headers)
            } else {
                emptyList()
            }
            if (currentRequest?.contentId != capturedContentId || currentStream?.url != capturedUrl) return@launch
            val tracks = ExternalSubtitleTrack.mergeUnique(directSubs, hlsTracks)
            externalSubTracks = tracks
            subtitlesLoading = false
            val currentPrefs = app.prefs.currentTrackPrefs()
            val subOverride = sessionSubtitleLangOverride.trim()
            val subsOff = when {
                subOverride.equals("off", ignoreCase = true) -> true
                subOverride.isNotEmpty() -> false
                else -> currentPrefs.subtitlesOff
            }
            if (!subsOff && tracks.isNotEmpty()) {
                val preferred = subOverride.takeIf { it.isNotEmpty() } ?: currentPrefs.preferredSubtitle
                val match = tracks.firstOrNull { t ->
                    preferred != null && TrackLogic.matchesLanguage(t.lang, t.label, preferred)
                } ?: tracks.firstOrNull { it.isDefault } ?: tracks.first()
                selectSubtitleTrack(match, persist = false)
            }
            publishCastStatus()
        }
    }

    private fun maybeEnrichSkipTimes(durMs: Long) {
        val req = currentRequest ?: return
        val stream = currentStream ?: return
        if (req.ott != Ott.ANIME || durMs <= 0L) return
        if (skipEnrichedForContentId == req.contentId) return
        skipEnrichedForContentId = req.contentId
        val capturedContentId = req.contentId
        skipEnrichmentJob?.cancel()
        skipEnrichmentJob = lifecycleScope.launch {
            val enriched = runCatching {
                app.api.skipTimes(req.ott, capturedContentId, stream, durMs)
            }.getOrNull() ?: return@launch
            if (currentRequest?.contentId != capturedContentId) return@launch
            val prefs = app.prefs.currentTrackPrefs()
            segmentSkipper.update(enriched, prefs.introSkipMode, prefs.outroSkipMode)
        }
    }

    private fun skipActiveSegment() {
        val player = exoPlayer ?: return
        val kind = activeSkipSegment
        val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
        val current = player.currentPosition.coerceAtLeast(0L)
        val target = segmentSkipper.skip(current, dur) ?: return
        awaitingInitialSeek = false
        pendingSeekMs = target
        player.seekTo(target)
        positionMs = target
        recordKnownPosition(target)
        activeSkipSegment = null
        if (kind != null) {
            showPlayerBanner(if (kind == SkipSegmentKind.INTRO) "Skipped Intro" else "Skipped Outro")
        }
        publishCastStatus()
    }

    private fun dismissActiveSkipSegment() {
        val kind = activeSkipSegment ?: return
        segmentSkipper.dismiss(kind)
        activeSkipSegment = null
    }

    private fun switchAnimeAudio(targetAudio: String) {
        val req = currentRequest ?: return
        if (req.ott != Ott.ANIME) return
        val normalizedTarget = AnimeCanonicalId.normalizeAudio(targetAudio)
        val currentAudio = AnimeCanonicalId.audioOf(req.contentId)
        if (currentAudio == normalizedTarget && errorMessage == null) {
            showTracksDrawer = false
            return
        }
        val nextContentId = AnimeCanonicalId.withAudio(req.contentId, normalizedTarget)
        val nextSeasonId = if (req.seasonId.isNotBlank()) {
            AnimeCanonicalId.withAudio(req.seasonId, normalizedTarget)
        } else {
            ""
        }
        val remappedQueue = AnimeEpisodeUxLogic.remapEpisodesToAudio(nextQueue, normalizedTarget)
        showTracksDrawer = false
        val resumePos = bestKnownPositionMs()
        saveProgressNow()
        animeAudioSwitchTracker.onUserRequestedAudioSwitch(nextContentId, normalizedTarget)
        showPlayerBanner("Switching to ${AnimeEpisodeUxLogic.audioLabel(normalizedTarget)}…")
        startPlayback(
            req.copy(
                contentId = nextContentId,
                seasonId = nextSeasonId,
                startPositionMs = resumePos,
                queue = remappedQueue,
            ),
        )
    }

    private fun tryRecoverAnimeStream(req: PlayRequest): Boolean {
        val failedProvider = currentStream?.provider?.trim().orEmpty()
        if (failedProvider.isNotEmpty() && failedProvider !in animeFailedProviders) {
            animeFailedProviders.add(failedProvider)
        }
        if (streamRequestGuard.isAnimeRecoveryInFlight || animeFailedProviders.size >= 5) return false
        val requestToken = streamRequestGuard.begin(req.contentId, isAnimeRecovery = true)
        val resumeAt = bestKnownPositionMs()
        loadJob?.cancel()
        subtitleLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        isLoading = true
        isBuffering = false
        errorMessage = null
        isOtpError = false
        hasPreparedCurrentStream = false
        pendingSeekMs = resumeAt
        awaitingInitialSeek = resumeAt > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        activeSkipSegment = null
        exoPlayer?.stop()
        exoPlayer?.clearMediaItems()
        showPlayerBanner("Switching anime source…")
        updateKeepScreenOn()
        publishCastStatus()

        val excluded = animeFailedProviders.toList()
        loadJob = lifecycleScope.launch {
            streamRequestGuard.execute(
                token = requestToken,
                currentContentId = { currentRequest?.contentId },
                block = { app.api.recoverStream(Ott.ANIME, req.contentId, excluded) },
                onSuccess = { fallbackStream ->
                    applyResolvedStream(req.copy(startPositionMs = resumeAt), fallbackStream)
                },
                onFailure = { err ->
                    animeAudioSwitchTracker.onPlaybackFailed(req.contentId)
                    isLoading = false
                    isOtpError = false
                    errorMessage = friendlyTvError(err, "This source isn't responding. Try again.")
                    osdVisible = true
                    updateKeepScreenOn()
                    publishCastStatus()
                },
            )
        }
        return true
    }

    private suspend fun resolveNextEpisodeFor(req: PlayRequest) {
        val localNext = findNextEpisodeInList(req.queue, req.contentId, req.episodeNum)
        if (localNext != null) {
            nextEpisode = NextEpisodeRef(
                contentId = localNext.id,
                seasonId = req.seasonId,
                seasonNum = req.seasonNum,
                episodeNum = localNext.num,
                episodeTitle = localNext.title,
                stillUrl = localNext.still,
            )
            publishCastStatus()
            return
        }
        when (
            val res = resolveNextEpisodeFromApi(
                api = app.api,
                ott = req.ott,
                titleId = req.titleId,
                lastSeasonId = req.seasonId,
                lastSeasonNum = req.seasonNum,
                lastContentId = req.contentId,
                lastEpisodeNum = req.episodeNum,
            )
        ) {
            is NextEpisodeResolution.Next -> {
                nextEpisode = res.ref
                nextQueue = res.queue
            }
            else -> nextEpisode = null
        }
        publishCastStatus()
    }

    private fun attachPlayerListener(player: ExoPlayer) {
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    isBuffering = state == Player.STATE_BUFFERING
                    if (state == Player.STATE_READY) {
                        isLoading = false
                        recoveryAttempts = 0
                        currentRequest?.takeIf { it.ott == Ott.ANIME }?.let {
                            animeAudioSwitchTracker.onPlaybackReady(it.contentId, animePrefs)
                        }
                        val d = player.duration
                        if (d > 0L && d != C.TIME_UNSET) {
                            durationMs = d
                            maybeEnrichSkipTimes(d)
                        }
                        val currentPos = player.currentPosition.coerceAtLeast(0L)
                        if (awaitingInitialSeek && pendingSeekMs > 5_000L && currentPos < 2_000L && (durationMs <= 0L || durationMs > 5_000L)) {
                            if (!initialSeekRetried) {
                                initialSeekRetried = true
                                player.seekTo(pendingSeekMs)
                            }
                            updateKeepScreenOn()
                            publishCastStatus()
                            return
                        }
                        awaitingInitialSeek = false
                        if (!hasPreparedCurrentStream) {
                            hasPreparedCurrentStream = true
                            positionMs = currentPos
                            recordKnownPosition(currentPos)
                            saveProgressNow()
                        }
                    }
                    if (state == Player.STATE_ENDED) {
                        handlePlaybackEnded()
                    }
                    updateKeepScreenOn()
                    publishCastStatus()
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                    updateKeepScreenOn()
                    if (playing && osdVisible && !showTracksDrawer && !showEpisodesDrawer && upNextCountdown < 0 && errorMessage == null) {
                        // Restart OSD auto-hide timer once actual playback starts so OSD never stays
                        // stuck on screen after a >4.5s initial stream load/buffer.
                        showOsdTemporarily()
                    }
                    publishCastStatus()
                }

                override fun onPositionDiscontinuity(
                    oldPosition: Player.PositionInfo,
                    newPosition: Player.PositionInfo,
                    reason: Int,
                ) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) stallTracker.onSeek()
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    val eff = TrackLogic.effectiveQualityHeight(videoSize.width, videoSize.height)
                    if (eff > 0) liveVideoHeight = eff
                }

                override fun onTracksChanged(tracks: Tracks) {
                    updateTracksState(tracks)
                    publishCastStatus()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val req = currentRequest
                    if (req != null && req.ott == Ott.ANIME) {
                        if (tryRecoverAnimeStream(req)) return
                        animeAudioSwitchTracker.onPlaybackFailed(req.contentId)
                        isLoading = false
                        isBuffering = false
                        isOtpError = false
                        errorMessage = friendlyTvError(error, "This source isn't responding. Try again.")
                        osdVisible = true
                        updateKeepScreenOn()
                        publishCastStatus()
                        return
                    }
                    val isHttpExpired = isTokenExpiredError(error)
                    val now = System.currentTimeMillis()
                    if (isHttpExpired && recoveryAttempts < 2 && (now - lastRecoveredAtMs) > 6_000L) {
                        recoveryAttempts++
                        lastRecoveredAtMs = now
                        val resumeAt = bestKnownPositionMs()
                        req?.let { r ->
                            startPlayback(r.copy(startPositionMs = resumeAt), isRecovery = true)
                        }
                        return
                    }
                    isLoading = false
                    isBuffering = false
                    if (isHttpExpired) {
                        isOtpError = true
                        tokenAtOtpError = app.prefs.currentToken()
                        errorMessage = "Verification needed. Verify playback below or from a paired phone."
                    } else {
                        isOtpError = false
                        errorMessage = friendlyTvError(error, "This source isn't responding. Try again.")
                    }
                    osdVisible = true
                    updateKeepScreenOn()
                    publishCastStatus()
                }
            },
        )
    }

    private fun isTokenExpiredError(error: PlaybackException): Boolean {
        var cause: Throwable? = error.cause
        while (cause != null) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                if (cause.responseCode == 403 || cause.responseCode == 410) return true
            }
            cause = cause.cause
        }
        return false
    }

    private fun handlePlaybackEnded() {
        if (endedReported) return
        endedReported = true
        saveProgressNow()
        if (nextEpisode != null && app.prefs.currentTrackPrefs().autoNext) {
            startUpNextCountdown()
        } else {
            osdVisible = true
        }
    }

    private fun updateTracksState(tracks: Tracks) {
        val player = exoPlayer
        val options = mutableListOf<TvTrackOption>()
        val videoCandidates = mutableListOf<VideoTrackCandidate>()
        var activeOverriddenVideo: Pair<Int, Int>? = null
        val overrides = player?.trackSelectionParameters?.overrides.orEmpty()

        tracks.groups.forEachIndexed { gIdx, group ->
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> {
                    for (tIdx in 0 until group.length) {
                        if (!group.isTrackSupported(tIdx)) continue
                        val fmt = group.getTrackFormat(tIdx)
                        val lang = fmt.language.orEmpty()
                        val label = TrackLogic.cleanTrackLabel(fmt.label, lang)
                        options.add(
                            TvTrackOption(
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                label = label,
                                lang = lang,
                                selected = group.isTrackSelected(tIdx),
                            ),
                        )
                    }
                }
                C.TRACK_TYPE_VIDEO -> {
                    val groupOverride = overrides[group.mediaTrackGroup]
                    if (groupOverride != null && groupOverride.trackIndices.isNotEmpty()) {
                        activeOverriddenVideo = gIdx to groupOverride.trackIndices.first()
                    }
                    for (tIdx in 0 until group.length) {
                        val fmt = group.getTrackFormat(tIdx)
                        if (group.isTrackSelected(tIdx)) {
                            val eff = TrackLogic.effectiveQualityHeight(fmt.width, fmt.height)
                            if (eff > 0) liveVideoHeight = eff
                        }
                        videoCandidates.add(
                            VideoTrackCandidate(
                                groupIndex = gIdx,
                                trackIndex = tIdx,
                                width = fmt.width,
                                height = fmt.height,
                                bitrate = fmt.bitrate,
                                supported = group.isTrackSupported(tIdx),
                            ),
                        )
                    }
                }
            }
        }
        audioTracks = options
        val builtVideo = TrackLogic.buildVideoQualityOptions(videoCandidates, activeOverriddenVideo)
        videoQualityOptions = builtVideo
        autoVideoQuality = activeOverriddenVideo == null
        if (FixedQuality.hasChoices(currentStream)) {
            hasAppliedInitialVideoPref = true
            showFileQualities()
        }

        if (!hasAppliedInitialAudioPref && options.size > 1) {
            hasAppliedInitialAudioPref = true
            val prefAudio = sessionAudioLangOverride.trim().takeIf { it.isNotEmpty() }
                ?: app.prefs.currentTrackPrefs().preferredAudio
            if (prefAudio != null) {
                val match = options.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, prefAudio) }
                if (match != null && !match.selected) {
                    selectAudioTrack(match, persist = false)
                }
            }
        }

        if (!hasAppliedInitialVideoPref && builtVideo.isNotEmpty()) {
            hasAppliedInitialVideoPref = true
            val prefHeight = app.prefs.currentTrackPrefs().maxHeight
            if (prefHeight > 0) {
                val target = TrackLogic.pickVideoTrackForPreference(builtVideo, prefHeight)
                if (target != null) {
                    selectVideoQualityOption(target, persist = false)
                }
            }
        }
    }

    private fun selectVideoQualityOption(option: VideoQualityOption?, persist: Boolean = true) {
        val player = exoPlayer ?: return
        val files = currentStream?.takeIf(FixedQuality::hasChoices)
        if (files != null) {
            autoFileQuality = option == null
            if (persist) app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = option?.height ?: 0) }
            if (option != null) switchQualityFile(files.withVariantFor(option.height))
            showFileQualities()
            publishCastStatus()
            return
        }
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setMinVideoSize(0, 0)
        if (option == null) {
            player.trackSelectionParameters = builder.build()
            autoVideoQuality = true
            videoQualityOptions = videoQualityOptions.map { it.copy(selected = false) }
            if (persist) {
                app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = 0) }
            }
        } else {
            val group = player.currentTracks.groups.getOrNull(option.groupIndex)
            if (group != null) {
                builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
                player.trackSelectionParameters = builder.build()
                autoVideoQuality = false
                videoQualityOptions = videoQualityOptions.map {
                    it.copy(selected = it.groupIndex == option.groupIndex && it.trackIndex == option.trackIndex)
                }
                if (option.height > 0) liveVideoHeight = option.height
                if (persist && option.height > 0) {
                    app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = option.height) }
                }
            }
        }
        publishCastStatus()
    }

    private fun applyPlaybackSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        playbackSpeed = clamped
        exoPlayer?.playbackParameters = PlaybackParameters(clamped)
        app.prefs.updateTrackPrefs(owner.profileId) { it.copy(playbackSpeed = clamped) }
    }

    private fun selectAudioTrack(option: TvTrackOption, persist: Boolean = true) {
        val player = exoPlayer ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        if (persist && option.lang.isNotBlank()) {
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(audioLang = TrackLogic.normalizeLangCode(option.lang)) }
        }
    }

    private fun refreshSubtitleLines() {
        val player = exoPlayer
        activeSubLines = when {
            activeSubCues.isEmpty() -> emptyList()
            player == null || !hasPreparedCurrentStream -> activeSubLines
            else -> WebVttParser.activeCuesAt(
                activeSubCues,
                player.currentPosition.coerceAtLeast(0L),
                subtitleOffsetMs + WebVttParser.sourceOffsetMs(currentRequest?.ott),
            )
        }
    }

    private fun changeSubtitleOffset(offsetMs: Long) {
        val req = currentRequest ?: return
        subtitleOffsetMs = offsetMs.coerceIn(-WebVttParser.MAX_OFFSET_MS, WebVttParser.MAX_OFFSET_MS)
        app.prefs.setSubtitleOffsetMs(req.ott, req.titleId, subtitleOffsetMs, owner.profileId)
        refreshSubtitleLines()
    }

    private fun selectSubtitleTrack(track: ExternalSubtitleTrack?, persist: Boolean = true) {
        subtitleLoadJob?.cancel()
        if (track == null) {
            activeSubTrackId = null
            activeSubCues = emptyList()
            activeSubLines = emptyList()
            if (persist) {
                app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleLang = "off") }
            }
            return
        }
        activeSubTrackId = track.id
        if (persist && track.lang.isNotBlank()) {
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleLang = TrackLogic.normalizeLangCode(track.lang)) }
        }
        val cfg = app.prefs.currentApiConfig()
        val referer = currentStreamReferer.ifBlank { if (currentRequest?.ott == Ott.ANIME) "" else cfg.streamReferer }
        val userAgent = currentStreamUserAgent.ifBlank { cfg.userAgent }
        val headers = currentStreamHeaders
        val capturedTrackId = track.id
        val capturedContentId = currentRequest?.contentId
        subtitleLoadJob = lifecycleScope.launch {
            val cues = subtitleFetcher.fetchCues(
                track = track,
                referer = referer,
                userAgent = userAgent,
                batchSize = 2,
                batchDelayMs = 40L,
                onPartialCues = { partial ->
                    lifecycleScope.launch(Dispatchers.Main) {
                        if (activeSubTrackId == capturedTrackId && currentRequest?.contentId == capturedContentId) {
                            activeSubCues = partial
                        }
                    }
                },
                headers = headers,
            )
            if (activeSubTrackId == capturedTrackId && currentRequest?.contentId == capturedContentId) {
                activeSubCues = cues
            }
        }
    }

    private fun applyMaxHeight(height: Int, persist: Boolean = true) {
        val player = exoPlayer ?: return
        if (videoQualityOptions.isNotEmpty()) {
            if (height <= 0) {
                selectVideoQualityOption(null, persist = persist)
            } else {
                val target = TrackLogic.pickVideoTrackForPreference(videoQualityOptions, height)
                if (target != null) {
                    selectVideoQualityOption(target, persist = false)
                    if (persist) app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = height) }
                    return
                }
            }
            return
        }
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
        if (height in 1..9998) {
            builder.setMaxVideoSize(Int.MAX_VALUE, height)
        } else {
            builder.clearVideoSizeConstraints()
        }
        player.trackSelectionParameters = builder.build()
        autoVideoQuality = height <= 0
        if (persist) {
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = height) }
        }
    }

    private fun playFromCurrentOrRestart() {
        val player = exoPlayer ?: return
        if (player.playbackState == Player.STATE_ENDED) {
            awaitingInitialSeek = false
            pendingSeekMs = 0L
            player.seekTo(0L)
            positionMs = 0L
            recordKnownPosition(0L)
        }
        player.play()
        isPlaying = true
        updateKeepScreenOn()
    }

    private fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
            isPlaying = false
            updateKeepScreenOn()
        } else {
            playFromCurrentOrRestart()
        }
        showOsdTemporarily()
    }

    private fun commitPendingSeek() {
        seekCommitJob?.cancel()
        seekCommitJob = null
        val target = pendingSeekTargetMs ?: return
        pendingSeekTargetMs = null
        awaitingInitialSeek = false
        pendingSeekMs = target
        segmentSkipper.manualSeek(target)
        exoPlayer?.seekTo(target)
        positionMs = target
        recordKnownPosition(target)
        publishCastStatus()
    }

    private fun seekBy(deltaMs: Long, showFullOsd: Boolean = false, commitImmediately: Boolean = true) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
        val basePos = pendingSeekTargetMs ?: player.currentPosition
        val target = (basePos + deltaMs).coerceAtLeast(0L).let { pos ->
            if (dur > 0L) pos.coerceAtMost(dur) else pos
        }
        pendingSeekTargetMs = target
        positionMs = target
        if (commitImmediately) {
            commitPendingSeek()
        } else {
            seekCommitJob?.cancel()
            seekCommitJob = lifecycleScope.launch {
                delay(260L)
                commitPendingSeek()
            }
        }
        val secs = (deltaMs / 1000L).toInt()
        seekAccumSec = if ((seekAccumSec > 0 && secs > 0) || (seekAccumSec < 0 && secs < 0)) {
            seekAccumSec + secs
        } else {
            secs
        }
        seekBadgeText = if (seekAccumSec >= 0) "+${seekAccumSec}s" else "${seekAccumSec}s"
        if (!showFullOsd) {
            quickSeekBarVisible = true
        }
        seekBadgeJob?.cancel()
        seekBadgeJob = lifecycleScope.launch {
            delay(1_100L)
            seekBadgeText = null
            quickSeekBarVisible = false
            seekAccumSec = 0
        }
        if (showFullOsd) {
            showOsdTemporarily()
        }
    }

    private fun showOsdTemporarily() {
        osdVisible = true
        hideOsdJob?.cancel()
        hideOsdJob = lifecycleScope.launch {
            delay(4_500L)
            if (isPlaying && !showTracksDrawer && !showEpisodesDrawer && upNextCountdown < 0 && errorMessage == null) {
                osdVisible = false
            }
        }
    }

    private fun playEpisodeFromQueue(ep: EpisodeItem) {
        val req = currentRequest ?: return
        if (ep.id == req.contentId) return
        cancelUpNext()
        saveProgressNow()
        startPlayback(
            PlayRequest(
                ott = req.ott,
                titleId = req.titleId,
                title = req.title,
                isSeries = true,
                poster = req.poster,
                backdrop = req.backdrop,
                contentId = ep.id,
                seasonId = req.seasonId,
                seasonNum = req.seasonNum,
                episodeNum = ep.num,
                episodeTitle = ep.title,
                stillUrl = ep.still.ifBlank { req.backdrop },
                startPositionMs = 0L,
                queue = nextQueue,
            ),
        )
    }

    private fun startUpNextCountdown() {
        if (nextEpisode == null) return
        // Ensure side drawers never overlap with the Up Next countdown overlay
        showTracksDrawer = false
        showEpisodesDrawer = false
        osdVisible = false
        upNextJob?.cancel()
        upNextJob = lifecycleScope.launch {
            for (sec in 10 downTo 1) {
                upNextCountdown = sec
                delay(1_000L)
            }
            upNextCountdown = -1
            playNextEpisode()
        }
    }

    private fun cancelUpNext() {
        upNextJob?.cancel()
        upNextJob = null
        upNextCountdown = -1
    }

    private fun playNextEpisode() {
        val req = currentRequest ?: return
        val next = nextEpisode ?: return
        cancelUpNext()
        saveProgressNow()
        startPlayback(
            PlayRequest(
                ott = req.ott,
                titleId = req.titleId,
                title = req.title,
                isSeries = true,
                poster = req.poster,
                backdrop = req.backdrop,
                contentId = next.contentId,
                seasonId = next.seasonId,
                seasonNum = next.seasonNum,
                episodeNum = next.episodeNum,
                episodeTitle = next.episodeTitle,
                stillUrl = next.stillUrl.ifBlank { req.backdrop },
                startPositionMs = 0L,
                queue = nextQueue,
            ),
        )
    }

    private fun publishCastStatus() {
        if (!app.castController.isPlayerForeground) return
        val req = currentRequest
        if (req == null) {
            app.castController.clearPlaybackStatus()
            return
        }
        val state = when {
            isOtpError -> CastPlaybackStatus.STATE_OTP_REQUIRED
            errorMessage != null -> CastPlaybackStatus.STATE_ERROR
            isLoading || isBuffering -> CastPlaybackStatus.STATE_BUFFERING
            isPlaying -> CastPlaybackStatus.STATE_PLAYING
            else -> CastPlaybackStatus.STATE_PAUSED
        }
        val epLabel = if (req.isSeries && req.episodeNum > 0) {
            buildString {
                if (req.seasonNum > 0) append("S${req.seasonNum} · ")
                append("E${req.episodeNum}")
                if (req.episodeTitle.isNotBlank()) append(" — ${req.episodeTitle}")
            }
        } else {
            ""
        }
        app.castController.updatePlaybackStatus(
            CastPlaybackStatus(
                state = state,
                ott = req.ott.code,
                titleId = req.titleId,
                contentId = req.contentId,
                title = req.title,
                episodeLabel = epLabel,
                isSeries = req.isSeries,
                seasonId = req.seasonId,
                seasonNum = req.seasonNum,
                episodeNum = req.episodeNum,
                episodeTitle = req.episodeTitle,
                positionMs = positionMs,
                durationMs = durationMs,
                hasNext = nextEpisode != null,
                poster = req.poster.ifBlank { req.backdrop },
                backdrop = req.backdrop,
                errorMessage = errorMessage.orEmpty(),
                maxHeight = app.prefs.currentTrackPrefs().maxHeight,
                audioTracks = audioTracks.map {
                    CastTrackItem(
                        id = "${it.groupIndex}:${it.trackIndex}",
                        label = it.label,
                        lang = it.lang,
                        selected = it.selected,
                    )
                },
                subtitleTracks = externalSubTracks.map {
                    CastTrackItem(
                        id = it.id,
                        label = it.label,
                        lang = it.lang,
                        selected = it.id == activeSubTrackId,
                    )
                },
                activeSubtitleId = activeSubTrackId.orEmpty(),
                sessionId = castSessionId,
            ),
        )
    }

    private fun saveProgressNow() {
        val req = currentRequest ?: return
        if (historyOff || !hasPreparedCurrentStream || awaitingInitialSeek) return
        val pos = bestKnownPositionMs()
        val dur = exoPlayer?.duration?.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
        if (pos <= 2_000L && dur <= 0L) return
        app.local.recordProgressAsync(
            ott = req.ott,
            titleId = req.titleId,
            title = req.title,
            isSeries = req.isSeries,
            poster = req.poster,
            backdrop = req.backdrop,
            contentId = req.contentId,
            seasonId = req.seasonId,
            seasonNum = req.seasonNum,
            episodeNum = req.episodeNum,
            episodeTitle = req.episodeTitle,
            stillUrl = req.stillUrl,
            positionMs = pos,
            durationMs = dur,
            nextEpisode = nextEpisode,
            owner = owner,
        )
    }

    companion object {
        private const val EXTRA_CAST_SESSION = "cast_session"
        private const val STATE_CAST_SESSION = "state_cast_session"
        private const val STATE_HISTORY_OFF = "state_history_off"
        private const val EXTRA_OTT = "ott"
        private const val EXTRA_TITLE_ID = "title_id"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_IS_SERIES = "is_series"
        private const val EXTRA_POSTER = "poster"
        private const val EXTRA_BACKDROP = "backdrop"
        private const val EXTRA_CONTENT_ID = "content_id"
        private const val EXTRA_SEASON_ID = "season_id"
        private const val EXTRA_SEASON_NUM = "season_num"
        private const val EXTRA_EPISODE_NUM = "episode_num"
        private const val EXTRA_EPISODE_TITLE = "episode_title"
        private const val EXTRA_STILL_URL = "still_url"
        private const val EXTRA_START_POS = "start_pos"
        private const val EXTRA_QUEUE_JSON = "queue_json"
        private const val EXTRA_AUDIO_OVERRIDE = "audio_override"
        private const val EXTRA_SUB_OVERRIDE = "sub_override"

        private const val STATE_OTT = "state_ott"
        private const val STATE_TITLE_ID = "state_title_id"
        private const val STATE_TITLE = "state_title"
        private const val STATE_IS_SERIES = "state_is_series"
        private const val STATE_POSTER = "state_poster"
        private const val STATE_BACKDROP = "state_backdrop"
        private const val STATE_CONTENT_ID = "state_content_id"
        private const val STATE_SEASON_ID = "state_season_id"
        private const val STATE_SEASON_NUM = "state_season_num"
        private const val STATE_EPISODE_NUM = "state_episode_num"
        private const val STATE_EPISODE_TITLE = "state_episode_title"
        private const val STATE_STILL_URL = "state_still_url"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_SAVED_AT_MS = "state_saved_at_ms"
        private const val STATE_QUEUE_JSON = "state_queue_json"
        private const val STATE_AUDIO_OVERRIDE = "state_audio_override"
        private const val STATE_SUB_OVERRIDE = "state_sub_override"

        private fun encodeQueue(items: List<EpisodeItem>): String {
            val arr = JSONArray()
            items.forEach { ep ->
                arr.put(
                    JSONObject().apply {
                        put("id", ep.id)
                        put("num", ep.num)
                        put("title", ep.title)
                        put("desc", ep.desc)
                        put("runtime", ep.runtime)
                        put("still", ep.still)
                    },
                )
            }
            return arr.toString()
        }

        private fun decodeQueue(raw: String?): List<EpisodeItem> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        add(
                            EpisodeItem(
                                id = o.optString("id"),
                                num = o.optInt("num"),
                                title = o.optString("title"),
                                desc = o.optString("desc"),
                                runtime = o.optString("runtime"),
                                still = o.optString("still"),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        fun createIntent(context: Context, req: PlayRequest, castSessionId: String = ""): Intent =
            Intent(context, TvPlayerActivity::class.java).apply {
                if (castSessionId.isNotBlank()) putExtra(EXTRA_CAST_SESSION, castSessionId)
                putExtra(EXTRA_OTT, req.ott.code)
                putExtra(EXTRA_TITLE_ID, req.titleId)
                putExtra(EXTRA_TITLE, req.title)
                putExtra(EXTRA_IS_SERIES, req.isSeries)
                putExtra(EXTRA_POSTER, req.poster)
                putExtra(EXTRA_BACKDROP, req.backdrop)
                putExtra(EXTRA_CONTENT_ID, req.contentId)
                putExtra(EXTRA_SEASON_ID, req.seasonId)
                putExtra(EXTRA_SEASON_NUM, req.seasonNum)
                putExtra(EXTRA_EPISODE_NUM, req.episodeNum)
                putExtra(EXTRA_EPISODE_TITLE, req.episodeTitle)
                putExtra(EXTRA_STILL_URL, req.stillUrl)
                putExtra(EXTRA_START_POS, req.startPositionMs)
                if (req.audioLangOverride.isNotBlank()) putExtra(EXTRA_AUDIO_OVERRIDE, req.audioLangOverride)
                if (req.subtitleLangOverride.isNotBlank()) putExtra(EXTRA_SUB_OVERRIDE, req.subtitleLangOverride)
                if (req.queue.isNotEmpty()) {
                    putExtra(EXTRA_QUEUE_JSON, encodeQueue(req.queue))
                }
            }

        private fun parseIntent(intent: Intent?): PlayRequest? {
            intent ?: return null
            val contentId = intent.getStringExtra(EXTRA_CONTENT_ID)?.trim().orEmpty()
            val titleId = intent.getStringExtra(EXTRA_TITLE_ID)?.trim().orEmpty().ifEmpty { contentId }
            if (contentId.isBlank()) return null

            val queue = decodeQueue(intent.getStringExtra(EXTRA_QUEUE_JSON))

            return PlayRequest(
                ott = Ott.fromCode(intent.getStringExtra(EXTRA_OTT)),
                titleId = titleId,
                title = intent.getStringExtra(EXTRA_TITLE).orEmpty(),
                isSeries = intent.getBooleanExtra(EXTRA_IS_SERIES, false),
                poster = intent.getStringExtra(EXTRA_POSTER).orEmpty(),
                backdrop = intent.getStringExtra(EXTRA_BACKDROP).orEmpty(),
                contentId = contentId,
                seasonId = intent.getStringExtra(EXTRA_SEASON_ID).orEmpty(),
                seasonNum = intent.getIntExtra(EXTRA_SEASON_NUM, 0),
                episodeNum = intent.getIntExtra(EXTRA_EPISODE_NUM, 0),
                episodeTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE).orEmpty(),
                stillUrl = intent.getStringExtra(EXTRA_STILL_URL).orEmpty(),
                startPositionMs = intent.getLongExtra(EXTRA_START_POS, 0L).coerceAtLeast(0L),
                queue = queue,
                audioLangOverride = intent.getStringExtra(EXTRA_AUDIO_OVERRIDE).orEmpty(),
                subtitleLangOverride = intent.getStringExtra(EXTRA_SUB_OVERRIDE).orEmpty(),
            )
        }
    }
}

@OptIn(UnstableApi::class, ExperimentalLayoutApi::class)
@Composable
private fun TvPlayerScreen(
    player: ExoPlayer,
    request: PlayRequest?,
    isLoading: Boolean,
    isBuffering: Boolean,
    isPlaying: Boolean,
    errorMessage: String?,
    isOtpError: Boolean,
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    osdVisible: Boolean,
    quickSeekBarVisible: Boolean,
    showTracksDrawer: Boolean,
    showEpisodesDrawer: Boolean,
    showOtpDialog: Boolean,
    statusBannerText: String?,
    resizeMode: Int,
    playbackSpeed: Float,
    keepScreenOn: Boolean,
    seekBadgeText: String?,
    subtitleLines: List<String>,
    subtitleFontSp: Float,
    subtitleSize: SubtitleSize,
    subtitleStyle: SubtitleStyle,
    subtitlePosition: SubtitlePosition,
    subtitleHeightOverride: Int?,
    subtitleOffsetMs: Long,
    subtitleWeight: SubtitleWeight,
    subtitleColor: SubtitleColor,
    subtitleFont: SubtitleFont,
    audioTracks: List<TvTrackOption>,
    videoQualityOptions: List<VideoQualityOption>,
    autoVideoQuality: Boolean,
    liveVideoHeight: Int,
    subTracks: List<ExternalSubtitleTrack>,
    subtitlesLoading: Boolean,
    activeSubTrackId: String?,
    maxHeight: Int,
    nextEpisode: NextEpisodeRef?,
    episodeQueue: List<EpisodeItem>,
    upNextCountdown: Int,
    activeSkipSegment: SkipSegmentKind?,
    animeAudioCode: String?,
    animeProviderLabel: String,
    onPlayerViewBound: (PlayerView) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onScrubDelta: (Long) -> Unit,
    onCommitScrub: () -> Unit,
    onHideOsd: () -> Unit,
    onSkipSegment: () -> Unit,
    onDismissSkipSegment: () -> Unit,
    onSwitchAnimeAudio: (String) -> Unit,
    onOpenTracks: () -> Unit,
    onCloseTracks: () -> Unit,
    onOpenEpisodes: () -> Unit,
    onCloseEpisodes: () -> Unit,
    onSelectEpisode: (EpisodeItem) -> Unit,
    onSelectAudio: (TvTrackOption) -> Unit,
    onSelectSubtitle: (ExternalSubtitleTrack?) -> Unit,
    onSelectSubSize: (SubtitleSize) -> Unit,
    onSelectSubStyle: (SubtitleStyle) -> Unit,
    onSelectSubFont: (SubtitleFont) -> Unit,
    onSelectSubColor: (SubtitleColor) -> Unit,
    onSelectSubWeight: (SubtitleWeight) -> Unit,
    onSelectSubPosition: (SubtitlePosition) -> Unit,
    onNudgeSubHeight: (Int) -> Unit,
    onChangeSubOffset: (Long) -> Unit,
    onResetSubAppearance: () -> Unit,
    onSelectVideoQualityOption: (VideoQualityOption?) -> Unit,
    onSelectQuality: (Int) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectResizeMode: (Int) -> Unit,
    onPlayNextNow: () -> Unit,
    onCancelUpNext: () -> Unit,
    onOpenOtp: () -> Unit,
    onRetry: () -> Unit,
    onExit: () -> Unit,
) {
    val playFocus = remember { FocusRequester() }
    val scrubberFocus = remember { FocusRequester() }
    val skipFocus = remember { FocusRequester() }
    val animationsEnabled = rememberTvAnimationsEnabled()
    var lastEpisodeQueue by remember { mutableStateOf<List<EpisodeItem>>(emptyList()) }
    if (episodeQueue.isNotEmpty()) {
        lastEpisodeQueue = episodeQueue
    }
    val tracksFocus = remember { FocusRequester() }
    val episodesFocus = remember { FocusRequester() }
    var subAppearanceActive by remember { mutableStateOf(false) }

    LaunchedEffect(showTracksDrawer) {
        if (!showTracksDrawer) subAppearanceActive = false
    }

    val showingSamplePreview = showTracksDrawer && subAppearanceActive && subtitleLines.isEmpty()
    val renderedSubtitleLines = if (showingSamplePreview) listOf("Sample subtitle preview") else subtitleLines

    // Predictive-back & Android 13+ safe Back handling (works with both KEYCODE_BACK and OnBackInvokedCallback)
    BackHandler(
        enabled = !showOtpDialog && (
            showTracksDrawer ||
                showEpisodesDrawer ||
                upNextCountdown >= 0 ||
                (osdVisible && errorMessage == null) ||
                (activeSkipSegment != null && errorMessage == null)
            ),
    ) {
        when {
            showTracksDrawer -> onCloseTracks()
            showEpisodesDrawer -> onCloseEpisodes()
            upNextCountdown >= 0 -> onCancelUpNext()
            osdVisible && errorMessage == null -> onHideOsd()
            activeSkipSegment != null && errorMessage == null -> onDismissSkipSegment()
        }
    }

    LaunchedEffect(osdVisible, showTracksDrawer, showEpisodesDrawer, errorMessage, upNextCountdown) {
        if (osdVisible && !showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
            runCatching { playFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Hardware-overlay SurfaceView video surface (zero extra GPU texture copy, strictly non-focusable)
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    isFocusable = false
                    isFocusableInTouchMode = false
                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                    subtitleView?.visibility = View.GONE
                    this.resizeMode = resizeMode
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    this.keepScreenOn = keepScreenOn
                    onPlayerViewBound(this)
                }
            },
            update = { view ->
                if (view.resizeMode != resizeMode) view.resizeMode = resizeMode
                if (view.keepScreenOn != keepScreenOn) view.keepScreenOn = keepScreenOn
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Subtitles overlay (rendered under OSD/spinners when drawer is closed; moved above scrim in drawer)
        if (!showTracksDrawer && renderedSubtitleLines.isNotEmpty()) {
            TvSubtitleOverlay(
                subtitleLines = renderedSubtitleLines,
                subtitleFontSp = subtitleFontSp,
                subtitleStyle = subtitleStyle,
                subtitlePosition = subtitlePosition,
                subtitleHeightOverride = subtitleHeightOverride,
                subtitleWeight = subtitleWeight,
                subtitleColor = subtitleColor,
                subtitleFont = subtitleFont,
                osdVisible = osdVisible,
                quickSeekBarVisible = quickSeekBarVisible,
                statusBannerVisible = statusBannerText != null,
                drawerOpen = false,
                showingSample = false,
            )
        }

        // Loading / Buffering spinner
        if ((isLoading || isBuffering) && errorMessage == null) {
            CircularProgressIndicator(
                color = TvColors.Accent,
                strokeWidth = 3.5.dp,
                modifier = Modifier
                    .align(Alignment.Center)
                    .size(48.dp),
            )
        }

        // Seek feedback badge
        if (seekBadgeText != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.Center)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color(0xCC0B0B0D))
                    .border(1.dp, TvColors.Accent, RoundedCornerShape(12.dp))
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            ) {
                Text(
                    text = seekBadgeText,
                    style = MaterialTheme.typography.headlineMedium,
                    color = TvColors.TextPrimary,
                )
            }
        }

        // Non-focusable slim seek progress strip when quick-seeking with OSD hidden
        if (quickSeekBarVisible && !osdVisible && !showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
            val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
            val bufFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(fraction, 1f) else 0f
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(Brush.verticalGradient(colors = listOf(Color.Transparent, Color(0xCC0B0B0D))))
                    .padding(horizontal = 36.dp, vertical = 22.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(RoundedCornerShape(3.dp))
                        .background(Color(0x38FFFFFF)),
                ) {
                    if (bufFraction > 0f) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    transformOrigin = TransformOrigin(0f, 0.5f)
                                    scaleX = bufFraction
                                }
                                .background(Color(0x55FFFFFF)),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                scaleX = fraction
                            }
                            .background(TvColors.Accent),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(TrackLogic.formatTimeMs(positionMs), style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle))
                    Text(TrackLogic.formatTimeMs(durationMs), style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle))
                }
            }
        }

        // Error Overlay
        if (errorMessage != null) {
            val primaryErrorFocus = remember { FocusRequester() }
            val altAnimeAudio = if (!isOtpError && request?.ott == Ott.ANIME && animeAudioCode != null) {
                AnimeEpisodeUxLogic.alternateAudio(animeAudioCode)
            } else {
                null
            }
            LaunchedEffect(errorMessage, isOtpError, showOtpDialog, animeAudioCode) {
                if (!showOtpDialog) {
                    runCatching { primaryErrorFocus.requestFocus() }
                }
            }
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(580.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xEE141419))
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = if (isOtpError) "Verification needed" else "This source isn't responding",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                if (!isOtpError && request?.ott == Ott.ANIME && animeAudioCode != null) {
                    Text(
                        text = "Edition · ${AnimeEpisodeUxLogic.audioLabel(animeAudioCode)}",
                        style = MaterialTheme.typography.labelMedium,
                        color = TvColors.Accent,
                    )
                }
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (isOtpError) {
                        TvActionButton(
                            label = "Verify playback",
                            icon = Icons.Rounded.Key,
                            primary = true,
                            onClick = onOpenOtp,
                            modifier = Modifier.focusRequester(primaryErrorFocus),
                        )
                        TvActionButton(label = "Try again", onClick = onRetry)
                    } else if (altAnimeAudio != null) {
                        TvActionButton(
                            label = AnimeEpisodeUxLogic.switchToAudioActionLabel(altAnimeAudio),
                            primary = true,
                            onClick = { onSwitchAnimeAudio(altAnimeAudio) },
                            modifier = Modifier.focusRequester(primaryErrorFocus),
                        )
                        TvActionButton(label = "Try again", onClick = onRetry)
                    } else {
                        TvActionButton(
                            label = "Try again",
                            primary = true,
                            onClick = onRetry,
                            modifier = Modifier.focusRequester(primaryErrorFocus),
                        )
                    }
                    TvActionButton(label = "Back", onClick = onExit)
                }
            }
        }

        // Skip Intro / Skip Outro floating 10-foot cinema pill
        if (activeSkipSegment != null && !showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
            val skipBottomPad = when {
                osdVisible -> 148.dp
                quickSeekBarVisible -> 84.dp
                else -> 40.dp
            }
            if (osdVisible) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = TvDimens.OverscanHorizontal, bottom = skipBottomPad),
                ) {
                    TvActionButton(
                        label = activeSkipSegment.label,
                        icon = Icons.Rounded.SkipNext,
                        primary = true,
                        onClick = onSkipSegment,
                        modifier = Modifier
                            .focusRequester(skipFocus)
                            .focusProperties {
                                up = scrubberFocus
                                down = tracksFocus
                            },
                    )
                }
            } else {
                Row(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = TvDimens.OverscanHorizontal, bottom = skipBottomPad)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xE8141419))
                        .border(1.5.dp, TvColors.FocusRing, RoundedCornerShape(12.dp))
                        .padding(horizontal = 18.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = null,
                        tint = TvColors.Accent,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = activeSkipSegment.label,
                        style = MaterialTheme.typography.labelLarge,
                        color = TvColors.TextPrimary,
                    )
                    Text(
                        text = "OK",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                        color = TvColors.ActionPrimaryFg,
                        modifier = Modifier
                            .clip(RoundedCornerShape(5.dp))
                            .background(TvColors.ActionPrimaryBg)
                            .padding(horizontal = 7.dp, vertical = 2.dp),
                    )
                }
            }
        }

        // Up Next 10s Countdown Card
        if (upNextCountdown >= 0 && nextEpisode != null) {
            val nextFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { nextFocus.requestFocus() } }
            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(TvDimens.OverscanHorizontal)
                    .width(380.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xEE141419))
                    .border(1.5.dp, TvColors.Accent, RoundedCornerShape(14.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Up next in ${upNextCountdown}s",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvColors.Accent,
                )
                Text(
                    text = "S${nextEpisode.seasonNum} · E${nextEpisode.episodeNum} — ${nextEpisode.episodeTitle.ifBlank { "Next Episode" }}",
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = "Play Now",
                        icon = Icons.Rounded.PlayArrow,
                        primary = true,
                        onClick = onPlayNextNow,
                        modifier = Modifier.focusRequester(nextFocus),
                    )
                    TvActionButton(label = "Cancel", onClick = onCancelUpNext)
                }
            }
        }

        // Cinema OSD Overlay
        if (osdVisible && !showTracksDrawer && !showEpisodesDrawer && errorMessage == null && upNextCountdown < 0) {
            // Top title gradient + live stream status badges
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(colors = listOf(Color(0xDD0B0B0D), Color.Transparent)),
                    )
                    .padding(horizontal = 36.dp, vertical = 26.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = request?.title.orEmpty(),
                        style = MaterialTheme.typography.headlineMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (request?.isSeries == true && request.episodeNum > 0) {
                        Text(
                            text = "S${request.seasonNum} · E${request.episodeNum}" +
                                if (request.episodeTitle.isNotBlank()) " — ${request.episodeTitle}" else "",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TvColors.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (animeAudioCode != null) {
                        PlayerMetaBadge(
                            label = if (animeAudioCode == "dub") "DUB" else "SUB",
                            accent = true,
                        )
                    }
                    if (animeProviderLabel.isNotBlank()) {
                        PlayerMetaBadge(label = animeProviderLabel)
                    }
                    if (liveVideoHeight > 0) {
                        PlayerMetaBadge(
                            label = if (autoVideoQuality) "Auto · ${TrackLogic.formatQualityLabel(liveVideoHeight)}"
                            else TrackLogic.formatQualityLabel(liveVideoHeight),
                        )
                    }
                    audioTracks.firstOrNull { it.selected }?.let { activeAudio ->
                        PlayerMetaBadge(label = activeAudio.label)
                    }
                    if (activeSubTrackId != null) {
                        val subLbl = subTracks.firstOrNull { it.id == activeSubTrackId }?.label ?: "CC"
                        PlayerMetaBadge(label = "CC · $subLbl")
                    }
                    if (abs(playbackSpeed - 1.0f) >= 0.01f) {
                        PlayerMetaBadge(label = "${playbackSpeed}×", accent = true)
                    }
                }
            }

            // Bottom focusable scrubber + D-pad control row
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(colors = listOf(Color.Transparent, Color(0xEE0B0B0D))),
                    )
                    .padding(horizontal = TvDimens.OverscanHorizontal, vertical = TvDimens.OverscanVertical),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                val bufFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(fraction, 1f) else 0f
                val scrubberInteraction = remember { MutableInteractionSource() }
                val scrubberFocused by scrubberInteraction.collectIsFocusedAsState()

                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    BoxWithConstraints(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(22.dp)
                            .focusRequester(scrubberFocus)
                            .focusProperties { down = playFocus }
                            .semantics {
                                contentDescription = "Timeline scrubber"
                                stateDescription = "${TrackLogic.formatTimeMs(positionMs)} of ${TrackLogic.formatTimeMs(durationMs)}"
                            }
                            .onPreviewKeyEvent { keyEvent ->
                                val code = keyEvent.nativeKeyEvent.keyCode
                                if (keyEvent.type == KeyEventType.KeyUp) {
                                    if (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                                        onCommitScrub()
                                        return@onPreviewKeyEvent true
                                    }
                                    return@onPreviewKeyEvent false
                                }
                                if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                                when (code) {
                                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                                        onScrubDelta(acceleratedSeekDeltaMs(-1, keyEvent.nativeKeyEvent.repeatCount))
                                        true
                                    }
                                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                        onScrubDelta(acceleratedSeekDeltaMs(1, keyEvent.nativeKeyEvent.repeatCount))
                                        true
                                    }
                                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                        onTogglePlayPause()
                                        true
                                    }
                                    else -> false
                                }
                            }
                            .focusable(interactionSource = scrubberInteraction),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        val barHeight = if (scrubberFocused) 8.dp else 5.dp
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(barHeight)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color(0x38FFFFFF))
                                .then(
                                    if (scrubberFocused) {
                                        Modifier.border(1.5.dp, TvColors.FocusRing, RoundedCornerShape(4.dp))
                                    } else {
                                        Modifier
                                    },
                                ),
                        ) {
                            if (bufFraction > 0f) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .graphicsLayer {
                                            transformOrigin = TransformOrigin(0f, 0.5f)
                                            scaleX = bufFraction
                                        }
                                        .background(Color(0x55FFFFFF)),
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .graphicsLayer {
                                        transformOrigin = TransformOrigin(0f, 0.5f)
                                        scaleX = fraction
                                    }
                                    .background(if (scrubberFocused) TvColors.FocusRing else TvColors.Accent),
                            )
                        }
                        if (scrubberFocused) {
                            val thumbSize = 18.dp
                            val thumbOffset = ((maxWidth - thumbSize) * fraction).coerceAtLeast(0.dp)
                            Box(
                                modifier = Modifier
                                    .offset(x = thumbOffset)
                                    .size(thumbSize)
                                    .clip(CircleShape)
                                    .background(TvColors.FocusRing)
                                    .border(2.dp, TvColors.Canvas, CircleShape),
                            )
                        }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(TrackLogic.formatTimeMs(positionMs), style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle))
                        Text(
                            text = if (scrubberFocused) {
                                "◀/▶ Scrub Timeline · Hold Fast-Seek · ▼ Controls"
                            } else {
                                "▲ Scrub Timeline · Menu Options · Back Hide"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = if (scrubberFocused) TvColors.TextPrimary else TvColors.TextTertiary,
                        )
                        Text(TrackLogic.formatTimeMs(durationMs), style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle))
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val upToScrubber = Modifier.focusProperties { up = scrubberFocus }
                    // T1: Route Up from right-hand buttons to Skip Intro/Outro while it is visible.
                    val upFromRight = Modifier.focusProperties {
                        up = if (activeSkipSegment != null) skipFocus else scrubberFocus
                    }
                    TvActionButton(
                        label = "-10s",
                        icon = Icons.Rounded.Replay10,
                        onClick = { onSeekDelta(-10_000L) },
                        modifier = upToScrubber,
                    )
                    TvActionButton(
                        label = if (isPlaying) "Pause" else "Play",
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        primary = true,
                        onClick = onTogglePlayPause,
                        modifier = Modifier
                            .focusRequester(playFocus)
                            .then(upToScrubber),
                    )
                    TvActionButton(
                        label = "+10s",
                        icon = Icons.Rounded.Forward10,
                        onClick = { onSeekDelta(10_000L) },
                        modifier = upToScrubber,
                    )
                    if (nextEpisode != null) {
                        TvActionButton(
                            label = "Next Ep",
                            icon = Icons.Rounded.SkipNext,
                            onClick = onPlayNextNow,
                            modifier = upToScrubber,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    if (request?.isSeries == true && episodeQueue.size > 1) {
                        TvActionButton(
                            label = "Episodes (${episodeQueue.size})",
                            icon = Icons.AutoMirrored.Rounded.List,
                            onClick = onOpenEpisodes,
                            modifier = Modifier
                                .focusRequester(episodesFocus)
                                .then(upFromRight),
                        )
                    }
                    TvActionButton(
                        label = "Audio / Subs / Quality",
                        icon = Icons.Rounded.Subtitles,
                        onClick = onOpenTracks,
                        modifier = Modifier
                            .focusRequester(tracksFocus)
                            .then(upFromRight),
                    )
                }
            }
        }

        // D-pad Audio / Subtitles / Quality / Speed Side Drawer
        AnimatedVisibility(
            visible = showTracksDrawer,
            enter = if (animationsEnabled) fadeIn(tween(TvMotion.DRAWER_ENTER_MS)) else EnterTransition.None,
            exit = if (animationsEnabled) fadeOut(tween(TvMotion.DRAWER_EXIT_MS)) else ExitTransition.None,
        ) {
            val drawerFirstOptionFocus = remember { FocusRequester() }
            val clearSubPreviewMod = remember {
                Modifier.onFocusChanged { if (it.hasFocus) subAppearanceActive = false }
            }
            val showSubPreviewMod = remember {
                Modifier.onFocusChanged { if (it.hasFocus) subAppearanceActive = true }
            }
            LaunchedEffect(showTracksDrawer) {
                if (showTracksDrawer) runCatching { drawerFirstOptionFocus.requestFocus() }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (!showTracksDrawer) Modifier.focusProperties { canFocus = false } else Modifier)
                    .background(
                        Brush.horizontalGradient(
                            colors = listOf(Color(0x24000000), Color(0x88000000)),
                        ),
                    ),
            ) {
                // Keep live (or sample) subtitle preview unobscured in the left stage above the scrim.
                if (renderedSubtitleLines.isNotEmpty()) {
                    TvSubtitleOverlay(
                        subtitleLines = renderedSubtitleLines,
                        subtitleFontSp = subtitleFontSp,
                        subtitleStyle = subtitleStyle,
                        subtitlePosition = subtitlePosition,
                        subtitleHeightOverride = subtitleHeightOverride,
                        subtitleWeight = subtitleWeight,
                        subtitleColor = subtitleColor,
                        subtitleFont = subtitleFont,
                        osdVisible = false,
                        quickSeekBarVisible = false,
                        statusBannerVisible = statusBannerText != null,
                        drawerOpen = true,
                        showingSample = showingSamplePreview,
                    )
                }

                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .animateEnterExit(
                            enter = if (animationsEnabled) slideInHorizontally(tween(TvMotion.DRAWER_ENTER_MS)) { it } else EnterTransition.None,
                            exit = if (animationsEnabled) slideOutHorizontally(tween(TvMotion.DRAWER_EXIT_MS)) { it } else ExitTransition.None,
                        )
                        .width(440.dp)
                        .fillMaxHeight()
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.Hairline),
                    contentPadding = PaddingValues(
                        start = 24.dp,
                        end = TvDimens.OverscanHorizontal,
                        top = 24.dp,
                        bottom = 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    item(key = "hdr") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(clearSubPreviewMod),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Playback Options",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.semantics { heading() },
                            )
                            TvFilterChip(
                                label = "Done",
                                selected = false,
                                onClick = onCloseTracks,
                            )
                        }
                    }

                    if (request?.ott == Ott.ANIME && animeAudioCode != null) {
                        item(key = "anime_audio_hdr") {
                            Text(
                                text = "Anime Edition",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        item(key = "anime_audio_row") {
                            FlowRow(
                                modifier = clearSubPreviewMod,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                listOf("sub" to "Subtitled", "dub" to "English dub").forEachIndexed { idx, (code, lbl) ->
                                    TvFilterChip(
                                        label = lbl,
                                        selected = animeAudioCode == code,
                                        onClick = { onSwitchAnimeAudio(code) },
                                        modifier = if (idx == 0) Modifier.focusRequester(drawerFirstOptionFocus) else Modifier,
                                    )
                                }
                            }
                        }
                    }

                    item(key = "quality_hdr") {
                        val liveHint = if (liveVideoHeight > 0) " (${TrackLogic.formatQualityLabel(liveVideoHeight)})" else ""
                        Text(
                            text = "Video Quality$liveHint",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    item(key = "quality_row") {
                        FlowRow(
                            modifier = clearSubPreviewMod,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            if (videoQualityOptions.isNotEmpty()) {
                                TvFilterChip(
                                    label = "Auto",
                                    selected = autoVideoQuality,
                                    onClick = { onSelectVideoQualityOption(null) },
                                    modifier = if (request?.ott != Ott.ANIME || animeAudioCode == null) {
                                        Modifier.focusRequester(drawerFirstOptionFocus)
                                    } else {
                                        Modifier
                                    },
                                )
                                videoQualityOptions.forEach { opt ->
                                    val lbl = if (opt.subtitle.isNotBlank()) "${opt.label} · ${opt.subtitle}" else opt.label
                                    TvFilterChip(
                                        label = lbl,
                                        selected = opt.selected,
                                        onClick = { onSelectVideoQualityOption(opt) },
                                    )
                                }
                            } else {
                                listOf(0 to "Auto", 1080 to "1080p", 720 to "720p", 480 to "480p").forEachIndexed { idx, (h, lbl) ->
                                    TvFilterChip(
                                        label = lbl,
                                        selected = maxHeight == h,
                                        onClick = { onSelectQuality(h) },
                                        modifier = if (idx == 0 && (request?.ott != Ott.ANIME || animeAudioCode == null)) {
                                            Modifier.focusRequester(drawerFirstOptionFocus)
                                        } else {
                                            Modifier
                                        },
                                    )
                                }
                            }
                        }
                    }

                    item(key = "speed_hdr") {
                        Text(
                            text = "Playback Speed",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    item(key = "speed_row") {
                        FlowRow(
                            modifier = clearSubPreviewMod,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(0.75f to "0.75×", 1.0f to "1.0×", 1.25f to "1.25×", 1.5f to "1.5×", 2.0f to "2.0×").forEach { (spd, lbl) ->
                                TvFilterChip(
                                    label = lbl,
                                    selected = abs(playbackSpeed - spd) < 0.01f,
                                    onClick = { onSelectSpeed(spd) },
                                )
                            }
                        }
                    }

                    item(key = "aspect_hdr") {
                        Text(
                            text = "Aspect Ratio",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    item(key = "aspect_row") {
                        FlowRow(
                            modifier = clearSubPreviewMod,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit",
                                AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Zoom",
                                AspectRatioFrameLayout.RESIZE_MODE_FILL to "Fill",
                            ).forEach { (mode, lbl) ->
                                TvFilterChip(
                                    label = lbl,
                                    selected = resizeMode == mode,
                                    onClick = { onSelectResizeMode(mode) },
                                )
                            }
                        }
                    }

                    if (audioTracks.isNotEmpty()) {
                        item(key = "audio_hdr") {
                            Text(
                                text = "Audio Track",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                        items(audioTracks, key = { "a_${it.groupIndex}_${it.trackIndex}" }) { opt ->
                            TvFocusableSurface(
                                onClick = { onSelectAudio(opt) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .then(clearSubPreviewMod),
                                backgroundColor = if (opt.selected) TvColors.Surface3 else TvColors.Surface2,
                                focusedBackgroundColor = if (opt.selected) TvColors.Surface3 else TvColors.Surface2,
                                borderColor = if (opt.selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
                                focusedBorderColor = TvColors.FocusRing,
                                scaleOnFocus = 1.015f,
                                role = Role.RadioButton,
                                selected = opt.selected,
                                contentDescription = opt.label,
                            ) {
                                Text(
                                    text = if (opt.selected) "${opt.label}  ✓" else opt.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = TvColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }

                    item(key = "sub_hdr") {
                        Text(
                            text = "Subtitles",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                    item(key = "sub_off") {
                        val isOff = activeSubTrackId == null
                        TvFocusableSurface(
                            onClick = { onSelectSubtitle(null) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(clearSubPreviewMod),
                            backgroundColor = if (isOff) TvColors.Surface3 else TvColors.Surface2,
                            focusedBackgroundColor = if (isOff) TvColors.Surface3 else TvColors.Surface2,
                            borderColor = if (isOff) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.015f,
                            role = Role.RadioButton,
                            selected = isOff,
                            contentDescription = "Subtitles Off",
                        ) {
                            Text(
                                text = if (isOff) "Off  ✓" else "Off",
                                style = MaterialTheme.typography.labelLarge,
                                color = TvColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                    if (subtitlesLoading && subTracks.isEmpty()) {
                        item(key = "sub_loading") {
                            Text(
                                text = "Loading subtitles…",
                                style = MaterialTheme.typography.bodySmall,
                                color = TvColors.TextTertiary,
                            )
                        }
                    } else if (subTracks.isEmpty()) {
                        item(key = "sub_empty") {
                            Text(
                                text = "No external subtitles available for this stream.",
                                style = MaterialTheme.typography.bodySmall,
                                color = TvColors.TextTertiary,
                            )
                        }
                    }
                    items(subTracks, key = { "s_${it.id}" }) { sub ->
                        val selected = sub.id == activeSubTrackId
                        TvFocusableSurface(
                            onClick = { onSelectSubtitle(sub) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(clearSubPreviewMod),
                            backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
                            focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
                            borderColor = if (selected) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.015f,
                            role = Role.RadioButton,
                            selected = selected,
                            contentDescription = sub.label,
                        ) {
                            Text(
                                text = if (selected) "${sub.label}  ✓" else sub.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = TvColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }

                    if (activeSubTrackId != null) {
                        item(key = "sub_timing_row") {
                            Column(
                                modifier = clearSubPreviewMod,
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = "Timing · ${WebVttParser.offsetLabel(subtitleOffsetMs)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TvColors.TextSecondary,
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                                    DrawerActionChip(
                                        "Earlier 0.2 s",
                                        enabled = subtitleOffsetMs > -WebVttParser.MAX_OFFSET_MS,
                                    ) { onChangeSubOffset(subtitleOffsetMs - WebVttParser.OFFSET_STEP_MS) }
                                    DrawerActionChip(
                                        "Later 0.2 s",
                                        enabled = subtitleOffsetMs < WebVttParser.MAX_OFFSET_MS,
                                    ) { onChangeSubOffset(subtitleOffsetMs + WebVttParser.OFFSET_STEP_MS) }
                                    DrawerActionChip("Reset", enabled = subtitleOffsetMs != 0L) { onChangeSubOffset(0L) }
                                }
                            }
                        }
                    }

                    item(key = "sub_appearance_hdr") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                                .then(showSubPreviewMod),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = "Subtitle Appearance",
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.semantics { heading() },
                            )
                            TvFilterChip(
                                label = "Reset",
                                selected = false,
                                onClick = onResetSubAppearance,
                            )
                        }
                    }
                    item(key = "sub_size_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Size",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitleSize.entries.forEach { sz ->
                                    DrawerSubtitleOptionChip(
                                        label = sz.label,
                                        selected = subtitleSize == sz,
                                        onClick = { onSelectSubSize(sz) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "sub_style_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Style",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitleStyle.entries.forEach { st ->
                                    DrawerSubtitleOptionChip(
                                        label = st.label,
                                        selected = subtitleStyle == st,
                                        onClick = { onSelectSubStyle(st) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "sub_font_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Font",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitleFont.entries.forEach { font ->
                                    DrawerSubtitleOptionChip(
                                        label = font.label,
                                        selected = subtitleFont == font,
                                        onClick = { onSelectSubFont(font) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "sub_color_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Color",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitleColor.entries.forEach { color ->
                                    DrawerSubtitleColorChip(
                                        label = color.label,
                                        swatchColor = Color(color.argb),
                                        selected = subtitleColor == color,
                                        onClick = { onSelectSubColor(color) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "sub_weight_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = "Weight",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitleWeight.entries.forEach { weight ->
                                    DrawerSubtitleOptionChip(
                                        label = weight.label,
                                        selected = subtitleWeight == weight,
                                        onClick = { onSelectSubWeight(weight) },
                                    )
                                }
                            }
                        }
                    }
                    item(key = "sub_position_row") {
                        Column(
                            modifier = showSubPreviewMod,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            val heightPercent = subtitleHeightOverride ?: subtitlePosition.heightPercent
                            Text(
                                text = "Position · $heightPercent% up",
                                style = MaterialTheme.typography.labelMedium,
                                color = TvColors.TextSecondary,
                            )
                            FlowRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                                verticalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                SubtitlePosition.entries.forEach { pos ->
                                    DrawerSubtitleOptionChip(
                                        label = pos.label,
                                        selected = heightPercent == pos.heightPercent,
                                        onClick = { onSelectSubPosition(pos) },
                                    )
                                }
                                DrawerActionChip("Lower", enabled = heightPercent > 0) { onNudgeSubHeight(-5) }
                                DrawerActionChip("Higher", enabled = heightPercent < 100) { onNudgeSubHeight(5) }
                            }
                        }
                    }
                }
            }
        }

        // D-pad Series Episodes Quick-Switcher Side Drawer (auto-scrolls & focuses currently playing episode)
        val episodesDrawerVisible = showEpisodesDrawer && episodeQueue.isNotEmpty()
        AnimatedVisibility(
            visible = episodesDrawerVisible,
            enter = if (animationsEnabled) fadeIn(tween(TvMotion.DRAWER_ENTER_MS)) else EnterTransition.None,
            exit = if (animationsEnabled) fadeOut(tween(TvMotion.DRAWER_EXIT_MS)) else ExitTransition.None,
        ) {
            val activeQueue = if (episodeQueue.isNotEmpty()) episodeQueue else lastEpisodeQueue
            if (activeQueue.isEmpty()) return@AnimatedVisibility
            val currentIdx = remember(activeQueue, request?.contentId) {
                activeQueue.indexOfFirst { it.id == request?.contentId }.coerceAtLeast(0)
            }
            val epListState = rememberLazyListState(initialFirstVisibleItemIndex = currentIdx)
            val epDrawerFocus = remember { FocusRequester() }
            LaunchedEffect(episodesDrawerVisible) {
                if (episodesDrawerVisible) runCatching { epDrawerFocus.requestFocus() }
            }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (!episodesDrawerVisible) Modifier.focusProperties { canFocus = false } else Modifier)
                    .background(Color(0x99000000)),
            ) {
                LazyColumn(
                    state = epListState,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .animateEnterExit(
                            enter = if (animationsEnabled) slideInHorizontally(tween(TvMotion.DRAWER_ENTER_MS)) { it } else EnterTransition.None,
                            exit = if (animationsEnabled) slideOutHorizontally(tween(TvMotion.DRAWER_EXIT_MS)) { it } else ExitTransition.None,
                        )
                        .width(440.dp)
                        .fillMaxHeight()
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.Hairline)
                        .padding(start = 24.dp, end = TvDimens.OverscanHorizontal, top = 24.dp, bottom = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(key = "ep_hdr") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = if ((request?.seasonNum ?: 0) > 0) "Season ${request?.seasonNum} Episodes" else "Episodes",
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.semantics { heading() },
                            )
                            TvFilterChip(
                                label = "Done",
                                selected = false,
                                onClick = onCloseEpisodes,
                            )
                        }
                    }
                    itemsIndexed(activeQueue, key = { _, it -> "qep_${it.id}" }) { idx, ep ->
                        val isCurrent = ep.id == request?.contentId
                        val isInitialFocus = idx == currentIdx
                        TvFocusableSurface(
                            onClick = { onSelectEpisode(ep) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .then(if (isInitialFocus) Modifier.focusRequester(epDrawerFocus) else Modifier),
                            backgroundColor = if (isCurrent) TvColors.Surface3 else TvColors.Surface2,
                            focusedBackgroundColor = if (isCurrent) TvColors.Surface3 else TvColors.Surface2,
                            borderColor = if (isCurrent) Color(0x55FFFFFF) else TvColors.HairlineSubtle,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.015f,
                            role = Role.RadioButton,
                            selected = isCurrent,
                            contentDescription = buildString {
                                append("Episode ${ep.num}: ${ep.title.ifBlank { "Episode ${ep.num}" }}")
                                if (isCurrent) append(", Currently playing")
                                else if (ep.runtime.isNotBlank()) append(", ${ep.runtime}")
                            },
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = "E${ep.num} · ${ep.title.ifBlank { "Episode ${ep.num}" }}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = TvColors.TextPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (isCurrent) {
                                        Text(
                                            text = "Playing",
                                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                                            color = TvColors.Accent,
                                        )
                                    } else if (ep.runtime.isNotBlank()) {
                                        Text(
                                            text = ep.runtime,
                                            style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                                            color = TvColors.TextTertiary,
                                        )
                                    }
                                }
                                if (ep.desc.isNotBlank()) {
                                    Text(
                                        text = ep.desc,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = TvColors.TextSecondary,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        // Accessible in-player status banner
        statusBannerText?.let { msg ->
            TvStatusBanner(
                message = msg,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(
                        start = TvDimens.OverscanHorizontal,
                        end = TvDimens.OverscanHorizontal,
                        top = TvDimens.OverscanVertical + 8.dp,
                    ),
            )
        }
    }
}

@Composable
private fun TvSubtitleOverlay(
    subtitleLines: List<String>,
    subtitleFontSp: Float,
    subtitleStyle: SubtitleStyle,
    subtitlePosition: SubtitlePosition,
    subtitleHeightOverride: Int?,
    subtitleWeight: SubtitleWeight,
    subtitleColor: SubtitleColor,
    subtitleFont: SubtitleFont,
    osdVisible: Boolean,
    quickSeekBarVisible: Boolean,
    statusBannerVisible: Boolean,
    drawerOpen: Boolean,
    showingSample: Boolean,
) {
    val baseFontFamily = remember(subtitleFont) { subtitleFontFamily(subtitleFont) }
    val baseFontWeight = remember(subtitleWeight) { FontWeight(subtitleWeight.value.coerceIn(1, 1000)) }
    val boldFontWeight = remember(baseFontWeight) { FontWeight(maxOf(baseFontWeight.weight, FontWeight.Bold.weight)) }
    val subTextColor = remember(subtitleColor) { Color(subtitleColor.argb) }
    val resolvedFontSp = subtitleFontSp * 1.25f
    val sidePad = if (drawerOpen) 24.dp else 64.dp

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .then(if (drawerOpen) Modifier.padding(end = 440.dp) else Modifier),
    ) {
        val heightPercent = subtitleHeightOverride ?: subtitlePosition.heightPercent
        // A height the viewer picked can go right to the edge of the picture.
        val edge = if (subtitleHeightOverride != null) 8.dp else 40.dp
        val topPad = when {
            drawerOpen -> edge
            osdVisible -> 108.dp
            statusBannerVisible -> 92.dp
            else -> edge
        }
        val bottomPad = when {
            osdVisible -> 136.dp
            quickSeekBarVisible -> 76.dp
            else -> edge
        }

        if (showingSample) {
            val badgeAlign = if (heightPercent > 80) {
                Alignment.BottomStart
            } else {
                Alignment.TopStart
            }
            Text(
                text = "Preview · $heightPercent% up",
                style = MaterialTheme.typography.labelSmall,
                color = TvColors.TextSecondary,
                modifier = Modifier
                    .align(badgeAlign)
                    .padding(horizontal = 24.dp, vertical = 22.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(Color(0xB30B0B0E))
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(6.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(subtitleAlignment(heightPercent))
                .padding(top = topPad, bottom = bottomPad, start = sidePad, end = sidePad),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            subtitleLines.forEach { rawLine ->
                val spans = TrackLogic.parseCueSpans(rawLine)
                if (spans.isNotEmpty()) {
                    val styled = buildAnnotatedString {
                        spans.forEach { sp ->
                            withStyle(
                                SpanStyle(
                                    fontStyle = if (sp.italic) FontStyle.Italic else FontStyle.Normal,
                                    fontWeight = if (sp.bold) boldFontWeight else baseFontWeight,
                                    fontFamily = baseFontFamily,
                                ),
                            ) {
                                append(sp.text)
                            }
                        }
                    }
                    if (styled.text.isNotBlank()) {
                        TvSubtitleText(
                            text = styled,
                            subtitleStyle = subtitleStyle,
                            style = MaterialTheme.typography.titleLarge.copy(
                                color = subTextColor,
                                fontSize = resolvedFontSp.sp,
                                lineHeight = (resolvedFontSp * 1.28f).sp,
                                fontFamily = baseFontFamily,
                                fontWeight = baseFontWeight,
                            ),
                            modifier = Modifier.padding(vertical = 2.dp),
                            maxLines = if (showingSample) 2 else Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerMetaBadge(
    label: String,
    accent: Boolean = false,
) {
    Text(
        text = label,
        style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle).copy(
            fontWeight = FontWeight.SemiBold,
            color = if (accent) TvColors.Accent else TvColors.TextPrimary,
        ),
        modifier = Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(if (accent) TvColors.AccentMuted else Color(0x991C1C24))
            .border(
                width = 1.dp,
                color = if (accent) TvColors.Accent.copy(alpha = 0.45f) else TvColors.Hairline,
                shape = RoundedCornerShape(6.dp),
            )
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

/** A button that acts on press, unlike [DrawerSubtitleOptionChip], which marks a choice. */
@Composable
private fun DrawerActionChip(label: String, enabled: Boolean, onClick: () -> Unit) {
    TvFocusableSurface(
        // Stays focusable at the end of its range so the D-pad focus doesn't jump away.
        onClick = { if (enabled) onClick() },
        modifier = Modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = TvColors.Surface2,
        focusedBackgroundColor = TvColors.Surface2,
        borderColor = TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.Button,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (enabled) TvColors.TextPrimary else TvColors.TextTertiary,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
        )
    }
}

@Composable
private fun DrawerSubtitleOptionChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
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
private fun DrawerSubtitleColorChip(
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
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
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
