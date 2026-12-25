package com.personal.mirror.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.player.SubtitleStyle

/** Places subtitles between the bottom edge (0) and the top (100) of the space they are given. */
internal fun subtitleAlignment(heightPercent: Int): Alignment =
    BiasAlignment(0f, 1f - heightPercent / 50f)

/** One subtitle line in the chosen style, shared by the player and the settings preview. */
@Composable
internal fun TvSubtitleText(
    text: AnnotatedString,
    subtitleStyle: SubtitleStyle,
    style: TextStyle,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    val container = when (subtitleStyle) {
        SubtitleStyle.PILL -> Modifier
            .clip(RoundedCornerShape(18.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 14.dp, vertical = 4.dp)
        SubtitleStyle.BOX -> Modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC000000))
            .padding(horizontal = 12.dp, vertical = 4.dp)
        SubtitleStyle.SHADOW, SubtitleStyle.OUTLINE, SubtitleStyle.NONE ->
            Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
    }
    val overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis
    Box(modifier.then(container)) {
        if (subtitleStyle == SubtitleStyle.OUTLINE) {
            // Stroked copy underneath; the fill on top keeps the letters their full weight.
            val width = with(LocalDensity.current) { style.fontSize.toPx() * 0.16f }
            Text(
                text = text,
                style = style.copy(
                    color = Color.Black,
                    drawStyle = Stroke(width = width, join = StrokeJoin.Round),
                ),
                textAlign = TextAlign.Center,
                maxLines = maxLines,
                overflow = overflow,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
        Text(
            text = text,
            style = if (subtitleStyle == SubtitleStyle.SHADOW) {
                style.copy(shadow = Shadow(Color.Black, Offset(2f, 2f), blurRadius = 8f))
            } else {
                style
            },
            textAlign = TextAlign.Center,
            maxLines = maxLines,
            overflow = overflow,
        )
    }
}
