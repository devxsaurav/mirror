package com.personal.mirror.cast

import com.personal.mirror.data.api.ApiConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class CastAuthException(message: String = "TV requires pairing") : IOException(message)
class CastApiException(val httpCode: Int, message: String) : IOException(message)

/**
 * Lightweight LAN HTTP client used by the mobile app to pair with and control Mirror TV.
 * Uses short LAN timeouts so offline/unreachable TVs fail crisply without blocking UX.
 */
class TvCastClient(
    baseHttpClient: OkHttpClient,
) {
    private val http: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(2500, TimeUnit.MILLISECONDS)
        .readTimeout(4000, TimeUnit.MILLISECONDS)
        .writeTimeout(4000, TimeUnit.MILLISECONDS)
        .retryOnConnectionFailure(false)
        .build()

    suspend fun fetchInfo(
        host: String,
        port: Int,
        pairToken: String? = null,
    ): Result<CastDeviceInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/info"))
                .apply {
                    if (!pairToken.isNullOrBlank()) {
                        header("Authorization", "Bearer $pairToken")
                    }
                }
                .get()
                .build()
            executeJson(req) { CastDeviceInfo.fromJson(it) }
        }
    }

    suspend fun pair(
        host: String,
        port: Int,
        pin: String,
        clientName: String,
    ): Result<CastPairResult> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("pin", pin.trim())
                put("clientName", clientName.trim().ifEmpty { "Mirror Mobile" })
            }.toString()
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/pair"))
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeJson(req) { CastPairResult.fromJson(it) }
        }
    }

    suspend fun sendPlay(
        host: String,
        port: Int,
        pairToken: String,
        command: CastPlayCommand,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/play"))
                .header("Authorization", "Bearer $pairToken")
                .post(command.toJson().toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeJson(req) { Unit }
        }
    }

    suspend fun sendControl(
        host: String,
        port: Int,
        pairToken: String,
        command: CastControlCommand,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/control"))
                .header("Authorization", "Bearer $pairToken")
                .post(command.toJson().toString().toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeJson(req) { Unit }
        }
    }

    suspend fun fetchStatus(
        host: String,
        port: Int,
        pairToken: String,
    ): Result<CastPlaybackStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/status"))
                .header("Authorization", "Bearer $pairToken")
                .get()
                .build()
            executeJson(req) { CastPlaybackStatus.fromJson(it) }
        }
    }

    suspend fun syncToken(
        host: String,
        port: Int,
        pairToken: String,
        userToken: String,
        apiConfig: ApiConfig? = null,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val payload = CastTokenSyncRequest(userToken = userToken, apiConfig = apiConfig).toJson().toString()
            val req = Request.Builder()
                .url(buildUrl(host, port, "/v1/token"))
                .header("Authorization", "Bearer $pairToken")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            executeJson(req) { Unit }
        }
    }

    private fun <T> executeJson(req: Request, parse: (JSONObject) -> T): T {
        http.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            val obj = runCatching { if (raw.isNotBlank()) JSONObject(raw) else JSONObject() }.getOrElse { JSONObject() }
            if (resp.code == 401) {
                throw CastAuthException(obj.optString("error", "TV requires pairing"))
            }
            if (!resp.isSuccessful) {
                val msg = obj.optString("error", "TV returned HTTP ${resp.code}")
                throw CastApiException(resp.code, msg)
            }
            return parse(obj)
        }
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        fun formatHostForUrl(rawHost: String): String {
            var h = rawHost.trim()
                .removePrefix("http://")
                .removePrefix("https://")
                .substringBefore('/')
                .trim()
            if (h.startsWith("[") && h.endsWith("]")) {
                return h
            }
            // Strip zone ID (e.g. %wlan0) on IPv6 link-local addresses and bracket IPv6 literals.
            if (h.contains(':')) {
                h = h.substringBefore('%')
                return "[$h]"
            }
            return h
        }

        internal fun buildUrl(host: String, port: Int, path: String): String =
            "http://${formatHostForUrl(host)}:$port$path"
    }
}
