package com.personal.mirror.data.local

import android.content.ContextWrapper
import android.content.SharedPreferences
import com.personal.mirror.player.SkipMode
import com.personal.mirror.player.SubtitleColor
import com.personal.mirror.player.SubtitleFont
import com.personal.mirror.player.SubtitlePosition
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.SubtitleStyle
import com.personal.mirror.player.SubtitleWeight
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AppPrefsTest {
    private class InMemorySharedPreferences : SharedPreferences {
        private val data = linkedMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = LinkedHashMap(data)

        override fun getString(key: String?, defValue: String?): String? =
            if (key != null && data.containsKey(key)) data[key] as? String else defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (key != null && data.containsKey(key)) (data[key] as? Set<String>)?.toMutableSet() else defValues

        override fun getInt(key: String?, defValue: Int): Int =
            (key?.let { data[it] } as? Int) ?: defValue

        override fun getLong(key: String?, defValue: Long): Long =
            (key?.let { data[it] } as? Long) ?: defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            (key?.let { data[it] } as? Float) ?: defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            (key?.let { data[it] } as? Boolean) ?: defValue

        override fun contains(key: String?): Boolean = key != null && data.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = linkedMapOf<String, Any?>()
            private val removals = linkedSetOf<String>()
            private var clearAll = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }

            override fun putStringSet(key: String?, values: MutableSet<String>?): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = values?.toSet()
                }
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor = apply {
                if (key != null) {
                    removals.remove(key)
                    pending[key] = value
                }
            }

            override fun remove(key: String?): SharedPreferences.Editor = apply {
                if (key != null) {
                    pending.remove(key)
                    removals.add(key)
                }
            }

            override fun clear(): SharedPreferences.Editor = apply {
                clearAll = true
                pending.clear()
                removals.clear()
            }

            override fun commit(): Boolean {
                if (clearAll) data.clear()
                removals.forEach { data.remove(it) }
                pending.forEach { (k, v) ->
                    if (v == null) data.remove(k) else data[k] = v
                }
                return true
            }

            override fun apply() {
                commit()
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) = Unit
    }

    private fun fakeContext(store: SharedPreferences) = object : ContextWrapper(null) {
        override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = store
    }

    @Test
    fun loadsDefaultSubtitleAppearanceWhenEmptyOrInvalid() {
        val store = InMemorySharedPreferences()
        val emptyPrefs = AppPrefs(fakeContext(store)).currentTrackPrefs()
        assertEquals(SubtitleSize.MEDIUM, emptyPrefs.subtitleSize)
        assertEquals(SubtitleStyle.SHADOW, emptyPrefs.subtitleStyle)
        assertEquals(SubtitlePosition.BOTTOM, emptyPrefs.subtitlePosition)
        assertEquals(SubtitleWeight.MEDIUM, emptyPrefs.subtitleWeight)
        assertEquals(SubtitleColor.WHITE, emptyPrefs.subtitleColor)
        assertEquals(SubtitleFont.SANS, emptyPrefs.subtitleFont)

        store.edit()
            .putString("pref_sub_position", "bogus")
            .putString("pref_sub_weight", "bogus")
            .putString("pref_sub_color", "bogus")
            .putString("pref_sub_font", "bogus")
            .apply()

        val fallbackPrefs = AppPrefs(fakeContext(store)).currentTrackPrefs()
        assertEquals(SubtitlePosition.BOTTOM, fallbackPrefs.subtitlePosition)
        assertEquals(SubtitleWeight.MEDIUM, fallbackPrefs.subtitleWeight)
        assertEquals(SubtitleColor.WHITE, fallbackPrefs.subtitleColor)
        assertEquals(SubtitleFont.SANS, fallbackPrefs.subtitleFont)
    }

    @Test
    fun persistsSubtitleAppearanceAndResetAcrossReload() {
        val store = InMemorySharedPreferences()
        val prefs = AppPrefs(fakeContext(store))

        prefs.updateTrackPrefs {
            it.copy(
                audioLang = "ja",
                subtitleLang = "en",
                maxHeight = 1080,
                playbackSpeed = 1.25f,
                autoNext = false,
                subtitleSize = SubtitleSize.LARGE,
                subtitleStyle = SubtitleStyle.PILL,
                introSkipMode = SkipMode.AUTO,
                outroSkipMode = SkipMode.OFF,
                subtitlePosition = SubtitlePosition.LOWER,
                subtitleWeight = SubtitleWeight.LIGHT,
                subtitleColor = SubtitleColor.GREEN,
                subtitleFont = SubtitleFont.SERIF,
            )
        }

        val reloaded = AppPrefs(fakeContext(store)).currentTrackPrefs()
        assertEquals("ja", reloaded.audioLang)
        assertEquals("en", reloaded.subtitleLang)
        assertEquals(1080, reloaded.maxHeight)
        assertEquals(1.25f, reloaded.playbackSpeed, 0f)
        assertFalse(reloaded.autoNext)
        assertEquals(SkipMode.AUTO, reloaded.introSkipMode)
        assertEquals(SkipMode.OFF, reloaded.outroSkipMode)
        assertEquals(SubtitleSize.LARGE, reloaded.subtitleSize)
        assertEquals(SubtitleStyle.PILL, reloaded.subtitleStyle)
        assertEquals(SubtitlePosition.LOWER, reloaded.subtitlePosition)
        assertEquals(SubtitleWeight.LIGHT, reloaded.subtitleWeight)
        assertEquals(SubtitleColor.GREEN, reloaded.subtitleColor)
        assertEquals(SubtitleFont.SERIF, reloaded.subtitleFont)

        prefs.updateTrackPrefs { it.resetSubtitleAppearance() }

        val afterReset = AppPrefs(fakeContext(store)).currentTrackPrefs()
        assertEquals("ja", afterReset.audioLang)
        assertEquals("en", afterReset.subtitleLang)
        assertEquals(1080, afterReset.maxHeight)
        assertEquals(1.25f, afterReset.playbackSpeed, 0f)
        assertFalse(afterReset.autoNext)
        assertEquals(SkipMode.AUTO, afterReset.introSkipMode)
        assertEquals(SkipMode.OFF, afterReset.outroSkipMode)
        assertEquals(SubtitleSize.MEDIUM, afterReset.subtitleSize)
        assertEquals(SubtitleStyle.SHADOW, afterReset.subtitleStyle)
        assertEquals(SubtitlePosition.BOTTOM, afterReset.subtitlePosition)
        assertEquals(SubtitleWeight.MEDIUM, afterReset.subtitleWeight)
        assertEquals(SubtitleColor.WHITE, afterReset.subtitleColor)
        assertEquals(SubtitleFont.SANS, afterReset.subtitleFont)
    }

    @Test
    fun loadsCaseInsensitivePersistedCodes() {
        val store = InMemorySharedPreferences()
        store.edit()
            .putString("pref_sub_position", "CENTER")
            .putString("pref_sub_weight", "Regular")
            .putString("pref_sub_color", "CYAN")
            .putString("pref_sub_font", "MONO")
            .apply()

        val loaded = AppPrefs(fakeContext(store)).currentTrackPrefs()
        assertEquals(SubtitlePosition.CENTER, loaded.subtitlePosition)
        assertEquals(SubtitleWeight.REGULAR, loaded.subtitleWeight)
        assertEquals(SubtitleColor.CYAN, loaded.subtitleColor)
        assertEquals(SubtitleFont.MONO, loaded.subtitleFont)
    }
}
