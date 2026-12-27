package com.personal.mirror.ui.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.Profile
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.ui.theme.MirrorColors
import kotlinx.coroutines.launch

/**
 * Unlocks [profile]. [verify] performs the protected action with the typed PIN, so the same screen
 * serves unlocking, managing and recovery. Back always returns to where the viewer came from.
 */
@Composable
internal fun PinScreen(
    local: LocalRepository,
    profile: Profile,
    title: String,
    verify: suspend (String) -> ProfileResult<*>,
    onVerified: (String) -> Unit,
    onBack: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var error by remember { mutableStateOf<String?>(null) }
    var retryAfter by remember { mutableLongStateOf(0L) }
    var recovering by rememberSaveable { mutableStateOf(false) }
    BackHandler { if (recovering) recovering = false else onBack() }

    Box(Modifier.fillMaxSize().background(MirrorColors.Canvas).safeDrawingPadding()) {
        IconButton(onClick = { if (recovering) recovering = false else onBack() }, modifier = Modifier.padding(8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = MirrorColors.TextPrimary)
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(56.dp))
            ProfileAvatar(profile.avatarId, profile.name, 80.dp)
            Spacer(Modifier.height(16.dp))
            Text(
                if (recovering) "Reset ${profile.name}'s PIN" else title,
                style = MaterialTheme.typography.titleLarge,
                color = MirrorColors.TextPrimary,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(24.dp))
            if (recovering) {
                RecoveryForm(local, profile, onDone = { recovering = false })
            } else {
                PinPad(
                    error = error,
                    attempt = attempt,
                    busy = busy,
                    retryAfterMs = retryAfter,
                    onComplete = { pin ->
                        busy = true
                        scope.launch {
                            val result = verify(pin)
                            busy = false
                            if (result is ProfileResult.Success) {
                                onVerified(pin)
                            } else {
                                retryAfter = (result as? ProfileResult.Throttled)?.retryAfterMs ?: 0L
                                error = profileError(result).takeIf { result !is ProfileResult.Throttled }
                                attempt++
                            }
                        }
                    },
                )
                Spacer(Modifier.height(16.dp))
                TextButton(onClick = { recovering = true }) { Text("Forgot PIN?", color = MirrorColors.TextSecondary) }
                Spacer(Modifier.height(16.dp))
            }
        }
    }
}

@Composable
private fun RecoveryForm(local: LocalRepository, profile: Profile, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var newPin by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var freshCode by remember { mutableStateOf<String?>(null) }

    Column(
        Modifier.widthIn(max = 360.dp).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            "Enter the recovery code you saved when you set this PIN. Without it, the PIN can't be reset.",
            style = MaterialTheme.typography.bodyMedium,
            color = MirrorColors.TextSecondary,
        )
        OutlinedTextField(
            value = code,
            onValueChange = { code = it.take(40) },
            label = { Text("Recovery code") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        PinField(newPin, { newPin = it }, "New 4-digit PIN")
        error?.let { Text(it, color = MirrorColors.Danger, style = MaterialTheme.typography.bodyMedium) }
        Button(
            enabled = !busy && code.isNotBlank() && newPin.length == PIN_LENGTH,
            onClick = {
                busy = true
                scope.launch {
                    val result = local.resetPinWithRecovery(profile.id, code.trim(), newPin)
                    busy = false
                    if (result is ProfileResult.Success) {
                        result.value.recoveryCode?.let { freshCode = it } ?: onDone()
                    } else {
                        error = if (result == ProfileResult.WrongPin) "That recovery code didn't match." else profileError(result)
                    }
                }
            },
            modifier = Modifier.fillMaxWidth(),
        ) { Text(if (busy) "Checking…" else "Reset PIN") }
    }
    freshCode?.let { RecoveryCodeDialog(it, onDone) }
}

/** Masked numeric field, used where a PIN sits inside a form. */
@Composable
internal fun PinField(value: String, onChange: (String) -> Unit, label: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { next -> onChange(next.filter { it in '0'..'9' }.take(PIN_LENGTH)) },
        label = { Text(label) },
        singleLine = true,
        visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        modifier = modifier.fillMaxWidth(),
    )
}

@Composable
internal fun RecoveryCodeDialog(code: String, onDone: () -> Unit) {
    AlertDialog(
        // Shown once: only the explicit button closes it.
        onDismissRequest = {},
        containerColor = MirrorColors.Surface1,
        title = { Text("Save your recovery code") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Write this down. It's the only way to reset a forgotten PIN, and it won't be shown again.")
                androidx.compose.foundation.text.selection.SelectionContainer {
                    Text(code, style = MaterialTheme.typography.headlineSmall, color = MirrorColors.Accent)
                }
            }
        },
        confirmButton = { TextButton(onClick = onDone) { Text("I've saved it", color = MirrorColors.Accent) } },
    )
}
