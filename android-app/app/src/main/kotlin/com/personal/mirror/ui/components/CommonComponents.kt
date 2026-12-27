package com.personal.mirror.ui.components

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.ui.theme.LocalReduceMotion
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens
import com.personal.mirror.ui.theme.TabularNumberStyle
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun OttDotBadge(
    ott: Ott,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(Color(0xCC111116))
            .border(0.5.dp, MirrorColors.Hairline, RoundedCornerShape(6.dp))
            .padding(horizontal = if (compact) 6.dp else 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = if (compact) ott.shortLabel else ott.displayName,
            style = MaterialTheme.typography.labelSmall.copy(
                color = MirrorColors.TextPrimary,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
        )
    }
}

@Composable
fun PosterCard(
    imageUrl: String,
    contentDescriptionText: String,
    isPortrait: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") ottBadge: Ott? = null,
    titleBelow: String? = null,
) {
    val shape = RoundedCornerShape(MirrorDimens.PosterRadius)
    val source = remember(imageUrl) { PosterSource() }
    Column(
        modifier = modifier
            .width(if (isPortrait) MirrorDimens.PortraitPosterWidth else MirrorDimens.LandscapePosterWidth)
            .posterClick(source, onClick),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isPortrait) MirrorDimens.PortraitPosterHeight else MirrorDimens.LandscapePosterHeight)
                .clip(shape)
                .background(MirrorColors.Surface2),
        ) {
            MirrorImage(imageUrl, contentDescriptionText, Modifier.fillMaxSize(), source = source)
        }
        if (!titleBelow.isNullOrBlank()) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = titleBelow,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ContinueWatchingCard(
    entry: WatchHistoryEntry,
    onResume: () -> Unit,
    onOpenDetails: () -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
    isDownloaded: Boolean = false,
    onRemove: () -> Unit = onLongPress,
    catalogPoster: String? = null,
) {
    val isUpNext = entry.isSeries && TrackLogic.isCompleted(entry.positionMs, entry.durationMs)
    val progress = if (isUpNext) 0f else TrackLogic.progressFraction(entry.positionMs, entry.durationMs)
    val imageUrl = if (isUpNext && entry.nextStillUrl.isNotEmpty()) {
        entry.nextStillUrl
    } else {
        entry.backdrop.ifEmpty { entry.poster }
    }
    val cardShape = RoundedCornerShape(12.dp)
    val interaction = remember { MutableInteractionSource() }
    val animate = rememberAnimationsEnabled()
    val shownProgress = animateFloatAsState(
        targetValue = progress,
        animationSpec = if (animate) tween(420) else snap(),
        label = "resumeProgress",
    )

    Column(
        modifier = modifier
            .width(240.dp)
            .pressScale(interaction, 0.975f)
            .clip(cardShape)
            .background(MirrorColors.Surface1)
            .border(0.75.dp, MirrorColors.Hairline, cardShape),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(16f / 9f)
                .background(MirrorColors.Surface2)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    onClick = onResume,
                    onLongClick = onLongPress,
                    onClickLabel = if (isUpNext) "Play next episode of ${entry.title}" else "Resume ${entry.title}",
                ),
        ) {
            if (entry.ott == Ott.ANIME) {
                val wide = imageUrl.takeUnless { it == entry.poster || it.contains("/cover/") }.orEmpty()
                AnimeArtwork(wide, catalogPoster ?: entry.poster.ifBlank { imageUrl }, entry.title, Modifier.fillMaxSize())
            } else {
                MirrorImage(
                    model = imageUrl,
                    contentDescription = if (isUpNext) "Play next episode of ${entry.title}" else "Resume ${entry.title}",
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Transparent,
                            0.45f to Color.Transparent,
                            1f to Color(0xBF000000),
                        ),
                    ),
            )
            if (isUpNext) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(8.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(MirrorColors.Accent)
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = "Up Next",
                        style = MaterialTheme.typography.labelSmall.copy(
                            color = MirrorColors.Canvas,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 10.5.sp,
                        ),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(2.dp)
                    .size(44.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Remove ${entry.title} from Continue Watching",
                        onClick = onRemove,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(Color(0xB3000000)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Remove ${entry.title} from Continue Watching",
                        tint = MirrorColors.TextPrimary.copy(alpha = 0.88f),
                        modifier = Modifier.size(14.dp),
                    )
                }
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 10.dp, bottom = 10.dp)
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(MirrorColors.ActionPrimaryBg),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.PlayArrow,
                    contentDescription = null,
                    tint = MirrorColors.ActionPrimaryFg,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (isDownloaded) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 10.dp, bottom = 10.dp)
                        .size(24.dp)
                        .clip(CircleShape)
                        .background(Color(0xB80B0B0D))
                        .border(0.5.dp, MirrorColors.Accent.copy(alpha = 0.65f), CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DownloadDone,
                        contentDescription = "Available offline",
                        tint = MirrorColors.Accent,
                        modifier = Modifier.size(13.dp),
                    )
                }
            }
            if (!isUpNext && progress > 0f) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(horizontal = 10.dp, vertical = 4.dp)
                        .fillMaxWidth()
                        .height(3.dp)
                        .drawBehind {
                            val radius = CornerRadius(size.height / 2f)
                            val filled = size.width * shownProgress.value.coerceIn(0.03f, 1f)
                            drawRoundRect(Color(0x4DFFFFFF), cornerRadius = radius)
                            drawRoundRect(MirrorColors.Accent, size = Size(filled, size.height), cornerRadius = radius)
                        },
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .combinedClickable(
                    interactionSource = interaction,
                    indication = LocalIndication.current,
                    onClick = onOpenDetails,
                    onLongClick = onLongPress,
                    onClickLabel = "Open details for ${entry.title}",
                )
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = entry.title,
                style = MaterialTheme.typography.bodySmall.copy(
                    color = MirrorColors.TextPrimary,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            val remaining = remainingTimeLabel(entry.positionMs, entry.durationMs)
            val sub = when {
                isUpNext && entry.nextEpisodeNum > 0 -> {
                    val sTag = if (entry.nextSeasonNum > 0) "S${entry.nextSeasonNum} " else ""
                    "Up next · ${sTag}E${entry.nextEpisodeNum}"
                }
                isUpNext && entry.lastEpisodeNum > 0 -> {
                    val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} " else ""
                    "Up next · after ${sTag}E${entry.lastEpisodeNum}"
                }
                entry.isSeries && entry.lastEpisodeNum > 0 -> {
                    val sTag = if (entry.lastSeasonNum > 0) "S${entry.lastSeasonNum} " else ""
                    val epTag = "E${entry.lastEpisodeNum}"
                    val remTag = if (remaining.isNotEmpty()) " · $remaining" else ""
                    "$sTag$epTag$remTag"
                }
                remaining.isNotEmpty() -> remaining
                else -> if (entry.isSeries) "Series" else "Movie"
            }
            Text(
                text = sub,
                style = MaterialTheme.typography.labelSmall.merge(TabularNumberStyle).copy(
                    color = MirrorColors.TextSecondary,
                    fontSize = 12.sp,
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private const val ShimmerPeriodMs = 1400L

// One frame callback per window. A fully loaded screen does no shimmer work.
internal class ShimmerClock(private val scope: CoroutineScope) {
    val phase = mutableFloatStateOf(0f)
    private var readers = 0
    private var animation: Job? = null

    fun attach() {
        if (++readers != 1) return
        animation = scope.launch {
            while (isActive) {
                withInfiniteAnimationFrameMillis {
                    phase.floatValue = (it % ShimmerPeriodMs) / ShimmerPeriodMs.toFloat()
                }
            }
        }
    }

    fun detach() {
        if (--readers == 0) {
            animation?.cancel()
            animation = null
        }
    }
}

internal val LocalShimmerClock = staticCompositionLocalOf<ShimmerClock?> { null }

@Composable
fun ShimmerBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = MirrorDimens.PosterRadius,
) {
    val animate = rememberAnimationsEnabled()
    val screenWidth = with(LocalDensity.current) { LocalConfiguration.current.screenWidthDp.dp.toPx() }
    val clock = if (animate) LocalShimmerClock.current else null
    val originX = remember { mutableFloatStateOf(0f) }
    DisposableEffect(clock) {
        clock?.attach()
        onDispose { clock?.detach() }
    }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(cornerRadius))
            .onGloballyPositioned { originX.floatValue = it.positionInRoot().x }
            .drawWithCache {
                val band = screenWidth * 0.6f
                val highlight = Brush.horizontalGradient(
                    colors = listOf(Color.Transparent, MirrorColors.Surface3, Color.Transparent),
                    startX = 0f,
                    endX = band,
                )
                onDrawBehind {
                    drawRect(MirrorColors.Surface2)
                    if (clock != null) {
                        // Positioned in root space: one band travels left to right across the screen.
                        val x = clock.phase.floatValue * (screenWidth + band) - band - originX.floatValue
                        translate(left = x) { drawRect(highlight, size = Size(band, size.height)) }
                    }
                }
            },
    )
}

/** Network image with a shimmer while loading, a short fade in and a quiet failure glyph. */
@Composable
internal fun MirrorImage(
    model: String,
    contentDescription: String?,
    modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Crop,
    source: PosterSource? = null,
    onError: () -> Unit = {},
) {
    val context = LocalContext.current
    val animate = rememberAnimationsEnabled()
    // A shelf composes several posters per frame. Its card already paints a placeholder.
    // Keep shimmer and a fade for the hero, without a separate animation per thumbnail.
    val thumbnail = source != null
    var loading by remember(model, thumbnail) { mutableStateOf(!thumbnail) }
    var failed by remember(model) { mutableStateOf(false) }
    val request = remember(context, model, animate, thumbnail) {
        ImageRequest.Builder(context).data(model).crossfade(if (animate && !thumbnail) 160 else 0).build()
    }
    val imageModifier = if (source == null) modifier else modifier.onPlaced { source.coordinates = it }
    Box(imageModifier, contentAlignment = Alignment.Center) {
        if (loading) ShimmerBox(Modifier.fillMaxSize(), 0.dp)
        AsyncImage(
            model = request,
            contentDescription = contentDescription,
            contentScale = contentScale,
            onSuccess = {
                source?.painter = it.painter
                loading = false
                failed = false
            },
            onError = {
                loading = false
                failed = true
                onError()
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (failed) {
            Icon(
                imageVector = Icons.Rounded.BrokenImage,
                contentDescription = null,
                tint = MirrorColors.TextTertiary.copy(alpha = 0.6f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

/** Subtle shrink while [source] is pressed; a no-op when motion is reduced. */
@Composable
internal fun Modifier.pressScale(source: InteractionSource, pressedScale: Float = 0.96f): Modifier {
    val animate = rememberAnimationsEnabled()
    if (!animate) return this
    val pressed by source.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && animate) pressedScale else 1f,
        animationSpec = tween(120),
        label = "pressScale",
    )
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

@Composable
fun StateMessageBlock(
    title: String,
    subtitle: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    actionIcon: ImageVector? = Icons.Rounded.Refresh,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.bodyMedium,
        )
        if (actionLabel != null && onAction != null) {
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = onAction,
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MirrorColors.ActionPrimaryBg,
                    contentColor = MirrorColors.ActionPrimaryFg,
                ),
            ) {
                if (actionIcon != null) {
                    Icon(
                        imageVector = actionIcon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(actionLabel, style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.ActionPrimaryFg))
            }
        }
    }
}

@Composable
fun ScaleProgressBar(
    progress: Float,
    color: Color,
    trackColor: Color = MirrorColors.Surface3,
    modifier: Modifier = Modifier,
) {
    val clamped = progress.coerceIn(0f, 1f)
    Box(
        modifier = modifier.background(trackColor),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = clamped
                    transformOrigin = TransformOrigin(0f, 0.5f)
                }
                .background(color),
        )
    }
}

fun remainingTimeLabel(positionMs: Long, durationMs: Long): String =
    com.personal.mirror.player.TrackLogic.remainingLabel(positionMs, durationMs)

fun friendlyErrorMessage(raw: String?, fallback: String = "This source isn't responding. Try again."): String {
    val msg = raw?.trim().orEmpty()
    if (msg.isEmpty()) return fallback
    val lower = msg.lowercase()
    return when {
        lower.contains("http 403") || lower.contains("http 401") || lower.contains("http 410") ||
            lower.contains("forbidden") || lower.contains("unauthorized") || lower.contains("no token") ->
            "This source isn't responding. Try again."
        lower.contains("http 404") || lower.contains("not found") ->
            "This title isn't available from this source right now."
        lower.contains("http 5") || lower.contains("bad gateway") || lower.contains("service unavailable") ->
            "This source is having trouble right now. Try again shortly."
        lower.contains("unknownhost") || lower.contains("unable to resolve host") ||
            lower.contains("network is unreachable") || lower.contains("no internet") ||
            lower.contains("econnrefused") || lower.contains("failed to connect") ||
            lower.contains("connection refused") || lower.contains("connection reset") ->
            "Can't connect right now. Check your internet connection and try again."
        lower.contains("timeout") || lower.contains("timed out") ->
            "That took too long. Check your connection and try again."
        lower.contains("http://") || lower.contains("https://") ||
            lower.contains("exception") || lower.contains("errorcodename") ||
            lower.contains("error_code_") || lower.contains("json") ->
            fallback
        else -> msg.replace(Regex("(?i)\\b(otp|token|session|netmirror)\\b"), "verification").take(140)
    }
}

@Composable
fun rememberAnimationsEnabled(): Boolean = !LocalReduceMotion.current

@Composable
fun rememberTalkBackEnabled(): Boolean {
    val context = LocalContext.current
    val am = remember(context) {
        context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager
    }
    var enabled by remember(am) { mutableStateOf(am?.isTouchExplorationEnabled == true) }
    DisposableEffect(am) {
        if (am == null) return@DisposableEffect onDispose {}
        val listener = AccessibilityManager.TouchExplorationStateChangeListener { isEnabled ->
            enabled = isEnabled
        }
        am.addTouchExplorationStateChangeListener(listener)
        enabled = am.isTouchExplorationEnabled
        onDispose { am.removeTouchExplorationStateChangeListener(listener) }
    }
    return enabled
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OtpBottomSheet(
    imageUrl: String?,
    isLoadingImage: Boolean,
    isSubmitting: Boolean,
    errorMessage: String?,
    onRefreshImage: () -> Unit,
    onSubmit: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var code by remember { mutableStateOf("") }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = MirrorDimens.SheetRadius, topEnd = MirrorDimens.SheetRadius),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                text = "Verify playback",
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                text = "Type the 6 digits in the picture. This keeps streaming unlocked.",
                style = MaterialTheme.typography.bodyMedium,
            )

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(140.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MirrorColors.Surface2)
                    .border(1.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                when {
                    isLoadingImage -> CircularProgressIndicator(
                        color = MirrorColors.TextPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(24.dp),
                    )
                    !imageUrl.isNullOrBlank() -> AsyncImage(
                        model = imageUrl,
                        contentDescription = "Verification code image",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxSize(),
                    )
                    else -> TextButton(onClick = onRefreshImage) {
                        Text("Tap to reload picture", color = MirrorColors.Accent)
                    }
                }
            }

            OutlinedTextField(
                value = code,
                onValueChange = { if (it.length <= 12) code = it.filter { ch -> ch.isLetterOrDigit() } },
                label = { Text("6-digit code") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Number,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = {
                        if (code.isNotBlank() && !isSubmitting) onSubmit(code)
                    },
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = MirrorColors.Accent,
                    unfocusedBorderColor = MirrorColors.Hairline,
                    focusedTextColor = MirrorColors.TextPrimary,
                    unfocusedTextColor = MirrorColors.TextPrimary,
                    cursorColor = MirrorColors.Accent,
                ),
                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = "Verification code input" },
            )

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = friendlyErrorMessage(errorMessage, "That code didn't work. Try again."),
                    style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.Danger),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                OutlinedButton(
                    onClick = onRefreshImage,
                    enabled = !isSubmitting,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    modifier = Modifier.height(48.dp),
                ) {
                    Text("Reload", color = MirrorColors.TextPrimary)
                }
                Button(
                    onClick = { onSubmit(code) },
                    enabled = code.isNotBlank() && !isSubmitting,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.ActionPrimaryBg,
                        contentColor = MirrorColors.ActionPrimaryFg,
                        disabledContainerColor = MirrorColors.Surface3,
                        disabledContentColor = MirrorColors.TextTertiary,
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                ) {
                    if (isSubmitting) {
                        CircularProgressIndicator(
                            color = MirrorColors.ActionPrimaryFg,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(18.dp),
                        )
                    } else {
                        Text(
                            text = "Verify & play",
                            style = MaterialTheme.typography.labelLarge.copy(
                                color = if (code.isNotBlank()) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun UpdateBanner(
    state: UpdateState,
    onDownload: (UpdateInfo) -> Unit,
    onInstall: (File) -> Unit,
    onOpenRelease: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val info = when (state) {
        is UpdateState.Available -> state.info
        is UpdateState.Downloading -> state.info
        is UpdateState.Downloaded -> state.info
        else -> return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp)
            .clip(RoundedCornerShape(18.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(18.dp))
            .padding(start = 14.dp, end = 4.dp, top = 5.dp, bottom = 5.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(Modifier.weight(1f).padding(end = 8.dp)) {
                Text(
                    text = when (state) {
                        is UpdateState.Downloading -> "Downloading Mirror ${info.latestVersion}…"
                        is UpdateState.Downloaded -> "Mirror ${info.latestVersion} is ready."
                        else -> "Mirror ${info.latestVersion} is ready."
                    },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        color = MirrorColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                val sub = when (state) {
                    is UpdateState.Downloading -> {
                        if (state.totalBytes > 0L) {
                            "${formatUpdateBytes(state.downloadedBytes)} / ${formatUpdateBytes(state.totalBytes)} (${(state.progress * 100).toInt()}%)"
                        } else {
                            formatUpdateBytes(state.downloadedBytes)
                        }
                    }
                    is UpdateState.Downloaded -> "Tap Install to update"
                    else -> null
                }
                if (!sub.isNullOrBlank()) {
                    Text(
                        text = sub,
                        style = MaterialTheme.typography.bodySmall.merge(TabularNumberStyle).copy(color = MirrorColors.TextSecondary),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when (state) {
                    is UpdateState.Available -> {
                        if (info.apkUrl != null) {
                            Button(
                                onClick = { onDownload(info) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MirrorColors.ActionPrimaryBg,
                                    contentColor = MirrorColors.ActionPrimaryFg,
                                ),
                            ) {
                                Text("Update", color = MirrorColors.ActionPrimaryFg)
                            }
                        } else {
                            OutlinedButton(
                                onClick = { onOpenRelease(info.releaseUrl) },
                                shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            ) {
                                Text("Release", color = MirrorColors.TextPrimary)
                            }
                        }
                    }
                    is UpdateState.Downloaded -> {
                        Button(
                            onClick = { onInstall(state.apkFile) },
                            shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MirrorColors.ActionPrimaryBg,
                                contentColor = MirrorColors.ActionPrimaryFg,
                            ),
                        ) {
                            Text("Install", color = MirrorColors.ActionPrimaryFg)
                        }
                    }
                    is UpdateState.Downloading -> {
                        Text(
                            text = "${(state.progress * 100).toInt()}%",
                            style = TabularNumberStyle.copy(color = MirrorColors.Accent),
                        )
                    }
                    else -> {}
                }
                if (state !is UpdateState.Downloading) {
                    IconButton(onClick = onDismiss, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Dismiss update banner",
                            tint = MirrorColors.TextSecondary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        }
        if (state is UpdateState.Downloading) {
            ScaleProgressBar(
                progress = state.progress,
                color = MirrorColors.Accent,
                trackColor = MirrorColors.Surface3,
                modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape),
            )
        }
    }
}

private fun formatUpdateBytes(bytes: Long): String {
    if (bytes < 1024L) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format("%.1f KB", kb)
    val mb = kb / 1024.0
    return String.format("%.1f MB", mb)
}

@Composable
internal fun AnimeArtwork(wide: String, poster: String, title: String, modifier: Modifier) {
    var failed by remember(wide, poster) { mutableStateOf(false) }
    val image = if (failed || wide.isBlank()) poster else wide
    val portrait = image.isNotBlank() && ((image == poster && !image.contains("/banner/")) || image.contains("/cover/") || image.contains("/posters/"))
    Box(modifier, contentAlignment = Alignment.Center) {
        if (portrait) {
            AsyncImage(
                model = image,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alpha = 0.22f,
                modifier = Modifier.fillMaxSize(),
            )
        }
        MirrorImage(
            model = image,
            contentDescription = title,
            contentScale = if (portrait) ContentScale.Fit else ContentScale.Crop,
            onError = { if (poster.isNotBlank() && image != poster) failed = true },
            modifier = Modifier.fillMaxSize(),
        )
    }
}
