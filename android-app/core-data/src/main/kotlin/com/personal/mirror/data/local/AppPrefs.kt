package com.personal.mirror.data.local

import android.content.Context
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import com.personal.mirror.player.SkipMode
import com.personal.mirror.player.SubtitleColor
import com.personal.mirror.player.SubtitleFont
import com.personal.mirror.player.SubtitlePosition
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.SubtitleWeight
import com.personal.mirror.player.TrackPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

open class AppPrefs(context: Context) {
    protected val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _apiConfig = MutableStateFlow(loadApiConfig())
    val apiConfig: StateFlow<ApiConfig> = _apiConfig.asStateFlow()

    private val _trackPrefs = MutableStateFlow(loadTrackPrefs())
    val trackPrefs: StateFlow<TrackPrefs> = _trackPrefs.asStateFlow()

    private val _userToken = MutableStateFlow(prefs.getString(KEY_TOKEN, "").orEmpty())
    val userToken: StateFlow<String> = _userToken.asStateFlow()

    private val _autoUpdate = MutableStateFlow(prefs.getBoolean(KEY_AUTO_UPDATE, true))
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    private val _castStripOpen = MutableStateFlow(prefs.getBoolean(KEY_CAST_STRIP_OPEN, true))
    val castStripOpen: StateFlow<Boolean> = _castStripOpen.asStateFlow()

    fun currentApiConfig(): ApiConfig = _apiConfig.value
    fun currentToken(): String = _userToken.value
    fun currentTrackPrefs(): TrackPrefs = _trackPrefs.value
    fun currentAutoUpdate(): Boolean = _autoUpdate.value
    fun currentCastStripOpen(): Boolean = _castStripOpen.value

    fun setAutoUpdate(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
        _autoUpdate.value = enabled
    }

    fun setCastStripOpen(open: Boolean) {
        prefs.edit().putBoolean(KEY_CAST_STRIP_OPEN, open).apply()
        _castStripOpen.value = open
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
        val raw = update(_trackPrefs.value)
        val validCustomColor = raw.customSubtitleColor?.takeIf { (it ushr 24) == 0xFFL }
        val next = if (validCustomColor == raw.customSubtitleColor) raw else raw.copy(customSubtitleColor = validCustomColor)
        val editor = prefs.edit()
            .putString(KEY_AUDIO_LANG, next.audioLang)
            .putString(KEY_SUB_LANG, next.subtitleLang)
            .putInt(KEY_MAX_HEIGHT, next.maxHeight)
            .putFloat(KEY_SPEED, next.playbackSpeed)
            .putBoolean(KEY_AUTO_NEXT, next.autoNext)
            .putString(KEY_SUB_SIZE, next.subtitleSize.code)
            .putString(KEY_SUB_STYLE, next.subtitleStyle.code)
            .putString(KEY_SUB_POSITION, next.subtitlePosition.code)
            .putString(KEY_SUB_WEIGHT, next.subtitleWeight.code)
            .putString(KEY_SUB_COLOR, next.subtitleColor.code)
            .putString(KEY_SUB_FONT, next.subtitleFont.code)
            .putString(KEY_INTRO_SKIP_MODE, next.introSkipMode.code)
            .putString(KEY_OUTRO_SKIP_MODE, next.outroSkipMode.code)
        next.customSubtitleSizeSp?.let { editor.putFloat(KEY_SUB_SIZE_SP, it) } ?: editor.remove(KEY_SUB_SIZE_SP)
        next.customSubtitleHeightPercent?.let { editor.putInt(KEY_SUB_HEIGHT, it) } ?: editor.remove(KEY_SUB_HEIGHT)
        next.customSubtitleWeight?.let { editor.putInt(KEY_SUB_WEIGHT_VALUE, it) } ?: editor.remove(KEY_SUB_WEIGHT_VALUE)
        if (validCustomColor != null) {
            editor.putLong(KEY_SUB_CUSTOM_COLOR, validCustomColor)
        } else {
            editor.remove(KEY_SUB_CUSTOM_COLOR)
        }
        editor.apply()
        _trackPrefs.value = next
    }

    /** Subtitle timing the viewer set for a title, kept so the next episode starts in sync. */
    fun subtitleOffsetMs(ott: Ott, titleId: String): Long =
        if (titleId.isBlank()) 0L else prefs.getLong(subtitleOffsetKey(ott, titleId), 0L)

    fun setSubtitleOffsetMs(ott: Ott, titleId: String, offsetMs: Long) {
        if (titleId.isBlank()) return
        val key = subtitleOffsetKey(ott, titleId)
        prefs.edit().apply { if (offsetMs == 0L) remove(key) else putLong(key, offsetMs) }.apply()
    }

    private fun subtitleOffsetKey(ott: Ott, titleId: String) = "sub_offset_${ott.name}_$titleId"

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
        introSkipMode = SkipMode.fromCode(prefs.getString(KEY_INTRO_SKIP_MODE, null)),
        outroSkipMode = SkipMode.fromCode(prefs.getString(KEY_OUTRO_SKIP_MODE, null)),
        subtitlePosition = SubtitlePosition.fromCode(prefs.getString(KEY_SUB_POSITION, null)),
        subtitleWeight = SubtitleWeight.fromCode(prefs.getString(KEY_SUB_WEIGHT, null)),
        subtitleColor = SubtitleColor.fromCode(prefs.getString(KEY_SUB_COLOR, null)),
        subtitleFont = SubtitleFont.fromCode(prefs.getString(KEY_SUB_FONT, null)),
        customSubtitleSizeSp = prefs.getFloat(KEY_SUB_SIZE_SP, -1f).takeIf { it in 10f..36f },
        customSubtitleHeightPercent = prefs.getInt(KEY_SUB_HEIGHT, -1).takeIf { it in 0..100 },
        customSubtitleWeight = prefs.getInt(KEY_SUB_WEIGHT_VALUE, -1).takeIf { it in 100..900 },
        customSubtitleColor = if (prefs.contains(KEY_SUB_CUSTOM_COLOR)) {
            prefs.getLong(KEY_SUB_CUSTOM_COLOR, 0L).takeIf { (it ushr 24) == 0xFFL }
        } else {
            null
        },
    )

    companion object {
        const val PREFS_NAME = "mirror_prefs"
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
        private const val KEY_SUB_SIZE_SP = "pref_sub_size_sp"
        private const val KEY_SUB_HEIGHT = "pref_sub_height_percent"
        private const val KEY_SUB_WEIGHT_VALUE = "pref_sub_weight_value"
        private const val KEY_SUB_SIZE = "pref_sub_size"
        private const val KEY_SUB_STYLE = "pref_sub_style"
        private const val KEY_SUB_POSITION = "pref_sub_position"
        private const val KEY_SUB_WEIGHT = "pref_sub_weight"
        private const val KEY_SUB_COLOR = "pref_sub_color"
        private const val KEY_SUB_CUSTOM_COLOR = "pref_sub_custom_color"
        private const val KEY_SUB_FONT = "pref_sub_font"
        private const val KEY_INTRO_SKIP_MODE = "pref_intro_skip_mode"
        private const val KEY_OUTRO_SKIP_MODE = "pref_outro_skip_mode"
        private const val KEY_AUTO_UPDATE = "pref_auto_update"
        private const val KEY_CAST_STRIP_OPEN = "pref_cast_strip_open"
    }
}
