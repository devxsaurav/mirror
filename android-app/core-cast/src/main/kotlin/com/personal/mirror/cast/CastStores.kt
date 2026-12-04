package com.personal.mirror.cast

import android.content.Context
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.UUID

data class PairedMobileClient(
    val name: String,
    val token: String,
    val pairedAt: Long,
)

/**
 * TV-side store for device identity, LAN receiver toggle, and authorized mobile tokens.
 */
class TvPairingStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mirror_tv_cast", Context.MODE_PRIVATE)

    val deviceId: String = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
        ?: UUID.randomUUID().toString().also {
            prefs.edit().putString(KEY_DEVICE_ID, it).apply()
        }

    private val _deviceName = MutableStateFlow(loadDeviceName())
    val deviceName: StateFlow<String> = _deviceName.asStateFlow()

    private val _receiverEnabled = MutableStateFlow(prefs.getBoolean(KEY_ENABLED, true))
    val receiverEnabled: StateFlow<Boolean> = _receiverEnabled.asStateFlow()

    private val _pairedClients = MutableStateFlow(loadClients())
    val pairedClients: StateFlow<List<PairedMobileClient>> = _pairedClients.asStateFlow()

    fun currentDeviceName(): String = _deviceName.value
    fun isReceiverEnabled(): Boolean = _receiverEnabled.value

    fun setDeviceName(name: String) {
        val clean = name.trim().ifEmpty { defaultDeviceName() }.take(36)
        prefs.edit().putString(KEY_DEVICE_NAME, clean).apply()
        _deviceName.value = clean
    }

    fun setReceiverEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, enabled).apply()
        _receiverEnabled.value = enabled
    }

    fun isTokenValid(token: String): Boolean {
        if (token.isBlank()) return false
        val candidate = token.toByteArray(Charsets.UTF_8)
        return _pairedClients.value.any { client ->
            MessageDigest.isEqual(candidate, client.token.toByteArray(Charsets.UTF_8))
        }
    }

    @Synchronized
    fun addClient(name: String, token: String) {
        val updated = (_pairedClients.value.filterNot { it.token == token } + PairedMobileClient(
            name = name.trim().ifEmpty { "Mirror Mobile" },
            token = token,
            pairedAt = System.currentTimeMillis(),
        )).takeLast(MAX_PAIRED_CLIENTS)
        saveClients(updated)
        _pairedClients.value = updated
    }

    @Synchronized
    fun revokeAll() {
        saveClients(emptyList())
        _pairedClients.value = emptyList()
    }

    @Synchronized
    fun revokeClient(token: String) {
        val updated = _pairedClients.value.filterNot { it.token == token }
        saveClients(updated)
        _pairedClients.value = updated
    }

    private fun loadDeviceName(): String =
        prefs.getString(KEY_DEVICE_NAME, null)?.trim()?.takeIf { it.isNotEmpty() } ?: defaultDeviceName()

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        return if (model.isNotEmpty()) model.take(28) else "Mirror TV"
    }

    private fun loadClients(): List<PairedMobileClient> {
        val raw = prefs.getString(KEY_CLIENTS, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val token = o.optString("token", "")
                    if (token.isNotBlank()) {
                        add(
                            PairedMobileClient(
                                name = o.optString("name", "Mirror Mobile"),
                                token = token,
                                pairedAt = o.optLong("pairedAt", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun saveClients(list: List<PairedMobileClient>) {
        val arr = JSONArray()
        list.forEach { c ->
            arr.put(
                JSONObject().apply {
                    put("name", c.name)
                    put("token", c.token)
                    put("pairedAt", c.pairedAt)
                },
            )
        }
        prefs.edit().putString(KEY_CLIENTS, arr.toString()).apply()
    }

    companion object {
        private const val KEY_DEVICE_ID = "tv_device_id"
        private const val KEY_DEVICE_NAME = "tv_device_name"
        private const val KEY_ENABLED = "tv_receiver_enabled"
        private const val KEY_CLIENTS = "tv_paired_clients"
        private const val MAX_PAIRED_CLIENTS = 12
    }
}

/**
 * Mobile-side store for paired Android TVs and active target selection.
 */
class MobileTvStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("mirror_mobile_cast", Context.MODE_PRIVATE)

    private val _savedDevices = MutableStateFlow(loadDevices())
    val savedDevices: StateFlow<List<SavedTvDevice>> = _savedDevices.asStateFlow()

    private val _activeDeviceId = MutableStateFlow(prefs.getString(KEY_ACTIVE_ID, "").orEmpty())
    val activeDeviceId: StateFlow<String> = _activeDeviceId.asStateFlow()

    fun currentActiveDevice(): SavedTvDevice? {
        val id = _activeDeviceId.value
        if (id.isBlank()) return null
        return _savedDevices.value.firstOrNull { it.deviceId == id }
    }

    fun findByDeviceId(deviceId: String): SavedTvDevice? =
        _savedDevices.value.firstOrNull { it.deviceId == deviceId }

    @Synchronized
    fun saveAndSelect(device: SavedTvDevice) {
        val updated = (listOf(device) + _savedDevices.value.filterNot { it.deviceId == device.deviceId })
            .sortedByDescending { it.lastUsedAt }
        persistDevices(updated)
        _savedDevices.value = updated
        setActiveDevice(device.deviceId)
    }

    @Synchronized
    fun updateEndpoint(deviceId: String, host: String, port: Int, name: String? = null) {
        val existing = _savedDevices.value.firstOrNull { it.deviceId == deviceId } ?: return
        val updated = _savedDevices.value.map { d ->
            if (d.deviceId == deviceId) {
                d.copy(
                    host = host,
                    port = port,
                    name = name?.takeIf { it.isNotBlank() } ?: d.name,
                )
            } else {
                d
            }
        }
        persistDevices(updated)
        _savedDevices.value = updated
    }

    fun setActiveDevice(deviceId: String?) {
        val clean = deviceId?.trim().orEmpty()
        prefs.edit().putString(KEY_ACTIVE_ID, clean).apply()
        _activeDeviceId.value = clean
    }

    @Synchronized
    fun forgetDevice(deviceId: String) {
        val updated = _savedDevices.value.filterNot { it.deviceId == deviceId }
        persistDevices(updated)
        _savedDevices.value = updated
        if (_activeDeviceId.value == deviceId) {
            setActiveDevice(null)
        }
    }

    private fun loadDevices(): List<SavedTvDevice> {
        val raw = prefs.getString(KEY_SAVED_DEVICES, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("deviceId", "")
                    val token = o.optString("pairToken", "")
                    if (id.isNotBlank() && token.isNotBlank()) {
                        add(
                            SavedTvDevice(
                                deviceId = id,
                                name = o.optString("name", "Mirror TV"),
                                host = o.optString("host", ""),
                                port = o.optInt("port", CastProtocol.DEFAULT_PORT),
                                pairToken = token,
                                lastUsedAt = o.optLong("lastUsedAt", 0L),
                            ),
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun persistDevices(list: List<SavedTvDevice>) {
        val arr = JSONArray()
        list.forEach { d ->
            arr.put(
                JSONObject().apply {
                    put("deviceId", d.deviceId)
                    put("name", d.name)
                    put("host", d.host)
                    put("port", d.port)
                    put("pairToken", d.pairToken)
                    put("lastUsedAt", d.lastUsedAt)
                },
            )
        }
        prefs.edit().putString(KEY_SAVED_DEVICES, arr.toString()).apply()
    }

    companion object {
        private const val KEY_SAVED_DEVICES = "saved_tvs"
        private const val KEY_ACTIVE_ID = "active_tv_id"
    }
}
