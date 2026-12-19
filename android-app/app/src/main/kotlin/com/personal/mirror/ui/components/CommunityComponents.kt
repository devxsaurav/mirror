package com.personal.mirror.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.ui.theme.MirrorColors
import com.personal.mirror.ui.theme.MirrorDimens

private val DiscordBadgeBg = Color(0x245865F2)
private val DiscordBadgeBorder = Color(0x557B86FF)
private val DiscordIconTint = Color(0xFFA5AEFF)

/**
 * Clean vector mark representing the Discord community icon, sized on a 24dp grid.
 */
val DiscordMarkIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "DiscordMark",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
    ).apply {
        path(fill = SolidColor(Color.White)) {
            moveTo(20.317f, 4.37f)
            arcTo(19.791f, 19.791f, 0f, false, false, 15.432f, 2.855f)
            arcTo(0.074f, 0.074f, 0f, false, false, 15.353f, 2.892f)
            curveTo(15.142f, 3.267f, 14.908f, 3.757f, 14.744f, 4.142f)
            arcTo(18.27f, 18.27f, 0f, false, false, 9.257f, 4.142f)
            curveTo(9.093f, 3.748f, 8.851f, 3.267f, 8.638f, 2.892f)
            arcTo(0.077f, 0.077f, 0f, false, false, 8.559f, 2.855f)
            arcTo(19.736f, 19.736f, 0f, false, false, 3.674f, 4.37f)
            arcTo(0.07f, 0.07f, 0f, false, false, 3.642f, 4.398f)
            curveTo(0.533f, 9.046f, -0.32f, 13.58f, 0.099f, 18.057f)
            arcTo(0.082f, 0.082f, 0f, false, false, 0.13f, 18.113f)
            arcTo(19.9f, 19.9f, 0f, false, false, 6.123f, 21.142f)
            arcTo(0.078f, 0.078f, 0f, false, false, 6.207f, 21.114f)
            curveTo(6.669f, 20.483f, 7.081f, 19.818f, 7.434f, 19.12f)
            arcTo(0.076f, 0.076f, 0f, false, false, 7.392f, 19.014f)
            arcTo(13.107f, 13.107f, 0f, false, true, 5.52f, 18.122f)
            arcTo(0.077f, 0.077f, 0f, false, true, 5.512f, 17.994f)
            curveTo(5.638f, 17.9f, 5.764f, 17.802f, 5.884f, 17.703f)
            arcTo(0.074f, 0.074f, 0f, false, true, 5.962f, 17.693f)
            curveTo(9.89f, 19.486f, 14.142f, 19.486f, 18.023f, 17.693f)
            arcTo(0.074f, 0.074f, 0f, false, true, 18.102f, 17.702f)
            curveTo(18.222f, 17.801f, 18.348f, 17.9f, 18.475f, 17.995f)
            arcTo(0.077f, 0.077f, 0f, false, true, 18.468f, 18.123f)
            arcTo(12.299f, 12.299f, 0f, false, true, 16.595f, 19.014f)
            arcTo(0.077f, 0.077f, 0f, false, false, 16.554f, 19.121f)
            curveTo(16.914f, 19.818f, 17.326f, 20.483f, 17.779f, 21.114f)
            arcTo(0.076f, 0.076f, 0f, false, false, 17.863f, 21.142f)
            arcTo(19.839f, 19.839f, 0f, false, false, 23.865f, 18.113f)
            arcTo(0.077f, 0.077f, 0f, false, false, 23.896f, 18.058f)
            curveTo(24.396f, 12.881f, 23.058f, 8.384f, 20.349f, 4.398f)
            arcTo(0.061f, 0.061f, 0f, false, false, 20.317f, 4.37f)
            close()
            moveTo(8.02f, 15.331f)
            curveTo(6.838f, 15.331f, 5.863f, 14.246f, 5.863f, 12.912f)
            curveTo(5.863f, 11.578f, 6.819f, 10.493f, 8.02f, 10.493f)
            curveTo(9.231f, 10.493f, 10.196f, 11.588f, 10.177f, 12.912f)
            curveTo(10.177f, 14.246f, 9.221f, 15.331f, 8.02f, 15.331f)
            close()
            moveTo(15.995f, 15.331f)
            curveTo(14.813f, 15.331f, 13.838f, 14.246f, 13.838f, 12.912f)
            curveTo(13.838f, 11.578f, 14.794f, 10.493f, 15.995f, 10.493f)
            curveTo(17.206f, 10.493f, 18.171f, 11.588f, 18.152f, 12.912f)
            curveTo(18.152f, 14.246f, 17.206f, 15.331f, 15.995f, 15.331f)
            close()
        }
    }.build()
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DiscordInviteBottomSheet(
    inviteUrl: String?,
    onJoinDiscord: (String) -> Boolean,
    onCopyInviteLink: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var openFailed by remember(inviteUrl) { mutableStateOf(false) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MirrorColors.Surface1,
        shape = RoundedCornerShape(
            topStart = MirrorDimens.SheetRadius,
            topEnd = MirrorDimens.SheetRadius,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(DiscordBadgeBg)
                            .border(0.75.dp, DiscordBadgeBorder, RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = DiscordMarkIcon,
                            contentDescription = null,
                            tint = DiscordIconTint,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "COMMUNITY",
                            style = MaterialTheme.typography.labelSmall.copy(
                                color = MirrorColors.Accent,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.8.sp,
                            ),
                        )
                        Text(
                            text = "Join the Mirror Discord",
                            style = MaterialTheme.typography.titleLarge,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }

                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Close,
                        contentDescription = "Dismiss Discord invitation",
                        tint = MirrorColors.TextSecondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }

            Text(
                text = "Join us for releases, recommendations, movie chat, and bug reports. If the app or GitHub repository goes down, you can still find backup downloads and updates here.",
                style = MaterialTheme.typography.bodyMedium.copy(color = MirrorColors.TextSecondary),
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CommunityHighlightTile(
                        icon = Icons.Rounded.SystemUpdate,
                        title = "App Updates",
                        subtitle = "Releases & changelogs",
                        modifier = Modifier.weight(1f),
                    )
                    CommunityHighlightTile(
                        icon = Icons.Rounded.AutoAwesome,
                        title = "Recommendations",
                        subtitle = "Hidden gems & picks",
                        modifier = Modifier.weight(1f),
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    CommunityHighlightTile(
                        icon = Icons.Rounded.Forum,
                        title = "Movie Talks",
                        subtitle = "Films & series chat",
                        modifier = Modifier.weight(1f),
                    )
                    CommunityHighlightTile(
                        icon = Icons.Rounded.BugReport,
                        title = "Bug Reports",
                        subtitle = "Share issues directly",
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            if (inviteUrl == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MirrorColors.Surface2)
                        .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "The Discord invite link is currently unavailable in this build. Check back after the next update.",
                        style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextSecondary),
                    )
                }
            } else if (openFailed) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(10.dp))
                        .background(MirrorColors.DangerMuted)
                        .border(0.75.dp, MirrorColors.Danger.copy(alpha = 0.4f), RoundedCornerShape(10.dp))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Couldn't open Discord or a browser on this device. Copy the invite link to open it manually.",
                        style = MaterialTheme.typography.bodySmall.copy(color = MirrorColors.TextPrimary),
                    )
                    OutlinedButton(
                        onClick = { onCopyInviteLink(inviteUrl) },
                        shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                        border = BorderStroke(0.75.dp, MirrorColors.Hairline),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = MirrorColors.Surface2,
                            contentColor = MirrorColors.TextPrimary,
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Copy Invite Link",
                            style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextPrimary),
                        )
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(
                    onClick = {
                        val target = inviteUrl ?: return@Button
                        val opened = onJoinDiscord(target)
                        if (opened) {
                            openFailed = false
                            onDismiss()
                        } else {
                            openFailed = true
                        }
                    },
                    enabled = inviteUrl != null,
                    shape = RoundedCornerShape(MirrorDimens.ControlRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MirrorColors.ActionPrimaryBg,
                        contentColor = MirrorColors.ActionPrimaryFg,
                        disabledContainerColor = MirrorColors.Surface3,
                        disabledContentColor = MirrorColors.TextTertiary,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                ) {
                    Text(
                        text = if (inviteUrl != null) "Join Discord" else "Invite Link Unavailable",
                        style = MaterialTheme.typography.labelLarge.copy(
                            color = if (inviteUrl != null) MirrorColors.ActionPrimaryFg else MirrorColors.TextTertiary,
                        ),
                    )
                    if (inviteUrl != null) {
                        Spacer(Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp),
                ) {
                    Text(
                        text = "Not now",
                        style = MaterialTheme.typography.labelLarge.copy(color = MirrorColors.TextSecondary),
                    )
                }
            }
        }
    }
}

@Composable
private fun CommunityHighlightTile(
    icon: ImageVector,
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MirrorColors.Surface2)
            .border(0.75.dp, MirrorColors.Hairline, RoundedCornerShape(12.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MirrorColors.Accent,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge.copy(
                color = MirrorColors.TextPrimary,
                fontSize = 13.sp,
            ),
            maxLines = 1,
        )
        Text(
            text = subtitle,
            style = MaterialTheme.typography.labelSmall.copy(
                color = MirrorColors.TextSecondary,
            ),
            maxLines = 1,
        )
    }
}
