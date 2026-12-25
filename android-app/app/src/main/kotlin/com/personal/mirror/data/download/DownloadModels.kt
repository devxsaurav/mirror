package com.personal.mirror.data.download

import com.personal.mirror.data.anime.AnimeCanonicalId
import com.personal.mirror.data.api.Ott
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

enum class DownloadStatus(val code: String) {
    QUEUED("queued"),
    RESOLVING("resolving"),
    DOWNLOADING("downloading"),
    MUXING("muxing"),
    PAUSED("paused"),
    WAITING_WIFI("waiting_wifi"),
    WAITING_NETWORK("waiting_network"),
    COMPLETED("completed"),
    FAILED("failed");

    val isActive: Boolean
        get() = this == RESOLVING || this == DOWNLOADING || this == MUXING

    val isPendingOrActive: Boolean
        get() = this == QUEUED || isActive

    val isWaiting: Boolean
        get() = this == WAITING_WIFI || this == WAITING_NETWORK

    val isResumable: Boolean
        get() = this == PAUSED || this == FAILED || this == WAITING_WIFI || this == WAITING_NETWORK

    companion object {
        fun fromCode(code: String?): DownloadStatus =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) } ?: FAILED
    }
}

data class LocalSubtitleTrack(
    val id: String,
    val label: String,
    val lang: String,
    val localPath: String,
    val isDefault: Boolean = false,
) {
    companion object {
        fun encodeList(tracks: List<LocalSubtitleTrack>): String {
            if (tracks.isEmpty()) return ""
            val arr = JSONArray()
            for (t in tracks) {
                arr.put(
                    JSONObject()
                        .put("id", t.id)
                        .put("label", t.label)
                        .put("lang", t.lang)
                        .put("localPath", t.localPath)
                        .put("isDefault", t.isDefault),
                )
            }
            return arr.toString()
        }

        fun decodeList(raw: String?): List<LocalSubtitleTrack> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val path = obj.optString("localPath")
                        if (path.isBlank()) continue
                        add(
                            LocalSubtitleTrack(
                                id = obj.optString("id", "sub_$i"),
                                label = obj.optString("label", "Subtitle"),
                                lang = obj.optString("lang"),
                                localPath = path,
                                isDefault = obj.optBoolean("isDefault", false),
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}

data class DownloadEntry(
    val ott: Ott,
    val contentId: String,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val stillUrl: String = "",
    val runtime: String = "",
    val status: DownloadStatus = DownloadStatus.QUEUED,
    val qualityHeight: Int = 720,
    val audioLang: String = "",
    val totalSegments: Int = 0,
    val completedSegments: Int = 0,
    val downloadedBytes: Long = 0L,
    val estimatedBytes: Long = 0L,
    val durationMs: Long = 0L,
    val localDir: String = "",
    val playableUri: String = "",
    val publicFilePath: String = "",
    val isMp4: Boolean = true,
    val localPosterPath: String = "",
    val subtitlesJson: String = "",
    val errorMessage: String = "",
    /** Languages the user kept, comma separated; empty means all. */
    val audioLangs: String = "",
    /** Languages that could not be fetched, comma separated. */
    val missingAudio: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
) {
    val key: String get() = downloadKey(ott, contentId)

    val subtitles: List<LocalSubtitleTrack>
        get() = LocalSubtitleTrack.decodeList(subtitlesJson)

    val animeAudioEdition: String?
        get() = if (ott == Ott.ANIME) AnimeCanonicalId.audioOf(contentId) else null

    /** 0f..1f progress fraction (allocating 95% to download + 5% to lossless MP4 muxing). */
    val progressFraction: Float
        get() = when (status) {
            DownloadStatus.COMPLETED -> 1f
            DownloadStatus.MUXING -> 0.96f
            // Bytes, not segments: audio segments are a fraction of the size of video ones.
            else -> when {
                estimatedBytes > 0L && downloadedBytes > 0L ->
                    (downloadedBytes.toFloat() / estimatedBytes.toFloat()).coerceIn(0f, 0.95f)
                totalSegments > 0 ->
                    (completedSegments.toFloat() / totalSegments.toFloat()).coerceIn(0f, 0.95f)
                else -> 0f
            }
        }

    val qualityLabel: String
        get() = when {
            qualityHeight >= 2160 -> "4K"
            qualityHeight > 0 -> "${qualityHeight}p"
            else -> "Best"
        }

    val displayEpisodeTag: String
        get() = if (isSeries && episodeNum > 0) {
            val s = if (seasonNum > 0) "S$seasonNum · " else ""
            "${s}E$episodeNum"
        } else {
            ""
        }

    /** True when this download stopped because playback verification expired and needs re-verification. */
    val needsOtpVerification: Boolean
        get() = ott.requiresToken &&
            (status == DownloadStatus.PAUSED || status == DownloadStatus.FAILED) &&
            (errorMessage.contains("OTP", ignoreCase = true) ||
                errorMessage.contains("Session expired", ignoreCase = true) ||
                errorMessage.contains("Stream token expired", ignoreCase = true) ||
                errorMessage.contains("Verification needed", ignoreCase = true))

    companion object {
        const val SESSION_EXPIRED_ERROR = "Verification needed · Tap to verify"

        fun downloadKey(ott: Ott, contentId: String): String = "${ott.code}:$contentId"
    }
}

data class LiveDownloadMetrics(
    val bytesPerSecond: Long = 0L,
    val muxProgressPercent: Int = 0,
    val activeWorkers: Int = 0,
) {
    fun etaSeconds(remainingBytes: Long): Long? {
        if (bytesPerSecond <= 1024L || remainingBytes <= 0L) return null
        return (remainingBytes / bytesPerSecond).coerceAtMost(86_400L)
    }
}

data class DownloadPrefs(
    val wifiOnly: Boolean = false,
    val defaultQualityHeight: Int = 720, // 0 = Ask every time, 480, 720, 1080, 9999 = Best
    val maxConcurrentDownloads: Int = DEFAULT_CONCURRENT,
    val exportToGallery: Boolean = true,
    val autoDeleteWatched: Boolean = false,
    /** Preselect only the preferred audio language instead of every language. */
    val preferredAudioOnly: Boolean = false,
) {
    companion object {
        const val DEFAULT_CONCURRENT = 3
        const val MAX_CONCURRENT = 6
    }
}

data class DownloadProbeOption(
    val height: Int,
    val label: String,
    val bandwidthBps: Long,
    val estimatedBytes: Long,
)

data class DownloadAudioOption(
    val lang: String,
    val label: String,
    val isDefault: Boolean,
    val bytes: Long = 0L,
)

data class DownloadProbeResult(
    val qualities: List<DownloadProbeOption>,
    val audioTracks: List<DownloadAudioOption>,
    val subtitleCount: Int,
    val durationSec: Double,
)

data class StorageStats(
    val usedByMirrorBytes: Long,
    val freeDeviceBytes: Long,
    val totalDeviceBytes: Long,
)

object DownloadFormatters {
    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b >= 1_073_741_824L -> String.format(Locale.US, "%.2f GB", b / 1_073_741_824.0)
            b >= 1_048_576L -> {
                val mb = b / 1_048_576.0
                if (mb >= 100.0) String.format(Locale.US, "%.0f MB", mb)
                else String.format(Locale.US, "%.1f MB", mb)
            }
            b >= 1024L -> String.format(Locale.US, "%.0f KB", b / 1024.0)
            else -> "$b B"
        }
    }

    fun formatSpeed(bytesPerSec: Long): String {
        if (bytesPerSec <= 0L) return ""
        return "${formatBytes(bytesPerSec)}/s"
    }

    fun formatEta(seconds: Long?): String {
        if (seconds == null || seconds <= 0L) return ""
        return when {
            seconds < 60L -> "${seconds}s left"
            seconds < 3600L -> "${seconds / 60L}m ${seconds % 60L}s left"
            else -> "${seconds / 3600L}h ${(seconds % 3600L) / 60L}m left"
        }
    }

    fun qualityPrefLabel(height: Int): String = when (height) {
        0 -> "Ask"
        9999 -> "Best"
        else -> "${height}p"
    }
}
