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

    private val _communityPromptVisible = MutableStateFlow(loadCommunityPromptVisible())
    val communityPromptVisible: StateFlow<Boolean> = _communityPromptVisible.asStateFlow()

    fun currentDownloadPrefs(): DownloadPrefs = _downloadPrefs.value

    fun completedPlaybackCount(): Int = prefs.getInt(KEY_COMPLETED_PLAYBACK_COUNT, 0).coerceAtLeast(0)

    fun isCommunityPromptDismissed(): Boolean = prefs.getBoolean(KEY_COMMUNITY_PROMPT_DISMISSED, false)

    fun recordCompletedPlayback(): Int {
        val next = completedPlaybackCount() + 1
        prefs.edit().putInt(KEY_COMPLETED_PLAYBACK_COUNT, next).apply()
        _communityPromptVisible.value = shouldShowCommunityHomeCard(next, isCommunityPromptDismissed())
        return next
    }

    fun dismissCommunityHomeCard() {
        prefs.edit().putBoolean(KEY_COMMUNITY_PROMPT_DISMISSED, true).apply()
        _communityPromptVisible.value = false
    }

    private fun loadCommunityPromptVisible(): Boolean =
        shouldShowCommunityHomeCard(completedPlaybackCount(), isCommunityPromptDismissed())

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
            p.copy(maxConcurrentDownloads = p.maxConcurrentDownloads.coerceIn(1, DownloadPrefs.MAX_CONCURRENT))
        }
        prefs.edit()
            .putBoolean(KEY_DL_WIFI_ONLY, next.wifiOnly)
            .putInt(KEY_DL_QUALITY, next.defaultQualityHeight)
            .putInt(KEY_DL_CONCURRENCY, next.maxConcurrentDownloads)
            .putBoolean(KEY_DL_EXPORT_GALLERY, next.exportToGallery)
            .putBoolean(KEY_DL_AUTO_DELETE, next.autoDeleteWatched)
            .putBoolean(KEY_DL_PREFERRED_AUDIO_ONLY, next.preferredAudioOnly)
            .apply()
        _downloadPrefs.value = next
    }

    private fun loadDownloadPrefs(): DownloadPrefs = DownloadPrefs(
        wifiOnly = prefs.getBoolean(KEY_DL_WIFI_ONLY, false),
        defaultQualityHeight = prefs.getInt(KEY_DL_QUALITY, 720),
        maxConcurrentDownloads = prefs.getInt(KEY_DL_CONCURRENCY, DownloadPrefs.DEFAULT_CONCURRENT)
            .coerceIn(1, DownloadPrefs.MAX_CONCURRENT),
        exportToGallery = prefs.getBoolean(KEY_DL_EXPORT_GALLERY, true),
        autoDeleteWatched = prefs.getBoolean(KEY_DL_AUTO_DELETE, false),
        preferredAudioOnly = prefs.getBoolean(KEY_DL_PREFERRED_AUDIO_ONLY, false),
    )

    /** A show's remembered download languages, or null when it has no choice yet. Empty means all. */
    fun showAudioLangs(showKey: String): List<String>? =
        prefs.getString(KEY_DL_SHOW_LANGS_PREFIX + showKey, null)?.split(',')?.filter(String::isNotBlank)

    fun rememberShowAudioLangs(showKey: String, langs: List<String>) {
        prefs.edit().putString(KEY_DL_SHOW_LANGS_PREFIX + showKey, langs.joinToString(",")).apply()
    }

    companion object {
        const val COMMUNITY_PROMPT_MIN_PLAYBACKS = 3
        private const val KEY_DL_WIFI_ONLY = "pref_dl_wifi_only"
        private const val KEY_DL_QUALITY = "pref_dl_quality"
        private const val KEY_DL_CONCURRENCY = "pref_dl_concurrency"
        private const val KEY_DL_EXPORT_GALLERY = "pref_dl_export_gallery"
        private const val KEY_DL_AUTO_DELETE = "pref_dl_auto_delete"
        private const val KEY_DL_PREFERRED_AUDIO_ONLY = "pref_dl_preferred_audio_only"
        private const val KEY_DL_SHOW_LANGS_PREFIX = "pref_dl_show_langs_"
        private const val KEY_DISCORD_INVITE_SEEN_VERSION = "pref_discord_invite_seen_version"
        private const val KEY_COMPLETED_PLAYBACK_COUNT = "pref_completed_playback_count"
        private const val KEY_COMMUNITY_PROMPT_DISMISSED = "pref_community_prompt_dismissed"

        fun shouldShowCommunityHomeCard(completedCount: Int, dismissed: Boolean): Boolean =
            completedCount >= COMMUNITY_PROMPT_MIN_PLAYBACKS && !dismissed
    }
}
