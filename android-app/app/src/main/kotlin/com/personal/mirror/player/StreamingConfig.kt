package com.personal.mirror.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/**
 * Prioritizes IPv4 addresses ahead of IPv6 while retaining IPv6 as fallback.
 * Avoids multi-second connection stalls on dual-stack mobile/Wi-Fi networks where
 * CDN IPv6 routes lag or blackhole before falling back to IPv4.
 */
object PreferIpv4Dns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        sortIpv4First(Dns.SYSTEM.lookup(hostname))

    internal fun sortIpv4First(addresses: List<InetAddress>): List<InetAddress> =
        addresses.sortedBy { if (it is Inet4Address) 0 else 1 }
}

@OptIn(UnstableApi::class)
object StreamingConfig {
    const val MIN_BUFFER_MS = 25_000
    const val MAX_BUFFER_MS = 90_000
    const val BUFFER_FOR_PLAYBACK_MS = 1_500
    const val BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS = 2_500
    const val BACK_BUFFER_MS = 30_000
    const val MEDIA_CACHE_BYTES = 150L * 1024L * 1024L
    const val MIN_LOADABLE_RETRY_COUNT = 5

    /**
     * Dedicated OkHttpClient for HLS video/audio streaming with higher per-host concurrency
     * and a deeper warm connection pool so video/audio segments never queue behind API or subtitle calls.
     */
    fun createStreamHttpClient(): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 16
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(12, 5, TimeUnit.MINUTES))
            .dns(PreferIpv4Dns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun createMediaCache(context: Context): SimpleCache {
        val cacheDir = File(context.cacheDir, "media_cache")
        val evictor = LeastRecentlyUsedCacheEvictor(MEDIA_CACHE_BYTES)
        val dbProvider = StandaloneDatabaseProvider(context)
        return SimpleCache(cacheDir, evictor, dbProvider)
    }

    fun createBandwidthMeter(context: Context): DefaultBandwidthMeter =
        DefaultBandwidthMeter.Builder(context)
            .setResetOnNetworkTypeChange(true)
            .build()

    fun createExoPlayer(
        context: Context,
        bandwidthMeter: BandwidthMeter,
    ): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                MIN_BUFFER_MS,
                MAX_BUFFER_MS,
                BUFFER_FOR_PLAYBACK_MS,
                BUFFER_FOR_PLAYBACK_AFTER_REBUFFER_MS,
            )
            .setBackBuffer(BACK_BUFFER_MS, /* retainBackBufferFromKeyframe = */ true)
            .setPrioritizeTimeOverSizeThresholds(true)
            .build()

        val adaptiveFactory = AdaptiveTrackSelection.Factory(
            /* minDurationForQualityIncreaseMs = */ 10_000,
            /* maxDurationForQualityDecreaseMs = */ 15_000,
            /* minDurationToRetainAfterDiscardMs = */ 20_000,
            /* bandwidthFraction = */ 0.70f,
        )
        val trackSelector = DefaultTrackSelector(context, adaptiveFactory)
        val renderersFactory = DefaultRenderersFactory(context)
            .setEnableDecoderFallback(true)

        return ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .build()
    }

    /**
     * Builds a zero-network local MediaSource for offline downloads (either public MediaStore/file MP4
     * or fallback local HLS master.m3u8).
     */
    fun createLocalMediaSource(
        context: Context,
        playableUri: String,
        isMp4: Boolean,
    ): MediaSource {
        val dataSourceFactory = DefaultDataSource.Factory(context)
        val mediaItem = MediaItem.fromUri(Uri.parse(playableUri))
        return if (!isMp4 && isHlsUrl(playableUri)) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .createMediaSource(mediaItem)
        }
    }

    fun createMediaSource(
        streamUrl: String,
        referer: String,
        userAgent: String,
        streamHttpClient: OkHttpClient,
        mediaCache: SimpleCache?,
    ): MediaSource {
        val upstreamFactory = OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(userAgent)
            .setDefaultRequestProperties(mapOf("Referer" to referer))

        val dataSourceFactory: DataSource.Factory = if (mediaCache != null) {
            val cacheDsFactory = CacheDataSource.Factory()
                .setCache(mediaCache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            SegmentCachingDataSourceFactory(
                upstreamFactory = upstreamFactory,
                cacheFactory = cacheDsFactory,
            )
        } else {
            upstreamFactory
        }

        val retryPolicy = DefaultLoadErrorHandlingPolicy(MIN_LOADABLE_RETRY_COUNT)
        val mediaItem = MediaItem.fromUri(streamUrl)

        return if (isHlsUrl(streamUrl)) {
            HlsMediaSource.Factory(dataSourceFactory)
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(retryPolicy)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(retryPolicy)
                .createMediaSource(mediaItem)
        }
    }

    internal fun isHlsUrl(url: String): Boolean {
        val path = url.substringBefore('?').substringBefore('#')
        return path.endsWith(".m3u8", ignoreCase = true) || url.contains(".m3u8", ignoreCase = true)
    }

    internal fun shouldCacheUri(uri: Uri?): Boolean = shouldCachePath(uri?.path)

    internal fun shouldCachePath(path: String?): Boolean {
        val clean = path?.lowercase().orEmpty()
        // Never serve HLS playlists from disk cache so token refreshes and playlist updates stay fresh.
        return !clean.endsWith(".m3u8")
    }
}

/**
 * Routes HLS manifests straight to the network while caching video/audio media segments
 * (including NetMirror's disguised .woff2/.js/.jpg MPEG-TS chunks) on disk for instant
 * rewinds, replay, and recovery from brief stalls.
 */
@OptIn(UnstableApi::class)
private class SegmentCachingDataSourceFactory(
    private val upstreamFactory: DataSource.Factory,
    private val cacheFactory: DataSource.Factory,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = SegmentCachingDataSource(
        upstream = upstreamFactory.createDataSource(),
        cached = cacheFactory.createDataSource(),
    )
}

@OptIn(UnstableApi::class)
private class SegmentCachingDataSource(
    private val upstream: DataSource,
    private val cached: DataSource,
) : DataSource {
    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        upstream.addTransferListener(transferListener)
        cached.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val chosen = if (StreamingConfig.shouldCacheUri(dataSpec.uri)) cached else upstream
        active = chosen
        return chosen.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: -1

    override fun getUri(): Uri? = active?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        active?.responseHeaders ?: emptyMap()

    override fun close() {
        val current = active
        active = null
        current?.close()
    }
}
