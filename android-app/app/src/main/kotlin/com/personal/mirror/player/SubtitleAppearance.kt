package com.personal.mirror.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import kotlin.math.roundToInt
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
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
internal fun SubtitleAppearanceButton(onClick: () -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(shape)
            .background(MirrorColors.Surface2).border(1.dp, MirrorColors.Hairline, shape)
            .clickable(role = Role.Button, onClick = onClick).padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(Modifier.size(36.dp).background(MirrorColors.AccentMuted, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center) {
            Text("Aa", Modifier.clearAndSetSemantics {}, color = MirrorColors.Accent,
                fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
        }
        Text("Subtitle appearance", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, color = MirrorColors.TextPrimary)
        Icon(Icons.Rounded.ChevronRight, null, tint = MirrorColors.TextSecondary)
    }
}

private enum class AppearanceOption(val title: String) {
    SIZE("Text size"), COLOR("Text color"), WEIGHT("Font weight"),
    POSITION("Position"), FONT("Font"), BACKGROUND("Style");

    fun value(p: TrackPrefs): String = when (this) {
        SIZE -> "${p.subtitleSizeSp} sp"
        COLOR -> p.customSubtitleColor?.let { "#%06X".format(it and 0xffffffL) } ?: p.subtitleColor.label
        WEIGHT -> p.subtitleWeightValue.toString()
        POSITION -> "${p.subtitleHeightPercent}% up"
        FONT -> p.subtitleFont.label
        BACKGROUND -> p.subtitleStyle.label
    }
}

@Composable
internal fun SubtitleAppearanceControls(
    prefs: TrackPrefs,
    update: ((TrackPrefs) -> TrackPrefs) -> Unit,
) {
    var selected by rememberSaveable { mutableStateOf<AppearanceOption?>(null) }
    val option = selected
    BackHandler(enabled = option != null) { selected = null }
    if (option == null) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(MirrorColors.Surface2)) {
            AppearanceOption.entries.forEachIndexed { i, item ->
                if (i > 0) Box(Modifier.padding(horizontal = 14.dp).fillMaxWidth().height(1.dp).background(MirrorColors.Hairline))
                Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { selected = item }
                    .heightIn(min = 50.dp).padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(item.title, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, color = MirrorColors.TextPrimary)
                    if (item == AppearanceOption.COLOR) {
                        Box(Modifier.size(16.dp).background(Color(prefs.subtitleArgb), CircleShape)
                            .border(1.dp, Color.White.copy(alpha = .3f), CircleShape))
                    }
                    Text(item.value(prefs), style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextPrimary)
                    Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = MirrorColors.TextTertiary)
                }
            }
        }
        return
    }

    val header = remember { BringIntoViewRequester() }
    LaunchedEffect(option) { header.bringIntoView() }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().bringIntoViewRequester(header).clip(RoundedCornerShape(10.dp))
            .clickable(role = Role.Button, onClickLabel = "Back to subtitle appearance") { selected = null }
            .heightIn(min = 48.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, null, tint = MirrorColors.Accent)
            Text(option.title, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleSmall, color = MirrorColors.TextPrimary)
            Text(option.value(prefs), color = MirrorColors.Accent, style = MaterialTheme.typography.labelMedium)
        }
        val positioning = option == AppearanceOption.POSITION
        Box(Modifier.fillMaxWidth().heightIn(min = if (positioning) 108.dp else 68.dp)
            .background(MirrorColors.Surface3, RoundedCornerShape(12.dp)).padding(8.dp),
            contentAlignment = if (positioning) prefs.subtitleAlignment() else Alignment.Center) {
            CinemaSubtitleOverlay(listOf("Subtitle preview"), prefs)
        }
        when (option) {
            AppearanceOption.SIZE -> OptionSlider(
                option, prefs, prefs.subtitleSizeSp, 10f..36f, 0.5f, "10 sp", "36 sp",
            ) { value -> update { it.copy(customSubtitleSizeSp = value) } }
            AppearanceOption.WEIGHT -> OptionSlider(
                option, prefs, prefs.subtitleWeightValue.toFloat(), 100f..900f, 25f, "Thin", "Heavy",
            ) { value -> update { it.copy(customSubtitleWeight = value.roundToInt()) } }
            AppearanceOption.POSITION -> OptionSlider(
                option, prefs, prefs.subtitleHeightPercent.toFloat(), 0f..100f, 1f, "Bottom", "Top",
            ) { value -> update { it.copy(customSubtitleHeightPercent = value.roundToInt()) } }
            AppearanceOption.FONT -> SubtitleChoices(SubtitleFont.entries, prefs.subtitleFont, { it.label }) { v ->
                update { it.copy(subtitleFont = v) }
            }
            AppearanceOption.BACKGROUND -> SubtitleChoices(SubtitleStyle.entries, prefs.subtitleStyle, { it.label }) { v ->
                update { it.copy(subtitleStyle = v) }
            }
            AppearanceOption.COLOR -> SubtitleColorPicker(prefs, update)
        }
    }
}

@Composable
private fun OptionSlider(
    option: AppearanceOption,
    prefs: TrackPrefs,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    increment: Float,
    startLabel: String,
    endLabel: String,
    choose: (Float) -> Unit,
) {
    val intervals = ((range.endInclusive - range.start) / increment).roundToInt()
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(enabled = value > range.start, onClick = { choose((value - increment).coerceIn(range)) }) {
            Icon(Icons.Rounded.Remove, "Decrease ${option.title}", tint = if (value > range.start) MirrorColors.TextPrimary else MirrorColors.TextTertiary)
        }
        Slider(
            value = value,
            onValueChange = { raw ->
                val snapped = range.start + ((raw - range.start) / increment).roundToInt() * increment
                if (snapped != value) choose(snapped.coerceIn(range))
            },
            valueRange = range,
            steps = intervals - 1,
            modifier = Modifier.weight(1f).semantics {
                contentDescription = option.title
                stateDescription = option.value(prefs)
            },
            colors = SliderDefaults.colors(
                thumbColor = MirrorColors.Accent,
                activeTrackColor = MirrorColors.Accent,
                inactiveTrackColor = MirrorColors.TextTertiary,
                activeTickColor = Color.Transparent,
                inactiveTickColor = Color.Transparent,
            ),
        )
        IconButton(enabled = value < range.endInclusive, onClick = { choose((value + increment).coerceIn(range)) }) {
            Icon(Icons.Rounded.Add, "Increase ${option.title}", tint = if (value < range.endInclusive) MirrorColors.TextPrimary else MirrorColors.TextTertiary)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(startLabel, style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextPrimary)
        Text(endLabel, style = MaterialTheme.typography.labelMedium, color = MirrorColors.TextPrimary)
    }
}

@Composable
private fun SubtitleColorPicker(prefs: TrackPrefs, update: ((TrackPrefs) -> TrackPrefs) -> Unit) {
    val hsv = remember(prefs.subtitleArgb) {
        FloatArray(3).also { android.graphics.Color.colorToHSV(prefs.subtitleArgb.toInt(), it) }
    }
    // Keep hue when selecting white or black, where RGB alone loses it.
    var hue by rememberSaveable { mutableFloatStateOf(hsv[0]) }
    fun applyColor(h: Float, s: Float, v: Float) {
        val argb = android.graphics.Color.HSVToColor(floatArrayOf(h, s, v)).toLong() and 0xffffffffL
        update { it.copy(customSubtitleColor = argb) }
    }
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.SpaceEvenly) {
        SubtitleColor.entries.forEach { preset ->
            val active = prefs.subtitleArgb == preset.argb
            Box(Modifier.size(48.dp).selectable(active, role = Role.RadioButton) {
                hue = FloatArray(3).also { android.graphics.Color.colorToHSV(preset.argb.toInt(), it) }[0]
                update { it.copy(subtitleColor = preset, customSubtitleColor = null) }
            }.semantics { contentDescription = preset.label }.padding(7.dp)
                .background(Color(preset.argb), CircleShape), contentAlignment = Alignment.Center) {
                if (active) Icon(Icons.Rounded.Check, null, tint = Color.Black)
            }
        }
    }
    val pick by rememberUpdatedState<(Offset, Int, Int) -> Unit> { point, w, h ->
        applyColor(hue, (point.x / w).coerceIn(0f, 1f), 1f - (point.y / h).coerceIn(0f, 1f))
    }
    Canvas(Modifier.fillMaxWidth().height(110.dp).clip(RoundedCornerShape(10.dp))
        .semantics { contentDescription = "Color saturation and brightness" }
        .pointerInput(Unit) { detectTapGestures { pick(it, size.width, size.height) } }
        .pointerInput(Unit) { detectDragGestures { change, _ ->
            change.consume()
            pick(change.position, size.width, size.height)
        } }) {
        drawRect(Brush.horizontalGradient(listOf(Color.White, Color.hsv(hue, 1f, 1f))))
        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black)))
        val point = Offset(hsv[1] * size.width, (1f - hsv[2]) * size.height)
        drawCircle(Color.Black, 8.dp.toPx(), point, style = Stroke(4.dp.toPx()))
        drawCircle(Color.White, 8.dp.toPx(), point, style = Stroke(2.dp.toPx()))
    }
    val rainbow = remember { (0..6).map { Color.hsv(it * 60f, 1f, 1f) } }
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 10.dp).height(12.dp)
            .background(Brush.horizontalGradient(rainbow), CircleShape))
        Slider(value = hue, onValueChange = {
            hue = it
            applyColor(it, if (hsv[1] == 0f) 1f else hsv[1], if (hsv[2] == 0f) 1f else hsv[2])
        }, valueRange = 0f..360f, modifier = Modifier.semantics { contentDescription = "Hue" },
            colors = SliderDefaults.colors(thumbColor = Color.White, activeTrackColor = Color.Transparent,
                inactiveTrackColor = Color.Transparent))
    }
}
@Composable
private fun <T> SubtitleChoices(
    choices: List<T>,
    selected: T,
    label: (T) -> String,
    onSelect: (T) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth().selectableGroup()) {
            val available = maxWidth.value / LocalDensity.current.fontScale
            val columns = when {
                available >= choices.size * 72 -> choices.size
                available >= 160 && choices.size >= 4 -> 2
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

internal fun TrackPrefs.subtitleAlignment(): Alignment =
    BiasAlignment(0f, 1f - subtitleHeightPercent / 50f)

@Composable
internal fun CinemaSubtitleOverlay(
    cues: List<String>,
    prefs: TrackPrefs,
    modifier: Modifier = Modifier,
) {
    if (cues.isEmpty()) return
    val size = prefs.subtitleSizeSp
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
                            fontWeight = if (sp.bold) FontWeight(maxOf(700, prefs.subtitleWeightValue)) else null,
                        ),
                    ) {
                        append(sp.text)
                    }
                }
            }
            val bgColor = when (style) {
                SubtitleStyle.SHADOW, SubtitleStyle.OUTLINE, SubtitleStyle.NONE -> Color.Transparent
                SubtitleStyle.PILL -> Color(0xB80B0B0D)
                SubtitleStyle.BOX -> Color(0xDD000000)
            }
            val boxed = style == SubtitleStyle.PILL || style == SubtitleStyle.BOX
            val textStyle = MaterialTheme.typography.bodyLarge.copy(
                color = Color(prefs.subtitleArgb),
                fontSize = size.sp,
                lineHeight = (size * 1.32f).sp,
                fontWeight = FontWeight(prefs.subtitleWeightValue),
                fontFamily = prefs.subtitleFont.family(),
                letterSpacing = 0.1.sp,
                shadow = if (style == SubtitleStyle.SHADOW) {
                    Shadow(
                        color = Color(0xF0000000),
                        offset = Offset(0f, 2.5f),
                        blurRadius = 7f,
                    )
                } else {
                    null
                },
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(if (style == SubtitleStyle.PILL) 8.dp else 3.dp))
                    .background(bgColor)
                    .padding(
                        horizontal = if (boxed) 12.dp else 4.dp,
                        vertical = if (boxed) 4.dp else 1.dp,
                    ),
            ) {
                if (style == SubtitleStyle.OUTLINE) {
                    // Stroked copy underneath; the fill on top keeps the letters their full weight.
                    val width = with(LocalDensity.current) { (size * 0.16f).sp.toPx() }
                    Text(
                        text = annotated,
                        style = textStyle.copy(
                            color = Color.Black,
                            drawStyle = Stroke(width = width, join = StrokeJoin.Round),
                        ),
                        textAlign = TextAlign.Center,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                }
                Text(
                    text = annotated,
                    style = textStyle,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}
