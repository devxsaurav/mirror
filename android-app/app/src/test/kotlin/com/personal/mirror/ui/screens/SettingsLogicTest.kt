package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.data.download.StorageStats
import com.personal.mirror.data.update.UpdateInfo
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.SubtitleSize
import com.personal.mirror.player.TrackPrefs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class SettingsLogicTest {

    @Test
    fun audioAndSubtitleLanguageLabelsNormalizeCleanly() {
        assertEquals("Default", SettingsCatalog.audioLanguageLabel(""))
        assertEquals("English", SettingsCatalog.audioLanguageLabel("en"))
        assertEquals("English", SettingsCatalog.audioLanguageLabel("eng"))
        assertEquals("Hindi", SettingsCatalog.audioLanguageLabel("hi-IN"))

        assertEquals("Off", SettingsCatalog.subtitleLanguageLabel("off"))
        assertEquals("Off", SettingsCatalog.subtitleLanguageLabel("OFF"))
        assertEquals("Auto", SettingsCatalog.subtitleLanguageLabel(""))
        assertEquals("English", SettingsCatalog.subtitleLanguageLabel("en"))
        assertEquals("Tamil", SettingsCatalog.subtitleLanguageLabel("tam"))
    }

    @Test
    fun playbackAndAudioSummariesReflectCurrentPrefs() {
        val defaultPrefs = TrackPrefs()
        assertEquals("Auto · 1x · Auto-next on", SettingsCatalog.playbackSummary(defaultPrefs))
        assertEquals("Audio: Default · Subs: English (Medium)", SettingsCatalog.audioSubtitlesSummary(defaultPrefs))

        val custom = TrackPrefs(
            audioLang = "hi",
            subtitleLang = "off",
            maxHeight = 720,
            playbackSpeed = 1.25f,
            autoNext = false,
            subtitleSize = SubtitleSize.LARGE,
        )
        assertEquals("720p · 1.25x · Auto-next off", SettingsCatalog.playbackSummary(custom))
        assertEquals("Audio: Hindi · Subs: Off", SettingsCatalog.audioSubtitlesSummary(custom))
    }

    @Test
    fun downloadsSummaryPrefersUsedStorageWhenNonZero() {
        val prefs = DownloadPrefs(wifiOnly = true, defaultQualityHeight = 1080, maxConcurrentDownloads = 2)
        val emptyStats = StorageStats(usedByMirrorBytes = 0L, freeDeviceBytes = 10_000_000_000L, totalDeviceBytes = 64_000_000_000L)
        assertEquals("1080p · Wi-Fi only · 2 at once", SettingsCatalog.downloadsSummary(prefs, emptyStats))

        val usedStats = emptyStats.copy(usedByMirrorBytes = 2L * 1024L * 1024L * 1024L)
        assertEquals("1080p · Wi-Fi only · 2.00 GB", SettingsCatalog.downloadsSummary(prefs, usedStats))
    }

    @Test
    fun endpointCustomizationAndValidationWork() {
        val defaultCfg = ApiConfig()
        assertFalse(SettingsCatalog.isCustomApiConfig(defaultCfg))
        assertEquals("Default endpoint", SettingsCatalog.endpointHostSummary(defaultCfg))

        val customCfg = defaultCfg.copy(baseUrl = "https://mirror.example.org/api/")
        assertTrue(SettingsCatalog.isCustomApiConfig(customCfg))
        assertEquals("Custom · mirror.example.org", SettingsCatalog.endpointHostSummary(customCfg))

        assertNotNull(SettingsCatalog.validateUrlField("", "Base URL"))
        assertNotNull(SettingsCatalog.validateUrlField("mirror.example.org", "Base URL"))
        assertNotNull(SettingsCatalog.validateUrlField("https://", "Base URL"))
        assertNull(SettingsCatalog.validateUrlField("https://mirror.example.org/api/", "Base URL"))
        assertNull(SettingsCatalog.validateUrlField("http://192.168.1.5:8080/", "Base URL"))
    }

    @Test
    fun storageAndUpdatesSummariesCoverAllStates() {
        assertEquals("Cache empty · No saved activity", SettingsCatalog.storageSummary(0L, 0, 0))
        assertEquals("10.0 MB cache · 14 history", SettingsCatalog.storageSummary(10L * 1024L * 1024L, 14, 3))
        assertEquals("Cache empty · 5 searches", SettingsCatalog.storageSummary(0L, 0, 5))

        val info = UpdateInfo(
            currentVersion = "0.3.0",
            latestVersion = "0.4.0",
            updateAvailable = true,
            releaseName = "v0.4.0",
            releaseNotes = "Redesigned settings",
            releaseUrl = "https://github.com/devxsaurav/mirror/releases/tag/v0.4.0",
            apkName = "Mirror-v0.4.0.apk",
            apkUrl = "https://example.com/app.apk",
            apkSize = 15_000_000L,
        )
        assertEquals("v0.3.0 · Auto-check on", SettingsCatalog.updatesSummary(UpdateState.Idle, "0.3.0", true))
        assertEquals("v0.3.0 · Auto-check off", SettingsCatalog.updatesSummary(UpdateState.Idle, "0.3.0", false))
        assertEquals("v0.4.0 available", SettingsCatalog.updatesSummary(UpdateState.Available(info), "0.3.0", true))
        assertEquals("Downloading v0.4.0 (50%)", SettingsCatalog.updatesSummary(UpdateState.Downloading(info, 50L, 100L), "0.3.0", true))
        assertEquals("v0.4.0 ready to install", SettingsCatalog.updatesSummary(UpdateState.Downloaded(info, File("app.apk")), "0.3.0", true))
        assertEquals("v0.3.0 · Up to date", SettingsCatalog.updatesSummary(UpdateState.UpToDate("0.3.0"), "0.3.0", true))
        assertEquals("Update check failed", SettingsCatalog.updatesSummary(UpdateState.Error("timeout"), "0.3.0", true))
    }
}
