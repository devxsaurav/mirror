package com.personal.mirror.data.download

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

sealed class RemuxResult {
    data class Success(val mp4File: File, val durationMs: Long) : RemuxResult()
    data class Failed(val reason: String) : RemuxResult()
}

/**
 * Losslessly transmuxes a local HLS `master.m3u8` (decrypted video + optional audio segments)
 * into a standard `.mp4` file using Media3 [Transformer] with zero re-encoding.
 * Runs on an isolated [HandlerThread] so the main thread is never blocked.
 */
@OptIn(UnstableApi::class)
object Mp4Remuxer {
    private const val TAG = "MirrorRemux"
    private const val POLL_INTERVAL_MS = 250L

    suspend fun remuxLocalHlsToMp4(
        context: Context,
        localMasterM3u8: File,
        outputMp4: File,
        onProgressPercent: (Int) -> Unit,
    ): RemuxResult = suspendCancellableCoroutine { cont ->
        outputMp4.parentFile?.mkdirs()
        if (outputMp4.exists()) outputMp4.delete()

        val finished = AtomicBoolean(false)
        val workerThread = HandlerThread("MirrorMp4Remux").apply { start() }
        val handler = Handler(workerThread.looper)

        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(localMasterM3u8))
            .setMimeType(MimeTypes.APPLICATION_M3U8)
            .build()
        val editedMediaItem = EditedMediaItem.Builder(mediaItem).build()

        var transformerRef: Transformer? = null
        val progressHolder = ProgressHolder()

        fun cleanupAndResume(result: RemuxResult) {
            if (!finished.compareAndSet(false, true)) return
            handler.removeCallbacksAndMessages(null)
            workerThread.quitSafely()
            if (cont.isActive) {
                cont.resume(result)
            }
        }

        val pollRunnable = object : Runnable {
            override fun run() {
                if (finished.get()) return
                val t = transformerRef ?: return
                val state = runCatching { t.getProgress(progressHolder) }.getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                if (state == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgressPercent(progressHolder.progress.coerceIn(0, 100))
                }
                handler.postDelayed(this, POLL_INTERVAL_MS)
            }
        }

        handler.post {
            try {
                val transformer = Transformer.Builder(context.applicationContext)
                    .setLooper(workerThread.looper)
                    .addListener(
                        object : Transformer.Listener {
                            override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                                onProgressPercent(100)
                                if (outputMp4.exists() && outputMp4.length() > 0L) {
                                    Log.i(TAG, "Remuxed MP4 cleanly (${outputMp4.length()} bytes)")
                                    cleanupAndResume(
                                        RemuxResult.Success(
                                            mp4File = outputMp4,
                                            durationMs = exportResult.approximateDurationMs.coerceAtLeast(0L),
                                        ),
                                    )
                                } else {
                                    cleanupAndResume(RemuxResult.Failed("Remux produced empty MP4"))
                                }
                            }

                            override fun onError(
                                composition: Composition,
                                exportResult: ExportResult,
                                exportException: ExportException,
                            ) {
                                Log.w(TAG, "MP4 remux error: ${exportException.message}", exportException)
                                outputMp4.delete()
                                cleanupAndResume(
                                    RemuxResult.Failed(exportException.message ?: "MP4 remux failed"),
                                )
                            }
                        },
                    )
                    .build()
                transformerRef = transformer
                transformer.start(editedMediaItem, outputMp4.absolutePath)
                handler.postDelayed(pollRunnable, POLL_INTERVAL_MS)
            } catch (t: Throwable) {
                Log.w(TAG, "Unable to start MP4 remux: ${t.message}", t)
                outputMp4.delete()
                cleanupAndResume(RemuxResult.Failed(t.message ?: "MP4 remux initialization failed"))
            }
        }

        cont.invokeOnCancellation {
            if (finished.compareAndSet(false, true)) {
                handler.post {
                    runCatching { transformerRef?.cancel() }
                    outputMp4.delete()
                    handler.removeCallbacksAndMessages(null)
                    workerThread.quitSafely()
                }
            }
        }
    }
}
