package com.personal.mirror.tv.discord

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException

/** Shown on the TV for the viewer to approve on their phone. */
data class DiscordCode(
    val deviceCode: String,
    val userCode: String,
    val url: String,
    val qrUrl: String,
    val expiresAtMs: Long,
    val intervalMs: Long,
)

data class DiscordTokens(val access: String, val refresh: String, val expiresAtMs: Long)

/** Discord said no for good: the viewer declined, the code ran out, or access was withdrawn. */
class DiscordAuthException(val code: String) : Exception(code)

/**
 * Discord's sign-in for devices without a keyboard (OAuth2 device flow). The application is a public
 * client, so there is no secret to ship.
 */
class DiscordAuth(
    private val http: OkHttpClient,
    private val clientId: String,
    private val baseUrl: String = "https://discord.com/api/v10/oauth2",
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun requestCode(): DiscordCode {
        val json = post("device/authorize", "client_id" to clientId, "scope" to SCOPES)
        val url = json.getString("verification_uri")
        return DiscordCode(
            deviceCode = json.getString("device_code"),
            userCode = json.getString("user_code"),
            url = url,
            qrUrl = json.optString("verification_uri_complete").ifBlank { url },
            expiresAtMs = now() + json.getLong("expires_in") * 1000L,
            intervalMs = json.optLong("interval", 5L).coerceAtLeast(1L) * 1000L,
        )
    }

    /** Waits until the viewer approves [code]. Network trouble is retried until the code expires. */
    suspend fun awaitApproval(code: DiscordCode): DiscordTokens {
        var interval = code.intervalMs
        while (now() < code.expiresAtMs) {
            delay(interval)
            try {
                return tokens(
                    post(
                        "token",
                        "client_id" to clientId,
                        "grant_type" to "urn:ietf:params:oauth:grant-type:device_code",
                        "device_code" to code.deviceCode,
                    ),
                )
            } catch (e: DiscordAuthException) {
                when (e.code) {
                    "authorization_pending" -> Unit
                    "slow_down" -> interval += 5_000L
                    else -> throw e
                }
            } catch (_: IOException) {
                // Try again on the next turn.
            }
        }
        throw DiscordAuthException("expired_token")
    }

    suspend fun refresh(refreshToken: String): DiscordTokens = tokens(
        post(
            "token",
            "client_id" to clientId,
            "grant_type" to "refresh_token",
            "refresh_token" to refreshToken,
        ),
    )

    suspend fun revoke(token: String) {
        post("token/revoke", "client_id" to clientId, "token" to token, "token_type_hint" to "refresh_token")
    }

    private fun tokens(json: JSONObject) = DiscordTokens(
        access = json.getString("access_token"),
        refresh = json.getString("refresh_token"),
        expiresAtMs = now() + json.getLong("expires_in") * 1000L,
    )

    private suspend fun post(path: String, vararg fields: Pair<String, String>): JSONObject =
        withContext(Dispatchers.IO) {
            val form = FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()
            http.newCall(Request.Builder().url("$baseUrl/$path").post(form).build()).execute().use { resp ->
                val json = runCatching { JSONObject(resp.body?.string().orEmpty()) }.getOrDefault(JSONObject())
                val error = json.optString("error")
                when {
                    resp.isSuccessful -> json
                    resp.code in 400..499 && resp.code != 429 && error.isNotBlank() ->
                        throw DiscordAuthException(error)
                    else -> throw IOException("Discord returned HTTP ${resp.code}")
                }
            }
        }

    private companion object {
        /** Name the account and set its status. Nothing here can read messages or friends' chats. */
        const val SCOPES = "openid sdk.social_layer_presence"
    }
}
