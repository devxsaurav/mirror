package com.personal.mirror.cast

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger

class TvCastProtocolTest {

    private val validTokens = CopyOnWriteArrayList<String>()
    private var lastPlay: CastPlayCommand? = null
    private var lastControl: CastControlCommand? = null
    private var lastTokenSync: CastTokenSyncRequest? = null
    private var pinObservedInRegisterCallback: String? = null
    private var playBlockedReason: String? = null
    private var controlBlockedReason: String? = null
    private var historyItems: List<CastHistoryItem> = listOf(
        CastHistoryItem(
            ott = Ott.NF,
            titleId = "81234",
            title = "Inception",
            isSeries = false,
            poster = "https://img/p.jpg",
            backdrop = "https://img/b.jpg",
            lastContentId = "81234",
            lastSeasonId = "",
            lastSeasonNum = 0,
            lastEpisodeNum = 0,
            lastEpisodeTitle = "",
            positionMs = 45_000L,
            durationMs = 120_000L,
            updatedAt = 1_700_000_500_000L,
        ),
    )
    private var status = CastPlaybackStatus(
        state = CastPlaybackStatus.STATE_PLAYING,
        ott = "nf",
        titleId = "81234",
        contentId = "81234",
        title = "Inception",
        seasonId = "s1",
        seasonNum = 1,
        episodeNum = 2,
        episodeTitle = "Dream",
        positionMs = 42_000L,
        durationMs = 120_000L,
        maxHeight = 720,
        audioTracks = listOf(
            CastTrackItem("0:0", "English", "en", selected = true),
            CastTrackItem("0:1", "Hindi", "hi", selected = false),
        ),
        subtitleTracks = listOf(
            CastTrackItem("sub_en", "English", "en", selected = true),
        ),
        activeSubtitleId = "sub_en",
    )

    private lateinit var server: TvCastServer
    private lateinit var client: TvCastClient
    private var port: Int = 0

    @Before
    fun setUp() {
        val handler = object : TvCastCommandHandler {
            override fun currentDeviceInfo(isAuthorized: Boolean) = CastDeviceInfo(
                deviceId = "tv-living-room",
                deviceName = "Living Room TV",
                appVersion = "0.3.0",
                protocolVersion = CastProtocol.PROTOCOL_VERSION,
                requiresPairing = true,
                paired = isAuthorized,
            )

            override fun currentStatus(): CastPlaybackStatus = status

            override fun currentHistory(): List<CastHistoryItem> = historyItems

            override fun isTokenValid(token: String): Boolean = validTokens.contains(token)

            override fun registerPairedClient(clientName: String, token: String) {
                validTokens.add(token)
                pinObservedInRegisterCallback = server.currentPin
            }

            override fun canAcceptPlay(): String? = playBlockedReason

            override fun canAcceptControl(): String? = controlBlockedReason

            override fun onPlay(command: CastPlayCommand) {
                lastPlay = command
            }

            override fun onControl(command: CastControlCommand) {
                lastControl = command
            }

            override fun onSyncToken(request: CastTokenSyncRequest) {
                lastTokenSync = request
            }
        }

        server = TvCastServer(handler = handler, preferredPort = 0)
        port = server.start()
        client = TvCastClient(OkHttpClient())
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun fullPairingPlayControlStatusAndTokenSyncFlow() = runTest {
        // 1. Public /v1/info reports unpaired before authentication
        val infoBefore = client.fetchInfo("127.0.0.1", port).getOrThrow()
        assertEquals("tv-living-room", infoBefore.deviceId)
        assertEquals("Living Room TV", infoBefore.deviceName)
        assertFalse(infoBefore.paired)

        // 2. Protected endpoints reject unauthorized callers with CastAuthException
        val unauthPlay = client.sendPlay(
            host = "127.0.0.1",
            port = port,
            pairToken = "bogus-token",
            command = CastPlayCommand(
                ott = Ott.NF,
                titleId = "100",
                title = "Movie",
                isSeries = false,
                contentId = "100",
            ),
        )
        assertTrue(unauthPlay.exceptionOrNull() is CastAuthException)

        // 3. Wrong PIN fails with 403
        val initialPin = server.currentPin
        val badPin = if (initialPin == "0000") "9999" else "0000"
        val badPair = client.pair("127.0.0.1", port, badPin, "Pixel 9")
        assertTrue(badPair.exceptionOrNull() is CastApiException)
        assertEquals(403, (badPair.exceptionOrNull() as CastApiException).httpCode)

        // 4. Correct PIN pairs cleanly and rotates PIN BEFORE registerPairedClient callback
        val paired = client.pair("127.0.0.1", port, initialPin, "Pixel 9").getOrThrow()
        assertTrue(paired.token.length >= 32)
        assertEquals("tv-living-room", paired.deviceId)
        assertNotEquals(initialPin, server.currentPin)
        assertEquals(server.currentPin, pinObservedInRegisterCallback)

        // 5. /v1/info with Bearer token now reports paired=true
        val infoAfter = client.fetchInfo("127.0.0.1", port, paired.token).getOrThrow()
        assertTrue(infoAfter.paired)

        // 6. Send play intent with resume timestamp + OTP token
        val playCmd = CastPlayCommand(
            ott = Ott.PV,
            titleId = "0OML6W0QFI45I4D5HK2UTCGGFQ",
            title = "Fallout",
            isSeries = true,
            contentId = "ep_201",
            seasonId = "season_2",
            seasonNum = 2,
            episodeNum = 1,
            episodeTitle = "The End",
            positionMs = 155_000L,
            audioLang = "en",
            subtitleLang = "en",
            userToken = "abc::def::1700000000::ni",
        )
        client.sendPlay("127.0.0.1", port, paired.token, playCmd).getOrThrow()
        assertEquals(playCmd, lastPlay)

        // 7. Control actions round-trip (including seek to 0 and track/quality switches)
        val seekCmd = CastControlCommand(action = CastControlAction.SEEK_DELTA, deltaMs = 10_000L)
        client.sendControl("127.0.0.1", port, paired.token, seekCmd).getOrThrow()
        assertEquals(seekCmd, lastControl)

        val seekZero = CastControlCommand(action = CastControlAction.SEEK, positionMs = 0L)
        client.sendControl("127.0.0.1", port, paired.token, seekZero).getOrThrow()
        assertEquals(seekZero, lastControl)

        val audioCmd = CastControlCommand(action = CastControlAction.SET_AUDIO, value = "0:1")
        client.sendControl("127.0.0.1", port, paired.token, audioCmd).getOrThrow()
        assertEquals(audioCmd, lastControl)

        val subCmd = CastControlCommand(action = CastControlAction.SET_SUBTITLE, value = "sub_en")
        client.sendControl("127.0.0.1", port, paired.token, subCmd).getOrThrow()
        assertEquals(subCmd, lastControl)

        val qualityCmd = CastControlCommand(action = CastControlAction.SET_QUALITY, value = "720")
        client.sendControl("127.0.0.1", port, paired.token, qualityCmd).getOrThrow()
        assertEquals(qualityCmd, lastControl)

        // 8. Playback status fetch including tracks & metadata
        val fetchedStatus = client.fetchStatus("127.0.0.1", port, paired.token).getOrThrow()
        assertEquals("Inception", fetchedStatus.title)
        assertEquals(42_000L, fetchedStatus.positionMs)
        assertEquals(720, fetchedStatus.maxHeight)
        assertEquals(2, fetchedStatus.audioTracks.size)
        assertEquals("sub_en", fetchedStatus.activeSubtitleId)
        assertEquals("Dream", fetchedStatus.episodeTitle)
        assertTrue(fetchedStatus.isActive)

        // 9. Explicit OTP token + API config sync
        val customCfg = ApiConfig(baseUrl = "https://custom.example/newtv")
        client.syncToken("127.0.0.1", port, paired.token, "new::token::1700000100::ni", customCfg).getOrThrow()
        assertNotNull(lastTokenSync)
        assertEquals("new::token::1700000100::ni", lastTokenSync?.userToken)
        assertEquals("https://custom.example/newtv", lastTokenSync?.apiConfig?.baseUrl)
    }

    @Test
    fun pinBruteForceIsRateLimited() = runTest {
        val wrongPin = if (server.currentPin == "1234") "5678" else "1234"
        repeat(5) {
            val res = client.pair("127.0.0.1", port, wrongPin, "Attacker")
            assertEquals(403, (res.exceptionOrNull() as? CastApiException)?.httpCode)
        }
        val locked = client.pair("127.0.0.1", port, server.currentPin, "Attacker")
        assertEquals(429, (locked.exceptionOrNull() as? CastApiException)?.httpCode)
    }

    @Test
    fun backgroundPlayBlockedReturns409Conflict() = runTest {
        val paired = client.pair("127.0.0.1", port, server.currentPin, "Pixel 9").getOrThrow()
        playBlockedReason = "Open Mirror TV on your TV screen first"
        val res = client.sendPlay(
            host = "127.0.0.1",
            port = port,
            pairToken = paired.token,
            command = CastPlayCommand(
                ott = Ott.NF,
                titleId = "100",
                title = "Movie",
                isSeries = false,
                contentId = "100",
            ),
        )
        val err = res.exceptionOrNull() as? CastApiException
        assertNotNull(err)
        assertEquals(409, err?.httpCode)
        assertTrue(err?.message.orEmpty().contains("Open Mirror TV"))
    }

    @Test
    fun formatHostForUrlHandlesIpv4Ipv6AndSchemes() {
        assertEquals("192.168.1.42", TvCastClient.formatHostForUrl("192.168.1.42"))
        assertEquals("192.168.1.42", TvCastClient.formatHostForUrl("http://192.168.1.42/"))
        assertEquals("192.168.1.42", TvCastClient.formatHostForUrl("192.168.1.42:8787"))
        assertEquals("[fe80::1]", TvCastClient.formatHostForUrl("fe80::1%wlan0"))
        assertEquals("[2001:db8::1]", TvCastClient.formatHostForUrl("[2001:db8::1]"))
        assertEquals("http://[fe80::1]:8787/v1/info", TvCastClient.buildUrl("fe80::1%wlan0", 8787, "/v1/info"))

        assertEquals("192.168.1.42" to 8787, TvCastClient.parseHostAndPort("192.168.1.42:8787", 9999))
        assertEquals("192.168.1.42" to 9001, TvCastClient.parseHostAndPort("http://192.168.1.42:9001/", 8787))
        assertEquals("2001:db8::1" to 8787, TvCastClient.parseHostAndPort("[2001:db8::1]:8787", 9999))
        assertEquals("fe80::1" to 8787, TvCastClient.parseHostAndPort("fe80::1%wlan0", 8787))
        assertNull(TvCastClient.parseHostAndPort("192.168.1.42:0", 8787))
        assertNull(TvCastClient.parseHostAndPort("192.168.1.42:70000", 8787))
        assertNull(TvCastClient.parseHostAndPort("192.168.1.42", 0))
    }

    @Test
    fun backgroundControlBlockedReturns409Conflict() = runTest {
        val paired = client.pair("127.0.0.1", port, server.currentPin, "Pixel 9").getOrThrow()
        controlBlockedReason = "Mirror TV player is not active on screen"
        val res = client.sendControl(
            host = "127.0.0.1",
            port = port,
            pairToken = paired.token,
            command = CastControlCommand(action = CastControlAction.PLAY),
        )
        val err = res.exceptionOrNull() as? CastApiException
        assertNotNull(err)
        assertEquals(409, err?.httpCode)
        assertTrue(err?.message.orEmpty().contains("not active"))
    }

    @Test
    fun historyEndpointReturnsTvWatchHistoryWhenAuthorized() = runTest {
        val unauth = client.fetchHistory("127.0.0.1", port, "bogus")
        assertTrue(unauth.exceptionOrNull() is CastAuthException)

        val paired = client.pair("127.0.0.1", port, server.currentPin, "Pixel 9").getOrThrow()
        val fetched = client.fetchHistory("127.0.0.1", port, paired.token).getOrThrow()
        assertEquals(1, fetched.size)
        assertEquals("81234", fetched.first().titleId)
        assertEquals("Inception", fetched.first().title)
        assertEquals(45_000L, fetched.first().positionMs)
        assertEquals(1_700_000_500_000L, fetched.first().updatedAt)
    }

    @Test
    fun crossOriginAndNonJsonPostRequestsAreRejected() {
        val http = OkHttpClient()
        val corsReq = Request.Builder()
            .url("http://127.0.0.1:$port/v1/info")
            .header("Origin", "https://evil.example")
            .get()
            .build()
        http.newCall(corsReq).execute().use { resp ->
            assertEquals(403, resp.code)
        }

        val textPost = Request.Builder()
            .url("http://127.0.0.1:$port/v1/pair")
            .post("""{"pin":"${server.currentPin}"}""".toRequestBody("text/plain".toMediaType()))
            .build()
        http.newCall(textPost).execute().use { resp ->
            assertEquals(415, resp.code)
        }
    }

    @Test
    fun pinGenerationUsesAsciiDigitsRegardlessOfLocale() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("ar-EG"))
            repeat(20) {
                val pin = server.regeneratePin()
                assertEquals(4, pin.length)
                assertTrue("PIN must be ASCII digits: $pin", pin.all { it in '0'..'9' })
            }
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun concurrentPairingWithSamePinAllowsOnlyOneClient() {
        val pin = server.currentPin
        val gate = CountDownLatch(1)
        val done = CountDownLatch(2)
        val successes = AtomicInteger(0)
        val failures = AtomicInteger(0)
        val http = OkHttpClient()

        repeat(2) { idx ->
            Thread {
                try {
                    gate.await()
                    val body = """{"pin":"$pin","clientName":"Phone $idx"}"""
                        .toRequestBody("application/json; charset=utf-8".toMediaType())
                    val req = Request.Builder()
                        .url("http://127.0.0.1:$port/v1/pair")
                        .post(body)
                        .build()
                    http.newCall(req).execute().use { resp ->
                        if (resp.code == 200) successes.incrementAndGet() else failures.incrementAndGet()
                    }
                } finally {
                    done.countDown()
                }
            }.start()
        }
        gate.countDown()
        done.await()
        assertEquals(1, successes.get())
        assertEquals(1, failures.get())
    }

    @Test
    fun lanInterfaceFilterExcludesVpnAndCellularAndPrioritizesWifi() {
        val filtered = TvCastServer.filterAndSortLanCandidates(
            listOf(
                "tun0" to "10.8.0.2",
                "rmnet_data0" to "100.64.12.5",
                "p2p-wlan0-0" to "192.168.49.1",
                "usb0" to "192.168.42.10",
                "wlan0" to "192.168.1.42",
                "eth0" to "10.0.0.15",
            ),
        )
        assertEquals(listOf("192.168.1.42", "10.0.0.15", "192.168.42.10"), filtered)
    }

    @Test
    fun nsdUtf8TruncationRespectsByteLimit() {
        val multiByte = "लिविंग रूम टीवी 📺🔥 Living Room TV Extended Name That Is Way Too Long"
        val truncated = TvNsdAdvertiser.truncateUtf8Bytes(multiByte, 60)
        assertTrue(truncated.toByteArray(Charsets.UTF_8).size <= 60)
        assertTrue(truncated.isNotEmpty())
    }

    @Test
    fun castPairingUriRoundTripForQrAndDeepLinks() {
        val hosts = listOf("192.168.1.42", "10.0.0.15")
        val qrUrl = CastPairingUri.buildQrUrl(
            hosts = hosts,
            port = 8787,
            pin = "4829",
            deviceId = "tv-living-1",
            deviceName = "Living Room & Den TV",
        )
        assertTrue(qrUrl.startsWith("http://192.168.1.42:8787/pair?"))

        val fromQr = CastPairingUri.parse(qrUrl)
        assertNotNull(fromQr)
        assertEquals(hosts, fromQr!!.hosts)
        assertEquals(8787, fromQr.port)
        assertEquals("4829", fromQr.pin)
        assertEquals("Living Room & Den TV", fromQr.deviceName)

        val deepLink = CastPairingUri.buildDeepLink(
            hosts = hosts,
            port = 8787,
            pin = "4829",
            deviceId = "tv-living-1",
            deviceName = "Living Room & Den TV",
        )
        assertTrue(deepLink.startsWith("mirror://pair?"))
        val fromDeep = CastPairingUri.parse(deepLink)
        assertNotNull(fromDeep)
        assertEquals(hosts, fromDeep!!.hosts)
        assertEquals(8787, fromDeep.port)
        assertEquals("4829", fromDeep.pin)
        assertEquals("tv-living-1", fromDeep.deviceId)
        assertEquals("Living Room & Den TV", fromDeep.deviceName)

        val intentUrl = CastPairingUri.buildAndroidIntentUrl(
            hosts = hosts,
            port = 8787,
            pin = "4829",
            deviceId = "tv-living-1",
            deviceName = "Living Room & Den TV",
        )
        assertTrue(intentUrl.startsWith("intent://pair?"))
        assertTrue(intentUrl.endsWith("#Intent;scheme=mirror;package=com.personal.mirror;end"))

        assertNull(CastPairingUri.parse("https://example.com/other"))
        assertNull(CastPairingUri.parse("mirror://other?h=192.168.1.2"))
        assertNull(CastPairingUri.parse("not-a-uri"))
    }

    @Test
    fun pairBridgeEndpointServesHtmlIntentRedirect() {
        val http = OkHttpClient()
        val req = Request.Builder()
            .url("http://127.0.0.1:$port/pair?pin=${server.currentPin}&alt=10.0.0.5")
            .get()
            .build()
        http.newCall(req).execute().use { resp ->
            assertEquals(200, resp.code)
            assertEquals("no-store", resp.header("Cache-Control"))
            val contentType = resp.header("Content-Type").orEmpty()
            assertTrue(contentType.startsWith("text/html"))
            val html = resp.body?.string().orEmpty()
            assertTrue(html.contains("Living Room TV"))
            assertTrue(html.contains("intent://pair?"))
            assertTrue(html.contains("pin=${server.currentPin}"))
            assertTrue(html.contains("#Intent;scheme=mirror;package=com.personal.mirror;end"))
            assertTrue(html.contains("getElementById(\"openBtn\")"))
            assertFalse(html.substringAfter("<script>").contains("&amp;"))
        }
    }

    @Test
    fun udpDiscoveryResponderRepliesToProbe() {
        val freePort = DatagramSocket(0).use { it.localPort }
        val responder = TvUdpDiscoveryResponder(
            infoProvider = { Triple("tv-udp-1", "Bedroom TV", 8787) },
            udpPort = freePort,
        )
        responder.start()
        try {
            // Brief yield for listener coroutine startup
            Thread.sleep(80)
            DatagramSocket().use { probeSock ->
                probeSock.soTimeout = 2_000
                val payload = CastProtocol.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                probeSock.send(DatagramPacket(payload, payload.size, InetAddress.getByName("127.0.0.1"), freePort))

                val buf = ByteArray(512)
                val reply = DatagramPacket(buf, buf.size)
                probeSock.receive(reply)
                val json = JSONObject(String(reply.data, reply.offset, reply.length, Charsets.UTF_8))
                assertEquals("tv-udp-1", json.getString("id"))
                assertEquals("Bedroom TV", json.getString("name"))
                assertEquals(8787, json.getInt("port"))
                assertEquals(CastProtocol.PROTOCOL_VERSION, json.getInt("v"))
            }
        } finally {
            responder.stop()
        }
    }

    @Test
    fun lanSubnetScannerGenerates253CandidateHostsExcludingSelf() {
        val hosts = LanSubnetScanner.candidateHostsForLocalIp("192.168.1.42")
        assertEquals(253, hosts.size)
        assertFalse(hosts.contains("192.168.1.42"))
        assertFalse(hosts.contains("192.168.1.0"))
        assertFalse(hosts.contains("192.168.1.255"))
        assertTrue(hosts.contains("192.168.1.1"))
        assertTrue(hosts.contains("192.168.1.254"))

        assertTrue(LanSubnetScanner.candidateHostsForLocalIp("not-an-ip").isEmpty())
        assertTrue(LanSubnetScanner.candidateHostsForLocalIp("999.1.1.1").isEmpty())
    }
}
