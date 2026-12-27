package com.personal.mirror.ui.components

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize

// Hand the already loaded painter to the route during the click. No second image request.
internal class PosterSource {
    var coordinates: LayoutCoordinates? = null
    var painter: Painter? = null
}

internal class PosterClick {
    var source: PosterSource? = null
        private set

    fun open(poster: PosterSource, onClick: () -> Unit) {
        source = poster
        try {
            onClick()
        } finally {
            source = null
        }
    }
}

internal val LocalPosterClick = staticCompositionLocalOf<PosterClick?> { null }

@Composable
internal fun Modifier.posterClick(source: PosterSource, onClick: () -> Unit): Modifier {
    val launch = LocalPosterClick.current
    val interaction = remember { MutableInteractionSource() }
    return pressScale(interaction).clickable(interaction, LocalIndication.current, role = Role.Button) {
        if (launch == null) onClick() else launch.open(source, onClick)
    }
}

@Composable
internal fun AnimatedVisibilityScope.PosterTransition(source: PosterSource) {
    val progress = transition.animateFloat(
        transitionSpec = { tween(if (targetState == EnterExitState.Visible) 300 else 210) },
        label = "posterBounds",
    ) { if (it == EnterExitState.Visible) 1f else 0f }

    Canvas(Modifier.fillMaxSize()) {
        val t = progress.value
        if (t >= 1f) return@Canvas
        val coordinates = source.coordinates?.takeIf { it.isAttached } ?: return@Canvas
        val painter = source.painter ?: return@Canvas
        val intrinsic = painter.intrinsicSize
        if (intrinsic == androidx.compose.ui.geometry.Size.Unspecified || intrinsic.isEmpty()) return@Canvas
        val from = Rect(coordinates.positionInRoot(), coordinates.size.toSize())
        val to = Rect(0f, 0f, size.width, 290.dp.toPx())
        val bounds = lerp(from, to, t)
        val factor = maxOf(bounds.width / intrinsic.width, bounds.height / intrinsic.height)
        val scaled = intrinsic * factor
        clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
            translate(bounds.center.x - scaled.width / 2, bounds.center.y - scaled.height / 2) {
                with(painter) { draw(scaled, alpha = ((1f - t) * 3f).coerceIn(0f, 1f)) }
            }
        }
    }
}
