package com.personal.mirror.widget

import com.personal.mirror.MirrorApp
import com.personal.mirror.data.local.Profile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Whose library the home screen may show: the active or only profile, and never a locked one. */
internal object WidgetViewer {
    suspend fun resolve(app: MirrorApp): Profile? {
        withTimeoutOrNull(3_000L) { app.local.isReady.first { it } } ?: return null
        return current(app)
    }

    fun current(app: MirrorApp): Profile? {
        val profiles = app.local.profiles.value
        val active = app.local.session.value?.profileId
        val viewer = if (active != null) profiles.firstOrNull { it.id == active } else profiles.singleOrNull()
        return viewer?.takeUnless { it.isLocked }
    }
}
