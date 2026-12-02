package com.personal.mirror.data.local

import android.content.Context
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.TrackPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("mirror_prefs", Context.MODE_PRIVATE)

    private val _apiConfig = MutableStateFlow(loadApiConfig())
    val apiConfig: StateFlow<ApiConfig> = _apiConfig.asStateFlow()

    private val _trackPrefs = MutableStateFlow(loadTrackPrefs())
    val trackPrefs: StateFlow<TrackPrefs> = _trackPrefs.asStateFlow()

    private val _userToken = MutableStateFlow(prefs.getString(KEY_TOKEN, "").orEmpty())
    val userToken: StateFlow<String> = _userToken.asStateFlow()

    private val _downloadPrefs = MutableStateFlow(loadDownloadPrefs())
    val downloadPrefs: StateFlow<DownloadPrefs> = _downloadPrefs.asStateFlow()

    private val _autoUpdate = MutableStateFlow(prefs.getBoolean(KEY_AUTO_UPDATE, true))
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    fun currentApiConfig(): ApiConfig = _apiConfig.value
    fun currentToken(): String = _userToken.value
    fun currentTrackPrefs(): TrackPrefs = _trackPrefs.value
    fun currentDownloadPrefs(): DownloadPrefs = _downloadPrefs.value
    fun currentAutoUpdate(): Boolean = _autoUpdate.value

    fun setAutoUpdate(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
        _autoUpdate.value = enabled
    }

    fun saveToken(token: String) {
        val clean = token.trim()
        prefs.edit().putString(KEY_TOKEN, clean).apply()
        _userToken.value = clean
    }

    fun clearToken() = saveToken("")

    fun updateApiConfig(config: ApiConfig) {
        val normalized = config.copy(
            baseUrl = config.baseUrl.trim().ifEmpty { ApiConfig.DEFAULT_BASE_URL },
            requestedWith = config.requestedWith.trim().ifEmpty { ApiConfig.DEFAULT_REQUESTED_WITH },
            userAgent = config.userAgent.trim().ifEmpty { ApiConfig.DEFAULT_USER_AGENT },
            streamReferer = config.streamReferer.trim().ifEmpty { ApiConfig.DEFAULT_STREAM_REFERER },
        )
        prefs.edit()
            .putString(KEY_BASE_URL, normalized.baseUrl)
            .putString(KEY_REQUESTED_WITH, normalized.requestedWith)
            .putString(KEY_USER_AGENT, normalized.userAgent)
            .putString(KEY_REFERER, normalized.streamReferer)
            .apply()
        _apiConfig.value = normalized
    }

    fun resetApiConfig() = updateApiConfig(ApiConfig())

    fun updateTrackPrefs(update: (TrackPrefs) -> TrackPrefs) {
        val next = update(_trackPrefs.value)
        prefs.edit()
            .putString(KEY_AUDIO_LANG, next.audioLang)
            .putString(KEY_SUB_LANG, next.subtitleLang)
            .putInt(KEY_MAX_HEIGHT, next.maxHeight)
            .putFloat(KEY_SPEED, next.playbackSpeed)
            .putBoolean(KEY_AUTO_NEXT, next.autoNext)
            .putString(KEY_SUB_SIZE, next.subtitleSize.code)
            .putString(KEY_SUB_STYLE, next.subtitleStyle.code)
            .apply()
        _trackPrefs.value = next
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

    private fun loadApiConfig(): ApiConfig = ApiConfig(
        baseUrl = prefs.getString(KEY_BASE_URL, ApiConfig.DEFAULT_BASE_URL)
            ?.ifBlank { ApiConfig.DEFAULT_BASE_URL } ?: ApiConfig.DEFAULT_BASE_URL,
        requestedWith = prefs.getString(KEY_REQUESTED_WITH, ApiConfig.DEFAULT_REQUESTED_WITH)
            ?.ifBlank { ApiConfig.DEFAULT_REQUESTED_WITH } ?: ApiConfig.DEFAULT_REQUESTED_WITH,
        userAgent = prefs.getString(KEY_USER_AGENT, ApiConfig.DEFAULT_USER_AGENT)
            ?.ifBlank { ApiConfig.DEFAULT_USER_AGENT } ?: ApiConfig.DEFAULT_USER_AGENT,
        streamReferer = prefs.getString(KEY_REFERER, ApiConfig.DEFAULT_STREAM_REFERER)
            ?.ifBlank { ApiConfig.DEFAULT_STREAM_REFERER } ?: ApiConfig.DEFAULT_STREAM_REFERER,
    )

    private fun loadTrackPrefs(): TrackPrefs = TrackPrefs(
        audioLang = prefs.getString(KEY_AUDIO_LANG, "").orEmpty(),
        subtitleLang = prefs.getString(KEY_SUB_LANG, "en").orEmpty().ifBlank { "en" },
        maxHeight = prefs.getInt(KEY_MAX_HEIGHT, 0),
        playbackSpeed = prefs.getFloat(KEY_SPEED, 1.0f),
        autoNext = prefs.getBoolean(KEY_AUTO_NEXT, true),
        subtitleSize = SubtitleSize.fromCode(prefs.getString(KEY_SUB_SIZE, null)),
        subtitleStyle = SubtitleStyle.fromCode(prefs.getString(KEY_SUB_STYLE, null)),
    )

    companion object {
        private const val KEY_TOKEN = "usertoken"
        private const val KEY_BASE_URL = "api_base_url"
        private const val KEY_REQUESTED_WITH = "api_requested_with"
        private const val KEY_USER_AGENT = "api_user_agent"
        private const val KEY_REFERER = "api_referer"
        private const val KEY_AUDIO_LANG = "pref_audio_lang"
        private const val KEY_SUB_LANG = "pref_sub_lang"
        private const val KEY_MAX_HEIGHT = "pref_max_height"
        private const val KEY_SPEED = "pref_speed"
        private const val KEY_AUTO_NEXT = "pref_auto_next"
        private const val KEY_SUB_SIZE = "pref_sub_size"
        private const val KEY_SUB_STYLE = "pref_sub_style"
        private const val KEY_DL_WIFI_ONLY = "pref_dl_wifi_only"
        private const val KEY_DL_QUALITY = "pref_dl_quality"
        private const val KEY_DL_CONCURRENCY = "pref_dl_concurrency"
        private const val KEY_DL_EXPORT_GALLERY = "pref_dl_export_gallery"
        private const val KEY_DL_AUTO_DELETE = "pref_dl_auto_delete"
        private const val KEY_AUTO_UPDATE = "pref_auto_update"
    }
}
