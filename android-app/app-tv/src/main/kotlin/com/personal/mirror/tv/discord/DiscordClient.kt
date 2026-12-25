package com.personal.mirror.tv.discord

import android.content.Context

/** The part of the Discord Social SDK Mirror uses. All calls come from a single thread. */
internal interface DiscordClient {
    suspend fun load(context: Context)
    fun connect(applicationId: Long, accessToken: String)

    /** Lets the SDK deliver its callbacks. Must run regularly while connected. */
    fun pump()
    val ready: Boolean

    /** 0 while healthy, otherwise Discord's close code or an SDK error. */
    val error: Int
    fun update(activity: DiscordActivity)
    fun clear()
    fun disconnect()
}
