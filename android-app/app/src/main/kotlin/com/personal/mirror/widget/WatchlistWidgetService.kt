package com.personal.mirror.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Binder
import android.view.View
import android.widget.RemoteViews
import android.widget.RemoteViewsService
import androidx.core.content.ContextCompat
import com.personal.mirror.MirrorApp
import com.personal.mirror.R
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentHashMap

class WatchlistWidgetService : RemoteViewsService() {
    override fun onGetViewFactory(intent: Intent): RemoteViewsFactory =
        WatchlistRemoteViewsFactory(applicationContext)
}

private class WatchlistRemoteViewsFactory(
    private val context: Context,
) : RemoteViewsService.RemoteViewsFactory {
    @Volatile
    private var rows: List<WatchlistWidgetRow> = emptyList()
    private val thumbCache = ConcurrentHashMap<String, Bitmap>()

    override fun onCreate() = Unit

    override fun onDataSetChanged() {
        val identityToken = Binder.clearCallingIdentity()
        try {
            val app = context.applicationContext as? MirrorApp ?: MirrorApp.instance
            if (runBlocking { WidgetViewer.resolve(app) } == null) {
                rows = emptyList()
                thumbCache.clear()
                return
            }
            val db = app.database
            val history = runCatching { db.getAllWatchHistory() }.getOrDefault(emptyList())
            val bookmarks = runCatching { db.getAllBookmarks() }.getOrDefault(emptyList())
            val downloads = runCatching { db.getAllDownloads() }.getOrDefault(emptyList())
            rows = WidgetDataFormatter.buildWatchlistRows(
                history = history,
                bookmarks = bookmarks,
                downloads = downloads,
                maxItems = MAX_WIDGET_ITEMS,
            )
            // Evict thumbnails for titles or artwork URLs no longer present.
            val activeKeys = rows.mapTo(HashSet()) { thumbCacheKey(it) }
            thumbCache.keys.retainAll(activeKeys)
        } finally {
            Binder.restoreCallingIdentity(identityToken)
        }
    }

    override fun onDestroy() {
        rows = emptyList()
        thumbCache.clear()
    }

    override fun getCount(): Int = rows.size

    override fun getViewAt(position: Int): RemoteViews {
        val row = rows.getOrNull(position)
            ?: return RemoteViews(context.packageName, R.layout.widget_watchlist_item)

        val views = RemoteViews(context.packageName, R.layout.widget_watchlist_item)
        views.setTextViewText(R.id.widget_wl_item_title, row.title)
        views.setImageViewResource(R.id.widget_wl_item_ott_dot, WidgetIntents.ottDotDrawableRes(row.ott))
        views.setTextViewText(R.id.widget_wl_item_subtitle, row.subtitle)

        val subtitleColor = ContextCompat.getColor(
            context,
            if (row.isUpNext) R.color.widget_accent else R.color.widget_text_secondary,
        )
        views.setTextColor(R.id.widget_wl_item_subtitle, subtitleColor)

        if (row.showProgress) {
            views.setViewVisibility(R.id.widget_wl_item_progress, View.VISIBLE)
            views.setProgressBar(R.id.widget_wl_item_progress, 100, row.progressPercent, false)
        } else {
            views.setViewVisibility(R.id.widget_wl_item_progress, View.GONE)
        }

        views.setViewVisibility(
            R.id.widget_wl_item_offline,
            if (row.isOffline) View.VISIBLE else View.GONE,
        )
        views.setImageViewResource(
            R.id.widget_wl_item_action_icon,
            if (row.isContinueWatching) R.drawable.ic_widget_play_amber else R.drawable.ic_widget_chevron,
        )

        val key = thumbCacheKey(row)
        val cached = thumbCache[key]?.takeIf { !it.isRecycled }
        val thumb = cached ?: runBlocking {
            WidgetArtworkLoader.loadRoundedBitmap(
                context = context,
                localPath = row.localArtworkPath,
                remoteUrl = row.artworkUrl,
                targetWidthPx = WidgetArtworkLoader.THUMB_WIDTH_PX,
                targetHeightPx = WidgetArtworkLoader.THUMB_HEIGHT_PX,
                cornerRadiusPx = 14f,
                timeoutMs = 2_500L,
            )
        }?.also { bmp ->
            thumbCache[key] = bmp
        }

        if (thumb != null) {
            views.setImageViewBitmap(R.id.widget_wl_item_thumb, thumb)
        } else {
            views.setImageViewResource(R.id.widget_wl_item_thumb, R.drawable.widget_artwork_placeholder)
        }

        views.setOnClickFillInIntent(R.id.widget_wl_item_root, WidgetIntents.watchlistFillInIntent(row))
        return views
    }

    override fun getLoadingView(): RemoteViews? = null

    override fun getViewTypeCount(): Int = 1

    override fun getItemId(position: Int): Long {
        val row = rows.getOrNull(position) ?: return position.toLong()
        return rowKey(row).hashCode().toLong()
    }

    override fun hasStableIds(): Boolean = true

    private fun rowKey(row: WatchlistWidgetRow): String = "${row.ott.code}:${row.titleId}"

    private fun thumbCacheKey(row: WatchlistWidgetRow): String =
        "${row.ott.code}:${row.titleId}:${row.localArtworkPath}:${row.artworkUrl}"

    companion object {
        private const val MAX_WIDGET_ITEMS = 15
    }
}
