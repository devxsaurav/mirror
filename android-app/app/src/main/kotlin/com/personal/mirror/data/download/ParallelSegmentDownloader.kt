package com.personal.mirror.data.download

import com.personal.mirror.player.PreferIpv4Dns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class TokenExpiredDownloadException(val statusCode: Int) : IOException("Stream token expired (HTTP $statusCode)")
class LowStorageException(message: String = "Low device storage space") : IOException(message)

data class SegmentDownloadTask(
    val index: Int,
    val url: String,
    val targetFile: File,
    val keyMethod: String = "NONE",
    val keyUri: String = "",
    val keyIvHex: String = "",
    val mediaSequence: Long = index.toLong(),
    val audioTrackIndex: Int? = null,
)

data class SegmentBatchProgress(
    val completedCount: Int,
    val totalCount: Int,
    val downloadedBytes: Long,
    val bytesPerSecond: Long,
    val activeWorkers: Int,
    /** Final size extrapolated from finished segments; 0 until every track has one. */
    val estimatedBytes: Long = 0L,
)

/** The server asked us to slow down. */
class RateLimitedException(statusCode: Int, val retryAfterMs: Long) :
    IOException("CDN rate-limited (HTTP $statusCode)")

data class RefreshedHlsBatch(
    val urls: List<String>,
    val referer: String,
    val headers: Map<String, String> = emptyMap(),
    val authOrigin: String? = null,
)

data class DirectMediaProgress(
    val downloadedBytes: Long,
    val estimatedBytes: Long,
    val bytesPerSecond: Long,
)

data class DirectMediaResult(
    val file: File,
    val totalBytes: Long,
)

/**
 * High-throughput parallel HLS segment fetcher & resumable direct MP4 downloader with:
 * - Bounded worker concurrency (saturates Wi-Fi while avoiding CDN throttling)
 * - Atomic `.part` -> final file writes for crash-safe, zero-loss pause/resume
 * - AES-128 HLS decryption when upstream uses `#EXT-X-KEY:METHOD=AES-128`
 * - Deduplicated mid-download HTTP 403/410 token refresh across parallel workers
 * - Sanitized headers and cross-origin credential stripping (including redirects)
 * - Smooth EMA throughput calculation and throttled progress callbacks
 */
class ParallelSegmentDownloader internal constructor(
    private val http: OkHttpClient = createDownloadHttpClient(),
    private val segmentCache: SegmentCacheSource? = null,
    private val budget: DownloadBudget = DownloadBudget.shared,
) {
    private fun buildRequest(
        url: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = null,
        method: String = "GET",
        rangeHeader: String? = null,
    ): Request {
        val safeUrl = DownloadHeaders.safeUrlString(url)
        if (!DownloadHeaders.isSafeHttpUrl(safeUrl)) {
            throw IOException("Invalid download URL")
        }
        val headers = DownloadHeaders.sanitize(
            targetUrl = safeUrl,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            allowedAuthOrigin = authOrigin,
        )
        val builder = Request.Builder()
            .url(safeUrl)
            .tag(AuthOrigin::class.java, AuthOrigin(authOrigin.orEmpty()))
        for ((k, v) in headers) {
            builder.header(k, v)
        }
        if (!rangeHeader.isNullOrBlank()) {
            builder.header("Range", rangeHeader)
        }
        return when (method) {
            "HEAD" -> builder.head().build()
            else -> builder.get().build()
        }
    }

    @OptIn(kotlinx.coroutines.InternalCoroutinesApi::class)
    private suspend inline fun <T> executeCancellable(req: Request, block: (Response) -> T): T {
        val ctx = currentCoroutineContext()
        val call = http.newCall(req)
        val handle = ctx[Job]?.invokeOnCompletion(onCancelling = true, invokeImmediately = true) { cause ->
            if (cause != null) call.cancel()
        }
        try {
            ctx.ensureActive()
            return call.execute().use { resp ->
                ctx.ensureActive()
                block(resp)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ctx.ensureActive()
            throw t
        } finally {
            handle?.dispose()
        }
    }

    suspend fun fetchText(
        url: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = DownloadHeaders.originKey(url),
    ): String = withContext(Dispatchers.IO) {
        val req = buildRequest(
            url = url,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            authOrigin = authOrigin,
        )
        executeCancellable(req) { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} fetching manifest")
            }
            resp.body?.string().orEmpty()
        }
    }

    /**
     * Probes total byte length of a direct media URL via HEAD (falling back to a 1-byte Range GET
     * on 405/501) without downloading the media body.
     */
    suspend fun probeContentLength(
        url: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = DownloadHeaders.originKey(url),
    ): Long = withContext(Dispatchers.IO) {
        val headReq = buildRequest(
            url = url,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            authOrigin = authOrigin,
            method = "HEAD",
        )
        val tryRangeFallback = executeCancellable(headReq) { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (resp.code == 405 || resp.code == 501) {
                return@executeCancellable true
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} probing media")
            }
            rejectNonMediaContentType(resp.header("Content-Type"))
            val len = resp.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
            return@withContext len.coerceAtLeast(0L)
        }
        if (!tryRangeFallback) return@withContext 0L

        val rangeReq = buildRequest(
            url = url,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            authOrigin = authOrigin,
            rangeHeader = "bytes=0-0",
        )
        executeCancellable(rangeReq) { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("HTTP ${resp.code} probing media")
            }
            rejectNonMediaContentType(resp.header("Content-Type"))
            val fromRange = parseContentRangeTotal(resp.header("Content-Range"))
            if (fromRange != null && fromRange > 0L) return@withContext fromRange
            if (resp.code == 200) {
                val len = resp.header("Content-Length")?.trim()?.toLongOrNull() ?: 0L
                return@withContext len.coerceAtLeast(0L)
            }
            0L
        }
    }

    /**
     * Downloads a direct MP4 stream to [target] with atomic `.part` writes, safe headers,
     * source-identity-checked HTTP Range resume, and non-media response rejection.
     */
    suspend fun downloadDirectMedia(
        url: String,
        target: File,
        sourceKey: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = DownloadHeaders.originKey(url),
        expectedBytes: Long = 0L,
        checkStorageOk: () -> Boolean = { true },
        onProgress: (DirectMediaProgress) -> Unit,
    ): DirectMediaResult = withContext(Dispatchers.IO) {
        val ctx = currentCoroutineContext()
        ctx.ensureActive()
        target.parentFile?.mkdirs()
        val partFile = File(target.parentFile, "${target.name}.part")
        val metaFile = File(target.parentFile, "${target.name}.part.meta")

        val savedMeta = runCatching { if (metaFile.exists()) metaFile.readText() else "" }.getOrDefault("")
        if (sourceKey.isNotEmpty() && target.exists() && target.length() > 0L && savedMeta == sourceKey) {
            val len = target.length()
            ctx.ensureActive()
            onProgress(DirectMediaProgress(downloadedBytes = len, estimatedBytes = len, bytesPerSecond = 0L))
            return@withContext DirectMediaResult(file = target, totalBytes = len)
        }
        if (sourceKey.isEmpty() || savedMeta != sourceKey) {
            if (target.exists()) target.delete()
            if (partFile.exists()) partFile.delete()
            chunkPart(target).delete()
            chunkState(target).delete()
            if (sourceKey.isNotEmpty()) {
                metaFile.writeText(sourceKey)
            } else if (metaFile.exists()) {
                metaFile.delete()
            }
        }

        // Large files on servers that support ranges are fetched in parallel chunks.
        if (expectedBytes >= 2 * CHUNK_BYTES && !(partFile.exists() && partFile.length() > 0L)) {
            val request = { range: String ->
                buildRequest(url, referer, userAgent, extraHeaders, authOrigin, rangeHeader = range)
            }
            if (downloadChunks(target, expectedBytes, request, checkStorageOk, onProgress)) {
                runCatching { metaFile.delete() }
                return@withContext DirectMediaResult(file = target, totalBytes = expectedBytes)
            }
        }

        var resumeOffset = if (partFile.exists() && partFile.length() > 0L) partFile.length() else 0L
        var attempt = 0
        while (attempt < 2) {
            ctx.ensureActive()
            if (!checkStorageOk()) throw LowStorageException()
            val req = buildRequest(
                url = url,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = extraHeaders,
                authOrigin = authOrigin,
                rangeHeader = if (resumeOffset > 0L) "bytes=$resumeOffset-" else null,
            )
            var shouldRetryFromStart = false
            val result = budget.withPermit { executeCancellable(req) { resp ->
                if (resp.code == 403 || resp.code == 410) {
                    throw TokenExpiredDownloadException(resp.code)
                }
                if (resp.code == 416 && resumeOffset > 0L) {
                    partFile.delete()
                    resumeOffset = 0L
                    shouldRetryFromStart = true
                    return@executeCancellable null
                }
                if (resp.code == 429 || resp.code == 503) {
                    throw IOException("CDN rate-limited (HTTP ${resp.code})")
                }
                if (!resp.isSuccessful) {
                    throw IOException("HTTP ${resp.code} downloading media")
                }
                rejectNonMediaContentType(resp.header("Content-Type"))
                val body = resp.body ?: throw IOException("Empty media response body")

                if (resp.code == 206 && resumeOffset == 0L) {
                    throw IOException("Unexpected partial response (HTTP 206) for full media request")
                }

                val append: Boolean
                val baseOffset: Long
                val estimatedTotal: Long
                if (resp.code == 206 && resumeOffset > 0L) {
                    val rangeStart = parseContentRangeStart(resp.header("Content-Range"))
                    if (rangeStart != resumeOffset) {
                        partFile.delete()
                        resumeOffset = 0L
                        shouldRetryFromStart = true
                        return@executeCancellable null
                    }
                    append = true
                    baseOffset = resumeOffset
                    val totalFromRange = parseContentRangeTotal(resp.header("Content-Range"))
                    estimatedTotal = totalFromRange
                        ?: body.contentLength().takeIf { it > 0L }?.let { baseOffset + it }
                        ?: 0L
                } else {
                    append = false
                    baseOffset = 0L
                    estimatedTotal = body.contentLength().takeIf { it > 0L } ?: 0L
                }

                var written = baseOffset
                var newlyFetched = 0L
                var lastEmitMs = 0L
                var lastSpeedMs = System.currentTimeMillis()
                var lastSpeedBytes = 0L
                var smoothBps = 0L
                var lastStorageCheckBytes = 0L

                ctx.ensureActive()
                onProgress(
                    DirectMediaProgress(
                        downloadedBytes = written,
                        estimatedBytes = estimatedTotal,
                        bytesPerSecond = 0L,
                    ),
                )

                try {
                    BufferedOutputStream(FileOutputStream(partFile, append), IO_BUFFER_BYTES).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                ctx.ensureActive()
                                val read = input.read(buf)
                                ctx.ensureActive()
                                if (read < 0) break
                                out.write(buf, 0, read)
                                written += read
                                newlyFetched += read
                                if (newlyFetched - lastStorageCheckBytes >= 8L * 1024L * 1024L) {
                                    lastStorageCheckBytes = newlyFetched
                                    if (!checkStorageOk()) throw LowStorageException()
                                }
                                val now = System.currentTimeMillis()
                                if (now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS) {
                                    lastEmitMs = now
                                    val dtMs = now - lastSpeedMs
                                    if (dtMs >= 500L) {
                                        val delta = (newlyFetched - lastSpeedBytes).coerceAtLeast(0L)
                                        val instantBps = (delta * 1000L) / dtMs
                                        smoothBps = if (smoothBps == 0L) instantBps else ((smoothBps * 6 + instantBps * 4) / 10)
                                        lastSpeedMs = now
                                        lastSpeedBytes = newlyFetched
                                    }
                                    ctx.ensureActive()
                                    onProgress(
                                        DirectMediaProgress(
                                            downloadedBytes = written,
                                            estimatedBytes = estimatedTotal,
                                            bytesPerSecond = smoothBps,
                                        ),
                                    )
                                }
                            }
                        }
                        out.flush()
                    }
                } catch (ce: CancellationException) {
                    // Keep .part and .part.meta intact so pause/resume continues from the exact byte offset.
                    throw ce
                } catch (low: LowStorageException) {
                    throw low
                } catch (e: Throwable) {
                    ctx.ensureActive()
                    if (written <= 0L) partFile.delete()
                    throw e
                }

                ctx.ensureActive()
                if (written <= 0L) {
                    partFile.delete()
                    throw IOException("Zero-byte media download")
                }
                if (estimatedTotal > 0L && written < estimatedTotal) {
                    throw IOException("Incomplete media download ($written of $estimatedTotal bytes)")
                }
                ctx.ensureActive()
                onProgress(
                    DirectMediaProgress(
                        downloadedBytes = written,
                        estimatedBytes = maxOf(estimatedTotal, written),
                        bytesPerSecond = smoothBps,
                    ),
                )
                ctx.ensureActive()
                if (target.exists()) target.delete()
                if (!partFile.renameTo(target)) {
                    partFile.copyTo(target, overwrite = true)
                    partFile.delete()
                }
                runCatching { metaFile.delete() }
                DirectMediaResult(file = target, totalBytes = written)
            } }
            if (result != null) return@withContext result
            if (!shouldRetryFromStart) break
            attempt++
        }
        throw IOException("Failed to download media")
    }

    private fun chunkPart(target: File) = File(target.parentFile, "${target.name}.chunks.part")

    private fun chunkState(target: File) = File(target.parentFile, "${target.name}.chunks")

    /**
     * Fetches [total] bytes in parallel ranges, resuming finished chunks.
     * Returns false, leaving nothing behind, when the server doesn't honour ranges.
     */
    private suspend fun downloadChunks(
        target: File,
        total: Long,
        request: (range: String) -> Request,
        checkStorageOk: () -> Boolean,
        onProgress: (DirectMediaProgress) -> Unit,
    ): Boolean = coroutineScope {
        val part = chunkPart(target)
        val state = chunkState(target)
        val count = ((total + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt()
        fun end(i: Int) = minOf((i + 1) * CHUNK_BYTES, total)
        val saved = runCatching { state.readText() }.getOrDefault("").split(':')
        val done = if (saved.firstOrNull() == "$total" && part.length() == total) {
            saved.getOrElse(1) { "" }.split(',').mapNotNull { it.toIntOrNull() }.toMutableSet()
        } else {
            mutableSetOf()
        }
        RandomAccessFile(part, "rw").use { it.setLength(total) }
        val written = AtomicLong(done.sumOf { end(it) - it * CHUNK_BYTES })
        val stateLock = Mutex()
        val unsupported = AtomicBoolean(false)
        // Starts at CHUNK_CONNECTIONS; the reporter releases held permits while that pays off.
        val gate = Semaphore(MAX_CHUNK_CONNECTIONS, MAX_CHUNK_CONNECTIONS - CHUNK_CONNECTIONS)
        val rateLimited = AtomicBoolean(false)

        val reporter = launch {
            var last = written.get()
            var smooth = 0L
            var connections = CHUNK_CONNECTIONS
            var baselineBps = 0L
            var ticks = 0
            while (true) {
                delay(PROGRESS_EMIT_INTERVAL_MS * 2)
                val now = written.get()
                val bps = (now - last).coerceAtLeast(0L) * 1000L / (PROGRESS_EMIT_INTERVAL_MS * 2)
                smooth = if (smooth == 0L) bps else (smooth * 6 + bps * 4) / 10
                last = now
                if (++ticks % RAMP_TICKS == 0 &&
                    shouldAddChunkConnection(smooth, baselineBps, connections, rateLimited.get())
                ) {
                    baselineBps = smooth
                    connections++
                    gate.release()
                }
                onProgress(DirectMediaProgress(now, total, smooth))
            }
        }
        (0 until count).filter { it !in done }.map { i ->
            async {
                gate.withPermit {
                    var at = i * CHUNK_BYTES
                    var attempt = 0
                    while (at < end(i) && !unsupported.get()) {
                        ensureActive()
                        if (!checkStorageOk()) throw LowStorageException()
                        try {
                            budget.withPermit { executeCancellable(request("bytes=$at-${end(i) - 1}")) { resp ->
                                failForStatus(resp, "media")
                                if (resp.code != 206 || parseContentRangeStart(resp.header("Content-Range")) != at ||
                                    parseContentRangeTotal(resp.header("Content-Range")) != total
                                ) {
                                    unsupported.set(true)
                                    return@executeCancellable
                                }
                                rejectNonMediaContentType(resp.header("Content-Type"))
                                RandomAccessFile(part, "rw").use { out ->
                                    out.seek(at)
                                    val input = resp.body?.byteStream() ?: throw IOException("Empty media response body")
                                    val buf = ByteArray(IO_BUFFER_BYTES)
                                    while (at < end(i)) {
                                        val read = input.read(buf, 0, minOf(buf.size.toLong(), end(i) - at).toInt())
                                        if (read < 0) throw IOException("Incomplete media chunk")
                                        out.write(buf, 0, read)
                                        at += read
                                        written.addAndGet(read.toLong())
                                    }
                                }
                            } }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (te: TokenExpiredDownloadException) {
                            throw te
                        } catch (low: LowStorageException) {
                            throw low
                        } catch (e: IOException) {
                            if (e is RateLimitedException) rateLimited.set(true)
                            if (++attempt >= MAX_SEGMENT_ATTEMPTS) throw e
                            delay(retryDelayMs(e, attempt))
                        }
                    }
                    if (!unsupported.get()) {
                        stateLock.withLock {
                            done += i
                            state.writeText("$total:${done.joinToString(",")}")
                        }
                    }
                }
            }
        }.awaitAll()
        reporter.cancel()
        if (unsupported.get()) {
            part.delete()
            state.delete()
            return@coroutineScope false
        }
        onProgress(DirectMediaProgress(total, total, 0L))
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            part.copyTo(target, overwrite = true)
            part.delete()
        }
        state.delete()
        true
    }

    suspend fun downloadFile(
        url: String,
        target: File,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        if (target.exists() && target.length() > 0L) return@withContext true
        runCatching {
            val req = buildRequest(
                url = url,
                referer = referer,
                userAgent = userAgent,
                extraHeaders = extraHeaders,
                authOrigin = authOrigin,
            )
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use false
                val body = resp.body ?: return@use false
                val part = File(target.parentFile, "${target.name}.part")
                target.parentFile?.mkdirs()
                BufferedOutputStream(FileOutputStream(part), IO_BUFFER_BYTES).use { out ->
                    body.byteStream().use { input ->
                        val buf = ByteArray(IO_BUFFER_BYTES)
                        while (true) {
                            val read = input.read(buf)
                            if (read < 0) break
                            out.write(buf, 0, read)
                        }
                    }
                    out.flush()
                }
                if (part.length() <= 0L) {
                    part.delete()
                    false
                } else {
                    if (target.exists()) target.delete()
                    part.renameTo(target)
                }
            }
        }.getOrDefault(false)
    }

    /**
     * Downloads all [initialTasks] concurrently into their target files.
     * Already-existing non-empty target files are skipped immediately (lossless resume).
     *
     * @param onRefreshUrls Called at most once per expiration epoch when a worker receives HTTP 403/410.
     *                      Returns a fresh list of segment URLs aligned by task index, plus an updated referer.
     */
    suspend fun downloadSegments(
        initialTasks: List<SegmentDownloadTask>,
        initialReferer: String,
        userAgent: String,
        concurrency: Int,
        extraHeaders: Map<String, String> = emptyMap(),
        authOrigin: String? = null,
        checkStorageOk: () -> Boolean = { true },
        onRefreshUrls: (suspend () -> Pair<List<String>, String>)? = null,
        onRefreshStream: (suspend () -> RefreshedHlsBatch)? = null,
        failedAudioTracksOut: MutableSet<Int>? = null,
        animeEpisode: String? = null,
        onDelivery: ((Long, Long) -> Unit)? = null,
        onProgress: (SegmentBatchProgress) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        if (initialTasks.isEmpty()) return@withContext 0L

        val totalCount = initialTasks.size
        val semaphore = Semaphore(concurrency.coerceIn(1, MAX_SEGMENT_CONNECTIONS))
        val activeWorkers = AtomicInteger(0)
        val completedCount = AtomicInteger(0)
        val totalBytes = AtomicLong(0L)
        val newlyFetchedBytes = AtomicLong(0L)
        val lastProgressEmitMs = AtomicLong(0L)
        val lastSpeedSampleMs = AtomicLong(System.currentTimeMillis())
        val lastSpeedSampleBytes = AtomicLong(0L)
        val smoothedBps = AtomicLong(0L)

        // Pre-scan already completed segments for instant resume.
        val pendingTasks = ArrayList<SegmentDownloadTask>(totalCount)
        for (task in initialTasks) {
            if (task.targetFile.exists() && task.targetFile.length() > 0L) {
                completedCount.incrementAndGet()
                totalBytes.addAndGet(task.targetFile.length())
            } else {
                pendingTasks.add(task)
            }
        }

        // Per-track sizes let progress follow bytes; audio segments are far smaller than video ones.
        val trackTotals = initialTasks.groupingBy { it.audioTrackIndex }.eachCount()
        val trackDone = ConcurrentHashMap<Int, Pair<Int, Long>>()
        fun finished(task: SegmentDownloadTask, bytes: Long) {
            trackDone.merge(task.audioTrackIndex ?: -1, 1 to bytes) { a, b -> (a.first + b.first) to (a.second + b.second) }
        }
        fun estimate(): Long {
            var total = 0.0
            for ((track, count) in trackTotals) {
                val dropped = track != null && failedAudioTracksOut?.contains(track) == true
                val (n, bytes) = trackDone[track ?: -1] ?: if (dropped) continue else return 0L
                total += if (dropped) bytes.toDouble() else bytes.toDouble() / n * count
            }
            return total.toLong()
        }
        for (task in initialTasks) {
            if (task.targetFile.length() > 0L) finished(task, task.targetFile.length())
        }
        // Advance all tracks together so the estimate settles early.
        val position = HashMap<Int?, Int>()
        val order = initialTasks.associateWith { t ->
            val at = position.merge(t.audioTrackIndex, 1, Int::plus)!!
            at.toDouble() / trackTotals.getValue(t.audioTrackIndex)
        }
        pendingTasks.sortBy { order.getValue(it) }

        // Emit immediate baseline progress (great UX on resume so bar jumps right to 42%).
        val batchCtx = currentCoroutineContext()
        batchCtx.ensureActive()
        onProgress(
            SegmentBatchProgress(
                completedCount = completedCount.get(),
                totalCount = totalCount,
                downloadedBytes = totalBytes.get(),
                bytesPerSecond = 0L,
                activeWorkers = 0,
                estimatedBytes = estimate(),
            ),
        )

        if (pendingTasks.isEmpty()) return@withContext totalBytes.get()

        // Shared refresh state guarded by mutex so parallel workers don't stampede upstream.
        val refreshMutex = Mutex()
        val currentUrls = AtomicReference(initialTasks.map { it.url })
        val currentReferer = AtomicReference(initialReferer)
        val currentHeaders = AtomicReference(extraHeaders)
        val currentAuthOrigin = AtomicReference(authOrigin)
        val refreshEpoch = AtomicInteger(0)
        val totalRefreshes = AtomicInteger(0)
        val consecutiveRefreshFailures = AtomicInteger(0)
        val keyCache = ConcurrentHashMap<String, ByteArray>()
        val hasRefresher = onRefreshStream != null || onRefreshUrls != null

        fun emitProgressIfDue(force: Boolean = false) {
            if (!batchCtx.isActive) return
            val now = System.currentTimeMillis()
            val prevEmit = lastProgressEmitMs.get()
            if (!force && now - prevEmit < PROGRESS_EMIT_INTERVAL_MS) return
            if (!force && !lastProgressEmitMs.compareAndSet(prevEmit, now)) return
            if (force) lastProgressEmitMs.set(now)

            val prevSampleMs = lastSpeedSampleMs.get()
            val dtMs = now - prevSampleMs
            if (dtMs >= 500L && lastSpeedSampleMs.compareAndSet(prevSampleMs, now)) {
                val curFetched = newlyFetchedBytes.get()
                val prevFetched = lastSpeedSampleBytes.getAndSet(curFetched)
                val deltaBytes = (curFetched - prevFetched).coerceAtLeast(0L)
                val instantBps = (deltaBytes * 1000L) / dtMs
                val oldSmooth = smoothedBps.get()
                val nextSmooth = if (oldSmooth == 0L) instantBps else ((oldSmooth * 6 + instantBps * 4) / 10)
                smoothedBps.set(nextSmooth)
            }

            if (!batchCtx.isActive) return
            onProgress(
                SegmentBatchProgress(
                    completedCount = completedCount.get(),
                    totalCount = totalCount,
                    downloadedBytes = totalBytes.get(),
                    bytesPerSecond = smoothedBps.get(),
                    activeWorkers = activeWorkers.get(),
                    estimatedBytes = estimate(),
                ),
            )
        }

        coroutineScope {
            pendingTasks.map { task ->
                async {
                    semaphore.withPermit {
                        ensureActive()
                        if (!checkStorageOk()) throw LowStorageException()
                        activeWorkers.incrementAndGet()
                        try {
                            val audioIdx = task.audioTrackIndex
                            if (audioIdx != null && failedAudioTracksOut?.contains(audioIdx) == true) {
                                completedCount.incrementAndGet()
                                emitProgressIfDue(force = false)
                                return@withPermit
                            }
                            var attempt = 0
                            var success = false
                            var lastError: Throwable? = null
                            // Only clear segments: the cache holds encrypted ones as received.
                            if (task.keyMethod == "NONE") {
                                val url = currentUrls.get().getOrNull(task.index) ?: task.url
                                val key = animeEpisode?.let {
                                    com.personal.mirror.player.AnimeMediaKey(
                                        it, currentReferer.get(), userAgent, currentHeaders.get(),
                                    ).key(url)
                                }
                                val cached = if (key != null) copyCachedSegment(key, task) else null
                                if (cached != null) {
                                    totalBytes.addAndGet(cached)
                                    finished(task, cached)
                                    completedCount.incrementAndGet()
                                    emitProgressIfDue(force = false)
                                    return@withPermit
                                }
                            }
                            while (attempt < MAX_SEGMENT_ATTEMPTS && !success) {
                                ensureActive()
                                if (audioIdx != null && failedAudioTracksOut?.contains(audioIdx) == true) {
                                    completedCount.incrementAndGet()
                                    emitProgressIfDue(force = false)
                                    return@withPermit
                                }
                                val epochBefore = refreshEpoch.get()
                                val segUrl = currentUrls.get().getOrNull(task.index) ?: task.url
                                if (segUrl.isBlank()) {
                                    if (audioIdx != null && failedAudioTracksOut != null) {
                                        failedAudioTracksOut.add(audioIdx)
                                        completedCount.incrementAndGet()
                                        emitProgressIfDue(force = false)
                                        return@withPermit
                                    }
                                    throw IOException("Missing refreshed URL for segment ${task.index}")
                                }
                                val referer = currentReferer.get()
                                val headers = currentHeaders.get()
                                val allowedOrigin = currentAuthOrigin.get()
                                try {
                                    val written = budget.withPermit {
                                        val started = System.nanoTime()
                                        fetchAndWriteSegment(
                                            url = segUrl,
                                            task = task,
                                            referer = referer,
                                            userAgent = userAgent,
                                            extraHeaders = headers,
                                            authOrigin = allowedOrigin,
                                            keyCache = keyCache,
                                            onBytesRead = { delta ->
                                                totalBytes.addAndGet(delta)
                                                if (delta > 0L) newlyFetchedBytes.addAndGet(delta)
                                                emitProgressIfDue(force = false)
                                            },
                                        ).also { bytes ->
                                            if (audioIdx == null) onDelivery?.invoke(bytes, (System.nanoTime() - started) / 1_000_000)
                                        }
                                    }
                                    if (written <= 0L) throw IOException("Empty segment ${task.index}")
                                    consecutiveRefreshFailures.set(0)
                                    finished(task, written)
                                    completedCount.incrementAndGet()
                                    emitProgressIfDue(force = false)
                                    success = true
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (te: TokenExpiredDownloadException) {
                                    lastError = te
                                    if (hasRefresher) {
                                        var refreshed = false
                                        refreshMutex.withLock {
                                            if (refreshEpoch.get() != epochBefore) {
                                                // Another worker already refreshed URLs for this epoch; retry with fresh URL.
                                                refreshed = true
                                            } else if (
                                                totalRefreshes.get() < MAX_TOKEN_REFRESHES &&
                                                consecutiveRefreshFailures.get() < MAX_CONSECUTIVE_REFRESH_FAILURES
                                            ) {
                                                totalRefreshes.incrementAndGet()
                                                consecutiveRefreshFailures.incrementAndGet()
                                                keyCache.clear()
                                                if (onRefreshStream != null) {
                                                    val batch = onRefreshStream()
                                                    if (batch.urls.isNotEmpty()) {
                                                        currentUrls.set(batch.urls)
                                                    }
                                                    currentReferer.set(batch.referer)
                                                    currentHeaders.set(batch.headers)
                                                    currentAuthOrigin.set(batch.authOrigin)
                                                } else if (onRefreshUrls != null) {
                                                    val (freshUrls, freshReferer) = onRefreshUrls()
                                                    if (freshUrls.isNotEmpty()) {
                                                        currentUrls.set(freshUrls)
                                                    }
                                                    if (freshReferer.isNotBlank()) {
                                                        currentReferer.set(freshReferer)
                                                    }
                                                }
                                                refreshEpoch.incrementAndGet()
                                                refreshed = true
                                            }
                                        }
                                        if (!refreshed) {
                                            throw te
                                        }
                                        delay(250L)
                                    } else {
                                        throw te
                                    }
                                } catch (e: IOException) {
                                    lastError = e
                                    attempt++
                                    if (attempt < MAX_SEGMENT_ATTEMPTS) {
                                        delay(retryDelayMs(e, attempt))
                                    }
                                }
                            }
                            if (!success) {
                                if (audioIdx != null && failedAudioTracksOut != null && lastError !is TokenExpiredDownloadException) {
                                    failedAudioTracksOut.add(audioIdx)
                                    completedCount.incrementAndGet()
                                    emitProgressIfDue(force = false)
                                } else {
                                    throw lastError ?: IOException("Failed to download segment ${task.index}")
                                }
                            }
                        } finally {
                            activeWorkers.decrementAndGet()
                        }
                    }
                }
            }.awaitAll()
        }

        batchCtx.ensureActive()
        emitProgressIfDue(force = true)
        totalBytes.get()
    }

    private suspend fun copyCachedSegment(url: String, task: SegmentDownloadTask): Long? {
        val cache = segmentCache ?: return null
        val partFile = File(task.targetFile.parentFile, "${task.targetFile.name}.part")
        val size = cache.copyTo(url, partFile) ?: return null
        currentCoroutineContext().ensureActive()
        if (task.targetFile.exists()) task.targetFile.delete()
        return if (partFile.renameTo(task.targetFile)) size else null.also { partFile.delete() }
    }

    private suspend fun fetchAndWriteSegment(
        url: String,
        task: SegmentDownloadTask,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String>,
        authOrigin: String?,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        onBytesRead: (Long) -> Unit,
    ): Long {
        val ctx = currentCoroutineContext()
        val req = buildRequest(
            url = url,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            authOrigin = authOrigin,
        )

        val needsAes = task.keyMethod == "AES-128" && task.keyUri.isNotBlank()
        val aesKey = if (needsAes) {
            keyCache[task.keyUri] ?: fetchKeyBytes(task.keyUri, referer, userAgent, extraHeaders, authOrigin).also {
                keyCache.putIfAbsent(task.keyUri, it)
            }
        } else {
            null
        }

        val partFile = File(task.targetFile.parentFile, "${task.targetFile.name}.part")
        task.targetFile.parentFile?.mkdirs()

        return executeCancellable(req) { resp ->
            failForStatus(resp, "segment ${task.index}")
            val body = resp.body ?: throw IOException("Empty response body for segment ${task.index}")

            var received = 0L
            val written: Long = try {
                if (aesKey != null) {
                    val iv = parseAesIv(task.keyIvHex, task.mediaSequence)
                    BufferedOutputStream(FileOutputStream(partFile), IO_BUFFER_BYTES).use { out ->
                        val plainBytes = body.byteStream().use { input ->
                            decryptAes128CbcStreaming(
                                input = input,
                                output = out,
                                key = aesKey,
                                iv = iv,
                                onCiphertext = { n ->
                                    received += n
                                    onBytesRead(n.toLong())
                                },
                                checkCancelled = { ctx.ensureActive() },
                            )
                        }
                        out.flush()
                        plainBytes
                    }
                } else {
                    var sum = 0L
                    BufferedOutputStream(FileOutputStream(partFile), IO_BUFFER_BYTES).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                ctx.ensureActive()
                                val read = input.read(buf)
                                ctx.ensureActive()
                                if (read < 0) break
                                out.write(buf, 0, read)
                                sum += read
                                received = sum
                                onBytesRead(read.toLong())
                            }
                        }
                        out.flush()
                    }
                    sum
                }
            } catch (e: Throwable) {
                partFile.delete()
                // Withdraw the abandoned attempt so retries aren't counted twice.
                onBytesRead(-received)
                ctx.ensureActive()
                throw e
            }

            if (written <= 0L) {
                partFile.delete()
                throw IOException("Zero-byte segment ${task.index}")
            }
            try {
                ctx.ensureActive()
            } catch (ce: CancellationException) {
                partFile.delete()
                throw ce
            }
            if (task.targetFile.exists()) {
                task.targetFile.delete()
            }
            if (!partFile.renameTo(task.targetFile)) {
                partFile.copyTo(task.targetFile, overwrite = true)
                partFile.delete()
            }
            written
        }
    }

    private suspend fun fetchKeyBytes(
        keyUrl: String,
        referer: String,
        userAgent: String,
        extraHeaders: Map<String, String>,
        authOrigin: String?,
    ): ByteArray {
        val req = buildRequest(
            url = keyUrl,
            referer = referer,
            userAgent = userAgent,
            extraHeaders = extraHeaders,
            authOrigin = authOrigin,
        )
        return executeCancellable(req) { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching AES key")
            val bytes = resp.body?.bytes() ?: throw IOException("Empty AES key")
            if (bytes.size != 16) throw IOException("Unexpected AES key length: ${bytes.size}")
            bytes
        }
    }

    companion object {
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val MAX_SEGMENT_ATTEMPTS = 6
        const val MAX_SEGMENT_CONNECTIONS = 12
        private const val CHUNK_BYTES = 8L * 1024L * 1024L
        private const val CHUNK_CONNECTIONS = 4
        private const val MAX_CHUNK_CONNECTIONS = 8
        private const val RAMP_TICKS = 4
        private const val MAX_RETRY_AFTER_MS = 60_000L
        private const val MAX_TOKEN_REFRESHES = 6
        private const val MAX_CONSECUTIVE_REFRESH_FAILURES = 2
        private const val PROGRESS_EMIT_INTERVAL_MS = 250L
        private val contentRangeRe = Regex("""^bytes\s+(\d+)-(\d+|\*)/(\d+|\*)$""", RegexOption.IGNORE_CASE)

        fun createDownloadHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 12
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(24, 5, TimeUnit.MINUTES))
                .dns(PreferIpv4Dns)
                .addNetworkInterceptor(DownloadHeaders.sensitiveCredentialRedirectInterceptor())
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

        /**
         * One more MP4 connection is worth it only if the last one added at least 10% throughput
         * and the server has not asked us to slow down.
         */
        internal fun shouldAddChunkConnection(
            bps: Long,
            baselineBps: Long,
            connections: Int,
            rateLimited: Boolean,
        ): Boolean = !rateLimited && connections < MAX_CHUNK_CONNECTIONS &&
            bps > 0L && bps >= baselineBps + baselineBps / 10

        /** Waits as long as the server asks, otherwise backs off a little more each time. */
        internal fun retryDelayMs(error: Throwable?, attempt: Int): Long =
            (error as? RateLimitedException)?.retryAfterMs?.takeIf { it > 0L }
                ?: (350L * attempt * attempt)

        internal fun failForStatus(resp: Response, what: String) {
            when {
                resp.code == 403 || resp.code == 410 -> throw TokenExpiredDownloadException(resp.code)
                resp.code == 429 || resp.code == 503 -> {
                    val seconds = resp.header("Retry-After")?.trim()?.toLongOrNull() ?: 0L
                    throw RateLimitedException(resp.code, (seconds * 1000L).coerceIn(0L, MAX_RETRY_AFTER_MS))
                }
                !resp.isSuccessful -> throw IOException("HTTP ${resp.code} for $what")
            }
        }

        internal fun rejectNonMediaContentType(raw: String?) {
            val clean = raw?.substringBefore(';')?.trim()?.lowercase().orEmpty()
            if (clean == "text/html" || clean == "application/json" || clean == "application/xhtml+xml") {
                throw IOException("Upstream returned non-media content ($clean)")
            }
        }

        internal fun parseContentRangeStart(raw: String?): Long? =
            raw?.trim()?.let { contentRangeRe.matchEntire(it)?.groupValues?.get(1)?.toLongOrNull() }

        internal fun parseContentRangeTotal(raw: String?): Long? =
            raw?.trim()?.let { contentRangeRe.matchEntire(it)?.groupValues?.get(3)?.toLongOrNull() }

        internal fun parseAesIv(ivHex: String, mediaSequence: Long): ByteArray {
            val clean = ivHex.trim().removePrefix("0x").removePrefix("0X")
            if (clean.length == 32) {
                return ByteArray(16) { idx ->
                    clean.substring(idx * 2, idx * 2 + 2).toInt(16).toByte()
                }
            }
            // RFC 8216: if IV is absent, use 128-bit big-endian media sequence number.
            return ByteBuffer.allocate(16)
                .putLong(0L)
                .putLong(mediaSequence)
                .array()
        }

        /**
         * Decrypts AES-128-CBC (PKCS#5 padding) from [input] into [output] in bounded
         * chunks, so memory use stays at a few buffers regardless of segment size.
         * [onCiphertext] receives each ciphertext chunk size as it is consumed, and
         * [checkCancelled] runs before and after every read so cancellation stops the
         * stream promptly. Invalid padding or a non-block-aligned length surfaces as
         * the same BadPaddingException / IllegalBlockSizeException that
         * `Cipher.doFinal` throws. Returns the number of plaintext bytes written.
         */
        internal fun decryptAes128CbcStreaming(
            input: InputStream,
            output: OutputStream,
            key: ByteArray,
            iv: ByteArray,
            onCiphertext: (Int) -> Unit = {},
            checkCancelled: () -> Unit = {},
        ): Long {
            val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val inBuf = ByteArray(IO_BUFFER_BYTES)
            // CBC decryption holds back at most one 16-byte block, so a single
            // update() call never produces more than IO_BUFFER_BYTES + 16 bytes.
            val outBuf = ByteArray(IO_BUFFER_BYTES + 16)
            var written = 0L
            while (true) {
                checkCancelled()
                val read = input.read(inBuf)
                checkCancelled()
                if (read < 0) break
                onCiphertext(read)
                val n = cipher.update(inBuf, 0, read, outBuf)
                if (n > 0) {
                    output.write(outBuf, 0, n)
                    written += n
                }
            }
            checkCancelled()
            val tail = cipher.doFinal(outBuf, 0)
            output.write(outBuf, 0, tail)
            written += tail
            return written
        }
    }
}
