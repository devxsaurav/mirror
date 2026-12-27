package com.personal.mirror.tv.profile

import android.graphics.BitmapFactory
import android.util.Base64
import android.view.KeyEvent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.core.data.R
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Bundled artwork by stable asset ID, with the word a screen reader should say for it. */
internal val TvPresetAvatars: List<Triple<String, Int, String>> = listOf(
    Triple("fox", R.drawable.avatar_fox, "Fox"),
    Triple("owl", R.drawable.avatar_owl, "Owl"),
    Triple("cat", R.drawable.avatar_cat, "Cat"),
    Triple("bear", R.drawable.avatar_bear, "Bear"),
    Triple("planet", R.drawable.avatar_planet, "Planet"),
    Triple("rocket", R.drawable.avatar_rocket, "Rocket"),
    Triple("moon", R.drawable.avatar_moon, "Moon"),
    Triple("alien", R.drawable.avatar_alien, "Alien"),
    Triple("popcorn", R.drawable.avatar_popcorn, "Popcorn"),
    Triple("camera", R.drawable.avatar_camera, "Camera"),
    Triple("ticket", R.drawable.avatar_ticket, "Ticket"),
    Triple("glasses", R.drawable.avatar_glasses, "3D glasses"),
)

private fun decodeDataAvatar(avatarId: String): ImageBitmap? = runCatching {
    val bytes = Base64.decode(avatarId.substringAfter("base64,"), Base64.DEFAULT)
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

/** Custom pictures are stored JPEG data URLs; unknown or broken IDs fall back to initials. */
@Composable
internal fun TvAvatar(avatarId: String, name: String, size: Dp, modifier: Modifier = Modifier) {
    val preset = TvPresetAvatars.firstOrNull { it.first == avatarId }
    val custom = remember(avatarId) {
        if (avatarId.startsWith("data:")) decodeDataAvatar(avatarId) else null
    }
    val inner = modifier.size(size).clip(CircleShape).background(TvColors.Surface3)
    when {
        preset != null -> Image(
            painter = painterResource(preset.second),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = inner,
        )
        custom != null -> Image(
            bitmap = custom,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = inner,
        )
        else -> Box(inner, contentAlignment = Alignment.Center) {
            Text(
                text = profileInitials(name),
                style = MaterialTheme.typography.headlineMedium.copy(fontSize = (size.value * 0.34f).sp),
                color = TvColors.TextPrimary,
            )
        }
    }
}

internal fun profileInitials(name: String): String {
    val words = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    return words.take(2)
        .joinToString("") { String(Character.toChars(it.codePointAt(0))) }
        .uppercase()
        .ifEmpty { "?" }
}

@Composable
internal fun TvProfileTile(
    name: String,
    avatarId: String,
    locked: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    detail: String? = null,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.width(156.dp),
        shape = RoundedCornerShape(16.dp),
        backgroundColor = Color.Transparent,
        borderColor = Color.Transparent,
        scaleOnFocus = 1.06f,
        contentDescription = listOfNotNull(name, "locked".takeIf { locked }, detail).joinToString(", "),
    ) { focused ->
        Column(
            modifier = Modifier.width(156.dp).padding(vertical = 14.dp).clearAndSetSemantics { },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TvAvatar(avatarId, name, 116.dp)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                modifier = Modifier.padding(horizontal = 8.dp),
            ) {
                if (locked) {
                    Icon(
                        imageVector = Icons.Rounded.Lock,
                        contentDescription = null,
                        tint = TvColors.TextSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (detail != null) {
                Text(detail, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

/** Full-screen centred scaffold shared by every profile step. */
@Composable
internal fun TvProfilePage(
    title: String,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(horizontal = TvDimens.OverscanHorizontal, vertical = TvDimens.OverscanVertical),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp, Alignment.CenterVertically),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.headlineLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle != null) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.width(560.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        content()
    }
}

/**
 * Masked four-digit entry for D-pad and number keys. [onPin] returns an error to show, or null
 * once the PIN was accepted. [retryAfterMs] counts down a persistent lockout.
 */
@Composable
internal fun TvPinPad(
    onPin: suspend (String) -> PinOutcome,
    footer: @Composable () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var digits by remember { mutableStateOf("") }
    var checking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var waitMs by remember { mutableLongStateOf(0L) }
    val first = remember { FocusRequester() }

    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    LaunchedEffect(waitMs > 0L) {
        while (waitMs > 0L) {
            delay(1_000L)
            waitMs = (waitMs - 1_000L).coerceAtLeast(0L)
        }
    }

    fun press(digit: Char) {
        if (checking || waitMs > 0L || digits.length >= 4) return
        error = null
        digits += digit
        if (digits.length < 4) return
        val pin = digits
        checking = true
        scope.launch {
            when (val outcome = onPin(pin)) {
                PinOutcome.Accepted -> Unit
                is PinOutcome.Rejected -> error = outcome.message
                is PinOutcome.Wait -> waitMs = outcome.millis
            }
            digits = ""
            checking = false
        }
    }

    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.onPreviewKeyEvent { event ->
            val code = event.nativeKeyEvent.keyCode
            val digit = when (code) {
                in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> '0' + (code - KeyEvent.KEYCODE_0)
                in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> '0' + (code - KeyEvent.KEYCODE_NUMPAD_0)
                else -> null
            }
            when {
                digit != null -> {
                    if (event.type == KeyEventType.KeyDown) press(digit)
                    true
                }
                code == KeyEvent.KEYCODE_DEL -> {
                    if (event.type == KeyEventType.KeyDown) digits = digits.dropLast(1)
                    true
                }
                else -> false
            }
        },
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            modifier = Modifier.semantics {
                contentDescription = "${digits.length} of 4 digits entered"
                liveRegion = LiveRegionMode.Polite
            },
        ) {
            repeat(4) { index ->
                Box(
                    Modifier
                        .size(18.dp)
                        .clip(CircleShape)
                        .background(if (index < digits.length) TvColors.TextPrimary else Color.Transparent)
                        .border(2.dp, TvColors.TextSecondary, CircleShape),
                )
            }
        }
        Text(
            text = when {
                waitMs > 0L -> "Too many tries. Wait ${(waitMs + 999L) / 1_000L} s."
                checking -> "Checking…"
                else -> error.orEmpty()
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (checking) TvColors.TextSecondary else TvColors.Danger,
            modifier = Modifier.height(20.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        listOf("123", "456", "789", " 0<").forEach { keys ->
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                keys.forEach { key ->
                    if (key == ' ') {
                        Box(Modifier.size(width = 76.dp, height = 48.dp))
                    } else {
                        TvFocusableSurface(
                            onClick = { if (key == '<') digits = digits.dropLast(1) else press(key) },
                            modifier = Modifier
                                .size(width = 76.dp, height = 48.dp)
                                .then(if (key == '1') Modifier.focusRequester(first) else Modifier),
                            contentDescription = if (key == '<') "Delete digit" else key.toString(),
                        ) {
                            Text(
                                text = if (key == '<') "⌫" else key.toString(),
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.align(Alignment.Center),
                            )
                        }
                    }
                }
            }
        }
        footer()
    }
}

internal sealed interface PinOutcome {
    data object Accepted : PinOutcome
    data class Rejected(val message: String) : PinOutcome
    data class Wait(val millis: Long) : PinOutcome
}

internal fun <T> ProfileResult<T>.toPinOutcome(onSuccess: (T) -> Unit): PinOutcome = when (this) {
    is ProfileResult.Success -> {
        onSuccess(value)
        PinOutcome.Accepted
    }
    is ProfileResult.Throttled -> PinOutcome.Wait(retryAfterMs)
    else -> PinOutcome.Rejected(profileErrorMessage(this))
}

internal fun profileErrorMessage(result: ProfileResult<*>): String = when (result) {
    ProfileResult.WrongPin -> "Wrong PIN. Try again."
    ProfileResult.InvalidName -> "Enter a name."
    ProfileResult.DuplicateName -> "Another profile already has that name."
    ProfileResult.InvalidPin -> "Use exactly four digits."
    ProfileResult.InvalidAvatar -> "That picture can't be used. Choose a preset."
    ProfileResult.LastProfile -> "You can't delete the only profile."
    ProfileResult.NotFound -> "That profile no longer exists."
    ProfileResult.Superseded -> "Something else changed this profile. Try again."
    is ProfileResult.Throttled -> "Too many tries. Wait ${(result.retryAfterMs + 999L) / 1_000L} s."
    is ProfileResult.Success -> ""
}
