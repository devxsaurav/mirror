package com.personal.mirror.ui.profiles

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.data.local.ProfileSession
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.theme.MirrorColors

/**
 * Nothing personal composes without a verified session. [content] is keyed on the session, so a
 * switch discards navigation, detail state, dialogs and caches in the same frame: the outgoing
 * viewer is never cross-faded.
 */
@Composable
internal fun ProfileGate(local: LocalRepository, content: @Composable (ProfileSession) -> Unit) {
    val ready by local.isReady.collectAsState()
    val profiles by local.profiles.collectAsState()
    val session by local.session.collectAsState()
    val lastSelected by local.lastSelectedProfileId.collectAsState()
    // The viewer picked a profile that still needs unlocking or activating.
    var targetId by rememberSaveable { mutableStateOf<String?>(null) }
    var dismissedSoleLock by rememberSaveable { mutableStateOf(false) }
    var manage by rememberSaveable { mutableStateOf(false) }
    var editorOpen by rememberSaveable { mutableStateOf(false) }
    var editorId by rememberSaveable { mutableStateOf<String?>(null) }
    var editorPin by remember { mutableStateOf<String?>(null) }
    var showSheet by remember { mutableStateOf(false) }

    fun edit(id: String?) {
        editorPin = null
        editorId = id
        editorOpen = true
    }

    fun switchTo(id: String) {
        showSheet = false
        manage = false
        targetId = id
        local.lock()
    }

    if (!ready) {
        Box(Modifier.fillMaxSize().background(MirrorColors.Canvas))
        return
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val prefs = remember { context.getSharedPreferences("profile_intro", android.content.Context.MODE_PRIVATE) }
    var intro by rememberSaveable {
        mutableStateOf(!prefs.getBoolean("seen", false) && profiles.singleOrNull()?.let {
            it.name == "Main" && !it.isLocked
        } == true)
    }
    var personalizing by rememberSaveable { mutableStateOf(false) }
    fun finishIntro() {
        prefs.edit().putBoolean("seen", true).apply()
        intro = false
        personalizing = false
    }
    if (intro && profiles.size == 1 && session != null) {
        if (personalizing) Entering("personalize") {
            ProfileEditorScreen(local, profiles.single(), profiles, null, firstRun = true, onDone = ::finishIntro)
        } else Entering("intro") { ProfileIntro { personalizing = true } }
        return
    }
    LaunchedEffect(Unit) { if (!prefs.getBoolean("seen", false)) finishIntro() }

    val editing = profiles.firstOrNull { it.id == editorId }
    val current = session
    val active = current?.let { s -> profiles.firstOrNull { it.id == s.profileId } }

    when {
        editorOpen && editing?.isLocked == true && editorPin == null -> Entering("managePin") {
            PinScreen(
                local = local,
                profile = editing,
                title = "Enter ${editing.name}'s PIN to manage it",
                verify = { pin -> local.updateProfile(editing.id, pin = pin) },
                onVerified = { editorPin = it },
                onBack = { editorOpen = false },
            )
        }
        editorOpen && (editorId == null || editing != null) -> Entering("editor") {
            ProfileEditorScreen(local, editing, profiles, editorPin) {
                editorOpen = false
                editorPin = null
            }
        }
        manage -> Entering("manage") {
            ManageProfilesScreen(profiles, onEdit = { edit(it.id) }, onAdd = { edit(null) }, onBack = { manage = false })
        }
        current != null && active != null -> {
            LaunchedEffect(current) {
                targetId = null
                dismissedSoleLock = false
            }
            key(current) {
                Entering("app") {
                    CompositionLocalProvider(
                        LocalProfileUi provides ProfileUi(active, profiles.size) { showSheet = true },
                    ) { content(current) }
                    if (showSheet) {
                        ProfileSwitchSheet(
                            profiles = profiles,
                            activeId = active.id,
                            onSwitch = { switchTo(it.id) },
                            onEditActive = { showSheet = false; edit(active.id) },
                            onAdd = { showSheet = false; edit(null) },
                            onManage = { showSheet = false; manage = true },
                            onDismiss = { showSheet = false },
                        )
                    }
                }
            }
        }
        else -> {
            val sole = profiles.singleOrNull()?.takeIf { it.isLocked && !dismissedSoleLock }
            val target = profiles.firstOrNull { it.id == targetId } ?: sole
            when {
                target != null && target.isLocked -> Entering("unlock-${target.id}") {
                    PinScreen(
                        local = local,
                        profile = target,
                        title = "Enter ${target.name}'s PIN",
                        verify = { pin -> local.activate(target.id, pin) },
                        onVerified = { targetId = null },
                        onBack = {
                            targetId = null
                            dismissedSoleLock = true
                        },
                    )
                }
                target != null -> {
                    val motion = rememberAnimationsEnabled()
                    val reveal = remember(target.id) { Animatable(if (motion) 0f else 1f) }
                    Column(Modifier.fillMaxSize().background(MirrorColors.Canvas),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                        ProfileAvatar(target.avatarId, target.name, 108.dp, Modifier.graphicsLayer {
                            scaleX = .68f + .32f * reveal.value
                            scaleY = scaleX
                            alpha = reveal.value
                        })
                        Spacer(Modifier.height(18.dp))
                        androidx.compose.material3.Text(target.name, color = MirrorColors.TextPrimary)
                    }
                    LaunchedEffect(target.id) {
                        if (motion) reveal.animateTo(1f, tween(310))
                        if (local.activate(target.id) !is ProfileResult.Success) targetId = null
                    }
                }
                else -> Entering("picker") {
                    ProfilePickerScreen(
                        profiles = profiles,
                        lastSelectedId = lastSelected,
                        // Locked profiles go to the PIN screen; others activate in the branch above.
                        onPick = { picked -> targetId = picked.id },
                        onAdd = { edit(null) },
                        onManage = { manage = true },
                    )
                }
            }
        }
    }
}

/** Fades and lifts an incoming surface over the canvas. There is deliberately no exit animation. */
@Composable
private fun Entering(label: String, content: @Composable () -> Unit) {
    val animate = rememberAnimationsEnabled()
    key(label) {
        val progress = remember { Animatable(if (animate) 0f else 1f) }
        LaunchedEffect(Unit) { progress.animateTo(1f, tween(240)) }
        // The app Scaffold is already opaque. Only draw a backdrop during entry.
        Box(Modifier.fillMaxSize().drawBehind {
            if (progress.value < 1f) drawRect(MirrorColors.Canvas)
        }) {
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    alpha = progress.value
                    translationY = (1f - progress.value) * 16.dp.toPx()
                },
            ) { content() }
        }
    }
}
