package com.personal.mirror.ui.profiles

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.core.data.R
import com.personal.mirror.ui.theme.MirrorColors

/** Stable bundled avatar IDs, in chooser order. */
internal val AvatarPresets: List<Pair<String, Int>> = listOf(
    "fox" to R.drawable.avatar_fox,
    "owl" to R.drawable.avatar_owl,
    "cat" to R.drawable.avatar_cat,
    "bear" to R.drawable.avatar_bear,
    "planet" to R.drawable.avatar_planet,
    "rocket" to R.drawable.avatar_rocket,
    "moon" to R.drawable.avatar_moon,
    "alien" to R.drawable.avatar_alien,
    "popcorn" to R.drawable.avatar_popcorn,
    "camera" to R.drawable.avatar_camera,
    "ticket" to R.drawable.avatar_ticket,
    "glasses" to R.drawable.avatar_glasses,
)

@DrawableRes
private fun presetRes(id: String): Int? = AvatarPresets.firstOrNull { it.first == id }?.second

/** Decorative: the surrounding control carries the viewer's name for screen readers. */
@Composable
internal fun ProfileAvatar(avatarId: String, name: String, size: Dp, modifier: Modifier = Modifier) {
    val shape = RoundedCornerShape(size * 0.24f)
    val custom = remember(avatarId) {
        if (!avatarId.startsWith("data:image/")) return@remember null
        runCatching {
            val bytes = Base64.decode(avatarId.substringAfter("base64,"), Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
        }.getOrNull()
    }
    Box(
        modifier = modifier.size(size).clip(shape).background(MirrorColors.Surface3),
        contentAlignment = Alignment.Center,
    ) {
        val preset = presetRes(avatarId)
        when {
            custom != null -> Image(custom, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            preset != null -> Image(painterResource(preset), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else -> Text(
                text = initials(name),
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Bold,
                fontSize = (size.value * 0.34f).sp,
                maxLines = 1,
            )
        }
    }
}

internal fun initials(name: String): String =
    name.split(' ').filter(String::isNotBlank).take(2)
        .joinToString("") { String(Character.toChars(it.codePointAt(0))) }
        .uppercase()
        .ifEmpty { "?" }
