package com.personal.mirror.tv.discord

import android.app.Activity
import android.content.Context
import com.discord.socialsdk.DiscordSocialSdkInit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Discord Social SDK, compiled in when `app-tv/libs/discord_partner_sdk.aar` is present.
 * Nothing is loaded until the first [connect], so TVs that never link Discord pay no memory for it.
 */
internal object DiscordSdk : DiscordClient {
    const val AVAILABLE = true

    private var loaded = false

    override suspend fun load(context: Context) {
        if (loaded) return
        withContext(Dispatchers.Main) {
            DiscordSocialSdkInit.setEngineActivity(SdkHost(context.applicationContext))
        }
        System.loadLibrary("mirror_discord")
        loaded = true
    }

    override fun connect(applicationId: Long, accessToken: String) =
        nativeConnect(applicationId, accessToken.toByteArray())

    override fun pump() = nativePump()

    override val ready: Boolean get() = nativeStatus() == STATUS_READY

    override val error: Int get() = nativeError()

    override fun update(activity: DiscordActivity) = nativeUpdate(
        activity.details.toByteArray(),
        activity.state.toByteArray(),
        activity.image.toByteArray(),
        activity.imageText.toByteArray(),
        activity.startMs,
        activity.endMs,
        activity.buttons.flatMap { (label, url) -> listOf(label.toByteArray(), url.toByteArray()) }
            .toTypedArray(),
    )

    override fun clear() = nativeClear()

    override fun disconnect() = nativeDisconnect()

    /**
     * The SDK keeps the activity it is given in a static field for the life of the process. It only
     * needs a context from it here, so this stands in rather than pinning the real player screen.
     */
    private class SdkHost(private val app: Context) : Activity() {
        init {
            attachBaseContext(app)
        }

        override fun getApplicationContext(): Context = app
    }

    private const val STATUS_READY = 3

    private external fun nativeConnect(applicationId: Long, token: ByteArray)
    private external fun nativePump()
    private external fun nativeStatus(): Int
    private external fun nativeError(): Int
    private external fun nativeUpdate(
        details: ByteArray,
        state: ByteArray,
        image: ByteArray,
        imageText: ByteArray,
        startMs: Long,
        endMs: Long,
        buttons: Array<ByteArray>,
    )
    private external fun nativeClear()
    private external fun nativeDisconnect()
}
