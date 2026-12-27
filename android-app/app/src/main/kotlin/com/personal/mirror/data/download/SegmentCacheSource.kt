package com.personal.mirror.data.download

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream

/** Segments the player already holds on disk. */
fun interface SegmentCacheSource {
    /**
     * Writes the whole resource cached for exactly [url] into [dest] and returns its size.
     * Returns null, leaving no file, unless every byte of it is available.
     */
    fun copyTo(url: String, dest: File): Long?
}

/** Reads a complete span set under the player's episode and request identity. */
@OptIn(UnstableApi::class)
internal class Media3SegmentCache(private val cache: () -> Cache?) : SegmentCacheSource {
    override fun copyTo(url: String, dest: File): Long? = runCatching<Long?> {
        val store = cache() ?: return@runCatching null
        val length = ContentMetadata.getContentLength(store.getContentMetadata(url))
        if (length <= 0L || !store.isCached(url, 0L, length)) return@runCatching null
        dest.parentFile?.mkdirs()
        var at = 0L
        FileOutputStream(dest).use { out ->
            for (span in store.getCachedSpans(url).sortedBy { it.position }) {
                val file = span.file ?: continue
                if (span.position != at) break
                FileInputStream(file).use { at += it.copyTo(out) }
            }
        }
        if (at == length) length else null.also { dest.delete() }
    }.getOrElse {
        // The evictor can remove a span while it is being read; fetch it from the network instead.
        dest.delete()
        null
    }
}
