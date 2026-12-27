package com.personal.mirror.data.download

import com.personal.mirror.MirrorApp
import com.personal.mirror.data.api.StreamVariant
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.util.Log
import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.anime.AnimeConfig
import com.personal.mirror.data.anime.AnimeEpisodeUxLogic
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.EpisodePage
import com.personal.mirror.data.api.ExternalSubtitleSpec
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.player.ExternalSubtitleTrack
import com.personal.mirror.player.StreamingConfig
import com.personal.mirror.player.SubtitleFetcher
import com.personal.mirror.player.TrackLogic
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

data class SeasonEnqueueResult(
    val addedCount: Int,
    val totalCount: Int,
)

class SeasonPaginationException(
    message: String,
    val loadedCount: Int,
    val pagesFetched: Int,
    cause: Throwable? = null,
) : IOException(message, cause)

data class EnqueueDownloadSpec(
    val ott: Ott,
    val contentId: String,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val stillUrl: String = "",
    val runtime: String = "",
    val qualityHeight: Int,
    val audioLang: String,
    /** Languages to keep; empty keeps every language. */
    val audioLangs: List<String> = emptyList(),
)

/**
 * Coordinates all offline video downloads:
 * - Parallel multi-download queue (1..6 simultaneous items) with parallel segment fetching
 * - Lossless MP4 transmuxing & export to public `Movies/Mirror` folder (accessible without the app)
 * - Automatic pause/resume across manual pauses, network drops, Wi-Fi-only switches, and process restarts
 * - Automatic mid-download HTTP 403/410 token refresh without losing downloaded segments
 * - Whole-season paginated batch enqueueing & smart auto-delete for watched episodes
 */
class DownloadManager(
    private val context: Context,
    private val db: MobileMirrorDatabase,
    private val api: NetMirrorClient,
    private val prefs: MobileAppPrefs,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val dbDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scheduleMutex = Mutex()

    private val http = ParallelSegmentDownloader.createDownloadHttpClient()
    private val downloader = ParallelSegmentDownloader(
        http,
        Media3SegmentCache { (context.applicationContext as? MirrorApp)?.mediaCache },
    )
    private val subtitleFetcher = SubtitleFetcher(http)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val manualPauseKeys = ConcurrentHashMap.newKeySet<String>()
    private val cancelledKeys = ConcurrentHashMap.newKeySet<String>()

    private val _downloads = MutableStateFlow<List<DownloadEntry>>(emptyList())
    val downloads: StateFlow<List<DownloadEntry>> = _downloads.asStateFlow()

    private val _liveMetrics = MutableStateFlow<Map<String, LiveDownloadMetrics>>(emptyMap())
    val liveMetrics: StateFlow<Map<String, LiveDownloadMetrics>> = _liveMetrics.asStateFlow()

    private val _isOnline = MutableStateFlow(true)
    val isOnline: StateFlow<Boolean> = _isOnline.asStateFlow()

    private val _isWifi = MutableStateFlow(false)
    val isWifi: StateFlow<Boolean> = _isWifi.asStateFlow()

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    init {
        refreshNetworkState()
        registerNetworkCallback()
        scope.launch {
            hydrateFromDatabase()
        }
        // Re-evaluate queue whenever download prefs (wifiOnly, concurrency) change.
        scope.launch {
            prefs.downloadPrefs.collect {
                onConstraintsChanged()
            }
        }
    }

    fun findEntry(ott: Ott, contentId: String): DownloadEntry? {
        val key = DownloadEntry.downloadKey(ott, contentId)
        return _downloads.value.firstOrNull { it.key == key }
    }

    fun findCompleted(ott: Ott, contentId: String): DownloadEntry? {
        val entry = findEntry(ott, contentId) ?: return null
        if (entry.status != DownloadStatus.COMPLETED) return null
        return if (PublicMediaStorage.isPlayableMediaPresent(context, entry)) entry else null
    }

    fun completedEpisodesForTitle(ott: Ott, titleId: String): List<DownloadEntry> =
        _downloads.value
            .filter { it.ott == ott && it.titleId == titleId && it.status == DownloadStatus.COMPLETED }
            .sortedWith(compareBy<DownloadEntry> { it.seasonNum }.thenBy { it.episodeNum })

    fun storageStats(): StorageStats =
        PublicMediaStorage.getStorageStats(context, _downloads.value)

    /**
     * Probes available qualities (HLS variants with estimated sizes or direct MP4 length)
     * and audio options before downloading. Keyless anime falls back across providers if the
     * first resolved source returns a broken manifest or expired link.
     */
    suspend fun probeOptions(ott: Ott, contentId: String): DownloadProbeResult = withContext(Dispatchers.IO) {
        val userAgent = effectiveUserAgent(ott)
        runWithAnimeProviderFallback(
            ott = ott,
            resolve = { failed ->
                api.resolveForDownload(ott, contentId, qualityHeight = 0, excludedProviders = failed)
            },
            attempt = { stream ->
                val authOrigin = DownloadHeaders.originKey(stream.url)
                val referer = effectiveReferer(ott, stream)
                if (!StreamingConfig.isHlsStream(stream.url, stream.mimeType)) {
                    val files = stream.variants.ifEmpty { listOf(StreamVariant(stream.height, stream.url)) }
                    val sizes = files.map { file ->
                        async {
                            try {
                                downloader.probeContentLength(file.url, referer, userAgent, stream.headers, authOrigin)
                            } catch (te: TokenExpiredDownloadException) {
                                throw te
                            } catch (io: IOException) {
                                val msg = io.message.orEmpty()
                                if (msg.contains("non-media", ignoreCase = true) || msg.contains("HTTP 404")) throw io
                                0L
                            }
                        }
                    }.awaitAll()
                    DownloadProbeResult(
                        qualities = files.zip(sizes) { file, bytes ->
                            DownloadProbeOption(
                                height = file.height,
                                label = if (file.height > 0) "${file.height}p" else "Best (MP4)",
                                bandwidthBps = 0L,
                                estimatedBytes = bytes,
                            )
                        },
                        audioTracks = emptyList(),
                        subtitleCount = stream.subtitles.size,
                        durationSec = 0.0,
                    )
                } else {
                    val masterBody = downloader.fetchText(
                        url = stream.url,
                        referer = referer,
                        userAgent = userAgent,
                        extraHeaders = stream.headers,
                        authOrigin = authOrigin,
                    )
                    val master = HlsManifestParser.parseMaster(masterBody, stream.url)
                    if (master.variants.isEmpty()) {
                        throw IllegalStateException("No playable video stream found")
                    }

                    val sampleVariant = master.variants.first()
                    val mediaBody = if (master.isDirectMediaPlaylist) {
                        masterBody
                    } else {
                        runCatching {
                            downloader.fetchText(
                                url = sampleVariant.url,
                                referer = referer,
                                userAgent = userAgent,
                                extraHeaders = stream.headers,
                                authOrigin = authOrigin,
                            )
                        }.getOrElse { err ->
                            if (err is TokenExpiredDownloadException || err is CancellationException) throw err
                            if (ott == Ott.ANIME) throw err
                            null
                        }
                    }
                    val parsedMedia = mediaBody?.takeIf { it.isNotBlank() }
                        ?.let { HlsManifestParser.parseMediaPlaylist(it, sampleVariant.url) }
                    if (ott == Ott.ANIME && (parsedMedia == null || parsedMedia.segments.isEmpty())) {
                        throw IllegalStateException("Anime video playlist has no media segments")
                    }
                    val durationSec = parsedMedia?.totalDurationSec ?: 0.0

                    // Advertised bandwidth is often far off, so measure a few segments instead.
                    suspend fun sizeOf(playlist: HlsMediaPlaylist): Long =
                        measurePlaylist(playlist, referer, userAgent, stream.headers, authOrigin)
                    suspend fun load(url: String): HlsMediaPlaylist? = try {
                        val body = downloader.fetchText(url, referer, userAgent, stream.headers, authOrigin)
                        HlsManifestParser.parseMediaPlaylist(body, url).takeIf { it.segments.isNotEmpty() }
                    } catch (_: IOException) {
                        null
                    }
                    val tiers = master.variants.distinctBy { it.height }
                    val sizes = tiers.map { v ->
                        async {
                            val playlist = if (v.url == sampleVariant.url) parsedMedia else load(v.url)
                            playlist?.let { sizeOf(it) } ?: 0L
                        }
                    }
                    // Renditions share one bitrate in practice, so one language is representative.
                    val audioBytes = master.audioTracks.firstOrNull()?.let { load(it.url) }?.let { sizeOf(it) } ?: 0L
                    val qualities = tiers.zip(sizes.awaitAll()) { v, bytes ->
                        DownloadProbeOption(
                            height = v.height,
                            label = v.label,
                            bandwidthBps = v.bandwidth,
                            estimatedBytes = bytes,
                        )
                    }
                    val audioOptions = master.audioTracks
                        .distinctBy { it.url }
                        .groupBy { TrackLogic.normalizeLangCode(it.lang).ifEmpty { it.label } }
                        .map { (lang, tracks) ->
                            DownloadAudioOption(
                                lang = lang,
                                label = tracks.minBy { it.label.length }.label,
                                isDefault = tracks.any { it.isDefault },
                                bytes = audioBytes * tracks.size,
                            )
                        }
                    val totalSubs = ExternalSubtitleTrack.mergeUnique(stream.subtitles, master.subtitleTracks).size

                    DownloadProbeResult(
                        qualities = qualities,
                        audioTracks = audioOptions,
                        subtitleCount = totalSubs,
                        durationSec = durationSec,
                    )
                }
            },
        )
    }

    /** Extrapolates a playlist's size from a few of its segments; 0 when none could be measured. */
    private suspend fun measurePlaylist(
        playlist: HlsMediaPlaylist,
        referer: String,
        userAgent: String,
        headers: Map<String, String>,
        authOrigin: String?,
    ): Long = coroutineScope {
        val segments = playlist.segments
        if (segments.isEmpty()) return@coroutineScope 0L
        val sizes = listOf(0.2, 0.5, 0.8)
            .map { segments[(segments.size * it).toInt().coerceAtMost(segments.lastIndex)] }
            .map { seg ->
                async {
                    val bytes = try {
                        downloader.probeContentLength(seg.url, referer, userAgent, headers, authOrigin)
                    } catch (_: IOException) {
                        0L
                    }
                    bytes to seg.durationSec
                }
            }
            .awaitAll()
            .filter { it.first > 0L }
        val seconds = sizes.sumOf { it.second }
        if (seconds <= 0.0) 0L else (sizes.sumOf { it.first } / seconds * playlist.totalDurationSec).toLong()
    }

    fun enqueue(spec: EnqueueDownloadSpec) {
        scope.launch {
            enqueueInternal(listOf(spec))
        }
    }

    /**
     * Fetches all paginated episodes of [season] and enqueues every episode not already downloaded or queued.
     * Returns the newly enqueued count alongside the total episode count loaded.
     * Throws [SeasonPaginationException] if pagination fails, loops, or hits its safety cap before completing.
     */
    suspend fun enqueueSeason(
        detail: TitleDetail,
        season: SeasonInfo,
        alreadyLoadedEpisodes: List<EpisodeItem>,
        qualityHeight: Int,
        audioLang: String,
        audioLangs: List<String> = emptyList(),
    ): SeasonEnqueueResult = withContext(Dispatchers.IO) {
        val targetAnimeAudio = if (detail.ott == Ott.ANIME) {
            AnimeCanonicalId.audioOf(season.id)
                ?: AnimeCanonicalId.normalizeAudio(audioLang)
        } else {
            null
        }
        val effectiveSeasonId = if (targetAnimeAudio != null) {
            AnimeCanonicalId.withAudio(season.id, targetAnimeAudio)
        } else {
            season.id
        }
        val effectiveLoaded = if (targetAnimeAudio != null) {
            AnimeEpisodeUxLogic.remapEpisodesToAudio(alreadyLoadedEpisodes, targetAnimeAudio)
        } else {
            alreadyLoadedEpisodes
        }
        val effectiveAudioLang = if (targetAnimeAudio != null) {
            AnimeEpisodeUxLogic.audioLabel(targetAnimeAudio)
        } else {
            audioLang
        }
        val allEpisodes = loadFullSeasonEpisodes(
            ott = detail.ott,
            alreadyLoaded = effectiveLoaded,
            fetchPage = { page -> api.season(detail.ott, effectiveSeasonId, page = page) },
        )
        if (allEpisodes.isEmpty()) return@withContext SeasonEnqueueResult(addedCount = 0, totalCount = 0)

        val existing = _downloads.value.associateBy { it.key }
        val specs = buildList {
            for (ep in allEpisodes) {
                val key = DownloadEntry.downloadKey(detail.ott, ep.id)
                val cur = existing[key]
                if (cur != null && (cur.status == DownloadStatus.COMPLETED || cur.status.isPendingOrActive)) {
                    continue
                }
                add(
                    EnqueueDownloadSpec(
                        ott = detail.ott,
                        contentId = ep.id,
                        titleId = detail.id,
                        title = detail.title,
                        isSeries = true,
                        poster = detail.poster,
                        backdrop = detail.backdrop,
                        seasonId = effectiveSeasonId,
                        seasonNum = season.number,
                        episodeNum = ep.num,
                        episodeTitle = ep.title,
                        stillUrl = ep.still,
                        runtime = ep.runtime,
                        qualityHeight = qualityHeight,
                        audioLang = effectiveAudioLang,
                        audioLangs = audioLangs,
                    ),
                )
            }
        }
        if (specs.isNotEmpty()) {
            enqueueInternal(specs)
        }
        SeasonEnqueueResult(addedCount = specs.size, totalCount = allEpisodes.size)
    }

    fun pause(ott: Ott, contentId: String, reason: String = "") {
        val key = DownloadEntry.downloadKey(ott, contentId)
        manualPauseKeys.add(key)
        scope.launch {
            activeJobs[key]?.cancelAndJoin()
            if (!manualPauseKeys.contains(key)) return@launch
            val current = _downloads.value.firstOrNull { it.key == key } ?: return@launch
            if (current.status == DownloadStatus.COMPLETED) return@launch
            updateEntry(
                current.copy(
                    status = DownloadStatus.PAUSED,
                    errorMessage = reason,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            clearLiveMetrics(key)
            scheduleNext()
        }
    }

    fun resume(ott: Ott, contentId: String) {
        val key = DownloadEntry.downloadKey(ott, contentId)
        manualPauseKeys.remove(key)
        cancelledKeys.remove(key)
        scope.launch {
            val current = _downloads.value.firstOrNull { it.key == key } ?: return@launch
            if (current.status == DownloadStatus.COMPLETED || current.status.isActive) return@launch
            updateEntry(
                current.copy(
                    status = DownloadStatus.QUEUED,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
            scheduleNext()
        }
    }

    /** Moves a queued download to the front of the queue. */
    fun downloadNext(ott: Ott, contentId: String) {
        val key = DownloadEntry.downloadKey(ott, contentId)
        scope.launch {
            val queued = _downloads.value.filter { it.status == DownloadStatus.QUEUED }
            val entry = queued.firstOrNull { it.key == key } ?: return@launch
            updateEntry(entry.copy(createdAt = queued.minOf { it.createdAt } - 1))
            scheduleNext()
        }
    }

    fun pauseAll(reason: String = "") {
        scope.launch {
            val targets = _downloads.value.filter { it.status.isPendingOrActive || it.status.isWaiting }
            targets.forEach { entry ->
                manualPauseKeys.add(entry.key)
                activeJobs[entry.key]?.cancelAndJoin()
                clearLiveMetrics(entry.key)
                updateEntry(
                    entry.copy(
                        status = DownloadStatus.PAUSED,
                        errorMessage = reason,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    fun resumeAll() {
        scope.launch {
            val targets = _downloads.value.filter { it.status.isResumable }
            targets.forEach { entry ->
                manualPauseKeys.remove(entry.key)
                cancelledKeys.remove(entry.key)
                updateEntry(
                    entry.copy(
                        status = DownloadStatus.QUEUED,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            scheduleNext()
        }
    }

    fun cancelAllActive() {
        scope.launch {
            val targets = _downloads.value.filter { it.status != DownloadStatus.COMPLETED }
            targets.forEach { deleteInternal(it.ott, it.contentId) }
        }
    }

    fun delete(ott: Ott, contentId: String) {
        scope.launch {
            deleteInternal(ott, contentId)
            scheduleNext()
        }
    }

    fun deleteSeriesDownloads(ott: Ott, titleId: String) {
        scope.launch {
            val targets = _downloads.value.filter { it.ott == ott && it.titleId == titleId }
            targets.forEach { deleteInternal(it.ott, it.contentId) }
            scheduleNext()
        }
    }

    /**
     * Called when playback marks a movie/episode completed; deletes it automatically if Smart Auto-Delete is on.
     */
    fun onContentWatchedCompleted(ott: Ott, contentId: String) {
        if (!prefs.currentDownloadPrefs().autoDeleteWatched) return
        val entry = findEntry(ott, contentId) ?: return
        if (entry.status == DownloadStatus.COMPLETED) {
            delete(ott, contentId)
        }
    }

    /** Called after user verifies OTP so any downloads paused/failed for expired session resume automatically. */
    fun onTokenRefreshed() {
        scope.launch {
            val expired = _downloads.value.filter { it.needsOtpVerification }
            if (expired.isEmpty()) return@launch
            expired.forEach { entry ->
                manualPauseKeys.remove(entry.key)
                cancelledKeys.remove(entry.key)
                updateEntry(
                    entry.copy(
                        status = DownloadStatus.QUEUED,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            scheduleNext()
        }
    }

    private suspend fun hydrateFromDatabase() {
        val loaded = withContext(dbDispatcher) { db.getAllDownloads() }
        val now = System.currentTimeMillis()
        val recovered = loaded.map { entry ->
            when {
                entry.status.isActive -> {
                    val paused = entry.copy(
                        status = DownloadStatus.PAUSED,
                        errorMessage = "Paused when app closed · Tap to resume",
                        updatedAt = now,
                    )
                    withContext(dbDispatcher) { db.upsertDownload(paused) }
                    paused
                }
                entry.status == DownloadStatus.COMPLETED && !PublicMediaStorage.isPlayableMediaPresent(context, entry) -> {
                    // External file was deleted outside Mirror (e.g. Gallery/Files).
                    val missing = entry.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = "File removed from device storage",
                        updatedAt = now,
                    )
                    withContext(dbDispatcher) { db.upsertDownload(missing) }
                    missing
                }
                else -> entry
            }
        }
        _downloads.value = recovered
        // Auto-resume queued/waiting items if network constraints are already satisfied.
        onConstraintsChanged()
    }

    private suspend fun enqueueInternal(specs: List<EnqueueDownloadSpec>) {
        val baseNow = System.currentTimeMillis()
        specs.forEachIndexed { idx, spec ->
            val key = DownloadEntry.downloadKey(spec.ott, spec.contentId)
            manualPauseKeys.remove(key)
            cancelledKeys.remove(key)
            val workDir = File(
                PublicMediaStorage.downloadsWorkRoot(context),
                "${spec.ott.code}_${HlsManifestParser.sanitizeFileName(spec.contentId, 48)}",
            ).apply { mkdirs() }
            val normalizedSeasonId = if (spec.ott == Ott.ANIME) {
                runCatching { AnimeCanonicalId.parseEpisodeId(spec.contentId).toSeasonId() }
                    .getOrDefault(spec.seasonId)
            } else {
                spec.seasonId
            }
            val normalizedAudioLang = effectiveAudioLabel(spec.ott, spec.contentId, spec.audioLang)
            val existing = _downloads.value.firstOrNull { it.key == key }
            val entry = if (existing != null && existing.status != DownloadStatus.COMPLETED) {
                existing.copy(
                    status = DownloadStatus.QUEUED,
                    seasonId = normalizedSeasonId,
                    qualityHeight = spec.qualityHeight,
                    audioLang = normalizedAudioLang,
                    audioLangs = spec.audioLangs.joinToString(","),
                    localDir = existing.localDir.ifBlank { workDir.absolutePath },
                    errorMessage = "",
                    updatedAt = baseNow + idx,
                )
            } else {
                DownloadEntry(
                    ott = spec.ott,
                    contentId = spec.contentId,
                    titleId = spec.titleId,
                    title = spec.title,
                    isSeries = spec.isSeries,
                    poster = spec.poster,
                    backdrop = spec.backdrop,
                    seasonId = normalizedSeasonId,
                    seasonNum = spec.seasonNum,
                    episodeNum = spec.episodeNum,
                    episodeTitle = spec.episodeTitle,
                    stillUrl = spec.stillUrl,
                    runtime = spec.runtime,
                    status = DownloadStatus.QUEUED,
                    qualityHeight = spec.qualityHeight,
                    audioLang = normalizedAudioLang,
                    audioLangs = spec.audioLangs.joinToString(","),
                    localDir = workDir.absolutePath,
                    createdAt = baseNow + idx,
                    updatedAt = baseNow + idx,
                )
            }
            updateEntry(entry)
        }
        scheduleNext()
    }

    private suspend fun deleteInternal(ott: Ott, contentId: String) {
        val key = DownloadEntry.downloadKey(ott, contentId)
        cancelledKeys.add(key)
        manualPauseKeys.remove(key)
        activeJobs[key]?.cancelAndJoin()
        clearLiveMetrics(key)
        val entry = _downloads.value.firstOrNull { it.key == key }
        _downloads.update { list -> list.filterNot { it.key == key } }
        withContext(dbDispatcher) {
            db.deleteDownload(ott, contentId)
        }
        if (entry != null) {
            withContext(Dispatchers.IO) {
                PublicMediaStorage.deleteDownloadFiles(context, entry)
            }
        }
    }

    private suspend fun onConstraintsChanged() {
        refreshNetworkState()
        val online = _isOnline.value
        val wifi = _isWifi.value
        val wifiOnly = prefs.currentDownloadPrefs().wifiOnly

        if (!online) {
            pauseActiveForConstraint(DownloadStatus.WAITING_NETWORK, "Waiting for internet connection")
            return
        }
        if (wifiOnly && !wifi) {
            pauseActiveForConstraint(DownloadStatus.WAITING_WIFI, "Waiting for Wi-Fi")
            return
        }

        // Network constraints satisfied -> wake any waiting downloads back to QUEUED.
        val waiting = _downloads.value.filter { it.status.isWaiting }
        waiting.forEach { entry ->
            updateEntry(
                entry.copy(
                    status = DownloadStatus.QUEUED,
                    errorMessage = "",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        scheduleNext()
    }

    private suspend fun pauseActiveForConstraint(waitingStatus: DownloadStatus, message: String) {
        val toWait = _downloads.value.filter { it.status.isPendingOrActive }
        toWait.forEach { entry ->
            activeJobs[entry.key]?.cancelAndJoin()
            clearLiveMetrics(entry.key)
            updateEntry(
                entry.copy(
                    status = waitingStatus,
                    errorMessage = message,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    private suspend fun scheduleNext(): Unit = scheduleMutex.withLock {
        refreshNetworkState()
        val dlPrefs = prefs.currentDownloadPrefs()
        val online = _isOnline.value
        val wifi = _isWifi.value

        if (!online) {
            pauseActiveForConstraint(DownloadStatus.WAITING_NETWORK, "Waiting for internet connection")
            return@withLock
        }
        if (dlPrefs.wifiOnly && !wifi) {
            pauseActiveForConstraint(DownloadStatus.WAITING_WIFI, "Waiting for Wi-Fi")
            return@withLock
        }

        val maxConcurrent = dlPrefs.maxConcurrentDownloads.coerceIn(1, DownloadPrefs.MAX_CONCURRENT)
        // Retain cancelling jobs until their file handles have been released.

        val slots = (maxConcurrent - activeJobs.size).coerceAtLeast(0)
        if (slots <= 0) return@withLock

        val nextQueued = _downloads.value
            .filter { it.status == DownloadStatus.QUEUED && !activeJobs.containsKey(it.key) &&
                it.key !in manualPauseKeys && it.key !in cancelledKeys }
            .sortedBy { it.createdAt }
            .take(slots)

        if (nextQueued.isEmpty()) return@withLock

        DownloadForegroundService.start(context)

        for (entry in nextQueued) {
            val job = scope.launch(start = CoroutineStart.LAZY) {
                if (entry.key !in manualPauseKeys && entry.key !in cancelledKeys) runDownload(entry)
            }
            activeJobs[entry.key] = job
            job.invokeOnCompletion {
                clearLiveMetrics(entry.key)
                activeJobs.remove(entry.key, job)
                scope.launch { scheduleNext() }
            }
            job.start()
        }
    }

    private suspend fun runDownload(initialEntry: DownloadEntry) {
        val key = initialEntry.key
        var current = initialEntry
        val workDir = File(
            current.localDir.ifBlank {
                File(
                    PublicMediaStorage.downloadsWorkRoot(context),
                    "${current.ott.code}_${HlsManifestParser.sanitizeFileName(current.contentId, 48)}",
                ).absolutePath
            },
        ).apply { mkdirs() }
        val segDir = File(workDir, "segments").apply { mkdirs() }
        val subsDir = File(workDir, "subs").apply { mkdirs() }

        try {
            if (!PublicMediaStorage.hasEnoughFreeSpace(context)) {
                throw LowStorageException("Less than 300 MB free space on device")
            }

            current = current.copy(
                status = DownloadStatus.RESOLVING,
                audioLang = effectiveAudioLabel(current.ott, current.contentId, current.audioLang),
                localDir = workDir.absolutePath,
                errorMessage = "",
                updatedAt = System.currentTimeMillis(),
            )
            updateEntry(current)

            val userAgent = effectiveUserAgent(current.ott)
            val audioTag = effectiveAudioTag(current.ott, current.contentId)
            val finishedEntry = runWithAnimeProviderFallback(
                ott = current.ott,
                resolve = { failed -> resolveRawStream(current, failed) },
                onSwitchProvider = {
                    if (!_isOnline.value) throw IOException("Waiting for internet connection")
                    runCatching { segDir.deleteRecursively() }
                    segDir.mkdirs()
                    current = current.copy(
                        status = DownloadStatus.RESOLVING,
                        totalSegments = 0,
                        completedSegments = 0,
                        downloadedBytes = 0L,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis(),
                    )
                    updateEntry(current)
                },
                attempt = { stream ->
                    suspend fun run(stream: StreamInfo) = if (!StreamingConfig.isHlsStream(stream.url, stream.mimeType)) {
                        runDirectMp4Download(
                            stream = stream,
                            currentEntry = current,
                            workDir = workDir,
                            subsDir = subsDir,
                            userAgent = userAgent,
                            audioTag = audioTag,
                            onUpdate = { current = it },
                        )
                    } else {
                        runHlsDownload(
                            initialStream = stream,
                            currentEntry = current,
                            workDir = workDir,
                            segDir = segDir,
                            subsDir = subsDir,
                            userAgent = userAgent,
                            audioTag = audioTag,
                            onUpdate = { current = it },
                        )
                    }
                    try {
                        run(stream)
                    } catch (e: IOException) {
                        // Links often expire mid-download. Ask the same source once more before
                        // switching, because switching throws away everything fetched so far.
                        val worthRetrying = current.ott == Ott.ANIME && e !is LowStorageException &&
                            current.downloadedBytes > 0L && _isOnline.value
                        if (!worthRetrying) throw e
                        run(resolveRawStream(current, emptyList(), stream.provider))
                    }
                },
            )

            updateEntry(finishedEntry)
            DownloadForegroundService.notifyCompleted(context, finishedEntry)
        } catch (ce: CancellationException) {
            // Do not overwrite status if user manually paused, cancelled, or network constraint changed.
            if (!manualPauseKeys.contains(key) && !cancelledKeys.contains(key)) {
                val latest = _downloads.value.firstOrNull { it.key == key }
                if (latest != null && latest.status.isActive) {
                    updateEntry(
                        latest.copy(
                            status = DownloadStatus.PAUSED,
                            updatedAt = System.currentTimeMillis(),
                        ),
                    )
                }
            }
            throw ce
        } catch (noTok: NetMirrorException.NoToken) {
            if (current.ott.requiresToken) {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.PAUSED,
                        errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            } else {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = "Source unavailable · Tap to retry",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        } catch (tokExp: TokenExpiredDownloadException) {
            Log.w(TAG, "Unrecoverable stream token expiry for ${current.key}: ${tokExp.message}")
            if (current.ott.requiresToken) {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.PAUSED,
                        errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            } else {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = "Source link expired or unavailable · Tap to retry",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        } catch (low: LowStorageException) {
            updateEntry(
                current.copy(
                    status = DownloadStatus.PAUSED,
                    errorMessage = low.message ?: "Low device storage",
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        } catch (t: Throwable) {
            Log.w(TAG, "Download failed for ${current.key}: ${t.message}", t)
            refreshNetworkState()
            if (!_isOnline.value) {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.WAITING_NETWORK,
                        errorMessage = "Waiting for internet connection",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            } else {
                updateEntry(
                    current.copy(
                        status = DownloadStatus.FAILED,
                        errorMessage = t.message ?: "Download failed",
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
        }
    }

    private suspend fun runDirectMp4Download(
        stream: StreamInfo,
        currentEntry: DownloadEntry,
        workDir: File,
        subsDir: File,
        userAgent: String,
        audioTag: String,
        onUpdate: (DownloadEntry) -> Unit,
    ): DownloadEntry {
        val key = currentEntry.key
        var current = currentEntry
        val referer = effectiveReferer(current.ott, stream)
        val authOrigin = DownloadHeaders.originKey(stream.url)
        val probedBytes = runCatching {
            downloader.probeContentLength(
                url = stream.url,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = stream.headers,
                authOrigin = authOrigin,
            )
        }.getOrElse { err ->
            if (err is TokenExpiredDownloadException || err is CancellationException) throw err
            0L
        }

        val thumbUrl = current.stillUrl.ifBlank { current.poster.ifBlank { current.backdrop } }
        val thumbFile = File(workDir, "thumb.jpg")
        val thumbReferer = if (current.ott == Ott.ANIME) "" else referer
        val localThumbPath = if (thumbUrl.isNotBlank() && downloader.downloadFile(thumbUrl, thumbFile, thumbReferer, userAgent)) {
            thumbFile.absolutePath
        } else if (thumbFile.exists() && thumbFile.length() > 0L) {
            thumbFile.absolutePath
        } else {
            current.localPosterPath
        }

        val savedSubs = downloadSubtitles(
            tracks = ExternalSubtitleTrack.mergeUnique(stream.subtitles, emptyList()),
            subsDir = subsDir,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = stream.headers,
            authOrigin = authOrigin,
        )
        val subsJson = LocalSubtitleTrack.encodeList(savedSubs)
        val resolvedAudioLabel = effectiveAudioLabel(current.ott, current.contentId, current.audioLang)

        current = current.copy(
            status = DownloadStatus.DOWNLOADING,
            qualityHeight = stream.height.takeIf { it > 0 } ?: current.qualityHeight,
            audioLang = resolvedAudioLabel,
            totalSegments = 0,
            completedSegments = 0,
            estimatedBytes = probedBytes,
            durationMs = 0L,
            localPosterPath = localThumbPath,
            subtitlesJson = subsJson,
            updatedAt = System.currentTimeMillis(),
        )
        onUpdate(current)
        updateEntry(current)

        val tempMp4 = File(workDir, "direct.mp4")
        val sourceKey = directSourceKey(stream.provider, stream.url)
        var lastDbFlushMs = 0L
        val dlResult = downloader.downloadDirectMedia(
            url = stream.url,
            target = tempMp4,
            sourceKey = sourceKey,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = stream.headers,
            authOrigin = authOrigin,
            expectedBytes = probedBytes,
            checkStorageOk = { PublicMediaStorage.hasEnoughFreeSpace(context) },
            onProgress = { progress ->
                val now = System.currentTimeMillis()
                _liveMetrics.update { map ->
                    map + (key to LiveDownloadMetrics(bytesPerSecond = progress.bytesPerSecond, activeWorkers = 1))
                }
                current = current.copy(
                    downloadedBytes = progress.downloadedBytes,
                    estimatedBytes = if (progress.estimatedBytes > 0L) progress.estimatedBytes else current.estimatedBytes,
                    updatedAt = now,
                )
                onUpdate(current)
                val flushDb = now - lastDbFlushMs >= 1_500L
                if (flushDb) lastDbFlushMs = now
                updateEntryMemoryAndOptionalDb(current, persistToDb = flushDb)
            },
        )

        val dlPrefs = prefs.currentDownloadPrefs()
        val relDir = HlsManifestParser.buildPublicRelativeDir(current.title, current.isSeries)
        val baseName = HlsManifestParser.buildPublicMediaBaseName(
            title = current.title,
            isSeries = current.isSeries,
            seasonNum = current.seasonNum,
            episodeNum = current.episodeNum,
            episodeTitle = current.episodeTitle,
            qualityHeight = stream.height,
            audioTag = audioTag,
        )
        val companionSrt = File(subsDir, "default.srt").takeIf { it.exists() }
        val published = PublicMediaStorage.publishMp4(
            context = context,
            tempMp4 = dlResult.file,
            relativeDir = relDir,
            baseFileName = baseName,
            exportToGallery = dlPrefs.exportToGallery,
            companionSrtFile = companionSrt,
        )
        runCatching { dlResult.file.delete() }
        runCatching { File(workDir, "direct.mp4.part.meta").delete() }

        return current.copy(
            status = DownloadStatus.COMPLETED,
            downloadedBytes = published.sizeBytes,
            estimatedBytes = published.sizeBytes,
            playableUri = published.playableUri,
            publicFilePath = published.publicDisplayPath,
            isMp4 = true,
            errorMessage = "",
            updatedAt = System.currentTimeMillis(),
        ).also(onUpdate)
    }

    private suspend fun runHlsDownload(
        initialStream: StreamInfo,
        currentEntry: DownloadEntry,
        workDir: File,
        segDir: File,
        subsDir: File,
        userAgent: String,
        audioTag: String,
        onUpdate: (DownloadEntry) -> Unit,
    ): DownloadEntry {
        val key = currentEntry.key
        var current = currentEntry
        val resolved = parseHlsPlaylists(current, initialStream, userAgent)

        val resolvedHeight = resolved.variant.height.takeIf { it > 0 } ?: current.qualityHeight
        val resolvedAudioLabel = if (current.ott == Ott.ANIME) {
            effectiveAudioLabel(current.ott, current.contentId, current.audioLang)
        } else {
            when {
                resolved.audioTracks.size > 1 -> "${resolved.audioTracks.size} languages"
                resolved.audioTracks.size == 1 -> resolved.audioTracks.first().track.label
                else -> current.audioLang
            }
        }
        val totalDurationMs = (resolved.videoPlaylist.totalDurationSec * 1000.0).toLong().coerceAtLeast(0L)
        // Download thumbnail locally for crisp offline UI (never send stream credentials or anime referers).
        val thumbUrl = current.stillUrl.ifBlank { current.poster.ifBlank { current.backdrop } }
        val thumbFile = File(workDir, "thumb.jpg")
        val thumbReferer = if (current.ott == Ott.ANIME) "" else resolved.referer
        val localThumbPath = if (thumbUrl.isNotBlank() && downloader.downloadFile(thumbUrl, thumbFile, thumbReferer, userAgent)) {
            thumbFile.absolutePath
        } else if (thumbFile.exists() && thumbFile.length() > 0L) {
            thumbFile.absolutePath
        } else {
            current.localPosterPath
        }

        // Merge provider direct subtitles (VTT/SRT/ASS) with HLS master subtitles so offline playback has full switching.
        val mergedSubTracks = ExternalSubtitleTrack.mergeUnique(
            resolved.streamSubtitles,
            resolved.master.subtitleTracks,
        )
        val savedSubs = downloadSubtitles(
            tracks = mergedSubTracks,
            subsDir = subsDir,
            referer = resolved.referer,
            userAgent = userAgent,
            extraHeaders = resolved.headers,
            authOrigin = resolved.authOrigin,
        )
        val subsJson = LocalSubtitleTrack.encodeList(savedSubs)

        // Build combined video + optional audio segment task list.
        val tasks = ArrayList<SegmentDownloadTask>()
        val videoInitName = resolved.videoPlaylist.initMapUrl?.let { "v_init.mp4" }
        if (resolved.videoPlaylist.initMapUrl != null) {
            tasks.add(
                SegmentDownloadTask(
                    index = tasks.size,
                    url = resolved.videoPlaylist.initMapUrl,
                    targetFile = File(segDir, videoInitName!!),
                ),
            )
        }
        val videoSegNames = ArrayList<String>(resolved.videoPlaylist.segments.size)
        for (seg in resolved.videoPlaylist.segments) {
            val name = String.format(Locale.US, "v_%05d.ts", seg.index)
            videoSegNames.add(name)
            tasks.add(
                SegmentDownloadTask(
                    index = tasks.size,
                    url = seg.url,
                    targetFile = File(segDir, name),
                    keyMethod = seg.keyMethod,
                    keyUri = seg.keyUri,
                    keyIvHex = seg.keyIvHex,
                    mediaSequence = seg.mediaSequence,
                ),
            )
        }

        data class PlannedAudioFiles(
            val track: HlsAudioTrack,
            val playlist: HlsMediaPlaylist,
            val initName: String?,
            val segNames: List<String>,
        )

        val usedAudioSlugs = HashSet<String>()
        fun makeAudioSlug(track: HlsAudioTrack): String {
            val raw = listOf(track.lang.trim(), track.label.trim())
                .filter { it.isNotEmpty() }
                .joinToString("_")
                .ifEmpty { "track" }
            val base = raw.lowercase(Locale.US)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .take(28)
                .ifEmpty { "track" }
            if (usedAudioSlugs.add(base)) return base
            var suffix = 2
            while (!usedAudioSlugs.add("${base}_$suffix")) suffix++
            return "${base}_$suffix"
        }

        val plannedAudio = ArrayList<PlannedAudioFiles>(resolved.audioTracks.size)
        resolved.audioTracks.forEachIndexed { trackIdx, resolvedAudio ->
            val audioPlaylist = resolvedAudio.playlist
            val slug = makeAudioSlug(resolvedAudio.track)
            val audioInitName = audioPlaylist.initMapUrl?.let { "a_${slug}_init.mp4" }
            if (audioPlaylist.initMapUrl != null) {
                tasks.add(
                    SegmentDownloadTask(
                        index = tasks.size,
                        url = audioPlaylist.initMapUrl,
                        targetFile = File(segDir, audioInitName!!),
                        audioTrackIndex = trackIdx,
                    ),
                )
            }
            val segNames = ArrayList<String>(audioPlaylist.segments.size)
            for (seg in audioPlaylist.segments) {
                val name = String.format(Locale.US, "a_%s_%05d.ts", slug, seg.index)
                segNames.add(name)
                tasks.add(
                    SegmentDownloadTask(
                        index = tasks.size,
                        url = seg.url,
                        targetFile = File(segDir, name),
                        keyMethod = seg.keyMethod,
                        keyUri = seg.keyUri,
                        keyIvHex = seg.keyIvHex,
                        mediaSequence = seg.mediaSequence,
                        audioTrackIndex = trackIdx,
                    ),
                )
            }
            plannedAudio.add(
                PlannedAudioFiles(
                    track = resolvedAudio.track,
                    playlist = audioPlaylist,
                    initName = audioInitName,
                    segNames = segNames,
                ),
            )
        }

        val isAnime = current.ott == Ott.ANIME
        val expectedVideoFingerprint = if (isAnime) {
            computeHlsVideoFingerprint(
                provider = resolved.provider,
                masterUrl = resolved.masterUrl,
                variant = resolved.variant,
                videoPlaylist = resolved.videoPlaylist,
            )
        } else {
            ""
        }
        val expectedAudioFingerprints = if (isAnime) {
            resolved.audioTracks.map { computeHlsAudioFingerprint(it.track, it.playlist) }
        } else {
            emptyList()
        }
        val staleReset = if (isAnime) {
            val stagingFingerprint = computeHlsStagingFingerprint(
                provider = resolved.provider,
                masterUrl = resolved.masterUrl,
                variant = resolved.variant,
                videoPlaylist = resolved.videoPlaylist,
                audioTracks = resolved.audioTracks.map { it.track to it.playlist },
            )
            prepareHlsStagingDir(segDir, stagingFingerprint)
        } else {
            false
        }

        current = current.copy(
            status = DownloadStatus.DOWNLOADING,
            qualityHeight = resolvedHeight,
            audioLang = resolvedAudioLabel,
            totalSegments = tasks.size,
            completedSegments = if (staleReset) 0 else current.completedSegments,
            downloadedBytes = if (staleReset) 0L else current.downloadedBytes,
            // Filled in from real segment sizes once every track has one.
            estimatedBytes = 0L,
            durationMs = totalDurationMs,
            localPosterPath = localThumbPath,
            subtitlesJson = subsJson,
            updatedAt = System.currentTimeMillis(),
        )
        onUpdate(current)
        updateEntry(current)

        val concurrency = if (_isWifi.value) {
            (WIFI_CONNECTIONS / activeJobs.size.coerceAtLeast(1)).coerceIn(4, 10)
        } else {
            4
        }

        var lastDbFlushMs = 0L
        val failedAudioTracks = java.util.concurrent.ConcurrentHashMap.newKeySet<Int>()
        val expectedVideoCount = resolved.videoPlaylist.segments.size
        val expectedVideoHasInit = resolved.videoPlaylist.initMapUrl != null
        val downloadedBytes = downloader.downloadSegments(
            initialTasks = tasks,
            animeEpisode = current.contentId.takeIf { isAnime },
            onDelivery = if (isAnime) { bytes, ms -> api.observeAnimeDelivery(resolved.masterUrl, bytes, ms) } else null,
            initialReferer = resolved.referer,
            userAgent = userAgent,
            concurrency = concurrency,
            extraHeaders = resolved.headers,
            authOrigin = resolved.authOrigin,
            checkStorageOk = { PublicMediaStorage.hasEnoughFreeSpace(context) },
            failedAudioTracksOut = failedAudioTracks,
            onRefreshStream = {
                Log.i(TAG, "Refreshing expired stream token mid-download for ${current.key}")
                val freshRaw = resolveRawStream(current, emptyList(), resolved.provider)
                if (isAnime &&
                    (freshRaw.provider != resolved.provider || !StreamingConfig.isHlsStream(freshRaw.url, freshRaw.mimeType))
                ) {
                    throw AnimeProviderChangedException(resolved.provider)
                }
                val fresh = parseHlsPlaylists(current, freshRaw, userAgent)
                val freshUrls = buildRefreshedHlsUrls(
                    ott = current.ott,
                    expectedProvider = resolved.provider,
                    expectedVideoFingerprint = expectedVideoFingerprint,
                    expectedVideoCount = expectedVideoCount,
                    expectedVideoHasInit = expectedVideoHasInit,
                    expectedAudio = plannedAudio.mapIndexed { idx, pa ->
                        ExpectedHlsAudioRef(
                            track = pa.track,
                            segmentCount = pa.playlist.segments.size,
                            hasInitMap = pa.initName != null,
                            fingerprint = expectedAudioFingerprints.getOrElse(idx) { "" },
                        )
                    },
                    freshProvider = fresh.provider,
                    freshMasterUrl = fresh.masterUrl,
                    freshVariant = fresh.variant,
                    freshVideoPlaylist = fresh.videoPlaylist,
                    freshAudio = fresh.audioTracks.map { it.track to it.playlist },
                    onDropAudioTrack = { trackIdx, label ->
                        Log.w(TAG, "Dropping audio track '$label' after token refresh mismatch")
                        failedAudioTracks.add(trackIdx)
                    },
                )
                RefreshedHlsBatch(
                    urls = freshUrls,
                    referer = fresh.referer,
                    headers = fresh.headers,
                    authOrigin = fresh.authOrigin,
                )
            },
            onProgress = { progress ->
                val now = System.currentTimeMillis()
                _liveMetrics.update { map ->
                    map + (
                        key to LiveDownloadMetrics(
                            bytesPerSecond = progress.bytesPerSecond,
                            activeWorkers = progress.activeWorkers,
                        )
                        )
                }
                current = current.copy(
                    completedSegments = progress.completedCount,
                    totalSegments = progress.totalCount,
                    downloadedBytes = progress.downloadedBytes,
                    estimatedBytes = progress.estimatedBytes,
                    updatedAt = now,
                )
                onUpdate(current)
                val flushDb = (now - lastDbFlushMs >= 1_500L) || progress.completedCount == progress.totalCount
                if (flushDb) lastDbFlushMs = now
                updateEntryMemoryAndOptionalDb(current, persistToDb = flushDb)
            },
        )

        val survivingAudio = plannedAudio
            .filterIndexed { idx, _ -> idx !in failedAudioTracks }
            .let { list ->
                if (list.isNotEmpty() && list.none { it.track.isDefault }) {
                    list.mapIndexed { idx, pa ->
                        if (idx == 0) pa.copy(track = pa.track.copy(isDefault = true)) else pa
                    }
                } else {
                    list
                }
            }
        if (plannedAudio.isNotEmpty() && survivingAudio.isEmpty()) {
            throw IllegalStateException("All audio tracks failed to download")
        }

        val videoM3u8File = File(segDir, "video.m3u8")
        videoM3u8File.writeText(
            HlsManifestParser.rewriteLocalMediaPlaylist(
                playlist = resolved.videoPlaylist,
                localSegmentNames = videoSegNames,
                localInitMapName = videoInitName,
            ),
        )
        val audioEntries = survivingAudio.mapIndexed { idx, pa ->
            val audioM3u8Name = "audio_$idx.m3u8"
            File(segDir, audioM3u8Name).writeText(
                HlsManifestParser.rewriteLocalMediaPlaylist(
                    playlist = pa.playlist,
                    localSegmentNames = pa.segNames,
                    localInitMapName = pa.initName,
                ),
            )
            pa.track to audioM3u8Name
        }
        val finalAudioLabel = if (current.ott == Ott.ANIME) {
            effectiveAudioLabel(current.ott, current.contentId, current.audioLang)
        } else {
            when {
                survivingAudio.size > 1 -> "${survivingAudio.size} languages"
                survivingAudio.size == 1 -> survivingAudio.first().track.label
                else -> current.audioLang
            }
        }
        val missingAudio = resolved.missingAudio +
            plannedAudio.filterIndexed { idx, _ -> idx in failedAudioTracks }.map { it.track.label }
        current = current.copy(audioLang = finalAudioLabel, missingAudio = missingAudio.joinToString(", "))
        onUpdate(current)
        val masterM3u8File = File(segDir, "master.m3u8")
        masterM3u8File.writeText(
            HlsManifestParser.rewriteLocalMasterPlaylist(
                variant = resolved.variant,
                videoPlaylistName = "video.m3u8",
                audioEntries = audioEntries,
            ),
        )

        return if (audioEntries.size > 1) {
            Log.i(TAG, "Preserving multi-audio local HLS (${audioEntries.size} audio tracks) for ${current.key}")
            current.copy(
                status = DownloadStatus.COMPLETED,
                completedSegments = tasks.size,
                downloadedBytes = downloadedBytes,
                estimatedBytes = downloadedBytes,
                playableUri = Uri.fromFile(masterM3u8File).toString(),
                publicFilePath = "",
                isMp4 = false,
                errorMessage = "",
                updatedAt = System.currentTimeMillis(),
            ).also(onUpdate)
        } else {
            current = current.copy(
                status = DownloadStatus.MUXING,
                completedSegments = tasks.size,
                downloadedBytes = downloadedBytes,
                updatedAt = System.currentTimeMillis(),
            )
            onUpdate(current)
            updateEntry(current)

            val tempMp4 = File(workDir, "remux_output.mp4")
            val remux = Mp4Remuxer.remuxLocalHlsToMp4(
                context = context,
                localMasterM3u8 = masterM3u8File,
                outputMp4 = tempMp4,
                onProgressPercent = { pct ->
                    _liveMetrics.update { map ->
                        map + (key to LiveDownloadMetrics(muxProgressPercent = pct))
                    }
                },
            )

            when (remux) {
                is RemuxResult.Success -> {
                    val dlPrefs = prefs.currentDownloadPrefs()
                    val relDir = HlsManifestParser.buildPublicRelativeDir(current.title, current.isSeries)
                    val baseName = HlsManifestParser.buildPublicMediaBaseName(
                        title = current.title,
                        isSeries = current.isSeries,
                        seasonNum = current.seasonNum,
                        episodeNum = current.episodeNum,
                        episodeTitle = current.episodeTitle,
                        qualityHeight = resolvedHeight,
                        audioTag = audioTag,
                    )
                    val companionSrt = File(subsDir, "default.srt").takeIf { it.exists() }
                    val published = PublicMediaStorage.publishMp4(
                        context = context,
                        tempMp4 = remux.mp4File,
                        relativeDir = relDir,
                        baseFileName = baseName,
                        exportToGallery = dlPrefs.exportToGallery,
                        companionSrtFile = companionSrt,
                    )
                    runCatching { remux.mp4File.delete() }
                    runCatching { segDir.deleteRecursively() }

                    current.copy(
                        status = DownloadStatus.COMPLETED,
                        downloadedBytes = published.sizeBytes,
                        estimatedBytes = published.sizeBytes,
                        durationMs = remux.durationMs.takeIf { it > 0L } ?: current.durationMs,
                        playableUri = published.playableUri,
                        publicFilePath = published.publicDisplayPath,
                        isMp4 = true,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis(),
                    ).also(onUpdate)
                }

                is RemuxResult.Failed -> {
                    Log.w(TAG, "MP4 remux fallback to local HLS for ${current.key}: ${remux.reason}")
                    current.copy(
                        status = DownloadStatus.COMPLETED,
                        downloadedBytes = downloadedBytes,
                        estimatedBytes = downloadedBytes,
                        playableUri = Uri.fromFile(masterM3u8File).toString(),
                        publicFilePath = "",
                        isMp4 = false,
                        errorMessage = "",
                        updatedAt = System.currentTimeMillis(),
                    ).also(onUpdate)
                }
            }
        }
    }

    private data class ResolvedAudioTrack(
        val track: HlsAudioTrack,
        val playlist: HlsMediaPlaylist,
    )

    private data class ResolvedPlaylists(
        val provider: String,
        val masterUrl: String,
        val referer: String,
        val headers: Map<String, String>,
        val authOrigin: String?,
        val streamSubtitles: List<ExternalSubtitleSpec>,
        val master: HlsMasterInfo,
        val variant: HlsVideoVariant,
        val videoPlaylist: HlsMediaPlaylist,
        val audioTracks: List<ResolvedAudioTrack>,
        /** Languages the source lists but whose playlists could not be loaded. */
        val missingAudio: List<String>,
    )

    private suspend fun resolveRawStream(
        entry: DownloadEntry,
        failedAnimeProviders: List<String>,
        pinnedProvider: String = "",
    ): StreamInfo {
        var attempt = 0
        while (true) {
            try {
                return api.resolveForDownload(
                    ott = entry.ott,
                    contentId = entry.contentId,
                    qualityHeight = entry.qualityHeight,
                    pinnedProvider = pinnedProvider,
                    excludedProviders = failedAnimeProviders,
                )
            } catch (te: TokenExpiredDownloadException) {
                if (attempt >= 1 || entry.ott == Ott.ANIME) throw te
                attempt++
                Log.i(TAG, "Retrying stream resolve once after HTTP ${te.statusCode} for ${entry.key}")
                kotlinx.coroutines.delay(350L)
            }
        }
    }

    private suspend fun parseHlsPlaylists(
        entry: DownloadEntry,
        stream: StreamInfo,
        userAgent: String,
    ): ResolvedPlaylists {
        val referer = effectiveReferer(entry.ott, stream)
        val authOrigin = DownloadHeaders.originKey(stream.url)
        val masterBody = downloader.fetchText(
            url = stream.url,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = stream.headers,
            authOrigin = authOrigin,
        )
        val master = HlsManifestParser.parseMaster(masterBody, stream.url)
        val variant = HlsManifestParser.selectVariant(master.variants, entry.qualityHeight)
            ?: throw IllegalStateException("No playable video stream found")

        val videoBody = if (master.isDirectMediaPlaylist) {
            masterBody
        } else {
            downloader.fetchText(
                url = variant.url,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = stream.headers,
                authOrigin = authOrigin,
            )
        }
        val videoPlaylist = HlsManifestParser.parseMediaPlaylist(videoBody, variant.url)
        if (videoPlaylist.segments.isEmpty()) {
            throw IllegalStateException("Video playlist has no media segments")
        }

        val preferredAudio = if (entry.ott == Ott.ANIME) {
            null
        } else {
            entry.audioLang.ifBlank { prefs.currentTrackPrefs().preferredAudio }
        }
        val declaredAudio = HlsManifestParser.keepLanguages(
            HlsManifestParser.selectAllAudio(master.audioTracks, variant.audioGroupId, preferredAudio),
            entry.audioLangs.split(',').filter(String::isNotBlank),
        )
        val gate = Semaphore(PLAYLIST_CONNECTIONS)
        val loaded = coroutineScope {
            declaredAudio.map { track ->
                async {
                    gate.withPermit {
                        track to loadAudioPlaylist(track, referer, userAgent, stream.headers, authOrigin)
                    }
                }
            }.awaitAll()
        }
        val resolvedAudio = loaded.mapNotNull { (track, res) ->
            res.getOrNull()?.let { ResolvedAudioTrack(track = track, playlist = it) }
        }
        val lastAudioFailure = loaded.firstNotNullOfOrNull { it.second.exceptionOrNull() }
        if (declaredAudio.isNotEmpty() && resolvedAudio.isEmpty() && lastAudioFailure != null) {
            throw lastAudioFailure
        }

        return ResolvedPlaylists(
            provider = stream.provider,
            masterUrl = stream.url,
            referer = referer,
            headers = stream.headers,
            authOrigin = authOrigin,
            streamSubtitles = stream.subtitles,
            master = master,
            variant = variant,
            videoPlaylist = videoPlaylist,
            audioTracks = resolvedAudio,
            missingAudio = loaded.filter { it.second.isFailure }.map { it.first.label },
        )
    }

    private suspend fun loadAudioPlaylist(
        track: HlsAudioTrack,
        referer: String,
        userAgent: String,
        headers: Map<String, String>,
        authOrigin: String?,
    ): Result<HlsMediaPlaylist> {
        var attempt = 0
        while (true) {
            try {
                val body = downloader.fetchText(track.url, referer, userAgent, headers, authOrigin)
                val playlist = HlsManifestParser.parseMediaPlaylist(body, track.url)
                if (playlist.segments.isEmpty()) throw IllegalStateException("Audio playlist is empty")
                return Result.success(playlist)
            } catch (te: TokenExpiredDownloadException) {
                throw te
            } catch (io: IOException) {
                if (++attempt >= PLAYLIST_ATTEMPTS) {
                    Log.w(TAG, "Audio track '${track.label}' unavailable: ${io.message}")
                    return Result.failure(io)
                }
                kotlinx.coroutines.delay(400L * attempt)
            } catch (empty: IllegalStateException) {
                Log.w(TAG, "Audio track '${track.label}' unavailable: ${empty.message}")
                return Result.failure(empty)
            }
        }
    }

    private fun effectiveUserAgent(ott: Ott): String =
        if (ott == Ott.ANIME) AnimeConfig.BROWSER_USER_AGENT else prefs.currentApiConfig().userAgent

    private fun effectiveReferer(ott: Ott, stream: StreamInfo): String =
        stream.referer.ifBlank { if (ott == Ott.ANIME) "" else prefs.currentApiConfig().streamReferer }

    private fun effectiveAudioLabel(ott: Ott, contentId: String, fallback: String): String =
        if (ott == Ott.ANIME) {
            val edition = AnimeCanonicalId.audioOf(contentId) ?: AnimeCanonicalId.AUDIO_SUB
            AnimeEpisodeUxLogic.audioLabel(edition)
        } else {
            fallback
        }

    private fun effectiveAudioTag(ott: Ott, contentId: String): String =
        if (ott == Ott.ANIME) {
            val edition = AnimeCanonicalId.audioOf(contentId) ?: AnimeCanonicalId.AUDIO_SUB
            AnimeEpisodeUxLogic.audioShortBadge(edition)
        } else {
            ""
        }

    private suspend fun downloadSubtitles(
        tracks: List<ExternalSubtitleTrack>,
        subsDir: File,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = null,
    ): List<LocalSubtitleTrack> {
        if (tracks.isEmpty()) return emptyList()
        val preferredSub = prefs.currentTrackPrefs().preferredSubtitle
        val saved = mutableListOf<LocalSubtitleTrack>()
        var wroteDefaultSrt = false

        tracks.forEachIndexed { idx, track ->
            val outVtt = File(subsDir, "sub_$idx.vtt")
            val safeSubHeaders = DownloadHeaders.sanitize(
                targetUrl = track.playlistUrl,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = extraHeaders,
                allowedAuthOrigin = authOrigin,
            )
            val cues = runCatching {
                subtitleFetcher.fetchCues(
                    track = track,
                    referer = "",
                    userAgent = userAgent,
                    headers = safeSubHeaders,
                )
            }.getOrDefault(emptyList())
            if (cues.isEmpty()) return@forEachIndexed

            val vttBody = buildString(cues.size * 64 + 16) {
                appendLine("WEBVTT")
                appendLine()
                cues.forEach { c ->
                    append(formatVttTimestamp(c.startMs))
                    append(" --> ")
                    appendLine(formatVttTimestamp(c.endMs))
                    appendLine(c.text)
                    appendLine()
                }
            }
            outVtt.writeText(vttBody)

            val matchesPref = preferredSub != null && TrackLogic.matchesLanguage(track.lang, track.label, preferredSub)
            if (!wroteDefaultSrt && (matchesPref || track.isDefault || TrackLogic.matchesLanguage(track.lang, track.label, "en"))) {
                val srt = HlsManifestParser.convertVttToSrt(vttBody)
                if (srt.isNotBlank()) {
                    File(subsDir, "default.srt").writeText(srt)
                    wroteDefaultSrt = true
                }
            }

            saved.add(
                LocalSubtitleTrack(
                    id = track.id,
                    label = track.label,
                    lang = track.lang,
                    localPath = outVtt.absolutePath,
                    isDefault = track.isDefault,
                ),
            )
        }
        return saved
    }

    private suspend fun updateEntry(entry: DownloadEntry) {
        currentCoroutineContext().ensureActive()
        updateEntryMemoryAndOptionalDb(entry, persistToDb = true)
    }

    private fun updateEntryMemoryAndOptionalDb(entry: DownloadEntry, persistToDb: Boolean) {
        _downloads.update { current ->
            val idx = current.indexOfFirst { it.key == entry.key }
            if (idx >= 0) {
                current.toMutableList().apply { set(idx, entry) }
            } else {
                listOf(entry) + current
            }
        }
        if (persistToDb) {
            scope.launch(dbDispatcher) {
                if (entry.key !in cancelledKeys) db.upsertDownload(entry)
            }
        }
    }

    private fun clearLiveMetrics(key: String) {
        _liveMetrics.update { it - key }
    }

    private fun refreshNetworkState() {
        val cm = connectivityManager ?: return
        val net = cm.activeNetwork
        val caps = net?.let { cm.getNetworkCapabilities(it) }
        val online = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        val wifi = caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true ||
            caps?.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) == true
        _isOnline.value = online
        _isWifi.value = wifi
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching {
            cm.registerNetworkCallback(
                req,
                object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scope.launch { onConstraintsChanged() }
                    }

                    override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                        scope.launch { onConstraintsChanged() }
                    }

                    override fun onLost(network: Network) {
                        scope.launch { onConstraintsChanged() }
                    }
                },
            )
        }
    }

    private fun formatVttTimestamp(ms: Long): String {
        val clamped = ms.coerceAtLeast(0L)
        val h = clamped / 3_600_000L
        val m = (clamped % 3_600_000L) / 60_000L
        val s = (clamped % 60_000L) / 1_000L
        val milli = clamped % 1_000L
        return String.format(Locale.US, "%02d:%02d:%02d.%03d", h, m, s, milli)
    }

    companion object {
        private const val TAG = "MirrorDownloadMgr"
        /** Segment requests shared by every active download on Wi-Fi. */
        private const val WIFI_CONNECTIONS = 24
        private const val PLAYLIST_CONNECTIONS = 6
        private const val PLAYLIST_ATTEMPTS = 3
        internal const val MAX_ANIME_PROVIDER_ATTEMPTS = 5
        internal const val MAX_SEASON_PAGES_DEFAULT = 20
        internal const val MAX_SEASON_PAGES_ANIME = 201 // matches AnimeService.MAX_EPISODE_PAGE (10,000 eps / 50 per page)
        internal const val HLS_STAGING_MARKER_FILE = ".hls_staging_key"

        internal data class ExpectedHlsAudioRef(
            val track: HlsAudioTrack,
            val segmentCount: Int,
            val hasInitMap: Boolean,
            val fingerprint: String,
        )

        internal class AnimeProviderChangedException(val failedProvider: String) :
            IOException("Anime source changed away from $failedProvider")

        internal suspend fun loadFullSeasonEpisodes(
            ott: Ott,
            alreadyLoaded: List<EpisodeItem>,
            maxPages: Int = if (ott == Ott.ANIME) MAX_SEASON_PAGES_ANIME else MAX_SEASON_PAGES_DEFAULT,
            fetchPage: suspend (page: Int) -> EpisodePage,
        ): List<EpisodeItem> {
            val loaded = linkedMapOf<String, EpisodeItem>()
            alreadyLoaded.forEach { loaded[it.id] = it }

            val effectiveMaxPages = maxPages.coerceAtLeast(1)
            val visitedPages = HashSet<Int>()
            var pageNum: Int? = 1
            var pagesFetched = 0

            while (pageNum != null && pagesFetched < effectiveMaxPages) {
                val currentPage = pageNum
                if (currentPage < 1) {
                    throw SeasonPaginationException(
                        message = "Invalid episode page $currentPage (${loaded.size} loaded). Try again.",
                        loadedCount = loaded.size,
                        pagesFetched = pagesFetched,
                    )
                }
                if (!visitedPages.add(currentPage)) {
                    throw SeasonPaginationException(
                        message = "Episode list looped at page $currentPage (${loaded.size} loaded). Try again later.",
                        loadedCount = loaded.size,
                        pagesFetched = pagesFetched,
                    )
                }
                val page = try {
                    fetchPage(currentPage)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    throw SeasonPaginationException(
                        message = "Couldn't load page $currentPage (${loaded.size} loaded). Check connection and retry.",
                        loadedCount = loaded.size,
                        pagesFetched = pagesFetched,
                        cause = t,
                    )
                }
                pagesFetched++
                if (page.items.isEmpty()) {
                    if (page.nextPage != null) {
                        throw SeasonPaginationException(
                            message = "Page $currentPage returned no episodes (${loaded.size} loaded). Try again.",
                            loadedCount = loaded.size,
                            pagesFetched = pagesFetched,
                        )
                    }
                    break
                }
                page.items.forEach { loaded[it.id] = it }
                val next = page.nextPage
                if (next != null) {
                    if (next < 1) {
                        throw SeasonPaginationException(
                            message = "Invalid episode page $next (${loaded.size} loaded). Try again.",
                            loadedCount = loaded.size,
                            pagesFetched = pagesFetched,
                        )
                    }
                    if (next in visitedPages) {
                        throw SeasonPaginationException(
                            message = "Episode list looped at page $next (${loaded.size} loaded). Try again later.",
                            loadedCount = loaded.size,
                            pagesFetched = pagesFetched,
                        )
                    }
                }
                pageNum = next
            }

            if (pageNum != null) {
                throw SeasonPaginationException(
                    message = "Season exceeded $effectiveMaxPages pages (${loaded.size} loaded). Download individual episodes instead.",
                    loadedCount = loaded.size,
                    pagesFetched = pagesFetched,
                )
            }
            return loaded.values.sortedBy { it.num }
        }

        internal fun directSourceKey(provider: String, url: String): String =
            sha256LengthPrefixed("direct-v1", provider.trim(), DownloadHeaders.sourceIdentity(url))

        internal fun computeHlsVideoFingerprint(
            provider: String,
            masterUrl: String,
            variant: HlsVideoVariant,
            videoPlaylist: HlsMediaPlaylist,
        ): String {
            val parts = ArrayList<String>(10 + videoPlaylist.segments.size * 7)
            parts.add("hls-video-v1")
            parts.add(provider.trim())
            parts.add(DownloadHeaders.sourceIdentity(masterUrl))
            parts.add(DownloadHeaders.sourceIdentity(variant.url))
            parts.add(variant.width.toString())
            parts.add(variant.height.toString())
            parts.add(variant.bandwidth.toString())
            parts.add(variant.audioGroupId)
            appendPlaylistFingerprintParts(parts, videoPlaylist)
            return sha256LengthPrefixed(parts)
        }

        internal fun computeHlsAudioFingerprint(
            track: HlsAudioTrack,
            playlist: HlsMediaPlaylist,
        ): String {
            val parts = ArrayList<String>(5 + playlist.segments.size * 7)
            parts.add("hls-audio-v1")
            parts.add(track.lang.trim().lowercase(Locale.US))
            parts.add(track.label.trim().lowercase(Locale.US))
            appendPlaylistFingerprintParts(parts, playlist)
            return sha256LengthPrefixed(parts)
        }

        internal fun computeHlsStagingFingerprint(
            provider: String,
            masterUrl: String,
            variant: HlsVideoVariant,
            videoPlaylist: HlsMediaPlaylist,
            audioTracks: List<Pair<HlsAudioTrack, HlsMediaPlaylist>>,
        ): String {
            val parts = ArrayList<String>(3 + audioTracks.size)
            parts.add("hls-staging-v1")
            parts.add(computeHlsVideoFingerprint(provider, masterUrl, variant, videoPlaylist))
            parts.add(audioTracks.size.toString())
            for ((track, playlist) in audioTracks) {
                parts.add(computeHlsAudioFingerprint(track, playlist))
            }
            return sha256LengthPrefixed(parts)
        }

        /**
         * Validates [segDir] against [expectedFingerprint] so staged HLS segment files are never
         * reused across different anime sources or variants. Returns true if stale files were wiped.
         */
        internal fun prepareHlsStagingDir(segDir: File, expectedFingerprint: String): Boolean {
            val markerFile = File(segDir, HLS_STAGING_MARKER_FILE)
            val existingFiles = segDir.listFiles().orEmpty()
            val savedFingerprint = if (markerFile.isFile) {
                runCatching { markerFile.readText().trim() }.getOrNull()
            } else {
                null
            }
            if (expectedFingerprint.isNotBlank() && savedFingerprint == expectedFingerprint) {
                return false
            }
            val hadStaleFiles = existingFiles.any { it.name != HLS_STAGING_MARKER_FILE }
            if (segDir.exists()) {
                if (!segDir.deleteRecursively() && segDir.exists() && segDir.listFiles().orEmpty().isNotEmpty()) {
                    throw IOException("Failed to clear stale HLS staging directory")
                }
            }
            if (!segDir.mkdirs() && !segDir.isDirectory) {
                throw IOException("Failed to create HLS staging directory")
            }
            markerFile.writeText(expectedFingerprint)
            return hadStaleFiles
        }

        internal fun buildRefreshedHlsUrls(
            ott: Ott,
            expectedProvider: String,
            expectedVideoFingerprint: String,
            expectedVideoCount: Int,
            expectedVideoHasInit: Boolean,
            expectedAudio: List<ExpectedHlsAudioRef>,
            freshProvider: String,
            freshMasterUrl: String,
            freshVariant: HlsVideoVariant,
            freshVideoPlaylist: HlsMediaPlaylist,
            freshAudio: List<Pair<HlsAudioTrack, HlsMediaPlaylist>>,
            onDropAudioTrack: (trackIndex: Int, label: String) -> Unit = { _, _ -> },
        ): List<String> {
            val isAnime = ott == Ott.ANIME
            if (isAnime) {
                if (freshProvider != expectedProvider) {
                    throw AnimeProviderChangedException(expectedProvider)
                }
                val freshVideoFp = computeHlsVideoFingerprint(
                    provider = freshProvider,
                    masterUrl = freshMasterUrl,
                    variant = freshVariant,
                    videoPlaylist = freshVideoPlaylist,
                )
                if (expectedVideoFingerprint.isBlank() || freshVideoFp != expectedVideoFingerprint) {
                    throw AnimeProviderChangedException(expectedProvider)
                }
            } else if (freshVideoPlaylist.segments.size < expectedVideoCount) {
                throw IllegalStateException("Refreshed video playlist has fewer segments than expected")
            }

            val freshAudioFps = if (isAnime) {
                freshAudio.map { computeHlsAudioFingerprint(it.first, it.second) }
            } else {
                emptyList()
            }
            val usedFresh = BooleanArray(freshAudio.size)
            return buildList {
                if (expectedVideoHasInit) {
                    val initUrl = freshVideoPlaylist.initMapUrl
                    if (isAnime && initUrl.isNullOrBlank()) {
                        throw AnimeProviderChangedException(expectedProvider)
                    }
                    add(initUrl ?: "")
                }
                freshVideoPlaylist.segments.take(expectedVideoCount).forEach { add(it.url) }
                expectedAudio.forEachIndexed { trackIdx, exp ->
                    val expLang = exp.track.lang.trim().lowercase(Locale.US)
                    val expLabel = exp.track.label.trim().lowercase(Locale.US)
                    val matchIdx = if (isAnime) {
                        freshAudio.indices.firstOrNull { i ->
                            !usedFresh[i] &&
                                exp.fingerprint.isNotBlank() &&
                                freshAudioFps[i] == exp.fingerprint
                        } ?: throw AnimeProviderChangedException(expectedProvider)
                    } else {
                        freshAudio.indices.firstOrNull { i ->
                            !usedFresh[i] &&
                                freshAudio[i].second.segments.size >= exp.segmentCount &&
                                (!exp.hasInitMap || freshAudio[i].second.initMapUrl != null) &&
                                freshAudio[i].first.lang.trim().lowercase(Locale.US) == expLang &&
                                freshAudio[i].first.label.trim().lowercase(Locale.US) == expLabel
                        } ?: if (expLang.isNotEmpty()) {
                            freshAudio.indices.firstOrNull { i ->
                                !usedFresh[i] &&
                                    freshAudio[i].second.segments.size >= exp.segmentCount &&
                                    (!exp.hasInitMap || freshAudio[i].second.initMapUrl != null) &&
                                    TrackLogic.matchesLanguage(
                                        freshAudio[i].first.lang,
                                        freshAudio[i].first.label,
                                        expLang,
                                    )
                            }
                        } else {
                            null
                        }
                    }
                    if (matchIdx != null) {
                        usedFresh[matchIdx] = true
                        val ap = freshAudio[matchIdx].second
                        if (exp.hasInitMap) add(ap.initMapUrl!!)
                        ap.segments.take(exp.segmentCount).forEach { add(it.url) }
                    } else {
                        onDropAudioTrack(trackIdx, exp.track.label)
                        if (exp.hasInitMap) add("")
                        repeat(exp.segmentCount) { add("") }
                    }
                }
            }
        }

        private fun appendPlaylistFingerprintParts(parts: MutableList<String>, playlist: HlsMediaPlaylist) {
            parts.add(playlist.initMapUrl?.let { DownloadHeaders.sourceIdentity(it) }.orEmpty())
            parts.add(playlist.segments.size.toString())
            for (seg in playlist.segments) {
                parts.add(seg.mediaSequence.toString())
                parts.add(seg.durationSec.toBits().toString())
                parts.add(seg.discontinuityBefore.toString())
                parts.add(seg.keyMethod)
                parts.add(seg.keyIvHex)
                parts.add(seg.keyUri.takeIf { it.isNotBlank() }?.let { DownloadHeaders.sourceIdentity(it) }.orEmpty())
                parts.add(DownloadHeaders.sourceIdentity(seg.url))
            }
        }

        private fun sha256LengthPrefixed(vararg parts: String): String =
            sha256LengthPrefixed(parts.asList())

        private fun sha256LengthPrefixed(parts: List<String>): String {
            val digest = MessageDigest.getInstance("SHA-256")
            for (part in parts) {
                val bytes = part.toByteArray(Charsets.UTF_8)
                digest.update(bytes.size.toString().toByteArray(Charsets.UTF_8))
                digest.update(':'.code.toByte())
                digest.update(bytes)
                digest.update('\n'.code.toByte())
            }
            val raw = digest.digest()
            val hex = CharArray(raw.size * 2)
            val alphabet = "0123456789abcdef"
            for (i in raw.indices) {
                val v = raw[i].toInt() and 0xFF
                hex[i * 2] = alphabet[v ushr 4]
                hex[i * 2 + 1] = alphabet[v and 0x0F]
            }
            return "sha256:${String(hex)}"
        }

        internal suspend fun <T> runWithAnimeProviderFallback(
            ott: Ott,
            maxAttempts: Int = MAX_ANIME_PROVIDER_ATTEMPTS,
            resolve: suspend (failedProviders: List<String>) -> StreamInfo,
            onSwitchProvider: suspend () -> Unit = {},
            attempt: suspend (StreamInfo) -> T,
        ): T {
            if (ott != Ott.ANIME) {
                return attempt(resolve(emptyList()))
            }
            val failed = LinkedHashSet<String>()
            var lastError: Throwable? = null
            val limit = maxAttempts.coerceAtLeast(1)
            for (i in 0 until limit) {
                val stream = resolve(failed.toList())
                stream.failedProviders.forEach { fp ->
                    if (fp.isNotBlank()) failed.add(fp)
                }
                if (stream.provider.isNotBlank() && stream.provider in failed) {
                    break
                }
                try {
                    return attempt(stream)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (low: LowStorageException) {
                    throw low
                } catch (changed: AnimeProviderChangedException) {
                    val bad = changed.failedProvider.ifBlank { stream.provider }
                    if (bad.isNotBlank()) failed.add(bad)
                    lastError = changed
                    if (i + 1 >= limit) break
                    onSwitchProvider()
                } catch (err: Throwable) {
                    val retryable = err is TokenExpiredDownloadException ||
                        err is IOException ||
                        err is IllegalStateException ||
                        err is NetMirrorException.SourceUnavailable ||
                        err is NetMirrorException.Upstream
                    if (!retryable) throw err
                    lastError = err
                    if (stream.provider.isNotBlank()) failed.add(stream.provider)
                    if (i + 1 >= limit) break
                    onSwitchProvider()
                }
            }
            throw lastError ?: NetMirrorException.SourceUnavailable("No working anime source available")
        }
    }
}
