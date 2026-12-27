package com.personal.mirror.cast

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

interface TvCastCommandHandler {
    fun currentDeviceInfo(isAuthorized: Boolean): CastDeviceInfo
    fun currentStatus(): CastPlaybackStatus
    fun isTokenValid(token: String): Boolean
    fun registerPairedClient(clientName: String, token: String)
    fun canAcceptPlay(): String? = null
    fun canAcceptControl(): String? = null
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
    private val pairLock = Any()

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

    fun regeneratePin(): String = synchronized(pairLock) {
        val next = generateDistinctPin(currentPin)
        currentPin = next
        failedAttempts.clear()
        next
    }

    private fun generatePin(): String = String.format(Locale.US, "%04d", random.nextInt(10_000))

    private fun generateDistinctPin(previous: String): String {
        var next = generatePin()
        while (next == previous) {
            next = generatePin()
        }
        return next
    }

    private fun generateToken(): String {
        val bytes = ByteArray(24)
        random.nextBytes(bytes)
        return bytes.joinToString("") { String.format(Locale.US, "%02x", it) }
    }

    private fun handleConnection(socket: Socket) {
        socket.use { s ->
            runCatching {
                s.soTimeout = SOCKET_TIMEOUT_MS
                val input = BufferedInputStream(s.getInputStream())
                val output = s.getOutputStream()

                val readResult = readHttpRequest(input) ?: return
                val remoteIp = (s.remoteSocketAddress as? InetSocketAddress)?.address?.hostAddress ?: "unknown"
                val response = when (readResult) {
                    is ReadResult.Ok -> route(readResult.request, remoteIp)
                    ReadResult.PayloadTooLarge -> HttpResponse(413, "Payload Too Large", """{"error":"Payload too large"}""")
                }
                writeHttpResponse(
                    output = output,
                    statusCode = response.statusCode,
                    statusText = response.statusText,
                    body = response.body,
                    contentType = response.contentType,
                )
            }
        }
    }

    private sealed interface ReadResult {
        data class Ok(val request: HttpRequest) : ReadResult
        data object PayloadTooLarge : ReadResult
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
        val body: String,
        val contentType: String = "application/json; charset=utf-8",
    )

    private fun route(req: HttpRequest, remoteIp: String): HttpResponse {
        val bearer = extractBearerToken(req.headers["authorization"])
        val authorized = bearer != null && handler.isTokenValid(bearer)
        val cleanPath = req.path.substringBefore('?')

        // Block browser-initiated cross-origin requests (CSRF / CORS simple-request DoS) on API endpoints.
        if (cleanPath.startsWith("/v1/")) {
            val origin = req.headers["origin"]?.trim().orEmpty()
            if (origin.isNotEmpty()) {
                return HttpResponse(403, "Forbidden", """{"error":"Cross-origin requests are not allowed"}""")
            }
            if (req.method == "POST") {
                val ct = req.headers["content-type"]?.lowercase(Locale.US).orEmpty()
                if (!ct.contains("application/json")) {
                    return HttpResponse(415, "Unsupported Media Type", """{"error":"Expected application/json"}""")
                }
            }
        }

        return when {
            req.method == "GET" && (cleanPath == "/pair" || cleanPath == "/pair/") -> {
                handlePairLandingPage(req)
            }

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

            req.method == "GET" && cleanPath == "/v1/history" -> {
                if (!authorized) return unauthorized()
                // The legacy endpoint carries no viewer identity, so it could hand one viewer's
                // (possibly locked) history to another. It stays empty until devices can
                // explicitly link profiles.
                ok(JSONObject().put("items", JSONArray()).put("unavailable", HISTORY_UNAVAILABLE).toString())
            }

            req.method == "POST" && cleanPath == "/v1/play" -> {
                if (!authorized) return unauthorized()
                val blockedReason = handler.canAcceptPlay()
                if (!blockedReason.isNullOrBlank()) {
                    return HttpResponse(409, "Conflict", JSONObject().put("error", blockedReason).toString())
                }
                val cmd = runCatching { CastPlayCommand.fromJson(JSONObject(req.body)) }.getOrElse {
                    return badRequest(it.message ?: "Invalid play payload")
                }
                handler.onPlay(cmd)
                ok("""{"ok":true}""")
            }

            req.method == "POST" && cleanPath == "/v1/control" -> {
                if (!authorized) return unauthorized()
                val blockedReason = handler.canAcceptControl()
                if (!blockedReason.isNullOrBlank()) {
                    return HttpResponse(409, "Conflict", JSONObject().put("error", blockedReason).toString())
                }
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

    private fun handlePairLandingPage(req: HttpRequest): HttpResponse {
        val rawQuery = req.path.substringAfter('?', "")
        val query = CastPairingUri.parseQuery(rawQuery)
        val info = handler.currentDeviceInfo(isAuthorized = false)
        val pin = query["pin"]?.filter { it.isDigit() }?.take(4).orEmpty()

        // Prefer the exact host the phone reached in the HTTP Host header, falling back to LAN IPv4s.
        val hostHeader = req.headers["host"]
            ?.trim()
            ?.let { h ->
                if (h.startsWith("[")) h.substringBefore("]").removePrefix("[")
                else h.substringBefore(':')
            }
            .orEmpty()
        val alts = query["alt"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val hosts = buildList {
            if (hostHeader.isNotBlank()) add(hostHeader)
            addAll(alts)
            addAll(localIpv4Addresses())
        }.distinct()

        val port = boundPort.takeIf { it > 0 } ?: preferredPort
        val intentUrl = CastPairingUri.buildAndroidIntentUrl(
            hosts = hosts,
            port = port,
            pin = pin,
            deviceId = info.deviceId,
            deviceName = info.deviceName,
        )
        val deepLink = CastPairingUri.buildDeepLink(
            hosts = hosts,
            port = port,
            pin = pin,
            deviceId = info.deviceId,
            deviceName = info.deviceName,
        )

        val safeName = escapeHtml(info.deviceName)
        val safeAddr = escapeHtml("${hosts.firstOrNull().orEmpty()}:$port")
        val safeIntent = escapeHtml(intentUrl.ifBlank { deepLink })
        val safePinText = if (pin.length == 4) "PIN ${escapeHtml(pin)}" else "Enter PIN shown on TV"

        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Pair with $safeName · Mirror TV</title>
              <style>
                body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#09090B;color:#F3F2EE;font-family:-apple-system,BlinkMacSystemFont,Segoe UI,Roboto,sans-serif;padding:24px;box-sizing:border-box}
                .card{max-width:380px;width:100%;background:#121217;border:1px solid rgba(255,255,255,0.09);border-radius:18px;padding:28px 24px;text-align:center}
                .logo{width:52px;height:52px;margin:0 auto 16px;border-radius:13px;background:#0E0E12;border:1px solid rgba(255,255,255,0.12);display:flex;align-items:center;justify-content:center}
                h1{font-size:20px;margin:0 0 6px;font-weight:600}
                p{font-size:14px;color:#B0AFB8;margin:0 0 20px;line-height:1.45}
                .meta{font-family:ui-monospace,SFMono-Regular,Menlo,monospace;font-size:13px;color:#E5A93C;background:#09090B;border:1px solid rgba(229,169,60,0.35);border-radius:10px;padding:10px 12px;margin-bottom:20px}
                a.btn{display:block;background:#F3F2EE;color:#09090B;text-decoration:none;font-weight:600;font-size:15px;padding:14px 18px;border-radius:12px}
                .hint{font-size:12px;color:#72717C;margin-top:14px}
              </style>
            </head>
            <body>
              <div class="card">
                <div class="logo">
                  <svg viewBox="0 0 108 108" width="36" height="36"><path fill="#E5A93C" d="M36,30h6v48h-6z"/><path fill="#F3F2EE" d="M48,32l28,22-28,22z"/></svg>
                </div>
                <h1>Pair with $safeName</h1>
                <p>Open Mirror Mobile to confirm pairing and start casting over Wi-Fi.</p>
                <div class="meta">$safeAddr · $safePinText</div>
                <a class="btn" id="openBtn" href="$safeIntent">Open in Mirror Mobile</a>
                <div class="hint">If the app did not open automatically, tap the button above.</div>
              </div>
              <script>
                setTimeout(function(){ var b = document.getElementById("openBtn"); if (b && b.href) window.location.href = b.href; }, 120);
              </script>
            </body>
            </html>
        """.trimIndent()
        return HttpResponse(
            statusCode = 200,
            statusText = "OK",
            body = html,
            contentType = "text/html; charset=utf-8",
        )
    }

    private fun escapeHtml(input: String): String = buildString(input.length) {
        input.forEach { ch ->
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(ch)
            }
        }
    }

    private fun handlePair(body: String, remoteIp: String): HttpResponse = synchronized(pairLock) {
        val now = System.currentTimeMillis()
        if (failedAttempts.size > MAX_TRACKED_IPS) {
            failedAttempts.entries.removeIf { now - it.value.second > PAIR_WINDOW_MS }
        }
        val bucket = failedAttempts[remoteIp]
        if (bucket != null) {
            if (now - bucket.second > PAIR_WINDOW_MS) {
                failedAttempts.remove(remoteIp)
            } else if (bucket.first.get() >= MAX_FAILED_PAIR_ATTEMPTS) {
                return@synchronized HttpResponse(429, "Too Many Requests", """{"error":"Too many invalid PIN attempts. Wait 30s."}""")
            }
        }

        val json = runCatching { JSONObject(body) }.getOrNull()
            ?: return@synchronized badRequest("Invalid JSON")
        val pin = json.optString("pin", "").trim()
        val clientName = json.optString("clientName", "Mirror Mobile").trim().ifEmpty { "Mirror Mobile" }.take(48)

        val expectedPin = currentPin
        val pinMatches = pin.isNotEmpty() && MessageDigest.isEqual(
            pin.toByteArray(Charsets.UTF_8),
            expectedPin.toByteArray(Charsets.UTF_8),
        )
        if (!pinMatches) {
            val entry = failedAttempts.compute(remoteIp) { _, existing ->
                if (existing == null || now - existing.second > PAIR_WINDOW_MS) {
                    AtomicInteger(1) to now
                } else {
                    existing.first.incrementAndGet()
                    existing
                }
            }
            val remaining = (MAX_FAILED_PAIR_ATTEMPTS - (entry?.first?.get() ?: 1)).coerceAtLeast(0)
            return@synchronized HttpResponse(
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
        // Rotate PIN *before* notifying handler so observers reading server.currentPin immediately see the new PIN.
        currentPin = generateDistinctPin(expectedPin)
        handler.registerPairedClient(clientName, token)
        val info = handler.currentDeviceInfo(isAuthorized = true)
        ok(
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

    private fun readHttpRequest(input: BufferedInputStream): ReadResult? {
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

        val rawContentLength = headers["content-length"]?.toIntOrNull() ?: 0
        if (rawContentLength < 0 || rawContentLength > MAX_BODY_BYTES) {
            return ReadResult.PayloadTooLarge
        }
        val body = if (rawContentLength > 0) {
            val buf = ByteArray(rawContentLength)
            var offset = 0
            while (offset < rawContentLength) {
                val read = input.read(buf, offset, rawContentLength - offset)
                if (read < 0) break
                offset += read
            }
            String(buf, 0, offset, Charsets.UTF_8)
        } else {
            ""
        }

        return ReadResult.Ok(HttpRequest(method = method, path = path, headers = headers, body = body))
    }

    private fun writeHttpResponse(
        output: OutputStream,
        statusCode: Int,
        statusText: String,
        body: String,
        contentType: String = "application/json; charset=utf-8",
    ) {
        val bodyBytes = body.toByteArray(Charsets.UTF_8)
        val headers = buildString {
            append("HTTP/1.1 ").append(statusCode).append(' ').append(statusText).append("\r\n")
            append("Content-Type: ").append(contentType).append("\r\n")
            append("Content-Length: ").append(bodyBytes.size).append("\r\n")
            append("Cache-Control: no-store\r\n")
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
        const val HISTORY_UNAVAILABLE =
            "TV watch history stays on the TV. Profiles aren't linked between devices yet."
        private const val SOCKET_TIMEOUT_MS = 5_000
        private const val MAX_HEADER_BYTES = 16 * 1024
        private const val MAX_BODY_BYTES = 64 * 1024
        private const val MAX_FAILED_PAIR_ATTEMPTS = 5
        private const val PAIR_WINDOW_MS = 30_000L
        private const val MAX_TRACKED_IPS = 128

        /**
         * Returns non-loopback LAN IPv4 addresses prioritized for Wi-Fi/Ethernet, excluding
         * VPN tunnels, cellular data interfaces, Wi-Fi Direct (p2p), and link-local addresses.
         */
        fun localIpv4Addresses(): List<String> = runCatching {
            val candidates = mutableListOf<Pair<String, String>>() // (ifaceName, ip)
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                val ifName = iface.name.orEmpty().lowercase(Locale.US)
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!ip.startsWith("169.254.")) {
                            candidates.add(ifName to ip)
                        }
                    }
                }
            }
            filterAndSortLanCandidates(candidates)
        }.getOrDefault(emptyList())

        internal fun isExcludedInterface(ifaceName: String): Boolean {
            val lower = ifaceName.trim().lowercase(Locale.US)
            return lower.startsWith("tun") ||
                lower.startsWith("tap") ||
                lower.startsWith("ppp") ||
                lower.startsWith("rmnet") ||
                lower.startsWith("ccmni") ||
                lower.startsWith("p2p") ||
                lower.startsWith("dummy") ||
                lower.startsWith("docker") ||
                lower.startsWith("veth") ||
                lower.startsWith("br-") ||
                lower.startsWith("wg") ||
                lower.startsWith("lo")
        }

        internal fun isRfc1918Private(ip: String): Boolean {
            val parts = ip.split('.')
            if (parts.size != 4) return false
            val a = parts[0].toIntOrNull() ?: return false
            val b = parts[1].toIntOrNull() ?: return false
            return a == 10 || (a == 172 && b in 16..31) || (a == 192 && b == 168)
        }

        internal fun filterAndSortLanCandidates(candidates: List<Pair<String, String>>): List<String> {
            val filtered = candidates.filterNot { (name, _) -> isExcludedInterface(name) }
            return filtered
                .sortedWith(
                    compareBy<Pair<String, String>>(
                        { (name, _) ->
                            when {
                                name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en") -> 0
                                else -> 1
                            }
                        },
                        { (_, ip) -> if (isRfc1918Private(ip)) 0 else 1 },
                    ),
                )
                .map { it.second }
                .distinct()
        }
    }
}
