package com.personal.mirror.data.anime

import com.personal.mirror.data.api.EditionOption
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.EpisodePage
import com.personal.mirror.data.api.HomeFeed
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SearchItem
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.SkipRanges
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.TitleDetail
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.Locale

/**
 * End-to-end keyless anime catalog, metadata, multi-provider stream resolution, fallback recovery,
 * and intro/outro skip enrichment anchored strictly to canonical AniList IDs.
 */
class AnimeService(
    val metadata: AniListMetadataClient,
    val prefixSearch: KitsuPrefixSearch? = null,
    val episodeMetadata: AniZipEpisodeMetadata? = null,
    val skipClient: AniSkipClient? = null,
    val providers: List<AnimeProvider> = emptyList(),
    private val http: AnimeHttpClient? = null,
    private val providerTimeoutMs: Long = DEFAULT_PROVIDER_TIMEOUT_MS,
    private val concurrentTimeoutMs: Long = DEFAULT_CONCURRENT_TIMEOUT_MS,
    private val concurrent: Boolean = true,
) {
    private val race = AnimeRace(http)

    /** Identical resolves running at once: a next-episode prefetch and the playback that follows it. */
    private val resolving = SingleFlight<Pair<String, Set<String>>, StreamInfo>()

    internal fun observeDelivery(url: String, bytes: Long, elapsedMs: Long) = race.observe(url, bytes, elapsedMs)

    internal fun cachedMaster(stream: StreamInfo): String? {
        val headers = stream.headers.toMutableMap()
        if (stream.referer.isNotBlank()) headers["Referer"] = stream.referer
        return race.manifests.peek(stream.url, headers)
    }

    fun clearCache() {
        resolving.detach()
        race.clear()
        metadata.clearCache()
        prefixSearch?.clearCache()
        episodeMetadata?.clearCache()
        skipClient?.clearCache()
        providers.filterIsInstance<AnimeScraperProvider>().forEach { it.clearCache() }
    }

    suspend fun home(): HomeFeed = metadata.home()

    suspend fun search(query: String): List<SearchItem> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        var primaryError: Throwable? = null
        val primary = try {
            metadata.search(trimmed)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            primaryError = t
            emptyList()
        }
        if (primary.isNotEmpty() || prefixSearch == null) {
            if (primary.isEmpty() && primaryError != null) throw primaryError
            return primary
        }
        val fallback = prefixSearch.search(trimmed)
        if (fallback.isEmpty() && primaryError != null) throw primaryError
        return fallback
    }

    suspend fun title(rawId: String): TitleDetail {
        val parsed = AnimeCanonicalId.parseTitleId(rawId)
        val media = metadata.get(parsed.anilistId)
        val releases = metadata.releases(media)

        val seasons = releases.mapIndexed { idx, release ->
            val subId = AnimeCanonicalId.formatSeasonId(release.id, AnimeCanonicalId.AUDIO_SUB)
            val dubId = AnimeCanonicalId.formatSeasonId(release.id, AnimeCanonicalId.AUDIO_DUB)
            SeasonInfo(
                id = subId,
                number = idx + 1,
                label = release.displayName(),
                episodeCount = release.airedEpisodes(),
                editions = listOf(
                    EditionOption(id = subId, code = AnimeCanonicalId.AUDIO_SUB, label = "Subtitled"),
                    EditionOption(id = dubId, code = AnimeCanonicalId.AUDIO_DUB, label = "English dub"),
                ),
            )
        }
        val defaultSeasonId = AnimeCanonicalId.formatSeasonId(media.id, AnimeCanonicalId.AUDIO_SUB)
        val mappings = episodeMetadata?.getMappings(media.id)
        val artwork = mappings?.artwork ?: AniZipArtwork()
        val firstPage = buildEnrichedEpisodePage(
            media = media,
            audio = AnimeCanonicalId.AUDIO_SUB,
            page = 1,
            preloadedEpisodes = mappings?.episodes,
        )

        val backdrop = AnimeParsing.firstValidHttpUrl(
            media.bannerImage,
            artwork.fanart,
            artwork.banner,
            media.coverImageExtraLarge,
            media.coverImageLarge,
            media.coverImageMedium,
            artwork.poster,
        )
        val poster = AnimeParsing.firstValidHttpUrl(
            media.coverImageExtraLarge,
            media.coverImageLarge,
            media.coverImageMedium,
            artwork.poster,
            media.bannerImage,
            artwork.fanart,
            artwork.banner,
        )

        return TitleDetail(
            id = parsed.toTitleId(),
            ott = Ott.ANIME,
            isSeries = true,
            title = media.displayName(),
            year = media.startDate.year.takeIf { it > 0 }?.toString().orEmpty(),
            rating = AniListMetadataClient.formatScore(media.averageScore),
            runtime = media.duration.takeIf { it > 0 }?.let { "$it min" }.orEmpty(),
            quality = "",
            desc = AnimeParsing.plain(media.description),
            backdrop = backdrop,
            poster = poster,
            langs = emptyList(),
            seasons = seasons,
            selectedSeasonId = defaultSeasonId,
            episodes = firstPage,
            suggest = emptyList(),
            epPosterTemplate = "",
            genres = media.genres,
            status = media.status,
            format = media.format,
        )
    }

    suspend fun season(rawSeasonId: String, page: Int = 1): EpisodePage {
        val parsed = AnimeCanonicalId.parseSeasonId(rawSeasonId)
        if (page !in 1..MAX_EPISODE_PAGE) {
            throw NetMirrorException.InvalidArgument("Invalid episode page: $page")
        }
        val media = metadata.get(parsed.anilistId)
        return buildEnrichedEpisodePage(media, parsed.audio, page)
    }

    suspend fun resolve(rawEpisodeId: String): StreamInfo =
        resolveInternal(rawEpisodeId, afterProvider = "", excludedProviders = emptyList())

    suspend fun recover(rawEpisodeId: String, failedStream: StreamInfo): StreamInfo =
        resolveInternal(
            rawEpisodeId = rawEpisodeId,
            afterProvider = failedStream.provider,
            excludedProviders = failedStream.failedProviders,
        )

    suspend fun recover(rawEpisodeId: String, failedProviders: List<String>): StreamInfo =
        resolveInternal(
            rawEpisodeId = rawEpisodeId,
            afterProvider = "",
            excludedProviders = failedProviders,
        )

    /**
     * Enriches the winning stream asynchronously once ExoPlayer reports a valid duration.
     * Optional network calls (Senshi episode skip fields, WebVTT chapters, AniSkip v2) run
     * strictly outside playback startup's critical path and never fail playback.
     */
    suspend fun skipTimes(rawEpisodeId: String, stream: StreamInfo, durationMs: Long): SkipRanges {
        var ranges = stream.skipRanges.forDuration(durationMs)
        if (durationMs <= 0L) return ranges
        val parsed = runCatching { AnimeCanonicalId.parseEpisodeId(rawEpisodeId) }.getOrNull() ?: return ranges
        val media = runCatching { metadata.get(parsed.anilistId) }.getOrNull() ?: return ranges

        if (stream.provider == AnimeReferenceProvider.KIND_SENSHI && media.idMal > 0 && (ranges.intro == null || ranges.outro == null)) {
            val senshi = providers.filterIsInstance<AnimeReferenceProvider>()
                .firstOrNull { it.name == AnimeReferenceProvider.KIND_SENSHI }
            if (senshi != null) {
                val senshiRanges = withTimeoutOrNull(2_000L) {
                    senshi.fetchSenshiSkipRanges(media.idMal, parsed.episode)
                }
                if (senshiRanges != null) {
                    ranges = ranges.fill(senshiRanges.forDuration(durationMs))
                }
            }
        }

        if (stream.chapterUrl.isNotBlank() && http != null && (ranges.intro == null || ranges.outro == null)) {
            val vtt = withTimeoutOrNull(2_000L) {
                try {
                    http.getText(
                        stream.chapterUrl,
                        headers = buildChapterHeaders(stream),
                        retryTransient = false,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    null
                }
            }
            if (!vtt.isNullOrBlank()) {
                ranges = ranges.fill(ChapterVttParser.parse(vtt).forDuration(durationMs))
            }
        }

        if (skipClient != null && media.idMal > 0 && (ranges.intro == null || ranges.outro == null)) {
            val aniSkip = skipClient.get(media.idMal, parsed.episode, parsed.audio, durationMs)
            ranges = ranges.fill(aniSkip.forDuration(durationMs))
        }
        return ranges
    }

    /**
     * Resolves the source that best delivers [qualityHeight] (0 or 9999 for the best available).
     * Playback takes the first good answer; a download is kept for good, so it compares sources
     * for a few seconds first.
     */
    suspend fun resolveForDownload(
        rawEpisodeId: String,
        qualityHeight: Int,
        pinnedProvider: String = "",
        excludedProviders: List<String> = emptyList(),
    ): StreamInfo {
        val parsed = AnimeCanonicalId.parseEpisodeId(rawEpisodeId)
        val media = metadata.get(parsed.anilistId)
        if (parsed.episode > media.airedEpisodes()) {
            throw NetMirrorException.InvalidArgument("Episode ${parsed.episode} is not released yet")
        }
        val eligible = providers
            .filter { if (pinnedProvider.isNotBlank()) it.name == pinnedProvider else it.name !in excludedProviders }
            .sortedBy(race::cost)
        val offers = mutableListOf<DownloadOffer>()
        coroutineScope {
            val channel = Channel<List<DownloadOffer>>(capacity = Channel.UNLIMITED)
            val jobs = eligible.mapIndexed { index, provider ->
                launch {
                    delay((index / 4) * 250L)
                    val start = System.nanoTime()
                    val found = try {
                        withTimeout(providerTimeoutMs) { provider.candidates(media, parsed.episode, parsed.audio) }
                    } catch (te: TimeoutCancellationException) {
                        emptyList()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        emptyList()
                    }.filter(::isPlayableStream).map { it.copy(provider = provider.name) }
                    race.record(provider.name, (System.nanoTime() - start) / 1_000_000, found.isNotEmpty())
                    channel.send(found.map { async { DownloadOffer.inspect(http, race.manifests, it) } }.awaitAll())
                }
            }
            var deadline = System.nanoTime() + concurrentTimeoutMs * 1_000_000
            for (answered in eligible.indices) {
                val remaining = (deadline - System.nanoTime()) / 1_000_000
                val found = withTimeoutOrNull(remaining) { channel.receive() } ?: break
                offers += found
                if (found.any { it.reachable }) {
                    val window = if (found.any { it.satisfies(qualityHeight) }) SATISFIED_WINDOW_MS else COMPARE_WINDOW_MS
                    deadline = minOf(deadline, System.nanoTime() + window * 1_000_000)
                }
            }
            jobs.forEach { it.cancel() }
        }
        val best = DownloadOffer.best(offers, qualityHeight, parsed.audio, race::rate)
            ?: throw NetMirrorException.SourceUnavailable("No available ${parsed.audio} source for episode ${parsed.episode}")
        return finalizeStream(
            best.stream.withVariantFor(qualityHeight),
            best.stream.provider,
            parsed.audio,
            excludedProviders,
        )
    }

    private suspend fun resolveInternal(
        rawEpisodeId: String,
        afterProvider: String,
        excludedProviders: List<String>,
    ): StreamInfo {
        val parsed = AnimeCanonicalId.parseEpisodeId(rawEpisodeId)
        val media = metadata.get(parsed.anilistId)
        if (parsed.episode > media.airedEpisodes()) {
            throw NetMirrorException.InvalidArgument("Episode ${parsed.episode} is not released yet")
        }
        return if (concurrent) {
            val excluded = buildSet {
                addAll(excludedProviders)
                if (afterProvider.isNotEmpty()) add(afterProvider)
            }
            if (excluded.isEmpty()) {
                race.cached(rawEpisodeId)?.let { return it }
            } else {
                // A recovery supersedes what was cached or is still resolving with fewer exclusions.
                resolving.detach { (id, other) -> id == rawEpisodeId && other != excluded && excluded.containsAll(other) }
                race.evict(rawEpisodeId)
                race.manifests.clear()
            }
            resolving.join(rawEpisodeId to excluded) { publish ->
                // A run that finished between the cache check and here has already answered.
                (if (excluded.isEmpty()) race.cached(rawEpisodeId) else null)
                    ?: resolveConcurrent(media, parsed.episode, parsed.audio, excluded)
                        .also { winner -> publish { race.save(rawEpisodeId, winner) } }
            }
        } else {
            resolveSequential(media, parsed.episode, parsed.audio, afterProvider, excludedProviders.toSet())
        }
    }

    private suspend fun resolveConcurrent(
        media: AnimeMedia,
        episode: Int,
        audio: String,
        excluded: Set<String>,
    ): StreamInfo {
        val eligible = providers.filter { it.name !in excluded }.sortedBy(race::cost)
        if (eligible.isEmpty()) {
            throw NetMirrorException.SourceUnavailable("No remaining $audio anime providers for episode $episode")
        }

        data class Outcome(
            val providerName: String,
            val stream: StreamInfo?,
            val error: Throwable?,
            val height: Int = 0,
        )

        val failedSnapshot = excluded.toList()
        return try {
            withTimeout(concurrentTimeoutMs) {
                coroutineScope {
                    val channel = Channel<Outcome>(capacity = eligible.size)
                    val jobs = eligible.mapIndexed { index, provider ->
                        launch {
                            delay((index / 4) * 250L)
                            val start = System.nanoTime()
                            val outcome = try {
                                val resolved = withTimeout(providerTimeoutMs) { provider.resolve(media, episode, audio) }
                                if (isPlayableStream(resolved)) {
                                    Outcome(provider.name, resolved, null, race.height(resolved))
                                } else {
                                    Outcome(provider.name, null, NetMirrorException.SourceUnavailable("No playable HLS or MP4 stream"))
                                }
                            } catch (ce: CancellationException) {
                                if (ce is TimeoutCancellationException) {
                                    Outcome(provider.name, null, ce)
                                } else {
                                    throw ce
                                }
                            } catch (t: Throwable) {
                                Outcome(provider.name, null, t)
                            }
                            race.record(provider.name, (System.nanoTime() - start) / 1000000, outcome.stream != null)
                            channel.trySend(outcome)
                        }
                    }

                    var sawTimeout = false
                    var winner: StreamInfo? = null
                    var best = -1
                    var deadline = 0L
                    for (attempt in eligible.indices) {
                        val outcome = if (winner == null) channel.receive() else {
                            val remaining = (deadline - System.nanoTime()) / 1000000
                            withTimeoutOrNull(remaining) { channel.receive() } ?: break
                        }
                        val stream = outcome.stream
                        if (stream != null && outcome.height > best) {
                            if (winner == null) deadline = System.nanoTime() + 450_000_000L
                            best = outcome.height
                            winner = finalizeStream(stream, outcome.providerName, audio, failedSnapshot)
                            if (best >= 1080) break
                        }
                        if (outcome.error is TimeoutCancellationException) sawTimeout = true
                    }
                    jobs.forEach { it.cancel() }
                    channel.close()

                    winner ?: if (sawTimeout) {
                        throw NetMirrorException.SourceUnavailable("Anime sources timed out for episode $episode")
                    } else {
                        throw NetMirrorException.SourceUnavailable("No available $audio source for episode $episode")
                    }
                }
            }
        } catch (te: TimeoutCancellationException) {
            throw NetMirrorException.SourceUnavailable("Anime sources timed out for episode $episode", te)
        }
    }

    private suspend fun resolveSequential(
        media: AnimeMedia,
        episode: Int,
        audio: String,
        afterProvider: String,
        excluded: Set<String>,
    ): StreamInfo {
        var startIdx = 0
        if (afterProvider.isNotEmpty()) {
            val idx = providers.indexOfFirst { it.name == afterProvider }
            if (idx >= 0) startIdx = idx + 1
        }
        val failedSnapshot = buildList {
            addAll(excluded)
            if (afterProvider.isNotEmpty() && afterProvider !in this) add(afterProvider)
        }
        for (i in startIdx until providers.size) {
            val provider = providers[i]
            if (provider.name in excluded) continue
            val resolved = try {
                withTimeout(providerTimeoutMs) {
                    provider.resolve(media, episode, audio)
                }
            } catch (ce: CancellationException) {
                if (ce is TimeoutCancellationException) {
                    null
                } else {
                    throw ce
                }
            } catch (_: Throwable) {
                null
            }
            if (resolved != null && isPlayableStream(resolved)) {
                return finalizeStream(resolved, provider.name, audio, failedSnapshot)
            }
        }
        throw NetMirrorException.SourceUnavailable("No available $audio source for episode $episode")
    }

    private fun isPlayableStream(stream: StreamInfo): Boolean {
        if (!AnimeParsing.validHttpUrl(stream.url)) return false
        val mime = stream.mimeType.ifBlank { AnimeParsing.streamMime("", stream.url) }
        return mime == AnimeParsing.MIME_HLS || mime == AnimeParsing.MIME_MP4
    }

    private fun finalizeStream(
        stream: StreamInfo,
        providerName: String,
        audio: String,
        failedProviders: List<String>,
    ): StreamInfo {
        val normalizedMime = stream.mimeType.ifBlank { AnimeParsing.streamMime("", stream.url) }
        val normalizedSubs = if (audio == AnimeCanonicalId.AUDIO_SUB && stream.subtitles.none { it.isDefault }) {
            var marked = false
            stream.subtitles.map { sub ->
                val lang = sub.language.lowercase(Locale.US)
                val isEng = lang == "en" || lang == "eng" || lang.startsWith("en-") || sub.label.equals("English", ignoreCase = true)
                if (!marked && isEng) {
                    marked = true
                    sub.copy(isDefault = true)
                } else {
                    sub
                }
            }
        } else {
            stream.subtitles
        }
        return stream.copy(
            mimeType = normalizedMime,
            subtitles = normalizedSubs,
            provider = providerName,
            failedProviders = failedProviders,
        )
    }

    private suspend fun buildEnrichedEpisodePage(
        media: AnimeMedia,
        audio: String,
        page: Int,
        preloadedEpisodes: Map<String, AniZipEpisodeInfo>? = null,
    ): EpisodePage {
        val base = buildBaseEpisodePage(media, audio, page)
        if (base.items.isEmpty()) return base
        val infoMap = preloadedEpisodes ?: episodeMetadata?.get(media.id) ?: return base
        if (infoMap.isEmpty()) return base

        val enriched = base.items.map { ep ->
            val info = infoMap[ep.num.toString()] ?: return@map ep
            val title = listOf("en", "x-jat", "ja")
                .firstNotNullOfOrNull { lang -> AnimeParsing.plain(info.titles[lang]).takeIf { it.isNotEmpty() } }
                ?: ep.title
            var desc = AnimeParsing.plain(info.summary)
            var still = ep.still
            // TVDB may use a different episode order; only borrow overview/artwork when numbers match.
            if (info.episodeNumber == ep.num) {
                if (desc.isEmpty()) desc = AnimeParsing.plain(info.overview)
                if (AnimeParsing.validHttpUrl(info.image)) still = info.image
            }
            val runtime = if (info.lengthMinutes > 0) "${info.lengthMinutes} min" else ep.runtime
            ep.copy(title = title, desc = desc, still = still, runtime = runtime)
        }
        return base.copy(items = enriched)
    }

    companion object {
        const val PAGE_SIZE = 50
        private const val MAX_EPISODES = 10_000
        private const val MAX_EPISODE_PAGE = 201
        private const val DEFAULT_PROVIDER_TIMEOUT_MS = 12_000L
        private const val DEFAULT_CONCURRENT_TIMEOUT_MS = 40_000L

        /** How long downloads keep comparing sources after the first usable one. */
        private const val COMPARE_WINDOW_MS = 8_000L

        /** The same, once a source has the requested quality, several languages and subtitles. */
        private const val SATISFIED_WINDOW_MS = 1_500L

        internal fun buildChapterHeaders(stream: StreamInfo): Map<String, String> {
            val merged = LinkedHashMap<String, String>()
            var hasReferer = false
            for ((rawKey, rawValue) in stream.headers) {
                val key = rawKey.trim()
                val value = rawValue.trim()
                if (key.isEmpty() || value.isEmpty()) continue
                if (key.equals("Referer", ignoreCase = true)) {
                    hasReferer = true
                }
                merged[key] = value
            }
            val referer = stream.referer.trim()
            if (!hasReferer && referer.isNotEmpty()) {
                merged["Referer"] = referer
            }
            return merged
        }

        internal fun buildBaseEpisodePage(media: AnimeMedia, audio: String, page: Int): EpisodePage {
            val total = media.airedEpisodes().coerceAtMost(MAX_EPISODES)
            val start = (page - 1) * PAGE_SIZE + 1
            val runtime = media.duration.takeIf { it > 0 }?.let { "$it min" }.orEmpty()
            val items = buildList {
                var ep = start
                while (ep <= total && ep < start + PAGE_SIZE) {
                    add(
                        EpisodeItem(
                            id = AnimeCanonicalId.formatEpisodeId(media.id, audio, ep),
                            num = ep,
                            title = "Episode $ep",
                            desc = "",
                            runtime = runtime,
                            still = media.heroImage(),
                        ),
                    )
                    ep++
                }
            }
            val nextPage = if (start + PAGE_SIZE <= total) page + 1 else null
            return EpisodePage(items = items, nextPage = nextPage)
        }

        fun createDefault(
            http: OkHttpClient,
            config: AnimeConfig = AnimeConfig(),
        ): AnimeService {
            val animeHttp = AnimeHttpClient(http)
            val providers = directAnimeProviders(animeHttp) + listOf(
                AnimeScraperProvider(AnimeScraperProvider.KIND_ANIMEGG, config.animeGgUrl, animeHttp),
                AnimeScraperProvider(AnimeScraperProvider.KIND_ANINEKO, config.aniNekoUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIKOTO, config.aniKotoUrl, animeHttp),
                AnimeScraperProvider(AnimeScraperProvider.KIND_ANIZONE, config.aniZoneUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIBD, config.aniBdUrl, animeHttp),
                AnimeReferenceProvider(
                    AnimeReferenceProvider.KIND_SENSHI,
                    config.senshiUrl,
                    animeHttp,
                    secondaryUrl = config.senshiSourcesUrl,
                ),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_KAA, config.kaaUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIMEDUNYA, config.animeDunyaUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIDBAPP, config.aniDbAppUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIMENOSUB, config.animeNoSubUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIMEONSEN, config.animeOnsenUrl, animeHttp),
                AnimeReferenceProvider(AnimeReferenceProvider.KIND_ANIWAVES, config.aniWavesUrl, animeHttp),
            )
            return AnimeService(
                metadata = AniListMetadataClient(config.aniListUrl, animeHttp),
                prefixSearch = KitsuPrefixSearch(config.kitsuSearchUrl, animeHttp),
                episodeMetadata = AniZipEpisodeMetadata(config.aniZipEpisodesUrl, animeHttp),
                skipClient = AniSkipClient(config.aniSkipUrl, animeHttp),
                providers = providers,
                http = animeHttp,
                concurrent = true,
            )
        }
    }
}
