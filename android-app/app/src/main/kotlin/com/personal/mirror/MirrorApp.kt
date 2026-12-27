package com.personal.mirror

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.personal.mirror.cast.MobileCastManager
import com.personal.mirror.data.anime.AnimeService
import com.personal.mirror.data.api.NetMirrorClient
import com.personal.mirror.data.download.DownloadManager
import com.personal.mirror.data.download.MobileAppPrefs
import com.personal.mirror.data.download.MobileMirrorDatabase
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.mal.MalImportRuntime
import com.personal.mirror.data.telemetry.Telemetry
import com.personal.mirror.data.update.AppUpdater
import com.personal.mirror.data.update.UpdateTarget
import com.personal.mirror.data.vegaplay.VegaPlayCatalog
import com.personal.mirror.player.PreferIpv4Dns
import com.personal.mirror.player.StreamingConfig
import com.personal.mirror.widget.MirrorWidgetUpdater
import com.personal.mirror.widget.WidgetDataFormatter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

@OptIn(UnstableApi::class)
class MirrorApp : Application(), ImageLoaderFactory {
    lateinit var prefs: MobileAppPrefs
        private set
    lateinit var api: NetMirrorClient
        private set
    lateinit var database: MobileMirrorDatabase
        private set
    lateinit var local: LocalRepository
        private set
    lateinit var downloads: DownloadManager
        private set
    lateinit var updater: AppUpdater
        private set
    lateinit var cast: MobileCastManager
        private set
    lateinit var httpClient: OkHttpClient
        private set
    lateinit var streamHttpClient: OkHttpClient
        private set
    lateinit var bandwidthMeter: DefaultBandwidthMeter
        private set
    val mediaCache: SimpleCache? by lazy {
        runCatching { StreamingConfig.createMediaCache(this) }.getOrNull()
    }
    private val widgetSyncScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** For work that must finish even if the screen that asked for it has gone. */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onCreate() {
        super.onCreate()
        instance = this
        prefs = MobileAppPrefs(this)
        httpClient = NetMirrorClient.defaultHttpClient()
        streamHttpClient = StreamingConfig.createStreamHttpClient()
        bandwidthMeter = StreamingConfig.createBandwidthMeter(this)
        api = NetMirrorClient(
            configProvider = { prefs.currentApiConfig() },
            tokenProvider = { prefs.currentToken() },
            http = httpClient,
            animeService = AnimeService.createDefault(httpClient),
            vegaPlay = VegaPlayCatalog(),
        )
        database = MobileMirrorDatabase(this)
        local = LocalRepository(database)
        downloads = DownloadManager(
            context = this,
            db = database,
            api = api,
            prefs = prefs,
        )
        updater = AppUpdater(
            context = this,
            http = httpClient,
            currentVersion = BuildConfig.VERSION_NAME,
            applicationId = BuildConfig.APPLICATION_ID,
            target = UpdateTarget.MOBILE,
        )
        cast = MobileCastManager(
            context = this,
            baseHttpClient = httpClient,
            prefs = prefs,
            local = local,
        )

        observeWidgetStateChanges()
        observeProfiles()
        relockAfterBackground()
        if (!BuildConfig.DEBUG && BuildConfig.BUILD_TYPE != "performance") startTelemetry()
    }

    private fun observeProfiles() {
        // No debounce: a lock or switch must redact the home screen at once.
        widgetSyncScope.launch {
            combine(local.session, local.profiles) { session, profiles -> session?.profileId to profiles }
                .distinctUntilChanged()
                .drop(1)
                .collect { MirrorWidgetUpdater.requestRefresh(this@MirrorApp) }
        }
        widgetSyncScope.launch {
            combine(local.isReady, local.session, local.profiles) { ready, session, profiles ->
                Triple(ready, session?.profileId, profiles.map { it.id }.toSet())
            }.collect { (ready, viewerId, ids) ->
                if (!ready) return@collect
                viewerId?.let(prefs::claimLegacyProfileData)
                if (ids.isNotEmpty()) MalImportRuntime.pruneDeleted(this@MirrorApp, ids)
            }
        }
    }

    /** Locked profiles lock again after five minutes with no visible activity (PiP stays visible). */
    private fun relockAfterBackground() {
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                private var started = 0
                private var changingConfiguration = false
                override fun onActivityStarted(activity: Activity) {
                    if (started++ == 0 && !changingConfiguration) local.onForegrounded()
                    changingConfiguration = false
                }
                override fun onActivityStopped(activity: Activity) {
                    changingConfiguration = activity.isChangingConfigurations
                    if (--started == 0 && !changingConfiguration) local.onBackgrounded()
                }
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    private fun startTelemetry() {
        val telemetry = Telemetry(this, httpClient, platform = "android", version = BuildConfig.VERSION_NAME)
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) = telemetry.pingIfDue()
                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivityStopped(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }

    @kotlin.OptIn(FlowPreview::class)
    private fun observeWidgetStateChanges() {
        widgetSyncScope.launch {
            combine(
                local.watchHistory,
                local.bookmarks,
                downloads.downloads,
            ) { history, bookmarks, downloadList ->
                WidgetDataFormatter.snapshotSignature(history, bookmarks, downloadList)
            }
                .distinctUntilChanged()
                .drop(1)
                .debounce(1_500L)
                .collect {
                    MirrorWidgetUpdater.requestRefresh(this@MirrorApp)
                }
        }
    }

    override fun newImageLoader(): ImageLoader {
        val imageHttp = OkHttpClient.Builder()
            .dns(PreferIpv4Dns)
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .addInterceptor { chain ->
                val original = com.personal.mirror.data.discovery.MovieDiscovery.portraitRequest(chain.request())
                val cfg = prefs.currentApiConfig()
                val req = if (shouldAttachNetMirrorReferer(original.url.host, cfg.baseUrl)) {
                    original.newBuilder()
                        .header("Referer", cfg.streamReferer)
                        .build()
                } else {
                    original
                }
                chain.proceed(req)
            }
            .build()

        return ImageLoader.Builder(this)
            .okHttpClient(imageHttp)
            .respectCacheHeaders(false)
            .crossfade(180)
            .memoryCache {
                MemoryCache.Builder(this)
                    .maxSizePercent(0.25)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(160L * 1024L * 1024L)
                    .build()
            }
            .build()
    }

    private fun shouldAttachNetMirrorReferer(imageHost: String?, apiBaseUrl: String): Boolean {
        val host = imageHost?.lowercase()?.trim().orEmpty()
        if (host.isEmpty()) return false
        if (host.contains("imgcdn") || host.contains("netmirror") || host.contains("net52") || host.contains("net22")) {
            return true
        }
        val apiHost = runCatching {
            java.net.URI(apiBaseUrl).host?.lowercase().orEmpty()
        }.getOrDefault("")
        return apiHost.isNotEmpty() && (host == apiHost || host.endsWith(".$apiHost"))
    }

    companion object {
        lateinit var instance: MirrorApp
            private set
    }
}
