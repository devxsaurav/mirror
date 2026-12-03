package com.personal.mirror.tv.remote

import android.content.Context
import com.personal.mirror.cast.CastControlCommand
import com.personal.mirror.cast.CastDeviceInfo
import com.personal.mirror.cast.CastPlayCommand
import com.personal.mirror.cast.CastPlaybackStatus
import com.personal.mirror.cast.CastProtocol
import com.personal.mirror.cast.CastTokenSyncRequest
import com.personal.mirror.cast.PairedMobileClient
import com.personal.mirror.cast.TvCastCommandHandler
import com.personal.mirror.cast.TvCastServer
import com.personal.mirror.cast.TvNsdAdvertiser
import com.personal.mirror.cast.TvPairingStore
import com.personal.mirror.data.local.AppPrefs
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Coordinates the TV's LAN HTTP receiver, NSD mDNS advertisement, PIN pairing store,
 * and playback/control command dispatch to TV activities.
 */
class TvCastController(
    context: Context,
    private val prefs: AppPrefs,
    private val appVersion: String,
) {
    val store = TvPairingStore(context)
    private val advertiser = TvNsdAdvertiser(context)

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

        override fun isTokenValid(token: String): Boolean = store.isTokenValid(token)

        override fun registerPairedClient(clientName: String, token: String) {
            store.addClient(clientName, token)
            _currentPin.value = server.currentPin
            _notifications.tryEmit("Paired with $clientName")
        }

        override fun onPlay(command: CastPlayCommand) {
            // Apply upstream config & OTP token from phone if provided so TV can start immediately
            // without forcing D-pad OTP entry.
            command.apiConfig?.let { prefs.updateApiConfig(it) }
            if (command.userToken.isNotBlank() && prefs.currentToken().isBlank()) {
                prefs.saveToken(command.userToken)
            }
            if (command.audioLang.isNotBlank() || command.subtitleLang.isNotBlank()) {
                prefs.updateTrackPrefs { cur ->
                    cur.copy(
                        audioLang = command.audioLang.ifBlank { cur.audioLang },
                        subtitleLang = command.subtitleLang.ifBlank { cur.subtitleLang },
                    )
                }
            }
            _incomingPlay.tryEmit(command)
        }

        override fun onControl(command: CastControlCommand) {
            _incomingControl.tryEmit(command)
        }

        override fun onSyncToken(request: CastTokenSyncRequest) {
            request.apiConfig?.let { prefs.updateApiConfig(it) }
            if (request.userToken.isNotBlank()) {
                prefs.saveToken(request.userToken)
            }
            _notifications.tryEmit("Login token synced from phone")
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
        _boundPort.value = port
        _currentPin.value = server.currentPin
        _isRunning.value = true
        refreshLanAddresses()
        advertiser.start(store.deviceId, store.currentDeviceName(), port)
    }

    @Synchronized
    fun stop() {
        advertiser.stop()
        server.stop()
        _isRunning.value = false
        _boundPort.value = 0
    }

    fun setReceiverEnabled(enabled: Boolean) {
        store.setReceiverEnabled(enabled)
        if (enabled) start() else stop()
    }

    fun renameDevice(name: String) {
        store.setDeviceName(name)
        if (_isRunning.value && _boundPort.value > 0) {
            advertiser.start(store.deviceId, store.currentDeviceName(), _boundPort.value)
        }
    }

    fun regeneratePin() {
        _currentPin.value = server.regeneratePin()
    }

    fun refreshLanAddresses() {
        _lanAddresses.value = TvCastServer.localIpv4Addresses()
    }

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
}
