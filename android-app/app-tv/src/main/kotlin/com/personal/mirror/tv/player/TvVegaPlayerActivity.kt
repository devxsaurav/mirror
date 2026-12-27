package com.personal.mirror.tv.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.List
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Subtitles
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import coil.compose.AsyncImage
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.vegaplay.VegaPlaySession
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.playRequest
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.putPlayRequest
import com.personal.mirror.data.vegaplay.VegaPlayer
import com.personal.mirror.data.vegaplay.VegaPlayerState
import com.personal.mirror.data.vegaplay.VegaTrack
import com.personal.mirror.player.PlayRequest
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.acceleratedSeekDeltaMs
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvMirrorTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * VegaPlay on TV: the site's video with none of its page, under Mirror's own remote-friendly
 * controls. Keys work as in the main TV player: OK pauses, Left and Right seek, Up and Down open
 * the controls, Back closes whatever is open and then leaves.
 */
class TvVegaPlayerActivity : ComponentActivity() {
    private enum class Panel { NONE, CONTROLS, TRACKS, EPISODES }

    private lateinit var player: VegaPlayer
    private lateinit var session: VegaPlaySession
    private var state by mutableStateOf(VegaPlayerState())
    private var request by mutableStateOf<PlayRequest?>(null)
    private var episodes by mutableStateOf<List<EpisodeItem>>(emptyList())
    private var next by mutableStateOf<EpisodeItem?>(null)
    private var panel by mutableStateOf(Panel.NONE)
    private var covered by mutableStateOf(true)
    private var error by mutableStateOf("")
    private var seekTarget by mutableStateOf<Long?>(null)
    private var hideJob: Job? = null
    private var seekJob: Job? = null
    private var startTimeout: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = TvMirrorApp.instance
        val initial = intent.playRequest()
        // After process death nobody is signed in, so there is no one to play for.
        if (initial == null || app.local.session.value == null) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        app.clearImageMemoryForPlayback()

        session = VegaPlaySession(initial, app.local, app.api, app.local.captureOwner())
        syncSession()
        player = VegaPlayer(this, siteControls = false)
        player.onState = ::onPlayerState
        setContent { TvMirrorTheme { Screen() } }
        start()
        loadEpisodes()
        lifecycleScope.launch {
            // Switch or lock while playing: save for the original viewer and leave.
            app.local.session.collect { if (!app.local.isCurrent(session.owner)) finish() }
        }
    }

    private fun start() {
        error = ""
        covered = true
        panel = Panel.NONE
        seekJob?.cancel()
        seekTarget = null
        val prefs = TvMirrorApp.instance.prefs.currentTrackPrefs()
        if (!player.load(session.request.contentId, session.resumeMs, prefs.audioLang, prefs.subtitleLang)) {
            fail("This TV has no usable Android System WebView, which VegaPlay needs.")
            return
        }
        startTimeout?.cancel()
        startTimeout = lifecycleScope.launch {
            delay(START_TIMEOUT_MS)
            fail("VegaPlay is taking too long to start.")
        }
    }

    private fun onPlayerState(reading: VegaPlayerState) {
        if (error.isNotEmpty()) return
        if (reading.error.isNotBlank()) {
            fail(if (reading.error.startsWith("Error:")) "VegaPlay couldn't play this video." else reading.error)
            return
        }
        if (reading.started && covered) {
            covered = false
            startTimeout?.cancel()
            showControls()
        }
        val pausedNow = reading.paused != state.paused
        state = reading
        if (session.onState(reading)) loadEpisodes()
        syncSession()
        if (pausedNow && panel == Panel.CONTROLS) scheduleHide()
    }

    private fun syncSession() {
        request = session.request
        episodes = session.episodes
        next = session.nextEpisode
    }

    private fun loadEpisodes() {
        lifecycleScope.launch {
            runCatching { session.loadEpisodes() }
            syncSession()
        }
    }

    private fun fail(message: String) {
        startTimeout?.cancel()
        hideJob?.cancel()
        session.save()
        player.pause()
        panel = Panel.NONE
        error = message
    }

    private fun showControls() {
        if (panel == Panel.NONE) panel = Panel.CONTROLS
        scheduleHide()
    }

    /** Controls stay up while paused, and leave by themselves during playback. */
    private fun scheduleHide() {
        hideJob?.cancel()
        hideJob = lifecycleScope.launch {
            delay(CONTROLS_MS)
            if (panel == Panel.CONTROLS && !state.paused) panel = Panel.NONE
        }
    }

    private fun togglePlay() {
        player.command(if (state.paused) "play" else "pause")
        state = state.copy(paused = !state.paused)
        showControls()
    }

    /** Presses add up into one jump, sent once the remote is still for a moment. */
    private fun seekBy(deltaMs: Long) {
        if (covered || state.durationMs <= 0) return
        val target = ((seekTarget ?: state.positionMs) + deltaMs).coerceIn(0L, (state.durationMs - 1_000L).coerceAtLeast(0L))
        seekTarget = target
        if (panel == Panel.CONTROLS) scheduleHide()
        seekJob?.cancel()
        seekJob = lifecycleScope.launch {
            delay(450)
            player.command("seek", "time" to target / 1000.0)
            state = state.copy(positionMs = target)
            // Hold the bar at the target until the next readings catch up.
            delay(900)
            seekTarget = null
        }
    }

    private fun play(episode: EpisodeItem) {
        panel = Panel.NONE
        if (episode.id == session.request.contentId) return
        player.switchEpisode(session.request.seasonNum, episode.num) { switched ->
            if (!switched) {
                session.select(episode)
                syncSession()
                start()
            }
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::player.isInitialized || error.isNotEmpty()) return super.dispatchKeyEvent(event)
        val down = event.action == KeyEvent.ACTION_DOWN
        val first = down && event.repeatCount == 0
        when (event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> if (first) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first && state.paused) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> if (first && !state.paused) togglePlay()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> if (down) seekBy(acceleratedSeekDeltaMs(1, event.repeatCount))
            KeyEvent.KEYCODE_MEDIA_REWIND -> if (down) seekBy(acceleratedSeekDeltaMs(-1, event.repeatCount))
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (first) next?.let(::play)
            else -> {
                if (panel != Panel.NONE) {
                    if (down) scheduleHide()
                    return super.dispatchKeyEvent(event)
                }
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                        // On release, so the button that takes focus doesn't also see this press.
                        if (event.action == KeyEvent.ACTION_UP && !covered) {
                            if (state.autoNext) player.answerAutoNext(play = true) else togglePlay()
                        }
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (down) seekBy(acceleratedSeekDeltaMs(-1, event.repeatCount))
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (down) seekBy(acceleratedSeekDeltaMs(1, event.repeatCount))
                    KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU ->
                        if (event.action == KeyEvent.ACTION_UP && !covered) showControls()
                    else -> return super.dispatchKeyEvent(event)
                }
            }
        }
        return true
    }

    @Composable
    private fun Screen() {
        BackHandler(panel != Panel.NONE || state.autoNext) {
            when {
                panel == Panel.TRACKS || panel == Panel.EPISODES -> {
                    panel = Panel.CONTROLS
                    scheduleHide()
                }
                panel == Panel.CONTROLS -> panel = Panel.NONE
                else -> player.answerAutoNext(play = false)
            }
        }
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            AndroidView(factory = { player }, modifier = Modifier.fillMaxSize())
            if (covered && error.isEmpty()) {
                AsyncImage(model = request?.backdrop, contentDescription = null, modifier = Modifier.fillMaxSize())
                Box(Modifier.fillMaxSize().background(Color(0xB309090B)))
                TitleBlock()
            }
            if (error.isEmpty() && (covered || state.buffering)) {
                CircularProgressIndicator(
                    color = TvColors.Accent,
                    strokeWidth = 3.5.dp,
                    modifier = Modifier.align(Alignment.Center).size(48.dp),
                )
            }
            when {
                error.isNotEmpty() -> ErrorPanel()
                panel == Panel.CONTROLS -> Controls()
                panel == Panel.TRACKS -> TracksPanel()
                panel == Panel.EPISODES -> EpisodesPanel()
                seekTarget != null -> Box(
                    Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .background(BottomScrim)
                        .padding(horizontal = TvDimens.OverscanHorizontal, vertical = TvDimens.OverscanVertical),
                ) { Timeline() }
            }
        }
    }

    @Composable
    private fun BoxScope.TitleBlock() {
        val req = request ?: return
        Column(
            Modifier
                .align(Alignment.TopStart)
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color(0xDD0B0B0D), Color.Transparent)))
                .padding(horizontal = TvDimens.OverscanHorizontal, vertical = TvDimens.OverscanVertical),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(req.title, style = MaterialTheme.typography.headlineMedium, color = TvColors.TextPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (req.isSeries && req.episodeNum > 0) {
                Text(
                    "S${req.seasonNum} · E${req.episodeNum}" + if (req.episodeTitle.isBlank()) "" else " — ${req.episodeTitle}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = TvColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }

    @Composable
    private fun Timeline() {
        val duration = state.durationMs.coerceAtLeast(1L).toFloat()
        val position = seekTarget ?: state.positionMs
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.fillMaxWidth().height(5.dp).clip(RoundedCornerShape(3.dp)).background(Color(0x38FFFFFF))) {
                Box(Modifier.fillMaxWidth((state.bufferedMs / duration).coerceIn(0f, 1f)).fillMaxHeight().background(Color(0x55FFFFFF)))
                Box(Modifier.fillMaxWidth((position / duration).coerceIn(0f, 1f)).fillMaxHeight().background(TvColors.Accent))
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(TrackLogic.formatTimeMs(position), style = MaterialTheme.typography.labelMedium, color = TvColors.TextPrimary)
                Text(TrackLogic.formatTimeMs(state.durationMs), style = MaterialTheme.typography.labelMedium, color = TvColors.TextSecondary)
            }
        }
    }

    @Composable
    private fun BoxScope.Controls() {
        val playFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { playFocus.requestFocus() }
        }
        TitleBlock()
        Column(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .background(BottomScrim)
                .padding(horizontal = TvDimens.OverscanHorizontal, vertical = TvDimens.OverscanVertical),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Timeline()
            Row(
                Modifier.fillMaxWidth().focusGroup(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TvActionButton(label = "-10s", icon = Icons.Rounded.Replay10, onClick = { seekBy(-10_000L) })
                TvActionButton(
                    label = if (state.paused) "Play" else "Pause",
                    icon = if (state.paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                    primary = true,
                    onClick = ::togglePlay,
                    modifier = Modifier.focusRequester(playFocus),
                )
                TvActionButton(label = "+10s", icon = Icons.Rounded.Forward10, onClick = { seekBy(10_000L) })
                next?.let { TvActionButton(label = "Next Ep", icon = Icons.Rounded.SkipNext, onClick = { play(it) }) }
                Spacer(Modifier.weight(1f))
                if (episodes.size > 1) {
                    TvActionButton(
                        label = "Episodes (${episodes.size})",
                        icon = Icons.AutoMirrored.Rounded.List,
                        onClick = { panel = Panel.EPISODES },
                    )
                }
                if (state.audio.isNotEmpty() || state.qualities.isNotEmpty()) {
                    TvActionButton(
                        label = "Audio / Subs / Quality",
                        icon = Icons.Rounded.Subtitles,
                        onClick = { panel = Panel.TRACKS },
                    )
                }
            }
        }
    }

    @Composable
    private fun BoxScope.TracksPanel() {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
        val audio = state.audio
        val subtitles = state.subtitles
        // Highest first, one entry per resolution.
        val qualities = state.qualities.sortedByDescending { it.label.filter(Char::isDigit).toIntOrNull() ?: 0 }.distinctBy { it.label }
        SidePanel {
            section("Audio", audio, focus.takeIf { audio.isNotEmpty() }) { player.command("setAudio", "index" to it.index) }
            if (subtitles.isNotEmpty()) {
                val off = VegaTrack(-1, "Off", subtitles.none { it.active })
                section("Subtitles", listOf(off) + subtitles) { player.command("setSubtitle", "index" to it.index) }
            }
            if (qualities.isNotEmpty()) {
                val auto = VegaTrack(-1, "Auto", state.autoQuality)
                val rows = listOf(auto) + qualities.map { it.copy(active = it.active && !state.autoQuality) }
                section("Quality", rows, focus.takeIf { audio.isEmpty() }) {
                    if (it.index < 0) player.command("setQuality", "quality" to "auto") else player.command("setQuality", "index" to it.index)
                }
            }
        }
    }

    private fun androidx.compose.foundation.lazy.LazyListScope.section(
        title: String,
        tracks: List<VegaTrack>,
        focus: FocusRequester? = null,
        onPick: (VegaTrack) -> Unit,
    ) {
        if (tracks.isEmpty()) return
        item(key = title) {
            Text(title, style = MaterialTheme.typography.titleMedium, color = TvColors.TextPrimary, modifier = Modifier.padding(top = 10.dp))
        }
        val start = tracks.indexOfFirst { it.active }.coerceAtLeast(0)
        items(tracks.size, key = { "$title:${tracks[it].index}" }) { i ->
            val track = tracks[i]
            TvFilterChip(
                label = track.label,
                selected = track.active,
                onClick = { onPick(track) },
                modifier = if (focus != null && i == start) Modifier.focusRequester(focus) else Modifier,
            )
        }
    }

    @Composable
    private fun BoxScope.EpisodesPanel() {
        val rows = episodes
        val current = rows.indexOfFirst { it.id == request?.contentId }.coerceAtLeast(0)
        val focus = remember { FocusRequester() }
        val list = rememberLazyListState(initialFirstVisibleItemIndex = current)
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
        SidePanel(list) {
            item(key = "title") {
                Text("Season ${request?.seasonNum}", style = MaterialTheme.typography.titleMedium, color = TvColors.TextPrimary)
            }
            items(rows, key = { it.id }) { episode ->
                TvFilterChip(
                    label = "${episode.num}. ${episode.title.ifBlank { "Episode ${episode.num}" }}",
                    selected = episode.id == request?.contentId,
                    onClick = { play(episode) },
                    modifier = if (episode.id == rows[current].id) Modifier.focusRequester(focus) else Modifier,
                )
            }
        }
    }

    @Composable
    private fun BoxScope.SidePanel(
        state: androidx.compose.foundation.lazy.LazyListState = rememberLazyListState(),
        content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
    ) {
        LazyColumn(
            state = state,
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight()
                .width(400.dp)
                .background(Color(0xF2111116))
                .padding(horizontal = 24.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = TvDimens.OverscanVertical),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            content = content,
        )
    }

    @Composable
    private fun ErrorPanel() {
        val focus = remember { FocusRequester() }
        LaunchedEffect(Unit) {
            withFrameNanos { }
            runCatching { focus.requestFocus() }
        }
        Column(
            Modifier.fillMaxSize().background(TvColors.Canvas).padding(TvDimens.OverscanHorizontal),
            verticalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterVertically),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(error, style = MaterialTheme.typography.titleLarge, color = TvColors.TextPrimary, textAlign = TextAlign.Center)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    label = "Try again",
                    primary = true,
                    onClick = { player.resume(); start() },
                    modifier = Modifier.focusRequester(focus),
                )
                TvActionButton(label = "Back", onClick = ::finish)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (::player.isInitialized && error.isEmpty()) player.resume()
    }

    override fun onStop() {
        if (::player.isInitialized) {
            session.save()
            player.pause()
        }
        super.onStop()
    }

    override fun onDestroy() {
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    companion object {
        private const val CONTROLS_MS = 4_500L
        private const val START_TIMEOUT_MS = 30_000L
        private val BottomScrim = Brush.verticalGradient(listOf(Color.Transparent, Color(0xEE0B0B0D)))

        fun createIntent(context: Context, request: PlayRequest): Intent =
            Intent(context, TvVegaPlayerActivity::class.java).putPlayRequest(request)
    }
}
