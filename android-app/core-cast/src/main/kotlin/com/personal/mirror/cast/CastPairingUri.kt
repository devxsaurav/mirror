package com.personal.mirror.cast

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

data class CastPairingPayload(
    val hosts: List<String>,
    val port: Int,
    val pin: String,
    val deviceId: String = "",
    val deviceName: String = "Mirror TV",
) {
    val primaryHost: String get() = hosts.first()
}

/**
 * Encodes and parses QR pairing URLs and Android deep links.
 *
 * QR codes use `http://<tv-ip>:<port>/pair?pin=...&v=1&id=...&n=...&alt=...` so:
 * 1. Mirror Mobile's in-app scanner parses the URL directly (zero browser hop).
 * 2. Stock Android cameras always recognize `http://` as clickable and open TvCastServer's
 *    `/pair` bridge page, which immediately bounces into `mirror://pair?...` via Android Intent URI.
 */
object CastPairingUri {
    const val SCHEME = "mirror"
    const val HOST = "pair"

    fun buildQrUrl(
        hosts: List<String>,
        port: Int,
        pin: String,
        deviceId: String = "",
        deviceName: String = "",
    ): String {
        val cleanHosts = hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val primary = cleanHosts.firstOrNull() ?: return ""
        val alts = cleanHosts.drop(1).take(3)
        // Keep the QR payload compact (Version 3–4 matrix) for fast scanning across a living room.
        // Mobile fetches the canonical deviceId live from GET /v1/info during pairing.
        val params = buildList {
            if (pin.isNotBlank()) add("pin=${enc(pin.trim())}")
            if (deviceName.isNotBlank()) add("n=${enc(deviceName.trim().take(24))}")
            if (alts.isNotEmpty()) add("alt=${enc(alts.joinToString(","))}")
        }.joinToString("&")
        val base = TvCastClient.buildUrl(primary, port, "/pair")
        return if (params.isEmpty()) base else "$base?$params"
    }

    fun buildDeepLink(
        hosts: List<String>,
        port: Int,
        pin: String,
        deviceId: String,
        deviceName: String,
    ): String {
        val cleanHosts = hosts.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        val primary = cleanHosts.firstOrNull() ?: return ""
        val alts = cleanHosts.drop(1).take(3)
        val params = buildList {
            add("h=${enc(primary)}")
            add("p=$port")
            if (pin.isNotBlank()) add("pin=${enc(pin.trim())}")
            if (deviceId.isNotBlank()) add("id=${enc(deviceId.take(36))}")
            if (deviceName.isNotBlank()) add("n=${enc(deviceName.take(36))}")
            if (alts.isNotEmpty()) add("alt=${enc(alts.joinToString(","))}")
        }.joinToString("&")
        return "$SCHEME://$HOST?$params"
    }

    fun buildAndroidIntentUrl(
        hosts: List<String>,
        port: Int,
        pin: String,
        deviceId: String,
        deviceName: String,
        mobilePackage: String = "com.personal.mirror",
    ): String {
        val deep = buildDeepLink(hosts, port, pin, deviceId, deviceName)
        if (deep.isBlank()) return ""
        val query = deep.substringAfter("$SCHEME://$HOST", "")
        return "intent://$HOST$query#Intent;scheme=$SCHEME;package=$mobilePackage;end"
    }

    fun parse(raw: String?): CastPairingPayload? {
        val text = raw?.trim().orEmpty()
        if (text.isBlank()) return null

        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase().orEmpty()
        val queryMap = parseQuery(uri.rawQuery.orEmpty())

        val rawHosts = mutableListOf<String>()
        val port: Int
        when (scheme) {
            SCHEME -> {
                if (!uri.host.equals(HOST, ignoreCase = true)) return null
                val h = queryMap["h"]?.trim().orEmpty()
                if (h.isBlank()) return null
                rawHosts.add(h)
                port = queryMap["p"]?.toIntOrNull() ?: CastProtocol.DEFAULT_PORT
            }
            "http", "https" -> {
                val path = uri.path.orEmpty().trimEnd('/')
                if (!path.equals("/pair", ignoreCase = true)) return null
                val h = uri.host?.trim()?.removePrefix("[")?.removeSuffix("]").orEmpty()
                if (h.isBlank()) return null
                rawHosts.add(h)
                port = uri.port.takeIf { it > 0 } ?: CastProtocol.DEFAULT_PORT
            }
            else -> return null
        }

        if (port !in 1..65535) return null

        queryMap["alt"]
            ?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotBlank() }
            ?.forEach { rawHosts.add(it) }

        val hosts = rawHosts.distinct()
        if (hosts.isEmpty()) return null

        val pin = queryMap["pin"]?.filter { it.isDigit() }?.take(4).orEmpty()
        val deviceId = queryMap["id"]?.trim().orEmpty()
        val deviceName = queryMap["n"]?.trim().orEmpty().ifBlank { "Mirror TV" }

        return CastPairingPayload(
            hosts = hosts,
            port = port,
            pin = pin,
            deviceId = deviceId,
            deviceName = deviceName,
        )
    }

    internal fun parseQuery(rawQuery: String): Map<String, String> {
        if (rawQuery.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        rawQuery.split('&').forEach { pair ->
            if (pair.isBlank()) return@forEach
            val idx = pair.indexOf('=')
            if (idx > 0) {
                val k = dec(pair.substring(0, idx)).trim()
                val v = dec(pair.substring(idx + 1))
                if (k.isNotEmpty()) out[k] = v
            }
        }
        return out
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun dec(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)
}
