package com.personal.mirror.tv.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Forward10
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.personal.mirror.cast.CastControlAction
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.cast.CastTrackItem
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.NextEpisodeRef
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.findNextEpisodeInList
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.player.ExternalSubtitleTrack
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.StreamingConfig
import com.personal.mirror.player.SubtitleFetcher
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.player.VttCue
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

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
    private var exoPlayer: ExoPlayer? = null
    private lateinit var subtitleFetcher: SubtitleFetcher

    private var currentRequest by mutableStateOf<PlayRequest?>(null)
    private var isLoading by mutableStateOf(true)
    private var isBuffering by mutableStateOf(false)
    private var isPlaying by mutableStateOf(false)
    private var errorMessage by mutableStateOf<String?>(null)
    private var positionMs by mutableLongStateOf(0L)
    private var durationMs by mutableLongStateOf(0L)

    private var osdVisible by mutableStateOf(true)
    private var showTracksDrawer by mutableStateOf(false)
    private var seekBadgeText by mutableStateOf<String?>(null)
    private var quickSeekBarVisible by mutableStateOf(false)
    private var seekAccumSec = 0

    private var audioTracks by mutableStateOf<List<TvTrackOption>>(emptyList())
    private var externalSubTracks by mutableStateOf<List<ExternalSubtitleTrack>>(emptyList())
    private var activeSubTrackId by mutableStateOf<String?>(null)
    private var activeSubCues by mutableStateOf<List<VttCue>>(emptyList())
    private var activeSubLines by mutableStateOf<List<String>>(emptyList())

    private var nextEpisode by mutableStateOf<NextEpisodeRef?>(null)
    private var nextQueue by mutableStateOf<List<EpisodeItem>>(emptyList())
    private var upNextCountdown by mutableIntStateOf(-1)

    private var loadJob: Job? = null
    private var hideOsdJob: Job? = null
    private var seekBadgeJob: Job? = null
    private var subtitleLoadJob: Job? = null
    private var upNextJob: Job? = null

    private var lastRecoveredAtMs = 0L
    private var recoveryAttempts = 0
    private var hasAppliedInitialPrefs = false
    private var hasPreparedCurrentStream = false
    private var currentStreamReferer: String = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = TvMirrorApp.instance
        app.clearImageMemoryForPlayback()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        subtitleFetcher = SubtitleFetcher(app.streamHttpClient)

        val player = StreamingConfig.createExoPlayer(
            context = this,
            bandwidthMeter = app.bandwidthMeter,
            profile = app.streamingProfile,
        )
        exoPlayer = player
        attachPlayerListener(player)

        val initialReq = parseIntent(intent)
        if (initialReq == null) {
            finish()
            return
        }

        startPlayback(initialReq)
        startTickerLoop()
        observeCastCommands()

        setContent {
            TvMirrorTheme {
                val trackPrefs by app.prefs.trackPrefs.collectAsState()
                TvPlayerScreen(
                    player = player,
                    request = currentRequest,
                    isLoading = isLoading,
                    isBuffering = isBuffering,
                    isPlaying = isPlaying,
                    errorMessage = errorMessage,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    osdVisible = osdVisible,
                    quickSeekBarVisible = quickSeekBarVisible,
                    showTracksDrawer = showTracksDrawer,
                    seekBadgeText = seekBadgeText,
                    subtitleLines = activeSubLines,
                    subtitleFontSp = trackPrefs.subtitleSize.fontSp,
                    audioTracks = audioTracks,
                    subTracks = externalSubTracks,
                    activeSubTrackId = activeSubTrackId,
                    maxHeight = trackPrefs.maxHeight,
                    nextEpisode = nextEpisode,
                    upNextCountdown = upNextCountdown,
                    onTogglePlayPause = { togglePlayPause() },
                    onSeekDelta = { seekBy(it, showFullOsd = true) },
                    onOpenTracks = {
                        showTracksDrawer = true
                        osdVisible = false
                    },
                    onCloseTracks = {
                        showTracksDrawer = false
                        showOsdTemporarily()
                    },
                    onSelectAudio = { selectAudioTrack(it) },
                    onSelectSubtitle = { selectSubtitleTrack(it, persist = true) },
                    onSelectQuality = { applyMaxHeight(it) },
                    onPlayNextNow = { playNextEpisode() },
                    onCancelUpNext = { cancelUpNext() },
                    onRetry = { currentRequest?.let { startPlayback(it.copy(startPositionMs = positionMs)) } },
                    onExit = { finish() },
                )
            }
        }
    }

    override fun onStart() {
        super.onStart()
        app.castController.isPlayerForeground = true
    }

    override fun onStop() {
        app.castController.isPlayerForeground = false
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val req = parseIntent(intent) ?: return
        saveProgressNow()
        startPlayback(req)
    }

    override fun onPause() {
        super.onPause()
        saveProgressNow()
        if (exoPlayer?.isPlaying == true) {
            exoPlayer?.pause()
            osdVisible = true
        }
    }

    override fun onDestroy() {
        saveProgressNow()
        app.castController.clearPlaybackStatus()
        loadJob?.cancel()
        subtitleLoadJob?.cancel()
        upNextJob?.cancel()
        exoPlayer?.release()
        exoPlayer = null
        super.onDestroy()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    playFromCurrentOrRestart()
                    showOsdTemporarily()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    exoPlayer?.pause()
                    showOsdTemporarily()
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    seekBy(-10_000L, showFullOsd = osdVisible)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    seekBy(10_000L, showFullOsd = osdVisible)
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (nextEpisode != null) {
                        playNextEpisode()
                        return true
                    }
                }
                KeyEvent.KEYCODE_BACK -> {
                    when {
                        showTracksDrawer -> {
                            showTracksDrawer = false
                            showOsdTemporarily()
                            return true
                        }
                        upNextCountdown >= 0 -> {
                            cancelUpNext()
                            return true
                        }
                        osdVisible && errorMessage == null -> {
                            osdVisible = false
                            return true
                        }
                    }
                }
                // Direct cinema controls when OSD & drawers are hidden
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (!osdVisible && !showTracksDrawer && upNextCountdown < 0 && errorMessage == null) {
                        togglePlayPause()
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (!osdVisible && !showTracksDrawer && upNextCountdown < 0 && errorMessage == null) {
                        seekBy(-10_000L, showFullOsd = false)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (!osdVisible && !showTracksDrawer && upNextCountdown < 0 && errorMessage == null) {
                        seekBy(10_000L, showFullOsd = false)
                        return true
                    }
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                    if (!osdVisible && !showTracksDrawer && upNextCountdown < 0 && errorMessage == null) {
                        showOsdTemporarily()
                        return true
                    }
                }
            }
            if (osdVisible && !showTracksDrawer) {
                showOsdTemporarily()
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun observeCastCommands() {
        lifecycleScope.launch {
            app.castController.incomingControl.collect { cmd ->
                when (cmd.action) {
                    CastControlAction.PLAY -> {
                        playFromCurrentOrRestart()
                        showOsdTemporarily()
                        publishCastStatus()
                    }
                    CastControlAction.PAUSE -> {
                        exoPlayer?.pause()
                        isPlaying = false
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
                        player?.seekTo(clamped)
                        positionMs = clamped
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
        }

        lifecycleScope.launch {
            app.castController.incomingPlay.collect { cmd ->
                saveProgressNow()
                Toast.makeText(this@TvPlayerActivity, "Playing from Phone: ${cmd.title}", Toast.LENGTH_SHORT).show()
                startPlayback(cmd.toPlayRequest())
            }
        }
    }

    private fun startPlayback(req: PlayRequest, isRecovery: Boolean = false) {
        loadJob?.cancel()
        subtitleLoadJob?.cancel()
        cancelUpNext()

        currentRequest = req
        isLoading = true
        errorMessage = null
        hasAppliedInitialPrefs = false
        hasPreparedCurrentStream = false
        currentStreamReferer = ""
        if (!isRecovery) {
            recoveryAttempts = 0
        }
        audioTracks = emptyList()
        externalSubTracks = emptyList()
        activeSubTrackId = null
        activeSubCues = emptyList()
        activeSubLines = emptyList()
        nextEpisode = null
        nextQueue = req.queue
        positionMs = req.startPositionMs
        durationMs = 0L
        showOsdTemporarily()

        val player = exoPlayer ?: return
        player.stop()
        player.clearMediaItems()

        applyMaxHeight(app.prefs.currentTrackPrefs().maxHeight, persist = false)
        publishCastStatus()

        loadJob = lifecycleScope.launch {
            if (req.isSeries) {
                launch { resolveNextEpisodeFor(req) }
            }

            runCatching {
                app.api.resolve(req.ott, req.contentId)
            }.onSuccess { stream ->
                val cfg = app.prefs.currentApiConfig()
                val referer = stream.referer.ifBlank { cfg.streamReferer }
                currentStreamReferer = referer
                val source = StreamingConfig.createMediaSource(
                    streamUrl = stream.url,
                    referer = referer,
                    userAgent = cfg.userAgent,
                    streamHttpClient = app.streamHttpClient,
                    mediaCache = null, // Disabled on TV to avoid eMMC wear
                    retryCount = app.streamingProfile.minLoadableRetryCount,
                )
                player.setMediaSource(source)
                if (req.startPositionMs > 3_000L) {
                    player.seekTo(req.startPositionMs)
                }
                player.prepare()
                player.playWhenReady = true
                isLoading = false

                // Load external WebVTT subtitles asynchronously
                launch {
                    val tracks = subtitleFetcher.fetchTracksFromMaster(stream.url, referer, cfg.userAgent)
                    externalSubTracks = tracks
                    val prefs = app.prefs.currentTrackPrefs()
                    if (!prefs.subtitlesOff && tracks.isNotEmpty()) {
                        val preferred = prefs.preferredSubtitle
                        val match = tracks.firstOrNull { t ->
                            preferred != null && TrackLogic.matchesLanguage(t.lang, t.label, preferred)
                        } ?: tracks.firstOrNull { it.isDefault } ?: tracks.first()
                        selectSubtitleTrack(match, persist = false)
                    }
                    publishCastStatus()
                }
            }.onFailure { err ->
                isLoading = false
                errorMessage = when (err) {
                    is NetMirrorException.NoToken -> "Playback token missing or expired. Enter OTP in Settings or tap \"Sync Login Token\" in Mirror Mobile."
                    else -> err.message ?: "Unable to resolve video stream"
                }
                publishCastStatus()
            }
        }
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
    }

    private fun attachPlayerListener(player: ExoPlayer) {
        player.addListener(
            object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) {
                    isBuffering = state == Player.STATE_BUFFERING
                    if (state == Player.STATE_READY) {
                        isLoading = false
                        hasPreparedCurrentStream = true
                        recoveryAttempts = 0
                        val d = player.duration
                        if (d > 0L && d != C.TIME_UNSET) durationMs = d
                    }
                    if (state == Player.STATE_ENDED) {
                        saveProgressNow()
                        if (nextEpisode != null && app.prefs.currentTrackPrefs().autoNext) {
                            startUpNextCountdown()
                        } else {
                            osdVisible = true
                        }
                    }
                    publishCastStatus()
                }

                override fun onIsPlayingChanged(playing: Boolean) {
                    isPlaying = playing
                    publishCastStatus()
                }

                override fun onTracksChanged(tracks: Tracks) {
                    updateAudioTracks(tracks)
                    publishCastStatus()
                }

                override fun onPlayerError(error: PlaybackException) {
                    val isHttpExpired = isTokenExpiredError(error)
                    val now = System.currentTimeMillis()
                    if (isHttpExpired && recoveryAttempts < 2 && (now - lastRecoveredAtMs) > 6_000L) {
                        recoveryAttempts++
                        lastRecoveredAtMs = now
                        val resumeAt = player.currentPosition.coerceAtLeast(positionMs)
                        currentRequest?.let { req ->
                            startPlayback(req.copy(startPositionMs = resumeAt), isRecovery = true)
                        }
                        return
                    }
                    isLoading = false
                    isBuffering = false
                    errorMessage = error.message ?: "Playback error (${error.errorCodeName})"
                    osdVisible = true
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

    private fun updateAudioTracks(tracks: Tracks) {
        val options = mutableListOf<TvTrackOption>()
        tracks.groups.forEachIndexed { gIdx, group ->
            if (group.type == C.TRACK_TYPE_AUDIO) {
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
        }
        audioTracks = options

        if (!hasAppliedInitialPrefs && options.size > 1) {
            hasAppliedInitialPrefs = true
            val prefAudio = app.prefs.currentTrackPrefs().preferredAudio
            if (prefAudio != null) {
                val match = options.firstOrNull { TrackLogic.matchesLanguage(it.lang, it.label, prefAudio) }
                if (match != null && !match.selected) {
                    selectAudioTrack(match, persist = false)
                }
            }
        }
    }

    private fun selectAudioTrack(option: TvTrackOption, persist: Boolean = true) {
        val player = exoPlayer ?: return
        val group = player.currentTracks.groups.getOrNull(option.groupIndex) ?: return
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, option.trackIndex))
            .build()
        if (persist && option.lang.isNotBlank()) {
            app.prefs.updateTrackPrefs { it.copy(audioLang = TrackLogic.normalizeLangCode(option.lang)) }
        }
    }

    private fun selectSubtitleTrack(track: ExternalSubtitleTrack?, persist: Boolean = true) {
        subtitleLoadJob?.cancel()
        if (track == null) {
            activeSubTrackId = null
            activeSubCues = emptyList()
            activeSubLines = emptyList()
            if (persist) {
                app.prefs.updateTrackPrefs { it.copy(subtitleLang = "off") }
            }
            return
        }
        activeSubTrackId = track.id
        if (persist && track.lang.isNotBlank()) {
            app.prefs.updateTrackPrefs { it.copy(subtitleLang = TrackLogic.normalizeLangCode(track.lang)) }
        }
        val cfg = app.prefs.currentApiConfig()
        val referer = currentStreamReferer.ifBlank { cfg.streamReferer }
        subtitleLoadJob = lifecycleScope.launch {
            activeSubCues = subtitleFetcher.fetchCues(track, referer, cfg.userAgent)
        }
    }

    private fun applyMaxHeight(height: Int, persist: Boolean = true) {
        val player = exoPlayer ?: return
        val builder = player.trackSelectionParameters.buildUpon()
        if (height > 0) {
            builder.setMaxVideoSize(Int.MAX_VALUE, height)
        } else {
            builder.clearVideoSizeConstraints()
        }
        player.trackSelectionParameters = builder.build()
        if (persist) {
            app.prefs.updateTrackPrefs { it.copy(maxHeight = height) }
        }
    }

    private fun playFromCurrentOrRestart() {
        val player = exoPlayer ?: return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0L)
            positionMs = 0L
        }
        player.play()
        isPlaying = true
    }

    private fun togglePlayPause() {
        val player = exoPlayer ?: return
        if (player.isPlaying) {
            player.pause()
            isPlaying = false
        } else {
            playFromCurrentOrRestart()
        }
        showOsdTemporarily()
    }

    private fun seekBy(deltaMs: Long, showFullOsd: Boolean = false) {
        val player = exoPlayer ?: return
        val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
        val target = (player.currentPosition + deltaMs).coerceAtLeast(0L).let { pos ->
            if (dur > 0L) pos.coerceAtMost(dur) else pos
        }
        player.seekTo(target)
        positionMs = target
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
            if (isPlaying && !showTracksDrawer && upNextCountdown < 0 && errorMessage == null) {
                osdVisible = false
            }
        }
    }

    private fun startUpNextCountdown() {
        if (nextEpisode == null) return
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

    private fun startTickerLoop() {
        lifecycleScope.launch {
            var ticks = 0
            while (isActive) {
                val player = exoPlayer
                if (player != null) {
                    val pos = player.currentPosition.coerceAtLeast(0L)
                    val dur = player.duration.takeIf { it > 0L && it != C.TIME_UNSET } ?: durationMs
                    positionMs = pos
                    if (dur > 0L) durationMs = dur
                    if (activeSubCues.isNotEmpty()) {
                        activeSubLines = com.personal.mirror.player.WebVttParser.activeCuesAt(activeSubCues, pos)
                    } else if (activeSubLines.isNotEmpty()) {
                        activeSubLines = emptyList()
                    }
                    if (ticks % 4 == 0) {
                        publishCastStatus()
                    }
                    if (ticks > 0 && ticks % 40 == 0 && player.isPlaying) {
                        saveProgressNow()
                    }
                }
                ticks++
                delay(250L)
            }
        }
    }

    private fun publishCastStatus() {
        val req = currentRequest
        if (req == null) {
            app.castController.clearPlaybackStatus()
            return
        }
        val state = when {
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
            ),
        )
    }

    private fun saveProgressNow() {
        val req = currentRequest ?: return
        if (!hasPreparedCurrentStream) return
        val pos = exoPlayer?.currentPosition?.coerceAtLeast(0L) ?: positionMs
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
        )
    }

    companion object {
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

        fun createIntent(context: Context, req: PlayRequest): Intent =
            Intent(context, TvPlayerActivity::class.java).apply {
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
                if (req.queue.isNotEmpty()) {
                    val arr = JSONArray()
                    req.queue.forEach { ep ->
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
                    putExtra(EXTRA_QUEUE_JSON, arr.toString())
                }
            }

        private fun parseIntent(intent: Intent?): PlayRequest? {
            intent ?: return null
            val contentId = intent.getStringExtra(EXTRA_CONTENT_ID)?.trim().orEmpty()
            val titleId = intent.getStringExtra(EXTRA_TITLE_ID)?.trim().orEmpty().ifEmpty { contentId }
            if (contentId.isBlank()) return null

            val queue = intent.getStringExtra(EXTRA_QUEUE_JSON)?.let { raw ->
                runCatching {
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
            }.orEmpty()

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
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun TvPlayerScreen(
    player: ExoPlayer,
    request: PlayRequest?,
    isLoading: Boolean,
    isBuffering: Boolean,
    isPlaying: Boolean,
    errorMessage: String?,
    positionMs: Long,
    durationMs: Long,
    osdVisible: Boolean,
    quickSeekBarVisible: Boolean,
    showTracksDrawer: Boolean,
    seekBadgeText: String?,
    subtitleLines: List<String>,
    subtitleFontSp: Float,
    audioTracks: List<TvTrackOption>,
    subTracks: List<ExternalSubtitleTrack>,
    activeSubTrackId: String?,
    maxHeight: Int,
    nextEpisode: NextEpisodeRef?,
    upNextCountdown: Int,
    onTogglePlayPause: () -> Unit,
    onSeekDelta: (Long) -> Unit,
    onOpenTracks: () -> Unit,
    onCloseTracks: () -> Unit,
    onSelectAudio: (TvTrackOption) -> Unit,
    onSelectSubtitle: (ExternalSubtitleTrack?) -> Unit,
    onSelectQuality: (Int) -> Unit,
    onPlayNextNow: () -> Unit,
    onCancelUpNext: () -> Unit,
    onRetry: () -> Unit,
    onExit: () -> Unit,
) {
    val playFocus = remember { FocusRequester() }

    LaunchedEffect(osdVisible, showTracksDrawer, errorMessage, upNextCountdown) {
        if (osdVisible && !showTracksDrawer && errorMessage == null && upNextCountdown < 0) {
            runCatching { playFocus.requestFocus() }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        // Hardware-overlay SurfaceView video surface (zero extra GPU texture copy)
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    this.player = player
                    useController = false
                    resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
                    keepScreenOn = true
                }
            },
            modifier = Modifier.fillMaxSize(),
        )

        // Subtitles overlay (10-foot legible)
        if (subtitleLines.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (osdVisible) 136.dp else 40.dp, start = 64.dp, end = 64.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                subtitleLines.forEach { rawLine ->
                    val cleaned = TrackLogic.parseCueSpans(rawLine).joinToString("") { it.text }
                    if (cleaned.isNotBlank()) {
                        Text(
                            text = cleaned,
                            fontSize = (subtitleFontSp * 1.25f).sp,
                            fontWeight = FontWeight.Medium,
                            color = Color.White,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.titleLarge.copy(
                                shadow = Shadow(
                                    color = Color.Black,
                                    offset = Offset(2f, 2f),
                                    blurRadius = 6f,
                                ),
                            ),
                            modifier = Modifier
                                .padding(vertical = 2.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(Color(0x88000000))
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                        )
                    }
                }
            }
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
        if (quickSeekBarVisible && !osdVisible && !showTracksDrawer && errorMessage == null && upNextCountdown < 0) {
            val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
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
                        .background(Color(0x44FFFFFF)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .height(5.dp)
                            .background(TvColors.Accent),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(TrackLogic.formatTimeMs(positionMs), style = MaterialTheme.typography.labelMedium)
                    Text(TrackLogic.formatTimeMs(durationMs), style = MaterialTheme.typography.labelMedium)
                }
            }
        }

        // Error Overlay
        if (errorMessage != null) {
            val retryFocus = remember { FocusRequester() }
            LaunchedEffect(errorMessage) { runCatching { retryFocus.requestFocus() } }
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .width(560.dp)
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color(0xEE141419))
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                    .padding(28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text("Playback Unavailable", style = MaterialTheme.typography.headlineMedium)
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        label = "Retry",
                        primary = true,
                        onClick = onRetry,
                        modifier = Modifier.focusRequester(retryFocus),
                    )
                    TvActionButton(label = "Exit Player", onClick = onExit)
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
                    .padding(36.dp)
                    .width(380.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color(0xEE141419))
                    .border(1.5.dp, TvColors.Accent, RoundedCornerShape(14.dp))
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "UP NEXT IN ${upNextCountdown}s",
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
        if (osdVisible && !showTracksDrawer && errorMessage == null && upNextCountdown < 0) {
            // Top title gradient
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(colors = listOf(Color(0xDD0B0B0D), Color.Transparent)),
                    )
                    .padding(horizontal = 36.dp, vertical = 26.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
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
                        )
                    }
                }
            }

            // Bottom scrubber + D-pad control row
            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(
                        Brush.verticalGradient(colors = listOf(Color.Transparent, Color(0xEE0B0B0D))),
                    )
                    .padding(horizontal = 36.dp, vertical = 26.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val fraction = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(Color(0x44FFFFFF)),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(fraction)
                                .height(5.dp)
                                .background(TvColors.Accent),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(TrackLogic.formatTimeMs(positionMs), style = MaterialTheme.typography.labelMedium)
                        Text(
                            text = "◀ / ▶ Seek 10s · OK Pause",
                            style = MaterialTheme.typography.labelSmall,
                            color = TvColors.TextTertiary,
                        )
                        Text(TrackLogic.formatTimeMs(durationMs), style = MaterialTheme.typography.labelMedium)
                    }
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    TvActionButton(
                        label = "-10s",
                        icon = Icons.Rounded.Replay10,
                        onClick = { onSeekDelta(-10_000L) },
                    )
                    TvActionButton(
                        label = if (isPlaying) "Pause" else "Play",
                        icon = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        primary = true,
                        onClick = onTogglePlayPause,
                        modifier = Modifier.focusRequester(playFocus),
                    )
                    TvActionButton(
                        label = "+10s",
                        icon = Icons.Rounded.Forward10,
                        onClick = { onSeekDelta(10_000L) },
                    )
                    if (nextEpisode != null) {
                        TvActionButton(
                            label = "Next Ep",
                            icon = Icons.Rounded.SkipNext,
                            onClick = onPlayNextNow,
                        )
                    }
                    Spacer(Modifier.weight(1f))
                    TvActionButton(
                        label = "Audio / Subs / Quality",
                        icon = Icons.Rounded.Subtitles,
                        onClick = onOpenTracks,
                    )
                }
            }
        }

        // D-pad Audio / Subtitles / Quality Side Drawer
        if (showTracksDrawer) {
            val drawerFocus = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { drawerFocus.requestFocus() } }

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000)),
            ) {
                LazyColumn(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .width(380.dp)
                        .fillMaxHeight()
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.Hairline)
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    item(key = "hdr") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Playback Options", style = MaterialTheme.typography.titleLarge)
                            TvFilterChip(
                                label = "Done",
                                selected = true,
                                onClick = onCloseTracks,
                                modifier = Modifier.focusRequester(drawerFocus),
                            )
                        }
                    }

                    item(key = "quality_hdr") {
                        Text("Video Quality", style = MaterialTheme.typography.titleMedium)
                    }
                    item(key = "quality_row") {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(0 to "Auto", 1080 to "1080p", 720 to "720p", 480 to "480p").forEach { (h, lbl) ->
                                TvFilterChip(
                                    label = lbl,
                                    selected = maxHeight == h,
                                    onClick = { onSelectQuality(h) },
                                )
                            }
                        }
                    }

                    if (audioTracks.isNotEmpty()) {
                        item(key = "audio_hdr") {
                            Text("Audio Track", style = MaterialTheme.typography.titleMedium)
                        }
                        items(audioTracks, key = { "a_${it.groupIndex}_${it.trackIndex}" }) { opt ->
                            TvFocusableSurface(
                                onClick = { onSelectAudio(opt) },
                                modifier = Modifier.fillMaxWidth(),
                                backgroundColor = if (opt.selected) TvColors.Surface3 else TvColors.Surface2,
                                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                                borderColor = if (opt.selected) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
                                focusedBorderColor = TvColors.FocusRing,
                                scaleOnFocus = 1.015f,
                            ) { focused ->
                                Text(
                                    text = if (opt.selected) "${opt.label}  ✓" else opt.label,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            }
                        }
                    }

                    item(key = "sub_hdr") {
                        Text("Subtitles", style = MaterialTheme.typography.titleMedium)
                    }
                    item(key = "sub_off") {
                        val isOff = activeSubTrackId == null
                        TvFocusableSurface(
                            onClick = { onSelectSubtitle(null) },
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = if (isOff) TvColors.Surface3 else TvColors.Surface2,
                            focusedBackgroundColor = TvColors.ActionPrimaryBg,
                            borderColor = if (isOff) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.015f,
                        ) { focused ->
                            Text(
                                text = if (isOff) "Off  ✓" else "Off",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                    items(subTracks, key = { "s_${it.id}" }) { sub ->
                        val selected = sub.id == activeSubTrackId
                        TvFocusableSurface(
                            onClick = { onSelectSubtitle(sub) },
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
                            focusedBackgroundColor = TvColors.ActionPrimaryBg,
                            borderColor = if (selected) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
                            focusedBorderColor = TvColors.FocusRing,
                            scaleOnFocus = 1.015f,
                        ) { focused ->
                            Text(
                                text = if (selected) "${sub.label}  ✓" else sub.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
