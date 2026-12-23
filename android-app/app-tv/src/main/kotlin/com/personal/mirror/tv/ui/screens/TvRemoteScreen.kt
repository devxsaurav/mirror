package com.personal.mirror.tv.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCode2
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.cast.CastPairingUri
import com.personal.mirror.tv.remote.TvCastController
import com.personal.mirror.tv.ui.components.TvActionButton
import com.personal.mirror.tv.ui.components.TvFilterChip
import com.personal.mirror.tv.ui.components.TvQrCodeBox
import com.personal.mirror.tv.TvMotion
import com.personal.mirror.tv.ui.components.rememberTvAnimationsEnabled
import com.personal.mirror.tv.ui.theme.TvColors
import com.personal.mirror.tv.ui.theme.TvDimens
import com.personal.mirror.tv.ui.theme.TvTabularStyle

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvRemoteScreen(
    castController: TvCastController,
    entryFocusRequester: FocusRequester,
) {
    val isRunning by castController.isRunning.collectAsState()
    val receiverEnabled by castController.receiverEnabled.collectAsState()
    val boundPort by castController.boundPort.collectAsState()
    val pin by castController.currentPin.collectAsState()
    val deviceName by castController.deviceName.collectAsState()
    val lanAddresses by castController.lanAddresses.collectAsState()
    val pairedClients by castController.pairedClients.collectAsState()

    var showNamePicker by remember { mutableStateOf(false) }
    val animationsEnabled = rememberTvAnimationsEnabled()
    val renameChipFocus = remember { FocusRequester() }
    val firstPresetFocus = remember { FocusRequester() }

    BackHandler(enabled = showNamePicker) {
        showNamePicker = false
        runCatching { renameChipFocus.requestFocus() }
    }

    LaunchedEffect(showNamePicker) {
        if (showNamePicker) {
            withFrameNanos { }
            runCatching { firstPresetFocus.requestFocus() }
        }
    }

    LaunchedEffect(Unit) {
        castController.refreshLanAddresses()
    }

    val primaryAddress = lanAddresses.firstOrNull()?.let { ip ->
        if (boundPort > 0) "$ip:$boundPort" else ip
    } ?: "Connect TV to Wi-Fi"

    val qrPayload = remember(isRunning, lanAddresses, boundPort, pin, deviceName) {
        if (isRunning && lanAddresses.isNotEmpty() && boundPort > 0 && pin.length == 4) {
            CastPairingUri.buildQrUrl(
                hosts = lanAddresses,
                port = boundPort,
                pin = pin,
                deviceId = castController.store.deviceId,
                deviceName = deviceName,
            )
        } else {
            ""
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(TvColors.Canvas)
            .padding(
                horizontal = TvDimens.OverscanHorizontal,
                vertical = TvDimens.OverscanVertical,
            ),
        verticalArrangement = Arrangement.spacedBy(20.dp),
    ) {
        // Clean Page Header with Live Status + Rename toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Text(
                    text = "Phone remote",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .background(TvColors.Surface1)
                        .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(8.dp))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .clip(CircleShape)
                            .background(if (isRunning) TvColors.Success else TvColors.TextTertiary),
                    )
                    Text(
                        text = if (isRunning) {
                            val pairedSuffix = if (pairedClients.isNotEmpty()) {
                                " · ${pairedClients.size} paired"
                            } else {
                                ""
                            }
                            "$deviceName · $primaryAddress$pairedSuffix"
                        } else {
                            "Receiver off"
                        },
                        style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                        color = TvColors.TextSecondary,
                    )
                }
            }

            TvFilterChip(
                label = if (showNamePicker) "Done" else "Rename TV",
                selected = showNamePicker,
                onClick = { showNamePicker = !showNamePicker },
                modifier = Modifier.focusRequester(renameChipFocus),
            )
        }

        AnimatedVisibility(
            visible = showNamePicker,
            enter = if (animationsEnabled) {
                fadeIn(tween(TvMotion.OVERLAY_ENTER_MS)) + expandVertically(tween(TvMotion.OVERLAY_ENTER_MS))
            } else {
                EnterTransition.None
            },
            exit = if (animationsEnabled) {
                fadeOut(tween(TvMotion.OVERLAY_EXIT_MS)) + shrinkVertically(tween(TvMotion.OVERLAY_EXIT_MS))
            } else {
                ExitTransition.None
            },
        ) {
            val presets = listOf("Living Room TV", "Bedroom TV", "Media Room TV", "Guest Room TV", "Mirror TV")
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!showNamePicker) Modifier.focusProperties { canFocus = false } else Modifier)
                    .clip(RoundedCornerShape(12.dp))
                    .background(TvColors.Surface1)
                    .border(1.dp, TvColors.Hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(
                    imageVector = Icons.Rounded.Edit,
                    contentDescription = null,
                    tint = TvColors.Accent,
                    modifier = Modifier.size(18.dp),
                )
                Text("Room name", style = MaterialTheme.typography.labelLarge)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    presets.forEachIndexed { idx, preset ->
                        TvFilterChip(
                            label = preset,
                            selected = deviceName.equals(preset, ignoreCase = true),
                            onClick = {
                                if (!showNamePicker) return@TvFilterChip
                                castController.renameDevice(preset)
                                showNamePicker = false
                                runCatching { renameChipFocus.requestFocus() }
                            },
                            modifier = if (idx == 0) Modifier.focusRequester(firstPresetFocus) else Modifier,
                        )
                    }
                }
            }
        }

        // Main 2-column stage
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // Left: 4-Digit Pairing PIN + Stacked 1-2-3 Instructions + Controls
            Column(
                modifier = Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TvColors.Surface1)
                    .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(16.dp))
                    .padding(24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Pairing PIN",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = TvColors.TextTertiary,
                            modifier = Modifier.semantics { heading() },
                        )
                        val displayPin = if (isRunning && pin.length == 4) pin else "----"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .semantics(mergeDescendants = true) {
                                    contentDescription = if (isRunning && pin.length == 4) {
                                        "Pairing PIN ${pin.toCharArray().joinToString(" ")}"
                                    } else {
                                        "Pairing PIN unavailable"
                                    }
                                },
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            displayPin.forEach { digit ->
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(62.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(TvColors.Canvas)
                                        .border(
                                            width = 1.dp,
                                            color = if (isRunning) TvColors.Accent.copy(alpha = 0.55f) else TvColors.Hairline,
                                            shape = RoundedCornerShape(12.dp),
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        text = digit.toString(),
                                        style = TvTabularStyle.copy(
                                            fontSize = 30.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (isRunning) TvColors.TextPrimary else TvColors.TextMuted,
                                        ),
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider(color = TvColors.HairlineSubtle)

                    // Stacked 1-2-3 connection instructions (sized to stay unclipped without non-focusable scrolling)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = "How to connect",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = TvColors.TextTertiary,
                            modifier = Modifier.semantics { heading() },
                        )
                        PairingStepRow(
                            number = "1",
                            title = "Use the same Wi-Fi",
                            detail = "Keep your phone or computer on the same Wi-Fi as this TV.",
                        )
                        PairingStepRow(
                            number = "2",
                            title = "Open Mirror on your phone or computer",
                            detail = "Scan the QR code on the right with a phone, or open Phone remote on desktop.",
                        )
                        PairingStepRow(
                            number = "3",
                            title = "Enter the 4-digit code above",
                            detail = "You can manage paired devices anytime in Settings.",
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        label = "New PIN",
                        icon = Icons.Rounded.Refresh,
                        primary = isRunning,
                        enabled = isRunning,
                        onClick = { castController.regeneratePin() },
                        modifier = if (isRunning) Modifier.focusRequester(entryFocusRequester) else Modifier,
                    )
                    TvActionButton(
                        label = if (receiverEnabled) "Pause Receiver" else "Enable Receiver",
                        icon = Icons.Rounded.PowerSettingsNew,
                        primary = !receiverEnabled,
                        onClick = { castController.setReceiverEnabled(!receiverEnabled) },
                        modifier = if (!isRunning) Modifier.focusRequester(entryFocusRequester) else Modifier,
                    )
                }
            }

            // Right: Dedicated Large Living-Room QR Code Card
            Box(
                modifier = Modifier
                    .weight(0.95f)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(16.dp))
                    .background(TvColors.Surface1)
                    .border(1.dp, TvColors.HairlineSubtle, RoundedCornerShape(16.dp))
                    .padding(24.dp),
                contentAlignment = Alignment.Center,
            ) {
                if (isRunning && qrPayload.isNotBlank()) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Text(
                            text = "Scan to pair",
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                            ),
                            color = TvColors.Accent,
                        )
                        TvQrCodeBox(
                            payload = qrPayload,
                            size = 212.dp,
                            contentDescription = "Pairing QR code for $deviceName, PIN $pin, address $primaryAddress",
                        )
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = "Scan with your phone",
                                style = MaterialTheme.typography.titleSmall,
                                color = TvColors.TextPrimary,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = "TV Address: $primaryAddress",
                                style = MaterialTheme.typography.labelMedium.merge(TvTabularStyle),
                                color = TvColors.TextSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.QrCode2,
                            contentDescription = null,
                            tint = TvColors.TextMuted,
                            modifier = Modifier.size(48.dp),
                        )
                        Text(
                            text = if (!receiverEnabled) "Receiver paused" else "Connect TV to Wi-Fi",
                            style = MaterialTheme.typography.titleMedium,
                            color = TvColors.TextSecondary,
                        )
                        Text(
                            text = if (!receiverEnabled) {
                                "Enable Receiver to display the pairing QR code."
                            } else {
                                "Connect this TV to Wi-Fi to generate a pairing QR code."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = TvColors.TextTertiary,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PairingStepRow(
    number: String,
    title: String,
    detail: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(24.dp)
                .clip(CircleShape)
                .background(TvColors.AccentMuted)
                .border(1.dp, TvColors.Accent.copy(alpha = 0.45f), CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = number,
                style = MaterialTheme.typography.labelSmall.merge(TvTabularStyle).copy(
                    fontWeight = FontWeight.Bold,
                    color = TvColors.Accent,
                ),
            )
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = TvColors.TextPrimary,
            )
            Text(
                text = detail,
                style = MaterialTheme.typography.bodySmall.merge(TvTabularStyle),
                color = TvColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
