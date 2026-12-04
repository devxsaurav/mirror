package com.personal.mirror.cast

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.Inet4Address
import java.util.ArrayDeque

/**
 * Advertises Mirror TV on the local Wi-Fi/Ethernet network via Android NSD (mDNS)
 * so the mobile app discovers it automatically without manual IP entry.
 */
class TvNsdAdvertiser(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var regListener: NsdManager.RegistrationListener? = null
    private var lastRegistration: Triple<String, String, Int>? = null

    @Synchronized
    fun start(deviceId: String, deviceName: String, port: Int, force: Boolean = false) {
        val next = Triple(deviceId, deviceName, port)
        if (!force && regListener != null && lastRegistration == next) return
        stop()
        val mgr = nsdManager ?: return
        val info = NsdServiceInfo().apply {
            serviceName = truncateUtf8Bytes("Mirror TV ($deviceName)", 60)
            serviceType = CastProtocol.SERVICE_TYPE
            setPort(port)
            setAttribute("id", deviceId.take(36))
            setAttribute("name", truncateUtf8Bytes(deviceName, 40))
            setAttribute("v", CastProtocol.PROTOCOL_VERSION.toString())
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                synchronized(this@TvNsdAdvertiser) {
                    if (regListener === this) {
                        regListener = null
                        lastRegistration = null
                    }
                }
            }
            override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) = Unit
        }
        regListener = listener
        lastRegistration = next
        runCatching {
            mgr.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
        }.onFailure {
            regListener = null
            lastRegistration = null
        }
    }

    @Synchronized
    fun stop() {
        val mgr = nsdManager ?: return
        val listener = regListener ?: return
        regListener = null
        lastRegistration = null
        runCatching { mgr.unregisterService(listener) }
    }

    companion object {
        internal fun truncateUtf8Bytes(input: String, maxBytes: Int): String {
            if (input.toByteArray(Charsets.UTF_8).size <= maxBytes) return input
            val sb = StringBuilder()
            var used = 0
            var i = 0
            while (i < input.length) {
                val cp = input.codePointAt(i)
                val charCount = Character.charCount(cp)
                val utf8Len = when {
                    cp <= 0x7F -> 1
                    cp <= 0x7FF -> 2
                    cp <= 0xFFFF -> 3
                    else -> 4
                }
                if (used + utf8Len > maxBytes) break
                sb.appendCodePoint(cp)
                used += utf8Len
                i += charCount
            }
            return sb.toString()
        }
    }
}

/**
 * Discovers Mirror TV instances on the local network via Android NSD (mDNS).
 * Serializes service resolution calls so older Android versions never hit FAILURE_ALREADY_ACTIVE.
 */
class MobileNsdScanner(context: Context) {
    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _devices = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val devices: StateFlow<List<DiscoveredTv>> = _devices.asStateFlow()

    private val _scanning = MutableStateFlow(false)
    val scanning: StateFlow<Boolean> = _scanning.asStateFlow()

    private val lock = Any()
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val pendingResolve = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var scanGeneration = 0
    private val discoveredByKey = LinkedHashMap<String, DiscoveredTv>()
    private val serviceNameToKey = HashMap<String, String>()

    fun start() {
        val mgr = nsdManager ?: return
        synchronized(lock) {
            if (discoveryListener != null) return
            scanGeneration++
            val myGen = scanGeneration
            discoveredByKey.clear()
            serviceNameToKey.clear()
            pendingResolve.clear()
            resolving = false
            _devices.value = emptyList()

            val listener = object : NsdManager.DiscoveryListener {
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    _scanning.value = false
                    stop()
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {
                    _scanning.value = false
                }

                override fun onDiscoveryStarted(serviceType: String) {
                    synchronized(lock) {
                        if (scanGeneration == myGen) _scanning.value = true
                    }
                }

                override fun onDiscoveryStopped(serviceType: String) {
                    synchronized(lock) {
                        if (scanGeneration == myGen) _scanning.value = false
                    }
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    if (!serviceInfo.serviceType.contains("_mirror-tv", ignoreCase = true)) return
                    synchronized(lock) {
                        if (scanGeneration != myGen) return
                        pendingResolve.addLast(serviceInfo)
                        drainResolveQueueLocked(mgr, myGen)
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    synchronized(lock) {
                        if (scanGeneration != myGen) return
                        val lostName = serviceInfo.serviceName
                        val mappedKey = serviceNameToKey.remove(lostName)
                        val removed = if (mappedKey != null) {
                            discoveredByKey.remove(mappedKey) != null
                        } else {
                            discoveredByKey.entries.removeAll { (_, tv) ->
                                tv.name.equals(lostName, ignoreCase = true)
                            }
                        }
                        if (removed) {
                            _devices.value = discoveredByKey.values.toList()
                        }
                    }
                }
            }
            discoveryListener = listener
            runCatching {
                if (multicastLock == null) {
                    multicastLock = wifiManager?.createMulticastLock("mirror_nsd_scan")?.apply {
                        setReferenceCounted(false)
                    }
                }
                if (multicastLock?.isHeld == false) multicastLock?.acquire()
            }
            runCatching {
                mgr.discoverServices(CastProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            }.onFailure {
                discoveryListener = null
                _scanning.value = false
                runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
            }
        }
    }

    fun stop() {
        val mgr = nsdManager ?: return
        synchronized(lock) {
            val listener = discoveryListener ?: return
            discoveryListener = null
            scanGeneration++
            pendingResolve.clear()
            resolving = false
            _scanning.value = false
            runCatching { mgr.stopServiceDiscovery(listener) }
            runCatching { if (multicastLock?.isHeld == true) multicastLock?.release() }
        }
    }

    @Suppress("DEPRECATION")
    private fun drainResolveQueueLocked(mgr: NsdManager, generation: Int) {
        if (scanGeneration != generation || resolving || pendingResolve.isEmpty()) return
        val next = pendingResolve.removeFirst()
        resolving = true
        runCatching {
            mgr.resolveService(
                next,
                object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                        synchronized(lock) {
                            if (scanGeneration != generation) return
                            resolving = false
                            drainResolveQueueLocked(mgr, generation)
                        }
                    }

                    override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                        val host = resolvePreferredHost(serviceInfo)
                        val port = serviceInfo.port
                        synchronized(lock) {
                            if (scanGeneration != generation) return
                            if (!host.isNullOrBlank() && port > 0) {
                                val attrs = serviceInfo.attributes
                                val id = attrs["id"]?.toString(Charsets.UTF_8)?.trim().orEmpty()
                                    .ifEmpty { "$host:$port" }
                                val name = attrs["name"]?.toString(Charsets.UTF_8)?.trim().orEmpty()
                                    .ifEmpty {
                                        serviceInfo.serviceName
                                            .removePrefix("Mirror TV (")
                                            .removeSuffix(")")
                                            .ifBlank { "Mirror TV" }
                                    }
                                val version = attrs["v"]?.toString(Charsets.UTF_8)?.toIntOrNull()
                                    ?: CastProtocol.PROTOCOL_VERSION

                                discoveredByKey[id] = DiscoveredTv(
                                    deviceId = id,
                                    name = name,
                                    host = host,
                                    port = port,
                                    protocolVersion = version,
                                )
                                serviceNameToKey[serviceInfo.serviceName] = id
                                _devices.value = discoveredByKey.values.toList()
                            }
                            resolving = false
                            drainResolveQueueLocked(mgr, generation)
                        }
                    }
                },
            )
        }.onFailure {
            if (scanGeneration == generation) {
                resolving = false
                drainResolveQueueLocked(mgr, generation)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolvePreferredHost(info: NsdServiceInfo): String? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val addrs = info.hostAddresses
            val v4 = addrs.firstOrNull { it is Inet4Address && !it.isLoopbackAddress }
            if (v4 != null) return v4.hostAddress
            val first = addrs.firstOrNull { !it.isLoopbackAddress }
            if (first != null) return first.hostAddress
        }
        return info.host?.hostAddress
    }
}
