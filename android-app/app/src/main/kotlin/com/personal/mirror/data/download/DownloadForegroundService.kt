package com.personal.mirror.data.download

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.personal.mirror.MainActivity
import com.personal.mirror.MirrorApp
import com.personal.mirror.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Data-sync foreground service that keeps active parallel downloads alive in the background,
 * surfaces live progress + speed + Pause All / Cancel controls in the shade, and handles
 * Android 15+ (API 35+) 6-hour dataSync timeout gracefully.
 */
class DownloadForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var notificationManager: NotificationManager

    override fun onCreate() {
        super.onCreate()
        notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        ensureChannels(this)
        observeDownloads()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_PAUSE_ALL -> {
                MirrorApp.instance.downloads.pauseAll()
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_CANCEL_ALL -> {
                MirrorApp.instance.downloads.cancelAllActive()
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }
        }

        val initial = buildProgressNotification(
            MirrorApp.instance.downloads.downloads.value,
            MirrorApp.instance.downloads.liveMetrics.value,
        )
        startForegroundCompat(initial)
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15+ enforces a 6-hour limit on dataSync foreground services.
        // Pause gracefully instead of crashing with RemoteServiceException.
        MirrorApp.instance.downloads.pauseAll(reason = "Paused after background time limit · Tap to resume")
        stopForegroundSafely()
        stopSelf(startId)
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun observeDownloads() {
        val manager = MirrorApp.instance.downloads
        serviceScope.launch {
            combine(manager.downloads, manager.liveMetrics) { list, metrics -> list to metrics }
                .collect { (list, metrics) ->
                    val active = list.filter { it.status.isActive }
                    if (active.isEmpty()) {
                        stopForegroundSafely()
                        stopSelf()
                    } else {
                        val notif = buildProgressNotification(list, metrics)
                        notificationManager.notify(NOTIF_ID_PROGRESS, notif)
                    }
                }
        }
    }

    private fun startForegroundCompat(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIF_ID_PROGRESS,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC,
            )
        } else {
            startForeground(NOTIF_ID_PROGRESS, notification)
        }
    }

    private fun stopForegroundSafely() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun buildProgressNotification(
        entries: List<DownloadEntry>,
        metrics: Map<String, LiveDownloadMetrics>,
    ): Notification {
        val active = entries.filter { it.status.isActive }
        val queuedCount = entries.count { it.status == DownloadStatus.QUEUED }
        val primary = active.firstOrNull()

        val title = when {
            primary == null -> "Preparing downloads…"
            active.size == 1 -> {
                val ep = primary.displayEpisodeTag
                if (ep.isNotEmpty()) "${primary.title} · $ep" else primary.title
            }
            else -> "Downloading ${active.size} items"
        }

        val totalSpeed = active.sumOf { metrics[it.key]?.bytesPerSecond ?: 0L }
        val avgProgress = if (active.isEmpty()) 0 else {
            val sum = active.sumOf { e ->
                val m = metrics[e.key]
                val frac = if (e.status == DownloadStatus.MUXING && m != null && m.muxProgressPercent > 0) {
                    0.95f + (m.muxProgressPercent / 100f) * 0.05f
                } else {
                    e.progressFraction
                }
                (frac * 100f).toInt()
            }
            (sum / active.size).coerceIn(0, 100)
        }

        val statusText = buildString {
            when {
                primary?.status == DownloadStatus.MUXING -> append("Finishing download…")
                primary?.status == DownloadStatus.RESOLVING -> append("Resolving stream…")
                else -> append("$avgProgress%")
            }
            if (totalSpeed > 0L) {
                append(" · ${DownloadFormatters.formatSpeed(totalSpeed)}")
            }
            if (queuedCount > 0) {
                append(" · $queuedCount queued")
            }
        }

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(EXTRA_OPEN_DOWNLOADS, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val pauseIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, DownloadForegroundService::class.java).setAction(ACTION_PAUSE_ALL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val indeterminate = primary == null || primary.status == DownloadStatus.RESOLVING ||
            (primary.status == DownloadStatus.DOWNLOADING && primary.totalSegments == 0)

        return NotificationCompat.Builder(this, CHANNEL_PROGRESS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(statusText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setProgress(100, avgProgress, indeterminate)
            .setContentIntent(openAppIntent)
            .addAction(0, "Pause All", pauseIntent)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        const val EXTRA_OPEN_DOWNLOADS = "extra_open_downloads"
        private const val ACTION_PAUSE_ALL = "com.personal.mirror.action.PAUSE_ALL_DOWNLOADS"
        private const val ACTION_CANCEL_ALL = "com.personal.mirror.action.CANCEL_ALL_DOWNLOADS"
        private const val CHANNEL_PROGRESS = "mirror_downloads_progress"
        private const val CHANNEL_COMPLETE = "mirror_downloads_complete"
        private const val NOTIF_ID_PROGRESS = 4101

        fun ensureChannels(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL_PROGRESS) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_PROGRESS,
                        "Active Downloads",
                        NotificationManager.IMPORTANCE_LOW,
                    ).apply {
                        description = "Progress notifications for offline video downloads"
                        setShowBadge(false)
                    },
                )
            }
            if (nm.getNotificationChannel(CHANNEL_COMPLETE) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_COMPLETE,
                        "Completed Downloads",
                        NotificationManager.IMPORTANCE_DEFAULT,
                    ).apply {
                        description = "Alerts when videos finish downloading"
                    },
                )
            }
        }

        fun start(context: Context) {
            ensureChannels(context)
            val intent = Intent(context, DownloadForegroundService::class.java)
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun notifyCompleted(context: Context, entry: DownloadEntry) {
            ensureChannels(context)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val openAppIntent = PendingIntent.getActivity(
                context,
                entry.key.hashCode(),
                Intent(context, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    putExtra(EXTRA_OPEN_DOWNLOADS, true)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val ep = entry.displayEpisodeTag
            val title = if (ep.isNotEmpty()) "${entry.title} · $ep" else entry.title
            val detail = buildString {
                append("Downloaded · ${entry.qualityLabel}")
                if (entry.downloadedBytes > 0L) {
                    append(" · ${DownloadFormatters.formatBytes(entry.downloadedBytes)}")
                }
                if (entry.isMp4) {
                    append(" · Saved to Movies/Mirror")
                }
            }
            val notif = NotificationCompat.Builder(context, CHANNEL_COMPLETE)
                .setSmallIcon(R.mipmap.ic_launcher)
                .setContentTitle(title)
                .setContentText(detail)
                .setAutoCancel(true)
                .setContentIntent(openAppIntent)
                .build()
            runCatching { nm.notify(4200 + (entry.key.hashCode() and 0x7FFF), notif) }
        }
    }
}
