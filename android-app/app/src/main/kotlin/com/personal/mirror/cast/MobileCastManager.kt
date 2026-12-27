package com.personal.mirror.cast

import android.content.Context
import android.os.Build
import com.personal.mirror.data.api.Ott
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.data.local.LocalRepository
import com.personal.mirror.data.local.ProfileSession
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
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

enum class TvTokenSyncState {
    IDLE,
    AUTO_SYNCING,
    NEEDS_PHONE_OTP,
}

/**
 * Coordinates LAN Android TV discovery, PIN pairing, playback handoff, remote control,
 * watch-progress mirror sync, and automatic OTP token/config synchronization from the mobile app.
 */
class MobileCastManager(
    context: Context,
    baseHttpClient: OkHttpClient,
    private val prefs: AppPrefs,
    private val local: LocalRepository? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val scanner = MobileNsdScanner(context)
    private val udpScanner = MobileUdpScanner(context)
    private val store = MobileTvStore(context)
    private val client = TvCastClient(baseHttpClient)
    private val castPrefs = context.getSharedPreferences("mirror_cast_session", Context.MODE_PRIVATE)
    private data class Binding(
        val sessionId: String,
        val profileId: String,
        val owner: ProfileSession?,
    )

    private val binding = MutableStateFlow(Binding(
        castPrefs.getString(KEY_SESSION, "").orEmpty(),
        castPrefs.getString(KEY_PROFILE, "").orEmpty(),
        null,
    ))
    @Volatile private var ownedContentId = ""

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

    val isScanning: StateFlow<Boolean> = combine(
        scanner.scanning,
        udpScanner.isScanning,
    ) { nsd, udp -> nsd || udp }.stateIn(scope, SharingStarted.Eagerly, false)

    val savedTvs: StateFlow<List<SavedTvDevice>> = store.savedDevices

    private val _activeTv = MutableStateFlow(store.currentActiveDevice())
    val activeTv: StateFlow<SavedTvDevice?> = _activeTv.asStateFlow()

    private val _tvStatus = MutableStateFlow(CastPlaybackStatus())
    /** Title and artwork are withheld from anyone but the profile that started the playback. */
    val tvStatus: StateFlow<CastPlaybackStatus> = if (local == null) {
        _tvStatus.asStateFlow()
    } else {
        combine(_tvStatus, local.session, binding) { status, session, cast ->
            status.visibleTo(session?.profileId, cast.profileId, cast.sessionId)
        }.stateIn(scope, SharingStarted.Eagerly, CastPlaybackStatus())
    }

    private val _reachable = MutableStateFlow(false)
    val reachable: StateFlow<Boolean> = _reachable.asStateFlow()

    private val _remoteSheetActive = MutableStateFlow(false)
    val isRemoteSheetActive: StateFlow<Boolean> = _remoteSheetActive.asStateFlow()

    private val _tokenSyncState = MutableStateFlow(TvTokenSyncState.IDLE)
    val tokenSyncState: StateFlow<TvTokenSyncState> = _tokenSyncState.asStateFlow()

    private val _events = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val events: SharedFlow<String> = _events.asSharedFlow()

    private var lastSyncedContentId: String = ""
    private var lastSyncedPosMs: Long = -1L
    private var lastSyncedAtMs: Long = 0L
    private var consecutiveFailures: Int = 0
    private var lastAutoHealAtMs: Long = 0L
    private val syncedTokensByDevice = ConcurrentHashMap<String, String>()
    private val autoOtpAttemptedTokenByDevice = ConcurrentHashMap<String, String>()
    private var autoSyncJob: Job? = null

    fun setRemoteSheetActive(active: Boolean) {
        _remoteSheetActive.value = active
    }

    fun clearErrorStatus() {
        if (_tvStatus.value.isError) {
            _tvStatus.value = CastPlaybackStatus(state = CastPlaybackStatus.STATE_IDLE)
            _tokenSyncState.value = TvTokenSyncState.IDLE
        }
    }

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
        _tokenSyncState.value = TvTokenSyncState.IDLE
        consecutiveFailures = 0
        scope.launch { refreshStatus() }
    }

    fun findSavedById(deviceId: String): SavedTvDevice? = store.findByDeviceId(deviceId)

    fun disconnectTv() {
        store.setActiveDevice(null)
        _activeTv.value = null
        _reachable.value = false
        _tvStatus.value = CastPlaybackStatus()
        _tokenSyncState.value = TvTokenSyncState.IDLE
        autoSyncJob?.cancel()
        consecutiveFailures = 0
    }

    fun forgetTv(deviceId: String) {
        store.forgetDevice(deviceId)
        syncedTokensByDevice.remove(deviceId)
        autoOtpAttemptedTokenByDevice.remove(deviceId)
        if (_activeTv.value?.deviceId == deviceId) {
            _activeTv.value = null
            _reachable.value = false
            _tvStatus.value = CastPlaybackStatus()
            _tokenSyncState.value = TvTokenSyncState.IDLE
            autoSyncJob?.cancel()
            consecutiveFailures = 0
        }
    }

    private fun handleAuthExpired(tv: SavedTvDevice) {
        forgetTv(tv.deviceId)
        _events.tryEmit("Pairing with ${tv.name} expired or was revoked — tap Cast to re-pair")
    }

    /**
     * Probes a TV at [host]:[port]. Supports `ip:port` input as well as raw IPv4/IPv6.
     * If the TV's DHCP IP changed since last pairing, automatically re-checks with the saved
     * pairToken matched by `deviceId` and persists the new endpoint.
     */
    suspend fun probeTv(host: String, port: Int): Result<CastDeviceInfo> {
        val (cleanHost, resolvedPort) = TvCastClient.parseHostAndPort(host, port)
            ?: return Result.failure(IllegalArgumentException("Enter a valid TV IP address and port (1–65535)"))
        val byEndpoint = savedTvs.value.firstOrNull { it.host == cleanHost && it.port == resolvedPort }
        val first = client.fetchInfo(cleanHost, resolvedPort, byEndpoint?.pairToken)
        val info = first.getOrNull() ?: return first

        if (!info.paired && info.deviceId.isNotBlank()) {
            val byId = store.findByDeviceId(info.deviceId)
            if (byId != null) {
                val recheck = client.fetchInfo(cleanHost, resolvedPort, byId.pairToken)
                val verified = recheck.getOrNull()
                if (verified != null && verified.paired) {
                    store.updateEndpoint(info.deviceId, cleanHost, resolvedPort, verified.deviceName)
                    if (_activeTv.value?.deviceId == info.deviceId) {
                        _activeTv.value = store.findByDeviceId(info.deviceId)
                    }
                    return Result.success(verified)
                }
            }
        } else if (info.paired && byEndpoint != null) {
            store.updateEndpoint(byEndpoint.deviceId, cleanHost, resolvedPort, info.deviceName)
        }
        return first
    }

    suspend fun pairTv(host: String, port: Int, pin: String): Result<SavedTvDevice> {
        val (cleanHost, resolvedPort) = TvCastClient.parseHostAndPort(host, port)
            ?: return Result.failure(IllegalArgumentException("Enter a valid TV IP address and port (1–65535)"))
        val clientName = Build.MODEL?.trim()?.takeIf { it.isNotEmpty() } ?: "Mirror Mobile"
        return client.pair(cleanHost, resolvedPort, pin.trim(), clientName).map { pair ->
            val saved = SavedTvDevice(
                deviceId = pair.deviceId.ifBlank { "$cleanHost:$resolvedPort" },
                name = pair.deviceName.ifBlank { "Mirror TV" },
                host = cleanHost,
                port = resolvedPort,
                pairToken = pair.token,
                lastUsedAt = System.currentTimeMillis(),
            )
            store.saveAndSelect(saved)
            _activeTv.value = saved
            _reachable.value = true
            consecutiveFailures = 0

            // Automatically push mobile's active OTP token & API config right after pairing
            // so the TV is immediately ready to play without D-pad OTP typing!
            val tok = prefs.currentToken()
            autoOtpAttemptedTokenByDevice.remove(saved.deviceId)
            if (tok.isNotBlank()) {
                val synced = client.syncToken(saved.host, saved.port, saved.pairToken, tok, prefs.currentApiConfig())
                if (synced.isSuccess) {
                    syncedTokensByDevice[saved.deviceId] = tok
                }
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
                    autoOtpAttemptedTokenByDevice.remove(existing.deviceId)
                    if (tok.isNotBlank()) {
                        val synced = client.syncToken(existing.host, existing.port, existing.pairToken, tok, prefs.currentApiConfig())
                        if (synced.isSuccess) {
                            syncedTokensByDevice[existing.deviceId] = tok
                        }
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
        val owner = local?.captureOwner()
        if (local != null && (owner == null || !local.isCurrent(owner))) {
            return Result.failure(IllegalStateException("Choose a profile before casting."))
        }
        val res = client.sendPlay(tv.host, tv.port, tv.pairToken, cmd)
        if (res.isSuccess) {
            // The mapping from playback to viewer stays on this phone.
            val cast = Binding(cmd.sessionId, owner?.profileId.orEmpty(), owner)
            binding.value = cast
            ownedContentId = req.contentId
            castPrefs.edit()
                .putString(KEY_SESSION, cast.sessionId)
                .putString(KEY_PROFILE, cast.profileId)
                .apply()
            _reachable.value = true
            _tvStatus.value = CastPlaybackStatus(
                sessionId = cmd.sessionId,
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
        val previous = _tvStatus.value
        // Apply optimistic state immediately before the HTTP round-trip so the seek slider
        // and play/pause controls never rubber-band while awaiting LAN response.
        applyOptimisticControl(action, positionMs, deltaMs, value)
        val res = client.sendControl(
            tv.host,
            tv.port,
            tv.pairToken,
            CastControlCommand(action, positionMs, deltaMs, value),
        )
        if (res.isSuccess) {
            delay(250L)
            refreshStatus()
        } else {
            _tvStatus.value = previous
            if (res.exceptionOrNull() is CastAuthException) {
                handleAuthExpired(tv)
            }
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
            _tokenSyncState.value = TvTokenSyncState.NEEDS_PHONE_OTP
            return Result.failure(IllegalStateException("Verify playback on your phone first"))
        }
        _tokenSyncState.value = TvTokenSyncState.AUTO_SYNCING
        val res = client.syncToken(tv.host, tv.port, tv.pairToken, tok, prefs.currentApiConfig())
        if (res.isSuccess) {
            syncedTokensByDevice[tv.deviceId] = tok
            autoOtpAttemptedTokenByDevice.remove(tv.deviceId)
            _tokenSyncState.value = TvTokenSyncState.IDLE
        } else if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        } else {
            _tokenSyncState.value = if (_tvStatus.value.state == CastPlaybackStatus.STATE_OTP_REQUIRED) {
                TvTokenSyncState.NEEDS_PHONE_OTP
            } else {
                TvTokenSyncState.IDLE
            }
        }
        return res
    }

    /**
     * Called immediately after the user signs in (completes OTP) on mobile.
     * Silently pushes the fresh session token to the active TV and refreshes status so TV
     * playback auto-recovers with zero extra taps.
     */
    fun onMobileTokenUpdated() {
        val tv = _activeTv.value ?: return
        val tok = prefs.currentToken()
        if (tok.isBlank()) return
        autoOtpAttemptedTokenByDevice.remove(tv.deviceId)
        autoSyncJob?.cancel()
        autoSyncJob = scope.launch {
            _tokenSyncState.value = TvTokenSyncState.AUTO_SYNCING
            val res = client.syncToken(tv.host, tv.port, tv.pairToken, tok, prefs.currentApiConfig())
            if (res.isSuccess) {
                syncedTokensByDevice[tv.deviceId] = tok
                delay(450L)
                refreshStatus()
            } else if (res.exceptionOrNull() is CastAuthException) {
                handleAuthExpired(tv)
            }
            if (_tokenSyncState.value == TvTokenSyncState.AUTO_SYNCING) {
                _tokenSyncState.value = TvTokenSyncState.IDLE
            }
        }
    }

    /** Syncs current API config (and token if available) to the connected TV. */
    suspend fun syncApiConfigToTv(): Result<Unit> {
        val tv = _activeTv.value ?: return Result.failure(IllegalStateException("No TV connected"))
        val tok = prefs.currentToken()
        val res = client.syncToken(tv.host, tv.port, tv.pairToken, tok, prefs.currentApiConfig())
        if (res.isSuccess && tok.isNotBlank()) {
            syncedTokensByDevice[tv.deviceId] = tok
        } else if (res.exceptionOrNull() is CastAuthException) {
            handleAuthExpired(tv)
        }
        return res
    }

    suspend fun refreshStatus() {
        val tv = _activeTv.value ?: run {
            _reachable.value = false
            _tvStatus.value = CastPlaybackStatus()
            consecutiveFailures = 0
            return
        }
        val wasReachable = _reachable.value
        val previous = _tvStatus.value
        client.fetchStatus(tv.host, tv.port, tv.pairToken)
            .onSuccess { status ->
                consecutiveFailures = 0
                _reachable.value = true
                _tvStatus.value = status

                // Flush previous episode progress if TV auto-advanced to a different episode or stopped.
                if (previous.isActive &&
                    previous.contentId.isNotBlank() &&
                    (status.state == CastPlaybackStatus.STATE_IDLE || status.contentId != previous.contentId)
                ) {
                    mirrorTvProgressToLocal(previous, force = true)
                }
                if (status.isActive) {
                    mirrorTvProgressToLocal(status, force = false)
                }

                // Automatic, frictionless session token syncing:
                // 1) If TV requests OTP, silently push phone's current token once before ever asking the user.
                // 2) On connect/reconnect or whenever phone has a newer token, proactively sync it silently.
                handleAutomaticTokenSync(tv, status, justConnected = !wasReachable)
            }
            .onFailure { err ->
                if (err is CastAuthException) {
                    handleAuthExpired(tv)
                } else {
                    consecutiveFailures++
                    _reachable.value = false
                    // Auto-heal DHCP IP changes silently after 2 consecutive failures via 1-shot UDP probe.
                    val now = System.currentTimeMillis()
                    if (consecutiveFailures == 2 && (now - lastAutoHealAtMs) > 20_000L) {
                        lastAutoHealAtMs = now
                        scope.launch { tryAutoHealActiveTvIp(tv) }
                    }
                    // Clear stale active playback bar after 3 unreachable polls so CastMiniBar never freezes.
                    if (consecutiveFailures >= 3 && previous.isActive) {
                        mirrorTvProgressToLocal(previous, force = true)
                        _tvStatus.value = CastPlaybackStatus(state = CastPlaybackStatus.STATE_IDLE)
                    }
                }
            }
    }

    private fun handleAutomaticTokenSync(
        tv: SavedTvDevice,
        status: CastPlaybackStatus,
        justConnected: Boolean,
    ) {
        val currentToken = prefs.currentToken()
        if (status.state == CastPlaybackStatus.STATE_OTP_REQUIRED) {
            if (currentToken.isBlank()) {
                _tokenSyncState.value = TvTokenSyncState.NEEDS_PHONE_OTP
                return
            }
            if (autoOtpAttemptedTokenByDevice[tv.deviceId] == currentToken) {
                // We already pushed this exact token and TV still needs OTP -> phone's token is also expired.
                if (autoSyncJob?.isActive != true) {
                    _tokenSyncState.value = TvTokenSyncState.NEEDS_PHONE_OTP
                }
                return
            }
            // Attempt automatic silent recovery once with mobile's current token.
            autoOtpAttemptedTokenByDevice[tv.deviceId] = currentToken
            _tokenSyncState.value = TvTokenSyncState.AUTO_SYNCING
            autoSyncJob?.cancel()
            autoSyncJob = scope.launch {
                val res = client.syncToken(tv.host, tv.port, tv.pairToken, currentToken, prefs.currentApiConfig())
                if (res.isSuccess) {
                    syncedTokensByDevice[tv.deviceId] = currentToken
                    delay(600L)
                    refreshStatus()
                } else if (res.exceptionOrNull() is CastAuthException) {
                    handleAuthExpired(tv)
                } else {
                    _tokenSyncState.value = TvTokenSyncState.NEEDS_PHONE_OTP
                }
            }
            return
        }

        // TV is healthy (not requesting OTP) — clear any OTP banner & proactively sync if phone token is newer.
        if (_tokenSyncState.value != TvTokenSyncState.IDLE && autoSyncJob?.isActive != true) {
            _tokenSyncState.value = TvTokenSyncState.IDLE
        }
        if (currentToken.isNotBlank() && (justConnected || syncedTokensByDevice[tv.deviceId] != currentToken)) {
            if (autoSyncJob?.isActive != true) {
                autoSyncJob = scope.launch {
                    val res = client.syncToken(tv.host, tv.port, tv.pairToken, currentToken, prefs.currentApiConfig())
                    if (res.isSuccess) {
                        syncedTokensByDevice[tv.deviceId] = currentToken
                    } else if (res.exceptionOrNull() is CastAuthException) {
                        handleAuthExpired(tv)
                    }
                }
            }
        }
    }

    private suspend fun tryAutoHealActiveTvIp(tv: SavedTvDevice) {
        val found = udpScanner.probeOnce(timeoutMs = 1_100L)
        val match = found.firstOrNull { it.deviceId == tv.deviceId } ?: return
        if (match.host != tv.host || match.port != tv.port || match.name != tv.name) {
            store.updateEndpoint(tv.deviceId, match.host, match.port, match.name)
            if (_activeTv.value?.deviceId == tv.deviceId) {
                _activeTv.value = store.findByDeviceId(tv.deviceId)
                refreshStatus()
            }
        }
    }

    private fun mirrorTvProgressToLocal(status: CastPlaybackStatus, force: Boolean) {
        val repo = local ?: return
        val cast = binding.value
        if (!status.reportsSession(cast.sessionId)) {
            if (status.sessionId.isBlank() && ownedContentId.isNotBlank() && status.contentId == ownedContentId) {
                ownedContentId = ""
                _events.tryEmit("This TV can't report which playback it's showing, so progress isn't saved on this phone.")
            }
            return
        }
        // After a restart only the same profile, unlocked again, can still receive this progress.
        val owner = cast.owner
            ?: repo.captureOwner().takeIf { it.profileId == cast.profileId && repo.isCurrent(it) }
            ?: return
        if (status.titleId.isBlank() || status.contentId.isBlank() || status.ott.isBlank()) return
        if (status.durationMs <= 0L || status.positionMs <= 2_000L) return

        val now = System.currentTimeMillis()
        val key = status.sessionId + ":" + status.contentId
        val sameContent = lastSyncedContentId == key
        if (!force && sameContent && (now - lastSyncedAtMs) < 10_000L && abs(status.positionMs - lastSyncedPosMs) < 8_000L) {
            return
        }
        lastSyncedContentId = key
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
            owner = owner,
        )
    }

    private companion object {
        const val KEY_SESSION = "session_id"
        const val KEY_PROFILE = "profile_id"
    }
}

/** Keep transport controls usable without exposing another viewer's metadata. */
internal fun CastPlaybackStatus.visibleTo(viewer: String?, owner: String, playback: String): CastPlaybackStatus {
    if (owner.isNotBlank() && viewer == owner && reportsSession(playback)) return this
    return CastPlaybackStatus(
        state = state,
        title = if (isActive) "Playing on TV" else "",
        positionMs = positionMs,
        durationMs = durationMs,
    )
}
