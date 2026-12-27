package com.personal.mirror.ui.theme

import android.content.Context
import android.content.SharedPreferences
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import com.personal.mirror.ui.components.LocalShimmerClock
import com.personal.mirror.ui.components.ShimmerClock

enum class NavigationStyle { ADAPTIVE, EXPANDED, COMPACT, CLASSIC }

val LocalNavigationStyle = staticCompositionLocalOf { NavigationStyle.ADAPTIVE }

/** True when the user turned on reduced motion, or system animations are off. */
val LocalReduceMotion = staticCompositionLocalOf { false }

/** Observable, persisted appearance choices. One instance per process. */
class AppearanceStore private constructor(private val prefs: SharedPreferences) {
    private var styleState by mutableStateOf(
        NavigationStyle.entries.firstOrNull { it.name == prefs.getString(KEY_NAV_STYLE, null) }
            ?: NavigationStyle.ADAPTIVE,
    )
    private var reduceMotionState by mutableStateOf(prefs.getBoolean(KEY_REDUCE_MOTION, false))

    var navigationStyle: NavigationStyle
        get() = styleState
        set(value) {
            styleState = value
            prefs.edit().putString(KEY_NAV_STYLE, value.name).apply()
        }

    var reduceMotion: Boolean
        get() = reduceMotionState
        set(value) {
            reduceMotionState = value
            prefs.edit().putBoolean(KEY_REDUCE_MOTION, value).apply()
        }

    companion object {
        private const val KEY_NAV_STYLE = "navigation_style"
        private const val KEY_REDUCE_MOTION = "reduce_motion"

        @Volatile
        private var instance: AppearanceStore? = null

        fun get(context: Context): AppearanceStore = instance ?: synchronized(this) {
            instance ?: AppearanceStore(
                context.applicationContext.getSharedPreferences("mirror_appearance", Context.MODE_PRIVATE),
            ).also { instance = it }
        }
    }
}

@Composable
fun MirrorAppearance(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val store = remember(context) { AppearanceStore.get(context) }
    val animationsEnabled = remember(context) {
        Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
    }
    val scope = rememberCoroutineScope()
    val clock = remember(scope) { ShimmerClock(scope) }
    CompositionLocalProvider(
        LocalShimmerClock provides clock,
        LocalNavigationStyle provides store.navigationStyle,
        LocalReduceMotion provides (store.reduceMotion || !animationsEnabled),
        content = content,
    )
}
