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

    private val _trackPrefs = MutableStateFlow(loadTrackPrefs(ProfileScope.state.prefix))
    val trackPrefs: StateFlow<TrackPrefs> = _trackPrefs.asStateFlow()

    private val _userToken = MutableStateFlow(prefs.getString(KEY_TOKEN, "").orEmpty())
    val userToken: StateFlow<String> = _userToken.asStateFlow()

    private val _autoUpdate = MutableStateFlow(prefs.getBoolean(KEY_AUTO_UPDATE, true))
    val autoUpdate: StateFlow<Boolean> = _autoUpdate.asStateFlow()

    private val _castStripOpen = MutableStateFlow(prefs.getBoolean(KEY_CAST_STRIP_OPEN, true))
    val castStripOpen: StateFlow<Boolean> = _castStripOpen.asStateFlow()

    init {
        ProfileScope.register(object : ProfileScope.Listener {
            override fun onProfileChanged(state: ProfileScope.State) {
                if (state.original && state.profileId != null) adoptLegacySettings(state.prefix)
                _trackPrefs.value = loadTrackPrefs(state.prefix)
            }

            override fun onProfileDeleted(profileId: String) {
                val prefix = ProfileScope.prefixFor(profileId)
                val editor = prefs.edit()
                prefs.all.keys.filter { it.startsWith(prefix) }.forEach(editor::remove)
                editor.apply()
            }
        })
    }

    /** One atomic copy of the pre-profiles settings; a crash before it commits just repeats it. */
    private fun adoptLegacySettings(prefix: String) {
        if (prefs.getBoolean(KEY_LEGACY_ADOPTED, false)) return
        val editor = prefs.edit()
        for ((key, value) in prefs.all) {
            if (PERSONAL_KEY_PREFIXES.none(key::startsWith)) continue
            when (value) {
                is String -> editor.putString(prefix + key, value)
                is Int -> editor.putInt(prefix + key, value)
                is Long -> editor.putLong(prefix + key, value)
                is Float -> editor.putFloat(prefix + key, value)
                is Boolean -> editor.putBoolean(prefix + key, value)
            }
        }
        editor.putBoolean(KEY_LEGACY_ADOPTED, true).commit()
    }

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
        val state = ProfileScope.state
        if (!state.locked) saveTrackPrefs(state.prefix, update)
    }

    /** Saves a choice made by [profileId], even if another viewer is active by now. */
    fun updateTrackPrefs(profileId: String, update: (TrackPrefs) -> TrackPrefs) {
        saveTrackPrefs(ProfileScope.prefixFor(profileId), update)
    }

    private fun saveTrackPrefs(prefix: String, update: (TrackPrefs) -> TrackPrefs) {
        val active = prefix == ProfileScope.state.prefix
        val raw = update(if (active) _trackPrefs.value else loadTrackPrefs(prefix))
        val validCustomColor = raw.customSubtitleColor?.takeIf { (it ushr 24) == 0xFFL }
        val next = if (validCustomColor == raw.customSubtitleColor) raw else raw.copy(customSubtitleColor = validCustomColor)
        val editor = prefs.edit()
            .putString(prefix + KEY_AUDIO_LANG, next.audioLang)
            .putString(prefix + KEY_SUB_LANG, next.subtitleLang)
            .putInt(prefix + KEY_MAX_HEIGHT, next.maxHeight)
            .putFloat(prefix + KEY_SPEED, next.playbackSpeed)
            .putBoolean(prefix + KEY_AUTO_NEXT, next.autoNext)
            .putString(prefix + KEY_SUB_SIZE, next.subtitleSize.code)
            .putString(prefix + KEY_SUB_STYLE, next.subtitleStyle.code)
            .putString(prefix + KEY_SUB_POSITION, next.subtitlePosition.code)
            .putString(prefix + KEY_SUB_WEIGHT, next.subtitleWeight.code)
            .putString(prefix + KEY_SUB_COLOR, next.subtitleColor.code)
            .putString(prefix + KEY_SUB_FONT, next.subtitleFont.code)
            .putString(prefix + KEY_INTRO_SKIP_MODE, next.introSkipMode.code)
            .putString(prefix + KEY_OUTRO_SKIP_MODE, next.outroSkipMode.code)
        next.customSubtitleSizeSp?.let { editor.putFloat(prefix + KEY_SUB_SIZE_SP, it) } ?: editor.remove(prefix + KEY_SUB_SIZE_SP)
        next.customSubtitleHeightPercent?.let { editor.putInt(prefix + KEY_SUB_HEIGHT, it) } ?: editor.remove(prefix + KEY_SUB_HEIGHT)
        next.customSubtitleWeight?.let { editor.putInt(prefix + KEY_SUB_WEIGHT_VALUE, it) } ?: editor.remove(prefix + KEY_SUB_WEIGHT_VALUE)
        if (validCustomColor != null) {
            editor.putLong(prefix + KEY_SUB_CUSTOM_COLOR, validCustomColor)
        } else {
            editor.remove(prefix + KEY_SUB_CUSTOM_COLOR)
        }
        editor.apply()
        if (active) _trackPrefs.value = next
    }

    /** Subtitle timing the viewer set for a title, kept so the next episode starts in sync. */
    fun subtitleOffsetMs(ott: Ott, titleId: String): Long =
        if (titleId.isBlank()) 0L else prefs.getLong(ProfileScope.state.prefix + subtitleOffsetKey(ott, titleId), 0L)

    fun setSubtitleOffsetMs(ott: Ott, titleId: String, offsetMs: Long, profileId: String? = null) {
        val state = ProfileScope.state
        if (titleId.isBlank() || (profileId == null && state.locked)) return
        val key = (profileId?.let(ProfileScope::prefixFor) ?: state.prefix) + subtitleOffsetKey(ott, titleId)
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

    private fun loadTrackPrefs(p: String): TrackPrefs = TrackPrefs(
        audioLang = prefs.getString(p + KEY_AUDIO_LANG, "").orEmpty(),
        subtitleLang = prefs.getString(p + KEY_SUB_LANG, "en").orEmpty().ifBlank { "en" },
        maxHeight = prefs.getInt(p + KEY_MAX_HEIGHT, 0),
        playbackSpeed = prefs.getFloat(p + KEY_SPEED, 1.0f),
        autoNext = prefs.getBoolean(KEY_AUTO_NEXT, true),
        subtitleSize = SubtitleSize.fromCode(prefs.getString(p + KEY_SUB_SIZE, null)),
        subtitleStyle = SubtitleStyle.fromCode(prefs.getString(p + KEY_SUB_STYLE, null)),
        introSkipMode = SkipMode.fromCode(prefs.getString(p + KEY_INTRO_SKIP_MODE, null)),
        outroSkipMode = SkipMode.fromCode(prefs.getString(p + KEY_OUTRO_SKIP_MODE, null)),
        subtitlePosition = SubtitlePosition.fromCode(prefs.getString(p + KEY_SUB_POSITION, null)),
        subtitleWeight = SubtitleWeight.fromCode(prefs.getString(p + KEY_SUB_WEIGHT, null)),
        subtitleColor = SubtitleColor.fromCode(prefs.getString(p + KEY_SUB_COLOR, null)),
        subtitleFont = SubtitleFont.fromCode(prefs.getString(p + KEY_SUB_FONT, null)),
        customSubtitleSizeSp = prefs.getFloat(p + KEY_SUB_SIZE_SP, -1f).takeIf { it in 10f..36f },
        customSubtitleHeightPercent = prefs.getInt(p + KEY_SUB_HEIGHT, -1).takeIf { it in 0..100 },
        customSubtitleWeight = prefs.getInt(p + KEY_SUB_WEIGHT_VALUE, -1).takeIf { it in 100..900 },
        customSubtitleColor = if (prefs.contains(p + KEY_SUB_CUSTOM_COLOR)) {
            prefs.getLong(p + KEY_SUB_CUSTOM_COLOR, 0L).takeIf { (it ushr 24) == 0xFFL }
        } else {
            null
        },
    )

    companion object {
        const val PREFS_NAME = "mirror_prefs"
        private const val KEY_LEGACY_ADOPTED = "profiles_legacy_adopted"
        private val PERSONAL_KEY_PREFIXES = listOf(
            "pref_audio_lang", "pref_sub_", "pref_max_height", "pref_speed", "pref_auto_next",
            "pref_intro_skip_mode", "pref_outro_skip_mode", "sub_offset_",
        )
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
