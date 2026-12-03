package com.personal.mirror.cast

import android.content.Context
import android.os.Build
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.player.PlayRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import kotlin.math.abs

/**
 * Coordinates LAN Android TV discovery, PIN pairing, playback handoff, remote control,
 * watch-progress mirror sync, and OTP token/config synchronization from the mobile app.
 */
class MobileCastManager(
    context: Context,
    baseHttpClient: OkHttpClient,
    private val prefs: AppPrefs,
    private val local: LocalRepository? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanner = MobileNsdScanner(context)
    private val udpScanner = MobileUdpScanner()
    private val store = MobileTvStore(context)
    private val client = TvCastClient(baseHttpClient)

    private val _subnetDevices = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    private val _subnetScanProgress = MutableStateFlow<Float?>(null)
    val subnetScanProgress: StateFlow<Float?> = _subnetScanProgress.asStateFlow()

    private val _lastSubnetScanFound = MutableStateFlow<Int?>(null)
    val lastSubnetScanFound: StateFlow<Int?> = _lastSubnetScanFound.asStateFlow()

    private var subnetScanJob: Job? = null

    val discoveredTvs: StateFlow<List<DiscoveredTv>> = combine(
        scanner.devices,
        udpScanner.devices,
        _subnetDevices,
    ) { nsd, udp, subnet ->
        val byId = LinkedHashMap<String, DiscoveredTv>()
        val seenEndpoints = HashSet<String>()
        (nsd + udp + subnet).forEach { tv ->
            val endpointKey = "${tv.host}:${tv.port}"
            val idKey = tv.deviceId.ifBlank { endpointKey }
            if (!byId.containsKey(idKey) && seenEndpoints.add(endpointKey)) {
                byId[idKey] = tv
            }
        }
        byId.values.toList()
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    val isScanning: StateFlow<Boolean> = scanner.scanning
    val savedTvs: StateFlow<List<SavedTvDevice>> = store.savedDevices

    private val _activeTv = MutableStateFlow(store.currentActiveDevice())
    val activeTv: StateFlow<SavedTvDevice?> = _activeTv.asStateFlow()

    private val _tvStatus = MutableStateFlow(CastPlaybackStatus())
    val tvStatus: StateFlow<CastPlaybackStatus> = _tvStatus.asStateFlow()

    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private val _events = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var lastSyncedContentId: String = ""
    private var lastSyncedPosMs: Long = -1L
    private var lastSyncedAtMs: Long = 0L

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
        _lastSubnetScanFound.value = null
        scanner.start()
        udpScanner.start()
    }

    fun stopDiscovery() {
        scanner.stop()
        udpScanner.stop()
        stopSubnetScan()
    }

    fun startSubnetScan() {
        if (subnetScanJob?.isActive == true) return
        _subnetDevices.value = emptyList()
        _lastSubnetScanFound.value = null
        _subnetScanProgress.value = 0f
        subnetScanJob = scope.launch {
            val found = LinkedHashMap<String, DiscoveredTv>()
            try {
                LanSubnetScanner.scanLocalSubnet(
                    client = client,
                    onFound = { tv ->
                        synchronized(found) {
                            found[tv.deviceId] = tv
                            _subnetDevices.value = found.values.toList()
                        }
                    },
                    onProgress = { progress ->
                        _subnetScanProgress.value = progress
                    },
                )
                _lastSubnetScanFound.value = found.size
            } finally {
                _subnetScanProgress.value = null
            }
        }
    }

    fun stopSubnetScan() {
        subnetScanJob?.cancel()
        subnetScanJob = null
        _subnetScanProgress.value = null
    }

    fun selectSavedTv(device: SavedTvDevice) {
        val fresh = store.findByDeviceId(device.deviceId) ?: device
        store.setActiveDevice(fresh.deviceId)
        _activeTv.value = fresh
        scope.launch { refreshStatus() }
    }

    fun findSavedById(deviceId: String): SavedTvDevice? = store.findByDeviceId(deviceId)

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

    private fun handleAuthExpired(tv: SavedTvDevice) {
        forgetTv(tv.deviceId)
        _events.tryEmit("Pairing with ${tv.name} expired or was revoked — tap Cast to re-pair")
    }

    /**
     * Probes a TV at [host]:[port]. If its DHCP IP changed since last pairing, automatically
     * re-checks with the saved pairToken matched by `deviceId` and persists the new endpoint.
     */
    suspend fun probeTv(host: String, port: Int): Result<CastDeviceInfo> {
        val cleanHost = TvCastClient.formatHostForUrl(host).removePrefix("[").removeSuffix("]")
        val byEndpoint = savedTvs.value.firstOrNull { it.host == cleanHost && it.port == port }
        val first = client.fetchInfo(cleanHost, port, byEndpoint?.pairToken)
        val info = first.getOrNull() ?: return first

        if (!info.paired && info.deviceId.isNotBlank()) {
            val byId = store.findByDeviceId(info.deviceId)
            if (byId != null) {
                val recheck = client.fetchInfo(cleanHost, port, byId.pairToken)
                val verified = recheck.getOrNull()
                if (verified != null && verified.paired) {
                    store.updateEndpoint(info.deviceId, cleanHost, port, verified.deviceName)
                    if (_activeTv.value?.deviceId == info.deviceId) {
                        _activeTv.value = store.findByDeviceId(info.deviceId)
                    }
                    return Result.success(verified)
                }
            }
        } else if (info.paired && byEndpoint != null) {
            store.updateEndpoint(byEndpoint.deviceId, cleanHost, port, info.deviceName)
        }
        return first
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

    /**
     * Pairs (or reconnects an already-paired TV whose IP changed) using a QR / deep-link payload.
     * Tries every candidate host in [CastPairingPayload.hosts] in order so multi-homed TVs
     * (Ethernet + Wi-Fi) connect seamlessly.
     */
    suspend fun pairFromPayload(
        payload: CastPairingPayload,
        pinOverride: String? = null,
    ): Result<SavedTvDevice> {
        val pin = (pinOverride ?: payload.pin).filter { it.isDigit() }.take(4)
        var lastError: Throwable? = null

        for (rawHost in payload.hosts) {
            val host = rawHost.trim()
            if (host.isEmpty()) continue

            val probe = probeTv(host, payload.port)
            val info = probe.getOrNull()
            if (info == null) {
                lastError = probe.exceptionOrNull()
                continue
            }

            // Already paired with this exact TV? Reuse existing token & updated IP right away.
            if (info.paired && info.deviceId.isNotBlank()) {
                val existing = store.findByDeviceId(info.deviceId)
                if (existing != null) {
                    store.setActiveDevice(existing.deviceId)
                    _activeTv.value = existing
                    _reachable.value = true
                    val tok = prefs.currentToken()
                    if (tok.isNotBlank()) {
                        client.syncToken(existing.host, existing.port, existing.pairToken, tok, prefs.currentApiConfig())
                    }
                    refreshStatus()
                    return Result.success(existing)
                }
            }

            if (pin.length != 4) {
                return Result.failure(IllegalArgumentException("Enter the 4-digit PIN shown on ${info.deviceName}"))
            }

            // Reachable TV found — attempt pairing. If PIN is wrong/expired, fail fast instead of retrying other IPs.
            return pairTv(host, payload.port, pin)
        }

        val hint = "Could not reach ${payload.deviceName} at ${payload.primaryHost}:${payload.port}. Make sure phone & TV are on the same Wi-Fi."
        return Result.failure(IllegalStateException(lastError?.message?.takeIf { it.isNotBlank() }?.let { "$hint ($it)" } ?: hint))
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
                seasonId = req.seasonId,
                seasonNum = req.seasonNum,
                episodeNum = req.episodeNum,
                episodeTitle = req.episodeTitle,
                positionMs = req.startPositionMs,
                poster = req.poster.ifBlank { req.backdrop },
                backdrop = req.backdrop,
            )
            // Poll once shortly after play so TV's live status (or OTP/error state) reflects quickly.
            scope.launch {
                delay(900L)
                refreshStatus()
            }
        } else if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        }
        return res
    }

    suspend fun sendControl(
        action: CastControlAction,
        positionMs: Long = 0L,
        deltaMs: Long = 0L,
        value: String = "",
    ): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val res = client.sendControl(
            tv.host,
            tv.port,
            tv.pairToken,
            CastControlCommand(action, positionMs, deltaMs, value),
        )
        if (res.isSuccess) {
            applyOptimisticControl(action, positionMs, deltaMs, value)
            delay(250L)
            refreshStatus()
        } else if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        }
        return res
    }

    private fun applyOptimisticControl(
        action: CastControlAction,
        positionMs: Long,
        deltaMs: Long,
        value: String,
    ) {
        val cur = _tvStatus.value
        _tvStatus.value = when (action) {
            CastControlAction.PLAY -> cur.copy(state = CastPlaybackStatus.STATE_PLAYING)
            CastControlAction.PAUSE -> cur.copy(state = CastPlaybackStatus.STATE_PAUSED)
            CastControlAction.TOGGLE_PLAY_PAUSE -> cur.copy(
                state = if (cur.state == CastPlaybackStatus.STATE_PLAYING) {
                    CastPlaybackStatus.STATE_PAUSED
                } else {
                    CastPlaybackStatus.STATE_PLAYING
                },
            )
            CastControlAction.SEEK -> cur.copy(
                positionMs = positionMs.coerceIn(0L, cur.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE),
            )
            CastControlAction.SEEK_DELTA -> cur.copy(
                positionMs = (cur.positionMs + deltaMs).coerceIn(0L, cur.durationMs.takeIf { it > 0L } ?: Long.MAX_VALUE),
            )
            CastControlAction.STOP -> {
                mirrorTvProgressToLocal(cur, force = true)
                CastPlaybackStatus(state = CastPlaybackStatus.STATE_IDLE)
            }
            CastControlAction.SET_QUALITY -> cur.copy(maxHeight = value.toIntOrNull() ?: cur.maxHeight)
            CastControlAction.SET_SUBTITLE -> cur.copy(
                activeSubtitleId = if (value.equals("off", ignoreCase = true)) "" else value,
                subtitleTracks = cur.subtitleTracks.map { it.copy(selected = it.id == value) },
            )
            CastControlAction.SET_AUDIO -> cur.copy(
                audioTracks = cur.audioTracks.map { it.copy(selected = it.id == value) },
            )
            CastControlAction.NEXT -> cur.copy(state = CastPlaybackStatus.STATE_BUFFERING)
        }
    }

    suspend fun syncTokenToTv(): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val tok = prefs.currentToken()
        if (tok.isBlank()) {
            return Result.failure(IllegalStateException("Verify OTP on your phone first"))
        }
        val res = client.syncToken(tv.host, tv.port, tv.pairToken, tok, prefs.currentApiConfig())
        if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        }
        return res
    }

    /** Syncs current API config (and token if available) to the connected TV. */
    suspend fun syncApiConfigToTv(): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val res = client.syncToken(tv.host, tv.port, tv.pairToken, prefs.currentToken(), prefs.currentApiConfig())
        if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        }
        return res
    }

    suspend fun refreshStatus() {
        val tv = _activeTv.value ?: run {
            _reachable.value = false
            _tvStatus.value = CastPlaybackStatus()
            return
        }
        val previous = _tvStatus.value
        client.fetchStatus(tv.host, tv.port, tv.pairToken)
            .onSuccess { status ->
                _reachable.value = true
                _tvStatus.value = status
                if (status.isActive) {
                    mirrorTvProgressToLocal(status, force = false)
                } else if (previous.isActive && status.state == CastPlaybackStatus.STATE_IDLE) {
                    mirrorTvProgressToLocal(previous, force = true)
                }
            }
            .onFailure { err ->
                if (err is CastAuthException) {
                    handleAuthExpired(tv)
                } else {
                    _reachable.value = false
                }
            }
    }

    private fun mirrorTvProgressToLocal(status: CastPlaybackStatus, force: Boolean) {
        val repo = local ?: return
        if (status.titleId.isBlank() || status.contentId.isBlank() || status.ott.isBlank()) return
        if (status.durationMs <= 0L || status.positionMs <= 2_000L) return

        val now = System.currentTimeMillis()
        val sameContent = lastSyncedContentId == status.contentId
        if (!force && sameContent && (now - lastSyncedAtMs) < 10_000L && abs(status.positionMs - lastSyncedPosMs) < 8_000L) {
            return
        }
        lastSyncedContentId = status.contentId
        lastSyncedPosMs = status.positionMs
        lastSyncedAtMs = now

        repo.recordProgressAsync(
            ott = Ott.fromCode(status.ott),
            titleId = status.titleId,
            title = status.title.ifBlank { "Watched on TV" },
            isSeries = status.isSeries,
            poster = status.poster,
            backdrop = status.backdrop.ifBlank { status.poster },
            contentId = status.contentId,
            seasonId = status.seasonId,
            seasonNum = status.seasonNum,
            episodeNum = status.episodeNum,
            episodeTitle = status.episodeTitle,
            stillUrl = status.backdrop.ifBlank { status.poster },
            positionMs = status.positionMs,
            durationMs = status.durationMs,
        )
    }
}
