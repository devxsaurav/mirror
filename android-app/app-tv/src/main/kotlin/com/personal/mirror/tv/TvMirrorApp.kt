package com.personal.mirror.tv

import android.app.Activity
import android.app.ActivityManager
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.imageLoader
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.data.anime.AnimeService
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.MirrorDatabase
import com.personal.mirror.data.telemetry.Telemetry
import com.personal.mirror.data.update.AppUpdater
import com.personal.mirror.data.update.UpdateTarget
import com.personal.mirror.data.vegaplay.VegaPlayCatalog
import com.personal.mirror.player.PreferIpv4Dns
import com.personal.mirror.player.StreamingConfig
import com.personal.mirror.player.StreamingProfile
import com.personal.mirror.tv.discord.TvDiscordPresence
import com.personal.mirror.tv.remote.TvCastController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class TvMirrorApp : Application(), ImageLoaderFactory {

    lateinit var prefs: AppPrefs
        private set
    lateinit var api: NetMirrorClient
        private set
    lateinit var local: LocalRepository
        private set
    lateinit var updater: AppUpdater
        private set
    lateinit var httpClient: OkHttpClient
        private set
    lateinit var streamHttpClient: OkHttpClient
        private set
    lateinit var bandwidthMeter: DefaultBandwidthMeter
        private set
    lateinit var streamingProfile: StreamingProfile
        private set
    lateinit var castController: TvCastController
        private set
    lateinit var discord: TvDiscordPresence
        private set

    var isLowRamTv: Boolean = false
        private set

    /** For work that must finish even if the screen that started it is gone. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        instance = this

        streamingProfile = StreamingProfile.forTv(this)
        isLowRamTv = streamingProfile == StreamingProfile.TvLowRam

        prefs = AppPrefs(this)
        httpClient = NetMirrorClient.defaultHttpClient()
        streamHttpClient = StreamingConfig.createStreamHttpClient(streamingProfile)
        bandwidthMeter = StreamingConfig.createBandwidthMeter(this)
        api = NetMirrorClient(
            configProvider = { prefs.currentApiConfig() },
            tokenProvider = { prefs.currentToken() },
            http = httpClient,
            animeService = AnimeService.createDefault(httpClient),
            vegaPlay = VegaPlayCatalog(),
        )
        val database = MirrorDatabase(this)
        local = LocalRepository(database)
        updater = AppUpdater(
            context = this,
            http = httpClient,
            currentVersion = BuildConfig.VERSION_NAME,
            applicationId = BuildConfig.APPLICATION_ID,
            target = if (BuildConfig.HAS_DISCORD) UpdateTarget.TV else UpdateTarget.TV_LITE,
        )
        castController = TvCastController(
            context = this,
            prefs = prefs,
            appVersion = BuildConfig.VERSION_NAME,
            onApiConfigChanged = { api.clearCache() },
        )
        val telemetry = Telemetry(
            context = this,
            http = httpClient,
            platform = if (BuildConfig.HAS_DISCORD) "android-tv" else "android-tv-lite",
            version = BuildConfig.VERSION_NAME,
        )
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                private var startedActivities = 0

                override fun onActivityStarted(activity: Activity) {
                    // A locked profile relocks here after five minutes away.
                    if (startedActivities++ == 0) local.onForegrounded()
                    castController.onActivityStarted()
                    if (!BuildConfig.DEBUG) telemetry.pingIfDue()
                }
                override fun onActivityStopped(activity: Activity) {
                    castController.onActivityStopped()
                    // Playback pauses as the player stops, so it never holds the lock open.
                    if (--startedActivities == 0 && !activity.isChangingConfigurations) {
                        local.onBackgrounded(playbackActive = false)
                    }
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
        castController.startIfEnabled()
        // Only a signed-in viewer who opted in is ever visible on Discord.
        val shared = combine(
            castController.playbackStatus,
            local.session,
            local.profiles,
            castController.privatePlayback,
        ) { status, session, profiles, private ->
            val optedIn = profiles.any { it.id == session?.profileId && it.shareActivity }
            if (optedIn && !private) status else CastPlaybackStatus()
        }.stateIn(appScope, SharingStarted.Eagerly, CastPlaybackStatus())
        discord = TvDiscordPresence(this, httpClient, shared).also { it.start() }
    }

    /**
     * Releases decoded poster bitmaps before starting video playback so ExoPlayer buffers
     * and hardware video decoders have maximum headroom on 1–1.5 GB RAM TV sticks.
     */
    fun clearImageMemoryForPlayback() {
        runCatching { imageLoader.memoryCache?.clear() }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            runCatching { imageLoader.memoryCache?.clear() }
        }
    }

    override fun newImageLoader(): ImageLoader {
        val imageDispatcher = Dispatcher().apply {
            maxRequests = if (isLowRamTv) 8 else 14
            maxRequestsPerHost = if (isLowRamTv) 4 else 6
        }
        val imageHttp = OkHttpClient.Builder()
            .dispatcher(imageDispatcher)
            .connectionPool(ConnectionPool(4, 3, TimeUnit.MINUTES))
            .dns(PreferIpv4Dns)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = com.personal.mirror.data.discovery.MovieDiscovery.portraitRequest(chain.request())
                val cfg = prefs.currentApiConfig()
                val req = if (shouldAttachNetMirrorImageReferer(original.url.host, cfg.baseUrl)) {
                    original.newBuilder()
                        .header("Referer", cfg.streamReferer)
                        .build()
                } else {
                    original
                }
                chain.proceed(req)
            }
            .build()

        val memPercent = if (isLowRamTv) 0.08 else 0.12
        val diskBytes = if (isLowRamTv) 24L * 1024L * 1024L else 44L * 1024L * 1024L

        return ImageLoader.Builder(this)
            .okHttpClient(imageHttp)
            .bitmapConfig(Bitmap.Config.RGB_565) // 50% less bitmap RAM vs ARGB_8888
            .allowRgb565(true)
            .allowHardware(true)
            .respectCacheHeaders(false)
            .crossfade(false) // Avoid double-texture GPU compositing during rapid D-pad scrolling
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(memPercent)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("tv_image_cache"))
                    .maxSizeBytes(diskBytes)
                    .build()
            }
            .build()
    }

    companion object {
        lateinit var instance: TvMirrorApp
            private set
    }
}
