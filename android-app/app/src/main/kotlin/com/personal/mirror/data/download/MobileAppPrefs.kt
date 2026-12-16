package com.personal.mirror.data.download

import android.content.Context
import com.personal.mirror.data.local.AppPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Mobile-only extension of [AppPrefs] that manages offline download settings inside
 * the existing `mirror_prefs` SharedPreferences file so existing installs keep their settings.
 */
class MobileAppPrefs(context: Context) : AppPrefs(context) {
    private val _downloadPrefs = MutableStateFlow(loadDownloadPrefs())
    val downloadPrefs: StateFlow<DownloadPrefs> = _downloadPrefs.asStateFlow()

    fun currentDownloadPrefs(): DownloadPrefs = _downloadPrefs.value

    fun shouldShowDiscordInvite(versionKey: String): Boolean {
        val clean = versionKey.trim()
        if (clean.isEmpty()) return false
        return prefs.getString(KEY_DISCORD_INVITE_SEEN_VERSION, "").orEmpty() != clean
    }

    fun markDiscordInviteSeen(versionKey: String) {
        val clean = versionKey.trim()
        if (clean.isEmpty()) return
        prefs.edit().putString(KEY_DISCORD_INVITE_SEEN_VERSION, clean).apply()
    }

    fun updateDownloadPrefs(update: (DownloadPrefs) -> DownloadPrefs) {
        val next = update(_downloadPrefs.value).let { p ->
            p.copy(maxConcurrentDownloads = p.maxConcurrentDownloads.coerceIn(1, 3))
        }
        prefs.edit()
            .putBoolean(KEY_DL_WIFI_ONLY, next.wifiOnly)
            .putInt(KEY_DL_QUALITY, next.defaultQualityHeight)
            .putInt(KEY_DL_CONCURRENCY, next.maxConcurrentDownloads)
            .putBoolean(KEY_DL_EXPORT_GALLERY, next.exportToGallery)
            .putBoolean(KEY_DL_AUTO_DELETE, next.autoDeleteWatched)
            .apply()
        _downloadPrefs.value = next
    }

    private fun loadDownloadPrefs(): DownloadPrefs = DownloadPrefs(
        wifiOnly = prefs.getBoolean(KEY_DL_WIFI_ONLY, false),
        defaultQualityHeight = prefs.getInt(KEY_DL_QUALITY, 720),
        maxConcurrentDownloads = prefs.getInt(KEY_DL_CONCURRENCY, 2).coerceIn(1, 3),
        exportToGallery = prefs.getBoolean(KEY_DL_EXPORT_GALLERY, true),
        autoDeleteWatched = prefs.getBoolean(KEY_DL_AUTO_DELETE, false),
    )

    companion object {
        private const val KEY_DL_WIFI_ONLY = "pref_dl_wifi_only"
        private const val KEY_DL_QUALITY = "pref_dl_quality"
        private const val KEY_DL_CONCURRENCY = "pref_dl_concurrency"
        private const val KEY_DL_EXPORT_GALLERY = "pref_dl_export_gallery"
        private const val KEY_DL_AUTO_DELETE = "pref_dl_auto_delete"
        private const val KEY_DISCORD_INVITE_SEEN_VERSION = "pref_discord_invite_seen_version"
    }
}
