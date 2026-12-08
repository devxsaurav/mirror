package com.personal.mirror.widget

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ContinueWatchingWidgetProvider : AppWidgetProvider() {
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
                MirrorWidgetUpdater.updateContinueWatchingWidgets(appContext, appWidgetManager, idsCopy)
            } catch (t: Throwable) {
                Log.w(TAG, "ContinueWatching widget update failed", t)
            } finally {
                pendingResult.finish()
            }
        }
    }

    companion object {
        private const val TAG = "ContinueWatchingWidget"
        private val workerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
