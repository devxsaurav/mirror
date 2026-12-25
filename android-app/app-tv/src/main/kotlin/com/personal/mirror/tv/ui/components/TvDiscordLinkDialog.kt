package com.personal.mirror.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.personal.mirror.tv.discord.DiscordCode
import com.personal.mirror.tv.ui.theme.TvColors

/** Sign in to Discord from the TV: scan the code, or type it on another device. */
@Composable
fun TvDiscordLinkDialog(visible: Boolean, code: DiscordCode?, onCancel: () -> Unit) {
    val cancelFocus = remember { FocusRequester() }
    // Keeps the last code on screen while the dialog fades out.
    var shown by remember { mutableStateOf<DiscordCode?>(null) }
    if (visible) shown = code

    TvAnimatedDialog(visible = visible, onDismissRequest = onCancel) {
        LaunchedEffect(Unit) { runCatching { cancelFocus.requestFocus() } }
        Row(
            modifier = Modifier
                .width(640.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(TvColors.Surface1)
                .border(1.dp, TvColors.Hairline, RoundedCornerShape(16.dp))
                .padding(26.dp),
            horizontalArrangement = Arrangement.spacedBy(26.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvQrCodeBox(
                payload = shown?.qrUrl.orEmpty(),
                size = 200.dp,
                contentDescription = "QR code for connecting Discord",
            )
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(
                    text = "Connect Discord",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.semantics { heading() },
                )
                val current = shown
                if (current == null) {
                    Text(
                        text = "Getting a code from Discord…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TvColors.TextSecondary,
                    )
                } else {
                    Text(
                        text = "Scan with your phone, or enter this code at\n${current.url.removePrefix("https://")}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TvColors.TextSecondary,
                    )
                    Text(
                        text = current.userCode,
                        style = MaterialTheme.typography.headlineLarge.copy(letterSpacing = 3.sp),
                        color = TvColors.TextPrimary,
                    )
                }
                TvActionButton(
                    label = "Cancel",
                    onClick = onCancel,
                    modifier = Modifier.focusRequester(cancelFocus),
                )
            }
        }
    }
}
