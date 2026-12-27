package com.personal.mirror.data.local

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** A dedicated client keeps provider credentials, cookies and private hosts out of previews. */
object ProfileImages {
    private const val LIMIT = 4 * 1024 * 1024
    private const val INVALID = "Choose a static JPEG, PNG or WebP up to 4 MB and 4096 × 4096."
    private const val NETWORK = "Use a public HTTPS image link without credentials."

    internal fun isPublic(ip: InetAddress): Boolean {
        val octets = ip.address.map { it.toInt() and 255 }
        val (a, b, c, d) = octets
        if (octets.size == 16) {
            return a in 32..63 && !(a == 32 && (b == 2 ||
                b == 1 && (c < 2 || c == 13 && d == 184))) && !(a == 63 && b == 255)
        }
        return when (a) {
            0, 10, 127, in 224..255 -> false
            100 -> b !in 64..127
            169 -> b != 254
            172 -> b !in 16..31
            192 -> b != 0 && b != 168 && !(b == 88 && c == 99)
            198 -> b !in 18..19 && !(b == 51 && c == 100)
            203 -> b != 0 || c != 113
            else -> true
        }
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .callTimeout(5, TimeUnit.SECONDS)
            .dns(object : okhttp3.Dns {
                override fun lookup(hostname: String): List<InetAddress> =
                    InetAddress.getAllByName(hostname).toList().also {
                        if (it.isEmpty() || !it.all(::isPublic)) throw UnknownHostException(NETWORK)
                    }
            })
            .build()
    }

    suspend fun preview(url: String): String = withTimeout(12_000L) {
        withContext(Dispatchers.IO) {
            try {
                thumbnail(fetch(url))
            } catch (_: IOException) {
                throw IOException("Could not load image. Check the link or choose a preset.")
            }
        }
    }

    private suspend fun fetch(input: String): ByteArray {
        var url = requireNotNull(input.trim().toHttpUrlOrNull()) { NETWORK }
        repeat(4) {
            // OkHttp bypasses custom DNS for IP literals. Accept domain names only.
            require(url.isHttps && url.username.isEmpty() && url.password.isEmpty() &&
                ':' !in url.host && url.host.any { it in 'a'..'z' }) { NETWORK }
            kotlinx.coroutines.currentCoroutineContext()[kotlinx.coroutines.Job]?.ensureActive()
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (response.isRedirect) {
                    url = requireNotNull(response.header("Location")?.let { url.resolve(it) }) { NETWORK }
                } else {
                    if (!response.isSuccessful) throw IOException()
                    val source = requireNotNull(response.body).source()
                    require(!source.request(LIMIT + 1L)) { INVALID }
                    return source.readByteArray()
                }
            }
        }
        throw IOException()
    }

    private fun thumbnail(bytes: ByteArray): String {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        require(options.outWidth in 1..4096 && options.outHeight in 1..4096) { INVALID }
        when (options.outMimeType) {
            "image/png" -> require(!bytes.toString(Charsets.ISO_8859_1).contains("acTL")) { INVALID }
            "image/webp" -> require(!bytes.toString(Charsets.ISO_8859_1).contains("ANIM")) { INVALID }
            "image/jpeg" -> Unit
            else -> error(INVALID)
        }
        options.inJustDecodeBounds = false
        while (maxOf(options.outWidth, options.outHeight) / options.inSampleSize.coerceAtLeast(1) > 1024) {
            options.inSampleSize = options.inSampleSize.coerceAtLeast(1) * 2
        }
        val bitmap = requireNotNull(BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)) { INVALID }
        val side = minOf(bitmap.width, bitmap.height)
        val square = Bitmap.createBitmap(bitmap, (bitmap.width - side) / 2, (bitmap.height - side) / 2, side, side)
        val output = ByteArrayOutputStream()
        check(Bitmap.createScaledBitmap(square, 192, 192, true).compress(Bitmap.CompressFormat.JPEG, 86, output))
        return "data:image/jpeg;base64," + Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
    }
}
