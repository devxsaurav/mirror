package com.personal.mirror.cast

import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.WatchHistoryEntry
import com.personal.mirror.player.PlayRequest
import org.json.JSONArray
import org.json.JSONObject

object CastProtocol {
    const val SERVICE_TYPE = "_mirror-tv._tcp."
    const val PROTOCOL_VERSION = 1
    const val DEFAULT_PORT = 8787
    const val DISCOVERY_UDP_PORT = 8788
    const val DISCOVERY_MAGIC = "MIRROR_TV_DISCOVER_V1"
}

data class DiscoveredTv(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val protocolVersion: Int = CastProtocol.PROTOCOL_VERSION,
    val isManual: Boolean = false,
) {
    val endpointKey: String get() = "$host:$port"
}

data class SavedTvDevice(
    val deviceId: String,
    val name: String,
    val host: String,
    val port: Int,
    val pairToken: String,
    val lastUsedAt: Long = System.currentTimeMillis(),
)

data class CastDeviceInfo(
    val deviceId: String,
    val deviceName: String,
    val appVersion: String,
    val protocolVersion: Int,
    val requiresPairing: Boolean,
    val paired: Boolean,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("deviceId", deviceId)
        put("deviceName", deviceName)
        put("appVersion", appVersion)
        put("protocolVersion", protocolVersion)
        put("requiresPairing", requiresPairing)
        put("paired", paired)
    }

    companion object {
        fun fromJson(obj: JSONObject): CastDeviceInfo = CastDeviceInfo(
            deviceId = obj.optString("deviceId", ""),
            deviceName = obj.optString("deviceName", "Mirror TV"),
            appVersion = obj.optString("appVersion", ""),
            protocolVersion = obj.optInt("protocolVersion", CastProtocol.PROTOCOL_VERSION),
            requiresPairing = obj.optBoolean("requiresPairing", true),
            paired = obj.optBoolean("paired", false),
        )
    }
}

data class CastPairResult(
    val token: String,
    val deviceId: String,
    val deviceName: String,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("token", token)
        put("deviceId", deviceId)
        put("deviceName", deviceName)
    }

    companion object {
        fun fromJson(obj: JSONObject): CastPairResult = CastPairResult(
            token = obj.optString("token", ""),
            deviceId = obj.optString("deviceId", ""),
            deviceName = obj.optString("deviceName", "Mirror TV"),
        )
    }
}

data class CastPlayCommand(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String = "",
    val backdrop: String = "",
    val contentId: String,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val stillUrl: String = "",
    val positionMs: Long = 0L,
    val audioLang: String = "",
    val subtitleLang: String = "",
    val userToken: String = "",
    val apiConfig: ApiConfig? = null,
    /**
     * Opaque ID of this playback, minted by the sender. The sender maps it to its own viewer
     * profile locally; it never identifies a profile on the wire. Blank from legacy senders.
     */
    val sessionId: String = "",
) {
    fun toPlayRequest(): PlayRequest = PlayRequest(
        ott = ott,
        titleId = titleId,
        title = title,
        isSeries = isSeries,
        poster = poster,
        backdrop = backdrop,
        contentId = contentId,
        seasonId = seasonId,
        seasonNum = seasonNum,
        episodeNum = episodeNum,
        episodeTitle = episodeTitle,
        stillUrl = stillUrl,
        startPositionMs = positionMs.coerceAtLeast(0L),
        audioLangOverride = audioLang,
        subtitleLangOverride = subtitleLang,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("ott", ott.code)
        put("titleId", titleId)
        put("title", title)
        put("isSeries", isSeries)
        put("poster", poster)
        put("backdrop", backdrop)
        put("contentId", contentId)
        put("seasonId", seasonId)
        put("seasonNum", seasonNum)
        put("episodeNum", episodeNum)
        put("episodeTitle", episodeTitle)
        put("stillUrl", stillUrl)
        put("positionMs", positionMs)
        put("audioLang", audioLang)
        put("subtitleLang", subtitleLang)
        if (sessionId.isNotBlank()) put("sessionId", sessionId)
        if (userToken.isNotBlank()) put("userToken", userToken)
        if (apiConfig != null) {
            put(
                "apiConfig",
                JSONObject().apply {
                    put("baseUrl", apiConfig.baseUrl)
                    put("requestedWith", apiConfig.requestedWith)
                    put("userAgent", apiConfig.userAgent)
                    put("streamReferer", apiConfig.streamReferer)
                },
            )
        }
    }

    companion object {
        fun fromPlayRequest(
            req: PlayRequest,
            userToken: String = "",
            audioLang: String = "",
            subtitleLang: String = "",
            apiConfig: ApiConfig? = null,
            sessionId: String = newCastSessionId(),
        ): CastPlayCommand = CastPlayCommand(
            ott = req.ott,
            titleId = req.titleId,
            title = req.title,
            isSeries = req.isSeries,
            poster = req.poster,
            backdrop = req.backdrop,
            contentId = req.contentId,
            seasonId = req.seasonId,
            seasonNum = req.seasonNum,
            episodeNum = req.episodeNum,
            episodeTitle = req.episodeTitle,
            stillUrl = req.stillUrl,
            positionMs = req.startPositionMs,
            audioLang = audioLang,
            subtitleLang = subtitleLang,
            userToken = userToken,
            apiConfig = apiConfig,
            sessionId = sessionId,
        )

        fun fromJson(obj: JSONObject): CastPlayCommand {
            val ott = Ott.fromCode(obj.optString("ott", "nf"))
            val titleId = obj.optString("titleId", "").trim()
            val contentId = obj.optString("contentId", "").trim().ifEmpty { titleId }
            require(titleId.isNotEmpty() && contentId.isNotEmpty()) {
                "Missing titleId/contentId in play command"
            }
            val cfgObj = obj.optJSONObject("apiConfig")
            val cfg = cfgObj?.let {
                ApiConfig(
                    baseUrl = it.optString("baseUrl", ApiConfig.DEFAULT_BASE_URL),
                    requestedWith = it.optString("requestedWith", ApiConfig.DEFAULT_REQUESTED_WITH),
                    userAgent = it.optString("userAgent", ApiConfig.DEFAULT_USER_AGENT),
                    streamReferer = it.optString("streamReferer", ApiConfig.DEFAULT_STREAM_REFERER),
                )
            }
            return CastPlayCommand(
                ott = ott,
                titleId = titleId,
                title = obj.optString("title", ""),
                isSeries = obj.optBoolean("isSeries", false),
                poster = obj.optString("poster", ""),
                backdrop = obj.optString("backdrop", ""),
                contentId = contentId,
                seasonId = obj.optString("seasonId", ""),
                seasonNum = obj.optInt("seasonNum", 0),
                episodeNum = obj.optInt("episodeNum", 0),
                episodeTitle = obj.optString("episodeTitle", ""),
                stillUrl = obj.optString("stillUrl", ""),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                audioLang = obj.optString("audioLang", ""),
                subtitleLang = obj.optString("subtitleLang", ""),
                userToken = obj.optString("userToken", ""),
                apiConfig = cfg,
                sessionId = sanitizeCastSessionId(obj.optString("sessionId", "")),
            )
        }
    }
}

private const val MAX_CAST_SESSION_ID = 64

fun newCastSessionId(): String = java.util.UUID.randomUUID().toString()

internal fun sanitizeCastSessionId(raw: String): String =
    raw.takeIf { id -> id.length <= MAX_CAST_SESSION_ID && id.all { it.isLetterOrDigit() || it == '-' } }.orEmpty()

enum class CastControlAction(val code: String) {
    PLAY("play"),
    PAUSE("pause"),
    TOGGLE_PLAY_PAUSE("toggle"),
    SEEK("seek"),
    SEEK_DELTA("seek_delta"),
    NEXT("next"),
    STOP("stop"),
    SET_AUDIO("set_audio"),
    SET_SUBTITLE("set_subtitle"),
    SET_QUALITY("set_quality");

    companion object {
        fun fromCode(code: String?): CastControlAction? =
            entries.firstOrNull { it.code.equals(code?.trim(), ignoreCase = true) }
    }
}

data class CastControlCommand(
    val action: CastControlAction,
    val positionMs: Long = 0L,
    val deltaMs: Long = 0L,
    val value: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("action", action.code)
        if (action == CastControlAction.SEEK || positionMs > 0L) put("positionMs", positionMs)
        if (deltaMs != 0L) put("deltaMs", deltaMs)
        if (value.isNotBlank()) put("value", value)
    }

    companion object {
        fun fromJson(obj: JSONObject): CastControlCommand {
            val action = CastControlAction.fromCode(obj.optString("action"))
                ?: throw IllegalArgumentException("Unknown control action")
            return CastControlCommand(
                action = action,
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                deltaMs = obj.optLong("deltaMs", 0L),
                value = obj.optString("value", ""),
            )
        }
    }
}

data class CastTokenSyncRequest(
    val userToken: String,
    val apiConfig: ApiConfig? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("userToken", userToken)
        if (apiConfig != null) {
            put(
                "apiConfig",
                JSONObject().apply {
                    put("baseUrl", apiConfig.baseUrl)
                    put("requestedWith", apiConfig.requestedWith)
                    put("userAgent", apiConfig.userAgent)
                    put("streamReferer", apiConfig.streamReferer)
                },
            )
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): CastTokenSyncRequest {
            val cfgObj = obj.optJSONObject("apiConfig")
            val cfg = cfgObj?.let {
                ApiConfig(
                    baseUrl = it.optString("baseUrl", ApiConfig.DEFAULT_BASE_URL),
                    requestedWith = it.optString("requestedWith", ApiConfig.DEFAULT_REQUESTED_WITH),
                    userAgent = it.optString("userAgent", ApiConfig.DEFAULT_USER_AGENT),
                    streamReferer = it.optString("streamReferer", ApiConfig.DEFAULT_STREAM_REFERER),
                )
            }
            return CastTokenSyncRequest(
                userToken = obj.optString("userToken", "").trim(),
                apiConfig = cfg,
            )
        }
    }
}

data class CastTrackItem(
    val id: String,
    val label: String,
    val lang: String = "",
    val selected: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("label", label)
        if (lang.isNotBlank()) put("lang", lang)
        put("selected", selected)
    }

    companion object {
        fun fromJson(obj: JSONObject): CastTrackItem = CastTrackItem(
            id = obj.optString("id", ""),
            label = obj.optString("label", ""),
            lang = obj.optString("lang", ""),
            selected = obj.optBoolean("selected", false),
        )
    }
}

data class CastPlaybackStatus(
    val state: String = STATE_IDLE,
    val ott: String = "",
    val titleId: String = "",
    val contentId: String = "",
    val title: String = "",
    val episodeLabel: String = "",
    val isSeries: Boolean = false,
    val seasonId: String = "",
    val seasonNum: Int = 0,
    val episodeNum: Int = 0,
    val episodeTitle: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val hasNext: Boolean = false,
    val poster: String = "",
    val backdrop: String = "",
    val errorMessage: String = "",
    val maxHeight: Int = 0,
    val audioTracks: List<CastTrackItem> = emptyList(),
    val subtitleTracks: List<CastTrackItem> = emptyList(),
    val activeSubtitleId: String = "",
    /** Echo of [CastPlayCommand.sessionId]; blank for TV-started playback and legacy TVs. */
    val sessionId: String = "",
) {
    /**
     * Whether this status reports the playback the sender started as [ownedSessionId]. Only then
     * may its progress be saved, and only to the viewer that started it. Legacy TVs never match.
     */
    fun reportsSession(ownedSessionId: String): Boolean =
        ownedSessionId.isNotBlank() && sessionId == ownedSessionId

    val isActive: Boolean
        get() = state == STATE_PLAYING || state == STATE_PAUSED || state == STATE_BUFFERING

    val isError: Boolean
        get() = state == STATE_ERROR || state == STATE_OTP_REQUIRED

    fun toJson(): JSONObject = JSONObject().apply {
        put("state", state)
        put("ott", ott)
        put("titleId", titleId)
        put("contentId", contentId)
        put("title", title)
        put("episodeLabel", episodeLabel)
        put("isSeries", isSeries)
        put("seasonId", seasonId)
        put("seasonNum", seasonNum)
        put("episodeNum", episodeNum)
        put("episodeTitle", episodeTitle)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        put("hasNext", hasNext)
        put("poster", poster)
        put("backdrop", backdrop)
        put("errorMessage", errorMessage)
        put("maxHeight", maxHeight)
        put("activeSubtitleId", activeSubtitleId)
        if (sessionId.isNotBlank()) put("sessionId", sessionId)
        if (audioTracks.isNotEmpty()) {
            put("audioTracks", JSONArray().apply { audioTracks.forEach { put(it.toJson()) } })
        }
        if (subtitleTracks.isNotEmpty()) {
            put("subtitleTracks", JSONArray().apply { subtitleTracks.forEach { put(it.toJson()) } })
        }
    }

    companion object {
        const val STATE_IDLE = "idle"
        const val STATE_BUFFERING = "buffering"
        const val STATE_PLAYING = "playing"
        const val STATE_PAUSED = "paused"
        const val STATE_ERROR = "error"
        const val STATE_OTP_REQUIRED = "otp_required"

        private fun parseTrackList(arr: JSONArray?): List<CastTrackItem> {
            if (arr == null) return emptyList()
            return buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id", "")
                    if (id.isNotBlank()) add(CastTrackItem.fromJson(o))
                }
            }
        }

        fun fromJson(obj: JSONObject): CastPlaybackStatus = CastPlaybackStatus(
            state = obj.optString("state", STATE_IDLE),
            ott = obj.optString("ott", ""),
            titleId = obj.optString("titleId", ""),
            contentId = obj.optString("contentId", ""),
            title = obj.optString("title", ""),
            episodeLabel = obj.optString("episodeLabel", ""),
            isSeries = obj.optBoolean("isSeries", false),
            seasonId = obj.optString("seasonId", ""),
            seasonNum = obj.optInt("seasonNum", 0),
            episodeNum = obj.optInt("episodeNum", 0),
            episodeTitle = obj.optString("episodeTitle", ""),
            positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
            durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
            hasNext = obj.optBoolean("hasNext", false),
            poster = obj.optString("poster", ""),
            backdrop = obj.optString("backdrop", ""),
            errorMessage = obj.optString("errorMessage", ""),
            maxHeight = obj.optInt("maxHeight", 0),
            audioTracks = parseTrackList(obj.optJSONArray("audioTracks")),
            subtitleTracks = parseTrackList(obj.optJSONArray("subtitleTracks")),
            activeSubtitleId = obj.optString("activeSubtitleId", ""),
            sessionId = sanitizeCastSessionId(obj.optString("sessionId", "")),
        )
    }
}

data class CastHistoryItem(
    val ott: Ott,
    val titleId: String,
    val title: String,
    val isSeries: Boolean,
    val poster: String,
    val backdrop: String,
    val lastContentId: String,
    val lastSeasonId: String,
    val lastSeasonNum: Int,
    val lastEpisodeNum: Int,
    val lastEpisodeTitle: String,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAt: Long,
    val nextContentId: String = "",
    val nextSeasonId: String = "",
    val nextSeasonNum: Int = 0,
    val nextEpisodeNum: Int = 0,
    val nextEpisodeTitle: String = "",
    val nextStillUrl: String = "",
    val seriesFinished: Boolean = false,
) {
    fun toWatchHistoryEntry(): WatchHistoryEntry = WatchHistoryEntry(
        ott = ott,
        titleId = titleId,
        title = title,
        isSeries = isSeries,
        poster = poster,
        backdrop = backdrop,
        lastContentId = lastContentId,
        lastSeasonId = lastSeasonId,
        lastSeasonNum = lastSeasonNum,
        lastEpisodeNum = lastEpisodeNum,
        lastEpisodeTitle = lastEpisodeTitle,
        positionMs = positionMs,
        durationMs = durationMs,
        updatedAt = updatedAt,
        nextContentId = nextContentId,
        nextSeasonId = nextSeasonId,
        nextSeasonNum = nextSeasonNum,
        nextEpisodeNum = nextEpisodeNum,
        nextEpisodeTitle = nextEpisodeTitle,
        nextStillUrl = nextStillUrl,
        seriesFinished = seriesFinished,
    )

    fun toJson(): JSONObject = JSONObject().apply {
        put("ott", ott.code)
        put("titleId", titleId)
        put("title", title)
        put("isSeries", isSeries)
        put("poster", poster)
        put("backdrop", backdrop)
        put("lastContentId", lastContentId)
        put("lastSeasonId", lastSeasonId)
        put("lastSeasonNum", lastSeasonNum)
        put("lastEpisodeNum", lastEpisodeNum)
        put("lastEpisodeTitle", lastEpisodeTitle)
        put("positionMs", positionMs)
        put("durationMs", durationMs)
        put("updatedAt", updatedAt)
        put("nextContentId", nextContentId)
        put("nextSeasonId", nextSeasonId)
        put("nextSeasonNum", nextSeasonNum)
        put("nextEpisodeNum", nextEpisodeNum)
        put("nextEpisodeTitle", nextEpisodeTitle)
        put("nextStillUrl", nextStillUrl)
        put("seriesFinished", seriesFinished)
    }

    companion object {
        fun fromWatchHistoryEntry(e: WatchHistoryEntry): CastHistoryItem = CastHistoryItem(
            ott = e.ott,
            titleId = e.titleId,
            title = e.title,
            isSeries = e.isSeries,
            poster = e.poster,
            backdrop = e.backdrop,
            lastContentId = e.lastContentId,
            lastSeasonId = e.lastSeasonId,
            lastSeasonNum = e.lastSeasonNum,
            lastEpisodeNum = e.lastEpisodeNum,
            lastEpisodeTitle = e.lastEpisodeTitle,
            positionMs = e.positionMs,
            durationMs = e.durationMs,
            updatedAt = e.updatedAt,
            nextContentId = e.nextContentId,
            nextSeasonId = e.nextSeasonId,
            nextSeasonNum = e.nextSeasonNum,
            nextEpisodeNum = e.nextEpisodeNum,
            nextEpisodeTitle = e.nextEpisodeTitle,
            nextStillUrl = e.nextStillUrl,
            seriesFinished = e.seriesFinished,
        )

        fun fromJson(obj: JSONObject): CastHistoryItem? {
            val titleId = obj.optString("titleId", "").trim()
            val lastContentId = obj.optString("lastContentId", "").trim()
            val updatedAt = obj.optLong("updatedAt", 0L)
            if (titleId.isBlank() || lastContentId.isBlank() || updatedAt <= 0L) return null
            return CastHistoryItem(
                ott = Ott.fromCode(obj.optString("ott", "nf")),
                titleId = titleId,
                title = obj.optString("title", ""),
                isSeries = obj.optBoolean("isSeries", false),
                poster = obj.optString("poster", ""),
                backdrop = obj.optString("backdrop", ""),
                lastContentId = lastContentId,
                lastSeasonId = obj.optString("lastSeasonId", ""),
                lastSeasonNum = obj.optInt("lastSeasonNum", 0),
                lastEpisodeNum = obj.optInt("lastEpisodeNum", 0),
                lastEpisodeTitle = obj.optString("lastEpisodeTitle", ""),
                positionMs = obj.optLong("positionMs", 0L).coerceAtLeast(0L),
                durationMs = obj.optLong("durationMs", 0L).coerceAtLeast(0L),
                updatedAt = updatedAt,
                nextContentId = obj.optString("nextContentId", ""),
                nextSeasonId = obj.optString("nextSeasonId", ""),
                nextSeasonNum = obj.optInt("nextSeasonNum", 0),
                nextEpisodeNum = obj.optInt("nextEpisodeNum", 0),
                nextEpisodeTitle = obj.optString("nextEpisodeTitle", ""),
                nextStillUrl = obj.optString("nextStillUrl", ""),
                seriesFinished = obj.optBoolean("seriesFinished", false),
            )
        }
    }
}
