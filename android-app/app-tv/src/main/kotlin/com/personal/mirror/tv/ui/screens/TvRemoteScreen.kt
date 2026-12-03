package com.personal.mirror.tv.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CastConnected
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.tv.remote.TvCastController
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFocusableSurface
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens

@Composable
fun TvRemoteScreen(
    castController: TvCastController,
) {
    val isRunning by castController.isRunning.collectAsState()
    val receiverEnabled by castController.receiverEnabled.collectAsState()
    val boundPort by castController.boundPort.collectAsState()
    val pin by castController.currentPin.collectAsState()
    val deviceName by castController.deviceName.collectAsState()
    val lanAddresses by castController.lanAddresses.collectAsState()
    val pairedClients by castController.pairedClients.collectAsState()

    LaunchedEffect(Unit) {
        castController.refreshLanAddresses()
    }

    val primaryAddress = lanAddresses.firstOrNull()?.let { ip ->
        if (boundPort > 0) "$ip:$boundPort" else ip
    } ?: "Connect TV to Wi-Fi / Ethernet"

    Row(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(
                horizontal = TvDimens.OverscanHorizontal,
                vertical = TvDimens.OverscanVertical,
            ),
        horizontalArrangement = Arrangement.spacedBy(28.dp),
    ) {
        // Left: Pairing PIN & Quick Instructions
        Column(
            modifier = Modifier
                .weight(1.1f)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(28.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(TvColors.AccentMuted),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.CastConnected,
                        contentDescription = null,
                        tint = TvColors.Accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column {
                    Text(text = "Control from Mirror Mobile", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        text = if (isRunning) "Listening on same Wi-Fi · $deviceName" else "Receiver paused",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (isRunning) TvColors.Success else TvColors.TextTertiary,
                    )
                }
            }

            // Large 4-digit PIN card
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(TvColors.Surface2)
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(vertical = 22.dp, horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "PAIRING PIN",
                    style = MaterialTheme.typography.labelSmall,
                    color = TvColors.TextSecondary,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    val displayPin = if (isRunning && pin.length == 4) pin else "----"
                    displayPin.forEach { digit ->
                        Box(
                            modifier = Modifier
                                .size(width = 62.dp, height = 74.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .background(TvColors.Canvas)
                                .border(1.5.dp, TvColors.Accent, RoundedCornerShape(10.dp)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = digit.toString(),
                                fontSize = 36.sp,
                                fontWeight = FontWeight.Bold,
                                color = TvColors.TextPrimary,
                            )
                        }
                    }
                }
                Text(
                    text = "Manual Address: $primaryAddress",
                    style = MaterialTheme.typography.labelMedium,
                    color = TvColors.TextSecondary,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("How to connect:", style = MaterialTheme.typography.labelLarge)
                Text(
                    "1. Keep your phone and TV on the same Wi-Fi network.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "2. Open Mirror Mobile and tap the TV icon in the top bar.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    "3. Select \"$deviceName\", enter the PIN once, then tap \"Play on TV\" on any movie or episode — login tokens sync automatically.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Spacer(Modifier.weight(1f))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvActionButton(
                    label = if (receiverEnabled) "Turn Off Receiver" else "Turn On Receiver",
                    icon = Icons.Rounded.PowerSettingsNew,
                    primary = !receiverEnabled,
                    onClick = { castController.setReceiverEnabled(!receiverEnabled) },
                )
                TvActionButton(
                    label = "New PIN",
                    icon = Icons.Rounded.Refresh,
                    enabled = isRunning,
                    onClick = { castController.regeneratePin() },
                )
            }
        }

        // Right: Paired Phones List
        Column(
            modifier = Modifier
                .weight(0.9f)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Paired Phones (${pairedClients.size})",
                    style = MaterialTheme.typography.titleLarge,
                )
                if (pairedClients.isNotEmpty()) {
                    TvActionButton(
                        label = "Revoke All",
                        onClick = { castController.revokeAllClients() },
                    )
                }
            }

            if (pairedClients.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "No phones paired yet.\nPair once with the 4-digit PIN and your phone will reconnect automatically.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TvColors.TextTertiary,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(pairedClients, key = { it.token }) { client ->
                        TvFocusableSurface(
                            onClick = { castController.revokeClient(client.token) },
                            modifier = Modifier.fillMaxWidth(),
                            backgroundColor = TvColors.Surface2,
                            scaleOnFocus = 1.01f,
                        ) { focused ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.PhoneAndroid,
                                        contentDescription = null,
                                        tint = TvColors.Accent,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Column {
                                        Text(
                                            text = client.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = TvColors.TextPrimary,
                                        )
                                        Text(
                                            text = if (focused) "Press OK to remove this phone" else "Authorized on LAN",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (focused) TvColors.Danger else TvColors.TextSecondary,
                                        )
                                    }
                                }
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "Remove",
                                    tint = if (focused) TvColors.Danger else TvColors.TextTertiary,
                                    modifier = Modifier.size(20.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
