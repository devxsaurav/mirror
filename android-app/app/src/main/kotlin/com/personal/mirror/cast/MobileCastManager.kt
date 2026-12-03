package com.personal.mirror.cast

import android.content.Context
import android.os.Build
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.player.PlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * Coordinates LAN Android TV discovery, PIN pairing, playback handoff, remote control,
 * and OTP token synchronization from the mobile app.
 */
class MobileCastManager(
    context: Context,
    baseHttpClient: OkHttpClient,
    private val prefs: AppPrefs,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanner = MobileNsdScanner(context)
    private val store = MobileTvStore(context)
    private val client = TvCastClient(baseHttpClient)

    val discoveredTvs: StateFlow<List<DiscoveredTv>> = scanner.devices
    val isScanning: StateFlow<Boolean> = scanner.scanning
    val savedTvs: StateFlow<List<SavedTvDevice>> = store.savedDevices

    private val _activeTv = MutableStateFlow(store.currentActiveDevice())
    val activeTv: StateFlow<SavedTvDevice?> = _activeTv.asStateFlow()

    private val _tvStatus = MutableStateFlow(CastPlaybackStatus())
    val tvStatus: StateFlow<CastPlaybackStatus> = _tvStatus.asStateFlow()

    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    init {
        // Keep saved TV IP/port automatically fresh when NSD discovers a known TV whose DHCP IP changed.
        scope.launch {
            discoveredTvs.collect { list ->
                list.forEach { d ->
                    val saved = store.findByDeviceId(d.deviceId)
                    if (saved != null && (saved.host != d.host || saved.port != d.port || saved.name != d.name)) {
                        store.updateEndpoint(d.deviceId, d.host, d.port, d.name)
                        if (_activeTv.value?.deviceId == d.deviceId) {
                            _activeTv.value = store.findByDeviceId(d.deviceId)
                        }
                    }
                }
            }
        }
    }

    fun startDiscovery() {
        scanner.start()
    }

    fun stopDiscovery() {
        scanner.stop()
    }

    fun selectSavedTv(device: SavedTvDevice) {
        store.setActiveDevice(device.deviceId)
        _activeTv.value = device
        scope.launch { refreshStatus() }
    }

    fun disconnectTv() {
        store.setActiveDevice(null)
        _activeTv.value = null
        _reachable.value = false
        _tvStatus.value = CastPlaybackStatus()
    }

    fun forgetTv(deviceId: String) {
        store.forgetDevice(deviceId)
        if (_activeTv.value?.deviceId == deviceId) {
            _activeTv.value = null
            _reachable.value = false
            _tvStatus.value = CastPlaybackStatus()
        }
    }

    suspend fun probeTv(host: String, port: Int): Result<CastDeviceInfo> {
        val cleanHost = host.trim()
        val existing = savedTvs.value.firstOrNull { it.host == cleanHost && it.port == port }
        return client.fetchInfo(cleanHost, port, existing?.pairToken)
    }

    suspend fun pairTv(host: String, port: Int, pin: String): Result<SavedTvDevice> {
        val clientName = Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "Mirror Mobile"
        return client.pair(host.trim(), port, pin.trim(), clientName).map { pair ->
            val saved = SavedTvDevice(
                deviceId = pair.deviceId.ifBlank { "${host.trim()}:$port" },
                name = pair.deviceName.ifBlank { "Mirror TV" },
                host = host.trim(),
                port = port,
                pairToken = pair.token,
                lastUsedAt = System.currentTimeMillis(),
            )
            store.saveAndSelect(saved)
            _activeTv.value = saved
            _reachable.value = true

            // Automatically push mobile's active OTP token & API config right after pairing
            // so the TV is immediately ready to play without D-pad OTP typing!
            val tok = prefs.currentToken()
            if (tok.isNotBlank()) {
                client.syncToken(saved.host, saved.port, saved.pairToken, tok, prefs.currentApiConfig())
            }
            refreshStatus()
            saved
        }
    }

    suspend fun castPlay(req: PlayRequest): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val trackPrefs = prefs.currentTrackPrefs()
        val cmd = CastPlayCommand.fromPlayRequest(
            req = req,
            userToken = prefs.currentToken(),
            audioLang = trackPrefs.audioLang,
            subtitleLang = trackPrefs.subtitleLang,
            apiConfig = prefs.currentApiConfig(),
        )
        val res = client.sendPlay(tv.host, tv.port, tv.pairToken, cmd)
        if (res.isSuccess) {
            _reachable.value = true
            _tvStatus.value = CastPlaybackStatus(
                state = CastPlaybackStatus.STATE_BUFFERING,
                ott = req.ott.code,
                titleId = req.titleId,
                contentId = req.contentId,
                title = req.title,
                episodeLabel = if (req.isSeries && req.episodeNum > 0) {
                    "S${req.seasonNum} · E${req.episodeNum}"
                } else {
                    ""
                },
                isSeries = req.isSeries,
                positionMs = req.startPositionMs,
                poster = req.poster.ifBlank { req.backdrop },
            )
        } else if (res.exceptionOrNull() is CastAuthException) {
            forgetTv(tv.deviceId)
        }
        return res
    }

    suspend fun sendControl(
        action: CastControlAction,
        positionMs: Long = 0L,
        deltaMs: Long = 0L,
    ): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val res = client.sendControl(tv.host, tv.port, tv.pairToken, CastControlCommand(action, positionMs, deltaMs))
        if (res.isSuccess) {
            refreshStatus()
        } else if (res.exceptionOrNull() is CastAuthException) {
            forgetTv(tv.deviceId)
        }
        return res
    }

    suspend fun syncTokenToTv(): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val tok = prefs.currentToken()
        if (tok.isBlank()) {
            return Result.failure(IllegalStateException("Verify OTP on your phone first"))
        }
        val res = client.syncToken(tv.host, tv.port, tv.pairToken, tok, prefs.currentApiConfig())
        if (res.exceptionOrNull() is CastAuthException) {
            forgetTv(tv.deviceId)
        }
        return res
    }

    suspend fun refreshStatus() {
        val tv = _activeTv.value ?: run {
            _reachable.value = false
            _tvStatus.value = CastPlaybackStatus()
            return
        }
        client.fetchStatus(tv.host, tv.port, tv.pairToken)
            .onSuccess { status ->
                _reachable.value = true
                _tvStatus.value = status
            }
            .onFailure { err ->
                if (err is CastAuthException) {
                    forgetTv(tv.deviceId)
                } else {
                    _reachable.value = false
                }
            }
    }
}
