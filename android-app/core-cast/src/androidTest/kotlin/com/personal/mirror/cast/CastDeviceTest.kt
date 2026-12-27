package com.personal.mirror.cast

import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Two independent Android processes using production HTTP transport and a simulated player. */
class CastDeviceTest {
    private val args = InstrumentationRegistry.getArguments()

    @Test fun receiver() {
        assumeTrue(args.getString("role") == "receiver")
        val done = CountDownLatch(1)
        val handler = object : TvCastCommandHandler {
            @Volatile var paired = ""
            @Volatile var status = CastPlaybackStatus()
            override fun currentDeviceInfo(isAuthorized: Boolean) =
                CastDeviceInfo("test-tv", "Test TV", "test", CastProtocol.PROTOCOL_VERSION, true, isAuthorized)
            override fun currentStatus() = status
            override fun isTokenValid(token: String) = token.isNotBlank() && token == paired
            override fun registerPairedClient(clientName: String, token: String) { paired = token }
            override fun onPlay(command: CastPlayCommand) {
                status = CastPlaybackStatus(
                    state = CastPlaybackStatus.STATE_PLAYING, sessionId = command.sessionId,
                    ott = command.ott.code, titleId = command.titleId, contentId = command.contentId,
                    title = command.title, positionMs = 42000, durationMs = 120000,
                )
            }
            override fun onControl(command: CastControlCommand) {
                if (command.action == CastControlAction.STOP) done.countDown()
            }
            override fun onSyncToken(request: CastTokenSyncRequest) = Unit
        }
        val server = TvCastServer(handler, 0)
        try {
            val port = server.start()
            InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
                putString("receiver", "$port " + server.currentPin)
            })
            assertTrue(done.await(90, TimeUnit.SECONDS))
            assertTrue(handler.status.sessionId.isNotBlank())
            // Allow the server coroutine to finish its final HTTP response before teardown.
            Thread.sleep(300)
        } finally {
            server.stop()
        }
    }

    @Test fun sender() = runBlocking {
        assumeTrue(args.getString("role") == "sender")
        val client = TvCastClient(OkHttpClient())
        val host = "127.0.0.1"
        val port = args.getString("port")!!.toInt()
        val token = client.pair(host, port, args.getString("pin")!!, "Phone").getOrThrow().token
        val id = newCastSessionId()
        val play = CastPlayCommand(Ott.NF, "1", "Fixture", false, contentId = "1", sessionId = id)
        client.sendPlay(host, port, token, play).getOrThrow()
        val status = client.fetchStatus(host, port, token).getOrThrow()
        assertTrue(status.reportsSession(id))
        assertFalse(status.reportsSession(newCastSessionId()))
        assertEquals(42000L, status.positionMs)
        assertTrue(client.fetchHistory(host, port, token).getOrThrow().isEmpty())
        client.sendControl(host, port, token, CastControlCommand(CastControlAction.STOP)).getOrThrow()
    }
}
