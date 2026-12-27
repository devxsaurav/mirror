package com.personal.mirror.ui.profiles

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.Profile
import com.personal.mirror.ui.components.rememberAnimationsEnabled
import com.personal.mirror.ui.theme.MirrorColors
import kotlinx.coroutines.delay

/** Full-screen "Who's watching?". The last viewer gets focus but is never chosen for them. */
@Composable
internal fun ProfilePickerScreen(
    profiles: List<Profile>,
    lastSelectedId: String?,
    onPick: (Profile) -> Unit,
    onAdd: () -> Unit,
    onManage: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(MirrorColors.Canvas).safeDrawingPadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(32.dp))
        Text(
            "Who's watching?",
            style = MaterialTheme.typography.headlineMedium,
            color = MirrorColors.TextPrimary,
            textAlign = TextAlign.Center,
            modifier = Modifier.semantics { heading() },
        )
        Spacer(Modifier.height(32.dp))
        BoxWithConstraints(Modifier.widthIn(max = 420.dp).fillMaxWidth()) {
            val columns = if (maxWidth < 280.dp) 1 else 2
            val tile = (maxWidth - 20.dp * (columns - 1)) / columns
            val cells: List<Profile?> = profiles + listOf(null) // null is "Add profile"
            Column(verticalArrangement = Arrangement.spacedBy(20.dp)) {
                cells.chunked(columns).forEachIndexed { rowIndex, row ->
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally),
                    ) {
                        row.forEachIndexed { column, profile ->
                            val order = rowIndex * columns + column
                            if (profile == null) {
                                PickerTile("Add profile", "Add profile", order, false, onAdd, Modifier.width(tile)) {
                                    Box(
                                        Modifier.size(104.dp).clip(RoundedCornerShape(25.dp))
                                            .border(BorderStroke(1.dp, MirrorColors.Surface3), RoundedCornerShape(25.dp)),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Icon(Icons.Rounded.Add, null, Modifier.size(36.dp), tint = MirrorColors.TextSecondary)
                                    }
                                }
                            } else {
                                PickerTile(
                                    label = profile.name,
                                    description = if (profile.isLocked) "${profile.name}, locked" else profile.name,
                                    order = order,
                                    requestFocus = profile.id == lastSelectedId,
                                    onClick = { onPick(profile) },
                                    modifier = Modifier.width(tile),
                                ) {
                                    Box {
                                        ProfileAvatar(profile.avatarId, profile.name, 104.dp)
                                        if (profile.isLocked) {
                                            Box(
                                                Modifier.align(Alignment.BottomEnd).offset(6.dp, 6.dp).size(30.dp)
                                                    .background(MirrorColors.Surface2, CircleShape)
                                                    .border(2.dp, MirrorColors.Canvas, CircleShape),
                                                contentAlignment = Alignment.Center,
                                            ) {
                                                Icon(Icons.Rounded.Lock, null, Modifier.size(15.dp), tint = MirrorColors.Accent)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
        androidx.compose.material3.OutlinedButton(onClick = onManage) { Text("Manage profiles", color = MirrorColors.TextPrimary) }
    }
}

@Composable
private fun PickerTile(
    label: String,
    description: String,
    order: Int,
    requestFocus: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    avatar: @Composable () -> Unit,
) {
    val animate = rememberAnimationsEnabled()
    val enter = remember { Animatable(if (animate) 0f else 1f) }
    LaunchedEffect(Unit) {
        if (enter.value < 1f) {
            delay(45L * order.coerceAtMost(8))
            enter.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 380f))
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val scale = remember { Animatable(1f) }
    LaunchedEffect(pressed) { scale.animateTo(if (pressed && animate) 0.95f else 1f, tween(110)) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(requestFocus) { if (requestFocus) runCatching { focusRequester.requestFocus() } }
    Column(
        modifier = modifier
            .graphicsLayer {
                alpha = enter.value.coerceIn(0f, 1f)
                translationY = (1f - enter.value) * 28.dp.toPx()
                scaleX = scale.value
                scaleY = scale.value
            }
            .clip(RoundedCornerShape(20.dp))
            .focusRequester(focusRequester)
            .onFocusChanged { focused = it.isFocused }
            .background(if (focused) MirrorColors.Surface2 else Color.Transparent)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description }
            .padding(vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        avatar()
        Spacer(Modifier.height(12.dp))
        Text(
            label,
            style = MaterialTheme.typography.titleMedium,
            color = MirrorColors.TextPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}
