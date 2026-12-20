package com.personal.mirror.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import com.personal.mirror.data.discovery.CastMember
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens

private val CastCardWidth = 96.dp
private val CastPortraitHeight = 116.dp
private val CastPortraitShape = RoundedCornerShape(12.dp)

internal fun sanitizeCastMembers(members: List<CastMember>): List<CastMember> =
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

internal fun castInitials(name: String): String {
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
 * Collapsible, horizontally scrollable cast strip for movie and series detail pages.
 * Hides itself when [members] has no non-blank entries.
 */
@Composable
fun TitleCastRow(
    members: List<CastMember>,
    open: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val visible = remember(members) { sanitizeCastMembers(members) }
    if (visible.isEmpty()) return

    val chevronRotation by animateFloatAsState(
        targetValue = if (open) 180f else 0f,
        animationSpec = tween(220),
        label = "castChevronRotation",
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 48.dp)
                .semantics {
                    stateDescription = if (open) "Expanded" else "Collapsed"
                }
                .clickable(
                    role = Role.Button,
                    onClickLabel = if (open) "Collapse cast" else "Expand cast",
                    onClick = onToggle,
                )
                .padding(horizontal = MirrorDimens.ScreenHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "Cast",
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MirrorColors.TextPrimary,
                ),
                modifier = Modifier.semantics { heading() },
            )
            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = null,
                tint = MirrorColors.Accent,
                modifier = Modifier
                    .size(20.dp)
                    .rotate(chevronRotation),
            )
        }

        AnimatedVisibility(
            visible = open,
            enter = fadeIn(tween(180)) + expandVertically(tween(200)),
            exit = fadeOut(tween(120)) + shrinkVertically(tween(160)),
        ) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = MirrorDimens.ScreenHorizontal),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.padding(top = 10.dp),
            ) {
                itemsIndexed(
                    items = visible,
                    key = { idx, member -> "cast_${idx}_${member.name}_${member.character.orEmpty()}" },
                ) { _, member ->
                    CastMemberCard(member = member)
                }
            }
        }
    }
}

@Composable
private fun CastMemberCard(member: CastMember) {
    val photoUrl = member.photo.orEmpty()
    val initials = remember(member.name) { castInitials(member.name) }
    var imageFailed by remember(photoUrl) { mutableStateOf(false) }
    var imageLoaded by remember(photoUrl) { mutableStateOf(false) }
    val showInitials = photoUrl.isEmpty() || imageFailed || !imageLoaded

    Column(
        modifier = Modifier
            .width(CastCardWidth)
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(CastPortraitHeight)
                .clip(CastPortraitShape)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(MirrorColors.Surface3, MirrorColors.Surface2),
                    ),
                )
                .border(0.75.dp, MirrorColors.Hairline, CastPortraitShape),
            contentAlignment = Alignment.Center,
        ) {
            if (showInitials) {
                Text(
                    text = initials,
                    style = MaterialTheme.typography.titleLarge.copy(
                        fontSize = 26.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                        color = MirrorColors.TextPrimary.copy(alpha = 0.85f),
                    ),
                    maxLines = 1,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (photoUrl.isNotEmpty() && !imageFailed) {
                AsyncImage(
                    model = photoUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    alignment = Alignment.TopCenter,
                    onSuccess = { imageLoaded = true },
                    onError = { imageFailed = true },
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        Spacer(Modifier.height(6.dp))

        Text(
            text = member.name,
            style = MaterialTheme.typography.labelMedium.copy(
                fontWeight = FontWeight.Medium,
                color = MirrorColors.TextPrimary,
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
