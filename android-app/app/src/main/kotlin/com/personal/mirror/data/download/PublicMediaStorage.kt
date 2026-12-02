package com.personal.mirror.data.download

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

data class PublishedMedia(
    val playableUri: String,
    val publicDisplayPath: String,
    val sizeBytes: Long,
)

/**
 * Publishes remuxed MP4 files into Android's public Movies/Mirror folder (accessible in Gallery,
 * Files, VLC, MX Player, etc. without needing Mirror installed or open) and provides
 * external-player / share / cleanup / free-space utilities.
 */
object PublicMediaStorage {
    private const val COPY_BUFFER_BYTES = 128 * 1024
    const val MIN_FREE_SPACE_BYTES = 300L * 1024L * 1024L

    fun downloadsWorkRoot(context: Context): File {
        val base = context.getExternalFilesDir(null) ?: context.filesDir
        return File(base, "downloads").apply { mkdirs() }
    }

    fun getStorageStats(context: Context, entries: List<DownloadEntry>): StorageStats {
        val usedByMirror = entries.sumOf { e ->
            if (e.status == DownloadStatus.COMPLETED) e.downloadedBytes.coerceAtLeast(0L)
            else dirSizeBytes(File(e.localDir))
        }
        val probeDir = context.getExternalFilesDir(null) ?: context.filesDir
        val stat = runCatching { StatFs(probeDir.absolutePath) }.getOrNull()
        val freeBytes = stat?.availableBytes ?: 0L
        val totalBytes = stat?.totalBytes ?: 0L
        return StorageStats(
            usedByMirrorBytes = usedByMirror,
            freeDeviceBytes = freeBytes,
            totalDeviceBytes = totalBytes,
        )
    }

    fun hasEnoughFreeSpace(context: Context, requiredBytes: Long = MIN_FREE_SPACE_BYTES): Boolean {
        val probeDir = context.getExternalFilesDir(null) ?: context.filesDir
        val free = runCatching { StatFs(probeDir.absolutePath).availableBytes }.getOrDefault(Long.MAX_VALUE)
        return free >= requiredBytes.coerceAtLeast(MIN_FREE_SPACE_BYTES)
    }

    /**
     * Copies [tempMp4] into public `Movies/Mirror/...` (via MediaStore on API 29+ or public Movies on API 24-28),
     * or falls back to app external Movies folder when [exportToGallery] is false or legacy permission is absent.
     */
    suspend fun publishMp4(
        context: Context,
        tempMp4: File,
        relativeDir: String,
        baseFileName: String,
        exportToGallery: Boolean,
        companionSrtFile: File? = null,
    ): PublishedMedia = withContext(Dispatchers.IO) {
        val mp4Name = "$baseFileName.mp4"
        if (exportToGallery && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val normalizedRel = relativeDir.trim('/') + "/"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, mp4Name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, normalizedRel)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val insertedUri = resolver.insert(collection, values)
            if (insertedUri != null) {
                try {
                    val written = resolver.openOutputStream(insertedUri)?.use { out ->
                        BufferedOutputStream(out, COPY_BUFFER_BYTES).use { bos ->
                            BufferedInputStream(FileInputStream(tempMp4), COPY_BUFFER_BYTES).use { bis ->
                                val buf = ByteArray(COPY_BUFFER_BYTES)
                                var total = 0L
                                while (true) {
                                    val r = bis.read(buf)
                                    if (r < 0) break
                                    bos.write(buf, 0, r)
                                    total += r
                                }
                                bos.flush()
                                total
                            }
                        }
                    } ?: 0L

                    if (written > 0L) {
                        val readyValues = ContentValues().apply {
                            put(MediaStore.Video.Media.IS_PENDING, 0)
                        }
                        resolver.update(insertedUri, readyValues, null, null)
                        return@withContext PublishedMedia(
                            playableUri = insertedUri.toString(),
                            publicDisplayPath = "$normalizedRel$mp4Name",
                            sizeBytes = written,
                        )
                    } else {
                        resolver.delete(insertedUri, null, null)
                    }
                } catch (_: Throwable) {
                    runCatching { resolver.delete(insertedUri, null, null) }
                }
            }
        }

        // Legacy public Movies folder (API 24-28 with storage permission)
        if (exportToGallery && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q && hasLegacyWritePermission(context)) {
            @Suppress("DEPRECATION")
            val moviesRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val subRel = relativeDir.removePrefix("Movies/").removePrefix("Movies").trim('/')
            val targetDir = if (subRel.isNotEmpty()) File(moviesRoot, subRel) else moviesRoot
            targetDir.mkdirs()
            val destFile = uniqueTargetFile(targetDir, baseFileName, "mp4")
            val copied = copyFileBuffered(tempMp4, destFile)
            if (copied > 0L) {
                if (companionSrtFile != null && companionSrtFile.exists()) {
                    val srtDest = File(targetDir, "${destFile.nameWithoutExtension}.srt")
                    runCatching { copyFileBuffered(companionSrtFile, srtDest) }
                }
                MediaScannerConnection.scanFile(
                    context,
                    arrayOf(destFile.absolutePath),
                    arrayOf("video/mp4"),
                    null,
                )
                return@withContext PublishedMedia(
                    playableUri = Uri.fromFile(destFile).toString(),
                    publicDisplayPath = "$relativeDir/${destFile.name}",
                    sizeBytes = copied,
                )
            }
        }

        // Fallback: app external Movies/Mirror directory (always writable, still accessible via Files & FileProvider)
        val appMovies = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: File(context.filesDir, "Movies")
        val subRel = relativeDir.removePrefix("Movies/").removePrefix("Movies").trim('/')
        val targetDir = if (subRel.isNotEmpty()) File(appMovies, subRel) else appMovies
        targetDir.mkdirs()
        val destFile = uniqueTargetFile(targetDir, baseFileName, "mp4")
        val movedOrCopied = if (tempMp4.renameTo(destFile)) {
            destFile.length()
        } else {
            copyFileBuffered(tempMp4, destFile)
        }
        if (companionSrtFile != null && companionSrtFile.exists()) {
            val srtDest = File(targetDir, "${destFile.nameWithoutExtension}.srt")
            runCatching { copyFileBuffered(companionSrtFile, srtDest) }
        }
        PublishedMedia(
            playableUri = Uri.fromFile(destFile).toString(),
            publicDisplayPath = "App Storage/$relativeDir/${destFile.name}",
            sizeBytes = movedOrCopied.coerceAtLeast(destFile.length()),
        )
    }

    fun isPlayableMediaPresent(context: Context, entry: DownloadEntry): Boolean {
        val raw = entry.playableUri
        if (raw.isBlank()) return false
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return false
        return when (uri.scheme) {
            "content" -> runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            "file" -> {
                val f = uri.path?.let { File(it) }
                f != null && f.exists() && f.length() > 0L
            }
            else -> {
                val f = File(raw)
                f.exists() && f.length() > 0L
            }
        }
    }

    fun deleteDownloadFiles(context: Context, entry: DownloadEntry) {
        // 1. Delete public MediaStore or external MP4 file
        val raw = entry.playableUri
        if (raw.isNotBlank()) {
            runCatching {
                val uri = Uri.parse(raw)
                when (uri.scheme) {
                    "content" -> context.contentResolver.delete(uri, null, null)
                    "file" -> uri.path?.let { p ->
                        val f = File(p)
                        if (f.exists()) f.delete()
                        val srt = File(f.parentFile, "${f.nameWithoutExtension}.srt")
                        if (srt.exists()) srt.delete()
                    }
                }
            }
        }
        // 2. Delete local working/metadata/subtitles directory
        if (entry.localDir.isNotBlank()) {
            runCatching { File(entry.localDir).deleteRecursively() }
        }
    }

    fun resolveShareableUri(context: Context, entry: DownloadEntry): Uri? {
        val raw = entry.playableUri
        if (raw.isBlank()) return null
        val uri = runCatching { Uri.parse(raw) }.getOrNull() ?: return null
        return when (uri.scheme) {
            "content" -> uri
            "file" -> {
                val file = uri.path?.let { File(it) } ?: return null
                if (!file.exists()) return null
                runCatching {
                    FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
                }.getOrNull()
            }
            else -> null
        }
    }

    fun openInExternalPlayer(context: Context, entry: DownloadEntry): Boolean {
        val uri = resolveShareableUri(context, entry) ?: return false
        val mime = if (entry.isMp4) "video/mp4" else "application/x-mpegURL"
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(Intent.createChooser(intent, "Open with"))
            true
        }.getOrDefault(false)
    }

    fun shareDownloadedFile(context: Context, entry: DownloadEntry): Boolean {
        val uri = resolveShareableUri(context, entry) ?: return false
        val mime = if (entry.isMp4) "video/mp4" else "*/*"
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, entry.title)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        return runCatching {
            context.startActivity(
                Intent.createChooser(intent, "Share ${entry.title}").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            true
        }.getOrDefault(false)
    }

    private fun hasLegacyWritePermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED

    private fun uniqueTargetFile(dir: File, baseName: String, ext: String): File {
        var candidate = File(dir, "$baseName.$ext")
        var suffix = 2
        while (candidate.exists()) {
            candidate = File(dir, "$baseName ($suffix).$ext")
            suffix++
        }
        return candidate
    }

    private fun copyFileBuffered(src: File, dst: File): Long {
        var total = 0L
        BufferedInputStream(FileInputStream(src), COPY_BUFFER_BYTES).use { bis ->
            BufferedOutputStream(FileOutputStream(dst), COPY_BUFFER_BYTES).use { bos ->
                val buf = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    val r = bis.read(buf)
                    if (r < 0) break
                    bos.write(buf, 0, r)
                    total += r
                }
                bos.flush()
            }
        }
        return total
    }

    private fun dirSizeBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        var sum = 0L
        dir.walkTopDown().forEach { f ->
            if (f.isFile) sum += f.length()
        }
        return sum
    }
}
