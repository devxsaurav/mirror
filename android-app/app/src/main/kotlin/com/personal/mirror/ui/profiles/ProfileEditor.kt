package com.personal.mirror.ui.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.Profile
import com.personal.mirror.data.local.ProfileAvatars
import com.personal.mirror.data.local.ProfileImages
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.ui.theme.MirrorColors
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Creates a profile ([profile] null) or edits one. [currentPin] is the already verified PIN of a
 * locked profile; the gate asks for it before this screen opens.
 */
@Composable
internal fun ProfileEditorScreen(
    local: LocalRepository,
    profile: Profile?,
    profiles: List<Profile>,
    currentPin: String?,
    firstRun: Boolean = false,
    onDone: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    BackHandler(onBack = onDone)
    var name by rememberSaveable { mutableStateOf(if (firstRun) "" else profile?.name.orEmpty()) }
    var avatarId by rememberSaveable {
        mutableStateOf(
            profile?.avatarId
                ?: AvatarPresets.map { it.first }.firstOrNull { id -> profiles.none { it.avatarId == id } }
                ?: AvatarPresets.first().first,
        )
    }
    var wantsPin by rememberSaveable { mutableStateOf(false) }
    var withRecovery by rememberSaveable { mutableStateOf(true) }
    // PINs stay in memory only; they are never written to saved instance state.
    var pin by remember { mutableStateOf("") }
    var pinConfirm by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var recoveryCode by remember { mutableStateOf<String?>(null) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmRemovePin by remember { mutableStateOf(false) }
    val locked = profile?.isLocked == true

    fun save() {
        val clean = name.trim()
        if (clean.isEmpty()) {
            error = "Enter a name."
            return
        }
        if (wantsPin && (pin.length != PIN_LENGTH || pin != pinConfirm)) {
            error = if (pin.length != PIN_LENGTH) "Use four digits." else "The PINs don't match."
            return
        }
        busy = true
        error = null
        scope.launch {
            val result: ProfileResult<*> = if (profile == null) {
                local.createProfile(clean, avatarId, pin.takeIf { wantsPin }, wantsPin && withRecovery)
            } else {
                val updated = local.updateProfile(profile.id, name = clean, avatarId = avatarId, pin = currentPin)
                if (updated is ProfileResult.Success && wantsPin) {
                    local.setPin(profile.id, pin, currentPin, withRecovery)
                } else {
                    updated
                }
            }
            busy = false
            if (result is ProfileResult.Success) {
                val code = (result.value as? com.personal.mirror.data.local.ProfileWithRecovery)?.recoveryCode
                if (code != null) recoveryCode = code else onDone()
            } else {
                error = profileError(result)
            }
        }
    }

    Column(Modifier.fillMaxSize().background(MirrorColors.Canvas).safeDrawingPadding().imePadding()) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onDone) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = MirrorColors.TextPrimary)
            }
            Text(
                if (firstRun) "Create your profile" else if (profile == null) "Add profile" else "Edit profile",
                style = MaterialTheme.typography.titleLarge,
                color = MirrorColors.TextPrimary,
                modifier = Modifier.padding(start = 8.dp).semantics { heading() },
            )
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedContent(
                targetState = avatarId,
                transitionSpec = { (scaleIn(initialScale = 0.86f) + fadeIn()) togetherWith (scaleOut(targetScale = 1.08f) + fadeOut()) },
                label = "avatarPreview",
            ) { id -> ProfileAvatar(id, name, 120.dp) }
            if (firstRun) Text("Your watchlist and history will stay with you.",
                Modifier.padding(top = 14.dp), color = MirrorColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(20.dp))
            Column(Modifier.widthIn(max = 420.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(32); error = null },
                    label = { Text("Name") },
                    shape = RoundedCornerShape(16.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = MirrorColors.Accent,
                        focusedLabelColor = MirrorColors.Accent,
                        unfocusedContainerColor = MirrorColors.Surface1,
                        focusedContainerColor = MirrorColors.Surface1,
                    ),
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Words),
                    modifier = Modifier.fillMaxWidth(),
                )
                val suggestions = ProfileAvatars.SUGGESTED_NAMES.filter { s -> profiles.none { it.name.equals(s, ignoreCase = true) } }
                if ((firstRun || profile == null) && suggestions.isNotEmpty()) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        suggestions.forEach { suggestion ->
                            FilterChip(
                                selected = name == suggestion,
                                onClick = { name = suggestion; error = null },
                                label = { Text(suggestion, color = LocalContentColor.current) },
                                shape = RoundedCornerShape(50),
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = MirrorColors.AccentMuted,
                                    selectedLabelColor = MirrorColors.Accent,
                                    labelColor = MirrorColors.TextSecondary,
                                ),
                            )
                        }
                    }
                }

                SectionLabel("Avatar")
                AvatarChooser(avatarId) { avatarId = it }
                ImageUrlPicker(onConfirmed = { avatarId = it })

                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MirrorColors.Surface1)
                        .toggleable(wantsPin, role = Role.Switch) { wantsPin = it; pin = ""; pinConfirm = "" }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(if (locked) "Change PIN" else "Require a PIN", Modifier.weight(1f), color = MirrorColors.TextPrimary)
                    Switch(checked = wantsPin, onCheckedChange = null, colors = SwitchDefaults.colors(
                        checkedTrackColor = MirrorColors.Accent, checkedThumbColor = MirrorColors.Canvas,
                    ))
                }
                AnimatedVisibility(wantsPin) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PinField(pin, { pin = it; error = null }, "4-digit PIN")
                        PinField(pinConfirm, { pinConfirm = it; error = null }, "Confirm PIN")
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                .toggleable(withRecovery, role = Role.Checkbox) { withRecovery = it },
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Checkbox(checked = withRecovery, onCheckedChange = null)
                            Text("Give me an offline recovery code", Modifier.padding(start = 12.dp), color = MirrorColors.TextPrimary)
                        }
                        Text(
                            "A PIN keeps casual viewers out. It doesn't encrypt downloads.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MirrorColors.TextTertiary,
                        )
                    }
                }
                if (locked) {
                    TextButton(onClick = { confirmRemovePin = true }) { Text("Remove PIN", color = MirrorColors.TextSecondary) }
                }
                if (profile != null && profiles.size > 1) {
                    TextButton(onClick = { confirmDelete = true }) { Text("Delete profile", color = MirrorColors.Danger) }
                }
                Spacer(Modifier.height(8.dp))
            }
        }
        Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            error?.let { Text(it, color = MirrorColors.Danger, modifier = Modifier.padding(bottom = 8.dp)) }
            ProfileAction(
                label = if (firstRun || profile == null) "Create profile" else "Save changes",
                enabled = name.isNotBlank(), busy = busy, onClick = ::save,
            )
            if (firstRun) TextButton(onClick = onDone, enabled = !busy) {
                Text("Keep Main for now", color = MirrorColors.TextSecondary)
            }
        }
    }

    recoveryCode?.let { RecoveryCodeDialog(it, onDone) }

    if (confirmRemovePin && profile != null && currentPin != null) {
        AlertDialog(
            onDismissRequest = { confirmRemovePin = false },
            containerColor = MirrorColors.Surface1,
            title = { Text("Remove ${profile.name}'s PIN?") },
            text = { Text("Anyone using this phone will be able to open this profile.") },
            dismissButton = { TextButton(onClick = { confirmRemovePin = false }) { Text("Keep PIN") } },
            confirmButton = {
                TextButton(onClick = {
                    confirmRemovePin = false
                    scope.launch {
                        val result = local.removePin(profile.id, currentPin)
                        if (result is ProfileResult.Success) onDone() else error = profileError(result)
                    }
                }) { Text("Remove PIN", color = MirrorColors.Danger) }
            },
        )
    }

    if (confirmDelete && profile != null) {
        var typed by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            containerColor = MirrorColors.Surface1,
            title = { Text("Delete ${profile.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        "This removes ${profile.name}'s watchlist, History, resume positions, searches and settings. " +
                            "Downloads stay on this phone. Type the name to confirm.",
                    )
                    OutlinedTextField(typed, { typed = it }, singleLine = true, label = { Text("Profile name") })
                }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            confirmButton = {
                TextButton(
                    enabled = typed.trim() == profile.name,
                    onClick = {
                        confirmDelete = false
                        scope.launch {
                            val result = local.deleteProfile(profile.id, currentPin)
                            if (result is ProfileResult.Success) onDone() else error = profileError(result)
                        }
                    },
                ) { Text("Delete", color = if (typed.trim() == profile.name) MirrorColors.Danger else MirrorColors.TextTertiary) }
            },
        )
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MirrorColors.TextSecondary,
        modifier = Modifier.padding(top = 8.dp).semantics { heading() },
    )
}

@Composable
private fun AvatarChooser(selected: String, onSelect: (String) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = if (maxWidth >= 360.dp) 6 else 4
        val cell = maxWidth / columns
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            AvatarPresets.chunked(columns).forEach { row ->
                Row {
                    row.forEach { (id, _) ->
                        val isSelected = id == selected
                        Box(
                            Modifier.width(cell).aspectRatio(1f).padding(3.dp)
                                .clip(RoundedCornerShape(16.dp))
                                .border(2.dp, if (isSelected) MirrorColors.Accent else MirrorColors.Canvas, RoundedCornerShape(16.dp))
                                .selectable(isSelected, role = Role.RadioButton) { onSelect(id) }
                                .semantics { contentDescription = "$id avatar" },
                            contentAlignment = Alignment.Center,
                        ) { ProfileAvatar(id, id, cell - 14.dp) }
                    }
                }
            }
        }
    }
}

/** Fetches only on Preview. The link is never stored; confirming keeps the returned thumbnail. */
@Composable
private fun ImageUrlPicker(onConfirmed: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var open by remember { mutableStateOf(false) }
    var url by remember { mutableStateOf("") }
    var loading by remember { mutableStateOf<Job?>(null) }
    var preview by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }

    fun reset() {
        loading?.cancel()
        loading = null
        preview = null
        error = null
        url = ""
        open = false
    }

    TextButton(onClick = { if (open) reset() else open = true }) {
        Text(if (open) "Choose a preset" else "Use image URL", color = MirrorColors.Accent)
    }
    AnimatedVisibility(open) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = url,
                onValueChange = {
                    loading?.cancel()
                    loading = null
                    url = it
                    preview = null
                    error = null
                },
                label = { Text("HTTPS image link") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth(),
            )
            error?.let { Text(it, color = MirrorColors.Danger, style = MaterialTheme.typography.bodyMedium) }
            preview?.let { data ->
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    ProfileAvatar(data, "", 88.dp, Modifier.background(MirrorColors.Surface3))
                    Button(onClick = { onConfirmed(data); reset() }) { Text("Use this crop") }
                }
            }
            if (preview == null) {
                OutlinedButton(
                    enabled = url.isNotBlank() && loading == null,
                    onClick = {
                        error = null
                        loading = scope.launch {
                            try {
                                preview = ProfileImages.preview(url.trim())
                            } catch (timeout: kotlinx.coroutines.TimeoutCancellationException) {
                                error = "The image took too long. Retry or choose a preset."
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (failure: Exception) {
                                error = failure.message ?: "Could not load image. Retry or choose a preset."
                            }
                            loading = null
                        }
                    },
                ) { Text(if (loading != null) "Loading…" else if (error != null) "Retry" else "Preview") }
            }
        }
    }
}
