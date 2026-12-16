package com.personal.mirror.data.anime

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persistence contract for the user's default anime audio edition (`"sub"` or `"dub"`).
 * Kept separate from [com.personal.mirror.data.local.AppPrefs] so anime playback defaults
 * evolve independently from general app settings.
 */
interface AnimeAudioPreferenceStore {
    val defaultAudio: StateFlow<String>
    fun currentDefaultAudio(): String
    fun setDefaultAudio(audio: String)
}

/**
 * Lightweight in-memory store for deterministic unit tests.
 */
class InMemoryAnimeAudioPreferenceStore(
    initialAudio: String = AnimeCanonicalId.AUDIO_SUB,
) : AnimeAudioPreferenceStore {
    private val _defaultAudio = MutableStateFlow(AnimeCanonicalId.normalizeAudio(initialAudio))
    override val defaultAudio: StateFlow<String> = _defaultAudio.asStateFlow()

    override fun currentDefaultAudio(): String = _defaultAudio.value

    override fun setDefaultAudio(audio: String) {
        _defaultAudio.value = AnimeCanonicalId.normalizeAudio(audio)
    }
}

/**
 * Dedicated SharedPreferences store for anime playback preferences (default sub/dub edition).
 * Backed by its own `mirror_anime_prefs` file and shared per application process so phone/TV
 * detail screens and player activities observe updates immediately and across app launches.
 */
class AnimePlaybackPrefs private constructor(context: Context) : AnimeAudioPreferenceStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _defaultAudio = MutableStateFlow(
        AnimeCanonicalId.normalizeAudio(prefs.getString(KEY_DEFAULT_AUDIO, AnimeCanonicalId.AUDIO_SUB)),
    )
    override val defaultAudio: StateFlow<String> = _defaultAudio.asStateFlow()

    override fun currentDefaultAudio(): String = _defaultAudio.value

    override fun setDefaultAudio(audio: String) {
        val normalized = AnimeCanonicalId.normalizeAudio(audio)
        prefs.edit().putString(KEY_DEFAULT_AUDIO, normalized).apply()
        _defaultAudio.value = normalized
    }

    companion object {
        const val PREFS_NAME = "mirror_anime_prefs"
        private const val KEY_DEFAULT_AUDIO = "anime_default_audio"

        @Volatile
        private var instance: AnimePlaybackPrefs? = null

        fun get(context: Context): AnimePlaybackPrefs =
            instance ?: synchronized(this) {
                instance ?: AnimePlaybackPrefs(context).also { instance = it }
            }
    }
}
