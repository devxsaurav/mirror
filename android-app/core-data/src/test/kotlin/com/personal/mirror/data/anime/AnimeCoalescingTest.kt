package com.personal.mirror.data.anime

import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.StreamInfo
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class AnimeCoalescingTest {
    private lateinit var server: MockWebServer
    private val http = AnimeHttpClient(OkHttpClient())
    private val masterHits = AtomicInteger()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl?.encodedPath) {
                "/anilist" -> MockResponse().setBody(
                    javaClass.classLoader!!.getResource("anime/anilist_media_cowboy_bebop.json")!!.readText(),
                )
                "/master.m3u8" -> {
                    masterHits.incrementAndGet()
                    MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080\nv.m3u8\n")
                }
                "/media.m3u8" -> {
                    masterHits.incrementAndGet()
                    MockResponse().setBody("#EXTM3U\n#EXTINF:4,\n0.ts\n")
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    /** Each call announces itself, then waits until the test answers it. */
    private class Gated(override val name: String) : AnimeProvider {
        class Call {
            val answer = CompletableDeferred<String>()
            val cancelled = CompletableDeferred<Unit>()
        }

        val calls = Channel<Call>(Channel.UNLIMITED)

        override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
            val call = Call()
            calls.send(call)
            try {
                return StreamInfo(url = call.answer.await(), referer = "", mimeType = AnimeParsing.MIME_MP4, height = 1080)
            } catch (e: kotlin.coroutines.cancellation.CancellationException) {
                call.cancelled.complete(Unit)
                throw e
            }
        }
    }

    /** Metadata is warmed so that an undispatched resolve reaches the shared run before returning. */
    private suspend fun service(vararg providers: AnimeProvider): AnimeService {
        val metadata = AniListMetadataClient(server.url("/anilist").toString(), http)
        metadata.get(1)
        return AnimeService(metadata = metadata, providers = providers.toList(), http = http)
    }

    /** [service] plus a re-warm, for after [AnimeService.clearCache]. */
    private suspend fun AnimeService.cleared() {
        clearCache()
        metadata.get(1)
    }

    private fun test(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) =
        runBlocking { withTimeout(10_000) { block() } }

    @Test
    fun concurrentResolvesShareOneRun() = test {
        val provider = Gated("a")
        val svc = service(provider)
        val prefetch = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        val playback = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        provider.calls.receive().answer.complete("https://x/1.mp4")
        assertEquals("https://x/1.mp4", prefetch.await().url)
        assertEquals("https://x/1.mp4", playback.await().url)
        assertEquals("https://x/1.mp4", svc.resolve("1:sub:1").url)
        assertTrue(provider.calls.tryReceive().isFailure)
    }

    @Test
    fun cancellingOneCallerLeavesTheOtherAndCancellingAllStopsTheWork() = test {
        val provider = Gated("a")
        val svc = service(provider)
        val first = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        val second = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        val call = provider.calls.receive()
        first.cancelAndJoin()
        assertTrue(!call.cancelled.isCompleted)
        call.answer.complete("https://x/1.mp4")
        assertEquals("https://x/1.mp4", second.await().url)

        val abandoned = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:2") }
        val dropped = provider.calls.receive()
        abandoned.cancelAndJoin()
        dropped.cancelled.await()
        val retry = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:2") }
        provider.calls.receive().answer.complete("https://x/2.mp4")
        assertEquals("https://x/2.mp4", retry.await().url)
    }

    @Test
    fun clearCacheDetachesRunningWorkAndDiscardsItsResult() = test {
        val provider = Gated("a")
        val svc = service(provider)
        val old = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        val oldCall = provider.calls.receive()
        svc.cleared()
        val fresh = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        provider.calls.receive().answer.complete("https://x/new.mp4")
        assertEquals("https://x/new.mp4", fresh.await().url)
        oldCall.answer.complete("https://x/old.mp4")
        assertEquals("https://x/old.mp4", old.await().url)
        assertEquals("https://x/new.mp4", svc.resolve("1:sub:1").url)
    }

    @Test
    fun recoveryDoesNotJoinOrGetOverwrittenByAnEarlierRun() = test {
        val a = Gated("a")
        val b = Gated("b")
        val svc = service(a, b)
        val prefetch = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        val fromA = a.calls.receive()
        val prefetchB = b.calls.receive()
        val recovery = async(start = CoroutineStart.UNDISPATCHED) { svc.recover("1:sub:1", listOf("a")) }
        b.calls.receive().answer.complete("https://x/b.mp4")
        assertEquals("b", recovery.await().provider)
        fromA.answer.complete("https://x/a.mp4")
        assertEquals("a", prefetch.await().provider)
        prefetchB.cancelled.await()
        assertEquals("b", svc.resolve("1:sub:1").provider)
    }

    @Test
    fun aFailureIsSharedButNotRemembered() = test {
        val provider = Gated("a")
        val svc = service(provider)
        val first = async(start = CoroutineStart.UNDISPATCHED) { runCatching { svc.resolve("1:sub:1") } }
        val second = async(start = CoroutineStart.UNDISPATCHED) { runCatching { svc.resolve("1:sub:1") } }
        provider.calls.receive().answer.completeExceptionally(IllegalStateException("boom"))
        assertTrue(first.await().exceptionOrNull() is NetMirrorException.SourceUnavailable)
        assertTrue(second.await().exceptionOrNull() is NetMirrorException.SourceUnavailable)
        val retry = async(start = CoroutineStart.UNDISPATCHED) { svc.resolve("1:sub:1") }
        provider.calls.receive().answer.complete("https://x/1.mp4")
        assertEquals("https://x/1.mp4", retry.await().url)
    }

    @Test
    fun resolverAndDownloadOffersReadTheMasterPlaylistOnce() = test {
        val provider = object : AnimeProvider {
            override val name = "a"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String) =
                StreamInfo(url = server.url("/master.m3u8").toString(), referer = "https://r/", mimeType = AnimeParsing.MIME_HLS)
        }
        val svc = service(provider)
        val stream = svc.resolve("1:sub:1")
        val api = com.personal.mirror.data.api.NetMirrorClient(
            configProvider = { error("not used") }, tokenProvider = { "" }, animeService = svc,
        )
        val playback = api.animePlaybackClient(OkHttpClient(), stream)
        val get = okhttp3.Request.Builder().url(stream.url).header("Referer", stream.referer).build()
        playback.newCall(get).execute().use { assertTrue(it.body!!.string().contains("#EXT-X-STREAM-INF")) }
        svc.resolveForDownload("1:sub:1", 1080)
        assertEquals(1, masterHits.get())
        svc.cleared()
        svc.resolveForDownload("1:sub:1", 1080)
        assertEquals(2, masterHits.get())
    }

    @Test
    fun manifestReuseIsExactShortLivedAndBounded() = test {
        var now = 1_000_000L
        val cache = ManifestCache { now }
        val master = server.url("/master.m3u8").toString()
        suspend fun read(url: String = master, referer: String = "https://r/"): Int {
            cache.get(http, url, mapOf("Referer" to referer))
            return masterHits.get()
        }
        assertEquals(1, read())
        assertEquals(1, read())
        assertEquals(2, read(referer = "https://other/"))
        now += ManifestCache.TTL_MS
        assertEquals(3, read())

        // A signed URL about to expire, and a media playlist, are fetched every time.
        val expiring = "$master?exp=${now / 1000 + 10}"
        assertEquals(4, read(expiring))
        assertEquals(5, read(expiring))
        val media = server.url("/media.m3u8").toString()
        assertEquals(6, read(media))
        assertEquals(7, read(media))

        cache.clear()
        repeat(ManifestCache.MAX_ENTRIES + 1) { read("$master?n=$it") }
        val filled = masterHits.get()
        assertEquals(filled, read("$master?n=${ManifestCache.MAX_ENTRIES}"))
        assertEquals(filled + 1, read("$master?n=0"))
    }

    @Test
    fun deliveryHistoryBreaksOnlyEquivalentTies() {
        val race = AnimeRace(null)
        fun offer(host: String, height: Int) = DownloadOffer(
            StreamInfo(url = "https://$host.test/master.m3u8", referer = ""), listOf(height), 1, 1, true,
        )
        val a = offer("a", 1080)
        val b = offer("b", 1080)
        fun pick(second: DownloadOffer) = DownloadOffer.best(listOf(a, second), 1080, "sub", race::rate)
        repeat(3) { race.observe(b.stream.url, 524288L, 100L) }
        assertEquals(a, pick(b))
        repeat(3) { race.observe(a.stream.url, 524288L, 300L) }
        assertEquals(b, pick(b))
        assertEquals(a, pick(offer("b", 720)))
        race.clear()
        assertEquals(a, pick(b))
    }
}
