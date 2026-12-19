package com.personal.mirror.data.download

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DownloadHeadersTest {
    private lateinit var originA: MockWebServer
    private lateinit var originB: MockWebServer

    @Before
    fun setUp() {
        originA = MockWebServer().also { it.start() }
        originB = MockWebServer().also { it.start() }
    }

    @After
    fun tearDown() {
        originA.shutdown()
        originB.shutdown()
    }

    @Test
    fun sanitizesInjectionHopByHopAndInvalidHeaders() {
        val headers = DownloadHeaders.sanitize(
            targetUrl = "https://cdn.example.com/hls/master.m3u8",
            referer = "https://fallback.example/",
            userAgent = "DefaultUA",
            extraHeaders = mapOf(
                "Host" to "evil.example",
                "Connection" to "keep-alive",
                "Transfer-Encoding" to "chunked",
                "Accept-Encoding" to "identity",
                "Content-Length" to "999",
                "Range" to "bytes=0-10",
                "Bad\r\nHeader" to "nope",
                "X-Injected" to "ok\r\nEvil: 1",
                "X-Null" to "ab\u0000cd",
                "user-agent" to "OverrideUA",
                "referer" to "https://override.example/",
                "Origin" to "javascript:alert(1)",
                "X-Custom" to "safe-value",
            ),
        )

        assertEquals("OverrideUA", headers["user-agent"])
        assertEquals("https://override.example/", headers["referer"])
        assertEquals("safe-value", headers["X-Custom"])
        assertFalse(headers.keys.any { it.equals("Host", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Connection", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Transfer-Encoding", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Accept-Encoding", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Content-Length", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Range", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("Origin", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("X-Injected", ignoreCase = true) })
        assertFalse(headers.keys.any { it.equals("X-Null", ignoreCase = true) })
        assertEquals(1, headers.keys.count { it.equals("User-Agent", ignoreCase = true) })
        assertEquals(1, headers.keys.count { it.equals("Referer", ignoreCase = true) })
    }

    @Test
    fun omitsBlankOrMalformedRefererAndRejectsUnsafeUrls() {
        val headers = DownloadHeaders.sanitize(
            targetUrl = "https://cdn.example.com/seg.ts",
            referer = "   ",
            userAgent = "AnimeUA",
            extraHeaders = mapOf("Referer" to "file:///etc/passwd"),
        )
        assertFalse(headers.keys.any { it.equals("Referer", ignoreCase = true) })
        assertEquals("AnimeUA", headers["User-Agent"])

        assertFalse(DownloadHeaders.isSafeHttpUrl("file:///sdcard/movie.mp4"))
        assertFalse(DownloadHeaders.isSafeHttpUrl("https://user:pass@cdn.example.com/video.mp4"))
        assertTrue(DownloadHeaders.isSafeHttpUrl("https://cdn.example.com/video.mp4"))
        assertEquals(
            "https://cdn.example.com:443",
            DownloadHeaders.originKey("https://CDN.EXAMPLE.COM:443/path?tok=1"),
        )
    }

    @Test
    fun stripsCredentialHeadersCrossOriginAndKeepsThemSameOrigin() {
        val extra = mapOf(
            "Authorization" to "Bearer secret",
            "Cookie" to "sid=xyz",
            "Proxy-Authorization" to "Basic abc",
            "Referer" to "https://provider.example/",
            "Origin" to "https://provider.example",
        )
        val same = DownloadHeaders.sanitize(
            targetUrl = "https://stream.example.com/seg_01.ts",
            referer = "",
            userAgent = "AnimeUA",
            extraHeaders = extra,
            allowedAuthOrigin = "https://stream.example.com:443",
        )
        assertEquals("Bearer secret", same["Authorization"])
        assertEquals("sid=xyz", same["Cookie"])
        assertEquals("Basic abc", same["Proxy-Authorization"])

        val diffHost = DownloadHeaders.sanitize(
            targetUrl = "https://other.example.com/sub.vtt",
            referer = "",
            userAgent = "AnimeUA",
            extraHeaders = extra,
            allowedAuthOrigin = "https://stream.example.com:443",
        )
        assertNull(diffHost["Authorization"])
        assertNull(diffHost["Cookie"])
        assertNull(diffHost["Proxy-Authorization"])
        assertEquals("https://provider.example/", diffHost["Referer"])
        assertEquals("https://provider.example", diffHost["Origin"])

        val schemeDowngrade = DownloadHeaders.sanitize(
            targetUrl = "http://stream.example.com/seg_01.ts",
            referer = "",
            userAgent = "AnimeUA",
            extraHeaders = extra,
            allowedAuthOrigin = "https://stream.example.com:443",
        )
        assertNull(schemeDowngrade["Authorization"])
        assertNull(schemeDowngrade["Cookie"])
        assertNull(schemeDowngrade["Proxy-Authorization"])

        val diffPort = DownloadHeaders.sanitize(
            targetUrl = "https://stream.example.com:8443/seg_01.ts",
            referer = "",
            userAgent = "AnimeUA",
            extraHeaders = extra,
            allowedAuthOrigin = "https://stream.example.com:443",
        )
        assertNull(diffPort["Authorization"])
        assertNull(diffPort["Cookie"])
    }

    @Test
    fun redirectInterceptorStripsCredentialsOnCrossOriginRedirect() {
        var redirectedRequest: RecordedRequest? = null
        val targetUrl = originB.url("/video.mp4").toString()
        originA.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse().setResponseCode(302).setHeader("Location", targetUrl)
        }
        originB.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                redirectedRequest = request
                return MockResponse().setResponseCode(200).setBody("MP4_BYTES")
            }
        }

        val client = OkHttpClient.Builder()
            .addNetworkInterceptor(DownloadHeaders.sensitiveCredentialRedirectInterceptor())
            .build()
        val reqUrl = originA.url("/start.mp4").toString()
        val req = Request.Builder()
            .url(reqUrl)
            .header("Authorization", "Bearer top-secret")
            .header("Cookie", "session=12345")
            .header("Proxy-Authorization", "Basic pqr")
            .header("Referer", "https://provider.example/")
            .tag(AuthOrigin::class.java, AuthOrigin(DownloadHeaders.originKey(reqUrl)!!))
            .build()

        client.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("MP4_BYTES", resp.body?.string())
        }

        val recorded = redirectedRequest!!
        assertNull(recorded.getHeader("Authorization"))
        assertNull(recorded.getHeader("Cookie"))
        assertNull(recorded.getHeader("Proxy-Authorization"))
        assertEquals("https://provider.example/", recorded.getHeader("Referer"))
    }
}
