package com.personal.mirror.tv.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import com.personal.mirror.cast.CastControlCommand
import com.personal.mirror.cast.CastDeviceInfo
import com.personal.mirror.cast.CastHistoryItem
import com.personal.mirror.cast.CastPlayCommand
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.cast.CastProtocol
import com.personal.mirror.cast.CastTokenSyncRequest
import com.personal.mirror.cast.PairedMobileClient
import com.personal.mirror.cast.TvCastCommandHandler
import com.personal.mirror.cast.TvCastServer
import com.personal.mirror.cast.TvNsdAdvertiser
import com.personal.mirror.cast.TvPairingStore
import com.personal.mirror.cast.TvUdpDiscoveryResponder
import com.personal.mirror.data.api.ApiConfig
import com.personal.mirror.data.local.AppPrefs
import com.personal.mirror.tv.BuildConfig
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates the TV's LAN HTTP receiver, NSD mDNS advertisement, PIN pairing store,
 * and playback/control command dispatch to TV activities.
 */
class TvCastController(
    context: Context,
    private val prefs: AppPrefs,
    private val appVersion: String,
    private val historyProvider: () -> List<CastHistoryItem> = { emptyList() },
    private val onApiConfigChanged: () -> Unit = {},
) {
    private val appContext = context.applicationContext
    val store = TvPairingStore(appContext)
    private val advertiser = TvNsdAdvertiser(appContext)
    private val udpResponder = TvUdpDiscoveryResponder(
        infoProvider = { Triple(store.deviceId, store.currentDeviceName(), _boundPort.value) },
    )
    private val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null
    private val connectivityManager =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val foregroundActivities = AtomicInteger(0)

    @Volatile
    var isPlayerForeground: Boolean = false

    fun onActivityStarted() {
        foregroundActivities.incrementAndGet()
    }

    fun onActivityStopped() {
        foregroundActivities.updateAndGet { cur -> (cur - 1).coerceAtLeast(0) }
    }

    private val _playbackStatus = MutableStateFlow(CastPlaybackStatus())
    val playbackStatus: StateFlow<CastPlaybackStatus> = _playbackStatus.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    private val _boundPort = MutableStateFlow(0)
    val boundPort: StateFlow<Int> = _boundPort.asStateFlow()

    private val _currentPin = MutableStateFlow("")
    val currentPin: StateFlow<String> = _currentPin.asStateFlow()

    private val _lanAddresses = MutableStateFlow<List<String>>(emptyList())
    val lanAddresses: StateFlow<List<String>> = _lanAddresses.asStateFlow()

    private val _incomingPlay = MutableSharedFlow<CastPlayCommand>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val incomingPlay: SharedFlow<CastPlayCommand> = _incomingPlay.asSharedFlow()

    private val _incomingControl = MutableSharedFlow<CastControlCommand>(
        replay = 0,
        extraBufferCapacity = 8,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val incomingControl: SharedFlow<CastControlCommand> = _incomingControl.asSharedFlow()

    private val _notifications = MutableSharedFlow<String>(
        replay = 0,
        extraBufferCapacity = 4,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    val notifications: SharedFlow<String> = _notifications.asSharedFlow()

    val deviceName: StateFlow<String> = store.deviceName
    val receiverEnabled: StateFlow<Boolean> = store.receiverEnabled
    val pairedClients: StateFlow<List<PairedMobileClient>> = store.pairedClients

    private val handler = object : TvCastCommandHandler {
        override fun currentDeviceInfo(isAuthorized: Boolean): CastDeviceInfo = CastDeviceInfo(
            deviceId = store.deviceId,
            deviceName = store.currentDeviceName(),
            appVersion = appVersion,
            protocolVersion = CastProtocol.PROTOCOL_VERSION,
            requiresPairing = true,
            paired = isAuthorized,
        )

        override fun currentStatus(): CastPlaybackStatus = _playbackStatus.value

        override fun currentHistory(): List<CastHistoryItem> = historyProvider()

        override fun isTokenValid(token: String): Boolean = store.isTokenValid(token)

        override fun registerPairedClient(clientName: String, token: String) {
            store.addClient(clientName, token)
            _currentPin.value = server.currentPin
            _notifications.tryEmit("Paired with $clientName")
        }

        override fun canAcceptPlay(): String? {
            return if (foregroundActivities.get() <= 0) {
                "Open Mirror TV on your TV screen first"
            } else {
                null
            }
        }

        override fun canAcceptControl(): String? {
            return if (foregroundActivities.get() <= 0 || !isPlayerForeground) {
                "Mirror TV player is not active on screen"
            } else {
                null
            }
        }

        override fun onPlay(command: CastPlayCommand) {
            // Apply upstream config & OTP token from phone so TV can start immediately
            // even when TV's previous token expired or is empty.
            // Note: command.audioLang / subtitleLang are forwarded as session-only overrides
            // via command.toPlayRequest() so casting never mutates TV's persistent Settings.
            command.apiConfig?.let { incomingCfg ->
                if (isValidApiConfig(incomingCfg) && incomingCfg != prefs.currentApiConfig()) {
                    prefs.updateApiConfig(incomingCfg)
                    onApiConfigChanged()
                }
            }
            if (command.userToken.isNotBlank() && command.userToken != prefs.currentToken()) {
                prefs.saveToken(command.userToken)
            }
            if (prefs.currentToken().isBlank()) {
                _playbackStatus.value = CastPlaybackStatus(
                    state = CastPlaybackStatus.STATE_OTP_REQUIRED,
                    ott = command.ott.code,
                    titleId = command.titleId,
                    contentId = command.contentId,
                    title = command.title,
                    isSeries = command.isSeries,
                    poster = command.poster.ifBlank { command.backdrop },
                    backdrop = command.backdrop,
                    errorMessage = "TV needs sign-in — sign in on your paired device or enter OTP on TV.",
                )
            }
            _incomingPlay.tryEmit(command)
        }

        override fun onControl(command: CastControlCommand) {
            _incomingControl.tryEmit(command)
        }

        override fun onSyncToken(request: CastTokenSyncRequest) {
            var changed = false
            request.apiConfig?.let { incomingCfg ->
                if (isValidApiConfig(incomingCfg) && incomingCfg != prefs.currentApiConfig()) {
                    prefs.updateApiConfig(incomingCfg)
                    onApiConfigChanged()
                    changed = true
                }
            }
            if (request.userToken.isNotBlank()) {
                val tokenChanged = request.userToken != prefs.currentToken()
                if (tokenChanged) {
                    prefs.saveToken(request.userToken)
                    changed = true
                }
                if (tokenChanged && _playbackStatus.value.state == CastPlaybackStatus.STATE_OTP_REQUIRED) {
                    _playbackStatus.value = CastPlaybackStatus(state = CastPlaybackStatus.STATE_IDLE)
                    changed = true
                }
            }
            if (changed) {
                _notifications.tryEmit("Session synced")
            }
        }
    }

    private val server: TvCastServer = TvCastServer(handler = handler, preferredPort = CastProtocol.DEFAULT_PORT)

    fun startIfEnabled() {
        if (store.isReceiverEnabled()) {
            start()
        }
    }

    @Synchronized
    fun start() {
        val port = runCatching { server.start() }.getOrElse { return }
        acquireMulticastLock()
        _boundPort.value = port
        _currentPin.value = server.currentPin
        _isRunning.value = true
        refreshLanAddresses()
        advertiser.start(store.deviceId, store.currentDeviceName(), port, force = true)
        udpResponder.start()
        registerNetworkCallback()
    }

    @Synchronized
    fun stop() {
        unregisterNetworkCallback()
        udpResponder.stop()
        advertiser.stop()
        server.stop()
        releaseMulticastLock()
        _isRunning.value = false
        _boundPort.value = 0
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("mirror_tv_cast")?.apply {
                    setReferenceCounted(false)
                }
            }
            if (multicastLock?.isHeld == false) {
                multicastLock?.acquire()
            }
        }
    }

    private fun releaseMulticastLock() {
        runCatching {
            if (multicastLock?.isHeld == true) {
                multicastLock?.release()
            }
        }
    }

    private fun registerNetworkCallback() {
        val cm = connectivityManager ?: return
        if (networkCallback != null) return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                reAdvertiseOnNetworkChange()
            }

            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                reAdvertiseOnNetworkChange()
            }

            override fun onLost(network: Network) {
                refreshLanAddresses()
            }
        }
        val req = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        runCatching {
            cm.registerNetworkCallback(req, cb)
            networkCallback = cb
        }
    }

    private fun unregisterNetworkCallback() {
        val cm = connectivityManager ?: return
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching { cm.unregisterNetworkCallback(cb) }
    }

    @Synchronized
    private fun reAdvertiseOnNetworkChange() {
        if (!_isRunning.value) return
        val port = _boundPort.value
        if (port <= 0) return
        val previous = _lanAddresses.value
        val updated = resolveLanAddresses()
        _lanAddresses.value = updated
        if (!udpResponder.isRunning) {
            udpResponder.start()
        }
        // Only tear down and re-register NSD when LAN IPv4 addresses actually changed,
        // avoiding mDNS churn & "(2)" service suffix collisions on periodic IPv6 RA / DNS events.
        if (updated != previous && updated.isNotEmpty()) {
            advertiser.start(store.deviceId, store.currentDeviceName(), port, force = true)
        }
    }

    fun setReceiverEnabled(enabled: Boolean) {
        store.setReceiverEnabled(enabled)
        if (enabled) start() else stop()
    }

    fun renameDevice(name: String) {
        store.setDeviceName(name)
        if (_isRunning.value && _boundPort.value > 0) {
            advertiser.start(store.deviceId, store.currentDeviceName(), _boundPort.value, force = true)
        }
    }

    fun regeneratePin() {
        _currentPin.value = server.regeneratePin()
    }

    fun refreshLanAddresses() {
        _lanAddresses.value = resolveLanAddresses()
    }

    private fun resolveLanAddresses(): List<String> {
        val local = TvCastServer.localIpv4Addresses()
        if (!BuildConfig.DEBUG) return local
        val override = readDebugLanHostOverride()
        return if (override.isNotEmpty()) (listOf(override) + local).distinct() else local
    }

    private fun readDebugLanHostOverride(): String = runCatching {
        val proc = ProcessBuilder("getprop", "debug.mirror.lan_host")
            .redirectErrorStream(true)
            .start()
        val out = proc.inputStream.bufferedReader().use { it.readText() }.trim()
        proc.waitFor()
        out
    }.getOrDefault("")

    fun revokeClient(token: String) {
        store.revokeClient(token)
    }

    fun revokeAllClients() {
        store.revokeAll()
    }

    fun updatePlaybackStatus(status: CastPlaybackStatus) {
        _playbackStatus.value = status
    }

    fun clearPlaybackStatus() {
        _playbackStatus.value = CastPlaybackStatus(state = CastPlaybackStatus.STATE_IDLE)
    }

    companion object {
        internal fun isValidApiConfig(cfg: ApiConfig): Boolean {
            val baseOk = cfg.baseUrl.startsWith("https://", ignoreCase = true) ||
                cfg.baseUrl.startsWith("http://", ignoreCase = true)
            val refOk = cfg.streamReferer.isBlank() ||
                cfg.streamReferer.startsWith("https://", ignoreCase = true) ||
                cfg.streamReferer.startsWith("http://", ignoreCase = true)
            return baseOk && refOk
        }
    }
}
