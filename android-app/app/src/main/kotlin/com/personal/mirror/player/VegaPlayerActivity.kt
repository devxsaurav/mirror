package com.personal.mirror.player

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.personal.mirror.MirrorApp
import com.personal.mirror.data.vegaplay.VegaPlaySession
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.playRequest
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.putPlayRequest
import com.personal.mirror.data.vegaplay.VegaPlayer
import com.personal.mirror.ui.components.MirrorImage
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Full-screen landscape playback for VegaPlay titles. The site's player supplies the touch
 * controls; Mirror covers its start-up, keeps the viewer's progress, and leaves on Back.
 */
class VegaPlayerActivity : ComponentActivity() {
    private lateinit var player: VegaPlayer
    private lateinit var session: VegaPlaySession
    private var covered by mutableStateOf(true)
    private var error by mutableStateOf("")
    private var startTimeout: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = MirrorApp.instance
        val request = intent.playRequest()
        // After process death nobody is signed in, so there is no one to play for.
        if (request == null || app.local.session.value == null) {
            finish()
            return
        }
        enableEdgeToEdge()
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        hideSystemBars()

        session = VegaPlaySession(request, app.local, app.api, app.local.captureOwner())
        player = VegaPlayer(this, siteControls = true)
        player.onState = { state ->
            if (state.error.isNotBlank()) {
                fail(state.error)
            } else {
                if (state.started && covered) {
                    covered = false
                    startTimeout?.cancel()
                }
                if (session.onState(state)) loadEpisodes()
            }
        }
        setContent { MirrorTheme { Screen() } }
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
        val prefs = MirrorApp.instance.prefs.currentTrackPrefs()
        if (!player.load(session.request.contentId, session.resumeMs, prefs.audioLang, prefs.subtitleLang)) {
            fail("Android System WebView is missing or turned off on this device.")
            return
        }
        startTimeout?.cancel()
        startTimeout = lifecycleScope.launch {
            // Past this the site may be waiting for a tap, so show it rather than a spinner.
            delay(START_TIMEOUT_MS)
            covered = false
        }
    }

    private fun loadEpisodes() {
        lifecycleScope.launch { runCatching { session.loadEpisodes() } }
    }

    private fun fail(message: String) {
        startTimeout?.cancel()
        session.save()
        player.pause()
        error = message
    }

    @Composable
    private fun Screen() {
        Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
            AndroidView(factory = { player }, modifier = Modifier.fillMaxSize())
            AnimatedVisibility(covered && error.isEmpty(), enter = EnterTransition.None, exit = fadeOut()) {
                Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                    MirrorImage(session.request.backdrop, null, Modifier.fillMaxSize())
                    Box(Modifier.fillMaxSize().background(Color(0x990B0B0D)))
                    CircularProgressIndicator(color = MirrorColors.Accent, strokeWidth = 3.dp, modifier = Modifier.size(44.dp))
                }
            }
            if (error.isNotEmpty()) {
                Column(
                    Modifier.fillMaxSize().background(MirrorColors.Canvas).padding(32.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(error, style = MaterialTheme.typography.bodyLarge, color = MirrorColors.TextPrimary, textAlign = TextAlign.Center)
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { player.resume(); start() },
                            colors = ButtonDefaults.buttonColors(MirrorColors.ActionPrimaryBg, MirrorColors.ActionPrimaryFg),
                        ) { Text("Try again") }
                        OutlinedButton(onClick = ::finish) { Text("Back", color = MirrorColors.TextPrimary) }
                    }
                }
            }
        }
    }

    private fun hideSystemBars() {
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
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
        private const val START_TIMEOUT_MS = 20_000L

        fun createIntent(context: Context, request: PlayRequest): Intent =
            Intent(context, VegaPlayerActivity::class.java).putPlayRequest(request)
    }
}
