package com.personal.mirror.ui.profiles

import android.app.Activity
import android.os.Build
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect

/** Keeps a locked profile's screen out of the recent-apps snapshot. */
@Composable
internal fun PrivateWindowEffect(activity: Activity) {
    val locked = LocalProfileUi.current?.active?.isLocked == true
    LaunchedEffect(activity, locked) { activity.hideFromRecents(locked) }
}

internal fun Activity.hideFromRecents(hide: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        setRecentsScreenshotEnabled(!hide)
    } else if (hide) {
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    } else {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
}
