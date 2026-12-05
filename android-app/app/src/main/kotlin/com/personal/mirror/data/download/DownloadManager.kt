package com.personal.mirror.data.download

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.util.Log
import com.personal.mirror.data.api.EpisodeItem
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.api.NetMirrorException
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.api.SeasonInfo
import com.personal.mirror.data.api.TitleDetail
import com.personal.mirror.player.SubtitleFetcher
import com.personal.mirror.player.TrackLogic
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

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
)

/**
 * Coordinates all offline video downloads:
 * - Parallel multi-download queue (1..3 simultaneous items) with parallel segment fetching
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

    private val downloader = ParallelSegmentDownloader()
    private val subtitleFetcher = SubtitleFetcher(ParallelSegmentDownloader.createDownloadHttpClient())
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
     * Probes available HLS qualities (with estimated file sizes) and audio tracks before downloading.
     */
    suspend fun probeOptions(ott: Ott, contentId: String): DownloadProbeResult = withContext(Dispatchers.IO) {
        val stream = api.resolve(ott, contentId)
        val cfg = prefs.currentApiConfig()
        val masterBody = downloader.fetchText(stream.url, stream.referer, cfg.userAgent)
        val master = HlsManifestParser.parseMaster(masterBody, stream.url)

        val sampleVariant = master.variants.firstOrNull()
        var durationSec = 0.0
        if (sampleVariant != null) {
            val mediaBody = if (master.isDirectMediaPlaylist) {
                masterBody
            } else {
                runCatching { downloader.fetchText(sampleVariant.url, stream.referer, cfg.userAgent) }.getOrNull()
            }
            if (!mediaBody.isNullOrBlank()) {
                durationSec = HlsManifestParser.parseMediaPlaylist(mediaBody, sampleVariant.url).totalDurationSec
            }
        }

        val hasSeparateAudio = master.audioTracks.isNotEmpty()
        val qualities = master.variants.map { v ->
            DownloadProbeOption(
                height = v.height,
                label = v.label,
                bandwidthBps = v.bandwidth,
                estimatedBytes = HlsManifestParser.estimateSizeBytes(
                    videoBandwidthBps = v.bandwidth,
                    durationSec = durationSec,
                    hasSeparateAudio = hasSeparateAudio,
                ),
            )
        }

        val audioOptions = master.audioTracks
            .distinctBy { "${TrackLogic.normalizeLangCode(it.lang)}:${it.label.lowercase(Locale.US)}" }
            .map { a ->
                DownloadAudioOption(
                    lang = TrackLogic.normalizeLangCode(a.lang).ifEmpty { a.label },
                    label = a.label,
                    isDefault = a.isDefault,
                )
            }

        DownloadProbeResult(
            qualities = qualities,
            audioTracks = audioOptions,
            subtitleCount = master.subtitleTracks.size,
            durationSec = durationSec,
        )
    }

    fun enqueue(spec: EnqueueDownloadSpec) {
        scope.launch {
            enqueueInternal(listOf(spec))
        }
    }

    /**
     * Fetches all paginated episodes of [season] and enqueues every episode not already downloaded or queued.
     * Returns the number of newly enqueued episodes.
     */
    suspend fun enqueueSeason(
        detail: TitleDetail,
        season: SeasonInfo,
        alreadyLoadedEpisodes: List<EpisodeItem>,
        qualityHeight: Int,
        audioLang: String,
    ): Int = withContext(Dispatchers.IO) {
        val allEpisodes = loadFullSeasonEpisodes(detail.ott, season.id, alreadyLoadedEpisodes)
        if (allEpisodes.isEmpty()) return@withContext 0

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
                        seasonId = season.id,
                        seasonNum = season.number,
                        episodeNum = ep.num,
                        episodeTitle = ep.title,
                        stillUrl = ep.still,
                        runtime = ep.runtime,
                        qualityHeight = qualityHeight,
                        audioLang = audioLang,
                    ),
                )
            }
        }
        if (specs.isNotEmpty()) {
            enqueueInternal(specs)
        }
        specs.size
    }

    fun pause(ott: Ott, contentId: String, reason: String = "") {
        val key = DownloadEntry.downloadKey(ott, contentId)
        manualPauseKeys.add(key)
        activeJobs.remove(key)?.cancel()
        scope.launch {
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

    fun pauseAll(reason: String = "") {
        scope.launch {
            val targets = _downloads.value.filter { it.status.isPendingOrActive || it.status.isWaiting }
            targets.forEach { entry ->
                manualPauseKeys.add(entry.key)
                activeJobs.remove(entry.key)?.cancel()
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
            val existing = _downloads.value.firstOrNull { it.key == key }
            val entry = if (existing != null && existing.status != DownloadStatus.COMPLETED) {
                existing.copy(
                    status = DownloadStatus.QUEUED,
                    qualityHeight = spec.qualityHeight,
                    audioLang = spec.audioLang,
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
                    seasonId = spec.seasonId,
                    seasonNum = spec.seasonNum,
                    episodeNum = spec.episodeNum,
                    episodeTitle = spec.episodeTitle,
                    stillUrl = spec.stillUrl,
                    runtime = spec.runtime,
                    status = DownloadStatus.QUEUED,
                    qualityHeight = spec.qualityHeight,
                    audioLang = spec.audioLang,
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
        activeJobs.remove(key)?.cancel()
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
            activeJobs.remove(entry.key)?.cancel()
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

        val maxConcurrent = dlPrefs.maxConcurrentDownloads.coerceIn(1, 3)
        // Clean out completed/cancelled job refs
        activeJobs.entries.removeIf { !it.value.isActive }

        val slots = (maxConcurrent - activeJobs.size).coerceAtLeast(0)
        if (slots <= 0) return@withLock

        val nextQueued = _downloads.value
            .filter { it.status == DownloadStatus.QUEUED && !activeJobs.containsKey(it.key) }
            .sortedBy { it.createdAt }
            .take(slots)

        if (nextQueued.isEmpty()) return@withLock

        DownloadForegroundService.start(context)

        for (entry in nextQueued) {
            val job = scope.launch {
                try {
                    runDownload(entry)
                } finally {
                    activeJobs.remove(entry.key)
                    clearLiveMetrics(entry.key)
                    scope.launch { scheduleNext() }
                }
            }
            activeJobs[entry.key] = job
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
                localDir = workDir.absolutePath,
                errorMessage = "",
                updatedAt = System.currentTimeMillis(),
            )
            updateEntry(current)

            val cfg = prefs.currentApiConfig()
            val resolved = resolveAndParsePlaylists(current, cfg.userAgent)

            val resolvedHeight = resolved.variant.height.takeIf { it > 0 } ?: current.qualityHeight
            val resolvedAudioLabel = resolved.audioTrack?.label ?: current.audioLang
            val totalDurationMs = (resolved.videoPlaylist.totalDurationSec * 1000.0).toLong().coerceAtLeast(0L)
            val estBytes = HlsManifestParser.estimateSizeBytes(
                videoBandwidthBps = resolved.variant.bandwidth,
                durationSec = resolved.videoPlaylist.totalDurationSec,
                hasSeparateAudio = resolved.audioPlaylist != null,
            )

            // Download thumbnail locally for crisp offline UI (non-fatal if it fails).
            val thumbUrl = current.stillUrl.ifBlank { current.poster.ifBlank { current.backdrop } }
            val thumbFile = File(workDir, "thumb.jpg")
            val localThumbPath = if (thumbUrl.isNotBlank() && downloader.downloadFile(thumbUrl, thumbFile, resolved.referer, cfg.userAgent)) {
                thumbFile.absolutePath
            } else if (thumbFile.exists() && thumbFile.length() > 0L) {
                thumbFile.absolutePath
            } else {
                current.localPosterPath
            }

            // Download all subtitle tracks (tiny VTT files) so offline playback has full subtitle switching.
            val savedSubs = downloadSubtitles(
                tracks = resolved.master.subtitleTracks,
                subsDir = subsDir,
                referer = resolved.referer,
                userAgent = cfg.userAgent,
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

            val audioPlaylist = resolved.audioPlaylist
            val audioInitName = audioPlaylist?.initMapUrl?.let { "a_init.mp4" }
            val audioSegNames = ArrayList<String>(audioPlaylist?.segments?.size ?: 0)
            if (audioPlaylist != null) {
                if (audioPlaylist.initMapUrl != null) {
                    tasks.add(
                        SegmentDownloadTask(
                            index = tasks.size,
                            url = audioPlaylist.initMapUrl,
                            targetFile = File(segDir, audioInitName!!),
                        ),
                    )
                }
                for (seg in audioPlaylist.segments) {
                    val name = String.format(Locale.US, "a_%05d.ts", seg.index)
                    audioSegNames.add(name)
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
            }

            current = current.copy(
                status = DownloadStatus.DOWNLOADING,
                qualityHeight = resolvedHeight,
                audioLang = resolvedAudioLabel,
                totalSegments = tasks.size,
                estimatedBytes = estBytes,
                durationMs = totalDurationMs,
                localPosterPath = localThumbPath,
                subtitlesJson = subsJson,
                updatedAt = System.currentTimeMillis(),
            )
            updateEntry(current)

            // Tune per-download worker concurrency based on network & active count.
            val concurrency = when {
                !_isWifi.value -> 3
                activeJobs.size >= 2 -> 4
                else -> 6
            }

            var lastDbFlushMs = 0L
            val downloadedBytes = downloader.downloadSegments(
                initialTasks = tasks,
                initialReferer = resolved.referer,
                userAgent = cfg.userAgent,
                concurrency = concurrency,
                checkStorageOk = { PublicMediaStorage.hasEnoughFreeSpace(context) },
                onRefreshUrls = {
                    Log.i(TAG, "Refreshing expired stream token mid-download for ${current.key}")
                    val fresh = resolveAndParsePlaylists(current, cfg.userAgent)
                    val freshUrls = buildList {
                        fresh.videoPlaylist.initMapUrl?.let { add(it) }
                        fresh.videoPlaylist.segments.forEach { add(it.url) }
                        fresh.audioPlaylist?.let { ap ->
                            ap.initMapUrl?.let { add(it) }
                            ap.segments.forEach { add(it.url) }
                        }
                    }
                    freshUrls to fresh.referer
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
                        updatedAt = now,
                    )
                    // Update in-memory StateFlow immediately for 60fps progress bars; throttle SQLite writes to 1.5s.
                    val flushDb = (now - lastDbFlushMs >= 1_500L) || progress.completedCount == progress.totalCount
                    if (flushDb) lastDbFlushMs = now
                    updateEntryMemoryAndOptionalDb(current, persistToDb = flushDb)
                },
            )

            // Write clean, self-contained local HLS manifests referencing the decrypted local segments.
            val videoM3u8File = File(segDir, "video.m3u8")
            videoM3u8File.writeText(
                HlsManifestParser.rewriteLocalMediaPlaylist(
                    playlist = resolved.videoPlaylist,
                    localSegmentNames = videoSegNames,
                    localInitMapName = videoInitName,
                ),
            )
            var audioM3u8Name: String? = null
            if (audioPlaylist != null && resolved.audioTrack != null) {
                audioM3u8Name = "audio.m3u8"
                File(segDir, audioM3u8Name).writeText(
                    HlsManifestParser.rewriteLocalMediaPlaylist(
                        playlist = audioPlaylist,
                        localSegmentNames = audioSegNames,
                        localInitMapName = audioInitName,
                    ),
                )
            }
            val masterM3u8File = File(segDir, "master.m3u8")
            masterM3u8File.writeText(
                HlsManifestParser.rewriteLocalMasterPlaylist(
                    variant = resolved.variant,
                    videoPlaylistName = "video.m3u8",
                    audioTrack = resolved.audioTrack,
                    audioPlaylistName = audioM3u8Name,
                ),
            )

            // Lossless MP4 remux so the file is accessible outside Mirror (Gallery, Files, VLC, MX Player).
            current = current.copy(
                status = DownloadStatus.MUXING,
                completedSegments = tasks.size,
                downloadedBytes = downloadedBytes,
                updatedAt = System.currentTimeMillis(),
            )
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

            val finishedEntry = when (remux) {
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
                    // Delete temp MP4 and raw HLS segments so storage is never doubled.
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
                    )
                }

                is RemuxResult.Failed -> {
                    // Graceful fallback: keep local HLS so playback inside Mirror still succeeds 100% offline.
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
                    )
                }
            }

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
            updateEntry(
                current.copy(
                    status = DownloadStatus.PAUSED,
                    errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        } catch (tokExp: TokenExpiredDownloadException) {
            Log.w(TAG, "Unrecoverable stream token expiry for ${current.key}: ${tokExp.message}")
            updateEntry(
                current.copy(
                    status = DownloadStatus.PAUSED,
                    errorMessage = DownloadEntry.SESSION_EXPIRED_ERROR,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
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

    private data class ResolvedPlaylists(
        val referer: String,
        val master: HlsMasterInfo,
        val variant: HlsVideoVariant,
        val videoPlaylist: HlsMediaPlaylist,
        val audioTrack: HlsAudioTrack?,
        val audioPlaylist: HlsMediaPlaylist?,
    )

    private suspend fun resolveAndParsePlaylists(
        entry: DownloadEntry,
        userAgent: String,
    ): ResolvedPlaylists {
        var attempt = 0
        while (true) {
            try {
                return resolveAndParsePlaylistsOnce(entry, userAgent)
            } catch (te: TokenExpiredDownloadException) {
                if (attempt >= 1) throw te
                attempt++
                Log.i(TAG, "Retrying playlist resolve once after HTTP ${te.statusCode} for ${entry.key}")
                kotlinx.coroutines.delay(350L)
            }
        }
    }

    private suspend fun resolveAndParsePlaylistsOnce(
        entry: DownloadEntry,
        userAgent: String,
    ): ResolvedPlaylists {
        val stream = api.resolve(entry.ott, entry.contentId)
        val masterBody = downloader.fetchText(stream.url, stream.referer, userAgent)
        val master = HlsManifestParser.parseMaster(masterBody, stream.url)
        val variant = HlsManifestParser.selectVariant(master.variants, entry.qualityHeight)
            ?: throw IllegalStateException("No playable video stream found")

        val videoBody = if (master.isDirectMediaPlaylist) {
            masterBody
        } else {
            downloader.fetchText(variant.url, stream.referer, userAgent)
        }
        val videoPlaylist = HlsManifestParser.parseMediaPlaylist(videoBody, variant.url)
        if (videoPlaylist.segments.isEmpty()) {
            throw IllegalStateException("Video playlist has no media segments")
        }

        val preferredAudio = entry.audioLang.ifBlank { prefs.currentTrackPrefs().preferredAudio }
        val audioTrack = HlsManifestParser.selectAudio(master.audioTracks, variant.audioGroupId, preferredAudio)
        val audioPlaylist = if (audioTrack != null) {
            val audioBody = downloader.fetchText(audioTrack.url, stream.referer, userAgent)
            HlsManifestParser.parseMediaPlaylist(audioBody, audioTrack.url)
                .takeIf { it.segments.isNotEmpty() }
        } else {
            null
        }

        return ResolvedPlaylists(
            referer = stream.referer,
            master = master,
            variant = variant,
            videoPlaylist = videoPlaylist,
            audioTrack = audioTrack,
            audioPlaylist = audioPlaylist,
        )
    }

    private suspend fun downloadSubtitles(
        tracks: List<com.personal.mirror.player.ExternalSubtitleTrack>,
        subsDir: File,
        referer: String,
        userAgent: String,
    ): List<LocalSubtitleTrack> {
        if (tracks.isEmpty()) return emptyList()
        val preferredSub = prefs.currentTrackPrefs().preferredSubtitle
        val saved = mutableListOf<LocalSubtitleTrack>()
        var wroteDefaultSrt = false

        tracks.take(12).forEachIndexed { idx, track ->
            val outVtt = File(subsDir, "sub_$idx.vtt")
            val cues = runCatching { subtitleFetcher.fetchCues(track, referer, userAgent) }.getOrDefault(emptyList())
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

    private suspend fun loadFullSeasonEpisodes(
        ott: Ott,
        seasonId: String,
        alreadyLoaded: List<EpisodeItem>,
    ): List<EpisodeItem> {
        val loaded = linkedMapOf<String, EpisodeItem>()
        alreadyLoaded.forEach { loaded[it.id] = it }

        var pageNum: Int? = 1
        var guard = 0
        while (pageNum != null && guard < 20) {
            val page = runCatching { api.season(ott, seasonId, page = pageNum) }.getOrNull() ?: break
            if (page.items.isEmpty()) break
            page.items.forEach { loaded[it.id] = it }
            pageNum = page.nextPage
            guard++
        }
        return loaded.values.sortedBy { it.num }
    }

    private suspend fun updateEntry(entry: DownloadEntry) {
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
                db.upsertDownload(entry)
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
    }
}
