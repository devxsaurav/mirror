package com.personal.mirror.widget

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.personal.mirror.MainActivity
import com.personal.mirror.MirrorApp
import com.personal.mirror.R
import com.personal.mirror.data.api.Ott

internal object WidgetIntents {
    private const val LAUNCH_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP

    private const val IMMUTABLE_FLAGS = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private val MUTABLE_TEMPLATE_FLAGS: Int
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }

    fun openTabPendingIntent(
        context: Context,
        tabKey: String,
        appWidgetId: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = LAUNCH_FLAGS
            data = Uri.parse("mirror-widget://tab/$tabKey/$appWidgetId/$slot")
            putExtra(MainActivity.EXTRA_OPEN_TAB, tabKey)
        }
        return PendingIntent.getActivity(
            context,
            requestCode(base = 10_000, appWidgetId = appWidgetId, slot = slot),
            intent,
            IMMUTABLE_FLAGS,
        )
    }

    fun openDetailPendingIntent(
        context: Context,
        ott: Ott,
        titleId: String,
        appWidgetId: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = LAUNCH_FLAGS
            data = Uri.parse("mirror-widget://detail/${ott.code}/$titleId/$appWidgetId/$slot")
            putExtra(MainActivity.EXTRA_OPEN_DETAIL_OTT, ott.code)
            putExtra(MainActivity.EXTRA_OPEN_DETAIL_TITLE_ID, titleId)
            putViewer()
        }
        return PendingIntent.getActivity(
            context,
            requestCode(base = 20_000, appWidgetId = appWidgetId, slot = slot),
            intent,
            IMMUTABLE_FLAGS,
        )
    }

    fun resumeItemPendingIntent(
        context: Context,
        ott: Ott,
        titleId: String,
        appWidgetId: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = LAUNCH_FLAGS
            data = Uri.parse("mirror-widget://resume/${ott.code}/$titleId/$appWidgetId/$slot")
            putExtra(MainActivity.EXTRA_RESUME_OTT, ott.code)
            putExtra(MainActivity.EXTRA_RESUME_TITLE_ID, titleId)
            putViewer()
        }
        return PendingIntent.getActivity(
            context,
            requestCode(base = 30_000, appWidgetId = appWidgetId, slot = slot),
            intent,
            IMMUTABLE_FLAGS,
        )
    }

    fun resumeLatestPendingIntent(
        context: Context,
        appWidgetId: Int,
        slot: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = LAUNCH_FLAGS
            data = Uri.parse("mirror-widget://resume-latest/$appWidgetId/$slot")
            putExtra(MainActivity.EXTRA_RESUME_LATEST, true)
            putViewer()
        }
        return PendingIntent.getActivity(
            context,
            requestCode(base = 40_000, appWidgetId = appWidgetId, slot = slot),
            intent,
            IMMUTABLE_FLAGS,
        )
    }

    /**
     * PendingIntent template for [android.widget.ListView] rows in [WatchlistWidgetProvider].
     * Android 12+ requires [PendingIntent.FLAG_MUTABLE] on templates so per-row fill-in extras
     * from [android.widget.RemoteViews.setOnClickFillInIntent] are preserved; the template uses
     * an explicit component (`MainActivity::class.java`) for API 34+ security compliance.
     */
    fun watchlistTemplatePendingIntent(
        context: Context,
        appWidgetId: Int,
    ): PendingIntent {
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = LAUNCH_FLAGS
            data = Uri.parse("mirror-widget://watchlist-template/$appWidgetId")
        }
        return PendingIntent.getActivity(
            context,
            requestCode(base = 50_000, appWidgetId = appWidgetId, slot = 0),
            intent,
            MUTABLE_TEMPLATE_FLAGS,
        )
    }

    private fun Intent.putViewer() {
        WidgetViewer.current(MirrorApp.instance)?.let { putExtra(MainActivity.EXTRA_PROFILE_ID, it.id) }
    }

    fun watchlistFillInIntent(row: WatchlistWidgetRow): Intent = Intent().apply {
        putViewer()
        if (row.isContinueWatching) {
            putExtra(MainActivity.EXTRA_RESUME_OTT, row.ott.code)
            putExtra(MainActivity.EXTRA_RESUME_TITLE_ID, row.titleId)
        } else {
            putExtra(MainActivity.EXTRA_OPEN_DETAIL_OTT, row.ott.code)
            putExtra(MainActivity.EXTRA_OPEN_DETAIL_TITLE_ID, row.titleId)
        }
    }

    fun refreshWatchlistPendingIntent(
        context: Context,
        appWidgetId: Int,
    ): PendingIntent {
        val intent = Intent(context, WatchlistWidgetProvider::class.java).apply {
            action = WatchlistWidgetProvider.ACTION_REFRESH
            data = Uri.parse("mirror-widget://watchlist-refresh/$appWidgetId")
            putExtra(android.appwidget.AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode(base = 60_000, appWidgetId = appWidgetId, slot = 0),
            intent,
            IMMUTABLE_FLAGS,
        )
    }

    fun ottDotDrawableRes(ott: Ott): Int = when (ott) {
        Ott.NF -> R.drawable.widget_ott_dot_nf
        Ott.PV -> R.drawable.widget_ott_dot_pv
        Ott.HS -> R.drawable.widget_ott_dot_hs
        Ott.ANIME -> R.drawable.widget_ott_dot_anime
        Ott.VEGA -> R.drawable.widget_ott_dot_vega
    }

    private fun requestCode(base: Int, appWidgetId: Int, slot: Int): Int =
        base + ((appWidgetId and 0x0FFF) * 16) + (slot and 0x0F)
}
