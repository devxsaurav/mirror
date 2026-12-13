package com.personal.mirror.data.download

import com.personal.mirror.player.PreferIpv4Dns
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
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
)

/**
 * High-throughput parallel HLS segment fetcher with:
 * - Bounded worker concurrency (saturates Wi-Fi while avoiding CDN throttling)
 * - Atomic `.part` -> final file writes for crash-safe, zero-loss pause/resume
 * - AES-128 HLS decryption when upstream uses `#EXT-X-KEY:METHOD=AES-128`
 * - Deduplicated mid-download HTTP 403/410 token refresh across parallel workers
 * - Smooth EMA throughput calculation and throttled progress callbacks
 */
class ParallelSegmentDownloader(
    private val http: OkHttpClient = createDownloadHttpClient(),
) {
    suspend fun fetchText(url: String, referer: String, userAgent: String): String = withContext(Dispatchers.IO) {
        val safeUrl = url.replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
        val req = Request.Builder()
            .url(safeUrl)
            .header("Referer", referer)
            .header("User-Agent", userAgent)
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} fetching manifest")
            }
            resp.body?.string().orEmpty()
        }
    }

    suspend fun downloadFile(url: String, target: File, referer: String, userAgent: String): Boolean =
        withContext(Dispatchers.IO) {
            if (target.exists() && target.length() > 0L) return@withContext true
            val safeUrl = url.replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
            val req = Request.Builder()
                .url(safeUrl)
                .header("Referer", referer)
                .header("User-Agent", userAgent)
                .build()
            runCatching {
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
        checkStorageOk: () -> Boolean = { true },
        onRefreshUrls: (suspend () -> Pair<List<String>, String>)? = null,
        failedAudioTracksOut: MutableSet<Int>? = null,
        onProgress: (SegmentBatchProgress) -> Unit,
    ): Long = withContext(Dispatchers.IO) {
        if (initialTasks.isEmpty()) return@withContext 0L

        val totalCount = initialTasks.size
        val semaphore = Semaphore(concurrency.coerceIn(1, 8))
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

        // Emit immediate baseline progress (great UX on resume so bar jumps right to 42%).
        onProgress(
            SegmentBatchProgress(
                completedCount = completedCount.get(),
                totalCount = totalCount,
                downloadedBytes = totalBytes.get(),
                bytesPerSecond = 0L,
                activeWorkers = 0,
            ),
        )

        if (pendingTasks.isEmpty()) return@withContext totalBytes.get()

        // Shared refresh state guarded by mutex so parallel workers don't stampede player.php.
        val refreshMutex = Mutex()
        val currentUrls = AtomicReference(initialTasks.map { it.url })
        val currentReferer = AtomicReference(initialReferer)
        val refreshEpoch = AtomicInteger(0)
        val totalRefreshes = AtomicInteger(0)
        val consecutiveRefreshFailures = AtomicInteger(0)
        val keyCache = ConcurrentHashMap<String, ByteArray>()

        fun emitProgressIfDue(force: Boolean = false) {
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

            onProgress(
                SegmentBatchProgress(
                    completedCount = completedCount.get(),
                    totalCount = totalCount,
                    downloadedBytes = totalBytes.get(),
                    bytesPerSecond = smoothedBps.get(),
                    activeWorkers = activeWorkers.get(),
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
                                try {
                                    val written = fetchAndWriteSegment(
                                        url = segUrl,
                                        task = task,
                                        referer = referer,
                                        userAgent = userAgent,
                                        keyCache = keyCache,
                                        onBytesRead = { delta ->
                                            totalBytes.addAndGet(delta)
                                            newlyFetchedBytes.addAndGet(delta)
                                            emitProgressIfDue(force = false)
                                        },
                                    )
                                    if (written <= 0L) throw IOException("Empty segment ${task.index}")
                                    consecutiveRefreshFailures.set(0)
                                    completedCount.incrementAndGet()
                                    emitProgressIfDue(force = false)
                                    success = true
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (te: TokenExpiredDownloadException) {
                                    lastError = te
                                    if (onRefreshUrls != null) {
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
                                                val (freshUrls, freshReferer) = onRefreshUrls()
                                                if (freshUrls.isNotEmpty()) {
                                                    currentUrls.set(freshUrls)
                                                }
                                                if (freshReferer.isNotBlank()) {
                                                    currentReferer.set(freshReferer)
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
                                        delay(350L * attempt * attempt)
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

        emitProgressIfDue(force = true)
        totalBytes.get()
    }

    private fun fetchAndWriteSegment(
        url: String,
        task: SegmentDownloadTask,
        referer: String,
        userAgent: String,
        keyCache: ConcurrentHashMap<String, ByteArray>,
        onBytesRead: (Long) -> Unit,
    ): Long {
        val safeUrl = url.replace("[", "%5B").replace("]", "%5D").replace(" ", "%20")
        val req = Request.Builder()
            .url(safeUrl)
            .header("Referer", referer)
            .header("User-Agent", userAgent)
            .build()

        val needsAes = task.keyMethod == "AES-128" && task.keyUri.isNotBlank()
        val aesKey = if (needsAes) {
            keyCache.getOrPut(task.keyUri) { fetchKeyBytes(task.keyUri, referer, userAgent) }
        } else {
            null
        }

        val partFile = File(task.targetFile.parentFile, "${task.targetFile.name}.part")
        task.targetFile.parentFile?.mkdirs()

        return http.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (resp.code == 429 || resp.code == 503) {
                throw IOException("CDN rate-limited (HTTP ${resp.code})")
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code} for segment ${task.index}")
            }
            val body = resp.body ?: throw IOException("Empty response body for segment ${task.index}")

            val written: Long = try {
                if (aesKey != null) {
                    val encrypted = body.bytes()
                    onBytesRead(encrypted.size.toLong())
                    val iv = parseAesIv(task.keyIvHex, task.mediaSequence)
                    val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(aesKey, "AES"), IvParameterSpec(iv))
                    val decrypted = cipher.doFinal(encrypted)
                    BufferedOutputStream(FileOutputStream(partFile), IO_BUFFER_BYTES).use { out ->
                        out.write(decrypted)
                        out.flush()
                    }
                    decrypted.size.toLong()
                } else {
                    var sum = 0L
                    BufferedOutputStream(FileOutputStream(partFile), IO_BUFFER_BYTES).use { out ->
                        body.byteStream().use { input ->
                            val buf = ByteArray(IO_BUFFER_BYTES)
                            while (true) {
                                val read = input.read(buf)
                                if (read < 0) break
                                out.write(buf, 0, read)
                                sum += read
                                onBytesRead(read.toLong())
                            }
                        }
                        out.flush()
                    }
                    sum
                }
            } catch (e: Throwable) {
                partFile.delete()
                throw e
            }

            if (written <= 0L) {
                partFile.delete()
                throw IOException("Zero-byte segment ${task.index}")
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

    private fun fetchKeyBytes(keyUrl: String, referer: String, userAgent: String): ByteArray {
        val req = Request.Builder()
            .url(keyUrl)
            .header("Referer", referer)
            .header("User-Agent", userAgent)
            .build()
        http.newCall(req).execute().use { resp ->
            if (resp.code == 403 || resp.code == 410) {
                throw TokenExpiredDownloadException(resp.code)
            }
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code} fetching AES key")
            val bytes = resp.body?.bytes() ?: throw IOException("Empty AES key")
            if (bytes.size != 16) throw IOException("Unexpected AES key length: ${bytes.size}")
            return bytes
        }
    }

    companion object {
        private const val IO_BUFFER_BYTES = 64 * 1024
        private const val MAX_SEGMENT_ATTEMPTS = 4
        private const val MAX_TOKEN_REFRESHES = 6
        private const val MAX_CONSECUTIVE_REFRESH_FAILURES = 2
        private const val PROGRESS_EMIT_INTERVAL_MS = 250L

        fun createDownloadHttpClient(): OkHttpClient {
            val dispatcher = Dispatcher().apply {
                maxRequests = 48
                maxRequestsPerHost = 12
            }
            return OkHttpClient.Builder()
                .dispatcher(dispatcher)
                .connectionPool(ConnectionPool(16, 5, TimeUnit.MINUTES))
                .dns(PreferIpv4Dns)
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(25, TimeUnit.SECONDS)
                .writeTimeout(12, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
        }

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
    }
}
