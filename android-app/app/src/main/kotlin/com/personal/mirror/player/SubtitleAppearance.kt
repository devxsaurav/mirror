package com.personal.mirror.player

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.ui.theme.MirrorColors

@Composable
internal fun SubtitleAppearanceControls(
    prefs: TrackPrefs,
    update: ((TrackPrefs) -> TrackPrefs) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SubtitleChoices("Position", SubtitlePosition.entries, prefs.subtitlePosition, { it.label }) { choice ->
            update { it.copy(subtitlePosition = choice) }
        }
        SubtitleChoices("Text size", SubtitleSize.entries, prefs.subtitleSize, { it.label }) { choice ->
            update { it.copy(subtitleSize = choice) }
        }
        SubtitleChoices("Text weight", SubtitleWeight.entries, prefs.subtitleWeight, { it.label }) { choice ->
            update { it.copy(subtitleWeight = choice) }
        }
        SubtitleChoices("Text color", SubtitleColor.entries, prefs.subtitleColor, { it.label }) { choice ->
            update { it.copy(subtitleColor = choice) }
        }
        SubtitleChoices("Font", SubtitleFont.entries, prefs.subtitleFont, { it.label }) { choice ->
            update { it.copy(subtitleFont = choice) }
        }
        SubtitleChoices("Background", SubtitleStyle.entries, prefs.subtitleStyle, { it.label }) { choice ->
            update { it.copy(subtitleStyle = choice) }
        }
    }
}

@Composable
private fun <T> SubtitleChoices(
    title: String,
    choices: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.labelLarge)
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val available = maxWidth.value / LocalDensity.current.fontScale
            val columns = when {
                available >= choices.size * 72 -> choices.size
                available >= 160 && choices.size == 4 -> 2
                else -> 1
            }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                choices.chunked(columns).forEach { row ->
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        row.forEach { choice ->
                            val active = choice == selected
                            val shape = RoundedCornerShape(9.dp)
                            Row(
                                modifier = Modifier.weight(1f)
                                    .clip(shape)
                                    .background(if (active) MirrorColors.ActionPrimaryBg else MirrorColors.Canvas)
                                    .border(1.dp, if (active) MirrorColors.ActionPrimaryBg else MirrorColors.Hairline, shape)
                                    .selectable(active, role = Role.RadioButton) { onSelect(choice) }
                                    .heightIn(min = 48.dp)
                                    .padding(horizontal = 4.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
                            ) {
                                if (choice is SubtitleColor) {
                                    Box(Modifier.size(12.dp).background(Color(choice.argb), CircleShape)
                                        .border(1.dp, Color.Black.copy(alpha = 0.4f), CircleShape))
                                }
                                Text(
                                    label(choice),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontFamily = (choice as? SubtitleFont)?.family(),
                                    textAlign = TextAlign.Center,
                                    color = if (active) MirrorColors.ActionPrimaryFg else MirrorColors.TextPrimary,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun SubtitleFont.family() = when (this) {
    SubtitleFont.SANS -> FontFamily.SansSerif
    SubtitleFont.SERIF -> FontFamily.Serif
    SubtitleFont.MONO -> FontFamily.Monospace
}

internal fun TrackPrefs.subtitleAlignment(): Alignment = when (subtitlePosition) {
    SubtitlePosition.TOP -> Alignment.TopCenter
    SubtitlePosition.CENTER -> Alignment.Center
    SubtitlePosition.LOWER -> BiasAlignment(0f, 0.5f)
    SubtitlePosition.BOTTOM -> Alignment.BottomCenter
}

@Composable
internal fun CinemaSubtitleOverlay(
    cues: List<String>,
    prefs: TrackPrefs,
    modifier: Modifier = Modifier,
) {
    if (cues.isEmpty()) return
    val size = prefs.subtitleSize
    val style = prefs.subtitleStyle
    Column(
        modifier = modifier.widthIn(max = 560.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        cues.forEach { rawLine ->
            val spans = remember(rawLine) { TrackLogic.parseCueSpans(rawLine) }
            if (spans.isEmpty()) return@forEach
            val annotated = buildAnnotatedString {
                spans.forEach { sp ->
                    withStyle(
                        SpanStyle(
                            fontStyle = if (sp.italic) FontStyle.Italic else FontStyle.Normal,
                            fontWeight = if (sp.bold) FontWeight.Bold else null,
                        ),
                    ) {
                        append(sp.text)
                    }
                }
            }
            val bgColor = when (style) {
                SubtitleStyle.SHADOW -> Color.Transparent
                SubtitleStyle.PILL -> Color(0xB80B0B0D)
                SubtitleStyle.BOX -> Color(0xDD000000)
            }
            val textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = Color(prefs.subtitleColor.argb),
                fontSize = size.fontSp.sp,
                lineHeight = (size.fontSp * 1.32f).sp,
                fontWeight = FontWeight(prefs.subtitleWeight.value),
                fontFamily = prefs.subtitleFont.family(),
                letterSpacing = 0.1.sp,
                shadow = if (style == SubtitleStyle.SHADOW) {
                    Shadow(
                        color = Color(0xF0000000),
                        offset = Offset(0f, 2.5f),
                        blurRadius = 7f,
                    )
                } else {
                    Shadow(
                        color = Color(0x88000000),
                        offset = Offset(0f, 1f),
                        blurRadius = 3f,
                    )
                },
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(if (style == SubtitleStyle.PILL) 8.dp else 3.dp))
                    .background(bgColor)
                    .padding(
                        horizontal = if (style == SubtitleStyle.SHADOW) 4.dp else 12.dp,
                        vertical = if (style == SubtitleStyle.SHADOW) 1.dp else 4.dp,
                    ),
            ) {
                Text(
                    text = annotated,
                    style = textStyle,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
