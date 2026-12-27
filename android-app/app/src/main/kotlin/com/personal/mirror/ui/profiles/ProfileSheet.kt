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
import androidx.compose.runtime.Composable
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
    ModalBottomSheet(onDismissRequest = onDismiss, containerColor = MirrorColors.Surface1) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Text(
                "Switch profile",
                style = MaterialTheme.typography.titleLarge,
                color = MirrorColors.TextPrimary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp).semantics { heading() },
            )
            profiles.forEach { profile ->
                val active = profile.id == activeId
                ProfileRow(profile, onClick = { if (active) onDismiss() else onSwitch(profile) }) {
                    if (active) Icon(Icons.Rounded.Check, "Current profile", tint = MirrorColors.Accent)
                }
            }
            HorizontalDivider(color = MirrorColors.Hairline, modifier = Modifier.padding(vertical = 8.dp))
            val untouched = profiles.singleOrNull()?.name == "Main"
            SheetAction(if (untouched) "Make it yours" else "Edit profile", onEditActive)
            SheetAction("Add profile", onAdd)
            SheetAction("Manage profiles", onManage)
        }
    }
}

@Composable
private fun SheetAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = MirrorColors.TextPrimary,
        modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 16.dp),
    )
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
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth().padding(20.dp).heightIn(min = 48.dp)) {
            Text("Add profile")
        }
    }
}
