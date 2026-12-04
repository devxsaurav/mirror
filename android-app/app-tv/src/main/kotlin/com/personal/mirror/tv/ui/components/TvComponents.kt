package com.personal.mirror.tv.ui.components

import android.view.KeyEvent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
 * Low-overhead D-pad focusable container.
 * Uses pure alabaster focus ring (never confused with static selection) and skips GPU scaling
 * on low-RAM TV sticks so D-pad navigation stays locked at 60fps.
 */
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvDimens.CardRadius),
    backgroundColor: Color = TvColors.Surface1,
    focusedBackgroundColor: Color = TvColors.Surface2,
    borderColor: Color = TvColors.HairlineSubtle,
    focusedBorderColor: Color = TvColors.FocusRing,
    scaleOnFocus: Float = 1.035f,
    enabled: Boolean = true,
    onFocused: (() -> Unit)? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val lowRam = remember { TvMirrorApp.instance.isLowRamTv }

    Box(
        modifier = modifier
            .graphicsLayer {
                if (focused && !lowRam && scaleOnFocus != 1f) {
                    scaleX = scaleOnFocus
                    scaleY = scaleOnFocus
                }
            }
            .clip(shape)
            .background(if (focused) focusedBackgroundColor else backgroundColor)
            .then(
                if (focused) {
                    Modifier.border(TvDimens.FocusBorderWidth, focusedBorderColor, shape)
                } else if (borderColor != Color.Transparent) {
                    Modifier.border(1.dp, borderColor, shape)
                } else {
                    Modifier
                },
            )
            .onFocusChanged { if (it.isFocused) onFocused?.invoke() }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            ),
        content = { content(focused) },
    )
}

/**
 * Cinema-grade TV action button:
 * - Primary: alabaster surface that stays bold when unfocused, scales cleanly with crisp ring on focus
 * - Secondary: translucent dark glass that flips to bright alabaster on D-pad focus (Apple TV style)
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
) {
    val bgUnfocused = when {
        !enabled -> TvColors.Surface2
        primary -> TvColors.ActionPrimaryBg
        danger -> TvColors.DangerMuted
        else -> Color(0x991C1C24)
    }
    val bgFocused = when {
        !enabled -> TvColors.Surface2
        danger -> TvColors.Danger
        else -> TvColors.ActionPrimaryBg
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
        focusedBorderColor = if (danger) TvColors.FocusRing else TvColors.FocusRing,
        scaleOnFocus = 1.04f,
        enabled = enabled,
    ) { focused ->
        val contentColor = when {
            !enabled -> TvColors.TextMuted
            danger && focused -> TvColors.TextPrimary
            danger -> TvColors.Danger
            primary || focused -> TvColors.ActionPrimaryFg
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
            )
        }
    }
}

/**
 * Clean choice chip for filters, seasons, and settings.
 * Selected state uses subtle tonal lift (never an amber focus-looking outline);
 * D-pad focus flips to high-contrast alabaster so cursor position is unmistakable.
 */
@Composable
fun TvFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    dotColor: Color? = null,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(38.dp),
        shape = RoundedCornerShape(9.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface1,
        focusedBackgroundColor = TvColors.ActionPrimaryBg,
        borderColor = if (selected) Color(0x33FFFFFF) else TvColors.HairlineSubtle,
        focusedBorderColor = TvColors.FocusRing,
        scaleOnFocus = 1.03f,
    ) { focused ->
        Row(
            modifier = Modifier
                .fillMaxHeight()
                .padding(horizontal = 15.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (dotColor != null) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(dotColor),
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(
                    fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = when {
                    focused -> TvColors.ActionPrimaryFg
                    selected -> TvColors.TextPrimary
                    else -> TvColors.TextSecondary
                },
                maxLines = 1,
            )
        }
    }
}

/**
 * Unified dark-glass OTT segmented switcher (matching Mirror Mobile's cinema header).
 * Eliminates the "vibe-coded floating wire pills" look and keeps selected vs focused distinct.
 */
@Composable
fun TvOttSegmentedBar(
    selectedOtt: Ott,
    onSelectOtt: (Ott) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(TvColors.GlassBg)
            .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
            .padding(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Ott.entries.forEach { ott ->
            val selected = selectedOtt == ott
            TvFocusableSurface(
                onClick = { onSelectOtt(ott) },
                modifier = Modifier.height(34.dp),
                shape = RoundedCornerShape(9.dp),
                backgroundColor = if (selected) Color(0x2EFFFFFF) else Color.Transparent,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = Color.Transparent,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.0f,
            ) { focused ->
                Row(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(
                                if (selected || focused) TvColors.ottDot(ott)
                                else TvColors.ottDot(ott).copy(alpha = 0.55f),
                            ),
                    )
                    Text(
                        text = ott.displayName,
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = if (selected || focused) FontWeight.SemiBold else FontWeight.Medium,
                        ),
                        color = when {
                            focused -> TvColors.ActionPrimaryFg
                            selected -> TvColors.TextPrimary
                            else -> TvColors.TextSecondary
                        },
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
    onFocused: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val decodeW = remember(width) { (width.value * 2f).toInt().coerceIn(160, 480) }
    val decodeH = remember(height) { (height.value * 2f).toInt().coerceIn(120, 480) }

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
            scaleOnFocus = 1.045f,
            onFocused = onFocused,
        ) { focused ->
            AsyncImage(
                model = remember(imageUrl, decodeW, decodeH) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(decodeW, decodeH)
                        .scale(Scale.FILL)
                        .build()
                },
                contentDescription = title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (ott != null) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Color(0xB809090B))
                        .padding(horizontal = 6.dp, vertical = 3.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(6.dp)
                                .clip(CircleShape)
                                .background(TvColors.ottDot(ott)),
                        )
                        Text(
                            text = ott.code.uppercase(),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold,
                                color = TvColors.TextPrimary,
                            ),
                        )
                    }
                }
            }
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
            )
        }
    }
}

@Composable
fun TvContinueWatchingCard(
    entry: WatchHistoryEntry,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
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
            "S${entry.lastSeasonNum} · E${entry.lastEpisodeNum}"
        entry.durationMs > 0L && !completed -> {
            val minsLeft = ((entry.durationMs - entry.positionMs) / 60_000L).coerceAtLeast(1L)
            "${minsLeft}m left"
        }
        else -> entry.ott.displayName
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
            scaleOnFocus = 1.04f,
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
                contentDescription = entry.title,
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
            // Compact OTT pill badge
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(5.dp))
                    .background(Color(0xB809090B))
                    .padding(horizontal = 6.dp, vertical = 3.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(TvColors.ottDot(entry.ott)),
                    )
                    Text(
                        text = entry.ott.code.uppercase(),
                        style = MaterialTheme.typography.labelSmall.copy(
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = TvColors.TextPrimary,
                        ),
                    )
                }
            }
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
                            .fillMaxWidth(progress)
                            .height(3.5.dp)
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
        )
        Text(
            text = subLabel,
            style = MaterialTheme.typography.bodySmall.merge(TvTabularStyle),
            color = TvColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun TvStateMessage(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(text = title, style = MaterialTheme.typography.titleLarge, color = TvColors.TextPrimary)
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
 * Dual-path TV Authentication Dialog:
 * - Left: Zero-typing phone sync (shows live 4-digit Pairing PIN & LAN address — auto-unlocks TV the moment phone pairs/syncs!)
 * - Right: On-TV 6-digit OTP keypad (supports both D-pad navigation AND physical remote 0–9/DEL keys)
 */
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
) {
    var code by remember { mutableStateOf("") }
    val firstKeyFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { firstKeyFocus.requestFocus() }
    }

    // Clear wrong 6-digit entry automatically on error so user doesn't have to backspace 6 times
    LaunchedEffect(error) {
        if (!error.isNullOrBlank() && code.length == 6) {
            code = ""
        }
    }

    fun appendDigit(digit: String) {
        if (submitting || code.length >= 6) return
        val next = code + digit
        code = next
        if (next.length == 6) {
            onSubmit(next)
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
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
                        KeyEvent.KEYCODE_DEL -> {
                            if (code.isNotEmpty()) code = code.dropLast(1)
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
                        Text(text = "Unlock Streaming", style = MaterialTheme.typography.headlineMedium)
                        Text(
                            text = "Sync from Mirror Mobile or enter the 6-digit code",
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
                            TvQrCodeBox(payload = pairingQrUrl, size = 108.dp)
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
                                text = "Fastest · Scan QR with Phone",
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Text(
                                text = "Scan with Mirror Mobile or your camera to pair & sync login automatically.",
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
                        .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp)),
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
                            contentDescription = "OTP code",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(8.dp),
                        )
                        else -> Text("Could not load OTP image", style = MaterialTheme.typography.bodySmall)
                    }
                }

                // 6-digit slot display
                Row(
                    modifier = Modifier.fillMaxWidth(),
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
                                    color = if (active) TvColors.Accent else TvColors.Hairline,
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
                    Text(text = error, style = MaterialTheme.typography.bodySmall, color = TvColors.Danger)
                }

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TvActionButton(
                        label = if (submitting) "Verifying…" else "Verify",
                        onClick = { if (code.length == 6 && !submitting) onSubmit(code) },
                        primary = true,
                        enabled = code.length == 6 && !submitting,
                        modifier = Modifier.weight(1f),
                    )
                    TvActionButton(
                        label = "New Code",
                        icon = Icons.Rounded.Refresh,
                        onClick = {
                            code = ""
                            onRefreshImage()
                        },
                        enabled = !loadingImage && !submitting,
                    )
                }
            }

            // Right: Clean D-pad 0–9 numeric keypad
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
                            val mod = if (rIdx == 0 && cIdx == 0) {
                                Modifier
                                    .weight(1f)
                                    .height(54.dp)
                                    .focusRequester(firstKeyFocus)
                            } else {
                                Modifier
                                    .weight(1f)
                                    .height(54.dp)
                            }
                            TvFocusableSurface(
                                onClick = { appendDigit(d) },
                                modifier = mod,
                                backgroundColor = TvColors.Surface2,
                                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                                borderColor = TvColors.HairlineSubtle,
                                focusedBorderColor = TvColors.FocusRing,
                                scaleOnFocus = 1.04f,
                            ) { focused ->
                                Text(
                                    text = d,
                                    fontSize = 20.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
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
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                    ) { focused ->
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (focused) TvColors.ActionPrimaryFg else TvColors.TextSecondary,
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
                        onClick = { if (code.isNotEmpty()) code = code.dropLast(1) },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        backgroundColor = TvColors.Surface2,
                        focusedBackgroundColor = TvColors.ActionPrimaryBg,
                        borderColor = TvColors.HairlineSubtle,
                        focusedBorderColor = TvColors.FocusRing,
                        scaleOnFocus = 1.04f,
                    ) { focused ->
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Backspace",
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
) {
    val cancelFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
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
            Text(text = title, style = MaterialTheme.typography.headlineMedium)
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
                    onClick = onDismiss,
                    modifier = Modifier.focusRequester(cancelFocus),
                )
                TvActionButton(
                    label = confirmLabel,
                    danger = true,
                    onClick = {
                        onConfirm()
                        onDismiss()
                    },
                )
            }
        }
    }
}
