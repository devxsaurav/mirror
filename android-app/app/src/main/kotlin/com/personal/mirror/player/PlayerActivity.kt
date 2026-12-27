package com.personal.mirror.player

import kotlinx.coroutines.flow.first
import com.personal.mirror.ui.profiles.hideFromRecents
import com.personal.mirror.data.local.ProfileSession
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.util.Rational
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.AspectRatio
import androidx.compose.material.icons.rounded.Brightness6
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.HighQuality
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PictureInPictureAlt
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
import coil.compose.AsyncImage
import com.personal.mirror.MirrorApp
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
import com.personal.mirror.data.local.PlaybackLaunchTarget
import com.personal.mirror.data.local.PlaybackResumeResolver
import com.personal.mirror.data.local.ResolvedPlaybackTarget
import com.personal.mirror.data.local.SavedPlaybackState
import com.personal.mirror.data.local.loadSeasonQueueContaining
import com.personal.mirror.ui.components.CastControlBottomSheet
import com.personal.mirror.ui.components.OtpBottomSheet
import com.personal.mirror.ui.components.PlayPauseGlyph
import com.personal.mirror.ui.components.friendlyErrorMessage
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.components.rememberTalkBackEnabled
import com.personal.mirror.ui.screens.PlayRequest
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorTheme
import com.personal.mirror.ui.theme.TabularNumberStyle
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class TrackOption(
    val groupIndex: Int,
    val trackIndex: Int,
    val label: String,
    val lang: String,
    val height: Int = 0,
    val selected: Boolean = false,
)

data class PlayerTracksState(
    val audio: List<TrackOption> = emptyList(),
    val video: List<VideoQualityOption> = emptyList(),
    val autoQuality: Boolean = true,
    val activeVideoHeight: Int = 0,
)

enum class ResizeChoice(val mode: Int, val label: String) {
    FIT(AspectRatioFrameLayout.RESIZE_MODE_FIT, "Fit"),
    ZOOM(AspectRatioFrameLayout.RESIZE_MODE_ZOOM, "Zoom"),
    FILL(AspectRatioFrameLayout.RESIZE_MODE_FILL, "Fill");

    fun next(): ResizeChoice = entries[(ordinal + 1) % entries.size]
}

private enum class SidePanel { NONE, TRACKS, SPEED, EPISODES }

@OptIn(UnstableApi::class)
class PlayerActivity : ComponentActivity() {
    private val app get() = MirrorApp.instance

    /** The viewer who started this playback. Every save goes to them, whoever is on screen later. */
    private lateinit var owner: ProfileSession
    private var ownerVerified by mutableStateOf(false)
    private var requestedProfileId: String? = null
    private lateinit var player: ExoPlayer
    private lateinit var audioManager: AudioManager

    // Playback context state
    private var ott by mutableStateOf(Ott.NF)
    private var titleId: String = ""
    private var titleName: String = ""
    private var isSeries: Boolean = false
    private var poster: String = ""
    private var backdrop: String = ""
    private var seasonId: String = ""
    private var seasonNum: Int = 0
    private var queue by mutableStateOf<List<EpisodeItem>>(emptyList())

    // Reactive Compose UI state
    private var currentContentId by mutableStateOf("")
    private var currentEpisodeNum by mutableIntStateOf(0)
    private var currentEpisodeTitle by mutableStateOf("")
    private var currentStillUrl by mutableStateOf("")

    private var isPlaying by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var positionMs by mutableLongStateOf(0L)
    private var bufferedMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)
    private var tracksState by mutableStateOf(PlayerTracksState())
    private var externalSubTracks by mutableStateOf<List<ExternalSubtitleTrack>>(emptyList())
    private var selectedSubTrack by mutableStateOf<ExternalSubtitleTrack?>(null)
    private var loadedSubCues by mutableStateOf<List<VttCue>>(emptyList())
    private var subtitleOffsetMs by mutableLongStateOf(0L)
    private var activeCues by mutableStateOf<List<String>>(emptyList())
    private var currentStream: StreamInfo? = null
    private var currentStreamReferer: String = ""
    private var currentStreamHeaders: Map<String, String> = emptyMap()
    private var currentStreamUserAgent: String = ""
    private var currentProviderLabel by mutableStateOf("")
    private val segmentSkipper = SegmentSkipper()
    private var activeSkipSegment by mutableStateOf<SkipSegmentKind?>(null)
    private var skipEnrichmentJob: Job? = null
    private var skipEnrichedForContentId: String = ""
    private val animeFailedProviders = mutableListOf<String>()
    private val streamRequestGuard = StreamRequestGuard()
    private val animePrefs by lazy { AnimePlaybackPrefs.get(this) }
    private val animeAudioSwitchTracker = AnimeAudioSwitchTracker()
    private val subtitleFetcher by lazy { SubtitleFetcher(app.httpClient) }
    private var resizeChoice by mutableStateOf(ResizeChoice.FIT)
    private var playbackSpeed by mutableFloatStateOf(1.0f)
    private var boost2xActive by mutableStateOf(false)
    private var isInPip by mutableStateOf(false)

    private var errorMessage by mutableStateOf<String?>(null)
    private var isSessionExpiredError by mutableStateOf(false)
    private var hudBanner by mutableStateOf<String?>(null)
    private var isPlayingOffline by mutableStateOf(false)
    private var countdownSeconds by mutableIntStateOf(0)
    private var countdownCancelled by mutableStateOf(false)

    // In-player OTP recovery & TV handoff state
    private var showOtpSheet by mutableStateOf(false)
    private var otpImageUrl by mutableStateOf<String?>(null)
    private var otpLoadingImage by mutableStateOf(false)
    private var otpSubmitting by mutableStateOf(false)
    private var otpError by mutableStateOf<String?>(null)
    private var showCastSheet by mutableStateOf(false)
    private var pendingCastHandoff by mutableStateOf<PlayRequest?>(null)
    private var castHandoffError by mutableStateOf<String?>(null)

    private var appliedAudioPref = false
    private var appliedVideoPref = false
    private var liveVideoHeight by mutableIntStateOf(0)
    private var tokenRetryCount = 0
    private var lastTokenRefreshAtMs = 0L
    private var pendingSeekMs = 0L
    private var awaitingInitialSeek = false
    private var initialSeekRetried = false
    private var initialSeekWaitTicks = 0
    private var lastKnownContentId = ""
    private var lastKnownPositionMs = 0L
    private var initialLoadJob: Job? = null
    private var streamLoadJob: Job? = null
    private var endedReported = false
    private var hasPreparedCurrentStream = false
    private var lastSavedContentId = ""
    private var lastSavedPosMs = -1L
    private var isUserScrubbing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        owner = app.local.captureOwner()
        requestedProfileId = savedInstanceState?.getString(STATE_PROFILE_ID) ?: intent.getStringExtra(EXTRA_PROFILE_ID)
        val intentTarget = parseIntent(intent)
        val savedState = restoreSavedState(savedInstanceState)
        applyInitialPreviewState(intentTarget, savedState)
        playbackSpeed = app.prefs.currentTrackPrefs().playbackSpeed.takeIf { it in 0.25f..4f } ?: 1f

        player = StreamingConfig.createExoPlayer(this, app.bandwidthMeter)
        player.addListener(PlaybackPressure.listener(player))
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        player.addListener(playerListener)

        startProgressLoop()
        setContent {
            MirrorTheme {
                // A restored player shows nothing until its viewer is verified again.
                if (ownerVerified) PlayerScreenContent() else Box(Modifier.fillMaxSize().background(Color.Black))
            }
        }
        lifecycleScope.launch {
            app.local.isReady.first { it }
            if (!adoptViewer()) return@launch
            resolveAndStartInitialPlayback(
                isRestoringInstance = savedInstanceState != null,
                intentTarget = intentTarget,
                savedState = savedState,
            )
            // Switch or lock while playing (or in PiP): flush to the original viewer and leave.
            app.local.session.collect {
                if (!app.local.isCurrent(owner)) {
                    player.pause()
                    persistProgressNow(force = true)
                    finish()
                }
            }
        }
    }

    /** Binds to the unlocked viewer, or closes if this playback belongs to anyone else. */
    private fun adoptViewer(): Boolean {
        val session = app.local.session.value
        if (session == null || (requestedProfileId != null && requestedProfileId != session.profileId)) {
            ownerVerified = false
            finish()
            return false
        }
        owner = session
        requestedProfileId = session.profileId
        ownerVerified = true
        hideFromRecents(app.local.profiles.value.any { it.id == session.profileId && it.isLocked })
        return true
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_PROFILE_ID, requestedProfileId)
        val savedPos = bestKnownPositionMs()
        outState.putString(STATE_OTT, ott.code)
        outState.putString(STATE_TITLE_ID, titleId)
        outState.putString(STATE_TITLE, titleName)
        outState.putBoolean(STATE_IS_SERIES, isSeries)
        outState.putString(STATE_POSTER, poster)
        outState.putString(STATE_BACKDROP, backdrop)
        outState.putString(STATE_SEASON_ID, seasonId)
        outState.putInt(STATE_SEASON_NUM, seasonNum)
        outState.putString(STATE_CONTENT_ID, currentContentId)
        outState.putInt(STATE_EPISODE_NUM, currentEpisodeNum)
        outState.putString(STATE_EPISODE_TITLE, currentEpisodeTitle)
        outState.putString(STATE_STILL_URL, currentStillUrl)
        outState.putLong(STATE_POSITION_MS, savedPos)
        outState.putLong(STATE_SAVED_AT_MS, System.currentTimeMillis())
        if (queue.isNotEmpty()) {
            outState.putString(STATE_QUEUE_JSON, encodeQueue(queue))
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        initialLoadJob?.cancel()
        streamRequestGuard.invalidate()
        streamLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        persistProgressNow(force = true)
        setIntent(intent)
        requestedProfileId = intent.getStringExtra(EXTRA_PROFILE_ID)
        if (!adoptViewer()) return
        durationMs = 0L
        bufferedMs = 0L
        val intentTarget = parseIntent(intent)
        applyInitialPreviewState(intentTarget, savedState = null)
        resolveAndStartInitialPlayback(
            isRestoringInstance = false,
            intentTarget = intentTarget,
            savedState = null,
        )
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        persistProgressNow(force = true)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && player.isPlaying && !showOtpSheet && !showCastSheet) {
            enterPip()
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        isInPip = isInPictureInPictureMode
        if (!isInPictureInPictureMode) hideSystemBars()
    }

    override fun onStart() {
        super.onStart()
        if (app.cast.activeTv.value != null) {
            lifecycleScope.launch { app.cast.refreshStatus() }
        }
    }

    override fun onPause() {
        persistProgressNow(force = true)
        super.onPause()
    }

    override fun onStop() {
        persistProgressNow(force = true)
        super.onStop()
        nextPreloader.cancel()
        if (!isInPictureInPictureMode && player.isPlaying) {
            player.pause()
        }
    }

    override fun onDestroy() {
        persistProgressNow(force = true)
        initialLoadJob?.cancel()
        streamRequestGuard.invalidate()
        streamLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        player.removeListener(playerListener)
        nextPreloader.cancel()
        PlaybackPressure.release(player)
        player.release()
        super.onDestroy()
    }

    private fun hideSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun parseIntent(intent: Intent): PlaybackLaunchTarget {
        ott = Ott.fromCode(intent.getStringExtra(EXTRA_OTT))
        titleId = intent.getStringExtra(EXTRA_TITLE_ID).orEmpty()
        titleName = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        isSeries = intent.getBooleanExtra(EXTRA_IS_SERIES, false)
        poster = intent.getStringExtra(EXTRA_POSTER).orEmpty()
        backdrop = intent.getStringExtra(EXTRA_BACKDROP).orEmpty()
        queue = decodeQueue(intent.getStringExtra(EXTRA_QUEUE_JSON))
        return PlaybackLaunchTarget(
            contentId = intent.getStringExtra(EXTRA_CONTENT_ID).orEmpty(),
            seasonId = intent.getStringExtra(EXTRA_SEASON_ID).orEmpty(),
            seasonNum = intent.getIntExtra(EXTRA_SEASON_NUM, 0),
            episodeNum = intent.getIntExtra(EXTRA_EPISODE_NUM, 0),
            episodeTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE).orEmpty(),
            stillUrl = intent.getStringExtra(EXTRA_STILL_URL).orEmpty(),
            startPositionMs = intent.getLongExtra(EXTRA_START_POS_MS, 0L).coerceAtLeast(0L),
            isSeries = isSeries,
        )
    }

    private fun restoreSavedState(savedInstanceState: Bundle?): SavedPlaybackState? {
        savedInstanceState ?: return null
        val savedContentId = savedInstanceState.getString(STATE_CONTENT_ID).orEmpty()
        if (savedContentId.isBlank()) return null

        savedInstanceState.getString(STATE_OTT)?.takeIf { it.isNotBlank() }?.let { ott = Ott.fromCode(it) }
        savedInstanceState.getString(STATE_TITLE_ID)?.takeIf { it.isNotBlank() }?.let { titleId = it }
        savedInstanceState.getString(STATE_TITLE)?.takeIf { it.isNotBlank() }?.let { titleName = it }
        if (savedInstanceState.containsKey(STATE_IS_SERIES)) {
            isSeries = savedInstanceState.getBoolean(STATE_IS_SERIES, isSeries)
        }
        savedInstanceState.getString(STATE_POSTER)?.takeIf { it.isNotBlank() }?.let { poster = it }
        savedInstanceState.getString(STATE_BACKDROP)?.takeIf { it.isNotBlank() }?.let { backdrop = it }
        val savedQueue = decodeQueue(savedInstanceState.getString(STATE_QUEUE_JSON))
        if (savedQueue.isNotEmpty()) {
            queue = savedQueue
        }

        return SavedPlaybackState(
            contentId = savedContentId,
            seasonId = savedInstanceState.getString(STATE_SEASON_ID).orEmpty(),
            seasonNum = savedInstanceState.getInt(STATE_SEASON_NUM, 0),
            episodeNum = savedInstanceState.getInt(STATE_EPISODE_NUM, 0),
            episodeTitle = savedInstanceState.getString(STATE_EPISODE_TITLE).orEmpty(),
            stillUrl = savedInstanceState.getString(STATE_STILL_URL).orEmpty(),
            positionMs = savedInstanceState.getLong(STATE_POSITION_MS, 0L).coerceAtLeast(0L),
            savedAtMs = savedInstanceState.getLong(STATE_SAVED_AT_MS, 0L).coerceAtLeast(0L),
        )
    }

    private fun applyInitialPreviewState(
        intentTarget: PlaybackLaunchTarget,
        savedState: SavedPlaybackState?,
    ) {
        val target = if (savedState != null) {
            ResolvedPlaybackTarget(
                contentId = savedState.contentId,
                seasonId = savedState.seasonId,
                seasonNum = savedState.seasonNum,
                episodeNum = savedState.episodeNum,
                episodeTitle = savedState.episodeTitle,
                stillUrl = savedState.stillUrl.ifBlank { backdrop.ifBlank { poster } },
                startPositionMs = savedState.positionMs.coerceAtLeast(0L),
            )
        } else {
            ResolvedPlaybackTarget(
                contentId = intentTarget.contentId,
                seasonId = intentTarget.seasonId,
                seasonNum = intentTarget.seasonNum,
                episodeNum = intentTarget.episodeNum,
                episodeTitle = intentTarget.episodeTitle,
                stillUrl = intentTarget.stillUrl,
                startPositionMs = intentTarget.startPositionMs.coerceAtLeast(0L),
            )
        }
        applyResolvedTarget(target)
    }

    private fun applyResolvedTarget(target: ResolvedPlaybackTarget) {
        seasonId = target.seasonId
        seasonNum = target.seasonNum
        currentContentId = target.contentId
        currentEpisodeNum = target.episodeNum
        currentEpisodeTitle = target.episodeTitle
        currentStillUrl = target.stillUrl
        pendingSeekMs = target.startPositionMs.coerceAtLeast(0L)
        positionMs = pendingSeekMs
        resetKnownPosition(target.contentId, pendingSeekMs)
    }

    private fun resolveAndStartInitialPlayback(
        isRestoringInstance: Boolean,
        intentTarget: PlaybackLaunchTarget,
        savedState: SavedPlaybackState?,
    ) {
        initialLoadJob?.cancel()
        initialLoadJob = lifecycleScope.launch {
            val dbHistory = if (titleId.isNotEmpty()) {
                app.local.getWatchHistoryEntry(ott, titleId, owner)
            } else {
                null
            }
            val candidateContentId = savedState?.contentId?.ifBlank { null } ?: intentTarget.contentId
            val dbEpisodeProgress = if (isSeries) {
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
                if (switchedEpisodeId.isNotEmpty()) app.local.getEpisodeProgress(ott, switchedEpisodeId, owner) else null
            } else {
                null
            }

            val resolved = PlaybackResumeResolver.resolve(
                isRestoringInstance = isRestoringInstance,
                intentTarget = intentTarget,
                savedState = savedState,
                watchHistory = dbHistory,
                episodeProgress = dbEpisodeProgress,
                fallbackStillUrl = backdrop.ifBlank { poster },
            )
            applyResolvedTarget(resolved)
            syncIntentExtras(resolved.startPositionMs)
            ensureQueueLoaded()
            loadCurrentStream(resolved.startPositionMs)
        }
    }

    private fun syncIntentExtras(posMs: Long) {
        intent?.apply {
            putExtra(EXTRA_OTT, ott.code)
            putExtra(EXTRA_TITLE_ID, titleId)
            putExtra(EXTRA_TITLE, titleName)
            putExtra(EXTRA_IS_SERIES, isSeries)
            putExtra(EXTRA_POSTER, poster)
            putExtra(EXTRA_BACKDROP, backdrop)
            putExtra(EXTRA_CONTENT_ID, currentContentId)
            putExtra(EXTRA_SEASON_ID, seasonId)
            putExtra(EXTRA_SEASON_NUM, seasonNum)
            putExtra(EXTRA_EPISODE_NUM, currentEpisodeNum)
            putExtra(EXTRA_EPISODE_TITLE, currentEpisodeTitle)
            putExtra(EXTRA_STILL_URL, currentStillUrl)
            putExtra(EXTRA_START_POS_MS, posMs.coerceAtLeast(0L))
        }
    }

    private fun resetKnownPosition(contentId: String, posMs: Long) {
        lastKnownContentId = contentId
        lastKnownPositionMs = posMs.coerceAtLeast(0L)
    }

    private fun recordKnownPosition(posMs: Long) {
        if (currentContentId.isEmpty()) return
        lastKnownContentId = currentContentId
        lastKnownPositionMs = posMs.coerceAtLeast(0L)
    }

    private fun bestKnownPositionMs(): Long {
        val dur = if (::player.isInitialized) {
            player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: durationMs
        } else {
            durationMs
        }
        val playerPos = if (::player.isInitialized && hasPreparedCurrentStream && !awaitingInitialSeek) {
            player.currentPosition.coerceAtLeast(0L)
        } else {
            0L
        }
        val tracked = if (lastKnownContentId == currentContentId) lastKnownPositionMs else 0L
        val candidate = when {
            hasPreparedCurrentStream && !awaitingInitialSeek && playerPos > 0L -> playerPos
            hasPreparedCurrentStream && !awaitingInitialSeek && ::player.isInitialized && player.playbackState != Player.STATE_IDLE && tracked <= 0L -> 0L
            tracked > 0L -> tracked
            pendingSeekMs > 0L -> pendingSeekMs
            else -> positionMs.coerceAtLeast(0L)
        }
        return if (dur > 0L) candidate.coerceIn(0L, dur) else candidate.coerceAtLeast(0L)
    }

    private fun ensureQueueLoaded() {
        if (!isSeries) return
        if (queue.isNotEmpty() && nextEpisode() != null) return

        // If playing offline or offline episodes exist, populate queue locally first so auto-next works in airplane mode.
        val offlineEps = app.downloads.completedEpisodesForTitle(ott, titleId)
            .filter { dl ->
                if (ott == Ott.ANIME && seasonId.isNotBlank()) {
                    dl.seasonId == seasonId
                } else {
                    seasonNum <= 0 || dl.seasonNum == seasonNum || dl.seasonId == seasonId
                }
            }
            .map { dl ->
                EpisodeItem(
                    id = dl.contentId,
                    num = dl.episodeNum,
                    title = dl.episodeTitle,
                    desc = "",
                    runtime = dl.runtime,
                    still = dl.localPosterPath.ifBlank { dl.stillUrl },
                )
            }
        if (queue.isEmpty() && offlineEps.isNotEmpty() && !app.downloads.isOnline.value) {
            queue = offlineEps
            return
        }

        if (seasonId.isEmpty()) return
        val capturedSeasonId = seasonId
        val capturedContentId = currentContentId
        val capturedTitleId = titleId
        val capturedOtt = ott
        val capturedSeasonNum = seasonNum
        lifecycleScope.launch {
            val loaded = loadSeasonQueueContaining(app.api, capturedOtt, capturedSeasonId, capturedContentId)
            if (loaded.isNotEmpty() && seasonId == capturedSeasonId) {
                queue = loaded
                val nextEp = nextEpisode()
                if (nextEp != null && currentContentId == capturedContentId && titleId == capturedTitleId) {
                    app.local.updateNextEpisodeAsync(
                        owner = owner,
                        ott = capturedOtt,
                        titleId = capturedTitleId,
                        expectedLastContentId = capturedContentId,
                        next = NextEpisodeRef(
                            contentId = nextEp.id,
                            seasonId = capturedSeasonId,
                            seasonNum = capturedSeasonNum,
                            episodeNum = nextEp.num,
                            episodeTitle = nextEp.title,
                            stillUrl = nextEp.still,
                        ),
                        seriesFinished = false,
                    )
                }
            } else if (queue.isEmpty() && offlineEps.isNotEmpty()) {
                queue = offlineEps
            }
        }
    }

    private val nextPreloader by lazy { NextEpisodePreloader(lifecycleScope) }
    private var bypassAnimeCache = false

    private fun nextEpisode(): EpisodeItem? {
        if (!isSeries || queue.isEmpty()) return null
        val idx = queue.indexOfFirst { it.id == currentContentId }
        return if (idx >= 0 && idx + 1 < queue.size) queue[idx + 1] else null
    }

    private fun loadCurrentStream(seekMs: Long, isRecovery: Boolean = false) {
        streamRequestGuard.invalidate()
        streamLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        if (currentContentId.isEmpty()) {
            errorMessage = "Missing content ID"
            isBuffering = false
            return
        }
        errorMessage = null
        isSessionExpiredError = false
        if (!isRecovery) {
            tokenRetryCount = 0
            lastTokenRefreshAtMs = 0L
            animeFailedProviders.clear()
            if (ott == Ott.ANIME) {
                animeAudioSwitchTracker.onContentStarted(currentContentId)
            }
        }
        isBuffering = true
        activeCues = emptyList()
        externalSubTracks = emptyList()
        selectedSubTrack = null
        loadedSubCues = emptyList()
        subtitleOffsetMs = app.prefs.subtitleOffsetMs(ott, titleId)
        currentStream = null
        currentStreamReferer = ""
        currentStreamHeaders = emptyMap()
        currentStreamUserAgent = ""
        currentProviderLabel = ""
        activeSkipSegment = null
        skipEnrichedForContentId = ""
        segmentSkipper.reset()
        endedReported = false
        hasPreparedCurrentStream = false
        lastSavedContentId = ""
        lastSavedPosMs = -1L
        countdownSeconds = 0
        countdownCancelled = false
        appliedAudioPref = false
        appliedVideoPref = false
        liveVideoHeight = 0
        tracksState = PlayerTracksState()
        isPlayingOffline = false
        pendingSeekMs = seekMs.coerceAtLeast(0L)
        awaitingInitialSeek = pendingSeekMs > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        positionMs = pendingSeekMs
        recordKnownPosition(pendingSeekMs)

        // Also stops any preload still running, so it never competes with this stream.
        bypassAnimeCache = isRecovery
        val prepared = if (isRecovery) {
            nextPreloader.cancel()
            null
        } else {
            nextPreloader.take(preloadKey(currentContentId))
        }

        // Offline-first: if a verified local download exists, start instantaneously with zero network traffic.
        val offlineDownload = app.downloads.findCompleted(ott, currentContentId)
        if (offlineDownload != null) {
            isPlayingOffline = true
            val mediaSource = StreamingConfig.createLocalMediaSource(
                context = this,
                playableUri = offlineDownload.playableUri,
                isMp4 = offlineDownload.isMp4,
            )
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearVideoSizeConstraints()
                .setMinVideoSize(0, 0)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            if (pendingSeekMs > 0L) {
                player.setMediaSource(mediaSource, pendingSeekMs)
            } else {
                player.setMediaSource(mediaSource)
            }
            player.prepare()
            player.playbackParameters = PlaybackParameters(playbackSpeed)
            player.playWhenReady = true

            val localTracks = offlineDownload.subtitles
                .filter { File(it.localPath).exists() }
                .map { s ->
                    ExternalSubtitleTrack(
                        id = s.id,
                        label = s.label,
                        lang = s.lang,
                        playlistUrl = "local://${s.localPath}",
                        isDefault = s.isDefault,
                    )
                }
            externalSubTracks = localTracks
            val prefs = app.prefs.currentTrackPrefs()
            if (!prefs.subtitlesOff && localTracks.isNotEmpty()) {
                val pref = prefs.preferredSubtitle
                val chosen = pref?.let { p ->
                    localTracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, p) }
                } ?: localTracks.firstOrNull { it.isDefault }
                    ?: localTracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, "en") }
                if (chosen != null) {
                    loadExternalSubtitleTrack(chosen, savePreference = false)
                }
            }
            return
        }

        val capturedContentId = currentContentId
        val requestToken = streamRequestGuard.begin(capturedContentId, isAnimeRecovery = false)
        streamLoadJob = lifecycleScope.launch {
            streamRequestGuard.execute(
                token = requestToken,
                currentContentId = { currentContentId },
                block = { prepared ?: app.api.resolve(ott, capturedContentId) },
                onSuccess = { stream ->
                    applyResolvedStream(capturedContentId, stream)
                },
                onFailure = { err ->
                    if (ott == Ott.ANIME) {
                        animeAudioSwitchTracker.onPlaybackFailed(capturedContentId)
                    }
                    isBuffering = false
                    if (err is NetMirrorException.NoToken && ott.requiresToken) {
                        isSessionExpiredError = true
                        errorMessage = "Verification needed to keep streaming."
                        if (!isInPip) openOtpPrompt()
                    } else {
                        isSessionExpiredError = false
                        errorMessage = err.message ?: "Unable to resolve stream"
                    }
                },
            )
        }
    }

    private val stallTracker = StallTracker()

    /** False once the user picks a quality; then the app no longer changes it. */
    private var autoFileQuality = true

    private fun applyResolvedStream(capturedContentId: String, resolved: StreamInfo) {
        val preferred = app.prefs.currentTrackPrefs().fixedHeight
        autoFileQuality = preferred == null
        val stream = FixedQuality.start(resolved, preferred, StreamingConfig.measuredBitrate(app.bandwidthMeter))
        openStream(capturedContentId, stream)
    }

    /** Continues the same episode from another quality file of the same source. */
    private fun switchQualityFile(next: StreamInfo) {
        if (next.url == currentStream?.url) return
        val keepPlaying = player.playWhenReady
        pendingSeekMs = bestKnownPositionMs()
        awaitingInitialSeek = pendingSeekMs > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        hasPreparedCurrentStream = false
        isBuffering = true
        openStream(currentContentId, next)
        player.playWhenReady = keepPlaying
        refreshTracksState()
    }

    private fun stepDownAfterStall() {
        val stream = currentStream ?: return
        if (!FixedQuality.hasChoices(stream) || !player.playWhenReady) return
        val steps = stallTracker.tick(player.playbackState == Player.STATE_BUFFERING, SystemClock.elapsedRealtime())
        if (steps == 0 || !autoFileQuality) return
        val next = FixedQuality.lower(stream, steps) ?: return
        hudBanner = "Slow connection · ${next.height}p"
        switchQualityFile(next)
    }

    private fun openStream(capturedContentId: String, stream: StreamInfo) {
        stallTracker.reset()
        try {
            prepareResolvedStream(capturedContentId, stream)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: RuntimeException) {
            Log.w("MirrorPlayer", "Stream setup failed: ${error.javaClass.simpleName}")
            if (ott == Ott.ANIME && tryRecoverAnimeStream()) return
            if (ott == Ott.ANIME) {
                animeAudioSwitchTracker.onPlaybackFailed(capturedContentId)
            }
            isBuffering = false
            isSessionExpiredError = false
            errorMessage = "Couldn’t start this stream. Please retry."
        }
    }

    private fun preloadKey(contentId: String) = "${owner.profileId}|$ott|$contentId"

    /** User agent and referer that playback of [stream] sends. */
    private fun streamIdentity(streamOtt: Ott, stream: StreamInfo): Pair<String, String> {
        val cfg = app.prefs.currentApiConfig()
        val userAgent = if (streamOtt == Ott.ANIME) AnimeConfig.BROWSER_USER_AGENT else cfg.userAgent
        return userAgent to stream.referer.ifBlank { if (streamOtt == Ott.ANIME) "" else cfg.streamReferer }
    }

    private fun updateNextPreload() {
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
        val healthy = player.playWhenReady && player.playbackState == Player.STATE_READY &&
            NextEpisodePreloader.isHealthyNearEnd(player.currentPosition, dur, player.bufferedPosition)
        if (ott != Ott.ANIME) return nextPreloader.cancel()
        val next = nextEpisode()?.takeIf {
            !countdownCancelled && app.prefs.currentTrackPrefs().autoNext && app.downloads.isOnline.value &&
                !(healthy && app.downloads.findCompleted(ott, it.id) != null)
        }
        val nextOtt = ott
        val nextId = next?.id
        nextPreloader.update(
            key = nextId?.let(::preloadKey),
            healthy = healthy,
            resolve = { app.api.resolve(nextOtt, requireNotNull(nextId)) },
            warm = { warmNextEpisode(nextOtt, requireNotNull(nextId), it) },
        )
    }

    private suspend fun warmNextEpisode(nextOtt: Ott, episode: String, resolved: StreamInfo) {
        if (!MediaPreloader.allowedOnThisNetwork(this)) return
        val cache = app.mediaCache ?: return
        val prefs = app.prefs.currentTrackPrefs()
        val bitrate = StreamingConfig.measuredBitrate(app.bandwidthMeter)
        val stream = FixedQuality.start(resolved, prefs.fixedHeight, bitrate)
        val (userAgent, referer) = streamIdentity(nextOtt, stream)
        MediaPreloader.preload(
            episode = episode,
            stream = stream,
            referer = referer,
            userAgent = userAgent,
            streamHttpClient = app.api.animePlaybackClient(app.streamHttpClient, stream),
            mediaCache = cache,
            preferredHeight = prefs.fixedHeight,
            preferredAudio = prefs.preferredAudio,
            bitsPerSecond = bitrate,
        )
    }

    private fun prepareResolvedStream(capturedContentId: String, stream: StreamInfo) {
        val (userAgent, referer) = streamIdentity(ott, stream)
        currentStream = stream
        currentStreamReferer = referer
        currentStreamHeaders = stream.headers
        currentStreamUserAgent = userAgent
        currentProviderLabel = stream.provider
        stream.failedProviders.forEach { fp ->
            if (fp.isNotBlank() && fp !in animeFailedProviders) animeFailedProviders.add(fp)
        }

        val trackPrefsNow = app.prefs.currentTrackPrefs()
        segmentSkipper.load(
            episodeKey = capturedContentId,
            ranges = stream.skipRanges,
            introMode = trackPrefsNow.introSkipMode,
            outroMode = trackPrefsNow.outroSkipMode,
        )
        activeSkipSegment = null
        skipEnrichedForContentId = ""

        val mediaSource = StreamingConfig.createMediaSource(
            streamUrl = stream.url,
            referer = referer,
            userAgent = userAgent,
            streamHttpClient = if (ott == Ott.ANIME && !bypassAnimeCache) {
                app.api.animePlaybackClient(app.streamHttpClient, stream)
            } else app.streamHttpClient,
            mediaCache = if (ott == Ott.ANIME && bypassAnimeCache) null else app.mediaCache,
            animeEpisode = capturedContentId.takeIf { ott == Ott.ANIME },
            headers = stream.headers,
            mimeType = stream.mimeType,
        )
        // Disable Media3's internal HLS text renderer — NetMirror's WebVTT segments lack
        // X-TIMESTAMP-MAP so Media3 shifts timestamps on seek; we render WebVTT/SRT/ASS directly.
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setMinVideoSize(0, 0)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .build()
        if (pendingSeekMs > 0L) {
            player.setMediaSource(mediaSource, pendingSeekMs)
        } else {
            player.setMediaSource(mediaSource)
        }
        player.prepare()
        player.playbackParameters = PlaybackParameters(playbackSpeed)
        player.playWhenReady = true

        val directSubs = stream.subtitles
        val capturedUrl = stream.url
        val capturedMime = stream.mimeType
        val isHls = StreamingConfig.isHlsStream(capturedUrl, capturedMime)
        lifecycleScope.launch {
            delay(if (!isHls && directSubs.isNotEmpty()) 200L else 500L)
            if (capturedContentId != currentContentId || currentStream?.url != capturedUrl) return@launch
            val hlsTracks = if (isHls) {
                subtitleFetcher.fetchTracksFromMaster(
                    masterUrl = capturedUrl,
                    referer = referer,
                    userAgent = userAgent,
                    headers = stream.headers,
                )
            } else {
                emptyList()
            }
            if (capturedContentId != currentContentId || currentStream?.url != capturedUrl) return@launch
            val tracks = ExternalSubtitleTrack.mergeUnique(directSubs, hlsTracks)
            externalSubTracks = tracks
            val prefs = app.prefs.currentTrackPrefs()
            if (!prefs.subtitlesOff && tracks.isNotEmpty()) {
                val pref = prefs.preferredSubtitle
                val chosen = pref?.let { p ->
                    tracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, p) }
                } ?: tracks.firstOrNull { it.isDefault }
                    ?: tracks.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, "en") }
                if (chosen != null) {
                    loadExternalSubtitleTrack(chosen, savePreference = false)
                }
            }
        }
    }

    private fun maybeEnrichSkipTimes(durMs: Long) {
        val stream = currentStream ?: return
        if (ott != Ott.ANIME || durMs <= 0L) return
        if (skipEnrichedForContentId == currentContentId) return
        skipEnrichedForContentId = currentContentId
        val capturedContentId = currentContentId
        skipEnrichmentJob?.cancel()
        skipEnrichmentJob = lifecycleScope.launch {
            val enriched = runCatching {
                app.api.skipTimes(ott, capturedContentId, stream, durMs)
            }.getOrNull() ?: return@launch
            if (currentContentId != capturedContentId) return@launch
            val prefs = app.prefs.currentTrackPrefs()
            segmentSkipper.update(enriched, prefs.introSkipMode, prefs.outroSkipMode)
        }
    }

    private fun skipActiveSegment() {
        val kind = activeSkipSegment
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: durationMs
        val current = player.currentPosition.coerceAtLeast(0L)
        val target = segmentSkipper.skip(current, dur) ?: return
        awaitingInitialSeek = false
        pendingSeekMs = target
        player.seekTo(target)
        positionMs = target
        recordKnownPosition(target)
        activeSkipSegment = null
        if (kind != null) {
            hudBanner = if (kind == SkipSegmentKind.INTRO) "Skipped Intro" else "Skipped Outro"
        }
    }

    private fun dismissActiveSkipSegment() {
        val kind = activeSkipSegment ?: return
        segmentSkipper.dismiss(kind)
        activeSkipSegment = null
    }

    private fun switchAnimeAudio(targetAudio: String) {
        if (ott != Ott.ANIME) return
        val normalizedTarget = AnimeCanonicalId.normalizeAudio(targetAudio)
        val currentAudio = AnimeCanonicalId.audioOf(currentContentId)
        if (currentAudio == normalizedTarget && errorMessage == null) return
        val resumePos = bestKnownPositionMs()
        persistProgressNow(force = true)
        player.stop()
        player.clearMediaItems()
        val nextContentId = AnimeCanonicalId.withAudio(currentContentId, normalizedTarget)
        currentContentId = nextContentId
        if (seasonId.isNotBlank()) {
            seasonId = AnimeCanonicalId.withAudio(seasonId, normalizedTarget)
        }
        queue = AnimeEpisodeUxLogic.remapEpisodesToAudio(queue, normalizedTarget)
        animeAudioSwitchTracker.onUserRequestedAudioSwitch(nextContentId, normalizedTarget)
        resetKnownPosition(currentContentId, resumePos)
        syncIntentExtras(resumePos)
        hudBanner = "Switching to ${AnimeEpisodeUxLogic.audioLabel(normalizedTarget)}…"
        loadCurrentStream(resumePos)
        ensureQueueLoaded()
    }

    private fun tryRecoverAnimeStream(): Boolean {
        val failedProvider = currentStream?.provider?.trim().orEmpty()
        if (failedProvider.isNotEmpty() && failedProvider !in animeFailedProviders) {
            animeFailedProviders.add(failedProvider)
        }
        if (streamRequestGuard.isAnimeRecoveryInFlight || animeFailedProviders.size >= 5) return false
        val capturedContentId = currentContentId
        val requestToken = streamRequestGuard.begin(capturedContentId, isAnimeRecovery = true)
        val resumeAt = bestKnownPositionMs()
        streamLoadJob?.cancel()
        skipEnrichmentJob?.cancel()
        errorMessage = null
        isSessionExpiredError = false
        isBuffering = true
        hasPreparedCurrentStream = false
        pendingSeekMs = resumeAt
        awaitingInitialSeek = resumeAt > 5_000L
        initialSeekRetried = false
        initialSeekWaitTicks = 0
        activeSkipSegment = null
        player.stop()
        player.clearMediaItems()
        hudBanner = "Switching anime source…"

        val excluded = animeFailedProviders.toList()
        streamLoadJob = lifecycleScope.launch {
            streamRequestGuard.execute(
                token = requestToken,
                currentContentId = { currentContentId },
                block = { app.api.recoverStream(Ott.ANIME, capturedContentId, excluded) },
                onSuccess = { fallbackStream ->
                    applyResolvedStream(capturedContentId, fallbackStream)
                },
                onFailure = { err ->
                    animeAudioSwitchTracker.onPlaybackFailed(capturedContentId)
                    isBuffering = false
                    isSessionExpiredError = false
                    errorMessage = err.message ?: "No working anime sources available for this episode."
                },
            )
        }
        return true
    }

    private fun changeSubtitleOffset(offsetMs: Long) {
        subtitleOffsetMs = offsetMs.coerceIn(-WebVttParser.MAX_OFFSET_MS, WebVttParser.MAX_OFFSET_MS)
        app.prefs.setSubtitleOffsetMs(ott, titleId, subtitleOffsetMs, owner.profileId)
    }

    private fun loadExternalSubtitleTrack(track: ExternalSubtitleTrack?, savePreference: Boolean) {
        selectedSubTrack = track
        activeCues = emptyList()
        loadedSubCues = emptyList()
        if (track == null) {
            if (savePreference) app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleLang = "off") }
            return
        }
        if (savePreference) {
            val norm = TrackLogic.normalizeLangCode(track.lang).ifEmpty { track.label }
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(subtitleLang = norm) }
        }
        val capturedTrackId = track.id
        val capturedContentId = currentContentId
        val cfg = app.prefs.currentApiConfig()
        lifecycleScope.launch {
            val cues = if (track.playlistUrl.startsWith("local://")) {
                withContext(Dispatchers.IO) {
                    val file = File(track.playlistUrl.removePrefix("local://"))
                    runCatching {
                        if (file.exists()) WebVttParser.parseVtt(file.readText()) else emptyList()
                    }.getOrDefault(emptyList())
                }
            } else {
                subtitleFetcher.fetchCues(
                    track = track,
                    referer = currentStreamReferer.ifEmpty { if (ott == Ott.ANIME) "" else cfg.streamReferer },
                    userAgent = currentStreamUserAgent.ifBlank { cfg.userAgent },
                    headers = currentStreamHeaders,
                )
            }
            if (capturedContentId == currentContentId && selectedSubTrack?.id == capturedTrackId) {
                loadedSubCues = cues
                activeCues = WebVttParser.activeCuesAt(cues, player.currentPosition, subtitleOffsetMs + WebVttParser.sourceOffsetMs(ott))
            }
        }
    }

    private fun playEpisode(ep: EpisodeItem) {
        if (ep.id == currentContentId) return
        persistProgressNow(force = true)
        currentContentId = ep.id
        currentEpisodeNum = ep.num
        currentEpisodeTitle = ep.title
        currentStillUrl = ep.still
        durationMs = 0L
        bufferedMs = 0L
        resetKnownPosition(ep.id, 0L)
        syncIntentExtras(0L)
        ensureQueueLoaded()
        loadCurrentStream(0L)
    }

    private fun playNextEpisode() {
        nextEpisode()?.let { playEpisode(it) }
    }

    private fun openOtpPrompt() {
        showOtpSheet = true
        otpError = null
        loadOtpImage()
    }

    private fun loadOtpImage() {
        otpLoadingImage = true
        lifecycleScope.launch {
            runCatching { app.api.loginImage() }
                .onSuccess { otpImageUrl = it }
                .onFailure { otpError = friendlyErrorMessage(it.message, "Couldn't load the verification picture. Try again.") }
            otpLoadingImage = false
        }
    }

    private fun submitOtp(code: String) {
        otpSubmitting = true
        otpError = null
        lifecycleScope.launch {
            runCatching { app.api.login(code) }
                .onSuccess { tok ->
                    app.prefs.saveToken(tok)
                    app.downloads.onTokenRefreshed()
                    app.cast.onMobileTokenUpdated()
                    showOtpSheet = false
                    tokenRetryCount = 0
                    isSessionExpiredError = false
                    loadCurrentStream(bestKnownPositionMs())
                }
                .onFailure { err ->
                    otpError = friendlyErrorMessage(err.message, "That code didn't work. Try again.")
                }
            otpSubmitting = false
        }
    }

    private fun startProgressLoop() {
        lifecycleScope.launch {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                var ticks = 0
                while (isActive) {
                    val state = player.playbackState
                    val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: 0L
                    isPlaying = player.isPlaying

                    if (state == Player.STATE_IDLE) {
                        delay(150L)
                        continue
                    }

                    val rawPos = player.currentPosition.coerceAtLeast(0L)
                    if (awaitingInitialSeek && pendingSeekMs > 5_000L) {
                        val shortVideo = dur in 1L..5_000L
                        val seekSettled = rawPos >= 2_000L || shortVideo
                        if (state == Player.STATE_READY && !seekSettled) {
                            initialSeekWaitTicks++
                        }
                        if (seekSettled || (state == Player.STATE_READY && initialSeekRetried && initialSeekWaitTicks >= 20)) {
                            awaitingInitialSeek = false
                            if (state == Player.STATE_READY && !hasPreparedCurrentStream) {
                                hasPreparedCurrentStream = true
                                positionMs = rawPos
                                recordKnownPosition(rawPos)
                                if (dur > 0L) durationMs = dur
                                persistProgressNow(force = true)
                            }
                        } else {
                            if (dur > 0L) durationMs = dur
                            delay(150L)
                            continue
                        }
                    }

                    if (!hasPreparedCurrentStream) {
                        if (dur > 0L) durationMs = dur
                        delay(150L)
                        continue
                    }

                    stepDownAfterStall()
                    if (!hasPreparedCurrentStream) continue

                    positionMs = rawPos
                    if (!isUserScrubbing) {
                        recordKnownPosition(rawPos)
                    }
                    bufferedMs = player.bufferedPosition.coerceAtLeast(0L)
                    if (dur > 0L) durationMs = dur

                    // Sync direct WebVTT subtitle cues every 150ms (zero seek drift, works after any seek)
                    val cues = loadedSubCues
                    activeCues = if (selectedSubTrack != null && cues.isNotEmpty()) {
                        WebVttParser.activeCuesAt(cues, rawPos, subtitleOffsetMs + WebVttParser.sourceOffsetMs(ott))
                    } else {
                        emptyList()
                    }

                    // Intro / outro skip evaluation (only when not actively scrubbing)
                    if (segmentSkipper.hasRanges() && dur > 0L && !isUserScrubbing) {
                        val prompt = segmentSkipper.activePrompt(rawPos, dur)
                        activeSkipSegment = prompt
                        if (prompt != null && player.isPlaying && segmentSkipper.shouldAutoSkip(prompt)) {
                            skipActiveSegment()
                        }
                    } else if (activeSkipSegment != null) {
                        activeSkipSegment = null
                    }

                    // Guard against NetMirror's understated #EXTINF duration causing 60s Media3 hang.
                    if (player.isPlaying && dur > 0L && rawPos >= dur) {
                        player.playWhenReady = false
                        handlePlaybackEnded()
                    }

                    // About once a second: findCompleted touches storage.
                    if (ticks % 7 == 0) updateNextPreload()

                    // Auto-next episode countdown in final 10 seconds
                    val hasNext = nextEpisode() != null
                    if (hasNext && app.prefs.currentTrackPrefs().autoNext && dur > 30_000L && !countdownCancelled) {
                        val remSec = ((dur - rawPos) / 1000L).toInt()
                        if (remSec in 1..10 && player.isPlaying) {
                            countdownSeconds = remSec
                        } else if (remSec > 10) {
                            countdownSeconds = 0
                        }
                    }

                    ticks++
                    if (ticks % 13 == 0 && !isUserScrubbing && hasPreparedCurrentStream && dur > 0L) {
                        persistProgressNow()
                    }
                    delay(150L)
                }
            }
        }
    }

    private fun handlePlaybackEnded() {
        if (endedReported) return
        endedReported = true
        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: durationMs
        persistProgressNow(overridePosMs = dur.takeIf { it > 0L }, force = true)
        app.downloads.onContentWatchedCompleted(ott, currentContentId)
        app.prefs.recordCompletedPlayback()
        val next = nextEpisode()
        val canPlayNext = next != null && (
            app.downloads.isOnline.value || app.downloads.findCompleted(ott, next.id) != null
            )
        if (canPlayNext && app.prefs.currentTrackPrefs().autoNext && !countdownCancelled) {
            playNextEpisode()
        }
    }

    private fun seekToAndPersist(targetMs: Long) {
        val maxDur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: durationMs
        val clamped = targetMs.coerceIn(0L, maxDur.takeIf { it > 0L } ?: Long.MAX_VALUE)
        awaitingInitialSeek = false
        pendingSeekMs = clamped
        segmentSkipper.manualSeek(clamped)
        player.seekTo(clamped)
        positionMs = clamped
        recordKnownPosition(clamped)
        if (hasPreparedCurrentStream || maxDur > 0L) {
            persistProgressNow(overridePosMs = clamped, force = true)
        }
    }

    private fun persistProgressNow(overridePosMs: Long? = null, force: Boolean = false) {
        if (titleId.isEmpty() || currentContentId.isEmpty()) return
        // Avoid overwriting saved progress with 0ms if the user backs out before the stream finishes preparing or seeking.
        if (overridePosMs == null && (!hasPreparedCurrentStream || awaitingInitialSeek)) return

        val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: durationMs
        val rawPos = overridePosMs ?: bestKnownPositionMs()
        val pos = rawPos.coerceAtLeast(0L).let { p ->
            if (dur > 0L) p.coerceAtMost(dur) else p
        }
        if (dur <= 0L && pos <= 1_000L) return

        if (!force && lastSavedContentId == currentContentId && kotlin.math.abs(pos - lastSavedPosMs) < 500L) {
            return
        }
        lastSavedContentId = currentContentId
        lastSavedPosMs = pos
        syncIntentExtras(pos)

        val nextRef = nextEpisode()?.let { ep ->
            NextEpisodeRef(
                contentId = ep.id,
                seasonId = seasonId,
                seasonNum = seasonNum,
                episodeNum = ep.num,
                episodeTitle = ep.title,
                stillUrl = ep.still,
            )
        }

        app.local.recordProgressAsync(
            owner = owner,
            ott = ott,
            titleId = titleId,
            title = titleName,
            isSeries = isSeries,
            poster = poster,
            backdrop = backdrop,
            contentId = currentContentId,
            seasonId = seasonId,
            seasonNum = seasonNum,
            episodeNum = currentEpisodeNum,
            episodeTitle = currentEpisodeTitle,
            stillUrl = currentStillUrl,
            positionMs = pos,
            durationMs = dur,
            nextEpisode = nextRef,
        )
    }

    /**
     * Applies saved track preferences with normalized cross-OTT language matching
     * (so "en" matches Netflix's "en" AND Prime's "en-us.[CC]") and tier-normalized
     * video quality overrides (so 1080p matches both 1920x1080 and 1920x816 cinema streams).
     */
    private fun applySavedTrackPrefs(tracks: Tracks = player.currentTracks) {
        if (tracks.groups.isEmpty()) return
        val hasAudioGroups = tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }
        val hasVideoGroups = tracks.groups.any { it.type == C.TRACK_TYPE_VIDEO }
        val needAudio = !appliedAudioPref && hasAudioGroups
        val needVideo = !appliedVideoPref && hasVideoGroups
        if (!needAudio && !needVideo) return

        val prefs = app.prefs.currentTrackPrefs()
        val builder = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)

        if (needAudio) {
            appliedAudioPref = true
            builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            prefs.preferredAudio?.let { prefAudio ->
                val matched = findFirstMatchingTrack(tracks, C.TRACK_TYPE_AUDIO, prefAudio)
                if (matched != null) {
                    builder.setOverrideForType(TrackSelectionOverride(matched.first, matched.second))
                } else {
                    builder.setPreferredAudioLanguage(prefAudio)
                }
            }
        }

        if (needVideo) {
            appliedVideoPref = true
            builder.clearOverridesOfType(C.TRACK_TYPE_VIDEO)
                .clearVideoSizeConstraints()
                .setMinVideoSize(0, 0)
            val fixedH = prefs.fixedHeight
            if (fixedH != null && !isPlayingOffline) {
                val options = TrackLogic.buildVideoQualityOptions(extractVideoCandidates(tracks))
                val picked = TrackLogic.pickVideoTrackForPreference(options, fixedH)
                val group = picked?.let { tracks.groups.getOrNull(it.groupIndex) }
                if (picked != null && group != null && group.type == C.TRACK_TYPE_VIDEO && picked.trackIndex in 0 until group.length) {
                    builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, picked.trackIndex))
                }
            }
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun findFirstMatchingTrack(
        tracks: Tracks,
        trackType: Int,
        preferred: String,
    ): Pair<androidx.media3.common.TrackGroup, Int>? {
        for (g in tracks.groups) {
            if (g.type != trackType) continue
            for (ti in 0 until g.length) {
                if (!g.isTrackSupported(ti, /* allowExceedsCapabilities = */ true)) continue
                val f = g.getTrackFormat(ti)
                if (TrackLogic.matchesLanguage(f.language, f.label, preferred)) {
                    return g.mediaTrackGroup to ti
                }
            }
        }
        return null
    }

    private fun extractVideoCandidates(tracks: Tracks): List<VideoTrackCandidate> {
        val out = mutableListOf<VideoTrackCandidate>()
        tracks.groups.forEachIndexed { gi, g ->
            if (g.type != C.TRACK_TYPE_VIDEO) return@forEachIndexed
            for (ti in 0 until g.length) {
                val f = g.getTrackFormat(ti)
                val bitrate = when {
                    f.bitrate > 0 -> f.bitrate
                    f.peakBitrate > 0 -> f.peakBitrate
                    f.averageBitrate > 0 -> f.averageBitrate
                    else -> 0
                }
                out.add(
                    VideoTrackCandidate(
                        groupIndex = gi,
                        trackIndex = ti,
                        width = f.width,
                        height = f.height,
                        bitrate = bitrate,
                        supported = g.isTrackSupported(ti, /* allowExceedsCapabilities = */ true),
                    ),
                )
            }
        }
        return out
    }

    private fun findActiveVideoOverride(tracks: Tracks): Pair<Int, Int>? {
        val overrides = player.trackSelectionParameters.overrides
        tracks.groups.forEachIndexed { gi, g ->
            if (g.type != C.TRACK_TYPE_VIDEO) return@forEachIndexed
            val ov = overrides[g.mediaTrackGroup] ?: return@forEachIndexed
            val ti = ov.trackIndices.firstOrNull() ?: return@forEachIndexed
            if (ti in 0 until g.length) return gi to ti
        }
        return null
    }

    private fun refreshTracksState(tracks: Tracks = player.currentTracks) {
        val audio = mutableListOf<TrackOption>()
        val params = player.trackSelectionParameters
        val activeVideoOverride = findActiveVideoOverride(tracks)

        tracks.groups.forEachIndexed { gi, g ->
            if (g.type != C.TRACK_TYPE_AUDIO) return@forEachIndexed
            val audioOverride = params.overrides[g.mediaTrackGroup]
            for (ti in 0 until g.length) {
                if (!g.isTrackSupported(ti, /* allowExceedsCapabilities = */ true)) continue
                val f = g.getTrackFormat(ti)
                val isSelected = if (audioOverride != null) {
                    ti in audioOverride.trackIndices
                } else {
                    g.isTrackSelected(ti)
                }
                audio.add(
                    TrackOption(
                        groupIndex = gi,
                        trackIndex = ti,
                        label = TrackLogic.cleanTrackLabel(f.label, f.language),
                        lang = f.language.orEmpty(),
                        selected = isSelected,
                    ),
                )
            }
        }

        val files = currentStream?.takeIf { FixedQuality.hasChoices(it) && !isPlayingOffline }
        val videoOptions = files?.let { FixedQuality.options(it, autoFileQuality) }
            ?: TrackLogic.buildVideoQualityOptions(
                candidates = extractVideoCandidates(tracks),
                overriddenTrack = activeVideoOverride,
            )
        val formatHeight = player.videoFormat?.let { vf ->
            TrackLogic.effectiveQualityHeight(vf.width, vf.height)
        } ?: 0
        val selectedOptionHeight = videoOptions.firstOrNull { it.selected }?.height ?: 0
        val activeHeight = when {
            selectedOptionHeight > 0 -> selectedOptionHeight
            liveVideoHeight > 0 -> liveVideoHeight
            formatHeight > 0 -> formatHeight
            else -> videoOptions.firstOrNull()?.height ?: 0
        }

        tracksState = PlayerTracksState(
            audio = audio,
            video = videoOptions,
            autoQuality = if (files != null) autoFileQuality else activeVideoOverride == null,
            activeVideoHeight = activeHeight,
        )
    }

    private fun selectAudioTrack(option: TrackOption) {
        appliedAudioPref = true
        val group = player.currentTracks.groups.getOrNull(option.groupIndex)
        if (group == null || group.type != C.TRACK_TYPE_AUDIO || option.trackIndex !in 0 until group.length) return
        val params = player.trackSelectionParameters.buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        player.trackSelectionParameters = params
        val norm = TrackLogic.normalizeLangCode(option.lang).ifEmpty { option.label }
        app.prefs.updateTrackPrefs(owner.profileId) { it.copy(audioLang = norm) }
        refreshTracksState()
    }

    private fun selectVideoQuality(option: VideoQualityOption?) {
        appliedVideoPref = true
        val files = currentStream?.takeIf { FixedQuality.hasChoices(it) && !isPlayingOffline }
        if (files != null) {
            autoFileQuality = option == null
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = option?.height ?: 0) }
            hudBanner = "Quality · ${option?.label ?: "Auto"}"
            if (option != null) switchQualityFile(files.withVariantFor(option.height))
            refreshTracksState()
            return
        }
        val builder = player.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_VIDEO)
            .clearVideoSizeConstraints()
            .setMinVideoSize(0, 0)
        if (option == null) {
            app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = 0) }
            hudBanner = "Quality · Auto"
        } else {
            val group = player.currentTracks.groups.getOrNull(option.groupIndex)
            if (group == null || group.type != C.TRACK_TYPE_VIDEO || option.trackIndex !in 0 until group.length) {
                return
            }
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            if (option.height > 0) {
                app.prefs.updateTrackPrefs(owner.profileId) { it.copy(maxHeight = option.height) }
            }
            hudBanner = "Quality · ${option.label}"
        }
        player.trackSelectionParameters = builder.build()
        refreshTracksState()
    }

    private fun setSpeed(speed: Float) {
        playbackSpeed = speed
        if (!boost2xActive) {
            player.playbackParameters = PlaybackParameters(speed)
        }
        app.prefs.updateTrackPrefs(owner.profileId) { it.copy(playbackSpeed = speed) }
    }

    private fun setHold2x(enabled: Boolean) {
        if (boost2xActive == enabled) return
        boost2xActive = enabled
        player.playbackParameters = PlaybackParameters(if (enabled) 2.0f else playbackSpeed)
    }

    private fun buildCurrentPlayRequestForCast(): PlayRequest = PlayRequest(
        ott = ott,
        titleId = titleId,
        title = titleName,
        isSeries = isSeries,
        poster = poster,
        backdrop = backdrop,
        contentId = currentContentId,
        seasonId = seasonId,
        seasonNum = seasonNum,
        episodeNum = currentEpisodeNum,
        episodeTitle = currentEpisodeTitle,
        stillUrl = currentStillUrl.ifBlank { backdrop },
        startPositionMs = bestKnownPositionMs(),
    )

    private fun handleInPlayerCastClick() {
        persistProgressNow(force = true)
        if (isPlayingOffline && !app.downloads.isOnline.value) {
            Toast.makeText(
                this,
                "Connect to Wi-Fi to cast this title to Mirror TV",
                Toast.LENGTH_LONG,
            ).show()
            return
        }
        val req = buildCurrentPlayRequestForCast()
        val tv = app.cast.activeTv.value
        if (tv == null) {
            player.pause()
            castHandoffError = null
            pendingCastHandoff = req
            showCastSheet = true
            return
        }
        player.pause()
        lifecycleScope.launch {
            app.cast.castPlay(req)
                .onSuccess {
                    castHandoffError = null
                    Toast.makeText(
                        this@PlayerActivity,
                        "Handed off to ${tv.name}",
                        Toast.LENGTH_SHORT,
                    ).show()
                    finish()
                }
                .onFailure { err ->
                    val msg = err.message ?: "Could not reach ${tv.name}"
                    Toast.makeText(this@PlayerActivity, msg, Toast.LENGTH_LONG).show()
                    castHandoffError = msg
                    pendingCastHandoff = req
                    showCastSheet = true
                }
        }
    }

    private fun enterPip() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val params = PictureInPictureParams.Builder()
                .setAspectRatio(Rational(16, 9))
                .build()
            if (isFinishing || isDestroyed || isInPictureInPictureMode) return
            try {
                enterPictureInPictureMode(params)
            } catch (error: IllegalStateException) {
                Log.w("MirrorPlayer", "Picture-in-picture unavailable")
            }
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            isBuffering = playbackState == Player.STATE_BUFFERING
            if (playbackState == Player.STATE_READY) {
                errorMessage = null
                isSessionExpiredError = false
                tokenRetryCount = 0
                if (ott == Ott.ANIME) {
                    animeAudioSwitchTracker.onPlaybackReady(currentContentId, animePrefs)
                }
                val currentPos = player.currentPosition.coerceAtLeast(0L)
                val dur = player.duration.takeIf { it != C.TIME_UNSET && it > 0L } ?: durationMs
                if (dur > 0L) {
                    durationMs = dur
                    maybeEnrichSkipTimes(dur)
                }
                if (awaitingInitialSeek && pendingSeekMs > 5_000L && currentPos < 2_000L && (dur <= 0L || dur > 5_000L)) {
                    if (!initialSeekRetried) {
                        initialSeekRetried = true
                        player.seekTo(pendingSeekMs)
                    }
                    return
                }
                awaitingInitialSeek = false
                if (!hasPreparedCurrentStream) {
                    hasPreparedCurrentStream = true
                    positionMs = currentPos
                    recordKnownPosition(currentPos)
                    if (dur > 0L) durationMs = dur
                    persistProgressNow(force = true)
                }
            } else if (playbackState == Player.STATE_ENDED) {
                handlePlaybackEnded()
            }
        }

        override fun onIsPlayingChanged(playing: Boolean) {
            isPlaying = playing
            if (!playing && hasPreparedCurrentStream && !awaitingInitialSeek && !isUserScrubbing) {
                persistProgressNow(force = true)
            }
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            if (reason == Player.DISCONTINUITY_REASON_SEEK) stallTracker.onSeek()
        }

        override fun onTracksChanged(tracks: Tracks) {
            applySavedTrackPrefs(tracks)
            refreshTracksState(tracks)
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val h = TrackLogic.effectiveQualityHeight(videoSize.width, videoSize.height)
            if (h > 0 && h != liveVideoHeight) {
                liveVideoHeight = h
                refreshTracksState()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            bypassAnimeCache = true
            if (ott == Ott.ANIME && !isPlayingOffline) {
                if (tryRecoverAnimeStream()) return
                animeAudioSwitchTracker.onPlaybackFailed(currentContentId)
                isBuffering = false
                isSessionExpiredError = false
                errorMessage = error.message ?: "Anime playback error (${error.errorCodeName})"
                return
            }
            if (isPlayingOffline) {
                if (ott == Ott.ANIME) {
                    animeAudioSwitchTracker.onPlaybackFailed(currentContentId)
                }
                isBuffering = false
                isSessionExpiredError = false
                errorMessage = error.message ?: "Offline playback error (${error.errorCodeName})"
                return
            }
            var httpCode = 0
            var cause: Throwable? = error
            while (cause != null) {
                if (cause is HttpDataSource.InvalidResponseCodeException) {
                    httpCode = cause.responseCode
                    break
                }
                cause = cause.cause
            }

            val now = System.currentTimeMillis()
            if ((httpCode == 403 || httpCode == 410) && tokenRetryCount < 2 && (now - lastTokenRefreshAtMs) > 4_000L) {
                tokenRetryCount++
                lastTokenRefreshAtMs = now
                val resumeAt = bestKnownPositionMs()
                hudBanner = "Refreshing stream…"
                loadCurrentStream(resumeAt, isRecovery = true)
                return
            }

            isBuffering = false
            if (httpCode == 403 || httpCode == 410) {
                isSessionExpiredError = true
                errorMessage = "Verification needed to resume where you left off."
                if (!isInPip && !showOtpSheet) {
                    openOtpPrompt()
                }
            } else {
                isSessionExpiredError = false
                errorMessage = if (httpCode > 0) {
                    "Stream returned HTTP $httpCode"
                } else {
                    error.message ?: "Playback error (${error.errorCodeName})"
                }
            }
        }
    }

    @kotlin.OptIn(ExperimentalLayoutApi::class)
    @Composable
    private fun PlayerScreenContent() {
        val trackPrefs by app.prefs.trackPrefs.collectAsState()
        val activeTv by app.cast.activeTv.collectAsState()
        val tvReachable by app.cast.reachable.collectAsState()
        val isTvConnected = activeTv != null && tvReachable

        var controlsVisible by remember { mutableStateOf(true) }
        var locked by remember { mutableStateOf(false) }
        var openPanel by remember { mutableStateOf(SidePanel.NONE) }
        var tracksTab by remember { mutableIntStateOf(0) }
        var showRemainingTime by remember { mutableStateOf(false) }
        val talkBackEnabled = rememberTalkBackEnabled()
        val animationsEnabled = rememberAnimationsEnabled()

        // N2: Close open side panel on Back instead of leaving the player.
        BackHandler(enabled = openPanel != SidePanel.NONE) {
            openPanel = SidePanel.NONE
        }

        // Gesture HUD states
        var gestureHudVisible by remember { mutableStateOf(false) }
        var gestureHudKind by remember { mutableStateOf("brightness") } // "brightness" | "volume"
        var gestureHudValue by remember { mutableFloatStateOf(0.5f) }

        // Accumulative double-tap seek state (-10s, -20s, -30s...)
        var seekAccumSec by remember { mutableIntStateOf(0) }
        var seekAccumLeft by remember { mutableStateOf(false) }
        var seekFlashNonce by remember { mutableIntStateOf(0) }

        var isScrubbing by remember { mutableStateOf(false) }
        var scrubStartMs by remember { mutableLongStateOf(0L) }
        var scrubMs by remember { mutableLongStateOf(0L) }

        // N4: Auto-hide controls after 4s while playing, unless TalkBack is enabled
        LaunchedEffect(controlsVisible, isPlaying, locked, isScrubbing, openPanel, talkBackEnabled) {
            if (controlsVisible && isPlaying && !isScrubbing && openPanel == SidePanel.NONE && !talkBackEnabled) {
                delay(4000L)
                controlsVisible = false
            }
        }

        // Reset accumulative double-tap seek indicator after 800ms of inactivity
        LaunchedEffect(seekFlashNonce) {
            if (seekFlashNonce > 0) {
                delay(800L)
                seekAccumSec = 0
            }
        }

        LaunchedEffect(hudBanner) {
            if (hudBanner != null) {
                delay(1800L)
                hudBanner = null
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            // Media3 Video Surface (native SubtitleView hidden — rendered cleanly by CinemaSubtitleOverlay)
            AndroidView(
                factory = { ctx ->
                    PlayerView(ctx).apply {
                        useController = false
                        keepScreenOn = true
                        subtitleView?.visibility = View.GONE
                        this.player = this@PlayerActivity.player
                    }
                },
                update = { view ->
                    view.resizeMode = resizeChoice.mode
                },
                modifier = Modifier.fillMaxSize(),
            )

            // Cinema Compose Subtitle Layer — lifts smoothly above controls when visible
            val previewStyle = openPanel == SidePanel.TRACKS && tracksTab == 3
            if (!isInPip && selectedSubTrack != null && !previewStyle) {
                // A height the viewer picked can go right to the edge of the picture.
                val edge = if (trackPrefs.customSubtitleHeightPercent != null) 4.dp else 26.dp
                val subBottomPadding by animateDpAsState(
                    targetValue = if (controlsVisible && !locked && openPanel == SidePanel.NONE) 118.dp else edge,
                    animationSpec = tween(if (animationsEnabled) 220 else 0),
                    label = "subtitleLift",
                )
                CinemaSubtitleOverlay(
                    cues = activeCues,
                    prefs = trackPrefs,
                    modifier = Modifier
                        .align(trackPrefs.subtitleAlignment())
                        .padding(horizontal = 48.dp)
                        .padding(
                            top = if (controlsVisible && !locked && openPanel == SidePanel.NONE) 80.dp else edge,
                            bottom = subBottomPadding,
                        ),
                )
            }

            // Gesture Layer (disabled in PiP and when a side panel is open)
            if (!isInPip && openPanel == SidePanel.NONE) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // Tap, Accumulative Double-Tap Seek, Long-Press 2x Speed
                        .pointerInput(locked) {
                            detectTapGestures(
                                onTap = {
                                    controlsVisible = !controlsVisible
                                },
                                onDoubleTap = { offset ->
                                    if (locked) return@detectTapGestures
                                    val isLeft = offset.x < size.width / 2f
                                    val delta = if (isLeft) -10_000L else 10_000L
                                    val target = (player.currentPosition + delta)
                                        .coerceIn(0L, durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
                                    seekToAndPersist(target)
                                    if (seekAccumLeft == isLeft && seekAccumSec != 0) {
                                        seekAccumSec += 10
                                    } else {
                                        seekAccumLeft = isLeft
                                        seekAccumSec = 10
                                    }
                                    seekFlashNonce++
                                },
                                onLongPress = {
                                    if (!locked && player.isPlaying) {
                                        setHold2x(true)
                                    }
                                },
                                onPress = {
                                    tryAwaitRelease()
                                    if (boost2xActive) setHold2x(false)
                                },
                            )
                        }
                        // Vertical drag: left = brightness, right = volume
                        .pointerInput(locked) {
                            var startIsLeft = true
                            var currentFrac = 0.5f
                            detectVerticalDragGestures(
                                onDragStart = { start ->
                                    if (locked) return@detectVerticalDragGestures
                                    startIsLeft = start.x < size.width / 2f
                                    currentFrac = if (startIsLeft) {
                                        val b = window.attributes.screenBrightness
                                        if (b < 0f) 0.5f else b
                                    } else {
                                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / maxVol
                                    }
                                },
                                onDragEnd = { gestureHudVisible = false },
                                onDragCancel = { gestureHudVisible = false },
                                onVerticalDrag = { _, dragAmount ->
                                    if (locked) return@detectVerticalDragGestures
                                    val delta = -dragAmount / (size.height * 0.6f)
                                    currentFrac = (currentFrac + delta).coerceIn(0f, 1f)
                                    if (startIsLeft) {
                                        val lp = window.attributes
                                        lp.screenBrightness = currentFrac.coerceIn(0.02f, 1f)
                                        window.attributes = lp
                                        gestureHudKind = "brightness"
                                        gestureHudValue = currentFrac
                                        gestureHudVisible = true
                                    } else {
                                        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                        audioManager.setStreamVolume(
                                            AudioManager.STREAM_MUSIC,
                                            (currentFrac * maxVol).roundToInt().coerceIn(0, maxVol),
                                            0,
                                        )
                                        gestureHudKind = "volume"
                                        gestureHudValue = currentFrac
                                        gestureHudVisible = true
                                    }
                                },
                            )
                        }
                        // Pinch-to-zoom cycles Fit / Zoom / Fill
                        .pointerInput(locked) {
                            awaitEachGesture {
                                awaitFirstDown(requireUnconsumed = false)
                                var cumulativeZoom = 1f
                                var triggered = false
                                do {
                                    val event = awaitPointerEvent()
                                    if (!locked && event.changes.size >= 2) {
                                        val zoom = event.calculateZoom()
                                        cumulativeZoom *= zoom
                                        if (!triggered && (cumulativeZoom > 1.22f || cumulativeZoom < 0.82f)) {
                                            triggered = true
                                            resizeChoice = resizeChoice.next()
                                            hudBanner = "Aspect · ${resizeChoice.label}"
                                        }
                                    }
                                } while (event.changes.any { it.pressed })
                            }
                        },
                )
            }

            // Center buffering spinner
            if (isBuffering && errorMessage == null && !isInPip) {
                CircularProgressIndicator(
                    color = MirrorColors.TextPrimary,
                    strokeWidth = 2.5.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(36.dp),
                )
            }

            // Hold-for-2x subtle amber pill at top center
            AnimatedVisibility(
                visible = boost2xActive && !isInPip,
                enter = fadeIn(tween(if (animationsEnabled) 120 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 120 else 0)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp),
            ) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xD8111116))
                        .border(0.75.dp, MirrorColors.Accent.copy(alpha = 0.6f), RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "2x",
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                            color = MirrorColors.Accent,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    Icon(
                        imageVector = Icons.Rounded.FastForward,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }

            // Accumulative double-tap seek feedback
            AnimatedVisibility(
                visible = seekAccumSec > 0 && !isInPip,
                enter = fadeIn(tween(if (animationsEnabled) 100 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 180 else 0)),
                modifier = Modifier
                    .align(if (seekAccumLeft) Alignment.CenterStart else Alignment.CenterEnd)
                    .padding(horizontal = 56.dp),
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(16.dp))
                        .background(Color(0xBB0B0B0D))
                        .border(0.5.dp, Color(0x33FFFFFF), RoundedCornerShape(16.dp))
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Icon(
                        imageVector = if (seekAccumLeft) Icons.Rounded.Replay10 else Icons.Rounded.Forward10,
                        contentDescription = null,
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(24.dp),
                    )
                    Text(
                        text = if (seekAccumLeft) "−${seekAccumSec}s" else "+${seekAccumSec}s",
                        style = MaterialTheme.typography.labelLarge.merge(TabularNumberStyle),
                    )
                }
            }

            // Side vertical capsule HUD rendered on the opposite side of the active gesture:
            // Left-side Brightness gesture -> Right HUD; Right-side Volume gesture -> Left HUD.
            val hudOnRight = gestureHudKind == "brightness"
            AnimatedVisibility(
                visible = gestureHudVisible && !isInPip,
                enter = fadeIn(tween(if (animationsEnabled) 100 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 180 else 0)),
                modifier = Modifier
                    .align(if (hudOnRight) Alignment.CenterEnd else Alignment.CenterStart)
                    .windowInsetsPadding(
                        WindowInsets.displayCutout.only(
                            if (hudOnRight) WindowInsetsSides.End else WindowInsetsSides.Start,
                        ),
                    )
                    .padding(horizontal = 24.dp),
            ) {
                Column(
                    modifier = Modifier
                        .clip(RoundedCornerShape(18.dp))
                        .background(Color(0xCC0B0B0D))
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(18.dp))
                        .padding(horizontal = 12.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = if (gestureHudKind == "brightness") Icons.Rounded.Brightness6 else Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = null,
                        tint = MirrorColors.TextPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Box(
                        modifier = Modifier
                            .width(4.dp)
                            .height(96.dp)
                            .clip(CircleShape)
                            .background(MirrorColors.Surface3),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .fillMaxHeight(gestureHudValue.coerceIn(0.02f, 1f))
                                .clip(CircleShape)
                                .background(MirrorColors.Accent),
                        )
                    }
                    Text(
                        text = "${(gestureHudValue * 100).roundToInt()}",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextPrimary,
                        ),
                    )
                }
            }

            // Subtle top status banner (Aspect / Refreshing)
            AnimatedVisibility(
                visible = hudBanner != null && !isInPip && !boost2xActive,
                enter = fadeIn(tween(if (animationsEnabled) 120 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 180 else 0)),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 24.dp),
            ) {
                Text(
                    text = hudBanner.orEmpty(),
                    style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
                    modifier = Modifier
                        .clip(RoundedCornerShape(20.dp))
                        .background(Color(0xCC0B0B0D))
                        .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(20.dp))
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                )
            }

            // Main Controls Overlay
            AnimatedVisibility(
                visible = controlsVisible && !isInPip && errorMessage == null && openPanel == SidePanel.NONE,
                enter = fadeIn(tween(if (animationsEnabled) 180 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 140 else 0)),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (locked) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .displayCutoutPadding(),
                    ) {
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(20.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(Color(0xCC131317))
                                .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                                .clickable { locked = false }
                                .padding(horizontal = 14.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.LockOpen,
                                contentDescription = "Unlock controls",
                                tint = MirrorColors.Accent,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                "Unlock",
                                style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextPrimary),
                            )
                        }
                    }
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0x40000000)),
                    ) {
                        // Top gradient & restrained header (Orientation + Window actions only)
                        Row(
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color(0xCC0B0B0D),
                                        1f to Color.Transparent,
                                    ),
                                )
                                .displayCutoutPadding()
                                .padding(horizontal = 18.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.weight(1f),
                            ) {
                                IconButton(onClick = { finish() }) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "Close player",
                                        tint = MirrorColors.TextPrimary,
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = titleName,
                                            style = MaterialTheme.typography.titleMedium,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        if (isPlayingOffline) {
                                            Text(
                                                text = "Offline",
                                                style = MaterialTheme.typography.labelSmall.copy(
                                                    color = MirrorColors.Accent,
                                                    fontWeight = FontWeight.SemiBold,
                                                ),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(MirrorColors.AccentMuted)
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                        if (ott == Ott.ANIME) {
                                            val audioBadge = AnimeCanonicalId.audioOf(currentContentId)?.uppercase()
                                            if (audioBadge != null) {
                                                Text(
                                                    text = audioBadge,
                                                    style = MaterialTheme.typography.labelSmall.copy(
                                                        color = MirrorColors.Accent,
                                                        fontWeight = FontWeight.SemiBold,
                                                    ),
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(4.dp))
                                                        .background(MirrorColors.AccentMuted)
                                                        .clickable {
                                                            tracksTab = 0
                                                            openPanel = SidePanel.TRACKS
                                                        }
                                                        .padding(horizontal = 6.dp, vertical = 2.dp),
                                                )
                                            }
                                        }
                                        if (tracksState.activeVideoHeight > 0) {
                                            Text(
                                                text = TrackLogic.formatQualityLabel(tracksState.activeVideoHeight),
                                                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                                                    color = MirrorColors.TextSecondary,
                                                ),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .background(Color(0x991C1C22))
                                                    .then(
                                                        if (!isPlayingOffline) {
                                                            Modifier.clickable {
                                                                tracksTab = 2
                                                                openPanel = SidePanel.TRACKS
                                                            }
                                                        } else {
                                                            Modifier
                                                        },
                                                    )
                                                    .padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (isSeries && currentEpisodeNum > 0) {
                                        val sub = buildString {
                                            if (seasonNum > 0) append("S$seasonNum · ")
                                            append("E$currentEpisodeNum")
                                            if (currentEpisodeTitle.isNotEmpty()) append(" — $currentEpisodeTitle")
                                        }
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                IconButton(onClick = { handleInPlayerCastClick() }) {
                                    Icon(
                                        imageVector = if (isTvConnected) Icons.Rounded.CastConnected else Icons.Rounded.Cast,
                                        contentDescription = "Cast to Mirror TV",
                                        tint = if (isTvConnected) MirrorColors.Accent else MirrorColors.TextPrimary,
                                    )
                                }
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                    IconButton(onClick = { enterPip() }) {
                                        Icon(
                                            imageVector = Icons.Rounded.PictureInPictureAlt,
                                            contentDescription = "Picture in Picture",
                                            tint = MirrorColors.TextPrimary,
                                        )
                                    }
                                }
                                IconButton(onClick = { locked = true }) {
                                    Icon(
                                        imageVector = Icons.Rounded.Lock,
                                        contentDescription = "Lock controls",
                                        tint = MirrorColors.TextPrimary,
                                    )
                                }
                            }
                        }

                        // Center transport buttons
                        Row(
                            modifier = Modifier.align(Alignment.Center),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(44.dp),
                        ) {
                            IconButton(
                                onClick = {
                                    val target = (player.currentPosition - 10_000L).coerceAtLeast(0L)
                                    seekToAndPersist(target)
                                },
                                modifier = Modifier.size(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Replay10,
                                    contentDescription = "Rewind 10 seconds",
                                    tint = MirrorColors.TextPrimary,
                                    modifier = Modifier.size(34.dp),
                                )
                            }

                            Box(
                                modifier = Modifier
                                    .size(68.dp)
                                    .clip(CircleShape)
                                    .background(Color(0xBF131317))
                                    .border(1.dp, MirrorColors.TextPrimary.copy(alpha = 0.27f), CircleShape)
                                    .clickable {
                                        if (player.isPlaying) {
                                            persistProgressNow(force = true)
                                            player.pause()
                                        } else {
                                            player.play()
                                        }
                                    },
                                contentAlignment = Alignment.Center,
                            ) {
                                PlayPauseGlyph(
                                    playing = isPlaying,
                                    size = 38.dp,
                                    description = if (isPlaying) "Pause" else "Play",
                                )
                            }

                            IconButton(
                                onClick = {
                                    val target = (player.currentPosition + 10_000L)
                                        .coerceAtMost(durationMs.takeIf { it > 0 } ?: Long.MAX_VALUE)
                                    seekToAndPersist(target)
                                },
                                modifier = Modifier.size(54.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Forward10,
                                    contentDescription = "Forward 10 seconds",
                                    tint = MirrorColors.TextPrimary,
                                    modifier = Modifier.size(34.dp),
                                )
                            }
                        }

                        // Bottom gradient: Sleek buffered scrubber + labeled action strip
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Transparent,
                                        0.35f to Color(0xAA0B0B0D),
                                        1f to Color(0xE80B0B0D),
                                    ),
                                )
                                .displayCutoutPadding()
                                .padding(horizontal = 22.dp)
                                .padding(top = 18.dp, bottom = 14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            val displayPos = if (isScrubbing) scrubMs else positionMs

                            CinemaScrubber(
                                positionMs = displayPos,
                                bufferedMs = bufferedMs,
                                durationMs = durationMs,
                                isScrubbing = isScrubbing,
                                scrubDeltaMs = if (isScrubbing) scrubMs - scrubStartMs else 0L,
                                onScrubStart = { startFrac ->
                                    isScrubbing = true
                                    isUserScrubbing = true
                                    scrubStartMs = positionMs
                                    scrubMs = (startFrac * durationMs).toLong().coerceIn(0L, durationMs)
                                },
                                onScrubChange = { frac ->
                                    scrubMs = (frac * durationMs).toLong().coerceIn(0L, durationMs)
                                },
                                onScrubFinish = {
                                    isScrubbing = false
                                    isUserScrubbing = false
                                    seekToAndPersist(scrubMs)
                                },
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                // Left: Elapsed / Remaining-or-Total timestamps
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { showRemainingTime = !showRemainingTime }
                                        .padding(vertical = 4.dp, horizontal = 2.dp),
                                ) {
                                    Text(
                                        text = TrackLogic.formatTimeMs(displayPos),
                                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                            color = MirrorColors.TextPrimary,
                                            fontWeight = FontWeight.Medium,
                                        ),
                                    )
                                    Text(
                                        text = "/",
                                        style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                                    )
                                    val rightTime = if (showRemainingTime && durationMs > 0L) {
                                        "−${TrackLogic.formatTimeMs((durationMs - displayPos).coerceAtLeast(0L))}"
                                    } else {
                                        TrackLogic.formatTimeMs(durationMs)
                                    }
                                    Text(
                                        text = rightTime,
                                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                                            color = MirrorColors.TextSecondary,
                                        ),
                                    )
                                }

                                // Right: Clean labeled pill controls
                                Row(
                                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val subTag = selectedSubTrack?.let { tr ->
                                        val code = TrackLogic.normalizeLangCode(tr.lang)
                                        if (code.isNotEmpty()) code.uppercase() else tr.label.take(3).uppercase()
                                    }
                                    PlayerPillButton(
                                        icon = Icons.Rounded.Subtitles,
                                        label = if (subTag != null) "Subtitles · $subTag" else "Audio & subtitles",
                                        highlighted = subTag != null,
                                        onClick = {
                                            tracksTab = 0
                                            openPanel = SidePanel.TRACKS
                                        },
                                    )
                                    if (!isPlayingOffline) {
                                        val qualityPillLabel = if (tracksState.autoQuality) {
                                            if (tracksState.activeVideoHeight > 0) {
                                                "Auto · ${TrackLogic.formatQualityLabel(tracksState.activeVideoHeight)}"
                                            } else {
                                                "Auto"
                                            }
                                        } else {
                                            tracksState.video.firstOrNull { it.selected }?.label
                                                ?: if (tracksState.activeVideoHeight > 0) {
                                                    TrackLogic.formatQualityLabel(tracksState.activeVideoHeight)
                                                } else {
                                                    "Quality"
                                                }
                                        }
                                        PlayerPillButton(
                                            icon = Icons.Rounded.HighQuality,
                                            label = qualityPillLabel,
                                            highlighted = !tracksState.autoQuality,
                                            onClick = {
                                                tracksTab = 2
                                                openPanel = SidePanel.TRACKS
                                            },
                                        )
                                    }
                                    PlayerPillButton(
                                        icon = Icons.Rounded.Speed,
                                        label = if (playbackSpeed == 1.0f) "1x" else "${playbackSpeed}x",
                                        highlighted = playbackSpeed != 1.0f,
                                        onClick = { openPanel = SidePanel.SPEED },
                                    )
                                    PlayerPillButton(
                                        icon = Icons.Rounded.AspectRatio,
                                        label = resizeChoice.label,
                                        highlighted = resizeChoice != ResizeChoice.FIT,
                                        onClick = {
                                            resizeChoice = resizeChoice.next()
                                            hudBanner = "Aspect · ${resizeChoice.label}"
                                        },
                                    )
                                    if (isSeries && queue.size > 1) {
                                        PlayerPillButton(
                                            icon = Icons.AutoMirrored.Rounded.List,
                                            label = "Episodes",
                                            onClick = { openPanel = SidePanel.EPISODES },
                                        )
                                    }
                                    val nextEp = nextEpisode()
                                    if (nextEp != null) {
                                        PlayerPillButton(
                                            icon = Icons.Rounded.SkipNext,
                                            label = "Next · E${nextEp.num}",
                                            onClick = { playNextEpisode() },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Floating Skip Intro / Skip Outro pill (lifts smoothly above controls when visible)
            val skipBottomPadding by animateDpAsState(
                targetValue = if (controlsVisible && !locked && openPanel == SidePanel.NONE) 118.dp else 28.dp,
                animationSpec = tween(if (animationsEnabled) 220 else 0),
                label = "skipPillLift",
            )
            val skipKind = activeSkipSegment
            AnimatedVisibility(
                visible = skipKind != null && !isInPip && !locked && errorMessage == null && openPanel == SidePanel.NONE && countdownSeconds <= 0,
                enter = fadeIn(tween(if (animationsEnabled) 160 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 160 else 0)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Bottom))
                    .padding(end = 22.dp, bottom = skipBottomPadding),
            ) {
                if (skipKind != null) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .background(Color(0xEB131317))
                            .border(1.dp, MirrorColors.ActionPrimaryBg.copy(alpha = 0.8f), RoundedCornerShape(10.dp))
                            .clickable { skipActiveSegment() }
                            .padding(start = 14.dp, end = 6.dp, top = 7.dp, bottom = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = null,
                            tint = MirrorColors.Accent,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = skipKind.label,
                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                        )
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(CircleShape)
                                .clickable { dismissActiveSkipSegment() },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "Dismiss ${skipKind.label}",
                                tint = MirrorColors.TextSecondary,
                                modifier = Modifier.size(15.dp),
                            )
                        }
                    }
                }
            }

            // Auto-Next 10s countdown card
            val nextEp = nextEpisode()
            AnimatedVisibility(
                visible = countdownSeconds > 0 && nextEp != null && !isInPip && errorMessage == null && openPanel == SidePanel.NONE,
                enter = fadeIn(tween(if (animationsEnabled) 180 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 140 else 0)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Bottom))
                    .padding(end = 24.dp, bottom = 92.dp),
            ) {
                Column(
                    modifier = Modifier
                        .width(268.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xEA131317))
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
                        .padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Next Episode in ${countdownSeconds}s",
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.Accent,
                        ),
                    )
                    Text(
                        text = "E${nextEp?.num ?: 0} · ${nextEp?.title.orEmpty()}",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = {
                                countdownCancelled = true
                                countdownSeconds = 0
                            },
                            shape = RoundedCornerShape(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Cancel", color = MirrorColors.TextSecondary)
                        }
                        Button(
                            onClick = { playNextEpisode() },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                            modifier = Modifier.weight(1f),
                        ) {
                            Text("Play Now", color = MirrorColors.ActionPrimaryFg)
                        }
                    }
                }
            }

            // Landscape Right-Hand Slide-In Panels (Tracks+Subs, Speed, Episodes)
            AnimatedVisibility(
                visible = openPanel != SidePanel.NONE && !isInPip,
                enter = fadeIn(tween(if (animationsEnabled) 160 else 0)),
                exit = fadeOut(tween(if (animationsEnabled) 130 else 0)),
                modifier = Modifier.fillMaxSize(),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0x88000000))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { openPanel = SidePanel.NONE },
                        ),
                )
            }

            if (previewStyle && !isInPip) {
                Box(Modifier.fillMaxSize().padding(end = 320.dp).padding(20.dp)) {
                    CinemaSubtitleOverlay(
                        cues = listOf("Subtitle preview"),
                        prefs = trackPrefs,
                        modifier = Modifier.align(trackPrefs.subtitleAlignment()),
                    )
                }
            }

            AnimatedVisibility(
                visible = openPanel != SidePanel.NONE && !isInPip,
                enter = slideInHorizontally(tween(if (animationsEnabled) 200 else 0)) { it },
                exit = slideOutHorizontally(tween(if (animationsEnabled) 140 else 0)) { it },
                modifier = Modifier.align(Alignment.CenterEnd),
            ) {
                Box(
                    modifier = Modifier
                        .width(320.dp)
                        .fillMaxHeight()
                        .background(MirrorColors.Surface1)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {},
                        )
                        .drawBehind {
                            drawLine(
                                color = MirrorColors.Hairline,
                                start = Offset(0f, 0f),
                                end = Offset(0f, size.height),
                                strokeWidth = 0.75.dp.toPx(),
                            )
                        }
                        .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.End + WindowInsetsSides.Vertical)),
                ) {
                    when (openPanel) {
                        SidePanel.TRACKS -> TracksSidePanel(
                            state = tracksState,
                            subTracks = externalSubTracks,
                            selectedSub = selectedSubTrack,
                            subtitleOffsetMs = subtitleOffsetMs,
                            prefs = trackPrefs,
                            tab = tracksTab,
                            onTabChange = { tracksTab = it },
                            isOffline = isPlayingOffline,
                            isBuffering = isBuffering,
                            animeAudioCode = if (ott == Ott.ANIME) AnimeCanonicalId.audioOf(currentContentId) else null,
                            animeProviderLabel = currentProviderLabel,
                            onSwitchAnimeAudio = { code ->
                                openPanel = SidePanel.NONE
                                switchAnimeAudio(code)
                            },
                            onSelectAudio = { selectAudioTrack(it) },
                            onSelectSubtitle = { loadExternalSubtitleTrack(it, savePreference = true) },
                            onAdjustSubtitleOffset = { delta -> changeSubtitleOffset(subtitleOffsetMs + delta) },
                            onResetSubtitleOffset = { changeSubtitleOffset(0L) },
                            onSelectQuality = { selectVideoQuality(it) },
                            onAppearanceChange = { change -> app.prefs.updateTrackPrefs(owner.profileId, change) },
                            onClose = { openPanel = SidePanel.NONE },
                        )

                        SidePanel.SPEED -> SpeedSidePanel(
                            currentSpeed = playbackSpeed,
                            onSelectSpeed = { spd ->
                                setSpeed(spd)
                                openPanel = SidePanel.NONE
                            },
                            onClose = { openPanel = SidePanel.NONE },
                        )

                        SidePanel.EPISODES -> EpisodesSidePanel(
                            episodes = queue,
                            currentEpisodeId = currentContentId,
                            seasonNum = seasonNum,
                            onSelectEpisode = { ep ->
                                openPanel = SidePanel.NONE
                                playEpisode(ep)
                            },
                            onClose = { openPanel = SidePanel.NONE },
                        )

                        SidePanel.NONE -> Unit
                    }
                }
            }

            // Error Recovery Overlay
            if (errorMessage != null && !isInPip) {
                val activeAnimeAudio = if (ott == Ott.ANIME) AnimeCanonicalId.audioOf(currentContentId) else null
                val altAnimeAudio = activeAnimeAudio?.let { AnimeEpisodeUxLogic.alternateAudio(it) }
                var showDetails by remember(errorMessage) { mutableStateOf(false) }
                val rawErr = errorMessage.orEmpty()
                val friendlyErr = if (isSessionExpiredError) {
                    "Verification needed to keep streaming."
                } else {
                    friendlyErrorMessage(rawErr, "This source isn't responding. Try again.")
                }
                val hasDistinctDetail = rawErr.isNotBlank() && rawErr != friendlyErr && !isSessionExpiredError
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xDD0B0B0D)),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier
                            .widthIn(max = 460.dp)
                            .padding(32.dp),
                    ) {
                        Text(
                            if (isSessionExpiredError) "Verification needed" else "Playback interrupted",
                            style = MaterialTheme.typography.titleLarge,
                        )
                        if (activeAnimeAudio != null) {
                            Text(
                                text = "Edition · ${AnimeEpisodeUxLogic.audioLabel(activeAnimeAudio)}",
                                style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.Accent),
                            )
                        }
                        Text(
                            text = friendlyErr,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                        )
                        if (hasDistinctDetail) {
                            Text(
                                text = if (showDetails) "Hide details" else "Show details",
                                style = MaterialTheme.typography.labelMedium.copy(color = MirrorColors.TextSecondary),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(6.dp))
                                    .clickable { showDetails = !showDetails }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                            if (showDetails) {
                                Text(
                                    text = rawErr,
                                    style = MaterialTheme.typography.labelSmall.copy(color = MirrorColors.TextTertiary),
                                    textAlign = TextAlign.Center,
                                )
                            }
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            OutlinedButton(onClick = { finish() }) {
                                Text("Back", color = MirrorColors.TextPrimary)
                            }
                            if (isSessionExpiredError) {
                                OutlinedButton(onClick = { loadCurrentStream(bestKnownPositionMs()) }) {
                                    Text("Try again", color = MirrorColors.TextPrimary)
                                }
                                Button(
                                    onClick = { openOtpPrompt() },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MirrorColors.ActionPrimaryBg,
                                        contentColor = MirrorColors.ActionPrimaryFg,
                                    ),
                                ) {
                                    Text("Verify playback", color = MirrorColors.ActionPrimaryFg)
                                }
                            } else if (altAnimeAudio != null) {
                                OutlinedButton(onClick = { loadCurrentStream(bestKnownPositionMs()) }) {
                                    Text("Try again", color = MirrorColors.TextPrimary)
                                }
                                Button(
                                    onClick = { switchAnimeAudio(altAnimeAudio) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MirrorColors.ActionPrimaryBg,
                                        contentColor = MirrorColors.ActionPrimaryFg,
                                    ),
                                ) {
                                    Text(
                                        text = AnimeEpisodeUxLogic.switchToAudioActionLabel(altAnimeAudio),
                                        color = MirrorColors.ActionPrimaryFg,
                                    )
                                }
                            } else {
                                if (ott.requiresToken) {
                                    OutlinedButton(onClick = { openOtpPrompt() }) {
                                        Text("Verify playback", color = MirrorColors.Accent)
                                    }
                                }
                                Button(
                                    onClick = { loadCurrentStream(bestKnownPositionMs()) },
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = MirrorColors.ActionPrimaryBg,
                                        contentColor = MirrorColors.ActionPrimaryFg,
                                    ),
                                ) {
                                    Text("Try again", color = MirrorColors.ActionPrimaryFg)
                                }
                            }
                        }
                    }
                }
            }

            // In-player OTP Sheet
            if (showOtpSheet) {
                OtpBottomSheet(
                    imageUrl = otpImageUrl,
                    isLoadingImage = otpLoadingImage,
                    isSubmitting = otpSubmitting,
                    errorMessage = otpError,
                    onRefreshImage = { loadOtpImage() },
                    onSubmit = { submitOtp(it) },
                    onDismiss = {
                        showOtpSheet = false
                        if (!player.isPlaying && errorMessage == null) finish()
                    },
                )
            }

            // In-player Cast to Mirror TV Handoff Sheet
            if (showCastSheet) {
                CastControlBottomSheet(
                    castManager = app.cast,
                    pendingPlay = pendingCastHandoff,
                    initialErrorMessage = castHandoffError,
                    onClearInitialError = { castHandoffError = null },
                    onNeedMobileOtp = {
                        showCastSheet = false
                        openOtpPrompt()
                    },
                    onPlaySent = { tvName ->
                        showCastSheet = false
                        pendingCastHandoff = null
                        castHandoffError = null
                        Toast.makeText(
                            this@PlayerActivity,
                            "Handed off to $tvName",
                            Toast.LENGTH_SHORT,
                        ).show()
                        finish()
                    },
                    onToast = { msg ->
                        Toast.makeText(this@PlayerActivity, msg, Toast.LENGTH_SHORT).show()
                    },
                    onDismiss = {
                        showCastSheet = false
                        pendingCastHandoff = null
                        castHandoffError = null
                    },
                )
            }
        }
    }

    @Composable
    private fun CinemaScrubber(
        positionMs: Long,
        bufferedMs: Long,
        durationMs: Long,
        isScrubbing: Boolean,
        scrubDeltaMs: Long,
        onScrubStart: (Float) -> Unit,
        onScrubChange: (Float) -> Unit,
        onScrubFinish: () -> Unit,
    ) {
        val playedFrac = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val bufferedFrac = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
        val density = LocalDensity.current

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(32.dp)
                .semantics {
                    contentDescription = "Seek timeline"
                    stateDescription = if (durationMs > 0L) {
                        "${TrackLogic.formatTimeMs(positionMs)} of ${TrackLogic.formatTimeMs(durationMs)}"
                    } else {
                        TrackLogic.formatTimeMs(positionMs)
                    }
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = playedFrac,
                        range = 0f..1f,
                    )
                    if (durationMs > 0L) {
                        setProgress { target ->
                            val clamped = target.coerceIn(0f, 1f)
                            onScrubStart(clamped)
                            onScrubFinish()
                            true
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            val widthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }

            // Floating scrub preview pill above the active thumb
            if (isScrubbing && durationMs > 0L) {
                val pillHalfPx = with(density) { 64.dp.toPx() }
                val rawX = playedFrac * widthPx
                val clampedX = rawX.coerceIn(pillHalfPx, (widthPx - pillHalfPx).coerceAtLeast(pillHalfPx))
                Row(
                    modifier = Modifier
                        .offset { IntOffset((clampedX - pillHalfPx).roundToInt(), -with(density) { 40.dp.roundToPx() }) }
                        .clip(RoundedCornerShape(8.dp))
                        .background(Color(0xEB131317))
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = TrackLogic.formatTimeMs(positionMs),
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumberStyle).copy(
                            color = MirrorColors.TextPrimary,
                            fontWeight = FontWeight.SemiBold,
                        ),
                    )
                    Text(
                        text = TrackLogic.formatDeltaMs(scrubDeltaMs),
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = MirrorColors.Accent,
                        ),
                    )
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(durationMs) {
                        detectTapGestures { offset ->
                            if (durationMs <= 0L) return@detectTapGestures
                            val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            onScrubStart(frac)
                            onScrubFinish()
                        }
                    }
                    .pointerInput(durationMs) {
                        detectHorizontalDragGestures(
                            onDragStart = { offset ->
                                if (durationMs <= 0L) return@detectHorizontalDragGestures
                                val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                                onScrubStart(frac)
                            },
                            onHorizontalDrag = { change, _ ->
                                if (durationMs <= 0L) return@detectHorizontalDragGestures
                                change.consume()
                                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                onScrubChange(frac)
                            },
                            onDragEnd = { onScrubFinish() },
                            onDragCancel = { onScrubFinish() },
                        )
                    },
            ) {
                val trackHeight = (if (isScrubbing) 5.dp else 3.dp).toPx()
                val cy = size.height / 2f
                val corner = CornerRadius(trackHeight / 2f, trackHeight / 2f)

                // Rail background
                drawRoundRect(
                    color = Color(0x40FFFFFF),
                    topLeft = Offset(0f, cy - trackHeight / 2f),
                    size = Size(size.width, trackHeight),
                    cornerRadius = corner,
                )
                // Buffered track
                if (bufferedFrac > 0f) {
                    drawRoundRect(
                        color = Color(0x70FFFFFF),
                        topLeft = Offset(0f, cy - trackHeight / 2f),
                        size = Size(size.width * bufferedFrac, trackHeight),
                        cornerRadius = corner,
                    )
                }
                // Played track
                if (playedFrac > 0f) {
                    drawRoundRect(
                        color = MirrorColors.Accent,
                        topLeft = Offset(0f, cy - trackHeight / 2f),
                        size = Size(size.width * playedFrac, trackHeight),
                        cornerRadius = corner,
                    )
                }
                // Crisp alabaster thumb
                val thumbRadius = (if (isScrubbing) 8.5.dp else 6.dp).toPx()
                val thumbX = (size.width * playedFrac).coerceIn(thumbRadius, (size.width - thumbRadius).coerceAtLeast(thumbRadius))
                drawCircle(
                    color = MirrorColors.TextPrimary,
                    radius = thumbRadius,
                    center = Offset(thumbX, cy),
                )
            }
        }
    }

    @Composable
    private fun PlayerPillButton(
        icon: ImageVector,
        label: String,
        highlighted: Boolean = false,
        onClick: () -> Unit,
    ) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(9.dp))
                .background(if (highlighted) Color(0xCC242016) else Color(0xB817171D))
                .border(
                    width = 0.75.dp,
                    color = if (highlighted) MirrorColors.Accent.copy(alpha = 0.55f) else MirrorColors.Hairline,
                    shape = RoundedCornerShape(9.dp),
                )
                .clickable(onClick = onClick)
                .padding(horizontal = 11.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (highlighted) MirrorColors.Accent else MirrorColors.TextPrimary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    color = if (highlighted) MirrorColors.Accent else MirrorColors.TextPrimary,
                ),
                maxLines = 1,
            )
        }
    }

    @Composable
    private fun TracksSidePanel(
        state: PlayerTracksState,
        subTracks: List<ExternalSubtitleTrack>,
        selectedSub: ExternalSubtitleTrack?,
        subtitleOffsetMs: Long,
        prefs: TrackPrefs,
        tab: Int,
        onTabChange: (Int) -> Unit,
        isOffline: Boolean,
        isBuffering: Boolean,
        animeAudioCode: String? = null,
        animeProviderLabel: String = "",
        onSwitchAnimeAudio: (String) -> Unit = {},
        onSelectAudio: (TrackOption) -> Unit,
        onSelectSubtitle: (ExternalSubtitleTrack?) -> Unit,
        onAdjustSubtitleOffset: (Long) -> Unit,
        onResetSubtitleOffset: () -> Unit,
        onSelectQuality: (VideoQualityOption?) -> Unit,
        onAppearanceChange: ((TrackPrefs) -> TrackPrefs) -> Unit,
        onClose: () -> Unit,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Tracks & Subtitles", color = MirrorColors.TextPrimary, style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))

            // Clean segmented tabs
            Row(
                modifier = Modifier.selectableGroup()
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(9.dp))
                    .background(MirrorColors.Canvas)
                    .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(9.dp))
                    .padding(3.dp),
            ) {
                listOf("Audio", "Subtitles", "Quality", "Style").forEachIndexed { idx, label ->
                    val sel = idx == tab
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(if (sel) MirrorColors.Surface3 else Color.Transparent)
                            .selectable(sel, role = Role.Tab) { onTabChange(idx) }
                            .sizeIn(minHeight = 48.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.labelMedium.copy(
                                color = if (sel) MirrorColors.TextPrimary else MirrorColors.TextSecondary,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(10.dp))

            // Start each tab at its first option, even after scrolling a long track list.
            val tabScroll = remember(tab) { androidx.compose.foundation.lazy.LazyListState() }
            LazyColumn(
                state = tabScroll,
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when (tab) {
                    0 -> {
                        if (animeAudioCode != null) {
                            item {
                                Text("Anime edition", style = MaterialTheme.typography.labelSmall)
                                Spacer(Modifier.height(6.dp))
                                SidePanelOptionRow("Subtitled", animeAudioCode == "sub") {
                                    onSwitchAnimeAudio("sub")
                                }
                                SidePanelOptionRow("English dub", animeAudioCode == "dub") {
                                    onSwitchAnimeAudio("dub")
                                }
                                if (animeProviderLabel.isNotBlank()) {
                                    Text(
                                        text = "Source · $animeProviderLabel",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MirrorColors.TextTertiary,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                    )
                                }
                                if (state.audio.isNotEmpty()) {
                                    Spacer(Modifier.height(6.dp))
                                    HorizontalDivider(color = MirrorColors.Hairline)
                                    Spacer(Modifier.height(8.dp))
                                    Text("Stream audio tracks", style = MaterialTheme.typography.labelSmall)
                                    Spacer(Modifier.height(4.dp))
                                }
                            }
                        }
                        if (state.audio.isEmpty() && animeAudioCode == null) {
                            item {
                                Text(
                                    "Default audio track",
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        } else {
                            items(state.audio) { opt ->
                                SidePanelOptionRow(opt.label, opt.selected) { onSelectAudio(opt) }
                            }
                        }
                    }

                    1 -> {
                        item {
                            SubtitleAppearanceButton { onTabChange(3) }
                        }
                        item {
                            SidePanelOptionRow("Off", selectedSub == null) { onSelectSubtitle(null) }
                        }
                        if (subTracks.isEmpty()) {
                            item {
                                Text(
                                    "No subtitle tracks in this stream",
                                    color = MirrorColors.TextSecondary,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                )
                            }
                        } else {
                            items(subTracks, key = { it.id }) { tr ->
                                SidePanelOptionRow(tr.label, selectedSub?.id == tr.id) { onSelectSubtitle(tr) }
                            }
                        }

                        item {
                            Spacer(Modifier.height(10.dp))
                            HorizontalDivider(color = MirrorColors.Hairline)
                            Spacer(Modifier.height(10.dp))
                            val timing = WebVttParser.offsetLabel(subtitleOffsetMs)
                            Text("Subtitle timing · $timing", color = MirrorColors.TextPrimary, style = MaterialTheme.typography.labelLarge)
                            Spacer(Modifier.height(6.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                listOf("Earlier" to -WebVttParser.OFFSET_STEP_MS, "Reset" to 0L, "Later" to WebVttParser.OFFSET_STEP_MS).forEach { (label, delta) ->
                                    val enabled = when {
                                        delta == 0L -> subtitleOffsetMs != 0L
                                        else -> subtitleOffsetMs + delta in -WebVttParser.MAX_OFFSET_MS..WebVttParser.MAX_OFFSET_MS
                                    }
                                    Box(
                                        modifier = Modifier.weight(1f)
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(MirrorColors.Canvas)
                                            .clickable(enabled = enabled, role = Role.Button) {
                                                if (delta == 0L) onResetSubtitleOffset() else onAdjustSubtitleOffset(delta)
                                            }
                                            .sizeIn(minHeight = 48.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            if (delta == 0L) label else "$label\n0.2 s",
                                            textAlign = TextAlign.Center,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (enabled) MirrorColors.TextPrimary else MirrorColors.TextTertiary,
                                        )
                                    }
                                }
                            }
                            Spacer(Modifier.height(12.dp))
                        }
                    }

                    3 -> {
                        item { SubtitleAppearanceControls(prefs, onAppearanceChange) }
                        if (prefs != prefs.resetSubtitleAppearance()) {
                            item {
                                SidePanelOptionRow("Reset subtitle appearance", false) {
                                    onAppearanceChange { it.resetSubtitleAppearance() }
                                }
                            }
                        }
                    }

                    2 -> {
                        if (isOffline) {
                            item {
                                Text(
                                    text = if (state.activeVideoHeight > 0) {
                                        "Offline download · ${TrackLogic.formatQualityLabel(state.activeVideoHeight)}"
                                    } else {
                                        "Playing offline download"
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    modifier = Modifier.padding(12.dp),
                                )
                            }
                        } else {
                            item {
                                val autoSub = if (state.autoQuality && state.activeVideoHeight > 0) {
                                    TrackLogic.formatQualityLabel(state.activeVideoHeight)
                                } else {
                                    ""
                                }
                                SidePanelOptionRow(
                                    label = "Auto",
                                    selected = state.autoQuality,
                                    subtitle = autoSub,
                                ) { onSelectQuality(null) }
                            }
                            if (state.video.isEmpty()) {
                                item {
                                    Text(
                                        text = if (isBuffering) {
                                            "Loading available qualities…"
                                        } else {
                                            "Single quality stream"
                                        },
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    )
                                }
                            } else {
                                items(
                                    items = state.video,
                                    key = { "${it.groupIndex}:${it.trackIndex}" },
                                ) { opt ->
                                    SidePanelOptionRow(
                                        label = opt.label,
                                        selected = opt.selected,
                                        subtitle = opt.subtitle,
                                    ) { onSelectQuality(opt) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SpeedSidePanel(
        currentSpeed: Float,
        onSelectSpeed: (Float) -> Unit,
        onClose: () -> Unit,
    ) {
        val speeds = listOf(0.75f, 1.0f, 1.25f, 1.5f, 1.75f, 2.0f)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text("Playback Speed", style = MaterialTheme.typography.titleMedium)
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Text(
                text = "Tip: Long-press video anytime for temporary 2x",
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 2.dp, bottom = 10.dp),
            )
            LazyColumn(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                items(speeds) { spd ->
                    val label = if (spd == 1.0f) "1.0x (Normal)" else "${spd}x"
                    SidePanelOptionRow(label, spd == currentSpeed) { onSelectSpeed(spd) }
                }
            }
        }
    }

    @Composable
    private fun EpisodesSidePanel(
        episodes: List<EpisodeItem>,
        currentEpisodeId: String,
        seasonNum: Int,
        onSelectEpisode: (EpisodeItem) -> Unit,
        onClose: () -> Unit,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (seasonNum > 0) "Season $seasonNum Episodes" else "Episodes",
                    style = MaterialTheme.typography.titleMedium,
                )
                IconButton(onClick = onClose, modifier = Modifier.size(44.dp)) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Close",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(episodes, key = { it.id }) { ep ->
                    val active = ep.id == currentEpisodeId
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (active) MirrorColors.Surface3 else MirrorColors.Canvas)
                            .border(
                                0.75.dp,
                                if (active) MirrorColors.Accent.copy(alpha = 0.6f) else MirrorColors.Hairline,
                                RoundedCornerShape(8.dp),
                            )
                            .clickable { onSelectEpisode(ep) }
                            .padding(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .width(92.dp)
                                .aspectRatio(16f / 9f)
                                .clip(RoundedCornerShape(5.dp))
                                .background(MirrorColors.Surface2),
                        ) {
                            AsyncImage(
                                model = ep.still,
                                contentDescription = ep.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = "E${ep.num} · ${ep.title}",
                                style = MaterialTheme.typography.bodySmall.copy(
                                    color = if (active) MirrorColors.Accent else MirrorColors.TextPrimary,
                                    fontWeight = FontWeight.Medium,
                                ),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = if (active) "Playing now" else ep.runtime
                            if (meta.isNotEmpty()) {
                                Text(
                                    text = meta,
                                    style = MaterialTheme.typography.labelSmall.copy(
                                        color = if (active) MirrorColors.Accent else MirrorColors.TextTertiary,
                                    ),
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun SidePanelOptionRow(
        label: String,
        selected: Boolean,
        subtitle: String = "",
        onClick: () -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(if (selected) MirrorColors.Surface3 else Color.Transparent)
                .clickable(onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    color = if (selected) MirrorColors.Accent else MirrorColors.TextPrimary,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                ),
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (subtitle.isNotEmpty()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                            color = if (selected) MirrorColors.Accent.copy(alpha = 0.85f) else MirrorColors.TextTertiary,
                        ),
                    )
                }
                if (selected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }

    companion object {
        private const val EXTRA_PROFILE_ID = "profile_id"
        private const val STATE_PROFILE_ID = "state_profile_id"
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
        private const val EXTRA_START_POS_MS = "start_pos_ms"
        private const val EXTRA_QUEUE_JSON = "queue_json"

        private const val STATE_OTT = "state_ott"
        private const val STATE_TITLE_ID = "state_title_id"
        private const val STATE_TITLE = "state_title"
        private const val STATE_IS_SERIES = "state_is_series"
        private const val STATE_POSTER = "state_poster"
        private const val STATE_BACKDROP = "state_backdrop"
        private const val STATE_SEASON_ID = "state_season_id"
        private const val STATE_SEASON_NUM = "state_season_num"
        private const val STATE_CONTENT_ID = "state_content_id"
        private const val STATE_EPISODE_NUM = "state_episode_num"
        private const val STATE_EPISODE_TITLE = "state_episode_title"
        private const val STATE_STILL_URL = "state_still_url"
        private const val STATE_POSITION_MS = "state_position_ms"
        private const val STATE_SAVED_AT_MS = "state_saved_at_ms"
        private const val STATE_QUEUE_JSON = "state_queue_json"

        fun createIntent(context: Context, req: PlayRequest): Intent =
            Intent(context, PlayerActivity::class.java).apply {
                putExtra(EXTRA_PROFILE_ID, MirrorApp.instance.local.session.value?.profileId)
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
                putExtra(EXTRA_START_POS_MS, req.startPositionMs)
                if (req.queue.isNotEmpty()) {
                    putExtra(EXTRA_QUEUE_JSON, encodeQueue(req.queue))
                }
            }

        private fun encodeQueue(items: List<EpisodeItem>): String {
            val arr = JSONArray()
            items.forEach { ep ->
                arr.put(
                    JSONObject()
                        .put("id", ep.id)
                        .put("num", ep.num)
                        .put("title", ep.title)
                        .put("runtime", ep.runtime)
                        .put("still", ep.still),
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
                                desc = "",
                                runtime = o.optString("runtime"),
                                still = o.optString("still"),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
