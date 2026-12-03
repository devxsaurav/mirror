package com.personal.mirror.cast

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class TvCastProtocolTest {

    private val validTokens = CopyOnWriteArrayList<String>()
    private var lastPlay: CastPlayCommand? = null
    private var lastControl: CastControlCommand? = null
    private var lastTokenSync: CastTokenSyncRequest? = null
    private var status = CastPlaybackStatus(
        state = CastPlaybackStatus.STATE_PLAYING,
        ott = "nf",
        titleId = "81234",
        contentId = "81234",
        title = "Inception",
        positionMs = 42_000L,
        durationMs = 120_000L,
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

            override fun isTokenValid(token: String): Boolean = validTokens.contains(token)

            override fun registerPairedClient(clientName: String, token: String) {
                validTokens.add(token)
            }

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

        // 4. Correct PIN pairs cleanly and rotates PIN
        val paired = client.pair("127.0.0.1", port, initialPin, "Pixel 9").getOrThrow()
        assertTrue(paired.token.length >= 32)
        assertEquals("tv-living-room", paired.deviceId)
        assertNotEquals(initialPin, server.currentPin)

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

        // 7. Control actions round-trip
        val seekCmd = CastControlCommand(action = CastControlAction.SEEK_DELTA, deltaMs = 10_000L)
        client.sendControl("127.0.0.1", port, paired.token, seekCmd).getOrThrow()
        assertEquals(seekCmd, lastControl)

        // 8. Playback status fetch
        val fetchedStatus = client.fetchStatus("127.0.0.1", port, paired.token).getOrThrow()
        assertEquals("Inception", fetchedStatus.title)
        assertEquals(42_000L, fetchedStatus.positionMs)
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
}
