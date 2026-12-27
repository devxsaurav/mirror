package com.personal.mirror.data.anime

import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.NetMirrorException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class AnimeHttpResponse(
    val code: Int,
    val body: String,
    val cookies: Map<String, String> = emptyMap(),
    val reuseMs: Long = 0,
)

/**
 * Bounded, cancellation-aware HTTP helper for keyless anime metadata and stream providers.
 * Enforces an 8 MiB response size cap and performs one bounded retry on transient GET errors
 * (never retrying 4xx responses or cancelled coroutines).
 */
class AnimeHttpClient(
    private val baseClient: OkHttpClient,
) {
    private val getClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .writeTimeout(8, TimeUnit.SECONDS)
        .build()

    private val postClient: OkHttpClient = baseClient.newBuilder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun getText(
        url: String,
        headers: Map<String, String> = emptyMap(),
        retryTransient: Boolean = true,
    ): String = request(
        method = "GET",
        url = url,
        body = null,
        contentType = null,
        headers = headers,
        retryTransient = retryTransient,
    ).body

    suspend fun getResponse(
        url: String,
        headers: Map<String, String> = emptyMap(),
        retryTransient: Boolean = false,
    ): AnimeHttpResponse = request(
        method = "GET",
        url = url,
        body = null,
        contentType = null,
        headers = headers,
        retryTransient = retryTransient,
    )

    suspend fun postJson(
        url: String,
        jsonBody: String,
        headers: Map<String, String> = emptyMap(),
    ): String = request(
        method = "POST",
        url = url,
        body = jsonBody,
        contentType = "application/json; charset=utf-8",
        headers = headers,
        retryTransient = false,
    ).body

    suspend fun postForm(
        url: String,
        formBody: String,
        referer: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): String {
        val merged = linkedMapOf(
            "Accept" to "application/json, text/plain, */*",
            "X-Requested-With" to "XMLHttpRequest",
            "Origin" to referer.trimEnd('/'),
            "Referer" to referer,
        )
        merged.putAll(extraHeaders)
        return request(
            method = "POST",
            url = url,
            body = formBody,
            contentType = "application/x-www-form-urlencoded; charset=UTF-8",
            headers = merged,
            retryTransient = false,
        ).body
    }

    suspend fun requestRaw(
        method: String,
        url: String,
        body: String? = null,
        contentType: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): AnimeHttpResponse = executeOnce(
        method = method,
        url = url,
        body = body,
        contentType = contentType,
        headers = headers,
        throwOnErrorStatus = false,
    )

    private suspend fun request(
        method: String,
        url: String,
        body: String?,
        contentType: String?,
        headers: Map<String, String>,
        retryTransient: Boolean,
    ): AnimeHttpResponse {
        try {
            return executeOnce(method, url, body, contentType, headers, throwOnErrorStatus = true)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: NetMirrorException.Upstream) {
            if (!retryTransient || method != "GET" || e.statusCode in 400..499) throw e
            return executeOnce(method, url, body, contentType, headers, throwOnErrorStatus = true)
        } catch (e: IOException) {
            if (!retryTransient || method != "GET") throw e
            return executeOnce(method, url, body, contentType, headers, throwOnErrorStatus = true)
        }
    }

    private suspend fun executeOnce(
        method: String,
        url: String,
        body: String?,
        contentType: String?,
        headers: Map<String, String>,
        throwOnErrorStatus: Boolean,
    ): AnimeHttpResponse = withContext(Dispatchers.IO) {
        val builder = Request.Builder()
            .url(url)
            .header("User-Agent", AnimeConfig.BROWSER_USER_AGENT)
        for ((k, v) in headers) {
            if (v.isNotEmpty()) builder.header(k, v)
        }
        val reqBody = body?.toRequestBody(contentType?.toMediaType())
        when (method.uppercase(Locale.US)) {
            "POST" -> builder.post(reqBody ?: "".toRequestBody(contentType?.toMediaType()))
            else -> builder.get()
        }
        val client = if (method.equals("GET", ignoreCase = true)) getClient else postClient
        val call = client.newCall(builder.build())
        call.awaitResponse().use { resp ->
            val code = resp.code
            val cookies = LinkedHashMap<String, String>()
            for (rawCookie in resp.headers("Set-Cookie")) {
                val pair = rawCookie.substringBefore(';').trim()
                val eq = pair.indexOf('=')
                if (eq > 0) {
                    cookies[pair.substring(0, eq).trim()] = pair.substring(eq + 1).trim()
                }
            }
            if (throwOnErrorStatus && (code < 200 || code >= 300)) {
                throw NetMirrorException.Upstream(code, "Upstream HTTP $code")
            }
            val text = readBoundedBody(resp)
            // Replaying a redirected master against its original URL would break relative URIs.
            val cc = resp.cacheControl
            val reusable = code == 200 && resp.priorResponse == null && resp.header("Set-Cookie") == null &&
                resp.header("Vary") == null && !cc.noStore && !cc.noCache && !cc.isPrivate
            val lifetime = if (!reusable) 0L else {
                val age = resp.header("Age")?.toLongOrNull()?.coerceAtLeast(0) ?: 0L
                val ttl = cc.maxAgeSeconds.takeIf { it >= 0 }?.toLong() ?: 30L
                (ttl - age).coerceIn(0L, 30L) * 1000
            }
            AnimeHttpResponse(code = code, body = text, cookies = cookies, reuseMs = lifetime)
        }
    }

    private fun readBoundedBody(resp: Response): String {
        val body = resp.body ?: return ""
        val input = body.byteStream()
        val out = ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > MAX_RESPONSE_BYTES) {
                throw IOException("Upstream response exceeded ${MAX_RESPONSE_BYTES / (1024 * 1024)} MiB limit")
            }
            out.write(buf, 0, n)
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val MAX_RESPONSE_BYTES = 8 * 1024 * 1024 // 8 MiB
    }
}

private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(
        object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (cont.isActive) {
                    cont.resume(response)
                } else {
                    response.close()
                }
            }
        },
    )
}

internal object AnimeParsing {
    private val htmlTagRe = Regex("<[^>]*>")
    private val htmlEntityRe = Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[a-zA-Z]+);")
    private val hlsInHtmlRe = Regex("""["'](https?://[^"'\s]+\.m3u8[^"'\s]*)["']""", RegexOption.IGNORE_CASE)
    private val nonWordRe = Regex("""[^\p{L}\p{N}\s]+""")
    private val wordRunsRe = Regex("""[\p{L}\p{N}]+""")
    private val escapedU26Re = Regex("""\\u0026""")
    private val escapedQuoteRe = Regex("""\\"""")

    fun endpoint(base: String, path: String): String =
        base.trimEnd('/') + if (path.startsWith("/")) path else "/$path"

    fun validHttpUrl(raw: String?): Boolean {
        if (raw.isNullOrBlank()) return false
        val parsed = raw.trim().toHttpUrlOrNull() ?: return false
        return (parsed.scheme == "https" || parsed.scheme == "http") &&
            parsed.host.isNotBlank() &&
            parsed.username.isEmpty() &&
            parsed.password.isEmpty()
    }

    fun originOf(raw: String): String {
        val parsed = raw.trim().toHttpUrlOrNull() ?: return ""
        val defaultPort = (parsed.scheme == "https" && parsed.port == 443) ||
            (parsed.scheme == "http" && parsed.port == 80)
        val hostPort = if (defaultPort) parsed.host else "${parsed.host}:${parsed.port}"
        return "${parsed.scheme}://$hostPort/"
    }

    fun originWithoutSlash(raw: String): String = originOf(raw).trimEnd('/')

    fun absoluteUrl(base: String, raw: String): String {
        val cleaned = unescapeHtml(raw.replace("""\/""", "/")).trim()
        if (cleaned.isEmpty()) return ""
        if (cleaned.startsWith("http://", ignoreCase = true) || cleaned.startsWith("https://", ignoreCase = true)) {
            return cleaned
        }
        return runCatching { URI(base).resolve(cleaned).toString() }.getOrDefault("")
    }

    fun urlEncode(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun urlDecode(value: String): String = runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    fun pathSegmentEncode(segment: String): String =
        urlEncode(segment).replace("+", "%20")

    fun unescapeHtml(input: String): String {
        if (!input.contains('&')) return input
        return htmlEntityRe.replace(input) { m ->
            val token = m.groupValues[1]
            when {
                token.startsWith("#x", ignoreCase = true) -> {
                    val cp = token.substring(2).toIntOrNull(16)
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
                }
                token.startsWith("#") -> {
                    val cp = token.substring(1).toIntOrNull()
                    if (cp != null && Character.isValidCodePoint(cp)) String(Character.toChars(cp)) else m.value
                }
                else -> when (token.lowercase(Locale.US)) {
                    "amp" -> "&"
                    "lt" -> "<"
                    "gt" -> ">"
                    "quot" -> "\""
                    "apos" -> "'"
                    "nbsp" -> " "
                    else -> m.value
                }
            }
        }
    }

    fun plain(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        return unescapeHtml(htmlTagRe.replace(raw, " ")).trim()
    }

    /**
     * Normalizes titles while preserving `?` and `!` so distinct seasons such as
     * `Kaguya-sama?` and `K-On!!` are never conflated.
     */
    fun normalized(raw: String?): String {
        val text = plain(raw)
        if (text.isEmpty()) return ""
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            i += Character.charCount(cp)
            when (cp) {
                '？'.code -> sb.append('?')
                '！'.code -> sb.append('!')
                '?'.code, '!'.code -> sb.appendCodePoint(cp)
                else -> if (Character.isLetter(cp) || Character.isDigit(cp)) {
                    sb.appendCodePoint(Character.toLowerCase(cp))
                }
            }
        }
        return sb.toString()
    }

    fun matches(media: AnimeMedia, vararg names: String): Boolean {
        val mediaNorms = media.allTitles().map { normalized(it) }.filter { it.isNotEmpty() }
        if (mediaNorms.isEmpty()) return false
        for (candidate in names) {
            val norm = normalized(candidate)
            if (norm.isNotEmpty() && norm in mediaNorms) return true
        }
        return false
    }

    data class TitleCandidate(val id: String, val titles: List<String>)

    fun uniqueMatch(media: AnimeMedia, candidates: List<TitleCandidate>): String {
        var found = ""
        for (c in candidates) {
            if (c.id.isNotEmpty() && matches(media, *c.titles.toTypedArray())) {
                if (found.isNotEmpty() && found != c.id) {
                    throw NetMirrorException.SourceUnavailable("Ambiguous anime title match")
                }
                found = c.id
            }
        }
        if (found.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("No exact anime title match")
        }
        return found
    }

    fun diceScore(titles: List<String>, candidate: String): Double {
        var best = 0.0
        val b = normalized(candidate)
        if (b.isEmpty()) return 0.0
        for (title in titles) {
            val a = normalized(title)
            if (a == b) return 1.0
            if (a.length < 2 || b.length < 2) continue
            val pairs = HashMap<String, Int>()
            for (i in 0 until a.length - 1) {
                val bi = a.substring(i, i + 2)
                pairs[bi] = (pairs[bi] ?: 0) + 1
            }
            var hits = 0
            for (i in 0 until b.length - 1) {
                val bi = b.substring(i, i + 2)
                val count = pairs[bi] ?: 0
                if (count > 0) {
                    hits++
                    pairs[bi] = count - 1
                }
            }
            val score = (2.0 * hits) / (a.length + b.length - 2).toDouble()
            if (score > best) best = score
        }
        return best
    }

    fun normalizeQuerySpaces(raw: String): String =
        nonWordRe.replace(raw, " ").trim()

    fun normalizeQueryWordRuns(raw: String): String =
        wordRunsRe.replace(raw.lowercase(Locale.US), " ")

    fun attr(tag: String, name: String): String {
        val re = Regex("""(?:^|\s)${Regex.escape(name)}\s*=\s*["']([^"']*)["']""", RegexOption.IGNORE_CASE)
        val m = re.find(tag) ?: return ""
        return unescapeHtml(m.groupValues[1])
    }

    fun capture(pattern: String, body: String, options: Set<RegexOption> = emptySet()): String {
        val m = Regex(pattern, options).find(body) ?: return ""
        return if (m.groupValues.size > 1) m.groupValues[1] else ""
    }

    fun hlsFromHtml(page: String): String {
        val unescapedSlash = page.replace("""\/""", "/")
        val m = hlsInHtmlRe.find(unescapedSlash) ?: return ""
        return unescapeHtml(m.groupValues[1])
    }

    fun isHlsUrl(raw: String): Boolean {
        if (!validHttpUrl(raw)) return false
        val path = raw.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.US).orEmpty()
        return path.endsWith(".m3u8")
    }

    fun isMp4Url(raw: String): Boolean {
        if (!validHttpUrl(raw)) return false
        val path = raw.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.US).orEmpty()
        return path.endsWith(".mp4")
    }

    fun streamMime(kind: String, raw: String): String {
        when (kind.lowercase(Locale.US)) {
            "hls", "m3u8" -> return MIME_HLS
            "mp4" -> return MIME_MP4
            "embed" -> return ""
        }
        val path = raw.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.US).orEmpty()
        if (path.endsWith(".m3u8")) return MIME_HLS
        if (path.endsWith(".mp4")) return MIME_MP4
        return ""
    }

    fun subtitleMime(format: String): String = when (format.lowercase(Locale.US)) {
        "srt" -> "application/x-subrip"
        "ass", "ssa" -> "text/x-ssa"
        else -> "text/vtt"
    }

    fun subtitleMimeFromUrl(raw: String): String {
        val path = raw.toHttpUrlOrNull()?.encodedPath.orEmpty()
        val dot = path.lastIndexOf('.')
        val ext = if (dot >= 0 && dot + 1 < path.length) path.substring(dot + 1) else ""
        return subtitleMime(ext)
    }

    fun languageCode(label: String): String {
        val first = label.trim().split(Regex("\\s+")).firstOrNull()?.lowercase(Locale.US).orEmpty()
        if (first.isEmpty()) return ""
        if (first == "english") return "en"
        return if (first.length > 2) first.substring(0, 2) else first
    }

    fun audioFromName(name: String): String =
        if (name.lowercase(Locale.US).contains("dub")) AnimeCanonicalId.AUDIO_DUB else AnimeCanonicalId.AUDIO_SUB

    fun metaContent(page: String, name: String): String {
        val re = Regex("""<meta\b[^>]*>""", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))
        for (m in re.findAll(page)) {
            val tag = m.value
            if (attr(tag, "name").equals(name, ignoreCase = true)) {
                return attr(tag, "content")
            }
        }
        return ""
    }

    /**
     * Decodes a JS `JSON.parse('...')` string literal (used by Laravel/Blade templates) without
     * executing scripts.
     */
    fun decodeJsonParseArgument(page: String, prefixRegex: String): String {
        val unescapedPage = unescapeHtml(page)
        val re = Regex(
            """${prefixRegex}JSON\.parse\('((?:[^'\\]|\\.)*)'\)""",
            setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
        )
        val raw = re.find(unescapedPage)?.groupValues?.getOrNull(1).orEmpty()
        if (raw.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("Missing embedded JSON payload")
        }
        val fixedSingle = raw.replace("""\'""", "'")
        val asJsonString = "\"" + fixedSingle.replace("\"", """\"""") + "\""
        // Decode JSON string escapes via JSONArray wrapper.
        return JSONArray("[$asJsonString]").getString(0)
    }

    fun parseEmbeddedObject(input: String, prefixRegex: String): String? {
        val loc = Regex(prefixRegex).find(input) ?: return null
        var start = loc.range.last + 1
        while (start < input.length && input[start] != '{' && input[start] != '[') {
            start++
        }
        if (start >= input.length) return null
        val open = input[start]
        val close = if (open == '[') ']' else '}'
        var depth = 0
        var quote = '\u0000'
        var escaped = false
        for (i in start until input.length) {
            val ch = input[i]
            if (quote != '\u0000') {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == quote) {
                    quote = '\u0000'
                }
                continue
            }
            when (ch) {
                '"', '\'' -> quote = ch
                open -> depth++
                close -> {
                    depth--
                    if (depth == 0) {
                        var candidate = input.substring(start, i + 1)
                        candidate = escapedU26Re.replace(candidate, "&")
                        candidate = escapedQuoteRe.replace(candidate, "\"")
                        return candidate
                    }
                }
            }
        }
        return null
    }

    fun parseSubtitlesJsonArray(arr: JSONArray?): List<ExternalSubtitleSpec> {
        if (arr == null) return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val s = arr.optJSONObject(i) ?: continue
                val url = s.optString("url").ifBlank { s.optString("src") }.ifBlank { s.optString("file") }
                if (!validHttpUrl(url)) continue
                val lang = s.optString("language")
                    .ifBlank { s.optString("srclang") }
                    .ifBlank { s.optString("lang") }
                var format = s.optString("format")
                if (format.isBlank()) {
                    val path = url.toHttpUrlOrNull()?.encodedPath?.lowercase(Locale.US).orEmpty()
                    for (ext in listOf("srt", "ass", "ssa")) {
                        if (path.endsWith(".$ext")) {
                            format = ext
                            break
                        }
                    }
                }
                add(
                    ExternalSubtitleSpec(
                        url = url,
                        label = s.optString("label"),
                        language = lang,
                        mimeType = subtitleMime(format),
                        isDefault = s.optBoolean("default", false),
                    ),
                )
            }
        }
    }

    /** Pure-Kotlin RFC 4648 Base64 decoder (works identically on Android API 24+ and JVM tests). */
    fun base64DecodeBytes(raw: String): ByteArray? {
        val clean = raw.filterNot { it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        val out = ByteArrayOutputStream((clean.length * 3) / 4)
        var acc = 0
        var bits = 0
        for (ch in clean) {
            if (ch == '=') break
            val v = when (ch) {
                in 'A'..'Z' -> ch - 'A'
                in 'a'..'z' -> ch - 'a' + 26
                in '0'..'9' -> ch - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> return null
            }
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc ushr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    fun base64DecodeString(raw: String): String? =
        base64DecodeBytes(raw)?.toString(Charsets.UTF_8)

    fun decodeUrlFragmentHls(raw: String): String {
        val idx = raw.indexOf('#')
        if (idx < 0 || idx + 1 >= raw.length) return ""
        val decoded = base64DecodeString(raw.substring(idx + 1)) ?: return ""
        return if (isHlsUrl(decoded)) decoded else ""
    }

    fun firstValidHttpUrl(vararg candidates: String?): String {
        for (candidate in candidates) {
            val trimmed = candidate?.trim().orEmpty()
            if (validHttpUrl(trimmed)) return trimmed
        }
        return ""
    }

    fun looseString(obj: JSONObject, key: String): String {
        if (!obj.has(key) || obj.isNull(key)) return ""
        val v = obj.opt(key) ?: return ""
        if (v === JSONObject.NULL) return ""
        return v.toString().trim()
    }

    const val MIME_HLS = "application/x-mpegURL"
    const val MIME_MP4 = "video/mp4"
}
