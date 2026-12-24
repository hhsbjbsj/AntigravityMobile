package de.xyourp.antigravitymobile.net

import android.os.Process
import android.os.SystemClock
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Moonlight / Sunshine-style direct UDP H.264 video receiver with STRIDE-INTERLEAVED XOR FEC
 * (port 5002) + direct 8-byte UDP relative camera input (`"AGRM"`).
 *
 * Protocol (`"AI"` 16-byte header):
 * - Parity group `g` XORs every fragment where `fragIdx % stride == g`.
 * - A burst of up to `stride` consecutive lost Wi-Fi packets (e.g. 4-8 packets in a row during
 *   intense combat!) hits DIFFERENT groups and is 100% reconstructed in <0.01ms with 0ms delay!
 */
class UdpVideoReceiver(
    private val onVideoPacket: (VideoPacket) -> Unit,
    private val onUdpStateChanged: (Boolean) -> Unit,
    private val onAudioPacket: (ByteArray, Int) -> Unit = { _, _ -> },
) {
    companion object {
        const val UDP_PORT = 5002
        private const val HEADER_LEN_16 = 16
        private const val HEADER_LEN_12 = 12
        private const val MAX_DGRAM = 1500
        private const val HEARTBEAT_INTERVAL_MS = 1000L
        private const val UDP_SILENCE_FALLBACK_MS = 2500L
        private val CMD_SUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), '1'.code.toByte())
        private val CMD_UNSUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'V'.code.toByte(), '0'.code.toByte())
        private val CMD_AUDIO_SUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'A'.code.toByte(), '1'.code.toByte())
        private val CMD_AUDIO_UNSUB = byteArrayOf('A'.code.toByte(), 'G'.code.toByte(), 'A'.code.toByte(), '0'.code.toByte())
    }

    data class UdpStatsSnapshot(
        val active: Boolean,
        val rxFrames: Int,
        val fecHealed: Int,
        val droppedFrames: Int,
    )

    private class InterleavedParity(
        val groupId: Int,
        val stride: Int,
        val xorLen: Int,
        val xorData: ByteArray,
    )

    private class FrameAssembly(val fragCnt: Int, val isKey: Boolean, val isHevc: Boolean) {
        val parts = arrayOfNulls<ByteArray>(fragCnt)
        val parities = ArrayList<InterleavedParity>(8)
        var received = 0
        var totalBytes = 0

        /**
         * Recovers any missing data fragment whose interleaved group has exactly 1 missing member.
         * Returns the number of fragments recovered via XOR FEC.
         */
        fun tryRecoverInterleaved(): Int {
            var healed = 0
            val it = parities.iterator()
            while (it.hasNext()) {
                val g = it.next()
                if (g.stride <= 0) {
                    it.remove()
                    continue
                }
                var missingIdx = -1
                var missingCount = 0
                var idx = g.groupId
                while (idx < fragCnt) {
                    if (parts[idx] == null) {
                        missingIdx = idx
                        missingCount++
                        if (missingCount > 1) break
                    }
                    idx += g.stride
                }
                if (missingCount == 0) {
                    it.remove()
                } else if (missingCount == 1 && missingIdx >= 0) {
                    var recLen = g.xorLen
                    val scratch = g.xorData.copyOf()
                    var j = g.groupId
                    while (j < fragCnt) {
                        if (j != missingIdx) {
                            val p = parts[j]
                            if (p != null) {
                                recLen = recLen xor p.size
                                val n = minOf(p.size, scratch.size)
                                for (b in 0 until n) {
                                    scratch[b] = (scratch[b].toInt() xor p[b].toInt()).toByte()
                                }
                            }
                        }
                        j += g.stride
                    }
                    if (recLen in 1..scratch.size) {
                        parts[missingIdx] = scratch.copyOf(recLen)
                        received++
                        totalBytes += recLen
                        healed++
                    }
                    it.remove()
                }
            }
            return healed
        }
    }

    @Volatile private var running = false
    @Volatile private var activeHost: String = ""
    @Volatile private var peerAddr: InetAddress? = null
    @Volatile private var socket: DatagramSocket? = null
    @Volatile private var rxThread: Thread? = null
    @Volatile private var hbThread: Thread? = null
    @Volatile private var udpFlowing = false
    @Volatile var audioEnabled: Boolean = true

    fun sendAudioToggleNow(enabled: Boolean) {
        audioEnabled = enabled
        val sock = socket ?: return
        val addr = peerAddr ?: return
        val cmd = if (enabled) CMD_AUDIO_SUB else CMD_AUDIO_UNSUB
        Thread {
            try {
                sock.send(DatagramPacket(cmd, cmd.size, addr, UDP_PORT))
            } catch (e: Exception) {
                // Ignore
            }
        }.start()
    }

    private val rxFrameCounter = AtomicInteger(0)
    private val fecHealedCounter = AtomicInteger(0)
    private val droppedFrameCounter = AtomicInteger(0)

    fun drainStats(): UdpStatsSnapshot = UdpStatsSnapshot(
        active = udpFlowing,
        rxFrames = rxFrameCounter.getAndSet(0),
        fecHealed = fecHealedCounter.getAndSet(0),
        droppedFrames = droppedFrameCounter.getAndSet(0),
    )

    fun sendRelMove(dx: Int, dy: Int): Boolean {
        if (!udpFlowing) return false
        val sock = socket ?: return false
        val addr = peerAddr ?: return false
        val cdx = dx.coerceIn(-32000, 32000)
        val cdy = dy.coerceIn(-32000, 32000)
        val pktBytes = byteArrayOf(
            'A'.code.toByte(), 'G'.code.toByte(), 'R'.code.toByte(), 'M'.code.toByte(),
            ((cdx shr 8) and 0xFF).toByte(), (cdx and 0xFF).toByte(),
            ((cdy shr 8) and 0xFF).toByte(), (cdy and 0xFF).toByte(),
        )
        return try {
            sock.send(DatagramPacket(pktBytes, pktBytes.size, addr, UDP_PORT))
            true
        } catch (e: Exception) {
            false
        }
    }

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
        peerAddr = null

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
            peerAddr = addr
            val pkt = DatagramPacket(CMD_SUB, CMD_SUB.size, addr, UDP_PORT)
            val audioPkt = DatagramPacket(CMD_AUDIO_SUB, CMD_AUDIO_SUB.size, addr, UDP_PORT)
            while (running && socket === sock) {
                try {
                    sock.send(pkt)
                    if (audioEnabled) {
                        sock.send(audioPkt)
                    }
                } catch (e: Exception) {
                    // Retry on next tick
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
                // Ignore
            }

            val buf = ByteArray(MAX_DGRAM)
            val dgram = DatagramPacket(buf, buf.size)
            val assemblies = HashMap<Int, FrameAssembly>(8)
            var lastCompletedId = 0
            var lastPacketAtMs = 0L

            fun emitIfComplete(frameId: Int, asm: FrameAssembly): Boolean {
                if (asm.received < asm.fragCnt) {
                    val h = asm.tryRecoverInterleaved()
                    if (h > 0) fecHealedCounter.addAndGet(h)
                }
                if (asm.received != asm.fragCnt) return false

                assemblies.remove(frameId)
                val out = ByteArray(asm.totalBytes)
                var off = 0
                for (part in asm.parts) {
                    if (part != null) {
                        System.arraycopy(part, 0, out, off, part.size)
                        off += part.size
                    }
                }
                if (lastCompletedId != 0 && (frameId - lastCompletedId) > 1) {
                    droppedFrameCounter.addAndGet((frameId - lastCompletedId - 1).coerceIn(1, 30))
                }
                lastCompletedId = frameId
                assemblies.keys.removeAll { (it - frameId) <= 0 }
                rxFrameCounter.incrementAndGet()
                if (!udpFlowing) {
                    udpFlowing = true
                    onUdpStateChanged(true)
                }
                onVideoPacket(VideoPacket(asm.isKey, out, asm.isHevc))
                return true
            }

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
                if (len <= HEADER_LEN_12) continue
                val m0 = buf[0]
                val m1 = buf[1]
                // Fast-path: `"AGA1"` low-latency WASAPI IMA-ADPCM audio frame on same UDP 5002 port!
                if (len >= 19 && m0 == 'A'.code.toByte() && m1 == 'G'.code.toByte() &&
                    buf[2] == 'A'.code.toByte() && buf[3] == '1'.code.toByte()
                ) {
                    if (audioEnabled) {
                        onAudioPacket(buf, len)
                    }
                    continue
                }
                val isAi = (m0 == 'A'.code.toByte() && m1 == 'I'.code.toByte())
                val isAg = (m0 == 'A'.code.toByte() && m1 == 'G'.code.toByte())
                if (!isAi && !isAg) continue

                val hdrLen = if (isAi) HEADER_LEN_16 else HEADER_LEN_12
                if (len <= hdrLen) continue
                lastPacketAtMs = SystemClock.uptimeMillis()

                val frameId =
                    ((buf[2].toInt() and 0xFF) shl 24) or
                        ((buf[3].toInt() and 0xFF) shl 16) or
                        ((buf[4].toInt() and 0xFF) shl 8) or
                        (buf[5].toInt() and 0xFF)
                val field6 = ((buf[6].toInt() and 0xFF) shl 8) or (buf[7].toInt() and 0xFF)
                val totalFrags = ((buf[8].toInt() and 0xFF) shl 8) or (buf[9].toInt() and 0xFF)
                val flags = buf[10].toInt() and 0xFF
                val isKey = (flags and 1) != 0
                val isParity = isAi && ((flags and 2) != 0)
                val isHevc = isAi && ((flags and 4) != 0)

                if (totalFrags <= 0 || totalFrags > 512) continue
                if (lastCompletedId != 0 && (frameId - lastCompletedId) <= 0) continue

                if (!isParity && totalFrags == 1 && field6 == 0) {
                    val out = buf.copyOfRange(hdrLen, len)
                    if (lastCompletedId != 0 && (frameId - lastCompletedId) > 1) {
                        droppedFrameCounter.addAndGet((frameId - lastCompletedId - 1).coerceIn(1, 30))
                    }
                    lastCompletedId = frameId
                    assemblies.keys.removeAll { (it - frameId) <= 0 }
                    rxFrameCounter.incrementAndGet()
                    if (!udpFlowing) {
                        udpFlowing = true
                        onUdpStateChanged(true)
                    }
                    onVideoPacket(VideoPacket(isKey, out, isHevc))
                    continue
                }

                var asm = assemblies[frameId]
                if (asm == null) {
                    if (assemblies.size >= 6) {
                        val oldest = assemblies.keys.minWithOrNull { a, b -> (a - b) }
                        if (oldest != null) assemblies.remove(oldest)
                    }
                    asm = FrameAssembly(totalFrags, isKey, isHevc)
                    assemblies[frameId] = asm
                }
                if (asm.fragCnt != totalFrags) continue

                if (isParity) {
                    val groupId = field6
                    val stride = buf[11].toInt() and 0xFF
                    val xorLen = ((buf[12].toInt() and 0xFF) shl 8) or (buf[13].toInt() and 0xFF)
                    if (stride in 1..64 && groupId < stride) {
                        val parityPayload = buf.copyOfRange(hdrLen, len)
                        asm.parities.add(InterleavedParity(groupId, stride, xorLen, parityPayload))
                        emitIfComplete(frameId, asm)
                    }
                } else {
                    val fragIdx = field6
                    if (fragIdx < 0 || fragIdx >= totalFrags) continue
                    if (asm.parts[fragIdx] == null) {
                        val payload = buf.copyOfRange(hdrLen, len)
                        asm.parts[fragIdx] = payload
                        asm.received++
                        asm.totalBytes += payload.size
                    }
                    emitIfComplete(frameId, asm)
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
        peerAddr = null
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
                        sock.send(DatagramPacket(CMD_AUDIO_UNSUB, CMD_AUDIO_UNSUB.size, addr, UDP_PORT))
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
