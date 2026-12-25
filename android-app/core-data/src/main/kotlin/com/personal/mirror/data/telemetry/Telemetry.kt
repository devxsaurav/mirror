package com.personal.mirror.data.telemetry

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Daily usage ping: platform, OS version, app version and a hashed device ID, nothing else.
 * Never titles, searches or anything the viewer does in the app.
 */
class Telemetry(
    private val context: Context,
    private val http: OkHttpClient,
    private val platform: String,
    private val version: String,
) {
    private val prefs = context.getSharedPreferences("mirror_telemetry", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val busy = AtomicBoolean(false)

    /** Call when a screen opens. Widgets and background work alone don't count as use. */
    fun pingIfDue() {
        val stamp = "${todayUtc()} $version"
        if (prefs.getString(KEY_LAST_PING, null) == stamp || !busy.compareAndSet(false, true)) return
        scope.launch {
            try {
                delay(START_DELAY_MS)
                if (send()) prefs.edit().putString(KEY_LAST_PING, stamp).apply()
            } catch (_: Exception) {
                // Tried again the next time a screen opens.
            } finally {
                busy.set(false)
            }
        }
    }

    // Tied to this device and Mirror's signing key, so it outlives reinstalls but means nothing
    // to other apps. Only its hash is sent.
    @SuppressLint("HardwareIds")
    private fun send(): Boolean {
        val id = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        if (id.isNullOrBlank()) return false
        val body = payload(id, platform, "Android ${Build.VERSION.RELEASE}", version)
        val request = Request.Builder().url(ENDPOINT)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        return http.newCall(request).execute().use { it.isSuccessful }
    }

    companion object {
        private const val ENDPOINT = "https://mirror-telemetry.devxsaurav.workers.dev/v1/ping"
        private const val KEY_LAST_PING = "last_ping"
        private const val START_DELAY_MS = 15_000L

        // java.time needs API 26 and Mirror supports 24.
        private fun todayUtc(): String =
            SimpleDateFormat("yyyy-MM-dd", Locale.US)
                .apply { timeZone = TimeZone.getTimeZone("UTC") }
                .format(Date())

        internal fun payload(deviceId: String, platform: String, os: String, version: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest("mirror:$deviceId".toByteArray())
            return JSONObject()
                .put("device", digest.joinToString("") { "%02x".format(it) })
                .put("platform", platform)
                .put("os", os.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it in " .()+-_" }.take(40))
                .put("version", version)
                .toString()
        }
    }
}
