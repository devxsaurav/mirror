package com.personal.mirror.data.vegaplay

import android.content.Context
import android.content.Intent
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.MirrorDatabase
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.playRequest
import com.personal.mirror.data.vegaplay.VegaPlaySession.Companion.putPlayRequest
import com.personal.mirror.player.PlayRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VegaPlayerTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun embedAddressCarriesTheViewersChoices() {
        assertEquals(
            "https://vegaplay.im/series/tt5753856/s-02/ep-03?poster=0&controls=0&meta=0&t=61&lang=hi&sub=off",
            VegaPlayUrls.embed("tt5753856:2:3", 61_900, controls = false, audioLang = "hi", subtitleLang = "off"),
        )
        assertEquals("https://vegaplay.im/tt5442430?poster=0", VegaPlayUrls.embed("tt5442430", 0, true, "", ""))
        assertNull(VegaPlayUrls.embed("https://evil.test", 0, true, "", ""))
    }

    @Test
    fun skipsOnlyWhatThePlayerDoesNotNeed() {
        assertTrue(VegaPlayUrls.isWasted("www.googletagmanager.com", "/gtag/js"))
        assertTrue(VegaPlayUrls.isWasted("image.tmdb.org", "/t/p/original/a.jpg"))
        assertFalse(VegaPlayUrls.isWasted("image.tmdb.org", "/t/p/w300/a.jpg"))
        assertFalse(VegaPlayUrls.isWasted("vegaplay.im", "/assets/min/js/player.js"))
    }

    @Test
    fun loadsALockedDownPlayerAndClearsTheSessionAfterwards() {
        val player = VegaPlayer(context, siteControls = false)
        assertFalse(player.load("not-a-title"))
        assertTrue(player.load("tt5442430"))
        val web = player.getChildAt(0) as WebView
        assertTrue("vegaplay.im/tt5442430" in shadowOf(web).lastLoadDataWithBaseURL.data.replace("\\/", "/"))
        assertFalse(web.settings.allowFileAccess)
        assertFalse(web.settings.allowContentAccess)
        assertFalse(web.settings.mediaPlaybackRequiresUserGesture)
        assertEquals(WebSettings.MIXED_CONTENT_NEVER_ALLOW, web.settings.mixedContentMode)

        val cookies = CookieManager.getInstance()
        cookies.setCookie(VegaPlayUrls.HOME, "session=1")
        player.release()
        assertNull(cookies.getCookie(VegaPlayUrls.HOME))
        assertEquals(0, player.childCount)
    }

    @Test
    fun readsThePlayersState() {
        val state = VegaPlayerState.parse(
            """{"started":true,"paused":false,"time":12.5,"duration":3248,"buffered":40,"season":1,"episode":2,
            "autoNext":true,"error":"","tracks":{"autoQuality":false,
            "audio":[{"index":0,"lang":"hi","name":"Hindi","active":true},{"index":1,"lang":"en","name":""}],
            "subtitles":[],"qualities":[{"index":3,"label":"1080p","active":true}]}}""",
        )!!
        assertEquals(12_500L, state.positionMs)
        assertEquals(3_248_000L, state.durationMs)
        assertEquals(listOf("Hindi", "EN"), state.audio.map { it.label })
        assertEquals(VegaTrack(3, "1080p", true), state.qualities.single())
        assertFalse(state.autoQuality)
        assertTrue(state.autoNext)
        listOf(null, "null", "{}", "nonsense").forEach { assertNull(VegaPlayerState.parse(it)) }
    }

    private fun episode(n: Int) = EpisodeItem("tt5753856:1:$n", n, "Title $n", "", "", "still$n")

    private val request = PlayRequest(
        ott = Ott.VEGA, titleId = "tt5753856", title = "Dark", isSeries = true, poster = "p", backdrop = "b",
        contentId = "tt5753856:1:1", seasonId = "tt5753856:1", seasonNum = 1, episodeNum = 1,
        episodeTitle = "Title 1", stillUrl = "still1", startPositionMs = 5_000, queue = listOf(episode(1), episode(2)),
    )

    @Test
    fun requestsSurviveTheIntentAndForeignOnesDoNot() {
        assertEquals(request.copy(queue = emptyList()), Intent().putPlayRequest(request).playRequest())
        assertNull(Intent().putPlayRequest(request.copy(contentId = "81234")).playRequest())
        assertNull(Intent().playRequest())
    }

    @Test
    fun followsTheSiteToAnotherEpisode() {
        val local = LocalRepository(MirrorDatabase(context))
        val api = NetMirrorClient({ ApiConfig() }, { "" }, vegaPlay = VegaPlayCatalog())
        val session = VegaPlaySession(request, local, api, local.captureOwner())
        assertEquals("tt5753856:1:2", session.nextEpisode?.id)
        assertEquals(5_000L, session.resumeMs)

        val reading = VegaPlayerState(started = true, positionMs = 60_000, durationMs = 600_000, season = 1, episode = 1)
        assertFalse(session.onState(reading))
        assertEquals(60_000L, session.resumeMs)

        assertTrue(session.onState(reading.copy(positionMs = 1_000, episode = 2)))
        assertEquals("tt5753856:1:2", session.request.contentId)
        assertEquals("Title 2", session.request.episodeTitle)
        assertNull(session.nextEpisode)

        assertTrue(session.onState(reading.copy(season = 2, episode = 1)))
        assertEquals("tt5753856:2", session.request.seasonId)
        assertTrue(session.episodes.isEmpty())
    }
}
