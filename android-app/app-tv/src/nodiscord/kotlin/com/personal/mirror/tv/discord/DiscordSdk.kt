package com.personal.mirror.tv.discord

import android.content.Context

/** Stands in when the app is built without the Discord Social SDK. Settings hides the section. */
internal object DiscordSdk : DiscordClient {
    const val AVAILABLE = false

    override suspend fun load(context: Context) = Unit
    override fun connect(applicationId: Long, accessToken: String) = Unit
    override fun pump() = Unit
    override val ready: Boolean = false
    override val error: Int = 0
    override fun update(activity: DiscordActivity) = Unit
    override fun clear() = Unit
    override fun disconnect() = Unit
}
