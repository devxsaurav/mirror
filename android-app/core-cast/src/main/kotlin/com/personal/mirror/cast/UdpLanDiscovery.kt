package com.personal.mirror.cast

import android.content.Context
import android.net.wifi.WifiManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * TV-side reactive UDP LAN responder.
 * Listens for tiny discovery probes on UDP :8788 and replies directly to the probing phone
 * with the TV's device info & HTTP port. Works on many routers where mDNS/NSD is blocked.
 */
class TvUdpDiscoveryResponder(
    private val infoProvider: () -> Triple<String, String, Int>, // (deviceId, deviceName, httpPort)
    private val udpPort: Int = CastProtocol.DISCOVERY_UDP_PORT,
) {
    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var scope: CoroutineScope? = null

    @Volatile
    private var job: Job? = null

    val isRunning: Boolean
        get() = job?.isActive == true && socket?.isClosed == false

    @Synchronized
    fun start() {
        if (isRunning) return
        val sock = runCatching {
            DatagramSocket(null).apply {
                reuseAddress = true
                broadcast = true
                bind(InetSocketAddress(udpPort))
            }
        }.getOrNull() ?: return

        socket = sock
        val responderScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = responderScope
        job = responderScope.launch {
            val buf = ByteArray(256)
            while (isActive && !sock.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                val received = try {
                    sock.receive(packet)
                    true
                } catch (_: Throwable) {
                    if (sock.isClosed || !isActive) break
                    delay(200L)
                    false
                }
                if (!received) continue
                val msg = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                if (msg == CastProtocol.DISCOVERY_MAGIC) {
                    val (deviceId, deviceName, httpPort) = infoProvider()
                    if (httpPort > 0) {
                        val replyBytes = JSONObject().apply {
                            put("id", deviceId)
                            put("name", deviceName)
                            put("port", httpPort)
                            put("v", CastProtocol.PROTOCOL_VERSION)
                        }.toString().toByteArray(Charsets.UTF_8)
                        val reply = DatagramPacket(replyBytes, replyBytes.size, packet.address, packet.port)
                        runCatching { sock.send(reply) }
                    }
                }
            }
        }
    }

    @Synchronized
    fun stop() {
        runCatching { socket?.close() }
        socket = null
        job?.cancel()
        job = null
        scope?.cancel()
        scope = null
    }
}

/**
 * Mobile-side UDP LAN broadcast scanner that runs alongside Android NSD.
 * Sends probes to both 255.255.255.255 and every active IPv4 subnet directed broadcast address.
 */
class MobileUdpScanner(
    context: Context? = null,
    private val udpPort: Int = CastProtocol.DISCOVERY_UDP_PORT,
) {
    private val wifiManager = context?.applicationContext?.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    private var multicastLock: WifiManager.MulticastLock? = null

    private val _devices = MutableStateFlow<List<DiscoveredTv>>(emptyList())
    val devices: StateFlow<List<DiscoveredTv>> = _devices.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    @Volatile
    private var socket: DatagramSocket? = null

    @Volatile
    private var scope: CoroutineScope? = null

    @Synchronized
    fun start() {
        stop()
        val sock = runCatching {
            DatagramSocket().apply {
                broadcast = true
                soTimeout = 1_000
            }
        }.getOrNull() ?: return

        acquireMulticastLock()
        socket = sock
        val found = LinkedHashMap<String, DiscoveredTv>()
        _devices.value = emptyList()
        _isScanning.value = true

        val scanScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        scope = scanScope

        // Receiver loop
        scanScope.launch {
            val buf = ByteArray(1024)
            while (isActive && !sock.isClosed) {
                val packet = DatagramPacket(buf, buf.size)
                val ok = runCatching { sock.receive(packet); true }.getOrDefault(false)
                if (!ok) continue
                parseDiscoveryPacket(packet)?.let { tv ->
                    synchronized(found) {
                        found[tv.deviceId] = tv
                        _devices.value = found.values.toList()
                    }
                }
            }
        }

        // Probe burst: 0ms, 500ms, 1500ms, then continuously every 4s while sheet stays open
        scanScope.launch {
            val payload = CastProtocol.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
            val initialDelays = longArrayOf(0L, 500L, 1_000L)
            for (d in initialDelays) {
                if (d > 0L) delay(d)
                if (!isActive || sock.isClosed) return@launch
                sendProbeBurst(sock, payload)
            }
            while (isActive && !sock.isClosed) {
                delay(4_000L)
                if (!isActive || sock.isClosed) break
                sendProbeBurst(sock, payload)
            }
        }
    }

    @Synchronized
    fun stop() {
        _isScanning.value = false
        runCatching { socket?.close() }
        socket = null
        scope?.cancel()
        scope = null
        releaseMulticastLock()
    }

    /**
     * Lightweight one-shot UDP discovery burst used to silently auto-heal a paired TV
     * whose DHCP IP changed without requiring the user to open the Cast sheet.
     */
    suspend fun probeOnce(timeoutMs: Long = 1_100L): List<DiscoveredTv> = withContext(Dispatchers.IO) {
        val lock = runCatching {
            wifiManager?.createMulticastLock("mirror_udp_probe")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        }.getOrNull()
        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                sock.soTimeout = 280
                val payload = CastProtocol.DISCOVERY_MAGIC.toByteArray(Charsets.UTF_8)
                sendProbeBurst(sock, payload)

                val found = LinkedHashMap<String, DiscoveredTv>()
                val buf = ByteArray(1024)
                val deadline = System.currentTimeMillis() + timeoutMs
                var secondSent = false
                while (System.currentTimeMillis() < deadline) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        sock.receive(packet)
                        parseDiscoveryPacket(packet)?.let { tv ->
                            found[tv.deviceId] = tv
                        }
                    } catch (_: SocketTimeoutException) {
                        if (!secondSent) {
                            secondSent = true
                            sendProbeBurst(sock, payload)
                        }
                    } catch (_: Throwable) {
                        break
                    }
                }
                found.values.toList()
            }
        } catch (_: Throwable) {
            emptyList()
        } finally {
            runCatching { if (lock?.isHeld == true) lock.release() }
        }
    }

    private fun sendProbeBurst(sock: DatagramSocket, payload: ByteArray) {
        broadcastTargets().forEach { addr ->
            runCatching {
                sock.send(DatagramPacket(payload, payload.size, addr, udpPort))
            }
        }
    }

    private fun parseDiscoveryPacket(packet: DatagramPacket): DiscoveredTv? {
        val host = packet.address?.hostAddress?.takeIf { it.isNotBlank() } ?: return null
        val raw = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
        val json = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val port = json.optInt("port", 0)
        if (port !in 1..65535) return null
        val id = json.optString("id", "").trim().ifEmpty { "$host:$port" }
        val name = json.optString("name", "Mirror TV").trim().ifEmpty { "Mirror TV" }
        val version = json.optInt("v", CastProtocol.PROTOCOL_VERSION)
        return DiscoveredTv(
            deviceId = id,
            name = name,
            host = host,
            port = port,
            protocolVersion = version,
        )
    }

    private fun acquireMulticastLock() {
        runCatching {
            if (multicastLock == null) {
                multicastLock = wifiManager?.createMulticastLock("mirror_udp_scan")?.apply {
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

    companion object {
        internal fun broadcastTargets(): List<InetAddress> {
            val targets = LinkedHashSet<InetAddress>()
            runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
                while (ifaces.hasMoreElements()) {
                    val iface = ifaces.nextElement()
                    if (!iface.isUp || iface.isLoopback || iface.isVirtual) continue
                    if (TvCastServer.isExcludedInterface(iface.name.orEmpty())) continue
                    iface.interfaceAddresses.forEach { ia ->
                        val bc = ia.broadcast
                        if (bc is Inet4Address && !bc.isLoopbackAddress) {
                            targets.add(bc)
                        }
                    }
                }
            }
            return targets.toList()
        }
    }
}
