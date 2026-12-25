package com.personal.mirror.data.anime

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.StreamVariant
import com.personal.mirror.data.local.NextEpisodeResolution
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.data.local.resolveNextEpisodeFromApi
import com.personal.mirror.data.local.resolveSeriesPrimaryCta
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class AnimeServiceTest {
    private lateinit var server: MockWebServer
    private lateinit var okHttp: OkHttpClient
    private lateinit var animeHttp: AnimeHttpClient

    @Before
    fun setUp() {
        okHttp = OkHttpClient()
        animeHttp = AnimeHttpClient(okHttp)
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl?.encodedPath.orEmpty()
                return when {
                    path == "/episodes/1" -> MockResponse().setBody(
                        """{"mappings":{"anilistId":1},"providers":{"bee":{"episodes":{"sub":[{"id":"watch/bee/1/sub/anikoto-1","number":1}]}}}}""",
                    )
                    path == "/watch/bee/1/sub/anikoto-1" -> MockResponse().setBody(
                        """{"audio":"sub","streams":[{"url":"${server.url("/hd.m3u8")}","type":"hls"}]}""",
                    )
                    path == "/hd.m3u8" -> MockResponse().setBodyDelay(80, java.util.concurrent.TimeUnit.MILLISECONDS)
                        .setBody("#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=1920x1080\nhigh.m3u8")
                    path == "/sd.m3u8" -> MockResponse().setBody("#EXTM3U\n#EXT-X-STREAM-INF:RESOLUTION=854x480\nlow.m3u8")
                    path == "/anilist" -> {
                        val body = request.body.readUtf8()
                        val fixture = when {
                            body.contains("trending:") -> "anilist_home.json"
                            body.contains("Page(") && body.contains("\"kagu\"") ->
                                return MockResponse().setBody("""{"data":{"Page":{"media":[]}}}""")
                            body.contains("Page(") -> "anilist_search.json"
                            body.contains("\"id\":21000") -> "anilist_media_releasing.json"
                            body.contains("\"id\":2") -> """
                                {"data":{"Media":{"id":2,"idMal":2,"format":"TV","status":"FINISHED","episodes":12,"duration":24,"seasonYear":2000,"title":{"english":"Cowboy Bebop Season 2","romaji":"Cowboy Bebop 2"},"coverImage":{"large":"https://s4.anilist.co/2.jpg"}}}}
                            """.trimIndent().let { return MockResponse().setBody(it) }
                            else -> "anilist_media_cowboy_bebop.json"
                        }
                        MockResponse().setBody(loadFixture(fixture))
                    }
                    path == "/kitsu" -> MockResponse().setBody(loadFixture("kitsu_search.json"))
                    path == "/anizip" -> MockResponse().setBody(loadFixture("anizip_mappings.json"))
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun loadFixture(name: String): String =
        javaClass.classLoader!!.getResource("anime/$name")!!.readText()

    private fun service(
        providers: List<AnimeProvider> = emptyList(),
        concurrent: Boolean = true,
    ): AnimeService = AnimeService(
        metadata = AniListMetadataClient(endpointUrl = server.url("/anilist").toString(), http = animeHttp),
        prefixSearch = KitsuPrefixSearch(baseUrl = server.url("/kitsu").toString(), http = animeHttp),
        episodeMetadata = AniZipEpisodeMetadata(baseUrl = server.url("/anizip").toString(), http = animeHttp),
        providers = providers,
        http = animeHttp,
        concurrent = concurrent,
    )

    @Test
    fun prefersHdMasterAndCachesWinner() = runBlocking {
        val sd = object : AnimeProvider {
            override val name = "sd"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String) =
                StreamInfo(server.url("/sd.m3u8").toString(), "")
        }
        val svc = service(listOf(sd, DirectAnimeProvider("miruro", server.url("/").toString().trimEnd('/'), animeHttp)))
        val winner = svc.resolve("1:sub:1")
        assertEquals("miruro", winner.provider)
        assertEquals(server.url("/hd.m3u8").toString(), winner.url)
        val count = server.requestCount
        assertEquals(winner, svc.resolve("1:sub:1"))
        assertEquals(count, server.requestCount)
        svc.clearCache()
    }

    @Test
    fun downloadsPickTheSourceAndFileThatMatchTheRequestedQuality() = runBlocking {
        fun source(id: String, height: Int, audio: Int = 1) = DownloadOffer(
            stream = StreamInfo("https://x/$id", "", provider = id),
            heights = listOf(height),
            audioTracks = audio,
            subtitles = 0,
            reachable = true,
        )
        val offers = listOf(
            source("sd", 360),
            source("hd", 1080),
            source("multi", 1080, audio = 21),
            source("uhd", 2160),
            source("dead", 2160).copy(reachable = false),
        )
        fun pick(q: Int) = DownloadOffer.best(offers, q, "dub")!!.stream.provider
        assertEquals("multi", pick(1080))
        assertEquals("sd", pick(480))
        assertEquals("uhd", pick(0))
        assertEquals("uhd", pick(9999))
        val pair = listOf(source("multi", 1080, audio = 21), source("subbed", 1080).copy(subtitles = 9))
        assertEquals("subbed", DownloadOffer.best(pair, 1080, "sub")!!.stream.provider)
        assertEquals("multi", DownloadOffer.best(pair, 1080, "dub")!!.stream.provider)

        val gg = object : AnimeProvider {
            override val name = "gg"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String) = StreamInfo(
                url = "https://x/1080.mp4",
                referer = "",
                mimeType = AnimeParsing.MIME_MP4,
                height = 1080,
                variants = listOf(1080, 720, 360).map { StreamVariant(it, "https://x/$it.mp4") },
            )
        }
        val svc = service(listOf(gg))
        assertEquals("https://x/720.mp4", svc.resolveForDownload("1:sub:1", 720).url)
        assertEquals("https://x/1080.mp4", svc.resolveForDownload("1:sub:1", 9999).url)
        assertEquals(listOf(1080, 720), AnimeRace.manifestHeights("#EXT-X-STREAM-INF:RESOLUTION=1920x816\na\n#EXT-X-STREAM-INF:RESOLUTION=1280x544\nb"))
    }

    @Test
    fun canonicalIdsParseValidateAndToggleAudio() {
        val title = AnimeCanonicalId.parseTitleId("101921")
        assertEquals(101921, title.anilistId)

        val season = AnimeCanonicalId.parseSeasonId("1:dub")
        assertEquals(1, season.anilistId)
        assertEquals("dub", season.audio)
        assertEquals("1:sub", AnimeCanonicalId.withAudio("1:dub", "sub"))
        assertEquals("dub", AnimeCanonicalId.audioOf("1:dub:3"))

        val ep = AnimeCanonicalId.parseEpisodeId("1:sub:12")
        assertEquals(1, ep.anilistId)
        assertEquals("sub", ep.audio)
        assertEquals(12, ep.episode)
        assertEquals("1:dub:12", AnimeCanonicalId.withAudio("1:sub:12", "dub"))

        listOf("", "0", "-5", "abc", "1:jpn:1", "1:sub:0", "1:sub:-2", "1:sub").forEach { bad ->
            try {
                AnimeCanonicalId.parseEpisodeId(bad)
                fail("Expected InvalidArgument for '$bad'")
            } catch (_: NetMirrorException.InvalidArgument) {
                // expected
            }
        }
    }

    @Test
    fun keylessHomeAndSearchWithKitsuFallback() = runBlocking {
        val svc = service()
        val home = svc.home()
        assertEquals(Ott.ANIME, home.ott)
        assertEquals(2, home.slider.size)
        assertEquals("Cowboy Bebop", home.slider[0].title)
        assertEquals("8.6 / 10", home.slider[0].rating)
        assertEquals(3, home.rows.size)
        assertEquals("Trending anime", home.rows[0].title)
        assertTrue(home.rows[0].isPortrait)

        val direct = svc.search("cowboy")
        assertEquals(1, direct.size)
        assertEquals("1", direct[0].id)
        assertEquals(Ott.ANIME, direct[0].ott)

        // Partial prefix misses AniList -> falls back to Kitsu while preserving canonical AniList ID & filtering NSFW
        val fallback = svc.search("kagu")
        assertEquals(1, fallback.size)
        assertEquals("101921", fallback[0].id)
        assertEquals("Kaguya-sama: Love is War", fallback[0].title)
    }

    @Test
    fun titleMetadataFranchiseSeasonsEditionsAndAniZipEnrichment() = runBlocking {
        val svc = service()
        val detail = svc.title("1")

        assertEquals(Ott.ANIME, detail.ott)
        assertEquals("1", detail.id)
        assertEquals("Cowboy Bebop", detail.title)
        assertTrue(detail.isSeries)
        assertEquals("1:sub", detail.selectedSeasonId)
        assertEquals(2, detail.seasons.size) // TV sequel included; SIDE_STORY MOVIE excluded
        assertEquals("1:sub", detail.seasons[0].id)
        assertEquals(2, detail.seasons[0].editions.size)
        assertEquals("1:sub", detail.seasons[0].editions[0].id)
        assertEquals("1:dub", detail.seasons[0].editions[1].id)

        val eps = detail.episodes?.items.orEmpty()
        assertEquals(26, eps.size)
        assertEquals("1:sub:1", eps[0].id)
        assertEquals("Asteroid Blues", eps[0].title)
        assertEquals("25 min", eps[0].runtime)
        assertEquals("https://artworks.thetvdb.com/banners/episodes/76885/241614.jpg", eps[0].still)
        // AniZip titles use release-local keys. TVDB overviews require matching episode numbers.
        assertEquals("Honky Tonk Women", eps[2].title)
        assertTrue(eps[2].desc.isEmpty())

        // Dub edition returns canonical :dub: episode IDs
        val dubPage = svc.season("1:dub", page = 1)
        assertEquals("1:dub:1", dubPage.items[0].id)
        assertEquals("Asteroid Blues", dubPage.items[0].title)
    }

    @Test
    fun releasingAnimeExposesOnlyAiredEpisodesAndRejectsUnairedPlayback() = runBlocking {
        val svc = service(
            providers = listOf(
                object : AnimeProvider {
                    override val name = "stub"
                    override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String) =
                        StreamInfo(referer = "", url = "https://cdn.example.com/ep$episode.m3u8", mimeType = AnimeParsing.MIME_HLS)
                },
            ),
        )
        val detail = svc.title("21000")
        assertEquals(4, detail.seasons.first().episodeCount) // nextAiringEpisode = 5 -> 4 released
        assertEquals(4, detail.episodes?.items?.size)

        val ok = svc.resolve("21000:sub:4")
        assertEquals("https://cdn.example.com/ep4.m3u8", ok.url)

        try {
            svc.resolve("21000:sub:5")
            fail("Expected unreleased episode 5 to be rejected")
        } catch (_: NetMirrorException.InvalidArgument) {
            // expected
        }
    }

    @Test
    fun concurrentRacingPicksHealthyProviderAndRecoverExcludesFailed() = runBlocking {
        val failing = object : AnimeProvider {
            override val name = "broken"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
                throw NetMirrorException.SourceUnavailable("404")
            }
        }
        val slow = object : AnimeProvider {
            override val name = "slow"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
                delay(1_000L)
                return StreamInfo(
                    referer = "",
                    url = "https://backup.example.com/ep$episode.mp4",
                    mimeType = AnimeParsing.MIME_MP4,
                )
            }
        }
        val fast = object : AnimeProvider {
            override val name = "fast"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String): StreamInfo {
                return StreamInfo(
                    url = "https://primary.example.com/ep$episode.m3u8",
                    referer = "https://primary.example.com/",
                    mimeType = AnimeParsing.MIME_HLS,
                )
            }
        }

        val svc = service(providers = listOf(failing, slow, fast), concurrent = true)
        val first = svc.resolve("1:sub:1")
        assertEquals("fast", first.provider)
        assertEquals("https://primary.example.com/ep1.m3u8", first.url)

        // Automatic playback recovery excludes failed "fast" and falls back cleanly to "slow"
        val recovered = svc.recover("1:sub:1", failedProviders = listOf("fast"))
        assertEquals("slow", recovered.provider)
        assertEquals("https://backup.example.com/ep1.mp4", recovered.url)
        assertTrue("fast" in recovered.failedProviders)
    }

    @Test
    fun netMirrorClientRoutesAnimeKeylesslyAndPreservesEditionOnNextEpisode() = runBlocking {
        val provider = object : AnimeProvider {
            override val name = "mock"
            override suspend fun resolve(media: AnimeMedia, episode: Int, audio: String) = StreamInfo(
                referer = "",
                url = "https://cdn.example.com/${media.id}/$audio/$episode.m3u8",
                mimeType = AnimeParsing.MIME_HLS,
            )
        }
        val svc = service(providers = listOf(provider))
        val client = NetMirrorClient(
            configProvider = { ApiConfig(baseUrl = server.url("/newtv/").toString()) },
            tokenProvider = { "" }, // Empty NetMirror token!
            http = okHttp,
            animeService = svc,
        )

        // Keyless resolve succeeds without any token
        val stream = client.resolve(Ott.ANIME, "1:dub:2")
        assertEquals("https://cdn.example.com/1/dub/2.m3u8", stream.url)

        // End of season 1 in dub advances to season 2 in dub (never flips silently to sub)
        val nextRes = resolveNextEpisodeFromApi(
            api = client,
            ott = Ott.ANIME,
            titleId = "1",
            lastSeasonId = "1:dub",
            lastSeasonNum = 1,
            lastContentId = "1:dub:26",
            lastEpisodeNum = 26,
        )
        assertTrue(nextRes is NextEpisodeResolution.Next)
        val next = (nextRes as NextEpisodeResolution.Next).ref
        assertEquals("2:dub", next.seasonId)
        assertEquals("2:dub:1", next.contentId)
        assertEquals(2, next.seasonNum)
        assertEquals(1, next.episodeNum)

        // Series CTA respects active edition so switching sub <-> dub does not leak other edition's resume
        val detail = client.title(Ott.ANIME, "1")
        val subEps = detail.episodes!!.items
        val dubEps = client.season(Ott.ANIME, "1:dub", 1).items
        val dubHistory = WatchHistoryEntry(
            ott = Ott.ANIME,
            titleId = "1",
            title = "Cowboy Bebop",
            isSeries = true,
            poster = "",
            backdrop = "",
            lastContentId = "1:dub:3",
            lastSeasonId = "1:dub",
            lastSeasonNum = 1,
            lastEpisodeNum = 3,
            lastEpisodeTitle = "Honky Tonk Women",
            positionMs = 120_000L,
            durationMs = 1_440_000L,
            updatedAt = 1_000L,
        )
        val dubCta = resolveSeriesPrimaryCta(
            selectedSeason = detail.seasons.first(),
            episodes = dubEps,
            historyEntry = dubHistory,
            episodeProgress = emptyMap(),
            defaultStillUrl = "",
            selectedSeasonId = "1:dub",
        )
        assertNotNull(dubCta)
        assertEquals("1:dub:3", dubCta!!.contentId)
        assertTrue(dubCta.label.startsWith("Resume"))

        val subCta = resolveSeriesPrimaryCta(
            selectedSeason = detail.seasons.first(),
            episodes = subEps,
            historyEntry = dubHistory,
            episodeProgress = emptyMap(),
            defaultStillUrl = "",
            selectedSeasonId = "1:sub",
        )
        assertNotNull(subCta)
        assertEquals("1:sub:1", subCta!!.contentId)
        assertFalse(subCta.label.startsWith("Resume"))
    }

    @Test
    fun homeAndSearchPreferExtraLargeCoverAndFallbackToBanner() = runBlocking {
        val svc = service()
        val home = svc.home()

        assertTrue(AniListMetadataClient.MEDIA_FIELDS.contains("extraLarge"))
        assertTrue(AniListMetadataClient.MEDIA_FIELDS.contains("medium"))

        val trendingRow = home.rows.first()
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/1.jpg",
            trendingRow.items[0].poster,
        )
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/banner/1.jpg",
            home.slider[0].img,
        )

        val searchResults = svc.search("cowboy")
        assertEquals(
            "https://s4.anilist.co/file/anilistcdn/media/anime/cover/large/1.jpg",
            searchResults[0].poster,
        )
    }

    @Test
    fun detailArtworkUsesAniZipFanartAndPosterFallbacksAndEpisodeHeroStill() = runBlocking {
        val artServer = MockWebServer()
        artServer.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                return when (request.requestUrl?.encodedPath) {
                    "/anilist" -> MockResponse().setBody(
                        """
                        {
                          "data": {
                            "Media": {
                              "id": 77,
                              "format": "TV",
                              "status": "FINISHED",
                              "episodes": 2,
                              "duration": 24,
                              "title": { "english": "No Banner Show" },
                              "coverImage": {
                                "extraLarge": null,
                                "large": "https://s4.anilist.co/cover-large.jpg",
                                "medium": "https://s4.anilist.co/cover-med.jpg"
                              },
                              "bannerImage": null
                            }
                          }
                        }
                        """.trimIndent(),
                    )
                    "/anizip" -> MockResponse().setBody(
                        """
                        {
                          "mappings": { "anilist_id": 77 },
                          "images": [
                            { "coverType": "Banner", "url": "https://artworks.thetvdb.com/banner-77.jpg" },
                            { "coverType": "Fanart", "url": "https://artworks.thetvdb.com/fanart-77.jpg" },
                            { "coverType": "Poster", "url": "https://artworks.thetvdb.com/poster-77.jpg" }
                          ],
                          "episodes": {
                            "1": { "episodeNumber": 1, "title": { "en": "Ep One" }, "image": "not-a-url" }
                          }
                        }
                        """.trimIndent(),
                    )
                    "/kitsu" -> MockResponse().setBody(
                        """
                        {
                          "data": [
                            {
                              "id": "10",
                              "type": "anime",
                              "attributes": {
                                "canonicalTitle": "Kitsu Fallback Art",
                                "nsfw": false,
                                "posterImage": { "large": null, "medium": "javascript:bad" },
                                "coverImage": { "large": "https://media.kitsu.app/cover/10/large.jpg" }
                              },
                              "relationships": { "mappings": { "data": [ { "id": "m10", "type": "mappings" } ] } }
                            }
                          ],
                          "included": [
                            { "id": "m10", "type": "mappings", "attributes": { "externalSite": "anilist/anime", "externalId": "77" } }
                          ]
                        }
                        """.trimIndent(),
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        artServer.start()
        try {
            val svc = AnimeService(
                metadata = AniListMetadataClient(endpointUrl = artServer.url("/anilist").toString(), http = animeHttp),
                prefixSearch = KitsuPrefixSearch(baseUrl = artServer.url("/kitsu").toString(), http = animeHttp),
                episodeMetadata = AniZipEpisodeMetadata(baseUrl = artServer.url("/anizip").toString(), http = animeHttp),
                http = animeHttp,
            )
            val detail = svc.title("77")
            assertEquals("https://artworks.thetvdb.com/fanart-77.jpg", detail.backdrop)
            assertEquals("https://s4.anilist.co/cover-large.jpg", detail.poster)
            assertEquals("https://s4.anilist.co/cover-large.jpg", detail.episodes?.items?.first()?.still)

            val kitsu = svc.prefixSearch!!.search("kitsu")
            assertEquals(1, kitsu.size)
            assertEquals("https://media.kitsu.app/cover/10/large.jpg", kitsu[0].poster)
        } finally {
            artServer.shutdown()
        }
    }
}
