package com.personal.mirror.ui.profiles

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.personal.mirror.data.local.Profile
import com.personal.mirror.data.local.ProfileResult
import com.personal.mirror.ui.theme.MirrorColors

/** The active viewer and the way to change it, for screens inside the unlocked app. */
internal data class ProfileUi(
    val active: Profile,
    val profileCount: Int,
    val openSwitcher: () -> Unit,
)

internal val LocalProfileUi = staticCompositionLocalOf<ProfileUi?> { null }

/** Home header and Settings entry point. Renders nothing outside a profile session (previews, tests). */
@Composable
internal fun ProfileChip(modifier: Modifier = Modifier, size: Dp = 34.dp) {
    val ui = LocalProfileUi.current ?: return
    Box(
        modifier = modifier.size(48.dp).clip(RoundedCornerShape(14.dp))
            .clickable(role = Role.Button, onClick = ui.openSwitcher)
            .semantics { contentDescription = "Switch profile, ${ui.active.name}" },
        contentAlignment = Alignment.Center,
    ) {
        ProfileAvatar(
            ui.active.avatarId, ui.active.name, size,
            Modifier.border(1.dp, MirrorColors.Hairline, RoundedCornerShape(size * 0.24f)),
        )
    }
}

internal fun profileError(result: ProfileResult<*>): String = when (result) {
    ProfileResult.WrongPin -> "That PIN didn't match."
    ProfileResult.InvalidName -> "Enter a name."
    ProfileResult.DuplicateName -> "Another profile already uses that name."
    ProfileResult.InvalidPin -> "Use four digits."
    ProfileResult.InvalidAvatar -> "Choose another avatar."
    ProfileResult.LastProfile -> "You can't delete the only profile."
    ProfileResult.NotFound -> "That profile no longer exists."
    ProfileResult.Superseded -> "Profiles changed. Try again."
    is ProfileResult.Throttled -> "Too many tries. Wait ${(result.retryAfterMs + 999) / 1000}s."
    is ProfileResult.Success -> ""
}
