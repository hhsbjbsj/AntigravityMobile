package de.xyourp.antigravitymobile.net

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface

/**
 * Pure Kotlin Wake-on-LAN (WoL) UDP Magic Packet broadcaster.
 * Sends a 3x burst of standard 102-byte Magic Packets (6x 0xFF + 16x MAC) across
 * both global broadcast (255.255.255.255) and active Wi-Fi subnet directed broadcast
 * on UDP ports 9 and 7 so the target PC wakes reliably from S5 shutdown or S3 sleep!
 */
object WakeOnLan {

    /** Normalize any MAC string (74-56-3C-F7-87-49 / 74:56:3c:f7:87:49 / 74563cf78749) into XX:XX:XX:XX:XX:XX. */
    fun normalizeMac(raw: String): String? {
        val hex = raw.trim().replace(Regex("[^0-9a-fA-F]"), "").uppercase()
        if (hex.length != 12) return null
        return hex.chunked(2).joinToString(":")
    }

    private fun parseMacBytes(raw: String): ByteArray? {
        val hex = raw.trim().replace(Regex("[^0-9a-fA-F]"), "")
        if (hex.length != 12) return null
        return ByteArray(6) { i ->
            hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val out = LinkedHashSet<InetAddress>()
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        try {
            val ifaces = NetworkInterface.getNetworkInterfaces()
            while (ifaces != null && ifaces.hasMoreElements()) {
                val ni = ifaces.nextElement()
                if (!ni.isUp || ni.isLoopback) continue
                for (ia in ni.interfaceAddresses) {
                    val addr = ia.address
                    val bcast = ia.broadcast
                    if (addr is Inet4Address && bcast != null && !bcast.isLoopbackAddress) {
                        out.add(bcast)
                    }
                }
            }
        } catch (e: Throwable) {
            // Fall back to global broadcast
        }
        return out.toList()
    }

    suspend fun send(macRaw: String): Result<String> = withContext(Dispatchers.IO) {
        val macBytes = parseMacBytes(macRaw)
            ?: return@withContext Result.failure(IllegalArgumentException("MAC 地址格式无效（示例：74:56:3C:F7:87:49）"))
        val pretty = normalizeMac(macRaw) ?: macRaw.uppercase()

        val payload = ByteArray(6 + 16 * 6)
        for (i in 0 until 6) payload[i] = 0xFF.toByte()
        for (rep in 0 until 16) {
            System.arraycopy(macBytes, 0, payload, 6 + rep * 6, 6)
        }

        val targets = collectBroadcastAddresses()
        val ports = intArrayOf(9, 7)
        try {
            DatagramSocket().use { sock ->
                sock.broadcast = true
                repeat(3) { attempt ->
                    for (addr in targets) {
                        for (port in ports) {
                            runCatching {
                                sock.send(DatagramPacket(payload, payload.size, addr, port))
                            }
                        }
                    }
                    if (attempt < 2) delay(60L)
                }
            }
            Result.success(pretty)
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
}
