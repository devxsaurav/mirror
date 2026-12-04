package com.personal.mirror.cast

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicInteger

/**
 * Fast bounded-parallel `/24` LAN subnet scanner fallback for networks where routers drop
 * both mDNS and UDP broadcast packets.
 *
 * Uses a fast TCP connect pre-check (420ms timeout) across 32 concurrent workers so a full
 * 253-host subnet finishes in ~2–3.5 seconds, then calls `GET /v1/info` only on hosts with
 * port 8787 open.
 */
object LanSubnetScanner {
    private const val MAX_CONCURRENCY = 32
    private const val TCP_CONNECT_TIMEOUT_MS = 420

    internal fun candidateHostsForLocalIp(localIp: String): List<String> {
        val parts = localIp.trim().split('.')
        if (parts.size != 4) return emptyList()
        val nums = parts.map { it.toIntOrNull() ?: return emptyList() }
        if (nums.any { it !in 0..255 }) return emptyList()
        val prefix = "${nums[0]}.${nums[1]}.${nums[2]}"
        val selfOctet = nums[3]
        return (1..254)
            .filter { it != selfOctet }
            .map { "$prefix.$it" }
    }

    suspend fun scanLocalSubnet(
        client: TvCastClient,
        port: Int = CastProtocol.DEFAULT_PORT,
        onFound: (DiscoveredTv) -> Unit,
        onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.IO) {
        val localIps = TvCastServer.localIpv4Addresses()
        val candidates = localIps
            .flatMap { candidateHostsForLocalIp(it) }
            .distinct()

        if (candidates.isEmpty()) {
            onProgress(1f)
            return@withContext
        }

        val total = candidates.size
        val done = AtomicInteger(0)
        val sem = Semaphore(MAX_CONCURRENCY)

        coroutineScope {
            candidates.map { host ->
                launch {
                    sem.withPermit {
                        if (isPortOpen(host, port)) {
                            client.fetchInfo(host, port).onSuccess { info ->
                                onFound(
                                    DiscoveredTv(
                                        deviceId = info.deviceId.ifBlank { "$host:$port" },
                                        name = info.deviceName.ifBlank { "Mirror TV" },
                                        host = host,
                                        port = port,
                                        protocolVersion = info.protocolVersion,
                                    ),
                                )
                            }
                        }
                    }
                    val count = done.incrementAndGet()
                    if (count % 8 == 0 || count == total) {
                        onProgress((count.toFloat() / total.toFloat()).coerceIn(0f, 1f))
                    }
                }
            }.joinAll()
        }
    }

    private fun isPortOpen(host: String, port: Int): Boolean = runCatching {
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), TCP_CONNECT_TIMEOUT_MS)
        }
        true
    }.getOrDefault(false)
}
