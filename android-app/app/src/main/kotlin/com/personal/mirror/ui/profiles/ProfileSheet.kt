package com.personal.mirror.ui.profiles

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.rounded.*
import androidx.compose.ui.graphics.graphicsLayer
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.Profile
import com.personal.mirror.ui.theme.MirrorColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ProfileSwitchSheet(
    profiles: List<Profile>,
    activeId: String,
    onSwitch: (Profile) -> Unit,
    onEditActive: () -> Unit,
    onAdd: () -> Unit,
    onManage: () -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = com.personal.mirror.ui.components.rememberAnimationsEnabled()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    fun closeThen(action: () -> Unit) {
        if (leaving) return
        leaving = true
        scope.launch {
            if (motion) sheet.hide()
            action()
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet, containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 18.dp)) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Switch profile", Modifier.weight(1f).semantics { heading() },
                    style = MaterialTheme.typography.titleLarge, color = MirrorColors.TextPrimary)
                IconButton(onClick = { closeThen(onDismiss) }) {
                    Icon(Icons.Rounded.Close, "Close", tint = MirrorColors.TextSecondary)
                }
            }
            val rail = rememberLazyListState(profiles.indexOfFirst { it.id == activeId }.coerceAtLeast(0))
            LazyRow(state = rail, modifier = Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                itemsIndexed(profiles, key = { _, p -> p.id }) { index, profile ->
                    val selected = profile.id == activeId
                    val entrance = remember { Animatable(if (motion) 0f else 1f) }
                    LaunchedEffect(Unit) {
                        if (motion) {
                            delay(45L * index.coerceAtMost(5))
                            entrance.animateTo(1f, spring(.8f, 380f))
                        }
                    }
                    Column(Modifier.width(104.dp).graphicsLayer {
                        alpha = entrance.value
                        translationY = (1 - entrance.value) * 24.dp.toPx()
                    }.clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) {
                        haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                        closeThen { if (selected) onDismiss() else onSwitch(profile) }
                    }, horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(98.dp), contentAlignment = Alignment.Center) {
                            if (selected) Box(Modifier.size(92.dp).border(2.dp, MirrorColors.Accent, RoundedCornerShape(25.dp)))
                            ProfileAvatar(profile.avatarId, profile.name, if (selected) 80.dp else 72.dp)
                            if (selected || profile.isLocked) Box(
                                Modifier.align(Alignment.BottomEnd).size(28.dp)
                                    .background(if (selected) MirrorColors.Accent else MirrorColors.Surface3, CircleShape)
                                    .border(2.dp, MirrorColors.Surface1, CircleShape),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(if (profile.isLocked) Icons.Rounded.Lock else Icons.Rounded.Check,
                                    if (profile.isLocked) "Locked" else "Current profile", Modifier.size(15.dp),
                                    tint = if (selected) MirrorColors.Canvas else MirrorColors.TextPrimary)
                            }
                        }
                        Text(profile.name, Modifier.padding(vertical = 8.dp), maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            color = if (selected) MirrorColors.Accent else MirrorColors.TextPrimary)
                    }
                }
                item {
                    Column(Modifier.width(104.dp).clip(RoundedCornerShape(18.dp)).clickable(role = Role.Button) { closeThen(onAdd) },
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.size(98.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.Rounded.Add, null, Modifier.size(72.dp).background(MirrorColors.Surface3, RoundedCornerShape(18.dp)).padding(20.dp),
                                tint = MirrorColors.TextPrimary)
                        }
                        Text("Add profile", Modifier.padding(vertical = 8.dp), color = MirrorColors.TextSecondary)
                    }
                }
            }
            Column(Modifier.padding(horizontal = 20.dp).clip(RoundedCornerShape(18.dp)).background(MirrorColors.Surface2)) {
                SheetAction(if (profiles.singleOrNull()?.name == "Main") "Make it yours" else "Edit profile", Icons.Rounded.Edit) { closeThen(onEditActive) }
                HorizontalDivider(color = MirrorColors.Hairline, modifier = Modifier.padding(start = 58.dp))
                SheetAction("Manage profiles", Icons.Rounded.Group) { closeThen(onManage) }
            }
        }
    }
}

@Composable
private fun SheetAction(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Icon(icon, null, Modifier.size(22.dp), tint = MirrorColors.TextSecondary)
        Text(label, Modifier.weight(1f), color = MirrorColors.TextPrimary)
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp), tint = MirrorColors.TextTertiary)
    }
}

@Composable
private fun ProfileRow(profile: Profile, onClick: () -> Unit, trailing: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        ProfileAvatar(profile.avatarId, profile.name, 48.dp)
        Text(profile.name, Modifier.weight(1f), color = MirrorColors.TextPrimary, style = MaterialTheme.typography.titleMedium)
        if (profile.isLocked) Icon(Icons.Rounded.Lock, "Locked", Modifier.size(18.dp), tint = MirrorColors.TextSecondary)
        trailing()
    }
}

/** Editing lives apart from choosing, so a tap on the picker never changes a profile. */
@Composable
internal fun ManageProfilesScreen(
    profiles: List<Profile>,
    onEdit: (Profile) -> Unit,
    onAdd: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    Column(Modifier.fillMaxSize().background(MirrorColors.Canvas).safeDrawingPadding()) {
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, "Back", tint = MirrorColors.TextPrimary)
            }
            Text(
                "Manage profiles",
                style = MaterialTheme.typography.titleLarge,
                color = MirrorColors.TextPrimary,
                modifier = Modifier.padding(start = 8.dp).semantics { heading() },
            )
        }
        LazyColumn(Modifier.weight(1f)) {
            items(profiles, key = { it.id }) { profile ->
                ProfileRow(profile, onClick = { onEdit(profile) }) {
                    Icon(Icons.Rounded.Edit, "Edit", tint = MirrorColors.TextSecondary)
                }
            }
        }
        Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) {
            ProfileAction("Add profile", onClick = onAdd)
        }
    }
}
