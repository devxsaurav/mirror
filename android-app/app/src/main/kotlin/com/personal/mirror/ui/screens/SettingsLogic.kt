package com.personal.mirror.ui.screens

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.download.DownloadFormatters
import com.personal.mirror.data.download.DownloadPrefs
import com.personal.mirror.data.download.StorageStats
import com.personal.mirror.data.update.UpdateState
import com.personal.mirror.player.TrackLogic
import com.personal.mirror.player.TrackPrefs
import java.net.URI
import java.util.Locale

enum class SettingsRoute(val title: String) {
    HUB("Settings"),
    PLAYBACK("Playback & Quality"),
    AUDIO_SUBTITLES("Audio & Subtitles"),
    DOWNLOADS("Offline Downloads"),
    NETWORK("Server & Endpoint"),
    STORAGE("Storage & Privacy"),
    UPDATES("Updates & About"),
}

data class SettingsOption<T>(
    val value: T,
    val label: String,
    val description: String? = null,
)

object SettingsCatalog {
    val videoQualities: List<SettingsOption<Int>> = listOf(
        SettingsOption(0, "Auto"),
        SettingsOption(1080, "1080p"),
        SettingsOption(720, "720p"),
        SettingsOption(480, "480p"),
    )

    val playbackSpeeds: List<SettingsOption<Float>> = listOf(
        SettingsOption(0.75f, "0.75x"),
        SettingsOption(1.0f, "1x"),
        SettingsOption(1.25f, "1.25x"),
        SettingsOption(1.5f, "1.5x"),
        SettingsOption(2.0f, "2x"),
    )

    val audioLanguages: List<SettingsOption<String>> = listOf(
        SettingsOption("", "Default", "Use the stream's default audio track"),
        SettingsOption("en", "English", "en"),
        SettingsOption("hi", "Hindi", "hi"),
        SettingsOption("ta", "Tamil", "ta"),
        SettingsOption("te", "Telugu", "te"),
        SettingsOption("ml", "Malayalam", "ml"),
        SettingsOption("kn", "Kannada", "kn"),
        SettingsOption("bn", "Bengali", "bn"),
        SettingsOption("ja", "Japanese", "ja"),
        SettingsOption("ko", "Korean", "ko"),
        SettingsOption("es", "Spanish", "es"),
        SettingsOption("fr", "French", "fr"),
    )

    val subtitleLanguages: List<SettingsOption<String>> = listOf(
        SettingsOption("off", "Off", "Keep subtitles hidden by default"),
        SettingsOption("", "Auto", "Use the stream's default subtitle track"),
        SettingsOption("en", "English", "en"),
        SettingsOption("hi", "Hindi", "hi"),
        SettingsOption("ta", "Tamil", "ta"),
        SettingsOption("te", "Telugu", "te"),
        SettingsOption("es", "Spanish", "es"),
        SettingsOption("fr", "French", "fr"),
    )

    val downloadQualities: List<SettingsOption<Int>> = listOf(
        SettingsOption(0, "Ask every time", "Choose quality before each download"),
        SettingsOption(480, "480p", "Data saver · smallest files"),
        SettingsOption(720, "720p", "Balanced quality and size"),
        SettingsOption(1080, "1080p", "Full HD · larger files"),
        SettingsOption(9999, "Best available", "Always pick the highest stream"),
    )

    val concurrencyOptions: List<SettingsOption<Int>> = listOf(
        SettingsOption(1, "1"),
        SettingsOption(2, "2"),
        SettingsOption(3, "3"),
    )

    fun audioLanguageLabel(code: String): String {
        val norm = TrackLogic.normalizeLangCode(code)
        if (norm.isEmpty()) return "Default"
        return audioLanguages.firstOrNull { it.value == norm }?.label
            ?: Locale.forLanguageTag(norm).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }
    }

    fun subtitleLanguageLabel(code: String): String {
        val trimmed = code.trim()
        if (trimmed.equals("off", ignoreCase = true)) return "Off"
        val norm = TrackLogic.normalizeLangCode(trimmed)
        if (norm.isEmpty()) return "Auto"
        return subtitleLanguages.firstOrNull { it.value == norm }?.label
            ?: Locale.forLanguageTag(norm).getDisplayLanguage(Locale.ENGLISH).ifBlank { code }
    }

    fun formatSpeed(speed: Float): String {
        val rounded = kotlin.math.round(speed * 100f) / 100f
        return when {
            rounded == 1.0f -> "1x"
            rounded == 2.0f -> "2x"
            rounded == 1.5f -> "1.5x"
            else -> "${rounded}x"
        }
    }

    fun downloadQualityLongLabel(height: Int): String =
        downloadQualities.firstOrNull { it.value == height }?.label
            ?: DownloadFormatters.qualityPrefLabel(height)

    fun playbackSummary(prefs: TrackPrefs): String {
        val quality = prefs.fixedHeight?.let { "${it}p" } ?: "Auto"
        val speed = formatSpeed(prefs.playbackSpeed)
        val autoNext = if (prefs.autoNext) "Auto-next on" else "Auto-next off"
        return "$quality · $speed · $autoNext"
    }

    fun audioSubtitlesSummary(prefs: TrackPrefs): String {
        val audio = audioLanguageLabel(prefs.audioLang)
        val sub = if (prefs.subtitlesOff) {
            "Off"
        } else {
            "${subtitleLanguageLabel(prefs.subtitleLang)} (${prefs.customSubtitleSizeSp?.let { "$it sp" } ?: prefs.subtitleSize.label})"
        }
        return "Audio: $audio · Subs: $sub"
    }

    fun downloadsSummary(prefs: DownloadPrefs, stats: StorageStats): String {
        val quality = DownloadFormatters.qualityPrefLabel(prefs.defaultQualityHeight)
        val wifi = if (prefs.wifiOnly) "Wi-Fi only" else "Any network"
        return if (stats.usedByMirrorBytes > 0L) {
            "$quality · $wifi · ${DownloadFormatters.formatBytes(stats.usedByMirrorBytes)}"
        } else {
            "$quality · $wifi · ${prefs.maxConcurrentDownloads} at once"
        }
    }

    fun isCustomApiConfig(config: ApiConfig): Boolean {
        val defaults = ApiConfig()
        return config.baseUrl.trim() != defaults.baseUrl ||
            config.requestedWith.trim() != defaults.requestedWith ||
            config.streamReferer.trim() != defaults.streamReferer
    }

    fun endpointHostSummary(config: ApiConfig): String {
        if (!isCustomApiConfig(config)) return "Default endpoint"
        val host = runCatching { URI(config.baseUrl.trim()).host }.getOrNull().orEmpty()
        return if (host.isNotBlank()) "Custom · $host" else "Custom endpoint"
    }

    fun validateUrlField(raw: String, fieldName: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "$fieldName is required"
        if (!trimmed.startsWith("https://", ignoreCase = true) && !trimmed.startsWith("http://", ignoreCase = true)) {
            return "$fieldName must start with https:// or http://"
        }
        val host = runCatching { URI(trimmed).host }.getOrNull()
        if (host.isNullOrBlank()) return "Enter a valid URL with a host name"
        return null
    }

    fun storageSummary(cacheBytes: Long, historyCount: Int, searchCount: Int): String {
        val cacheText = if (cacheBytes > 0L) "${DownloadFormatters.formatBytes(cacheBytes)} cache" else "Cache empty"
        val items = historyCount + searchCount
        val historyText = when {
            historyCount > 0 -> "$historyCount history"
            searchCount > 0 -> "$searchCount searches"
            items == 0 -> "No saved activity"
            else -> "Clean"
        }
        return "$cacheText · $historyText"
    }

    fun updatesSummary(updateState: UpdateState, currentVersion: String, autoUpdate: Boolean): String = when (updateState) {
        is UpdateState.Available -> "v${updateState.info.latestVersion} available"
        is UpdateState.Downloading -> "Downloading v${updateState.info.latestVersion} (${(updateState.progress * 100).toInt()}%)"
        is UpdateState.Downloaded -> "v${updateState.info.latestVersion} ready to install"
        is UpdateState.Checking -> "Checking for updates…"
        is UpdateState.UpToDate -> "v${updateState.currentVersion} · Up to date"
        is UpdateState.Error -> "Update check failed"
        UpdateState.Idle -> "v$currentVersion · Auto-check ${if (autoUpdate) "on" else "off"}"
    }
}
