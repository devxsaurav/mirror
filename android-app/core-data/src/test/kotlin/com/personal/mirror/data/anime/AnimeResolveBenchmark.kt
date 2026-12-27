package com.personal.mirror.data.anime

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Dispatcher as OkDispatcher
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.logging.Level
import java.util.logging.Logger

/**
 * Opt-in wall-clock benchmark of AnimeService / AnimeRace against local fixtures.
 *
 *   MIRROR_BENCH=1 ./gradlew :core-data:testDebugUnitTest --tests '*AnimeResolveBenchmark' --rerun
 *
 * Latencies are synthetic, so compare variants with each other, never with field timings.
 * Results land in core-data/build/reports/anime-bench/.
 */
class AnimeResolveBenchmark {
    private class Source(val apiMs: Long, val manifestMs: Long = 60, val height: Int = 1080, val fail: Boolean = false)

    private val healthyHead = listOf(
        Source(80), Source(150, height = 720), Source(200), Source(300, height = 720),
        Source(400), Source(400), Source(400), Source(400),
    )
    private val sdFirst = listOf(Source(80, height = 480), Source(300)) + List(6) { Source(500, height = 720) }
    private val noHd = listOf(Source(80, height = 720), Source(150, height = 720)) + List(6) { Source(500, height = 720) }
    private val deadHead = List(4) { Source(400, fail = true) } + Source(100) + List(3) { Source(200, height = 720) }

    @Volatile private var sources = healthyHead
    @Volatile private var signedExpiry = false
    private val apiHits = ConcurrentHashMap<Int, AtomicInteger>()
    private val manifestHits = ConcurrentHashMap<Int, AtomicInteger>()
    private val nextEpisode = AtomicInteger(1)

    private lateinit var server: MockWebServer
    private lateinit var client: OkHttpClient
    private val manifestMemo = ConcurrentHashMap<String, String>()

    private class Sample(val section: String, val variant: String, val rep: Int, val ms: Double, val episodes: List<Int>)

    private val samples = mutableListOf<Sample>()

    @Before
    fun setUp() {
        assumeTrue("set MIRROR_BENCH=1 to run", System.getenv("MIRROR_BENCH") == "1")
        Logger.getLogger(MockWebServer::class.java.name).level = Level.OFF
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = route(request)
        }
        server.start()
        // Every fake provider shares one host; the default 5-per-host limit would serialise the race.
        client = OkHttpClient.Builder()
            .dispatcher(OkDispatcher().apply { maxRequests = 256; maxRequestsPerHost = 256 })
            .build()
    }

    @After
    fun tearDown() {
        if (::server.isInitialized) runCatching { server.shutdown() }
    }

    private fun route(request: RecordedRequest): MockResponse {
        val parts = request.requestUrl!!.pathSegments
        return when (parts[0]) {
            "anilist" -> MockResponse().setBody(
                """{"data":{"Media":{"id":1,"idMal":1,"format":"TV","status":"FINISHED","episodes":10000,"duration":24,"title":{"english":"Fixture"}}}}""",
            )
            // watch/{provider}/{id}/{audio}/{provider}-{episode}
            "watch" -> {
                val index = parts[1].removePrefix("p").toInt()
                val episode = parts[4].substringAfterLast('-').toInt()
                val source = sources[index]
                apiHits.getOrPut(episode) { AtomicInteger() }.incrementAndGet()
                val response = if (source.fail) {
                    MockResponse().setResponseCode(503)
                } else {
                    val query = if (signedExpiry) "?exp=${System.currentTimeMillis() / 1000 + 10}" else ""
                    MockResponse().setBody(
                        """{"audio":"sub","streams":[{"url":"${server.url("/m/$index/$episode.m3u8")}$query","type":"hls"}]}""",
                    )
                }
                response.setHeadersDelay(source.apiMs, TimeUnit.MILLISECONDS)
            }
            "m" -> {
                val source = sources[parts[1].toInt()]
                manifestHits.getOrPut(parts[2].substringBefore('.').toInt()) { AtomicInteger() }.incrementAndGet()
                val width = source.height * 16 / 9
                MockResponse()
                    .setBody("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000000,RESOLUTION=${width}x${source.height}\nv.m3u8\n")
                    .setHeadersDelay(source.manifestMs, TimeUnit.MILLISECONDS)
            }
            else -> MockResponse().setResponseCode(404)
        }
    }

    /** Experimental alternative only: reuse a playlist body instead of fetching it again. */
    private val memoizeManifests = Interceptor { chain ->
        val request = chain.request()
        if (!request.url.encodedPath.endsWith(".m3u8")) return@Interceptor chain.proceed(request)
        val key = request.url.toString()
        fun reply(body: String) = okhttp3.Response.Builder()
            .request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(body.toResponseBody()).build()
        manifestMemo[key]?.let { return@Interceptor reply(it) }
        val response = chain.proceed(request)
        if (!response.isSuccessful) return@Interceptor response
        val body = response.use { it.body!!.string() }
        manifestMemo[key] = body
        reply(body)
    }

    private inner class Rig(val concurrent: Boolean = true, memo: Boolean = false) {
        val okHttp: OkHttpClient =
            if (memo) client.newBuilder().addInterceptor(memoizeManifests).build() else client
        private val http = AnimeHttpClient(okHttp)
        private val metadata = AniListMetadataClient(server.url("/anilist").toString(), http)
        val service = AnimeService(
            metadata = metadata,
            providers = List(8) { DirectAnimeProvider("p$it", server.url("/").toString().trimEnd('/'), http) },
            http = http,
            concurrent = concurrent,
        )

        init {
            runBlocking { metadata.get(1) }
        }
    }

    private fun id(episode: Int) = "1:sub:$episode"

    private suspend fun timed(block: suspend () -> Unit): Double {
        val start = System.nanoTime()
        block()
        return (System.nanoTime() - start) / 1_000_000.0
    }

    private suspend fun playerFetch(http: OkHttpClient, url: String) = withContext(Dispatchers.IO) {
        http.newCall(Request.Builder().url(url).build()).execute().use { check(it.body!!.string().startsWith("#EXTM3U")) }
    }

    private class Variant(val name: String, val run: suspend (Int) -> Pair<Double, List<Int>>)

    /** Variants are interleaved and rotated per repetition so drift hits all of them alike. */
    private fun measure(section: String, variants: List<Variant>) = runBlocking {
        for (rep in -WARMUP until REPS) {
            for (offset in variants.indices) {
                val variant = variants[Math.floorMod(rep + offset, variants.size)]
                val (ms, episodes) = variant.run(rep)
                if (rep >= 0) samples += Sample(section, variant.name, rep, ms, episodes)
                // Let cancelled losers' fixture responses drain before the next sample.
                delay(20)
            }
        }
    }

    @Test
    fun benchmark() {
        race()
        manifestReuse()
        nextEpisodeCache()
        report()
    }

    private fun race() {
        val profiles = listOf(
            "healthy-head" to healthyHead,
            "sd-first" to sdFirst,
            "no-hd" to noHd,
            "dead-head" to deadHead,
        )
        for ((name, profile) in profiles) {
            sources = profile
            val learned = Rig()
            val sequential = Rig(concurrent = false)
            suspend fun resolve(rig: Rig): Pair<Double, List<Int>> {
                val episode = nextEpisode.getAndIncrement()
                var height = 0
                var provider = ""
                val ms = timed {
                    provider = rig.service.resolve(id(episode)).provider
                }
                height = sources[provider.removePrefix("p").toInt()].height
                heights.getOrPut(episode) { height }
                return ms to listOf(episode)
            }
            measure(
                "race/$name",
                listOf(
                    Variant("race-cold-scores (production, first play)") { resolve(Rig()) },
                    Variant("race-learned-scores (production, later plays)") { resolve(learned) },
                    Variant("sequential (concurrent=false)") { resolve(sequential) },
                ),
            )
        }
    }

    private val heights = ConcurrentHashMap<Int, Int>()

    private fun manifestReuse() {
        sources = healthyHead
        val plain = Rig()
        val memo = Rig(memo = true)
        suspend fun playback(rig: Rig): Pair<Double, List<Int>> {
            val episode = nextEpisode.getAndIncrement()
            val ms = timed { playerFetch(rig.okHttp, rig.service.resolve(id(episode)).url) }
            return ms to listOf(episode)
        }
        measure(
            "manifest/resolve+player-master-GET",
            listOf(
                Variant("refetch (production)") { playback(plain) },
                Variant("memoized playlist (experimental)") { playback(memo) },
            ),
        )
        suspend fun download(rig: Rig): Pair<Double, List<Int>> {
            val episode = nextEpisode.getAndIncrement()
            rig.service.resolve(id(episode))
            val ms = timed { rig.service.resolveForDownload(id(episode), 1080) }
            return ms to listOf(episode)
        }
        measure(
            "manifest/download-offers-after-playback",
            listOf(
                Variant("refetch (production)") { download(plain) },
                Variant("memoized playlist (experimental)") { download(memo) },
            ),
        )
    }

    private fun nextEpisodeCache() {
        sources = sdFirst
        val rig = Rig()
        val inFlight = ConcurrentHashMap<String, Deferred<*>>()

        suspend fun prefetched(signed: Boolean, prefetch: Boolean): Pair<Double, List<Int>> {
            val episode = nextEpisode.getAndIncrement()
            signedExpiry = signed
            if (prefetch) rig.service.resolve(id(episode))
            val ms = timed { rig.service.resolve(id(episode)) }
            signedExpiry = false
            return ms to listOf(episode)
        }

        /** Playback asks for the episode 150 ms after its prefetch started. */
        suspend fun overlapping(singleFlight: Boolean): Pair<Double, List<Int>> = coroutineScope {
            val episode = nextEpisode.getAndIncrement()
            val key = id(episode)
            val prefetch = async(start = CoroutineStart.UNDISPATCHED) { rig.service.resolve(key) }
            if (singleFlight) inFlight[key] = prefetch
            delay(150)
            val ms = timed {
                val pending = inFlight[key]
                if (singleFlight && pending != null) pending.await() else rig.service.resolve(key)
            }
            prefetch.await()
            inFlight.remove(key)
            ms to listOf(episode)
        }

        measure(
            "next-episode",
            listOf(
                Variant("A no prefetch") { prefetched(signed = false, prefetch = false) },
                Variant("B prefetch done, cache hit (production)") { prefetched(signed = false, prefetch = true) },
                Variant("C prefetch done, URL expires in 10s (production)") { prefetched(signed = true, prefetch = true) },
                Variant("D prefetch in flight (production)") { overlapping(singleFlight = false) },
                Variant("E prefetch in flight, single-flight (experimental)") { overlapping(singleFlight = true) },
            ),
        )
    }

    private fun report() {
        val dir = File("build/reports/anime-bench").apply { mkdirs() }
        File(dir, "raw.csv").writeText(
            "section,variant,rep,ms,provider_requests,manifest_requests,winner_height\n" +
                samples.joinToString("\n") { s ->
                    "${s.section},\"${s.variant}\",${s.rep},${"%.3f".format(s.ms)}," +
                        "${s.episodes.sumOf { apiHits[it]?.get() ?: 0 }}," +
                        "${s.episodes.sumOf { manifestHits[it]?.get() ?: 0 }}," +
                        (s.episodes.firstOrNull()?.let { heights[it] } ?: "")
                } + "\n",
        )
        val summary = buildString {
            appendLine("jvm=${System.getProperty("java.version")} reps=$REPS warmup=$WARMUP")
            appendLine("section | variant | median ms | p10 | p90 | min | max | provider reqs (median) | manifest reqs (median) | heights")
            for ((key, group) in samples.groupBy { it.section to it.variant }) {
                val ms = group.map { it.ms }.sorted()
                fun q(p: Double): Double {
                    val at = p * (ms.size - 1)
                    val low = at.toInt()
                    return ms[low] + (ms[minOf(low + 1, ms.lastIndex)] - ms[low]) * (at - low)
                }
                fun median(hits: Map<Int, AtomicInteger>) =
                    group.map { s -> s.episodes.sumOf { hits[it]?.get() ?: 0 } }.sorted()[group.size / 2]
                val won = group.mapNotNull { heights[it.episodes.first()] }.groupingBy { it }.eachCount()
                appendLine(
                    "${key.first} | ${key.second} | ${"%.1f".format(q(0.5))} | ${"%.1f".format(q(0.1))} | " +
                        "${"%.1f".format(q(0.9))} | ${"%.1f".format(ms.first())} | ${"%.1f".format(ms.last())} | " +
                        "${median(apiHits)} | ${median(manifestHits)} | ${won.ifEmpty { "" }}",
                )
            }
        }
        File(dir, "summary.txt").writeText(summary)
        println(summary)
    }

    private companion object {
        const val REPS = 30
        const val WARMUP = 5
    }
}
