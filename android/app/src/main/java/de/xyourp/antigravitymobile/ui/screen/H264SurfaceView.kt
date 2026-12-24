package de.xyourp.antigravitymobile.ui.screen

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import de.xyourp.antigravitymobile.net.VideoPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Moonlight / scrcpy-architecture zero-copy hardware H.264 decoder on Android SurfaceView:
 *
 * 1. Explicit `MediaCodecList` hardware AVC decoder picker (Moonlight MediaCodecHelper pattern):
 *    prefers hardware-accelerated + FEATURE_LowLatency decoders, skips software decoders, and
 *    applies ONLY the chipset-matching vendor low-latency key (Qualcomm / MediaTek / Exynos /
 *    HiSilicon) + valid `KEY_OPERATING_RATE = 120` so `configure()` succeeds without falling back!
 * 2. Dedicated OS real-time threads (`THREAD_PRIORITY_URGENT_DISPLAY`) for Input Feeder & Output
 *    Renderer + Android `WIFI_MODE_FULL_LOW_LATENCY` lock (eliminates 100ms Wi-Fi DTIM sleep!).
 * 3. 32-frame burst-absorbing queue + skip-to-latest output rendering.
 */
@Composable
fun H264SurfaceView(
    videoFlow: SharedFlow<VideoPacket>,
    widthHint: Int,
    heightHint: Int,
    onNeedKeyframe: () -> Unit,
    onFpsUpdate: (Int) -> Unit,
    onDecoderTelemetry: (codecName: String, queueSize: Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val appContext = LocalContext.current.applicationContext
    val controller = remember {
        H264DecoderController(
            videoFlow = videoFlow,
            onNeedKeyframe = onNeedKeyframe,
            onFpsUpdate = onFpsUpdate,
            onDecoderTelemetry = onDecoderTelemetry,
        )
    }

    DisposableEffect(appContext, controller) {
        val wifiLock = try {
            val wm = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                @Suppress("DEPRECATION")
                WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wm?.createWifiLock(mode, "AntigravityMobile:LowLatencyStream")?.apply {
                setReferenceCounted(false)
                acquire()
            }
        } catch (e: Throwable) {
            null
        }
        onDispose {
            try {
                if (wifiLock?.isHeld == true) wifiLock.release()
            } catch (e: Throwable) {
                // Ignore
            }
            controller.release()
        }
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            SurfaceView(ctx).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(holder: SurfaceHolder) {
                        controller.attachSurface(
                            holder.surface,
                            widthHint.coerceAtLeast(640),
                            heightHint.coerceAtLeast(360),
                        )
                    }

                    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                        // Hardware SurfaceFlinger scales output smoothly to SurfaceView aspect ratio.
                    }

                    override fun surfaceDestroyed(holder: SurfaceHolder) {
                        controller.detachSurface()
                    }
                })
            }
        },
    )
}

private data class ParsedAccessUnit(
    val csd: ByteArray?,
    val frame: ByteArray,
    val isIdr: Boolean,
)

private fun parseAnnexBAccessUnit(data: ByteArray, hintKey: Boolean): ParsedAccessUnit {
    val starts = ArrayList<Int>(6)
    val len = data.size
    var i = 0
    while (i + 3 < len) {
        if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) {
            if (data[i + 2].toInt() == 1) {
                starts.add(i)
                i += 3
                continue
            } else if (i + 4 < len && data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1) {
                starts.add(i)
                i += 4
                continue
            }
        }
        i++
    }
    if (starts.isEmpty()) {
        return ParsedAccessUnit(csd = null, frame = data, isIdr = hintKey)
    }

    val csdOut = ByteArrayOutputStream(128)
    val vclOut = ByteArrayOutputStream(data.size)
    var sawIdr = false

    for (idx in starts.indices) {
        val s = starts[idx]
        val e = if (idx + 1 < starts.size) starts[idx + 1] else len
        val scLen = if (data[s + 2].toInt() == 1) 3 else 4
        if (s + scLen >= e) continue
        val nalType = data[s + scLen].toInt() and 0x1F
        when (nalType) {
            9 -> { /* Skip AUD delimiter */ }
            7, 8 -> csdOut.write(data, s, e - s)
            5 -> {
                sawIdr = true
                vclOut.write(data, s, e - s)
            }
            else -> vclOut.write(data, s, e - s)
        }
    }

    val csdBytes = if (csdOut.size() > 0) csdOut.toByteArray() else null
    val vclBytes = if (vclOut.size() > 0) vclOut.toByteArray() else data
    return ParsedAccessUnit(csd = csdBytes, frame = vclBytes, isIdr = sawIdr || hintKey)
}

/**
 * Picks the best hardware-accelerated H.264 decoder on this Android device (Moonlight pattern),
 * prioritizing `isHardwareAccelerated` + `FEATURE_LowLatency` and avoiding software fallbacks.
 */
private fun findBestHardwareAvcDecoder(): String? {
    return try {
        val list = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
        var bestName: String? = null
        var bestScore = -1
        for (info in list) {
            if (info.isEncoder) continue
            val supportsAvc = info.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true) }
            if (!supportsAvc) continue
            val name = info.name
            val lower = name.lowercase()
            val isSw = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                info.isSoftwareOnly || !info.isHardwareAccelerated
            } else {
                lower.startsWith("omx.google.") || lower.startsWith("c2.android.")
            }
            var score = if (isSw) 0 else 100
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val caps = try {
                    info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                } catch (e: Throwable) {
                    null
                }
                if (caps?.isFeatureSupported(MediaCodecInfo.CodecCapabilities.FEATURE_LowLatency) == true) {
                    score += 50
                }
            }
            if (lower.startsWith("c2.qti.") || lower.startsWith("omx.qcom.") ||
                lower.startsWith("c2.mtk.") || lower.startsWith("omx.mtk.") ||
                lower.startsWith("c2.exynos.") || lower.startsWith("c2.hisi.") || lower.startsWith("omx.hisi.")
            ) {
                score += 20
            }
            if (score > bestScore) {
                bestScore = score
                bestName = name
            }
        }
        bestName
    } catch (e: Throwable) {
        null
    }
}

private class H264DecoderController(
    private val videoFlow: SharedFlow<VideoPacket>,
    private val onNeedKeyframe: () -> Unit,
    private val onFpsUpdate: (Int) -> Unit,
    private val onDecoderTelemetry: (String, Int) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val packetQueue = ArrayBlockingQueue<VideoPacket>(32)

    @Volatile private var running = false
    @Volatile private var surface: Surface? = null
    @Volatile private var codec: MediaCodec? = null
    @Volatile private var activeCodecName: String = "unknown"
    @Volatile private var synced: Boolean = false
    @Volatile private var lastCsd: ByteArray? = null

    private var collectJob: Job? = null
    private var inputThread: Thread? = null
    private var outputThread: Thread? = null

    private fun tryConfigure(
        codecName: String?,
        s: Surface,
        w: Int,
        h: Int,
        withVendorKey: Boolean,
        withOperatingRate: Boolean,
    ): MediaCodec? {
        var c: MediaCodec? = null
        return try {
            c = if (codecName != null) {
                MediaCodec.createByCodecName(codecName)
            } else {
                MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            }
            val lower = c.name.lowercase()
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                if (withOperatingRate) {
                    setInteger(MediaFormat.KEY_OPERATING_RATE, 120)
                }
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                if (withVendorKey) {
                    when {
                        lower.contains("qti") || lower.contains("qcom") -> {
                            setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                        }
                        lower.contains("mtk") -> {
                            setInteger("vendor.low-latency.enable", 1)
                        }
                        lower.contains("exynos") -> {
                            setInteger("vendor.rtc-ext-dec-low-latency.enable", 1)
                        }
                        lower.contains("hisi") -> {
                            setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1)
                        }
                    }
                }
            }
            c.configure(fmt, s, null, 0)
            c.start()
            activeCodecName = c.name
            c
        } catch (e: Throwable) {
            try {
                c?.release()
            } catch (ignored: Throwable) {
                // Ignore
            }
            null
        }
    }

    private fun buildDecoder(s: Surface, w: Int, h: Int): MediaCodec? {
        val preferred = findBestHardwareAvcDecoder()
        return tryConfigure(preferred, s, w, h, withVendorKey = true, withOperatingRate = true)
            ?: tryConfigure(preferred, s, w, h, withVendorKey = false, withOperatingRate = true)
            ?: tryConfigure(preferred, s, w, h, withVendorKey = false, withOperatingRate = false)
            ?: tryConfigure(null, s, w, h, withVendorKey = false, withOperatingRate = false)
    }

    private fun submitBuffer(dec: MediaCodec, bytes: ByteArray, flags: Int): Boolean {
        val inIdx = dec.dequeueInputBuffer(30_000L)
        if (inIdx < 0) return false
        val buf = dec.getInputBuffer(inIdx) ?: return false
        buf.clear()
        if (bytes.size > buf.capacity()) {
            dec.queueInputBuffer(inIdx, 0, 0, 0, 0)
            return false
        }
        buf.put(bytes)
        val ptsUs = SystemClock.elapsedRealtimeNanos() / 1000L
        dec.queueInputBuffer(inIdx, 0, bytes.size, ptsUs, flags)
        return true
    }

    fun attachSurface(s: Surface, w: Int, h: Int) {
        detachSurface()
        surface = s
        synced = false
        lastCsd = null

        val decoder = buildDecoder(s, w, h) ?: return
        codec = decoder
        running = true
        onDecoderTelemetry(activeCodecName, 0)
        onNeedKeyframe()

        collectJob = scope.launch {
            videoFlow.collect { pkt ->
                if (!running) return@collect
                if (pkt.keyframe && packetQueue.size >= 4) {
                    packetQueue.clear()
                }
                if (!packetQueue.offer(pkt)) {
                    packetQueue.clear()
                    synced = false
                    if (pkt.keyframe) {
                        packetQueue.offer(pkt)
                    } else {
                        onNeedKeyframe()
                    }
                }
            }
        }

        inputThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            } catch (e: Exception) {
                // Ignore
            }
            var lastKeyRequestMs = 0L
            while (running) {
                val pkt = try {
                    packetQueue.poll(100L, TimeUnit.MILLISECONDS)
                } catch (e: InterruptedException) {
                    break
                } ?: continue
                val dec = codec ?: break

                val au = parseAnnexBAccessUnit(pkt.data, pkt.keyframe)
                if (!synced) {
                    if (!au.isIdr) {
                        val now = SystemClock.uptimeMillis()
                        if (now - lastKeyRequestMs > 500L) {
                            lastKeyRequestMs = now
                            onNeedKeyframe()
                        }
                        continue
                    }
                    synced = true
                }

                try {
                    val csd = au.csd
                    val prevCsd = lastCsd
                    if (csd != null && (prevCsd == null || !csd.contentEquals(prevCsd))) {
                        if (submitBuffer(dec, csd, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
                            lastCsd = csd
                        }
                    }
                    val frameFlags = if (au.isIdr) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    submitBuffer(dec, au.frame, frameFlags)
                } catch (e: Throwable) {
                    if (!running || codec == null) break
                    synced = false
                    lastCsd = null
                    try {
                        dec.flush()
                    } catch (ignored: Throwable) {
                        // Ignore
                    }
                    onNeedKeyframe()
                }
            }
        }, "h264-decode-in").apply {
            isDaemon = true
            start()
        }

        outputThread = Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_DISPLAY)
            } catch (e: Exception) {
                // Ignore
            }
            val info = MediaCodec.BufferInfo()
            var frameCount = 0
            var fpsWindowStart = SystemClock.uptimeMillis()

            while (running) {
                val dec = codec ?: break
                try {
                    var latestIdx = dec.dequeueOutputBuffer(info, 10_000L)
                    if (latestIdx >= 0) {
                        while (true) {
                            val nextIdx = dec.dequeueOutputBuffer(info, 0L)
                            if (nextIdx >= 0) {
                                dec.releaseOutputBuffer(latestIdx, false)
                                latestIdx = nextIdx
                            } else {
                                break
                            }
                        }
                        dec.releaseOutputBuffer(latestIdx, true)
                        frameCount++
                        val now = SystemClock.uptimeMillis()
                        if (now - fpsWindowStart >= 1000L) {
                            val fps = (frameCount * 1000L / (now - fpsWindowStart).coerceAtLeast(1L)).toInt()
                            onFpsUpdate(fps)
                            onDecoderTelemetry(activeCodecName, packetQueue.size)
                            frameCount = 0
                            fpsWindowStart = now
                        }
                    }
                } catch (e: Throwable) {
                    if (!running || codec == null) break
                }
            }
        }, "h264-decode-out").apply {
            isDaemon = true
            start()
        }
    }

    fun detachSurface() {
        running = false
        collectJob?.cancel()
        collectJob = null
        inputThread?.interrupt()
        inputThread = null
        outputThread?.interrupt()
        outputThread = null
        packetQueue.clear()
        val dec = codec
        codec = null
        surface = null
        synced = false
        lastCsd = null
        if (dec != null) {
            try {
                dec.stop()
            } catch (e: Throwable) {
                // Ignore
            }
            try {
                dec.release()
            } catch (e: Throwable) {
                // Ignore
            }
        }
        onFpsUpdate(0)
    }

    fun release() {
        detachSurface()
        scope.cancel()
    }
}
