package com.personal.mirror.data.vegaplay

import com.personal.mirror.data.api.Ott
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException

class VegaPlayTest {
    private val server = MockWebServer()

    @After
    fun tearDown() = server.shutdown()

    private fun catalog(respond: (String) -> MockResponse): VegaPlayCatalog {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest) = respond(request.path.orEmpty())
        }
        server.start()
        return VegaPlayCatalog(server.url("/").toString())
    }

    private fun ok(body: String) = MockResponse().setBody(body)

    @Test
    fun buildsPlayerAddressesFromContentIds() {
        assertEquals("https://vegaplay.im/tt0111161", VegaPlayUrls.player("tt0111161"))
        assertEquals("https://vegaplay.im/series/tt0903747/s-02/ep-02", VegaPlayUrls.player("tt0903747:2:2"))
        assertEquals("https://vegaplay.im/series/tt0388629/s-01/ep-1100", VegaPlayUrls.player("tt0388629:1:1100"))
        assertEquals("https://vegaplay.im/series/tt0903747/s-00/ep-01", VegaPlayUrls.player("tt0903747:0:1"))
        listOf("", "tt1/../admin", "tt0903747:1", "tt0903747:-1:1", "tt0903747:1:0", "tt0903747:+1:1", "tt0903747:1:1:1")
            .forEach { assertNull(it, VegaPlayUrls.player(it)) }
    }

    @Test
    fun onlyTheSiteOverHttpsMayBeNavigatedTo() {
        assertTrue(VegaPlayUrls.isSiteUrl("https://vegaplay.im/watch/tt0111161"))
        assertTrue(VegaPlayUrls.isSiteUrl("https://www.vegaplay.im/?q=a|b c"))
        listOf(
            "http://vegaplay.im/",
            "https://vegaplay.im.evil.test/",
            "https://evilvegaplay.im/",
            "https://vegaplay.im@evil.test/",
            "https://evil.test\\@vegaplay.im/",
            "https://vegaplay.im:8443/",
            "intent://vegaplay.im/#Intent;end",
            "javascript:alert(1)",
            "file:///sdcard/x",
            "",
        ).forEach { assertFalse(it, VegaPlayUrls.isSiteUrl(it)) }
    }

    private fun row(id: String, type: String) =
        """{"imdb_id":"$id","title":"T $id","media_type":"$type","year":"1999","overview":"About",
        "age_rating":"NR","runtime":"2h 1m","languages":["EN","XX"],"genre_names":["Drama"],
        "poster":"https://image.tmdb.org/t/p/w500/p.jpg","backdrop":"https://image.tmdb.org/t/p/w1280/b.jpg"}"""

    private fun page(vararg rows: String) = ok("""{"ok":true,"items":[${rows.joinToString()}]}""")

    private val seasons = """[[0,"Specials",null,null,1,1,null,null],
        [2,"",null,null,1,1,null,[[3,"Return","Plot",54,"s.jpg"],[3,"Twice"]]],
        [1,"Season 1",null,null,1,2,null,null],["x"],null]"""
    private val series = "[0,\"tt5753856\",\"Dark\"," + "null,".repeat(16) + seasons + "]"

    @Test
    fun homeFillsTheSharedFeedAndSkipsFailedRows() = runBlocking {
        val catalog = catalog { path ->
            when {
                "type=movie" in path -> page(row("tt0000001", "movie"), row("tt0000002", "movie"))
                "type=series" in path -> page(row("tt0000003", "series"), row("tt1", "series"))
                else -> MockResponse().setResponseCode(500)
            }
        }
        val feed = catalog.home()
        assertEquals(Ott.VEGA, feed.ott)
        assertEquals(listOf("Movies", "Series"), feed.rows.map { it.title })
        assertTrue(feed.rows.all { it.isPortrait && it.items.all { item -> item.title.isNotEmpty() } })
        assertEquals(listOf("tt0000001", "tt0000003", "tt0000002"), feed.slider.map { it.id })
        assertEquals("", feed.slider[0].rating)
    }

    @Test
    fun searchDropsUnusableRowsAndForeignArtwork() = runBlocking {
        val catalog = catalog {
            page(
                row("tt0000001", "movie").replace("image.tmdb.org", "image.tmdb.org.evil.test"),
                row("tt0000001", "movie"),
                row("kitsu:1", "movie"),
                row("tt0000004", "person"),
                row("tt0000002", "series"),
            )
        }
        val found = catalog.search("  a&b c ")
        assertEquals(listOf("tt0000001", "tt0000002"), found.map { it.id })
        assertEquals("", found[0].poster)
        assertEquals("/api/search.php?q=a%26b%20c", server.takeRequest().path)
    }

    @Test
    fun movieDetailsUseTheSharedShape() = runBlocking {
        val movie = catalog { page(row("tt0000001", "movie")) }.title("tt0000001")
        assertFalse(movie.isSeries)
        assertEquals("2h 1m", movie.runtime)
        assertEquals(listOf("English", "XX"), movie.langs.map { it.label })
        assertEquals("tt0000001", movie.id)
    }

    @Test
    fun seriesOpenOnTheFirstRealSeason() = runBlocking {
        val catalog = catalog { path ->
            when {
                "search.php" in path -> page(row("tt5753856", "series"))
                "tms=1" in path -> ok("""[2,1,[[1,"Secrets","Plot",52,"a.jpg"],[2,"Lies"]]]""")
                "tms=" in path -> ok("[2,99,[]]")
                else -> ok(series)
            }
        }
        val detail = catalog.title("tt5753856")
        assertEquals(listOf(1, 2, 0), detail.seasons.map { it.number })
        assertEquals("Season 2", detail.seasons[1].label)
        assertEquals("tt5753856:1", detail.selectedSeasonId)
        val first = detail.episodes!!.items.first()
        assertEquals(listOf("tt5753856:1:1", "Secrets", "52m"), listOf(first.id, first.title, first.runtime))
        assertEquals("https://image.tmdb.org/t/p/w300/a.jpg", first.still)
        // Seasons the site can't list fall back to its episode count.
        assertEquals(listOf("tt5753856:0:1"), catalog.season("tt5753856:0").items.map { it.id })
        assertTrue(runCatching { catalog.season("tt5753856:x") }.exceptionOrNull() is IOException)
    }

    @Test
    fun badResponsesBecomeIoErrors() = runBlocking {
        var response = ok("<html>blocked</html>")
        val catalog = catalog { response }
        suspend fun failed(block: suspend () -> Any) = runCatching { block() }.exceptionOrNull() is IOException
        assertTrue(failed { catalog.home() })
        assertTrue(failed { catalog.search("x") })
        assertTrue(failed { catalog.title("tt5753856") })
        response = ok("""{"ok":false,"items":[]}""")
        assertTrue(failed { catalog.search("x") })
        response = MockResponse().setResponseCode(302).addHeader("Location", "https://evil.test/")
        assertTrue(failed { catalog.home() })
        response = ok("x".repeat(4_000_001))
        assertTrue(failed { catalog.search("x") })
    }

    /** Against the real site; run with VEGAPLAY_LIVE=1. */
    @Test
    fun liveCatalog() = runBlocking {
        assumeTrue(System.getenv("VEGAPLAY_LIVE") == "1")
        val catalog = VegaPlayCatalog()
        val home = catalog.home()
        assertEquals(8, home.rows.size)
        assertEquals(6, home.slider.size)
        assertTrue(catalog.search("breaking").any { it.id == "tt0903747" })
        assertEquals("Secrets", catalog.title("tt5753856").episodes!!.items.first().title)
        assertEquals(8, catalog.season("tt5753856:2").items.size)
    }
}
