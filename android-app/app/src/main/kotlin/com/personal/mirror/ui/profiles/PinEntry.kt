package com.personal.mirror.ui.profiles

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Backspace
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.theme.MirrorColors
import kotlinx.coroutines.delay

internal const val PIN_LENGTH = 4

/**
 * Masked four-digit keypad. It never shows the digits and never involves the system keyboard.
 * [attempt] bumps after each rejected entry to clear and shake the dots.
 */
@Composable
internal fun PinPad(
    error: String?,
    attempt: Int,
    busy: Boolean,
    retryAfterMs: Long,
    onComplete: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pin by remember(attempt) { mutableStateOf("") }
    var waitSeconds by remember(attempt, retryAfterMs) { mutableLongStateOf((retryAfterMs + 999) / 1000) }
    LaunchedEffect(attempt, retryAfterMs) {
        while (waitSeconds > 0) {
            delay(1_000)
            waitSeconds--
        }
    }
    val shake = remember { Animatable(0f) }
    val animate = rememberAnimationsEnabled()
    LaunchedEffect(attempt) {
        if (attempt > 0 && animate) {
            shake.animateTo(
                0f,
                keyframes {
                    durationMillis = 320
                    -14f at 40
                    12f at 100
                    -8f at 170
                    5f at 240
                },
            )
        }
    }
    val enabled = !busy && waitSeconds == 0L

    fun press(digit: Char) {
        if (!enabled || pin.length >= PIN_LENGTH) return
        pin += digit
        if (pin.length == PIN_LENGTH) onComplete(pin)
    }

    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(
            modifier = Modifier.graphicsLayer { translationX = shake.value * density }
                .semantics(mergeDescendants = true) {
                    contentDescription = "${pin.length} of $PIN_LENGTH digits entered"
                },
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            repeat(PIN_LENGTH) { index ->
                val filled = index < pin.length
                val dot by animateDpAsState(if (filled) 16.dp else 12.dp, label = "pinDot")
                val color by animateColorAsState(if (filled) MirrorColors.Accent else MirrorColors.Surface3, label = "pinColor")
                Box(Modifier.size(18.dp), contentAlignment = Alignment.Center) {
                    Box(Modifier.size(dot).background(color, CircleShape))
                }
            }
        }
        Box(
            Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(horizontal = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
            contentAlignment = Alignment.Center,
        ) {
            val message = if (waitSeconds > 0) "Too many tries. Wait ${waitSeconds}s." else error
            when {
                busy -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp, color = MirrorColors.Accent)
                message != null -> Text(message, style = MaterialTheme.typography.bodyMedium, color = MirrorColors.Danger)
            }
        }
        Column(
            modifier = Modifier.alpha(if (enabled) 1f else 0.4f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            listOf("123", "456", "789").forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    row.forEach { digit -> PinKey(digit.toString(), enabled) { press(digit) } }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                Spacer(Modifier.size(72.dp))
                PinKey("0", enabled) { press('0') }
                Box(
                    Modifier.size(72.dp).clip(CircleShape)
                        .clickable(enabled = enabled && pin.isNotEmpty(), role = Role.Button) { pin = pin.dropLast(1) },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(Icons.Rounded.Backspace, "Delete digit", tint = MirrorColors.TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun PinKey(label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier.size(72.dp).clip(CircleShape).background(MirrorColors.Surface2)
            .border(1.dp, MirrorColors.Hairline, CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, style = MaterialTheme.typography.headlineSmall, color = MirrorColors.TextPrimary)
    }
}
