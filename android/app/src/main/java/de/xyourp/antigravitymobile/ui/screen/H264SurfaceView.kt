package de.xyourp.antigravitymobile.ui.screen

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.SystemClock
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import de.xyourp.antigravitymobile.net.VideoPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream

/**
 * Moonlight / scrcpy-architecture zero-copy hardware H.264 decoder on Android SurfaceView:
 *
 * 1. Explicit Annex-B NALU parser splits SPS (type 7) + PPS (type 8) from IDR/VCL slices and
 *    submits CSD with `MediaCodec.BUFFER_FLAG_CODEC_CONFIG` (Moonlight MediaCodecDecoderRenderer pattern).
 * 2. True dual-thread pipeline (dedicated Input Feeder + dedicated Output Renderer) so output
 *    presentation NEVER stalls input submission and frames render immediately (`releaseOutputBuffer(idx, true)`).
 * 3. Vendor ultra-low-latency decoder keys (Android 11+ `KEY_LOW_LATENCY`, Qualcomm QTI, MediaTek,
 *    HiSilicon) with graceful fallback if a chipset rejects vendor extensions.
 * 4. Latency-drift protection: if incoming packets ever back up behind a fresh IDR keyframe,
 *    older queued frames are flushed instantly so glass-to-glass latency stays pinned to real-time.
 */
@Composable
fun H264SurfaceView(
    videoFlow: SharedFlow<VideoPacket>,
    widthHint: Int,
    heightHint: Int,
    onNeedKeyframe: () -> Unit,
    onFpsUpdate: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val controller = remember {
        H264DecoderController(
            videoFlow = videoFlow,
            onNeedKeyframe = onNeedKeyframe,
            onFpsUpdate = onFpsUpdate,
        )
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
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
    val csd: ByteArray?,   // Combined Annex-B SPS + PPS NALUs (queued with BUFFER_FLAG_CODEC_CONFIG)
    val frame: ByteArray,  // Remaining VCL NALUs (IDR or P-slice)
    val isIdr: Boolean,
)

/**
 * Splits an Annex-B H.264 access unit into Codec-Specific Data (SPS/PPS) and video slice data.
 * Strips AUD (NAL type 9) so Qualcomm/MediaTek hardware decoders never choke on delimiter NALs.
 */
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
            9 -> {
                // AUD delimiter — skip (some Android hardware decoders stall on standalone AUDs)
            }
            7, 8 -> {
                // SPS (7) / PPS (8) -> codec config buffer
                csdOut.write(data, s, e - s)
            }
            5 -> {
                sawIdr = true
                vclOut.write(data, s, e - s)
            }
            else -> {
                vclOut.write(data, s, e - s)
            }
        }
    }

    val csdBytes = if (csdOut.size() > 0) csdOut.toByteArray() else null
    val vclBytes = if (vclOut.size() > 0) vclOut.toByteArray() else data
    return ParsedAccessUnit(csd = csdBytes, frame = vclBytes, isIdr = sawIdr || hintKey)
}

private class H264DecoderController(
    private val videoFlow: SharedFlow<VideoPacket>,
    private val onNeedKeyframe: () -> Unit,
    private val onFpsUpdate: (Int) -> Unit,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // Strict bounded queue (6 frames = 100ms max!): if decoder ever falls >100ms behind live,
    // collectJob immediately drains stale frames & snaps to the next clean IDR keyframe!
    private val packetQueue = Channel<VideoPacket>(capacity = 6)

    @Volatile private var surface: Surface? = null
    @Volatile private var codec: MediaCodec? = null
    @Volatile private var synced: Boolean = false
    @Volatile private var lastCsd: ByteArray? = null

    private var collectJob: Job? = null
    private var inputJob: Job? = null
    private var outputJob: Job? = null

    private fun buildDecoder(s: Surface, w: Int, h: Int): MediaCodec? {
        // Attempt 1: Full Moonlight vendor ultra-low-latency profile
        val full = runCatching {
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_OPERATING_RATE, Short.MAX_VALUE.toInt())
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
                // Moonlight vendor low-latency hints (Qualcomm Snapdragon / MediaTek / HiSilicon)
                setInteger("vendor.qti-ext-dec-low-latency.enable", 1)
                setInteger("vendor.low-latency.enable", 1)
                setInteger("vendor.hisi-ext-low-latency-video-dec.video-scene-for-low-latency-req", 1)
            }
            c.configure(fmt, s, null, 0)
            c.start()
            c
        }.getOrNull()
        if (full != null) return full

        // Attempt 2: Standard Android low-latency profile (without vendor keys)
        return runCatching {
            val c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
                }
                setInteger(MediaFormat.KEY_PRIORITY, 0)
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
            }
            c.configure(fmt, s, null, 0)
            c.start()
            c
        }.getOrNull()
    }

    private fun submitBuffer(dec: MediaCodec, bytes: ByteArray, flags: Int): Boolean {
        val inIdx = dec.dequeueInputBuffer(15_000L)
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
        onNeedKeyframe()

        // 1. Collector: strict 100ms latency cap — if queue ever fills (6 frames), immediately
        //    flush stale frames and resync on the next IDR so lag NEVER accumulates!
        collectJob = scope.launch {
            videoFlow.collect { pkt ->
                if (pkt.keyframe) {
                    // Fresh IDR arrived: drain any older queued frames so we jump straight to live!
                    while (packetQueue.tryReceive().isSuccess) { /* drop stale */ }
                }
                if (!packetQueue.trySend(pkt).isSuccess) {
                    while (packetQueue.tryReceive().isSuccess) { /* drop stale */ }
                    synced = false
                    if (pkt.keyframe) {
                        packetQueue.trySend(pkt)
                    } else {
                        onNeedKeyframe()
                    }
                }
            }
        }

        // 2. Dedicated INPUT thread (scrcpy/Moonlight pattern): feeds SPS/PPS + VCL slices continuously
        inputJob = scope.launch {
            var lastKeyRequestMs = 0L
            while (isActive) {
                val pkt = runCatching { packetQueue.receive() }.getOrNull() ?: break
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

                runCatching {
                    // Queue SPS/PPS ONLY once (or if SPS/PPS actually changed!) — re-queuing CSD
                    // on every IDR forces Android MediaCodec to flush/re-init its pipeline repeatedly.
                    val csd = au.csd
                    val prevCsd = lastCsd
                    if (csd != null && (prevCsd == null || !csd.contentEquals(prevCsd))) {
                        if (submitBuffer(dec, csd, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)) {
                            lastCsd = csd
                        }
                    }

                    val frameFlags = if (au.isIdr) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0
                    submitBuffer(dec, au.frame, frameFlags)
                }.onFailure {
                    synced = false
                    lastCsd = null
                    runCatching { dec.flush() }
                    onNeedKeyframe()
                }
            }
        }

        // 3. Dedicated OUTPUT thread (scrcpy/Moonlight skip-to-latest): if multiple decoded frames
        //    are ready simultaneously, skip older ones (render=false) and render ONLY the newest!
        outputJob = scope.launch {
            val info = MediaCodec.BufferInfo()
            var frameCount = 0
            var fpsWindowStart = SystemClock.uptimeMillis()

            while (isActive) {
                val dec = codec ?: break
                try {
                    var latestIdx = dec.dequeueOutputBuffer(info, 10_000L)
                    if (latestIdx >= 0) {
                        // Drain any additional ready frames immediately, skipping stale intermediate ones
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
                            frameCount = 0
                            fpsWindowStart = now
                        }
                    }
                } catch (_e: Throwable) {
                    // Transient flush or surface teardown — loop exits cleanly if detached
                    if (!isActive || codec == null) break
                }
            }
        }
    }

    fun detachSurface() {
        collectJob?.cancel()
        collectJob = null
        inputJob?.cancel()
        inputJob = null
        outputJob?.cancel()
        outputJob = null
        while (packetQueue.tryReceive().isSuccess) { /* drain stale packets */ }
        val dec = codec
        codec = null
        surface = null
        synced = false
        lastCsd = null
        if (dec != null) {
            runCatching { dec.stop() }
            runCatching { dec.release() }
        }
        onFpsUpdate(0)
    }

    fun release() {
        detachSurface()
        scope.cancel()
    }
}
