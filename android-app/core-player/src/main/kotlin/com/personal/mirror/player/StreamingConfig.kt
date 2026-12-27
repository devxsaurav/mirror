package com.personal.mirror.player

import android.app.ActivityManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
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
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.mediacodec.MediaCodecInfo
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.trackselection.AdaptiveTrackSelection
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.upstream.BandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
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

/**
 * Hardware-aware streaming resource profile.
 * Mobile uses generous buffering + 150 MB disk segment cache for variable cellular links,
 * while Android TV profiles enforce strict byte caps and disable disk segment caching
 * to protect low-RAM sticks (1–1.5 GB RAM) and small eMMC flash storage.
 */
data class StreamingProfile(
    val name: String,
    val minBufferMs: Int,
    val maxBufferMs: Int,
    val bufferForPlaybackMs: Int,
    val bufferForPlaybackAfterRebufferMs: Int,
    val backBufferMs: Int,
    val targetBufferBytes: Int, // C.LENGTH_UNSET for ExoPlayer default
    val prioritizeTimeOverSizeThresholds: Boolean,
    val mediaCacheBytes: Long, // 0 = disabled (no eMMC segment writes)
    val maxRequests: Int,
    val maxRequestsPerHost: Int,
    val maxIdleConnections: Int,
    val minLoadableRetryCount: Int,
) {
    companion object {
        val Mobile = StreamingProfile(
            name = "mobile",
            minBufferMs = 25_000,
            maxBufferMs = 90_000,
            bufferForPlaybackMs = 1_500,
            bufferForPlaybackAfterRebufferMs = 2_500,
            backBufferMs = 30_000,
            targetBufferBytes = C.LENGTH_UNSET,
            prioritizeTimeOverSizeThresholds = true,
            mediaCacheBytes = 150L * 1024L * 1024L,
            maxRequests = 64,
            maxRequestsPerHost = 16,
            maxIdleConnections = 12,
            minLoadableRetryCount = 5,
        )

        val TvStandard = StreamingProfile(
            name = "tv_standard",
            minBufferMs = 25_000,
            maxBufferMs = 60_000,
            bufferForPlaybackMs = 2_000,
            bufferForPlaybackAfterRebufferMs = 4_000,
            backBufferMs = 10_000,
            targetBufferBytes = 48 * 1024 * 1024, // 48 MB cap (10s back-buffer + 35-45s 1080p forward buffer)
            prioritizeTimeOverSizeThresholds = false,
            mediaCacheBytes = 0L, // Disabled on TV to preserve eMMC & flash
            maxRequests = 24,
            maxRequestsPerHost = 10,
            maxIdleConnections = 8,
            minLoadableRetryCount = 5,
        )

        val TvLowRam = StreamingProfile(
            name = "tv_low_ram",
            minBufferMs = 18_000,
            maxBufferMs = 36_000,
            bufferForPlaybackMs = 2_000,
            bufferForPlaybackAfterRebufferMs = 3_500,
            backBufferMs = 0, // Zero back-buffer RAM retention on 1-1.5 GB sticks
            targetBufferBytes = 24 * 1024 * 1024, // 24 MB cap dedicated 100% to forward buffer
            prioritizeTimeOverSizeThresholds = false,
            mediaCacheBytes = 0L,
            maxRequests = 16,
            maxRequestsPerHost = 6,
            maxIdleConnections = 5,
            minLoadableRetryCount = 5,
        )

        fun forTv(context: Context): StreamingProfile {
            val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
            val memInfo = ActivityManager.MemoryInfo()
            val totalRamMb = if (am != null) {
                runCatching {
                    am.getMemoryInfo(memInfo)
                    memInfo.totalMem / (1024L * 1024L)
                }.getOrDefault(0L)
            } else {
                0L
            }
            return resolveTvProfile(
                isLowRamDevice = am?.isLowRamDevice == true,
                memoryClassMb = am?.memoryClass ?: 256,
                totalRamMb = totalRamMb,
            )
        }

        internal fun resolveTvProfile(
            isLowRamDevice: Boolean,
            memoryClassMb: Int,
            totalRamMb: Long = 0L,
        ): StreamingProfile = when {
            isLowRamDevice -> TvLowRam
            totalRamMb > 0L -> if (totalRamMb <= 1_536L) TvLowRam else TvStandard
            memoryClassMb <= 128 -> TvLowRam
            else -> TvStandard
        }
    }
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
     * Dedicated OkHttpClient for HLS video/audio streaming with profile-tuned concurrency
     * and connection pool so segments never queue behind API or subtitle calls.
     */
    fun createStreamHttpClient(profile: StreamingProfile = StreamingProfile.Mobile): OkHttpClient {
        val dispatcher = Dispatcher().apply {
            maxRequests = profile.maxRequests
            maxRequestsPerHost = profile.maxRequestsPerHost
        }
        return OkHttpClient.Builder()
            .dispatcher(dispatcher)
            .connectionPool(ConnectionPool(profile.maxIdleConnections, 5, TimeUnit.MINUTES))
            .dns(PreferIpv4Dns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .writeTimeout(10, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun createMediaCache(
        context: Context,
        profile: StreamingProfile = StreamingProfile.Mobile,
    ): SimpleCache? {
        if (profile.mediaCacheBytes <= 0L) return null
        val cacheDir = File(context.cacheDir, "media_cache")
        val evictor = LeastRecentlyUsedCacheEvictor(profile.mediaCacheBytes)
        val dbProvider = StandaloneDatabaseProvider(context)
        return SimpleCache(cacheDir, evictor, dbProvider)
    }

    private const val INITIAL_BITRATE = 8_000_000L

    /** Measured bits per second, or null while the meter still reports its starting guess. */
    fun measuredBitrate(meter: BandwidthMeter): Long? =
        meter.bitrateEstimate.takeIf { it > 0L && it != INITIAL_BITRATE }

    fun createBandwidthMeter(context: Context): DefaultBandwidthMeter =
        DefaultBandwidthMeter.Builder(context)
            .setInitialBitrateEstimate(INITIAL_BITRATE)
            .setResetOnNetworkTypeChange(true)
            .build()

    fun createExoPlayer(
        context: Context,
        bandwidthMeter: BandwidthMeter,
        profile: StreamingProfile = StreamingProfile.Mobile,
    ): ExoPlayer {
        val loadControlBuilder = DefaultLoadControl.Builder()
            .setBufferDurationsMs(
                profile.minBufferMs,
                profile.maxBufferMs,
                profile.bufferForPlaybackMs,
                profile.bufferForPlaybackAfterRebufferMs,
            )
            .setBackBuffer(
                profile.backBufferMs,
                /* retainBackBufferFromKeyframe = */ profile.backBufferMs > 0,
            )
            .setPrioritizeTimeOverSizeThresholds(profile.prioritizeTimeOverSizeThresholds)

        if (profile.targetBufferBytes > 0) {
            loadControlBuilder.setTargetBufferBytes(profile.targetBufferBytes)
        }

        val adaptiveFactory = AdaptiveTrackSelection.Factory(
            /* minDurationForQualityIncreaseMs = */ 8_000,
            /* maxDurationForQualityDecreaseMs = */ 20_000,
            /* minDurationToRetainAfterDiscardMs = */ 20_000,
            /* bandwidthFraction = */ 0.75f,
        )
        val trackSelector = DefaultTrackSelector(context, adaptiveFactory)
        val renderersFactory = AdaptiveCropSafeRenderersFactory(context)
            .setEnableDecoderFallback(true)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()

        return ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControlBuilder.build())
            .setTrackSelector(trackSelector)
            .setBandwidthMeter(bandwidthMeter)
            .setAudioAttributes(audioAttributes, /* handleAudioFocus = */ true)
            .setHandleAudioBecomingNoisy(true)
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

    /** Network requests for one stream, with its signed headers. Preload and playback share it. */
    internal fun upstreamFactory(
        referer: String,
        userAgent: String,
        streamHttpClient: OkHttpClient,
        headers: Map<String, String>,
    ): OkHttpDataSource.Factory {
        val effectiveUserAgent = headers.entries
            .firstOrNull { it.key.equals("User-Agent", ignoreCase = true) && it.value.isNotBlank() }
            ?.value
            ?: userAgent
        return OkHttpDataSource.Factory(streamHttpClient)
            .setUserAgent(effectiveUserAgent)
            .setDefaultRequestProperties(buildStreamHeaders(referer = referer, extraHeaders = headers))
    }

    fun createMediaSource(
        streamUrl: String,
        referer: String,
        userAgent: String,
        streamHttpClient: OkHttpClient,
        mediaCache: SimpleCache?,
        retryCount: Int = MIN_LOADABLE_RETRY_COUNT,
        headers: Map<String, String> = emptyMap(),
        mimeType: String = "",
        animeEpisode: String? = null,
    ): MediaSource {
        val upstreamFactory = upstreamFactory(referer, userAgent, streamHttpClient, headers)

        val dataSourceFactory: DataSource.Factory = if (mediaCache != null) {
            val cacheDsFactory = CacheDataSource.Factory()
                .setCache(mediaCache)
                .setUpstreamDataSourceFactory(upstreamFactory)
                .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
            if (animeEpisode != null) {
                val keys = AnimeMediaKey(animeEpisode, referer, userAgent, headers)
                cacheDsFactory.setCacheKeyFactory { spec -> keys.key(spec.uri.toString()) }
            }
            SegmentCachingDataSourceFactory(
                upstreamFactory = upstreamFactory,
                cacheFactory = cacheDsFactory,
            )
        } else {
            upstreamFactory
        }

        val retryPolicy = DefaultLoadErrorHandlingPolicy(retryCount)
        val mediaItem = MediaItem.fromUri(streamUrl)

        return if (isHlsStream(streamUrl, mimeType)) {
            // Some providers serve playlists and keys at extensionless URLs.
            HlsMediaSource.Factory(androidx.media3.exoplayer.hls.HlsDataSourceFactory { type ->
                if (type == C.DATA_TYPE_MANIFEST || type == C.DATA_TYPE_DRM) upstreamFactory.createDataSource()
                else dataSourceFactory.createDataSource()
            })
                .setAllowChunklessPreparation(true)
                .setLoadErrorHandlingPolicy(retryPolicy)
                .createMediaSource(mediaItem)
        } else {
            DefaultMediaSourceFactory(dataSourceFactory)
                .setLoadErrorHandlingPolicy(retryPolicy)
                .createMediaSource(mediaItem)
        }
    }

    internal fun buildStreamHeaders(
        referer: String,
        extraHeaders: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val merged = LinkedHashMap<String, String>()
        var hasReferer = false
        for ((k, v) in extraHeaders) {
            if (k.isBlank() || v.isBlank()) continue
            if (k.equals("User-Agent", ignoreCase = true)) continue
            if (k.equals("Referer", ignoreCase = true)) hasReferer = true
            merged[k] = v
        }
        if (!hasReferer && referer.isNotBlank()) {
            merged["Referer"] = referer
        }
        return merged
    }

    fun isHlsStream(url: String, mimeType: String = ""): Boolean {
        if (mimeType.equals("application/x-mpegURL", ignoreCase = true)) return true
        if (mimeType.equals("video/mp4", ignoreCase = true)) return false
        return isHlsUrl(url)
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

    /**
     * Goldfish hardware decoders (Android Emulator) fail to update SurfaceFlinger sourceCrop
     * during in-place adaptive resolution changes, leaving smaller frames drawn in the top-left
     * corner over frozen higher-resolution pixels. Resetting the decoder and sizing its buffers
     * to the active format avoids the crop bug without affecting real hardware adaptive playback.
     */
    internal fun needsResolutionChangeCodecReset(codecName: String): Boolean =
        codecName.startsWith("c2.goldfish.", ignoreCase = true) ||
            codecName.startsWith("OMX.goldfish.", ignoreCase = true)
}

@OptIn(UnstableApi::class)
private class AdaptiveCropSafeRenderersFactory(
    context: Context,
) : DefaultRenderersFactory(context) {
    override fun buildVideoRenderers(
        context: Context,
        extensionRendererMode: Int,
        mediaCodecSelector: MediaCodecSelector,
        enableDecoderFallback: Boolean,
        eventHandler: Handler,
        eventListener: VideoRendererEventListener,
        allowedVideoJoiningTimeMs: Long,
        out: ArrayList<Renderer>,
    ) {
        val builder = MediaCodecVideoRenderer.Builder(context)
            .setCodecAdapterFactory(codecAdapterFactory)
            .setMediaCodecSelector(mediaCodecSelector)
            .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
            .setEnableDecoderFallback(enableDecoderFallback)
            .setEventHandler(eventHandler)
            .setEventListener(eventListener)
            .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
        out.add(AdaptiveCropSafeVideoRenderer(builder))
    }
}

@OptIn(UnstableApi::class)
private class AdaptiveCropSafeVideoRenderer(
    builder: Builder,
) : MediaCodecVideoRenderer(builder) {
    override fun canReuseCodec(
        codecInfo: MediaCodecInfo,
        oldFormat: Format,
        newFormat: Format,
        isNewFormatComplete: Boolean,
    ): DecoderReuseEvaluation {
        if (StreamingConfig.needsResolutionChangeCodecReset(codecInfo.name) &&
            (oldFormat.width != newFormat.width || oldFormat.height != newFormat.height)
        ) {
            return DecoderReuseEvaluation(
                codecInfo.name,
                oldFormat,
                newFormat,
                DecoderReuseEvaluation.REUSE_RESULT_NO,
                DecoderReuseEvaluation.DISCARD_REASON_VIDEO_RESOLUTION_CHANGED,
            )
        }
        return super.canReuseCodec(codecInfo, oldFormat, newFormat, isNewFormatComplete)
    }

    override fun getCodecMaxValues(
        codecInfo: MediaCodecInfo,
        format: Format,
        streamFormats: Array<Format>,
    ): CodecMaxValues {
        val base = super.getCodecMaxValues(codecInfo, format, streamFormats)
        if (StreamingConfig.needsResolutionChangeCodecReset(codecInfo.name) &&
            format.width > 0 &&
            format.height > 0
        ) {
            return CodecMaxValues(format.width, format.height, base.inputSize)
        }
        return base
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
