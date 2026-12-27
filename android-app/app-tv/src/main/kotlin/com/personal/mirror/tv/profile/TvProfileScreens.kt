package com.personal.mirror.tv.profile

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.Profile
import com.personal.mirror.data.local.ProfileAvatars
import com.personal.mirror.data.local.ProfileImages
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.data.local.ProfileWithRecovery
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvConfirmDialog
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.theme.TvColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface Step {
    data object Picker : Step
    data class Unlock(val profile: Profile) : Step
    data class Recover(val profile: Profile) : Step
    data class Manage(val profileId: String? = null) : Step
    data class VerifyManage(val profile: Profile) : Step
    data class Edit(val profile: Profile?, val pin: String?) : Step
    data class ShowCode(val code: String, val next: Step) : Step
}

/**
 * Picker, PIN, recovery and profile management.
 *
 * @param manageOnly opened from Settings while a viewer is signed in; Back returns there.
 * @param onPicked runs after a viewer was chosen and unlocked.
 * @param onWatchPrivately set when a cast is waiting, to play it without any history.
 */
@Composable
internal fun TvProfileFlow(
    local: LocalRepository,
    shareAvailable: Boolean,
    manageOnly: Boolean = false,
    title: String = "Who’s watching?",
    onClose: () -> Unit = {},
    onPicked: () -> Unit = {},
    onWatchPrivately: (() -> Unit)? = null,
) {
    val profiles by local.profiles.collectAsState()
    val session by local.session.collectAsState()
    val lastSelected by local.lastSelectedProfileId.collectAsState()
    val scope = rememberCoroutineScope()
    // A single locked profile opens on its PIN pad; Back from there reaches the picker.
    var step by remember {
        mutableStateOf<Step>(
            when {
                manageOnly -> Step.Manage()
                onWatchPrivately == null && profiles.singleOrNull()?.isLocked == true ->
                    Step.Unlock(profiles.single())
                else -> Step.Picker
            },
        )
    }
    var message by remember { mutableStateOf<String?>(null) }

    fun pick(profile: Profile) {
        message = null
        when {
            // The signed-in viewer was already unlocked.
            session?.profileId == profile.id -> onPicked()
            profile.isLocked -> step = Step.Unlock(profile)
            else -> scope.launch {
                val result = local.activate(profile.id)
                if (result is ProfileResult.Success) onPicked() else message = profileErrorMessage(result)
            }
        }
    }

    fun manage(profile: Profile) {
        step = if (profile.isLocked) Step.VerifyManage(profile) else Step.Edit(profile, null)
    }

    // A profile added straight from the picker returns there.
    fun afterEdit(edit: Step.Edit): Step =
        if (edit.profile == null && !manageOnly) Step.Picker else Step.Manage()

    val manageRoot = if (manageOnly) null else Step.Picker
    BackHandler(enabled = step != Step.Picker || manageOnly || onWatchPrivately != null) {
        step = when (val current = step) {
            is Step.Recover -> Step.Unlock(current.profile)
            is Step.ShowCode -> current.next
            is Step.Edit -> afterEdit(current)
            is Step.VerifyManage -> Step.Manage()
            is Step.Manage -> manageRoot ?: run {
                onClose()
                current
            }
            is Step.Unlock -> Step.Picker
            Step.Picker -> {
                onClose()
                current
            }
        }
    }

    when (val current = step) {
        Step.Picker -> TvPicker(
            title = title,
            profiles = profiles,
            focusId = lastSelected,
            message = message,
            onPick = ::pick,
            onAdd = { step = Step.Edit(null, null) }.takeIf { onWatchPrivately == null },
            onManage = { step = Step.Manage() }.takeIf { onWatchPrivately == null },
            onWatchPrivately = onWatchPrivately,
        )

        is Step.Unlock -> TvProfilePage(
            title = current.profile.name,
            subtitle = "Enter the profile PIN",
        ) {
            TvAvatar(current.profile.avatarId, current.profile.name, 72.dp)
            TvPinPad(
                onPin = { pin ->
                    local.activate(current.profile.id, pin).toPinOutcome { onPicked() }
                },
                footer = {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        TvActionButton("Back", onClick = { step = Step.Picker })
                        TvActionButton("Forgot PIN", onClick = { step = Step.Recover(current.profile) })
                    }
                },
            )
        }

        is Step.Recover -> TvRecover(
            local = local,
            profile = current.profile,
            onDone = { code -> step = code?.let { Step.ShowCode(it, Step.Unlock(current.profile)) } ?: Step.Picker },
            onCancel = { step = Step.Unlock(current.profile) },
        )

        is Step.Manage -> TvProfilePage(title = "Manage profiles", subtitle = "Choose a profile to change") {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(18.dp),
                contentPadding = PaddingValues(12.dp),
            ) {
                items(profiles, key = { it.id }) { profile ->
                    TvProfileTile(
                        name = profile.name,
                        avatarId = profile.avatarId,
                        locked = profile.isLocked,
                        detail = "Make it yours".takeIf { profiles.size == 1 },
                        onClick = { manage(profile) },
                    )
                }
            }
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    "Add profile",
                    icon = Icons.Rounded.Add,
                    primary = true,
                    modifier = Modifier.focusRequester(first),
                    onClick = { step = Step.Edit(null, null) },
                )
                TvActionButton("Done", onClick = { manageRoot?.let { step = it } ?: onClose() })
            }
        }

        is Step.VerifyManage -> TvProfilePage(
            title = current.profile.name,
            subtitle = "Enter the current PIN to manage this profile",
        ) {
            TvPinPad(
                // A change with nothing to change only checks the PIN.
                onPin = { pin ->
                    local.updateProfile(current.profile.id, pin = pin)
                        .toPinOutcome { step = Step.Edit(current.profile, pin) }
                },
                footer = {
                    TvActionButton("Cancel", onClick = { step = Step.Manage() })
                },
            )
        }

        is Step.Edit -> TvProfileEditor(
            local = local,
            profile = current.profile,
            pin = current.pin,
            shareAvailable = shareAvailable,
            onDone = { code ->
                val next = afterEdit(current)
                step = code?.let { Step.ShowCode(it, next) } ?: next
            },
        )

        is Step.ShowCode -> TvProfilePage(
            title = "Write down your recovery code",
            subtitle = "It resets a forgotten PIN and is shown only once.",
        ) {
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            Text(current.code, style = MaterialTheme.typography.headlineLarge, color = TvColors.Accent)
            TvActionButton(
                "I’ve saved it",
                primary = true,
                modifier = Modifier.focusRequester(first),
                onClick = { step = current.next },
            )
        }
    }
}

@Composable
private fun TvPicker(
    title: String,
    profiles: List<Profile>,
    focusId: String?,
    message: String?,
    onPick: (Profile) -> Unit,
    onAdd: (() -> Unit)?,
    onManage: (() -> Unit)?,
    onWatchPrivately: (() -> Unit)?,
) {
    val first = remember { FocusRequester() }
    val target = profiles.indexOfFirst { it.id == focusId }.coerceAtLeast(0)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = (target - 2).coerceAtLeast(0))
    LaunchedEffect(profiles.size) { runCatching { first.requestFocus() } }

    TvProfilePage(
        title = title,
        subtitle = message ?: onWatchPrivately?.let {
            "Choose who keeps this cast in their history, or watch without saving it."
        },
    ) {
        LazyRow(
            state = listState,
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(12.dp),
        ) {
            items(profiles, key = { it.id }) { profile ->
                TvProfileTile(
                    name = profile.name,
                    avatarId = profile.avatarId,
                    locked = profile.isLocked,
                    onClick = { onPick(profile) },
                    modifier = if (profiles.indexOf(profile) == target) {
                        Modifier.focusRequester(first)
                    } else {
                        Modifier
                    },
                )
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (onAdd != null) TvActionButton("Add profile", icon = Icons.Rounded.Add, onClick = onAdd)
            if (onManage != null) TvActionButton("Manage profiles", onClick = onManage)
            if (onWatchPrivately != null) {
                TvActionButton("Watch without history", onClick = onWatchPrivately)
            }
        }
    }
}

@Composable
private fun TvTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    keyboardType: KeyboardType = KeyboardType.Text,
) {
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(
            onDone = {
                keyboard?.hide()
                focusManager.moveFocus(FocusDirection.Down)
            },
        ),
        // Text fields swallow vertical D-pad presses, which would trap a remote.
        modifier = modifier.width(420.dp).onPreviewKeyEvent { event ->
            val direction = when (event.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> FocusDirection.Up
                KeyEvent.KEYCODE_DPAD_DOWN -> FocusDirection.Down
                else -> return@onPreviewKeyEvent false
            }
            if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
            true
        },
    )
}

@Composable
private fun TvRecover(
    local: LocalRepository,
    profile: Profile,
    onDone: (String?) -> Unit,
    onCancel: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    var newPinStage by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    if (newPinStage) {
        TvNewPin(
            title = "New PIN for ${profile.name}",
            onCancel = onCancel,
            onPin = { pin ->
                val result = local.resetPinWithRecovery(profile.id, code, pin)
                if (result is ProfileResult.WrongPin) {
                    newPinStage = false
                    error = "That recovery code didn’t match."
                    PinOutcome.Accepted
                } else {
                    result.toPinOutcome { onDone(it.recoveryCode) }
                }
            },
        )
        return
    }
    TvProfilePage(
        title = "Forgot PIN",
        subtitle = error ?: "Enter the recovery code you saved for ${profile.name}. " +
            "Without it the PIN can’t be reset.",
    ) {
        val first = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
        TvTextInput(code, { code = it }, "Recovery code", Modifier.focusRequester(first))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvActionButton(
                "Continue",
                primary = true,
                enabled = code.isNotBlank(),
                onClick = { newPinStage = true },
            )
            TvActionButton("Cancel", onClick = onCancel)
        }
    }
}

/** Asks for a PIN twice; [onPin] receives it only when both entries match. */
@Composable
private fun TvNewPin(
    title: String,
    onPin: suspend (String) -> PinOutcome,
    onCancel: () -> Unit,
) {
    var chosen by remember { mutableStateOf<String?>(null) }
    var mismatch by remember { mutableStateOf(false) }
    TvProfilePage(
        title = title,
        subtitle = when {
            mismatch -> "The PINs didn’t match. Start again."
            chosen == null -> "Choose a four-digit PIN"
            else -> "Enter the same PIN again"
        },
    ) {
        TvPinPad(
            onPin = { pin ->
                val first = chosen
                when {
                    first == null -> {
                        chosen = pin
                        mismatch = false
                        PinOutcome.Accepted
                    }
                    first != pin -> {
                        chosen = null
                        mismatch = true
                        PinOutcome.Accepted
                    }
                    else -> onPin(pin)
                }
            },
            footer = { TvActionButton("Cancel", onClick = onCancel) },
        )
    }
}

private enum class PinChange { NONE, SET, REMOVE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvProfileEditor(
    local: LocalRepository,
    profile: Profile?,
    pin: String?,
    shareAvailable: Boolean,
    onDone: (recoveryCode: String?) -> Unit,
) {
    val profiles by local.profiles.collectAsState()
    val scope = rememberCoroutineScope()
    val takenNames = remember(profiles) { profiles.filter { it.id != profile?.id }.map { it.name.lowercase() } }
    var name by remember {
        mutableStateOf(
            profile?.name ?: ProfileAvatars.SUGGESTED_NAMES.firstOrNull { it.lowercase() !in takenNames }.orEmpty(),
        )
    }
    var avatarId by remember {
        mutableStateOf(
            profile?.avatarId
                ?: ProfileAvatars.ALL.firstOrNull { id -> profiles.none { it.avatarId == id } }
                ?: ProfileAvatars.ALL.first(),
        )
    }
    var share by remember { mutableStateOf(profile?.shareActivity ?: false) }
    var pinChange by remember { mutableStateOf(PinChange.NONE) }
    var wantsRecovery by remember { mutableStateOf(true) }
    var choosingPin by remember { mutableStateOf(false) }
    var urlOpen by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf(false) }
    var urlPreview by remember { mutableStateOf<String?>(null) }
    var urlError by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val locked = profile?.isLocked == true

    fun save(newPin: String?) {
        saving = true
        error = null
        scope.launch {
            fun fail(result: ProfileResult<*>) {
                error = profileErrorMessage(result)
                saving = false
            }
            var recoveryCode: String? = null
            if (profile == null) {
                when (val created = local.createProfile(name, avatarId, newPin, newPin != null && wantsRecovery)) {
                    is ProfileResult.Success<ProfileWithRecovery> -> {
                        recoveryCode = created.value.recoveryCode
                        if (share) local.updateProfile(created.value.profile.id, shareActivity = true, pin = newPin)
                    }
                    else -> return@launch fail(created)
                }
            } else {
                val updated = local.updateProfile(profile.id, name, avatarId, share, pin)
                if (updated !is ProfileResult.Success) return@launch fail(updated)
                if (pinChange == PinChange.SET && newPin != null) {
                    when (val set = local.setPin(profile.id, newPin, pin, wantsRecovery)) {
                        is ProfileResult.Success<ProfileWithRecovery> -> recoveryCode = set.value.recoveryCode
                        else -> return@launch fail(set)
                    }
                } else if (pinChange == PinChange.REMOVE && pin != null) {
                    val removed = local.removePin(profile.id, pin)
                    if (removed !is ProfileResult.Success) return@launch fail(removed)
                }
            }
            onDone(recoveryCode)
        }
    }

    fun loadPreview() {
        loading = true
        urlError = null
        urlPreview = null
        scope.launch {
            try {
                urlPreview = ProfileImages.preview(url)
            } catch (cancelled: CancellationException) {
                // The overall request timeout arrives as a cancellation too.
                if (cancelled !is kotlinx.coroutines.TimeoutCancellationException) throw cancelled
                urlError = "Loading took too long. Retry or choose a preset."
            } catch (failure: Exception) {
                urlError = failure.message ?: "Could not load image. Retry or choose a preset."
            }
            loading = false
        }
    }

    if (choosingPin) {
        BackHandler { choosingPin = false }
        TvNewPin(
            title = "Lock ${name.trim()}",
            onCancel = { choosingPin = false },
            onPin = { newPin ->
                choosingPin = false
                save(newPin)
                PinOutcome.Accepted
            },
        )
        return
    }

    val nameFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { nameFocus.requestFocus() } }

    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 60.dp, vertical = 27.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            TvAvatar(avatarId, name, 96.dp)
            Column {
                Text(
                    if (profile == null) "Add profile" else "Edit profile",
                    style = MaterialTheme.typography.headlineMedium,
                )
                TvTextInput(name, { name = it }, "Name", Modifier.focusRequester(nameFocus))
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ProfileAvatars.SUGGESTED_NAMES.filter { it.lowercase() !in takenNames }.forEach { suggestion ->
                TvFilterChip(label = suggestion, selected = name == suggestion, onClick = { name = suggestion })
            }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TvPresetAvatars.forEach { (id, _, description) ->
                TvFocusableSurface(
                    onClick = { avatarId = id },
                    shape = CircleShape,
                    selected = avatarId == id,
                    contentDescription = "$description picture",
                    borderColor = if (avatarId == id) TvColors.Accent else TvColors.HairlineSubtle,
                    scaleOnFocus = 1.12f,
                ) {
                    TvAvatar(id, description, 60.dp, Modifier.padding(4.dp))
                }
            }
            TvActionButton("Use image URL", onClick = { urlOpen = !urlOpen })
        }
        if (urlOpen) {
            TvTextInput(url, { url = it }, "https:// image link", keyboardType = KeyboardType.Uri)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val preview = urlPreview
                if (preview != null) TvAvatar(preview, name, 72.dp)
                TvActionButton(
                    label = when {
                        loading -> "Loading…"
                        urlError != null -> "Retry"
                        else -> "Preview"
                    },
                    enabled = !loading && url.isNotBlank(),
                    onClick = ::loadPreview,
                )
                if (preview != null) {
                    TvActionButton("Use this picture", primary = true, onClick = {
                        avatarId = preview
                        urlOpen = false
                    })
                }
                TvActionButton("Choose a preset", onClick = { urlOpen = false })
            }
            urlError?.let { Text(it, color = TvColors.Danger, style = MaterialTheme.typography.bodySmall) }
        }

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("PIN lock", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(140.dp))
            TvFilterChip(
                label = if (locked) "Keep PIN" else "Off",
                selected = pinChange == PinChange.NONE,
                onClick = { pinChange = PinChange.NONE },
            )
            TvFilterChip(
                label = if (locked) "Change PIN" else "Lock with PIN",
                selected = pinChange == PinChange.SET,
                onClick = { pinChange = PinChange.SET },
            )
            if (locked) {
                TvFilterChip(
                    label = "Remove PIN",
                    selected = pinChange == PinChange.REMOVE,
                    onClick = { pinChange = PinChange.REMOVE },
                )
            }
            if (pinChange == PinChange.SET) {
                TvFilterChip(
                    label = "Recovery code",
                    selected = wantsRecovery,
                    onClick = { wantsRecovery = !wantsRecovery },
                )
            }
        }
        if (shareAvailable) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Discord activity", style = MaterialTheme.typography.titleMedium, modifier = Modifier.width(140.dp))
                TvFilterChip(label = "Don’t share", selected = !share, onClick = { share = false })
                TvFilterChip(label = "Share what I watch", selected = share, onClick = { share = true })
            }
        }

        error?.let { Text(it, color = TvColors.Danger, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            TvActionButton(
                label = if (saving) "Saving…" else "Save",
                primary = true,
                enabled = !saving && name.isNotBlank(),
                onClick = { if (pinChange == PinChange.SET) choosingPin = true else save(null) },
            )
            TvActionButton("Cancel", onClick = { onDone(null) })
            if (profile != null && profiles.size > 1) {
                TvActionButton("Delete profile", danger = true, onClick = { confirmDelete = true })
            }
        }
    }

    if (profile != null) {
        TvConfirmDialog(
            visible = confirmDelete,
            title = "Delete ${profile.name}?",
            message = "${profile.name}’s watchlist, history, progress, searches and settings are removed " +
                "from this TV. Other profiles aren’t affected. This can’t be undone.",
            confirmLabel = "Delete ${profile.name}",
            onConfirm = {
                scope.launch {
                    val result = local.deleteProfile(profile.id, pin)
                    if (result is ProfileResult.Success) onDone(null) else error = profileErrorMessage(result)
                }
            },
            onDismiss = { confirmDelete = false },
        )
    }
}
