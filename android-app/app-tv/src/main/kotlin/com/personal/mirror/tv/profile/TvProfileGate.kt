package com.personal.mirror.tv.profile

import android.app.Activity
import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import com.personal.mirror.cast.CastPlayCommand
import com.personal.mirror.data.local.Profile
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.player.TvPlayerActivity
import com.personal.mirror.tv.ui.theme.TvColors

/** What the signed-in shell needs from the gate around it. */
internal class TvViewer(
    val profile: Profile,
    /** A cast accepted for this viewer that still has to start playing. */
    val pendingCast: CastPlayCommand?,
    val onCastStarted: () -> Unit,
    val onSwitchProfile: () -> Unit,
    val onManageProfiles: () -> Unit,
)

/**
 * Nothing personal is composed until a viewer is unlocked, and everything [content] remembers is
 * discarded when the session changes.
 */
@Composable
internal fun TvProfileGate(content: @Composable (TvViewer) -> Unit) {
    val app = TvMirrorApp.instance
    val context = LocalContext.current
    val ready by app.local.isReady.collectAsState()
    val session by app.local.session.collectAsState()
    val profiles by app.local.profiles.collectAsState()
    var manageOpen by remember { mutableStateOf(false) }
    var castChoice by remember { mutableStateOf<CastPlayCommand?>(null) }
    var pendingCast by remember { mutableStateOf<CastPlayCommand?>(null) }
    val active = profiles.firstOrNull { it.id == session?.profileId }

    LaunchedEffect(Unit) {
        app.castController.incomingPlay.collect { cmd ->
            if (app.castController.isPlayerForeground) return@collect
            val only = app.local.profiles.value.singleOrNull()
            // With one open profile there is nobody to choose between.
            if (only != null && !only.isLocked && app.local.session.value != null) {
                pendingCast = cmd
            } else {
                castChoice = cmd
            }
        }
    }

    LaunchedEffect(session) {
        if (session == null) {
            manageOpen = false
            pendingCast = null
        }
    }

    // Keep a locked viewer's screens out of the recent-apps preview.
    LaunchedEffect(active?.isLocked) {
        val window = (context as? Activity)?.window ?: return@LaunchedEffect
        if (active?.isLocked == true) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    Box(Modifier.fillMaxSize().background(TvColors.Canvas)) {
        val current = session
        when {
            !ready -> Unit
            current == null || active == null -> if (castChoice == null) {
                TvProfileFlow(local = app.local, shareAvailable = app.discord.available)
            }
            else -> key(current) {
                content(
                    TvViewer(
                        profile = active,
                        pendingCast = pendingCast,
                        onCastStarted = { pendingCast = null },
                        onSwitchProfile = { app.local.lock() },
                        onManageProfiles = { manageOpen = true },
                    ),
                )
            }
        }
    }

    if (manageOpen && session != null) {
        TvProfileDialog(onDismiss = { manageOpen = false }) {
            TvProfileFlow(
                local = app.local,
                shareAvailable = app.discord.available,
                manageOnly = true,
                onClose = { manageOpen = false },
            )
        }
    }

    // Always a dialog, so choosing a viewer (which changes the session) can't tear it down.
    castChoice?.let { cmd ->
        if (!ready) return@let
        TvProfileDialog(onDismiss = { castChoice = null }) {
            TvProfileFlow(
                local = app.local,
                shareAvailable = app.discord.available,
                title = "Who’s watching ${cmd.title}?",
                onClose = { castChoice = null },
                onPicked = {
                    pendingCast = cmd
                    castChoice = null
                },
                onWatchPrivately = {
                    castChoice = null
                    // Signing out first means nothing about this playback can be recorded.
                    app.local.lock()
                    context.startActivity(
                        TvPlayerActivity.createIntent(context, cmd.toPlayRequest(), cmd.sessionId),
                    )
                },
            )
        }
    }
}

@Composable
private fun TvProfileDialog(onDismiss: () -> Unit, content: @Composable () -> Unit) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
            securePolicy = SecureFlagPolicy.Inherit,
        ),
    ) {
        Box(Modifier.fillMaxSize().background(TvColors.Canvas)) { content() }
    }
}
