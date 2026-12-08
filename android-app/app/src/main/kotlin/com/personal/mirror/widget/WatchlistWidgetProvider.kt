package com.personal.mirror.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class WatchlistWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
    ) {
        if (appWidgetIds.isEmpty()) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val idsCopy = appWidgetIds.copyOf()
        workerScope.launch {
            try {
                MirrorWidgetUpdater.updateWatchlistWidgets(
                    context = appContext,
                    appWidgetManager = appWidgetManager,
                    appWidgetIds = idsCopy,
                    notifyCollection = true,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "Watchlist widget update failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action != ACTION_REFRESH) return
        val pendingResult = goAsync()
        val appContext = context.applicationContext
        val targetId = intent.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        workerScope.launch {
            try {
                val manager = AppWidgetManager.getInstance(appContext)
                val ids = if (targetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
                    intArrayOf(targetId)
                } else {
                    manager.getAppWidgetIds(ComponentName(appContext, WatchlistWidgetProvider::class.java))
                }
                if (ids.isNotEmpty()) {
                    MirrorWidgetUpdater.updateWatchlistWidgets(
                        context = appContext,
                        appWidgetManager = manager,
                        appWidgetIds = ids,
                        notifyCollection = true,
                    )
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Watchlist widget refresh failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_REFRESH = "com.personal.mirror.widget.ACTION_REFRESH_WATCHLIST"
        private const val TAG = "WatchlistWidget"
        private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
