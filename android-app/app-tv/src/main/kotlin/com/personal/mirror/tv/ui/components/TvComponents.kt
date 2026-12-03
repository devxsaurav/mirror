package com.personal.mirror.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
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
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens

/**
 * Low-overhead D-pad focusable container.
 * Uses crisp amber focus border and skips scaling on low-RAM TV sticks so D-pad scrolling stays 60fps.
 */
@Composable
fun TvFocusableSurface(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(TvDimens.CardRadius),
    backgroundColor: Color = TvColors.Surface1,
    focusedBackgroundColor: Color = TvColors.Surface2,
    borderColor: Color = TvColors.Hairline,
    focusedBorderColor: Color = TvColors.Accent,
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
            .border(
                width = if (focused) TvDimens.FocusBorderWidth else 1.dp,
                color = if (focused) focusedBorderColor else borderColor,
                shape = shape,
            )
            .onFocusChanged { if (it.isFocused) onFocused?.invoke() }
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .focusable(enabled = enabled, interactionSource = interactionSource),
        content = { content(focused) },
    )
}

@Composable
fun TvActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    primary: Boolean = false,
    enabled: Boolean = true,
) {
    TvFocusableSurface(
        onClick = onClick,
        modifier = modifier.height(46.dp),
        shape = RoundedCornerShape(10.dp),
        backgroundColor = if (primary) TvColors.ActionPrimaryBg else TvColors.Surface2,
        focusedBackgroundColor = if (primary) TvColors.Accent else TvColors.Surface3,
        borderColor = if (primary) Color.Transparent else TvColors.Hairline,
        focusedBorderColor = if (primary) TvColors.TextPrimary else TvColors.Accent,
        scaleOnFocus = 1.02f,
        enabled = enabled,
    ) { focused ->
        val contentColor = when {
            !enabled -> TvColors.TextTertiary
            primary -> TvColors.ActionPrimaryFg
            focused -> TvColors.TextPrimary
            else -> TvColors.TextPrimary
        }
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp),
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
        shape = RoundedCornerShape(20.dp),
        backgroundColor = if (selected) TvColors.Surface3 else TvColors.Surface1,
        focusedBackgroundColor = TvColors.Surface3,
        borderColor = if (selected) TvColors.Accent else TvColors.Hairline,
        focusedBorderColor = TvColors.Accent,
        scaleOnFocus = 1.02f,
    ) { focused ->
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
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
                style = MaterialTheme.typography.labelMedium,
                color = if (selected || focused) TvColors.TextPrimary else TvColors.TextSecondary,
                maxLines = 1,
            )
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
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        TvFocusableSurface(
            onClick = onClick,
            modifier = Modifier
                .width(width)
                .height(height),
            shape = RoundedCornerShape(TvDimens.CardRadius),
            backgroundColor = TvColors.Surface1,
            focusedBackgroundColor = TvColors.Surface2,
            borderColor = TvColors.Hairline,
            focusedBorderColor = TvColors.Accent,
            onFocused = onFocused,
        ) {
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
                        .padding(7.dp)
                        .size(8.dp)
                        .clip(CircleShape)
                        .background(TvColors.ottDot(ott)),
                )
            }
        }
        if (title.isNotBlank()) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodySmall,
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
            onFocused = onFocused,
        ) { focused ->
            AsyncImage(
                model = remember(imageUrl) {
                    ImageRequest.Builder(context)
                        .data(imageUrl)
                        .size(448, 252)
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
                            colors = listOf(Color.Transparent, Color(0xCC0B0B0D)),
                            startY = 60f,
                        ),
                    ),
            )
            // OTT indicator dot
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(TvColors.ottDot(entry.ott)),
            )
            // Play icon highlight when focused
            if (focused) {
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(TvColors.Accent),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = TvColors.Canvas,
                        modifier = Modifier.size(26.dp),
                    )
                }
            }
            // Progress bar
            if (progress > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .fillMaxWidth()
                        .height(3.5.dp)
                        .background(Color(0x55FFFFFF)),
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
            style = MaterialTheme.typography.bodySmall,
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
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = TvColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(6.dp))
            TvActionButton(label = actionLabel, onClick = onAction, primary = true)
        }
    }
}

/**
 * TV-native OTP verification dialog with a built-in D-pad numeric keypad so users never have
 * to wrestle with the Android TV system keyboard — plus a reminder that Mirror Mobile can sync
 * the token in one tap.
 */
@Composable
fun TvOtpDialog(
    imageUrl: String?,
    loadingImage: Boolean,
    submitting: Boolean,
    error: String?,
    onRefreshImage: () -> Unit,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var code by remember { mutableStateOf("") }
    val firstKeyFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { firstKeyFocus.requestFocus() }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Row(
            modifier = Modifier
                .width(760.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(28.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // Left: OTP challenge image & 6-digit readout
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Verify Playback Token",
                    style = MaterialTheme.typography.headlineMedium,
                )
                Text(
                    text = "Enter the 6-digit code shown below, or tap \"Sync Token\" in Mirror Mobile.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TvColors.TextSecondary,
                )

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(110.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(TvColors.Surface2)
                        .border(1.dp, TvColors.Hairline, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        loadingImage -> CircularProgressIndicator(
                            color = TvColors.Accent,
                            modifier = Modifier.size(28.dp),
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
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(TvColors.Surface2)
                                .border(
                                    width = if (idx == code.length) 2.dp else 1.dp,
                                    color = if (idx == code.length) TvColors.Accent else TvColors.Hairline,
                                    shape = RoundedCornerShape(8.dp),
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = ch,
                                fontSize = 22.sp,
                                fontWeight = FontWeight.Bold,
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
                        label = "Refresh",
                        icon = Icons.Rounded.Refresh,
                        onClick = {
                            code = ""
                            onRefreshImage()
                        },
                        enabled = !loadingImage && !submitting,
                    )
                }
            }

            // Right: D-pad 0–9 numeric keypad
            Column(
                modifier = Modifier.width(240.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val rows = listOf(
                    listOf("1", "2", "3"),
                    listOf("4", "5", "6"),
                    listOf("7", "8", "9"),
                )
                rows.forEachIndexed { rIdx, digits ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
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
                                onClick = {
                                    if (code.length < 6) {
                                        code += d
                                        if (code.length == 6 && !submitting) {
                                            onSubmit(code)
                                        }
                                    }
                                },
                                modifier = mod,
                                scaleOnFocus = 1.03f,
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
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    TvFocusableSurface(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        scaleOnFocus = 1.03f,
                    ) {
                        Text(
                            text = "Cancel",
                            style = MaterialTheme.typography.labelMedium,
                            color = TvColors.TextSecondary,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                    TvFocusableSurface(
                        onClick = {
                            if (code.length < 6) {
                                code += "0"
                                if (code.length == 6 && !submitting) {
                                    onSubmit(code)
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        scaleOnFocus = 1.03f,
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
                        onClick = { if (code.isNotEmpty()) code = code.dropLast(1) },
                        modifier = Modifier
                            .weight(1f)
                            .height(54.dp),
                        scaleOnFocus = 1.03f,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Backspace,
                            contentDescription = "Backspace",
                            tint = TvColors.TextPrimary,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(22.dp),
                        )
                    }
                }
            }
        }
    }
}
