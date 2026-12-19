package com.personal.mirror.data.download

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Interceptor
import java.util.Locale

/**
 * Attached to OkHttp requests so redirect hops can strip credential headers whenever
 * a redirect changes scheme, host, or effective port away from the stream's origin.
 */
data class AuthOrigin(val key: String)

/**
 * Sanitizes outbound HTTP headers for stream manifests, segments, keys, direct MP4s,
 * and subtitles:
 * - Rejects CR/LF/NUL control characters and invalid RFC 7230 header names
 * - Drops hop-by-hop and transport-managed headers
 * - Deduplicates keys case-insensitively (`extraHeaders` win over fallback referer/UA)
 * - Validates `Referer`/`Origin` values and omits blank referers
 * - Strips `Authorization`, `Cookie`, and `Proxy-Authorization` on cross-origin requests
 *   and across cross-origin HTTP redirects
 */
object DownloadHeaders {
    private val headerNameRe = Regex("^[!#$%&'*+.^_`|~0-9A-Za-z-]+$")

    private val forbiddenHeaders = setOf(
        "host",
        "content-length",
        "transfer-encoding",
        "connection",
        "keep-alive",
        "proxy-authenticate",
        "proxy-connection",
        "te",
        "trailer",
        "upgrade",
        "accept-encoding",
        "range",
        "content-type",
    )

    private val sensitiveCredentialHeaders = setOf(
        "authorization",
        "cookie",
        "proxy-authorization",
    )

    fun originKey(rawUrl: String?): String? {
        if (rawUrl.isNullOrBlank()) return null
        val parsed = rawUrl.trim().toHttpUrlOrNull() ?: return null
        if (parsed.scheme != "http" && parsed.scheme != "https") return null
        if (parsed.host.isBlank()) return null
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        return "${parsed.scheme}://${parsed.host.lowercase(Locale.US)}:${parsed.port}"
    }

    fun isSafeHttpUrl(rawUrl: String?): Boolean = originKey(rawUrl) != null

    fun safeUrlString(rawUrl: String): String =
        rawUrl.trim().replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")

    fun sourceIdentity(rawUrl: String): String {
        val safe = safeUrlString(rawUrl)
        val parsed = safe.toHttpUrlOrNull() ?: return safe.substringBefore('?').substringBefore('#')
        return "${parsed.scheme}://${parsed.host.lowercase(Locale.US)}:${parsed.port}${parsed.encodedPath}"
    }

    fun isCredentialHeader(name: String): Boolean =
        name.trim().lowercase(Locale.US) in sensitiveCredentialHeaders

    fun sanitize(
        targetUrl: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        allowedAuthOrigin: String? = originKey(targetUrl),
    ): Map<String, String> {
        val targetOrigin = originKey(targetUrl)
        val allowCredentials = !allowedAuthOrigin.isNullOrBlank() &&
            targetOrigin != null &&
            targetOrigin == allowedAuthOrigin

        val resultByLower = LinkedHashMap<String, Pair<String, String>>()

        fun putIfSafe(rawKey: String, rawValue: String) {
            val key = rawKey.trim()
            val value = rawValue.trim()
            if (key.isEmpty() || value.isEmpty()) return
            if (!isSafeHeaderName(key) || !isSafeHeaderValue(value)) return
            val lower = key.lowercase(Locale.US)
            if (lower in forbiddenHeaders) return
            if (lower in sensitiveCredentialHeaders && !allowCredentials) return
            if (lower == "referer" && !isSafeHttpUrl(value)) return
            if (lower == "origin" && originKey(value) == null) return
            resultByLower[lower] = key to value
        }

        if (userAgent.isNotBlank()) {
            putIfSafe("User-Agent", userAgent)
        }
        if (referer.isNotBlank()) {
            putIfSafe("Referer", referer)
        }
        for ((k, v) in extraHeaders) {
            putIfSafe(k, v)
        }

        return LinkedHashMap<String, String>(resultByLower.size).apply {
            for ((k, v) in resultByLower.values) {
                put(k, v)
            }
        }
    }

    /**
     * OkHttp network interceptor that strips `Authorization`, `Cookie`, and `Proxy-Authorization`
     * on any hop whose origin does not match the request's [AuthOrigin] tag (or, when untagged,
     * the original request's origin so cross-origin redirects still strip credentials).
     */
    fun sensitiveCredentialRedirectInterceptor(): Interceptor = Interceptor { chain ->
        val req = chain.request()
        val taggedOrigin = req.tag(AuthOrigin::class.java)
        val allowedOrigin = if (taggedOrigin != null) {
            taggedOrigin.key
        } else {
            originKey(chain.call().request().url.toString())
        }
        val hopOrigin = originKey(req.url.toString())
        val shouldStrip = allowedOrigin.isNullOrBlank() || hopOrigin == null || hopOrigin != allowedOrigin
        if (!shouldStrip) {
            return@Interceptor chain.proceed(req)
        }
        val hasSensitive = req.headers.names().any { isCredentialHeader(it) }
        if (!hasSensitive) {
            return@Interceptor chain.proceed(req)
        }
        val cleaned = req.newBuilder().apply {
            for (name in req.headers.names()) {
                if (isCredentialHeader(name)) {
                    removeHeader(name)
                }
            }
        }.build()
        chain.proceed(cleaned)
    }

    internal fun stripCredentialHeaders(headers: Map<String, String>): Map<String, String> =
        headers.filterKeys { !isCredentialHeader(it) }

    private fun isSafeHeaderName(name: String): Boolean =
        headerNameRe.matches(name)

    private fun isSafeHeaderValue(value: String): Boolean =
        value.none { it == '\r' || it == '\n' || it == '\u0000' }
}
