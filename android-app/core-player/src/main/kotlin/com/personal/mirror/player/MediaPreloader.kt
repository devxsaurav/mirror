package com.personal.mirror.player

import android.content.Context
import android.net.ConnectivityManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.hls.offline.HlsDownloader
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.personal.mirror.data.api.StreamInfo
import com.personal.mirror.data.api.qualityRank
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

internal data class VariantChoice(val height: Int, val bitrate: Int)

/**
 * Index of the variant playback is likely to open with: the viewer's fixed quality, else the best
 * one the measured speed carries (720p or lower while unmeasured).
 */
internal fun pickPreloadVariant(variants: List<VariantChoice>, preferredHeight: Int?, bitsPerSecond: Long?): Int? {
    if (variants.isEmpty()) return null
    if (preferredHeight != null) {
        return variants.indices.maxWithOrNull(
            compareBy<Int> { qualityRank(variants[it].height, preferredHeight) }.thenBy { variants[it].bitrate },
        )
    }
    val fitting = variants.indices.filter {
        val v = variants[it]
        if (bitsPerSecond == null) v.height <= 720 else v.bitrate <= bitsPerSecond * 3 / 4
    }
    return fitting.maxByOrNull { variants[it].bitrate } ?: variants.indices.minByOrNull { variants[it].bitrate }
}

/** Writes the opening of a stream into the playback cache, using the same requests playback makes. */
@OptIn(UnstableApi::class)
object MediaPreloader {
    private const val HLS_DURATION_US = 10_000_000L
    private const val FILE_BYTES = 8L * 1024 * 1024

    /** Media is only fetched ahead on unmetered networks: the episode may never be watched. */
    fun allowedOnThisNetwork(context: Context): Boolean {
        val connectivity = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        return connectivity != null && connectivity.activeNetwork != null && !connectivity.isActiveNetworkMetered
    }

    suspend fun preload(
        stream: StreamInfo,
        episode: String,
        referer: String,
        userAgent: String,
        streamHttpClient: OkHttpClient,
        mediaCache: SimpleCache,
        preferredHeight: Int?,
        preferredAudio: String?,
        bitsPerSecond: Long?,
    ) = withContext(Dispatchers.IO) {
        val network = StreamingConfig.upstreamFactory(referer, userAgent, streamHttpClient, stream.headers)
        // Duration alone cannot bound an unusually large segment. Share a hard network budget
        // across the playlist, video and audio fetches, including retries.
        val remaining = java.util.concurrent.atomic.AtomicLong(16L * 1024 * 1024)
        val upstream = DataSource.Factory {
            val source = network.createDataSource()
            object : DataSource by source {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    if (length == 0) return 0
                    val available = remaining.get()
                    if (available <= 0) throw java.io.IOException("Preload byte budget reached")
                    val n = source.read(buffer, offset, minOf(length.toLong(), available).toInt())
                    if (n > 0) remaining.addAndGet(-n.toLong())
                    return n
                }
            }
        }
        val keys = AnimeMediaKey(episode, referer, userAgent, stream.headers)
        val cached = CacheDataSource.Factory().setCache(mediaCache).setUpstreamDataSourceFactory(upstream)
            .setCacheKeyFactory { spec -> keys.key(spec.uri.toString()) }
        if (!StreamingConfig.isHlsStream(stream.url, stream.mimeType)) {
            cacheFileStart(Uri.parse(stream.url), cached)
            return@withContext
        }
        for (playlist in mediaPlaylists(Uri.parse(stream.url), upstream, preferredHeight, preferredAudio, bitsPerSecond)) {
            try {
                cacheHlsStart(playlist, cached)
            } finally {
                // Playback always fetches playlists fresh; don't leave this copy behind.
                mediaCache.removeResource(keys.key(playlist.toString()))
            }
        }
    }

    private fun mediaPlaylists(
        url: Uri,
        upstream: DataSource.Factory,
        preferredHeight: Int?,
        preferredAudio: String?,
        bitsPerSecond: Long?,
    ): List<Uri> {
        val source = upstream.createDataSource()
        val parsed = try {
            DataSourceInputStream(source, DataSpec(url)).use { input ->
                input.open()
                HlsPlaylistParser().parse(source.uri ?: url, input)
            }
        } finally {
            source.close()
        }
        val master = parsed as? HlsMultivariantPlaylist ?: return listOf(url)
        val choices = master.variants.map { VariantChoice(it.format.height, it.format.bitrate) }
        val variant = master.variants[pickPreloadVariant(choices, preferredHeight, bitsPerSecond) ?: return emptyList()]
        val renditions = master.audios.filter { it.groupId == variant.audioGroupId }
        val audio = preferredAudio?.let { wanted ->
            renditions.firstOrNull { TrackLogic.matchesLanguage(it.format.language.orEmpty(), it.name, wanted) }
        } ?: renditions.firstOrNull { it.format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0 }
            ?: renditions.firstOrNull()
        return listOfNotNull(variant.url, audio?.url).distinct()
    }

    private suspend fun cacheHlsStart(playlist: Uri, cached: CacheDataSource.Factory) {
        val downloader = HlsDownloader.Factory(cached)
            .setDurationUs(HLS_DURATION_US)
            .create(MediaItem.fromUri(playlist))
        cancellable(downloader::cancel) { downloader.download(null) }
    }

    private suspend fun cacheFileStart(url: Uri, cached: CacheDataSource.Factory) {
        val spec = DataSpec.Builder().setUri(url).setLength(FILE_BYTES).build()
        val writer = CacheWriter(cached.createDataSourceForDownloading(), spec, null, null)
        cancellable(writer::cancel) { writer.cache() }
    }

    /** Runs blocking [work], calling [stop] when the coroutine is cancelled. */
    private suspend fun cancellable(stop: () -> Unit, work: () -> Unit) = coroutineScope {
        val watcher = launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                awaitCancellation()
            } finally {
                stop()
            }
        }
        try {
            runInterruptible { work() }
        } finally {
            watcher.cancel()
        }
    }
}
