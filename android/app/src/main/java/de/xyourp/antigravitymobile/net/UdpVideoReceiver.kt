package de.xyourp.antigravitymobile.net

import android.os.Process
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException

/**
 * Moonlight / Sunshine-style direct UDP H.264 video receiver (port 5002).
 *
 * Receives fragmented Annex-B H.264 frames straight from `desktop-helper.exe` over UDP,
 * bypassing Node.js and TCP WebSocket Head-of-Line blocking completely so 3D game skill
 * bursts over Wi-Fi NEVER stall or build up multi-second/multi-minute lag!
 *
 * Automatically notifies [onUdpStateChanged] when packets flow (so Node mutes TCP H.264),
 * and falls back transparently to TCP WebSocket if UDP is unreachable on a strict network.
 */
class UdpVideoReceiver(
    private val onVideoPacket: (VideoPacket) -> Unit,
    private val onUdpStateChanged: (Boolean) -> Unit,
) {
    companion object {
        const val UDP_PORT = 5002
        private const val HEADER_LEN = 12
        private const val MAX_DGRAM = 1500
        private const val HEARTBEAT_INTERVAL_MS = 1000L
        private const val UDP_SILENCE_FALLBACK_MS = 2500L
        private val CMD_SUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
        private val CMD_UNSUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), '0'.code.toByte())
    }

    private class FrameAssembly(val fragCnt: Int, val isKey: Boolean) {
        val parts = arrayOfNulls<ByteArray>(fragCnt)
        var received = 0
        var totalBytes = 0
    }

    @Volatile private var running = false
    @Volatile private var activeHost: String = ""
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var rxThread: Thread? = null
    @Volatile private var hbThread: Thread? = null
    @Volatile private var udpFlowing = false

    @Synchronized
    fun start(host: String) {
        val clean = host.trim()
        if (clean.isEmpty()) {
            stop()
            return
        }
        if (running && activeHost == clean) return
        stop()

        activeHost = clean
        running = true
        udpFlowing = false

        val sock = try {
            DatagramSocket().apply {
                receiveBufferSize = 2 * 1024 * 1024
                soTimeout = 500
            }
        } catch (e: Exception) {
            running = false
            return
        }
        socket = sock

        hbThread = Thread({
            val addr = try {
                InetAddress.getByName(clean)
            } catch (e: Exception) {
                null
            }
            if (addr == null) return@Thread
            val pkt = DatagramPacket(CMD_SUB, CMD_SUB.size, addr, UDP_PORT)
            while (running && socket === sock) {
                try {
                    sock.send(pkt)
                } catch (e: Exception) {
                    // Transient network hiccup; retry on next tick
                }
                try {
                    Thread.sleep(HEARTBEAT_INTERVAL_MS)
                } catch (e: InterruptedException) {
                    break
                }
            }
        }, "udp-video-hb").apply {
            isDaemon = true
            start()
        }

        rxThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            } catch (e: Exception) {
                // Ignore if priority boost isn't permitted
            }

            val buf = ByteArray(MAX_DGRAM)
            val dgram = DatagramPacket(buf, buf.size)
            val assemblies = HashMap<Int, FrameAssembly>(4)
            var lastCompletedId = 0
            var lastPacketAtMs = 0L

            while (running && socket === sock) {
                try {
                    sock.receive(dgram)
                } catch (e: SocketTimeoutException) {
                    if (udpFlowing && lastPacketAtMs > 0L &&
                        SystemClock.uptimeMillis() - lastPacketAtMs > UDP_SILENCE_FALLBACK_MS
                    ) {
                        udpFlowing = false
                        onUdpStateChanged(false)
                    }
                    continue
                } catch (e: Exception) {
                    if (!running) break
                    continue
                }

                val len = dgram.length
                if (len <= HEADER_LEN) continue
                if (buf[0] != 'A'.code.toByte() || buf[1] != 'G'.code.toByte()) continue

                lastPacketAtMs = SystemClock.uptimeMillis()

                val frameId =
                    ((buf[2].toInt() and 0xFF) shl 24) or
                        ((buf[3].toInt() and 0xFF) shl 16) or
                        ((buf[4].toInt() and 0xFF) shl 8) or
                        (buf[5].toInt() and 0xFF)
                val fragIdx = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                val fragCnt = ((buf[8].toInt() and 0xFF) shl 8) or (buf[9].toInt() and 0xFF)
                val isKey = (buf[10].toInt() and 1) != 0

                if (fragCnt <= 0 || fragCnt > 512 || fragIdx < 0 || fragIdx >= fragCnt) continue
                // Drop stale frames older than the latest completed frame (signed wrap-safe diff)
                if (lastCompletedId != 0 && (frameId - lastCompletedId) <= 0) continue

                val payloadLen = len - HEADER_LEN
                if (fragCnt == 1) {
                    val out = buf.copyOfRange(HEADER_LEN, len)
                    lastCompletedId = frameId
                    assemblies.keys.removeAll { (it - frameId) <= 0 }
                    if (!udpFlowing) {
                        udpFlowing = true
                        onUdpStateChanged(true)
                    }
                    onVideoPacket(VideoPacket(isKey, out))
                    continue
                }

                var asm = assemblies[frameId]
                if (asm == null) {
                    if (assemblies.size >= 4) {
                        // Evict oldest incomplete frame so memory & latency stay O(1)
                        val oldest = assemblies.keys.minWithOrNull { a, b -> (a - b) }
                        if (oldest != null) assemblies.remove(oldest)
                    }
                    asm = FrameAssembly(fragCnt, isKey)
                    assemblies[frameId] = asm
                }

                if (asm.fragCnt != fragCnt) continue
                if (asm.parts[fragIdx] == null) {
                    asm.parts[fragIdx] = buf.copyOfRange(HEADER_LEN, len)
                    asm.received++
                    asm.totalBytes += payloadLen
                }

                if (asm.received == asm.fragCnt) {
                    assemblies.remove(frameId)
                    val out = ByteArray(asm.totalBytes)
                    var off = 0
                    for (part in asm.parts) {
                        if (part != null) {
                            System.arraycopy(part, 0, out, off, part.size)
                            off += part.size
                        }
                    }
                    lastCompletedId = frameId
                    assemblies.keys.removeAll { (it - frameId) <= 0 }
                    if (!udpFlowing) {
                        udpFlowing = true
                        onUdpStateChanged(true)
                    }
                    onVideoPacket(VideoPacket(asm.isKey, out))
                }
            }
        }, "udp-video-rx").apply {
            isDaemon = true
            start()
        }
    }

    @Synchronized
    fun stop() {
        val wasFlowing = udpFlowing
        val hostToStop = activeHost
        val sock = socket
        running = false
        udpFlowing = false
        activeHost = ""
        socket = null
        hbThread?.interrupt()
        hbThread = null
        rxThread = null

        if (sock != null) {
            if (hostToStop.isNotEmpty()) {
                Thread {
                    try {
                        val addr = InetAddress.getByName(hostToStop)
                        sock.send(DatagramPacket(CMD_UNSUB, CMD_UNSUB.size, addr, UDP_PORT))
                    } catch (e: Exception) {
                        // Best-effort unsubscribe
                    } finally {
                        try {
                            sock.close()
                        } catch (e: Exception) {
                            // Ignore
                        }
                    }
                }.start()
            } else {
                try {
                    sock.close()
                } catch (e: Exception) {
                    // Ignore
                }
            }
        }
        if (wasFlowing) {
            onUdpStateChanged(false)
        }
    }
}
