package com.personal.mirror.tv.discord

import android.content.Context
import android.os.Build
import android.util.Log
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.tv.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException
import java.util.concurrent.Executors

data class DiscordState(
    val linked: Boolean = false,
    /** Set while the TV shows a code and waits for approval. */
    val code: DiscordCode? = null,
    val linking: Boolean = false,
    val message: String? = null,
    val privateSession: Boolean = false,
    val spoilerFree: Boolean = false,
)

/**
 * Shows what this TV is playing on the viewer's Discord profile, without a phone or computer.
 * Connected only while something is playing, so idle TVs hold no socket and no SDK memory traffic.
 */
class TvDiscordPresence internal constructor(
    private val context: Context,
    http: OkHttpClient,
    private val playback: StateFlow<CastPlaybackStatus>,
    private val client: DiscordClient = DiscordSdk,
) {
    /** False when the app was built without Discord's SDK, or for x86, which releases leave out. */
    val available: Boolean = DiscordSdk.AVAILABLE &&
        (BuildConfig.DEBUG || Build.SUPPORTED_ABIS.any { it.startsWith("arm") })

    private val prefs = context.getSharedPreferences("mirror_tv_discord", Context.MODE_PRIVATE)
    private val auth = DiscordAuth(http, BuildConfig.DISCORD_CLIENT_ID)

    // The SDK expects every call from the thread that pumps its callbacks.
    private val scope = CoroutineScope(
        SupervisorJob() +
            Executors.newSingleThreadExecutor { Thread(it, "discord-presence").apply { isDaemon = true } }
                .asCoroutineDispatcher(),
    )
    private var linkJob: Job? = null

    private val _state = MutableStateFlow(
        DiscordState(
            linked = prefs.getString(KEY_REFRESH, null) != null,
            privateSession = prefs.getBoolean(KEY_PRIVATE, false),
            spoilerFree = prefs.getBoolean(KEY_SPOILER_FREE, false),
        ),
    )
    val state: StateFlow<DiscordState> = _state.asStateFlow()

    fun start() {
        if (!available) return
        scope.launch {
            combine(_state, playback) { s, p -> s.linked && !s.privateSession && p.isActive }
                .distinctUntilChanged()
                .collectLatest { share -> if (share) keepSharing() }
        }
    }

    fun link() {
        linkJob?.cancel()
        _state.value = _state.value.copy(linking = true, code = null, message = null)
        linkJob = scope.launch {
            val failure = try {
                val code = auth.requestCode()
                _state.value = _state.value.copy(code = code)
                save(auth.awaitApproval(code))
                null
            } catch (e: DiscordAuthException) {
                when (e.code) {
                    "expired_token" -> "The code expired. Try connecting again."
                    "access_denied" -> "Discord sign-in was declined."
                    else -> "Discord didn’t accept the sign-in. Try again."
                }
            } catch (_: IOException) {
                "Couldn’t reach Discord. Check your connection and try again."
            }
            _state.value = _state.value.copy(
                linking = false,
                code = null,
                linked = failure == null,
                message = failure,
            )
        }
    }

    fun cancelLink() {
        linkJob?.cancel()
        _state.value = _state.value.copy(linking = false, code = null)
    }

    fun unlink() {
        val token = prefs.getString(KEY_REFRESH, null)
        forget(message = null)
        if (token != null) scope.launch { runCatching { auth.revoke(token) } }
    }

    fun setPrivateSession(on: Boolean) {
        prefs.edit().putBoolean(KEY_PRIVATE, on).apply()
        _state.value = _state.value.copy(privateSession = on)
    }

    fun setSpoilerFree(on: Boolean) {
        prefs.edit().putBoolean(KEY_SPOILER_FREE, on).apply()
        _state.value = _state.value.copy(spoilerFree = on)
    }

    private suspend fun keepSharing() {
        var wait = RETRY_MIN_MS
        while (true) {
            try {
                if (share()) wait = RETRY_MIN_MS
            } catch (e: DiscordAuthException) {
                // Only a rejected refresh token gets here: access was removed on Discord's side.
                Log.w(TAG, "Discord access ended: ${e.code}")
                forget("Discord disconnected this TV. Connect again to share what you watch.")
                return
            } catch (e: IOException) {
                Log.w(TAG, "Discord unreachable: ${e.javaClass.simpleName}")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                // A missing or broken native library must never take playback down with it.
                Log.e(TAG, "Discord presence stopped", e)
                return
            }
            delay(wait)
            wait = (wait * 2).coerceAtMost(RETRY_MAX_MS)
        }
    }

    /** One connection, from sign-in until it drops. Returns whether it ever got through. */
    private suspend fun share(): Boolean {
        val token = freshAccessToken()
        client.load(context)
        client.connect(BuildConfig.DISCORD_CLIENT_ID.toLong(), token)
        var sent: DiscordActivity? = null
        var wasReady = false
        var idleSince = 0L
        try {
            while (true) {
                client.pump()
                if (client.error != 0) {
                    if (client.error == CLOSE_AUTH_FAILED) prefs.edit().remove(KEY_EXPIRES).apply()
                    return wasReady
                }
                if (client.ready) {
                    wasReady = true
                    val now = System.currentTimeMillis()
                    val status = playback.value
                    idleSince = when {
                        status.state == CastPlaybackStatus.STATE_PLAYING -> 0L
                        idleSince == 0L -> now
                        else -> idleSince
                    }
                    val expired = idleSince != 0L && now - idleSince > IDLE_LIMIT_MS
                    val next = if (expired) null else DiscordActivity.from(status, _state.value.spoilerFree, now)
                    // Short stalls would flicker the timer on and off, so wait for a settled state.
                    val stalled = status.state == CastPlaybackStatus.STATE_BUFFERING && sent != null && !expired
                    if (next == null && sent != null) {
                        client.clear()
                        sent = null
                    } else if (next != null && !stalled && !next.sameAs(sent)) {
                        client.update(next)
                        sent = next
                    }
                }
                delay(PUMP_MS)
            }
        } finally {
            withContext(NonCancellable) {
                if (sent != null) {
                    client.clear()
                    // Give the socket a moment to send the clear before it closes.
                    repeat(5) {
                        client.pump()
                        delay(PUMP_MS)
                    }
                }
                client.disconnect()
            }
        }
    }

    private suspend fun freshAccessToken(): String {
        val access = prefs.getString(KEY_ACCESS, null)
        val left = prefs.getLong(KEY_EXPIRES, 0L) - System.currentTimeMillis()
        if (access != null && left > REFRESH_AHEAD_MS) return access
        val refresh = prefs.getString(KEY_REFRESH, null) ?: throw DiscordAuthException("not_linked")
        return auth.refresh(refresh).also(::save).access
    }

    private fun save(tokens: DiscordTokens) = prefs.edit()
        .putString(KEY_ACCESS, tokens.access)
        .putString(KEY_REFRESH, tokens.refresh)
        .putLong(KEY_EXPIRES, tokens.expiresAtMs)
        .apply()

    private fun forget(message: String?) {
        prefs.edit().remove(KEY_ACCESS).remove(KEY_REFRESH).remove(KEY_EXPIRES).apply()
        _state.value = _state.value.copy(linked = false, message = message)
    }

    private companion object {
        const val TAG = "MirrorDiscord"
        const val KEY_ACCESS = "access_token"
        const val KEY_REFRESH = "refresh_token"
        const val KEY_EXPIRES = "expires_at"
        const val KEY_PRIVATE = "private_session"
        const val KEY_SPOILER_FREE = "spoiler_free"
        const val CLOSE_AUTH_FAILED = 4004
        const val PUMP_MS = 200L
        const val IDLE_LIMIT_MS = 5 * 60_000L
        const val REFRESH_AHEAD_MS = 24 * 3_600_000L
        const val RETRY_MIN_MS = 15_000L
        const val RETRY_MAX_MS = 5 * 60_000L
    }
}
