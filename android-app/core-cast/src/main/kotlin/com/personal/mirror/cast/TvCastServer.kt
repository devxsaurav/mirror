package com.personal.mirror.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface TvCastCommandHandler {
    fun currentDeviceInfo(isAuthorized: Boolean): CastDeviceInfo
    fun currentStatus(): CastPlaybackStatus
    fun isTokenValid(token: String): Boolean
    fun registerPairedClient(clientName: String, token: String)
    fun onPlay(command: CastPlayCommand)
    fun onControl(command: CastControlCommand)
    fun onSyncToken(request: CastTokenSyncRequest)
}

/**
 * Ultra-lightweight pure-Kotlin LAN HTTP/1.1 JSON server for Android TV.
 * Zero extra server dependencies and < 1 MB memory footprint.
 *
 * Security model:
 * - `GET /v1/info` is public for LAN discovery & pairing status checks.
 * - `POST /v1/pair` requires the 4-digit PIN displayed on the TV (rate-limited).
 * - All playback/control/token endpoints require `Authorization: Bearer <pairToken>`.
 */
class TvCastServer(
    private val handler: TvCastCommandHandler,
    private val preferredPort: Int = CastProtocol.DEFAULT_PORT,
) {
    private val random = SecureRandom()
    private val failedAttempts = ConcurrentHashMap<String, Pair<AtomicInteger, Long>>()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var scope: CoroutineScope? = null

    @Volatile
    private var acceptJob: Job? = null

    @Volatile
    var boundPort: Int = 0
        private set

    @Volatile
    var currentPin: String = generatePin()
        private set

    val isRunning: Boolean
        get() = serverSocket?.isClosed == false && acceptJob?.isActive == true

    @Synchronized
    fun start(): Int {
        if (isRunning) return boundPort

        val sock = runCatching {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(preferredPort))
            }
        }.getOrElse {
            ServerSocket().apply {
                reuseAddress = true
                bind(InetSocketAddress(0))
            }
        }

        serverSocket = sock
        boundPort = sock.localPort
        val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = serverScope

        acceptJob = serverScope.launch {
            while (isActive && !sock.isClosed) {
                val client = runCatching { sock.accept() }.getOrNull() ?: break
                launch {
                    handleConnection(client)
                }
            }
        }
        return boundPort
    }

    @Synchronized
    fun stop() {
        runCatching { serverSocket?.close() }
        serverSocket = null
        boundPort = 0
        acceptJob?.cancel()
        acceptJob = null
        scope?.cancel()
        scope = null
    }

    fun regeneratePin(): String {
        val next = generatePin()
        currentPin = next
        failedAttempts.clear()
        return next
    }

    private fun generatePin(): String = "%04d".format(random.nextInt(10_000))

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    private fun handleConnection(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val req = readHttpRequest(input) ?: return
                val remoteIp = (s.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress ?: "unknown"
                val response = route(req, remoteIp)
                writeHttpResponse(output, response.statusCode, response.statusText, response.bodyJson)
            }
        }
    }

    private data class HttpRequest(
        val method: String,
        val path: String,
        val headers: Map<String, String>,
        val body: String,
    )

    private data class HttpResponse(
        val statusCode: Int,
        val statusText: String,
        val bodyJson: String,
    )

    private fun route(req: HttpRequest, remoteIp: String): HttpResponse {
        val bearer = extractBearerToken(req.headers["authorization"])
        val authorized = bearer != null && handler.isTokenValid(bearer)
        val cleanPath = req.path.substringBefore('?')

        return when {
            req.method == "GET" && cleanPath == "/v1/info" -> {
                ok(handler.currentDeviceInfo(authorized).toJson().toString())
            }

            req.method == "POST" && cleanPath == "/v1/pair" -> {
                handlePair(req.body, remoteIp)
            }

            req.method == "GET" && cleanPath == "/v1/status" -> {
                if (!authorized) return unauthorized()
                ok(handler.currentStatus().toJson().toString())
            }

            req.method == "POST" && cleanPath == "/v1/play" -> {
                if (!authorized) return unauthorized()
                val cmd = runCatching { CastPlayCommand.fromJson(JSONObject(req.body)) }.getOrElse {
                    return badRequest(it.message ?: "Invalid play payload")
                }
                handler.onPlay(cmd)
                ok("""{"ok":true}""")
            }

            req.method == "POST" && cleanPath == "/v1/control" -> {
                if (!authorized) return unauthorized()
                val cmd = runCatching { CastControlCommand.fromJson(JSONObject(req.body)) }.getOrElse {
                    return badRequest(it.message ?: "Invalid control payload")
                }
                handler.onControl(cmd)
                ok("""{"ok":true}""")
            }

            req.method == "POST" && cleanPath == "/v1/token" -> {
                if (!authorized) return unauthorized()
                val sync = runCatching { CastTokenSyncRequest.fromJson(JSONObject(req.body)) }.getOrElse {
                    return badRequest(it.message ?: "Invalid token payload")
                }
                if (sync.userToken.isBlank() && sync.apiConfig == null) {
                    return badRequest("Nothing to sync")
                }
                handler.onSyncToken(sync)
                ok("""{"ok":true}""")
            }

            else -> HttpResponse(404, "Not Found", """{"error":"Not found"}""")
        }
    }

    private fun handlePair(body: String, remoteIp: String): HttpResponse {
        val now = System.currentTimeMillis()
        val bucket = failedAttempts[remoteIp]
        if (bucket != null) {
            if (now - bucket.second > PAIR_WINDOW_MS) {
                failedAttempts.remove(remoteIp)
            } else if (bucket.first.get() >= MAX_FAILED_PAIR_ATTEMPTS) {
                return HttpResponse(429, "Too Many Requests", """{"error":"Too many invalid PIN attempts. Wait 30s."}""")
            }
        }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return badRequest("Invalid JSON")
        val pin = json.optString("pin", "").trim()
        val clientName = json.optString("clientName", "Mirror Mobile").trim().ifEmpty { "Mirror Mobile" }.take(48)

        if (pin.isEmpty() || pin != currentPin) {
            val entry = failedAttempts.compute(remoteIp) { _, existing ->
                if (existing == null || now - existing.second > PAIR_WINDOW_MS) {
                    AtomicInteger(1) to now
                } else {
                    existing.first.incrementAndGet()
                    existing
                }
            }
            val remaining = (MAX_FAILED_PAIR_ATTEMPTS - (entry?.first?.get() ?: 1)).coerceAtLeast(0)
            return HttpResponse(
                403,
                "Forbidden",
                JSONObject().apply {
                    put("error", "Invalid PIN")
                    put("attemptsRemaining", remaining)
                }.toString(),
            )
        }

        failedAttempts.remove(remoteIp)
        val token = generateToken()
        handler.registerPairedClient(clientName, token)
        val info = handler.currentDeviceInfo(isAuthorized = true)
        // Rotate PIN after successful pairing so an observer cannot reuse it.
        currentPin = generatePin()
        return ok(
            CastPairResult(
                token = token,
                deviceId = info.deviceId,
                deviceName = info.deviceName,
            ).toJson().toString(),
        )
    }

    private fun extractBearerToken(headerValue: String?): String? {
        if (headerValue.isNullOrBlank()) return null
        val trimmed = headerValue.trim()
        return if (trimmed.startsWith("Bearer ", ignoreCase = true)) {
            trimmed.substring(7).trim().ifEmpty { null }
        } else {
            null
        }
    }

    private fun readHttpRequest(input: BufferedInputStream): HttpRequest? {
        val headerBytes = ByteArrayOutputStream()
        var matched = 0
        while (headerBytes.size() < MAX_HEADER_BYTES) {
            val b = input.read()
            if (b < 0) return null
            headerBytes.write(b)
            matched = when {
                matched == 0 && b == '\r'.code -> 1
                matched == 1 && b == '\n'.code -> 2
                matched == 2 && b == '\r'.code -> 3
                matched == 3 && b == '\n'.code -> 4
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) break
        }
        if (matched != 4) return null

        val headerText = headerBytes.toString(Charsets.UTF_8.name())
        val lines = headerText.split("\r\n")
        val requestLine = lines.firstOrNull()?.trim().orEmpty()
        val parts = requestLine.split(' ')
        if (parts.size < 2) return null
        val method = parts[0].uppercase()
        val path = parts[1]

        val headers = HashMap<String, String>()
        for (i in 1 until lines.size) {
            val line = lines[i]
            val idx = line.indexOf(':')
            if (idx > 0) {
                val key = line.substring(0, idx).trim().lowercase()
                val value = line.substring(idx + 1).trim()
                headers[key] = value
            }
        }

        val contentLength = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY_BYTES) ?: 0
        val body = if (contentLength > 0) {
            val buf = ByteArray(contentLength)
            var offset = 0
            while (offset < contentLength) {
                val read = input.read(buf, offset, contentLength - offset)
                if (read < 0) break
                offset += read
            }
            String(buf, 0, offset, Charsets.UTF_8)
        } else {
            ""
        }

        return HttpRequest(method = method, path = path, headers = headers, body = body)
    }

    private fun writeHttpResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        bodyJson: String,
    ) {
        val bodyBytes = bodyJson.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: application/json; charset=utf-8\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.toByteArray(Charsets.US_ASCII)
        output.write(headers)
        output.write(bodyBytes)
        output.flush()
    }

    private fun ok(body: String) = HttpResponse(200, "OK", body)
    private fun badRequest(msg: String) = HttpResponse(400, "Bad Request", JSONObject().put("error", msg).toString())
    private fun unauthorized() = HttpResponse(401, "Unauthorized", """{"error":"Pairing required"}""")

    companion object {
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_FAILED_PAIR_ATTEMPTS = 5
        private const val PAIR_WINDOW_MS = 30_000L

        /** Returns non-loopback LAN IPv4 addresses for displaying manual connect info on TV. */
        fun localIpv4Addresses(): List<String> = runCatching {
            val result = mutableListOf<String>()
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.")) {
                            result.add(ip)
                        }
                    }
                }
            }
            result.distinct()
        }.getOrDefault(emptyList())
    }
}
