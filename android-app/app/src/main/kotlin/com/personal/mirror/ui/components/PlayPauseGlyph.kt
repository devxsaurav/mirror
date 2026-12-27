package com.personal.mirror.ui.components

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.personal.mirror.ui.theme.MirrorColors

@Composable
internal fun PlayPauseGlyph(
    playing: Boolean,
    size: Dp,
    tint: Color = MirrorColors.TextPrimary,
    description: String? = null,
) {
    Crossfade(
        targetState = playing,
        modifier = Modifier.size(size).semantics { if (description != null) contentDescription = description },
        animationSpec = tween(if (rememberAnimationsEnabled()) 130 else 0),
        label = "playPause",
    ) { active ->
        Icon(if (active) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, null, Modifier.size(size), tint)
    }
}
