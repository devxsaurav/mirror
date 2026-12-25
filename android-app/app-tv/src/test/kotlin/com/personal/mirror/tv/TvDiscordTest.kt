package com.personal.mirror.tv

import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.tv.discord.DiscordActivity
import com.personal.mirror.tv.discord.DiscordAuth
import com.personal.mirror.tv.discord.DiscordAuthException
import kotlinx.coroutines.runBlocking
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TvDiscordTest {
    private val playing = CastPlaybackStatus(
        state = CastPlaybackStatus.STATE_PLAYING,
        ott = "nf",
        contentId = "hidden-id",
        title = "A Series",
        isSeries = true,
        seasonNum = 2,
        episodeNum = 3,
        episodeTitle = "Surprise",
        positionMs = 120_000L,
        durationMs = 900_000L,
        poster = "https://imgcdn.kim/poster/341/1.jpg",
    )

    private fun activity(s: CastPlaybackStatus, spoilerFree: Boolean = false, now: Long = 1_000_000L) =
        DiscordActivity.from(s, spoilerFree, now)

    @Test
    fun showsTitleEpisodeAndProgress() {
        val a = activity(playing)!!
        assertEquals("A Series", a.details)
        assertEquals("S2 E3 · Surprise", a.state)
        assertEquals(880_000L, a.startMs)
        assertEquals(1_780_000L, a.endMs)
        assertEquals(playing.poster, a.image)
        assertEquals(listOf("Find on TMDB", "Get Mirror"), a.buttons.map { it.first })
        assertFalse(a.toString().contains("hidden-id"))
        assertEquals("S2 E3", activity(playing, spoilerFree = true)!!.state)
    }

    @Test
    fun pausedHasNoTimerAndIdleShowsNothing() {
        val paused = activity(playing.copy(state = CastPlaybackStatus.STATE_PAUSED))!!
        assertEquals("Paused · S2 E3 · Surprise", paused.state)
        assertEquals(0L, paused.endMs)
        assertNull(activity(CastPlaybackStatus()))
        assertNull(activity(playing.copy(state = CastPlaybackStatus.STATE_ERROR)))
        assertNull(activity(playing.copy(title = "  ")))
    }

    @Test
    fun resendsOnSeekButNotOnClockJitter() {
        val first = activity(playing)
        assertTrue(activity(playing.copy(positionMs = 130_800L), now = 1_010_000L)!!.sameAs(first))
        assertFalse(activity(playing.copy(positionMs = 400_000L), now = 1_010_000L)!!.sameAs(first))
        assertFalse(activity(playing.copy(episodeNum = 4))!!.sameAs(first))
    }

    @Test
    fun neverSendsPrivateOrSignedImageAddresses() {
        for (poster in listOf(
            "http://192.168.1.4:8787/poster.jpg",
            "https://imgcdn.kim/poster/1.jpg?token=secret",
            "https://imgcdn.kim@evil.example/poster.jpg",
            "https://evil.example/1.jpg",
            "https://imgcdn.kim/newtv/a.m3u8",
            "",
        )) {
            assertEquals(DiscordActivity.MIRROR_IMAGE, activity(playing.copy(poster = poster))!!.image)
        }
    }

    @Test
    fun longTitlesAreCutOnWholeCharacters() {
        val a = activity(playing.copy(title = "🎬".repeat(200)))!!
        assertEquals(128, a.details.codePointCount(0, a.details.length))
        assertEquals(listOf("Get Mirror"), a.buttons.map { it.first })
    }

    /** Answers each request with the next (status, body) pair and keeps the forms it was sent. */
    private fun auth(sent: MutableList<Map<String, String>>, vararg replies: Pair<Int, String>): DiscordAuth {
        val queue = ArrayDeque(replies.toList())
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val form = chain.request().body as FormBody
            sent += (0 until form.size).associate { form.name(it) to form.value(it) }
            val (code, body) = queue.removeFirst()
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
                .body(body.toResponseBody("application/json".toMediaType())).build()
        }.build()
        return DiscordAuth(http, "42", now = { 0L })
    }

    private val codeJson = """{"device_code":"d","user_code":"ABCD-EFGH",
        "verification_uri":"https://discord.com/activate","expires_in":300,"interval":1}"""

    @Test
    fun waitsThroughPendingAndServerErrorsUntilApproved() = runBlocking {
        val sent = mutableListOf<Map<String, String>>()
        val auth = auth(
            sent,
            200 to codeJson,
            400 to """{"error":"authorization_pending"}""",
            502 to "bad gateway",
            200 to """{"access_token":"a","refresh_token":"r","expires_in":600}""",
        )
        val code = auth.requestCode()
        assertEquals("ABCD-EFGH", code.userCode)
        assertEquals("https://discord.com/activate", code.qrUrl)
        val tokens = auth.awaitApproval(code)
        assertEquals("a", tokens.access)
        assertEquals("r", tokens.refresh)
        assertEquals(600_000L, tokens.expiresAtMs)
        assertEquals("openid sdk.social_layer_presence", sent.first()["scope"])
        assertTrue(sent.all { it["client_id"] == "42" && "client_secret" !in it })
    }

    @Test
    fun stopsWhenTheViewerDeclines() = runBlocking {
        val auth = auth(mutableListOf(), 200 to codeJson, 400 to """{"error":"access_denied"}""")
        try {
            auth.awaitApproval(auth.requestCode())
            fail("expected a refusal")
        } catch (e: DiscordAuthException) {
            assertEquals("access_denied", e.code)
        }
    }
}
