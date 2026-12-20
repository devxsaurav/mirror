package com.personal.mirror.tv.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Scale
import com.personal.mirror.data.discovery.CastMember
import com.personal.mirror.tv.TvMirrorApp
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens

private val TvCastCardWidth = 120.dp
private val TvCastPortraitHeight = 148.dp
private val TvCastPortraitShape = RoundedCornerShape(12.dp)

// Keep existing decode dimensions so image fetching behavior stays unchanged.
private const val TvCastDecodeWidthPx = 336
private const val TvCastDecodeHeightPx = 424

internal fun tvSanitizeCastMembers(members: List<CastMember>): List<CastMember> =
    members.mapNotNull { member ->
        val cleanName = member.name.trim()
        if (cleanName.isEmpty()) {
            null
        } else {
            member.copy(
                name = cleanName,
                photo = member.photo?.trim()?.takeIf { it.isNotEmpty() },
                character = member.character?.trim()?.takeIf { it.isNotEmpty() },
            )
        }
    }

internal fun tvCastInitials(name: String): String {
    val parts = name
        .trim()
        .split(Regex("\\s+"))
        .mapNotNull { token ->
            token.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()
        }
    return when {
        parts.isEmpty() -> "?"
        parts.size == 1 -> parts[0].toString()
        else -> "${parts[0]}${parts[1]}"
    }
}

/**
 * 10-foot D-pad accessible, collapsible horizontal Cast row for TV movie and series detail screens.
 * Hides itself when [members] has no non-blank entries.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TvTitleCastRow(
    members: List<CastMember>,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = remember(members) { tvSanitizeCastMembers(members) }
    if (visible.isEmpty()) return

    val lowRam = remember { TvMirrorApp.instance.isLowRamTv }
    val chevronRotation by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        animationSpec = if (lowRam) snap() else tween(200),
        label = "tvCastChevronRotation",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = TvDimens.OverscanHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Cast",
                style = MaterialTheme.typography.titleLarge,
                color = TvColors.TextPrimary,
                modifier = Modifier.semantics { heading() },
            )
            TvFocusableSurface(
                onClick = onToggle,
                modifier = Modifier.size(36.dp),
                shape = RoundedCornerShape(8.dp),
                backgroundColor = TvColors.Surface2,
                focusedBackgroundColor = TvColors.ActionPrimaryBg,
                borderColor = TvColors.Hairline,
                focusedBorderColor = TvColors.FocusRing,
                scaleOnFocus = 1.08f,
                role = Role.Button,
                contentDescription = if (open) "Collapse cast" else "Expand cast",
                stateDescription = if (open) "Expanded" else "Collapsed",
            ) { focused ->
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = if (focused) TvColors.ActionPrimaryFg else TvColors.TextPrimary,
                        modifier = Modifier
                            .size(20.dp)
                            .rotate(chevronRotation),
                    )
                }
            }
        }

        AnimatedVisibility(
            visible = open,
            enter = if (lowRam) EnterTransition.None else fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = if (lowRam) ExitTransition.None else fadeOut(tween(120)) + shrinkVertically(tween(160)),
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = TvDimens.OverscanHorizontal, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                modifier = Modifier
                    .padding(top = 8.dp)
                    .focusRestorer()
                    .focusGroup(),
            ) {
                itemsIndexed(
                    items = visible,
                    key = { idx, member -> "cast_${idx}_${member.name}_${member.character.orEmpty()}" },
                ) { _, member ->
                    TvCastMemberCard(
                        member = member,
                        lowRam = lowRam,
                    )
                }
            }
        }
    }
}

@Composable
private fun TvCastMemberCard(
    member: CastMember,
    lowRam: Boolean,
) {
    val context = LocalContext.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val photoUrl = member.photo.orEmpty()
    val initials = remember(member.name) { tvCastInitials(member.name) }
    var imageFailed by remember(photoUrl) { mutableStateOf(false) }
    var imageLoaded by remember(photoUrl) { mutableStateOf(false) }
    val showInitials = photoUrl.isEmpty() || imageFailed || !imageLoaded

    val borderModifier = if (focused) {
        Modifier
            .border(TvDimens.FocusBorderWidth, TvColors.FocusRing, TvCastPortraitShape)
            .padding(TvDimens.FocusBorderWidth)
            .border(2.dp, TvColors.Canvas, TvCastPortraitShape)
    } else {
        Modifier.border(1.dp, TvColors.HairlineSubtle, TvCastPortraitShape)
    }

    Column(
        modifier = Modifier
            .width(TvCastCardWidth)
            .focusable(interactionSource = interactionSource)
            .semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(TvCastPortraitHeight)
                .graphicsLayer {
                    if (focused && !lowRam) {
                        scaleX = 1.045f
                        scaleY = 1.045f
                    }
                }
                .clip(TvCastPortraitShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(TvColors.Surface3, TvColors.Surface2),
                    ),
                )
                .then(borderModifier),
            contentAlignment = Alignment.Center,
        ) {
            if (showInitials) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 30.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                        color = if (focused) TvColors.TextPrimary else TvColors.TextPrimary.copy(alpha = 0.85f),
                    ),
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (photoUrl.isNotEmpty() && !imageFailed) {
                AsyncImage(
                    model = remember(photoUrl) {
                        ImageRequest.Builder(context)
                            .data(photoUrl)
                            .size(TvCastDecodeWidthPx, TvCastDecodeHeightPx)
                            .scale(Scale.FILL)
                            .build()
                    },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    onSuccess = { imageLoaded = true },
                    onError = { imageFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
            if (focused) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color(0x3D000000)),
                                startY = 90f,
                            ),
                        ),
                )
            }
        }

        Text(
            text = member.name,
            style = MaterialTheme.typography.labelLarge,
            color = TvColors.TextPrimary,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
