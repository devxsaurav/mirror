package com.personal.mirror.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.content.ContextCompat
import com.personal.mirror.MirrorApp
import com.personal.mirror.R
import com.personal.mirror.data.download.DownloadEntry
import com.personal.mirror.data.local.BookmarkEntry
import com.personal.mirror.data.local.WatchHistoryEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates updates for all Mirror home screen widgets.
 * Performs zero work when no widgets are placed on the home screen.
 */
object MirrorWidgetUpdater {
    private const val TAG = "MirrorWidgetUpdater"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    internal data class WidgetSnapshot(
        val history: List<WatchHistoryEntry>,
        val bookmarks: List<BookmarkEntry>,
        val downloads: List<DownloadEntry>,
        /** Nobody may be shown: the widgets only offer to open Mirror. */
        val redacted: Boolean = false,
    )

    fun hasAnyWidgets(context: Context): Boolean {
        val manager = AppWidgetManager.getInstance(context)
        return getIds(context, manager, ContinueWatchingWidgetProvider::class.java).isNotEmpty() ||
            getIds(context, manager, QuickBarWidgetProvider::class.java).isNotEmpty() ||
            getIds(context, manager, WatchlistWidgetProvider::class.java).isNotEmpty()
    }

    fun requestRefresh(context: Context) {
        val appContext = context.applicationContext
        val manager = AppWidgetManager.getInstance(appContext)
        val cwIds = getIds(appContext, manager, ContinueWatchingWidgetProvider::class.java)
        val qbIds = getIds(appContext, manager, QuickBarWidgetProvider::class.java)
        val wlIds = getIds(appContext, manager, WatchlistWidgetProvider::class.java)
        if (cwIds.isEmpty() && qbIds.isEmpty() && wlIds.isEmpty()) return

        scope.launch {
            runCatching {
                val snapshot = readSnapshot(appContext)
                if (cwIds.isNotEmpty()) {
                    updateContinueWatchingWidgets(appContext, manager, cwIds, snapshot)
                }
                if (qbIds.isNotEmpty()) {
                    updateQuickBarWidgets(appContext, manager, qbIds, snapshot)
                }
                if (wlIds.isNotEmpty()) {
                    updateWatchlistWidgets(appContext, manager, wlIds, notifyCollection = true, redacted = snapshot.redacted)
                }
            }.onFailure { err ->
                Log.w(TAG, "Widget refresh failed", err)
            }
        }
    }

    internal suspend fun readSnapshot(context: Context): WidgetSnapshot = withContext(Dispatchers.IO) {
        val app = context.applicationContext as? MirrorApp ?: MirrorApp.instance
        if (WidgetViewer.resolve(app) == null) {
            return@withContext WidgetSnapshot(emptyList(), emptyList(), emptyList(), redacted = true)
        }
        val db = app.database
        WidgetSnapshot(
            history = runCatching { db.getAllWatchHistory() }.getOrDefault(emptyList()),
            bookmarks = runCatching { db.getAllBookmarks() }.getOrDefault(emptyList()),
            downloads = runCatching { db.getAllDownloads() }.getOrDefault(emptyList()),
        )
    }

    internal suspend fun updateContinueWatchingWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        preloaded: WidgetSnapshot? = null,
    ) {
        if (appWidgetIds.isEmpty()) return
        val snapshot = preloaded ?: readSnapshot(context)
        val model = WidgetDataFormatter.formatContinueWatching(snapshot.history, snapshot.downloads)
        val artworkBitmap = if (model != null) {
            WidgetArtworkLoader.loadRoundedBitmap(
                context = context,
                localPath = model.localArtworkPath,
                remoteUrl = model.artworkUrl,
                targetWidthPx = WidgetArtworkLoader.BACKDROP_WIDTH_PX,
                targetHeightPx = WidgetArtworkLoader.BACKDROP_HEIGHT_PX,
                cornerRadiusPx = 28f,
            )
        } else {
            null
        }

        val secondaryColor = ContextCompat.getColor(context, R.color.widget_text_secondary)
        val accentColor = ContextCompat.getColor(context, R.color.widget_accent)

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_continue_watching)
            views.setTextViewText(
                R.id.widget_cw_empty_title,
                context.getString(if (snapshot.redacted) R.string.widget_open_mirror else R.string.widget_cw_empty_title),
            )
            views.setViewVisibility(R.id.widget_cw_empty_subtitle, if (snapshot.redacted) View.GONE else View.VISIBLE)
            if (model == null) {
                views.setViewVisibility(R.id.widget_cw_content, View.GONE)
                views.setViewVisibility(R.id.widget_cw_empty, View.VISIBLE)
                views.setOnClickPendingIntent(
                    R.id.widget_cw_empty,
                    WidgetIntents.openTabPendingIntent(
                        context = context,
                        tabKey = WidgetDataFormatter.TAB_HOME,
                        appWidgetId = appWidgetId,
                        slot = 0,
                    ),
                )
            } else {
                views.setViewVisibility(R.id.widget_cw_content, View.VISIBLE)
                views.setViewVisibility(R.id.widget_cw_empty, View.GONE)

                if (artworkBitmap != null) {
                    views.setImageViewBitmap(R.id.widget_cw_artwork, artworkBitmap)
                } else {
                    views.setImageViewResource(R.id.widget_cw_artwork, R.drawable.widget_artwork_placeholder)
                }

                views.setImageViewResource(R.id.widget_cw_ott_dot, WidgetIntents.ottDotDrawableRes(model.ott))
                views.setTextViewText(R.id.widget_cw_ott_name, model.ott.displayName)
                views.setViewVisibility(
                    R.id.widget_cw_offline_badge,
                    if (model.isOffline) View.VISIBLE else View.GONE,
                )

                if (model.metaLabel.isNotBlank()) {
                    views.setViewVisibility(R.id.widget_cw_meta, View.VISIBLE)
                    views.setTextViewText(R.id.widget_cw_meta, model.metaLabel)
                } else {
                    views.setViewVisibility(R.id.widget_cw_meta, View.GONE)
                }

                views.setTextViewText(R.id.widget_cw_title, model.title)
                views.setTextViewText(R.id.widget_cw_subtitle, model.subtitle)
                views.setTextColor(
                    R.id.widget_cw_subtitle,
                    if (model.isUpNext) accentColor else secondaryColor,
                )
                views.setTextViewText(R.id.widget_cw_play_label, model.ctaLabel)

                if (model.showProgress) {
                    views.setViewVisibility(R.id.widget_cw_progress, View.VISIBLE)
                    views.setProgressBar(R.id.widget_cw_progress, 100, model.progressPercent, false)
                } else {
                    views.setViewVisibility(R.id.widget_cw_progress, View.GONE)
                }

                // Tapping the card opens DetailScreen; tapping Resume/Play Next launches playback directly.
                views.setOnClickPendingIntent(
                    R.id.widget_cw_card_tap,
                    WidgetIntents.openDetailPendingIntent(
                        context = context,
                        ott = model.ott,
                        titleId = model.titleId,
                        appWidgetId = appWidgetId,
                        slot = 1,
                    ),
                )
                views.setOnClickPendingIntent(
                    R.id.widget_cw_play_btn,
                    WidgetIntents.resumeItemPendingIntent(
                        context = context,
                        ott = model.ott,
                        titleId = model.titleId,
                        appWidgetId = appWidgetId,
                        slot = 2,
                    ),
                )
            }
            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    internal suspend fun updateQuickBarWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        preloaded: WidgetSnapshot? = null,
    ) {
        if (appWidgetIds.isEmpty()) return
        val snapshot = preloaded ?: readSnapshot(context)
        val model = WidgetDataFormatter.formatQuickBar(snapshot.history, snapshot.downloads)

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_quick_bar)

            views.setOnClickPendingIntent(
                R.id.widget_qb_search,
                WidgetIntents.openTabPendingIntent(
                    context = context,
                    tabKey = WidgetDataFormatter.TAB_SEARCH,
                    appWidgetId = appWidgetId,
                    slot = 0,
                ),
            )

            if (model.hasContinueWatching) {
                views.setImageViewResource(R.id.widget_qb_resume_icon, R.drawable.ic_widget_play_amber)
                views.setContentDescription(
                    R.id.widget_qb_resume,
                    context.getString(R.string.widget_qb_cd_resume),
                )
                views.setOnClickPendingIntent(
                    R.id.widget_qb_resume,
                    WidgetIntents.resumeLatestPendingIntent(
                        context = context,
                        appWidgetId = appWidgetId,
                        slot = 1,
                    ),
                )
            } else {
                views.setImageViewResource(R.id.widget_qb_resume_icon, R.drawable.ic_widget_play_muted)
                views.setContentDescription(
                    R.id.widget_qb_resume,
                    context.getString(R.string.widget_qb_cd_home),
                )
                views.setOnClickPendingIntent(
                    R.id.widget_qb_resume,
                    WidgetIntents.openTabPendingIntent(
                        context = context,
                        tabKey = WidgetDataFormatter.TAB_HOME,
                        appWidgetId = appWidgetId,
                        slot = 1,
                    ),
                )
            }

            if (model.completedDownloadCount > 0) {
                views.setViewVisibility(R.id.widget_qb_downloads_badge, View.VISIBLE)
                views.setTextViewText(R.id.widget_qb_downloads_badge, model.downloadBadgeLabel)
            } else {
                views.setViewVisibility(R.id.widget_qb_downloads_badge, View.GONE)
            }
            views.setOnClickPendingIntent(
                R.id.widget_qb_downloads,
                WidgetIntents.openTabPendingIntent(
                    context = context,
                    tabKey = WidgetDataFormatter.TAB_DOWNLOADS,
                    appWidgetId = appWidgetId,
                    slot = 2,
                ),
            )

            views.setOnClickPendingIntent(
                R.id.widget_qb_library,
                WidgetIntents.openTabPendingIntent(
                    context = context,
                    tabKey = WidgetDataFormatter.TAB_LIBRARY,
                    appWidgetId = appWidgetId,
                    slot = 3,
                ),
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }
    }

    internal fun updateWatchlistWidgets(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray,
        notifyCollection: Boolean = true,
        redacted: Boolean = false,
    ) {
        if (appWidgetIds.isEmpty()) return

        for (appWidgetId in appWidgetIds) {
            val views = RemoteViews(context.packageName, R.layout.widget_watchlist)
            views.setTextViewText(
                R.id.widget_wl_empty_title,
                context.getString(if (redacted) R.string.widget_open_mirror else R.string.widget_wl_empty_title),
            )
            views.setViewVisibility(R.id.widget_wl_empty_subtitle, if (redacted) View.GONE else View.VISIBLE)

            val serviceIntent = Intent(context, WatchlistWidgetService::class.java).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, appWidgetId)
                // Unique URI per widget instance so Android binds an independent RemoteViewsFactory.
                data = Uri.parse(toUri(Intent.URI_INTENT_SCHEME))
            }
            @Suppress("DEPRECATION")
            views.setRemoteAdapter(R.id.widget_wl_list, serviceIntent)
            views.setEmptyView(R.id.widget_wl_list, R.id.widget_wl_empty)

            views.setPendingIntentTemplate(
                R.id.widget_wl_list,
                WidgetIntents.watchlistTemplatePendingIntent(context, appWidgetId),
            )
            views.setOnClickPendingIntent(
                R.id.widget_wl_header,
                WidgetIntents.openTabPendingIntent(
                    context = context,
                    tabKey = WidgetDataFormatter.TAB_HOME,
                    appWidgetId = appWidgetId,
                    slot = 0,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_wl_empty,
                WidgetIntents.openTabPendingIntent(
                    context = context,
                    tabKey = WidgetDataFormatter.TAB_HOME,
                    appWidgetId = appWidgetId,
                    slot = 1,
                ),
            )
            views.setOnClickPendingIntent(
                R.id.widget_wl_refresh,
                WidgetIntents.refreshWatchlistPendingIntent(context, appWidgetId),
            )

            appWidgetManager.updateAppWidget(appWidgetId, views)
        }

        if (notifyCollection) {
            @Suppress("DEPRECATION")
            appWidgetManager.notifyAppWidgetViewDataChanged(appWidgetIds, R.id.widget_wl_list)
        }
    }

    private fun getIds(
        context: Context,
        manager: AppWidgetManager,
        providerClass: Class<*>,
    ): IntArray = runCatching {
        manager.getAppWidgetIds(ComponentName(context, providerClass))
    }.getOrDefault(IntArray(0))
}
