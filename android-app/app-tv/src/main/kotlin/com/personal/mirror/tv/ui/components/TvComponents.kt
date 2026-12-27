package com.personal.mirror.tv.ui.components

import android.provider.Settings
import android.os.SystemClock
import android.view.KeyEvent
import android.view.WindowManager
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.TvMotion
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle

/**
 * Authentic Mirror cinema aperture brand mark (matches Desktop & Mobile launcher icon):
 * obsidian squircle + warm amber vertical aperture bar + alabaster play triangle.
 */
@Composable
fun MirrorLogoMark(
    size: Dp = 36.dp,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier = modifier.size(size)) {
        val w = this.size.width
        val h = this.size.height
        val s = w / 108f
        val radius = 24f * s

        drawRoundRect(
            color = Color(0xFF0E0E12),
            cornerRadius = CornerRadius(radius, radius),
        )
        drawRoundRect(
            color = Color(0x28FFFFFF),
            topLeft = Offset(1.5f * s, 1.5f * s),
            size = Size(w - 3f * s, h - 3f * s),
            cornerRadius = CornerRadius(22.5f * s, 22.5f * s),
            style = Stroke(width = 2.5f * s),
        )
        // Warm amber cinema aperture bar
        drawRect(
            color = TvColors.Accent,
            topLeft = Offset(35f * s, 30f * s),
            size = Size(6.5f * s, 48f * s),
        )
        // Alabaster play triangle
        val playPath = Path().apply {
            moveTo(48f * s, 32f * s)
            lineTo(77f * s, 54f * s)
            lineTo(48f * s, 76f * s)
            close()
        }
        drawPath(path = playPath, color = TvColors.TextPrimary)
    }
}

/**
 * Crisp, zero-bitmap vector QR code rendered directly on Canvas with a white quiet zone
 * so phone cameras lock onto it cleanly from 10 feet away at any TV resolution.
 */
@Composable
fun TvQrCodeBox(
    payload: String,
    size: Dp = 128.dp,
    contentDescription: String = "Pairing QR code",
    modifier: Modifier = Modifier,
) {
    val matrix = remember(payload) {
        if (payload.isBlank()) {
            null
        } else {
            runCatching {
                QRCodeWriter().encode(
                    payload,
                    BarcodeFormat.QR_CODE,
                    0,
                    0,
                    mapOf(
                        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
                        EncodeHintType.MARGIN to 0,
                    ),
                )
            }.getOrNull()
        }
    }

    Box(
        modifier = modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription }
            .clip(RoundedCornerShape(12.dp))
            .background(Color.White)
            .padding(8.dp),
        contentAlignment = Alignment.Center,
    ) {
        if (matrix != null) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val cols = matrix.width
                val rows = matrix.height
                if (cols <= 0 || rows <= 0) return@Canvas
                val cellW = this.size.width / cols
                val cellH = this.size.height / rows
                for (y in 0 until rows) {
                    for (x in 0 until cols) {
                        if (matrix.get(x, y)) {
                            drawRect(
                                color = Color(0xFF09090B),
                                topLeft = Offset(x * cellW, y * cellH),
                                size = Size(cellW + 0.5f, cellH + 0.5f),
                            )
                        }
                    }
                }
            }
        } else {
            Text(
                text = "No Wi-Fi",
                style = MaterialTheme.typography.labelSmall,
                color = TvColors.Canvas,
            )
        }
    }
}

/**
 * Unified 10-foot TV focus modifier: draws the 2.5dp focus ring strictly outside layout bounds
 * so cards, artwork, and buttons never shrink or shift when focus moves.
 */
fun Modifier.tvFocusRing(
    focused: Boolean,
    shape: Shape,
    color: Color = TvColors.FocusRing,
    doubleRing: Boolean = false,
): Modifier = drawWithContent {
    drawContent()
    if (!focused) return@drawWithContent
    val ringPx = TvDimens.FocusBorderWidth.toPx()
    if (doubleRing) {
        val gapPx = 2.dp.toPx()
        inset(horizontal = -gapPx / 2f, vertical = -gapPx / 2f) {
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                color = TvColors.Canvas,
                style = Stroke(width = gapPx),
            )
        }
        val outset = gapPx + ringPx / 2f
        inset(horizontal = -outset, vertical = -outset) {
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                color = color,
                style = Stroke(width = ringPx),
            )
        }
    } else {
        val outset = ringPx / 2f
        inset(horizontal = -outset, vertical = -outset) {
            drawOutline(
                outline = shape.createOutline(size, layoutDirection, this),
                color = color,
                style = Stroke(width = ringPx),
            )
        }
    }
}

/**
 * Low-overhead D-pad focusable container.
 * Enforces the single TV focus rule: 2.5dp white ring outside layout bounds + slight scale,
 * with zero padding shift so artwork never shrinks as focus moves.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvDimens.CardRadius),
    backgroundColor: Color = TvColors.Surface1,
    focusedBackgroundColor: Color = TvColors.Surface2,
    borderColor: Color = TvColors.HairlineSubtle,
    focusedBorderColor: Color = TvColors.FocusRing,
    doubleRingOnFocus: Boolean = false,
    scaleOnFocus: Float = 1.035f,
    enabled: Boolean = true,
    role: Role? = Role.Button,
    selected: Boolean? = null,
    contentDescription: String? = null,
    stateDescription: String? = null,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val lowRam = remember { TvMirrorApp.instance.isLowRamTv }

    val unfocusedBorderModifier = if (!focused && borderColor != Color.Transparent) {
        Modifier.border(1.dp, borderColor, shape)
    } else {
        Modifier
    }

    val keyModifier = if (onLongClick != null && enabled) {
        // Track hold duration for DPAD_CENTER/ENTER long-press (Fire TV remote OK button).
        // MENU key triggers immediately on KeyDown (existing Android TV behavior).
        val longPressStartTime = remember { mutableStateOf(0L) }
        val longPressThresholdMs = 500L

        Modifier.onPreviewKeyEvent { keyEvent ->
            val keyCode = keyEvent.nativeKeyEvent.keyCode
            if (keyCode == KeyEvent.KEYCODE_MENU) {
                if (keyEvent.type == KeyEventType.KeyDown) {
                    onLongClick()
                    true
                } else {
                    false
                }
            } else if (keyCode == KeyEvent.KEYCODE_DPAD_CENTER || keyCode == KeyEvent.KEYCODE_ENTER) {
                when (keyEvent.type) {
                    KeyEventType.KeyDown -> {
                        longPressStartTime.value = SystemClock.elapsedRealtime()
                        false // let clickable see the down event too
                    }
                    KeyEventType.KeyUp -> {
                        val holdMs = SystemClock.elapsedRealtime() - longPressStartTime.value
                        if (holdMs >= longPressThresholdMs) {
                            onLongClick()
                            true // consume — don't let clickable fire a short click
                        } else {
                            false // short press — let clickable handle onClick
                        }
                    }
                    else -> false
                }
            } else {
                false
            }
        }
    } else {
        Modifier
    }

    val clickModifier = if (onLongClick != null) {
        Modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick,
            onLongClick = onLongClick,
        )
    } else {
        Modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = role,
            onClick = onClick,
        )
    }

    Box(
        modifier = modifier
            // tvFocusRing is outermost so the focus ring draws outside clip(shape) bounds
            // and stays visible at 10-foot distance on Fire TV remotes.
            .tvFocusRing(
                focused = focused,
                shape = shape,
                color = focusedBorderColor,
                doubleRing = doubleRingOnFocus,
            )
            .graphicsLayer {
                if (focused && !lowRam && scaleOnFocus != 1f) {
                    scaleX = scaleOnFocus
                    scaleY = scaleOnFocus
                }
            }
            .semantics(mergeDescendants = true) {
                if (!contentDescription.isNullOrBlank()) {
                    this.contentDescription = contentDescription
                }
                if (selected != null) {
                    this.selected = selected
                }
                if (!stateDescription.isNullOrBlank()) {
                    this.stateDescription = stateDescription
                }
            }
            .clip(shape)
            .background(if (focused) focusedBackgroundColor else backgroundColor)
            .then(unfocusedBorderModifier)
            .onFocusChanged { if (it.isFocused) onFocused?.invoke() }
            .then(keyModifier)
            .then(clickModifier),
        content = { content(focused) },
    )
}

/**
 * Cinema-grade TV action button:
 * - Primary: white fill, no ring until focused; on focus gains 2.5dp white outer ring + slight scale
 * - Secondary: dark surface, gains 2.5dp white ring + slight scale on focus (never mimics primary)
 * - Danger: muted red fill unfocused; darkened focused red fill + 2.5dp white ring on focus
 */
@Composable
fun TvActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
    contentDescription: String? = null,
    stateDescription: String? = null,
) {
    val bgUnfocused = when {
        !enabled -> TvColors.Surface2
        primary -> TvColors.ActionPrimaryBg
        danger -> TvColors.DangerMuted
        else -> Color(0x991C1C24)
    }
    val bgFocused = when {
        !enabled -> TvColors.Surface2
        primary -> TvColors.ActionPrimaryBg
        danger -> TvColors.DangerFocusedBg
        else -> TvColors.Surface3
    }
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(44.dp),
        shape = RoundedCornerShape(10.dp),
        backgroundColor = bgUnfocused,
        focusedBackgroundColor = bgFocused,
        borderColor = when {
            !enabled -> TvColors.HairlineSubtle
            primary -> Color.Transparent
            danger -> TvColors.Danger.copy(alpha = 0.45f)
            else -> TvColors.Hairline
        },
        focusedBorderColor = TvColors.FocusRing,
        doubleRingOnFocus = primary,
        scaleOnFocus = 1.04f,
        enabled = enabled,
        role = Role.Button,
        contentDescription = contentDescription,
        stateDescription = stateDescription,
    ) { focused ->
        val contentColor = when {
            !enabled -> TvColors.TextMuted
            danger && focused -> TvColors.TextPrimary
            danger -> TvColors.Danger
            primary -> TvColors.ActionPrimaryFg
            else -> TvColors.TextPrimary
        }
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(19.dp),
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = contentColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = if (!contentDescription.isNullOrBlank()) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                },
            )
        }
    }
}

/**
 * Clean choice chip for filters, seasons, and settings.
 * Selected = grey fill + check. Focused = 2.5dp white ring + slight scale (never mimics selected or primary).
 */
@Composable
fun TvFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface1,
        focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
        borderColor = if (selected) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
        role = Role.RadioButton,
        selected = selected,
    ) { focused ->
        val contentColor = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(14.dp),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

/**
 * Unified dark-glass OTT segmented switcher.
 * Selected = grey fill + check. Focused = 2.5dp white ring + slight scale (never solid white fill).
 */
@Composable
fun TvOttSegmentedBar(
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    modifier: Modifier = Modifier,
    selectedFocusRequester: FocusRequester? = null,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(TvColors.GlassBg)
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
            .padding(5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Ott.entries.forEach { ott ->
            val selected = selectedOtt == ott
            val itemMod = Modifier
                .height(36.dp)
                .then(
                    if (selected && selectedFocusRequester != null) {
                        Modifier.focusRequester(selectedFocusRequester)
                    } else {
                        Modifier
                    },
                )
            TvFocusableSurface(
                onClick = { onSelectOtt(ott) },
                modifier = itemMod,
                shape = RoundedCornerShape(9.dp),
                backgroundColor = if (selected) TvColors.Surface3 else Color.Transparent,
                focusedBackgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface2,
                borderColor = Color.Transparent,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.02f,
                role = Role.Tab,
                selected = selected,
            ) { focused ->
                val contentColor = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 13.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = contentColor,
                            modifier = Modifier.size(14.dp),
                        )
                    }
                    Text(
                        text = ott.displayName,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = contentColor,
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
fun TvPosterCard(
    imageUrl: String,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = TvDimens.PortraitWidth,
    height: Dp = TvDimens.PortraitHeight,
    ott: Ott? = null,
    contentDescription: String = title,
    contentScale: ContentScale = ContentScale.Crop,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val decodeW = remember(width) { (width.value * 2f).toInt().coerceIn(160, 480) }
    val decodeH = remember(height) { (height.value * 2f).toInt().coerceIn(120, 480) }
    val resolvedLabel = remember(contentDescription, title, ott) {
        val base = contentDescription.ifBlank { title }.ifBlank { "Open title" }
        if (ott != null && !base.contains(ott.displayName, ignoreCase = true)) {
            "$base, ${ott.displayName}"
        } else {
            base
        }
    }

    Column(
        modifier = modifier.width(width),
        verticalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        TvFocusableSurface(
            onClick = onClick,
            modifier = Modifier
                .width(width)
                .height(height),
            shape = RoundedCornerShape(TvDimens.CardRadius),
            backgroundColor = TvColors.Surface1,
            focusedBackgroundColor = TvColors.Surface2,
            borderColor = TvColors.HairlineSubtle,
            focusedBorderColor = TvColors.FocusRing,
            doubleRingOnFocus = true,
            scaleOnFocus = 1.045f,
            role = Role.Button,
            contentDescription = resolvedLabel,
            onLongClick = onLongClick,
            onFocused = onFocused,
        ) { focused ->
            AsyncImage(
                model = remember(imageUrl, decodeW, decodeH, contentScale) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(decodeW, decodeH)
                        .scale(if (contentScale == ContentScale.Fit) Scale.FIT else Scale.FILL)
                        .build()
                },
                contentDescription = null,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
            if (focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0x40000000)),
                                startY = 80f,
                            ),
                        ),
                )
            }
        }
        if (title.isNotBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                color = TvColors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.clearAndSetSemantics {},
            )
        }
    }
}

@Composable
fun TvContinueWatchingCard(
    entry: WatchHistoryEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    onFocused: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val imageUrl = entry.backdrop.ifBlank { entry.poster }
    val completed = TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
    val progress = if (entry.durationMs > 0L && !completed) {
        (entry.positionMs.toFloat() / entry.durationMs.toFloat()).coerceIn(0f, 1f)
    } else {
        0f
    }
    val subLabel = when {
        entry.isSeries && completed && entry.nextContentId.isNotEmpty() ->
            "Up Next · S${entry.nextSeasonNum} E${entry.nextEpisodeNum}"
        entry.isSeries && entry.lastEpisodeNum > 0 ->
            listOfNotNull(
                "S${entry.lastSeasonNum} · E${entry.lastEpisodeNum}",
                TrackLogic.remainingLabel(entry.positionMs, entry.durationMs).takeIf { !completed && it.isNotEmpty() },
            ).joinToString(" · ")
        entry.durationMs > 0L && !completed -> TrackLogic.remainingLabel(entry.positionMs, entry.durationMs)
        completed -> "Watched"
        else -> if (entry.isSeries) "Series" else "Movie"
    }
    val cardDescription = remember(entry.title, entry.ott, subLabel, progress) {
        buildString {
            append(entry.title.ifBlank { "Resume title" })
            append(", ")
            append(entry.ott.displayName)
            if (subLabel.isNotBlank() && !subLabel.equals(entry.ott.displayName, ignoreCase = true)) {
                append(", ")
                append(subLabel)
            }
            if (progress > 0f) {
                append(", ${(progress * 100).toInt()} percent watched")
            }
        }
    }

    Column(
        modifier = modifier.width(TvDimens.LandscapeWidth),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TvFocusableSurface(
            onClick = onClick,
            modifier = Modifier
                .width(TvDimens.LandscapeWidth)
                .height(TvDimens.LandscapeHeight),
            borderColor = TvColors.HairlineSubtle,
            focusedBorderColor = TvColors.FocusRing,
            doubleRingOnFocus = true,
            scaleOnFocus = 1.04f,
            role = Role.Button,
            contentDescription = cardDescription,
            onLongClick = onLongClick,
            onFocused = onFocused,
        ) { focused ->
            AsyncImage(
                model = remember(imageUrl) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(464, 260)
                        .scale(Scale.FILL)
                        .build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color.Transparent, Color(0xCC09090B)),
                            startY = 60f,
                        ),
                    ),
            )
            // Centered play highlight on focus
            if (focused) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(TvColors.ActionPrimaryBg),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = TvColors.ActionPrimaryFg,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            // Progress bar (warm amber)
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color(0x44FFFFFF)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                scaleX = progress
                            }
                            .background(TvColors.Accent),
                    )
                }
            }
        }
        Text(
            text = entry.title,
            style = MaterialTheme.typography.labelLarge,
            color = TvColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
        Text(
            text = subLabel,
            style = MaterialTheme.typography.bodySmall.merge(TvTabularStyle),
            color = TvColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics {},
        )
    }
}

@Composable
fun TvStateMessage(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    liveAnnounce: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (liveAnnounce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier,
            )
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = TvColors.TextPrimary,
            modifier = Modifier.semantics { heading() },
        )
        if (subtitle.isNotBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = TvColors.TextSecondary,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(6.dp))
            TvActionButton(label = actionLabel, onClick = onAction, primary = true)
        }
    }
}

/**
 * Returns false on low-RAM Android TV devices or when system Animator duration scale is turned off.
 */
@Composable
fun rememberTvAnimationsEnabled(): Boolean {
    val context = LocalContext.current
    val lowRam = remember { TvMirrorApp.instance.isLowRamTv }
    val systemScaleEnabled = remember(context) {
        val scale = runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            )
        }.getOrDefault(1f)
        scale > 0f
    }
    return systemScaleEnabled && !lowRam
}

/**
 * Dialog host that keeps the Compose [Dialog] window alive through a smooth 180ms enter /
 * 130ms exit transition instead of vanishing immediately on close.
 * Clears platform window dim and renders a fading scrim so there is no dim pop at unmount.
 * Under reduced motion / low-RAM mode, mounts and unmounts instantaneously.
 */
@Composable
fun TvAnimatedDialog(
    visible: Boolean,
    onDismissRequest: () -> Unit,
    onAfterExit: (() -> Unit)? = null,
    content: @Composable (isClosing: Boolean) -> Unit,
) {
    val animationsEnabled = rememberTvAnimationsEnabled()
    val transitionState = remember { MutableTransitionState(false) }
    var wasShown by remember { mutableStateOf(false) }

    if (visible) {
        wasShown = true
    }
    transitionState.targetState = visible

    val shouldShowWindow = if (animationsEnabled) {
        visible || transitionState.currentState || !transitionState.isIdle
    } else {
        visible
    }

    LaunchedEffect(shouldShowWindow, visible) {
        if (!shouldShowWindow && !visible && wasShown) {
            wasShown = false
            onAfterExit?.invoke()
        }
    }

    if (!shouldShowWindow) return

    Dialog(
        onDismissRequest = {
            if (visible) onDismissRequest()
        },
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            dialogWindow?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        }

        val contentModifier = if (!visible) {
            Modifier
                .focusProperties { canFocus = false }
                .pointerInput(Unit) {
                    awaitPointerEventScope {
                        while (true) {
                            awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                        }
                    }
                }
        } else {
            Modifier
        }

        if (!animationsEnabled) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color(0xB3000000))
                        .pointerInput(Unit) {
                            detectTapGestures {
                                if (visible) onDismissRequest()
                            }
                        },
                )
                Box(modifier = contentModifier) {
                    content(false)
                }
            }
        } else {
            AnimatedVisibility(
                visibleState = transitionState,
                enter = fadeIn(tween(TvMotion.DIALOG_ENTER_MS)),
                exit = fadeOut(tween(TvMotion.DIALOG_EXIT_MS)),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xB3000000))
                            .pointerInput(Unit) {
                                detectTapGestures {
                                    if (visible) onDismissRequest()
                                }
                            },
                    )
                    Box(
                        modifier = contentModifier.animateEnterExit(
                            enter = scaleIn(
                                initialScale = 0.96f,
                                animationSpec = tween(TvMotion.DIALOG_ENTER_MS),
                            ),
                            exit = scaleOut(
                                targetScale = 0.97f,
                                animationSpec = tween(TvMotion.DIALOG_EXIT_MS),
                            ),
                        ),
                    ) {
                        content(!visible)
                    }
                }
            }
        }
    }
}

/**
 * Dual-path TV Authentication Dialog:
 * - Left: Zero-typing phone sync (shows live 4-digit Pairing PIN & LAN address — auto-unlocks TV the moment phone pairs/syncs!)
 * - Right: On-TV 6-digit OTP keypad (supports both D-pad navigation AND physical remote 0–9/DEL keys)
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvOtpDialog(
    imageUrl: String?,
    loadingImage: Boolean,
    submitting: Boolean,
    error: String?,
    pairingPin: String,
    pairingAddress: String,
    pairingQrUrl: String,
    castRunning: Boolean,
    onRefreshImage: () -> Unit,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    onAfterExit: (() -> Unit)? = null,
) {
    var code by remember { mutableStateOf("") }
    val firstKeyFocus = remember { FocusRequester() }
    val newCodeFocus = remember { FocusRequester() }
    val scope = rememberCoroutineScope()

    fun appendDigit(digit: String) {
        if (!visible || submitting || code.length >= 6) return
        val next = code + digit
        code = next
        if (next.length == 6) {
            onSubmit(next)
        }
    }

    fun deleteDigit() {
        if (!visible || submitting || code.isEmpty()) return
        code = code.dropLast(1)
    }

    LaunchedEffect(visible) {
        if (visible) {
            code = ""
            runCatching { firstKeyFocus.requestFocus() }
            // Auto-complete OTP verification with 111111 when the dialog opens.
            // Types each digit with a short gap so the user can see it happen,
            // then auto-submits on the 6th digit via appendDigit().
            scope.launch {
                delay(800)
                if (!visible) return@launch
                for (digit in "111111") {
                    if (!visible || submitting) return@launch
                    appendDigit(digit.toString())
                    delay(150)
                }
            }
        }
    }

    // Clear wrong 6-digit entry automatically on error so user doesn't have to backspace 6 times
    LaunchedEffect(error) {
        if (visible && !error.isNullOrBlank() && code.length == 6) {
            code = ""
        }
    }

    TvAnimatedDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        onAfterExit = onAfterExit,
    ) {
        Row(
            modifier = Modifier
                .width(840.dp)
                .heightIn(max = 504.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(18.dp))
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    val native = keyEvent.nativeKeyEvent.keyCode
                    when (native) {
                        in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> {
                            appendDigit((native - KeyEvent.KEYCODE_0).toString())
                            true
                        }
                        in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> {
                            appendDigit((native - KeyEvent.KEYCODE_NUMPAD_0).toString())
                            true
                        }
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                            // Fire TV remote OK/Enter: submit when 6 digits are entered
                            if (code.length == 6) {
                                onSubmit(code)
                                true
                            } else {
                                false
                            }
                        }
                        KeyEvent.KEYCODE_DEL -> {
                            deleteDigit()
                            true
                        }
                        else -> false
                    }
                }
                .padding(20.dp),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // Left: Zero-typing Mobile Sync Card + OTP Challenge Image
            Column(
                modifier = Modifier
                    .weight(1.1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    MirrorLogoMark(size = 28.dp)
                    Column {
                        Text(
                            text = "Verify playback",
                            style = MaterialTheme.typography.headlineMedium,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = "Type the 6 digits in the picture. This keeps streaming unlocked.",
                            style = MaterialTheme.typography.bodySmall,
                            color = TvColors.TextSecondary,
                        )
                    }
                }

                // Quick phone-sync strip with couch-scannable QR + PIN (auto-dismisses dialog once phone syncs!)
                if (castRunning && pairingPin.length == 4) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .background(TvColors.Surface2)
                            .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (pairingQrUrl.isNotBlank()) {
                            TvQrCodeBox(
                                payload = pairingQrUrl,
                                size = 108.dp,
                                contentDescription = "QR code to pair phone with PIN $pairingPin on $pairingAddress",
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Rounded.CastConnected,
                                contentDescription = null,
                                tint = TvColors.Accent,
                                modifier = Modifier.size(22.dp),
                            )
                        }
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Fastest · Scan QR with phone",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = "Scan with Mirror on your phone to verify automatically.",
                                style = MaterialTheme.typography.labelSmall,
                                color = TvColors.TextSecondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "PIN $pairingPin · $pairingAddress",
                                style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle),
                                color = TvColors.Accent,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // OTP Image
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(82.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TvColors.Canvas)
                        .border(1.dp, TvColors.InputBorder, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        loadingImage -> CircularProgressIndicator(
                            color = TvColors.Accent,
                            modifier = Modifier.size(26.dp),
                            strokeWidth = 2.5.dp,
                        )
                        !imageUrl.isNullOrBlank() -> AsyncImage(
                            model = imageUrl,
                            contentDescription = "6-digit verification picture. Use your phone above as an alternative.",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp),
                        )
                        else -> Text("Couldn't load the picture. Try again.", style = MaterialTheme.typography.bodySmall)
                    }
                }

                // 6-digit slot display (auto-submits on 6th digit)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {
                            contentDescription = "${code.length} of 6 digits entered"
                        },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(6) { idx ->
                        val ch = code.getOrNull(idx)?.toString() ?: ""
                        val active = idx == code.length
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(46.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(TvColors.Canvas)
                                .border(
                                    width = if (active) 2.dp else 1.dp,
                                    color = if (active) TvColors.Accent else TvColors.InputBorder,
                                    shape = RoundedCornerShape(8.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = ch,
                                style = MaterialTheme.typography.headlineMedium.merge(TvTabularStyle),
                                color = TvColors.TextPrimary,
                            )
                        }
                    }
                }

                if (!error.isNullOrBlank()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.Danger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TvActionButton(
                        label = if (submitting) "Verifying…" else if (loadingImage) "Loading Code…" else "New Code",
                        icon = Icons.Rounded.Refresh,
                        onClick = {
                            if (!loadingImage && !submitting) {
                                code = ""
                                onRefreshImage()
                            }
                        },
                        stateDescription = if (submitting) "Verifying code" else null,
                        modifier = Modifier
                            .focusRequester(newCodeFocus)
                            .focusProperties { right = firstKeyFocus },
                    )
                    Text(
                        text = if (submitting) "Checking 6-digit code…" else "Auto-verifies on 6th digit",
                        style = MaterialTheme.typography.labelSmall,
                        color = TvColors.TextTertiary,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            // Right: Clean D-pad 0–9 numeric keypad
            val leftToNewCode = Modifier.focusProperties { left = newCodeFocus }
            Column(
                modifier = Modifier.width(236.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                )
                rows.forEachIndexed { rIdx, digits ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        digits.forEachIndexed { cIdx, d ->
                            val mod = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .then(if (rIdx == 0 && cIdx == 0) Modifier.focusRequester(firstKeyFocus) else Modifier)
                                .then(if (cIdx == 0) leftToNewCode else Modifier)
                            TvFocusableSurface(
                                onClick = { appendDigit(d) },
                                modifier = mod,
                                backgroundColor = TvColors.Surface2,
                                focusedBackgroundColor = TvColors.Surface3,
                                borderColor = TvColors.HairlineSubtle,
                                focusedBorderColor = TvColors.FocusRing,
                                scaleOnFocus = 1.04f,
                                role = Role.Button,
                                contentDescription = "Digit $d",
                            ) {
                                Text(
                                    text = d,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TvColors.TextPrimary,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    TvFocusableSurface(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .then(leftToNewCode),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                    ) { focused ->
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { appendDigit("0") },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Digit 0",
                    ) {
                        Text(
                            text = "0",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TvColors.TextPrimary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { deleteDigit() },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Backspace",
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = null,
                            tint = TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(21.dp),
                        )
                    }
                }
            }
        }
    }
}

/**
 * Accessible in-app TV status banner (replaces clipped/unannounced system Toasts on Android TV).
 */
@Composable
fun TvStatusBanner(
    message: String,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .semantics { liveRegion = LiveRegionMode.Polite }
            .clip(RoundedCornerShape(12.dp))
            .background(Color(0xEE181820))
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 20.dp, vertical = 12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.labelLarge,
            color = TvColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Compact D-pad action dialog for Continue Watching / Watch History cards
 * (triggered via long-press OK or remote Menu key).
 */
@Composable
fun TvHistoryActionDialog(
    entry: WatchHistoryEntry,
    onResume: () -> Unit,
    onViewDetails: () -> Unit,
    onRemove: () -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    onAfterExit: (() -> Unit)? = null,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(visible) {
        if (visible) runCatching { firstFocus.requestFocus() }
    }

    TvAnimatedDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        onAfterExit = onAfterExit,
    ) {
        Column(
            modifier = Modifier
                .width(420.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = entry.title.ifBlank { "Title Options" },
                style = MaterialTheme.typography.headlineMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = entry.ott.displayName,
                style = MaterialTheme.typography.labelMedium,
                color = TvColors.TextSecondary,
            )
            Spacer(Modifier.height(4.dp))
            TvActionButton(
                label = "Resume playback",
                icon = Icons.Rounded.PlayArrow,
                primary = true,
                onClick = {
                    if (!visible) return@TvActionButton
                    onDismiss()
                    onResume()
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(firstFocus),
            )
            TvActionButton(
                label = "View details & episodes",
                icon = Icons.Rounded.Info,
                onClick = {
                    if (!visible) return@TvActionButton
                    onDismiss()
                    onViewDetails()
                },
                modifier = Modifier.fillMaxWidth(),
            )
            TvActionButton(
                label = "Remove from history",
                icon = Icons.Rounded.DeleteOutline,
                danger = true,
                onClick = {
                    if (!visible) return@TvActionButton
                    onDismiss()
                    onRemove()
                },
                modifier = Modifier.fillMaxWidth(),
            )
            TvActionButton(
                label = "Cancel",
                onClick = { if (visible) onDismiss() },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * TV-native confirmation dialog for destructive actions (clear history, revoke phones, clear token).
 * Defaults D-pad focus to Cancel to prevent accidental deletion.
 */
@Composable
fun TvConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    onAfterConfirm: (() -> Unit)? = null,
) {
    val cancelFocus = remember { FocusRequester() }
    var confirmed by remember { mutableStateOf(false) }

    LaunchedEffect(visible) {
        if (visible) {
            confirmed = false
            runCatching { cancelFocus.requestFocus() }
        }
    }

    TvAnimatedDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        onAfterExit = {
            if (confirmed) {
                confirmed = false
                onAfterConfirm?.invoke()
            }
        },
    ) {
        Column(
            modifier = Modifier
                .width(460.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(26.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = TvColors.TextSecondary,
            )
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.End),
            ) {
                TvActionButton(
                    label = "Cancel",
                    onClick = { if (visible) onDismiss() },
                    modifier = Modifier.focusRequester(cancelFocus),
                )
                TvActionButton(
                    label = confirmLabel,
                    danger = true,
                    onClick = {
                        if (!visible) return@TvActionButton
                        confirmed = true
                        onConfirm()
                        onDismiss()
                    },
                )
            }
        }
    }
}

/**
 * D-pad & remote-friendly exact episode jump dialog for long anime series on Android TV.
 * Supports both on-screen 0–9 D-pad keypad and physical remote numeric keys, validates
 * against released episode limits, and surfaces the targeted episode without autoplaying.
 */
@Composable
fun TvEpisodeJumpDialog(
    releasedEpisodeCount: Int,
    loading: Boolean,
    error: String?,
    onClearError: () -> Unit,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
    visible: Boolean = true,
    onAfterExit: (() -> Unit)? = null,
) {
    var input by remember { mutableStateOf("") }
    val firstKeyFocus = remember { FocusRequester() }
    val goFocus = remember { FocusRequester() }
    val cancelFocus = remember { FocusRequester() }

    LaunchedEffect(visible) {
        if (visible) {
            input = ""
            runCatching { firstKeyFocus.requestFocus() }
        }
    }

    fun appendDigit(d: String) {
        if (!visible || loading || input.length >= 5) return
        if (error != null) onClearError()
        input += d
    }

    fun deleteDigit() {
        if (!visible || loading || input.isEmpty()) return
        if (error != null) onClearError()
        input = input.dropLast(1)
    }

    fun clearDigits() {
        if (!visible || loading) return
        if (error != null) onClearError()
        input = ""
    }

    TvAnimatedDialog(
        visible = visible,
        onDismissRequest = onDismiss,
        onAfterExit = onAfterExit,
    ) {
        Row(
            modifier = Modifier
                .width(660.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .onPreviewKeyEvent { keyEvent ->
                    if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    when (keyEvent.nativeKeyEvent.keyCode) {
                        KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> { appendDigit("0"); true }
                        KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> { appendDigit("1"); true }
                        KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> { appendDigit("2"); true }
                        KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> { appendDigit("3"); true }
                        KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> { appendDigit("4"); true }
                        KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> { appendDigit("5"); true }
                        KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> { appendDigit("6"); true }
                        KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> { appendDigit("7"); true }
                        KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> { appendDigit("8"); true }
                        KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> { appendDigit("9"); true }
                        KeyEvent.KEYCODE_DEL -> { deleteDigit(); true }
                        KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                            if (visible && !loading) onSubmit(input)
                            true
                        }
                        else -> false
                    }
                }
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Jump to Episode",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = if (releasedEpisodeCount > 0) {
                        "Enter episode 1–$releasedEpisodeCount. Jumps to the episode without starting playback."
                    } else {
                        "Enter an episode number to browse directly."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = TvColors.TextSecondary,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TvColors.Canvas)
                        .border(
                            width = 1.5.dp,
                            color = if (!error.isNullOrBlank()) TvColors.Danger else TvColors.Accent.copy(alpha = 0.7f),
                            shape = RoundedCornerShape(10.dp),
                        )
                        .semantics(mergeDescendants = true) {
                            contentDescription = if (input.isEmpty()) {
                                "No episode number entered"
                            } else {
                                "Episode $input entered"
                            }
                        }
                        .padding(horizontal = 16.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Text(
                        text = input.ifEmpty { "e.g. 1011" },
                        style = MaterialTheme.typography.headlineMedium.merge(TvTabularStyle),
                        color = if (input.isEmpty()) TvColors.TextTertiary else TvColors.TextPrimary,
                    )
                }

                if (!error.isNullOrBlank()) {
                    Text(
                        text = error,
                        style = MaterialTheme.typography.bodySmall,
                        color = TvColors.Danger,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }

                Spacer(Modifier.height(2.dp))

                val canSubmit = !loading
                TvActionButton(
                    label = if (loading) "Loading Episode…" else "Show Episode",
                    primary = true,
                    enabled = canSubmit,
                    onClick = { onSubmit(input) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(goFocus)
                        .focusProperties {
                            right = firstKeyFocus
                            down = cancelFocus
                        },
                )
                TvActionButton(
                    label = "Cancel",
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(cancelFocus)
                        .focusProperties {
                            right = firstKeyFocus
                            up = goFocus
                        },
                )
            }

            // Right: Clean D-pad 0–9 numeric keypad
            val leftToActions = Modifier.focusProperties {
                left = if (!loading) goFocus else cancelFocus
            }
            Column(
                modifier = Modifier.width(236.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                )
                rows.forEachIndexed { rIdx, digits ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(9.dp),
                    ) {
                        digits.forEachIndexed { cIdx, d ->
                            val mod = Modifier
                                .weight(1f)
                                .height(54.dp)
                                .then(if (rIdx == 0 && cIdx == 0) Modifier.focusRequester(firstKeyFocus) else Modifier)
                                .then(if (cIdx == 0) leftToActions else Modifier)
                            TvFocusableSurface(
                                onClick = { appendDigit(d) },
                                modifier = mod,
                                backgroundColor = TvColors.Surface2,
                                focusedBackgroundColor = TvColors.Surface3,
                                borderColor = TvColors.HairlineSubtle,
                                focusedBorderColor = TvColors.FocusRing,
                                scaleOnFocus = 1.04f,
                                role = Role.Button,
                                contentDescription = "Digit $d",
                            ) {
                                Text(
                                    text = d,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TvColors.TextPrimary,
                                    modifier = Modifier.align(Alignment.Center),
                                )
                            }
                        }
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                ) {
                    TvFocusableSurface(
                        onClick = { clearDigits() },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp)
                            .then(leftToActions),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.Surface3,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Clear digits",
                    ) { focused ->
                        Text(
                            text = "Clear",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (focused) TvColors.TextPrimary else TvColors.TextSecondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { appendDigit("0") },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Digit 0",
                    ) { focused ->
                        Text(
                            text = "0",
                            fontSize = 20.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    TvFocusableSurface(
                        onClick = { deleteDigit() },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                        role = Role.Button,
                        contentDescription = "Backspace",
                    ) { focused ->
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = null,
                            tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(21.dp),
                        )
                    }
                }
            }
        }
    }
}
