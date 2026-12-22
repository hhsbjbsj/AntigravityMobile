package de.xyourp.antigravitymobile.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

data class DiscoveredHost(
    val hostname: String,
    val lanIP: String?,
    val tailscaleIP: String?,
    val port: Int,
    val code: String?,
    val uri: String?,
) {
    fun primaryLabel(): String = buildList {
        if (!lanIP.isNullOrBlank()) add("局域网 $lanIP")
        if (!tailscaleIP.isNullOrBlank()) add("Tailscale $tailscaleIP")
    }.joinToString(" · ").ifBlank { "端口 $port" }

    fun toConnectUri(): String {
        if (!uri.isNullOrBlank()) return uri
        val parts = buildList {
            if (!tailscaleIP.isNullOrBlank()) add("t=$tailscaleIP")
            if (!lanIP.isNullOrBlank()) add("l=$lanIP")
            if (port != 5000) add("p=$port")
            if (!code.isNullOrBlank()) add("k=$code")
        }.joinToString("&")
        return "antigravity://c?$parts"
    }
}

/**
 * Broadcasts a UDP discovery probe on port 5001 to find Antigravity Mobile
 * PC bridges on the same Wi-Fi/LAN within ~1.2 seconds (zero IP typing or QR needed).
 */
object LanDiscovery {
    private const val DISCOVERY_PORT = 5001
    private val PROBE_BYTES = "ANTIGRAVITY_DISCOVER".toByteArray(Charsets.UTF_8)

    suspend fun discover(timeoutMs: Int = 1400): List<DiscoveredHost> = withContext(Dispatchers.IO) {
        val found = linkedMapOf<String, DiscoveredHost>()
        var socket: DatagramSocket? = null
        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 350
            }

            // Collect global broadcast + per-interface subnet broadcast addresses
            val targets = linkedSetOf<InetAddress>()
            runCatching { targets.add(InetAddress.getByName("255.255.255.255")) }
            runCatching {
                val ifaces = NetworkInterface.getNetworkInterfaces()
                while (ifaces.hasMoreElements()) {
                    val ni = ifaces.nextElement()
                    if (!ni.isUp || ni.isLoopback) continue
                    for (ia in ni.interfaceAddresses) {
                        ia.broadcast?.let { targets.add(it) }
                    }
                }
            }

            // Send two bursts 150ms apart to survive UDP packet drops on busy Wi-Fi
            repeat(2) { burst ->
                for (addr in targets) {
                    runCatching {
                        socket.send(DatagramPacket(PROBE_BYTES, PROBE_BYTES.size, addr, DISCOVERY_PORT))
                    }
                }
                val deadline = System.currentTimeMillis() + if (burst == 0) 450L else (timeoutMs - 450L).coerceAtLeast(400L)
                val buf = ByteArray(2048)
                while (System.currentTimeMillis() < deadline) {
                    val pkt = DatagramPacket(buf, buf.size)
                    try {
                        socket.receive(pkt)
                        val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8).trim()
                        val obj = runCatching { ApiClient.json.parseToJsonElement(text).jsonObject }.getOrNull() ?: continue
                        val type = runCatching { obj["type"]?.jsonPrimitive?.content }.getOrNull()
                        if (type != "ANTIGRAVITY_HOST") continue

                        val senderIp = pkt.address?.hostAddress?.takeIf { !it.isNullOrBlank() }
                        val hostName = runCatching { obj["hostname"]?.jsonPrimitive?.content }.getOrNull()?.ifBlank { null } ?: "Antigravity 电脑"
                        val lanIp = runCatching { obj["lanIP"]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() } ?: senderIp
                        val tsIp = runCatching { obj["tailscaleIP"]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() }
                        val port = runCatching { obj["port"]?.jsonPrimitive?.content?.toIntOrNull() }.getOrNull() ?: 5000
                        val code = runCatching { obj["code"]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() }
                        val uri = runCatching { obj["uri"]?.jsonPrimitive?.content }.getOrNull()?.takeIf { it.isNotBlank() }

                        val key = "${lanIp ?: tsIp ?: hostName}:$port"
                        found[key] = DiscoveredHost(hostName, lanIp, tsIp, port, code, uri)
                    } catch (_: SocketTimeoutException) {
                        break
                    } catch (_: Exception) {
                        // ignore malformed packets
                    }
                }
            }
        } catch (_: Exception) {
            // network unavailable
        } finally {
            runCatching { socket?.close() }
        }
        found.values.toList()
    }
}
