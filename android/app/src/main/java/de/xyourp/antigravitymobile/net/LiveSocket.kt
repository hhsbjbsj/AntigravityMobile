package de.xyourp.antigravitymobile.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.xyourp.antigravitymobile.data.ConnectionSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.util.concurrent.TimeUnit

/** One decoded `{event,data,ts}` frame from the bridge WebSocket. */
data class SocketMessage(val event: String, val data: JsonElement?)

/** One H.264 or HEVC (H.265) access unit demuxed from the binary stream. */
data class VideoPacket(val keyframe: Boolean, val data: ByteArray, val isHevc: Boolean = false)

/**
 * WebSocket client for the bridge. Single connection, shared on the same port as
 * REST. Auto-reconnects with exponential backoff capped at 30s (per constraints).
 */
class LiveSocket(private val scope: CoroutineScope) {

    private val client = OkHttpClient.Builder()
        .proxy(java.net.Proxy.NO_PROXY) // Direct route for LAN & Tailscale (never hijack via local HTTP proxy!)
        .connectTimeout(12, TimeUnit.SECONDS) // Tolerates cold Tailscale DERP wake-up on 5G
        .readTimeout(0, TimeUnit.MILLISECONDS) // long-lived
        .writeTimeout(10, TimeUnit.SECONDS)
        .pingInterval(12, TimeUnit.SECONDS) // fast dead-link detection without false drops on high-latency DERP
        .retryOnConnectionFailure(true)
        .build()

    private val _events = MutableSharedFlow<SocketMessage>(extraBufferCapacity = 64)
    val events: SharedFlow<SocketMessage> = _events.asSharedFlow()

    private val _frames = MutableSharedFlow<Bitmap>(
        extraBufferCapacity = 2,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val frames: SharedFlow<Bitmap> = _frames.asSharedFlow()

    private val _video = MutableSharedFlow<VideoPacket>(
        extraBufferCapacity = 32,
        onBufferOverflow = kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
    )
    val video: SharedFlow<VideoPacket> = _video.asSharedFlow()

    private val _connected = MutableStateFlow(false)
    val connected: StateFlow<Boolean> = _connected.asStateFlow()

    /**
     * The bridge pushes the desktop capture stream (~20fps JPEG/H.264) to every
     * connected client unconditionally — it has no concept of "nobody's watching".
     * Decoding each frame is the expensive part (full-res JPEG decode on every
     * message), so gate it here on whether the Screen tab is actually visible
     * *and* the app is foregrounded. Otherwise the phone burns CPU decoding a
     * video stream nobody is looking at, even while backgrounded.
     */
    @Volatile var screenWatching: Boolean = false
    @Volatile var appForeground: Boolean = true
    /** True while direct Rust -> Android UDP 5002 video stream is actively delivering H.264 frames. */
    @Volatile var udpVideoActive: Boolean = false
    /** Zero-hop direct video packet sink registered by active H264SurfaceView decoder. */
    @Volatile var directVideoSink: ((VideoPacket) -> Unit)? = null

    /**
     * Conflated latest-frame inbox for raw JPEG packets (offloads BitmapFactory
     * decoding off OkHttp's single WS reader thread so slow decodes never stall
     * socket reads or pile up stale frames).
     */
    private val jpegInbox = Channel<ByteArray>(Channel.CONFLATED)

    private var webSocket: WebSocket? = null
    private var loopJob: Job? = null
    private var netChangeJob: Job? = null
    private var current: ConnectionSettings? = null
    @Volatile private var lastRxAtMs: Long = 0L

    /**
     * Optional failover callback invoked after consecutive connection failures so
     * AppRepository can probe saved Tailscale/LAN routes or UDP discovery and
     * transparently switch to whichever address is currently reachable.
     */
    @Volatile var onFailoverNeeded: (suspend (ConnectionSettings) -> Boolean)? = null

    init {
        scope.launch(Dispatchers.Default) {
            for (raw in jpegInbox) {
                if (!screenWatching || !appForeground) continue
                val offset = if (raw.isNotEmpty() && (raw[0].toInt() and 0xFF) == 0x4A) 1 else 0
                if (raw.size <= offset) continue
                runCatching {
                    BitmapFactory.decodeByteArray(raw, offset, raw.size - offset)
                }.getOrNull()?.let { _frames.tryEmit(it) }
            }
        }
    }

    fun connect(settings: ConnectionSettings) {
        if (settings == current && loopJob?.isActive == true) return
        stop()
        current = settings
        if (!settings.isConfigured) return
        loopJob = scope.launch { runWithBackoff(settings) }
    }

    /** Forces an immediate clean reconnect (evicts stale TCP sockets from old VPN/Wi-Fi routes). */
    fun reconnectNow() {
        val s = current ?: return
        runCatching { client.connectionPool.evictAll() }
        stop()
        connect(s)
    }

    /**
     * Called by Android's ConnectivityManager whenever Wi-Fi, 5G, or Tailscale VPN
     * changes state. Debounces briefly (400ms) for the new route to settle, evicts
     * zombie sockets bound to the previous interface, and reconnects immediately
     * when [force] is true (e.g. active network lost / VPN toggled) or disconnected.
     */
    fun onNetworkChanged(force: Boolean = false) {
        val s = current ?: return
        if (!s.isConfigured) return
        netChangeJob?.cancel()
        netChangeJob = scope.launch {
            delay(400)
            runCatching { client.connectionPool.evictAll() }
            if (force || !_connected.value) {
                stop()
                connect(s)
            }
        }
    }

    /** If app resumes and socket is disconnected or silent >15s, immediately heal it. */
    fun ensureHealthy() {
        val s = current ?: return
        if (!s.isConfigured) return
        val silentMs = android.os.SystemClock.uptimeMillis() - lastRxAtMs
        if (!_connected.value || silentMs > 15_000L) {
            reconnectNow()
        }
    }

    fun stop() {
        loopJob?.cancel()
        loopJob = null
        webSocket?.cancel()
        webSocket = null
        _connected.value = false
    }

    private suspend fun runWithBackoff(settings: ConnectionSettings) {
        var backoffMs = 500L
        var consecutiveFailures = 0
        while (true) {
            val opened = openOnce(settings)
            if (opened) {
                backoffMs = 500L
                consecutiveFailures = 0
            } else {
                consecutiveFailures++
                // After 2 failed attempts (and every 4 thereafter), try automatic
                // LAN <-> Tailscale failover so turning Tailscale on/off never strands the app.
                if (consecutiveFailures == 2 || (consecutiveFailures > 2 && consecutiveFailures % 4 == 0)) {
                    val switched = runCatching { onFailoverNeeded?.invoke(settings) == true }.getOrDefault(false)
                    if (switched) return // SettingsStore update will immediately trigger connect(newSettings)
                }
            }
            // Fast cap at 4s (instead of 30s) so reconnecting feels instant once PC/Tailscale is back.
            delay(backoffMs)
            backoffMs = (backoffMs * 2).coerceAtMost(4_000L)
        }
    }

    /** Opens a socket and suspends until it closes or fails. Returns true if it opened. */
    private suspend fun openOnce(settings: ConnectionSettings): Boolean {
        var everOpen = false
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        val listener = object : WebSocketListener() {
            override fun onOpen(ws: WebSocket, response: Response) {
                everOpen = true
                lastRxAtMs = android.os.SystemClock.uptimeMillis()
                _connected.value = true
            }

            override fun onMessage(ws: WebSocket, text: String) {
                lastRxAtMs = android.os.SystemClock.uptimeMillis()
                emit(text)
            }

            override fun onMessage(ws: WebSocket, bytes: ByteString) {
                lastRxAtMs = android.os.SystemClock.uptimeMillis()
                val b = bytes.toByteArray()
                if (b.isEmpty()) return
                // Cheap tag check happens regardless, but skip the actual decode
                // (the expensive part) unless someone is actually watching.
                if (!screenWatching || !appForeground) return
                when (b[0].toInt() and 0xFF) {
                    0x4A -> { // 'J' tagged JPEG — hand off to conflated background decoder (never block WS reader)
                        jpegInbox.trySend(b)
                    }
                    0x48 -> { // 'H' H.264: [0x48, keyflag, ...annexb]
                        if (!udpVideoActive && b.size > 2) {
                            val pkt = VideoPacket(b[1].toInt() == 1, b.copyOfRange(2, b.size), isHevc = false)
                            val sink = directVideoSink
                            if (sink != null) sink(pkt) else _video.tryEmit(pkt)
                        }
                    }
                    0x49 -> { // 'I' HEVC (H.265): [0x49, keyflag, ...annexb]
                        if (!udpVideoActive && b.size > 2) {
                            val pkt = VideoPacket(b[1].toInt() == 1, b.copyOfRange(2, b.size), isHevc = true)
                            val sink = directVideoSink
                            if (sink != null) sink(pkt) else _video.tryEmit(pkt)
                        }
                    }
                    else -> { // legacy untagged JPEG
                        jpegInbox.trySend(b)
                    }
                }
            }

            override fun onClosing(ws: WebSocket, code: Int, reason: String) {
                ws.close(1000, null)
            }

            override fun onClosed(ws: WebSocket, code: Int, reason: String) {
                _connected.value = false
                if (!gate.isCompleted) gate.complete(Unit)
            }

            override fun onFailure(ws: WebSocket, t: Throwable, response: Response?) {
                _connected.value = false
                if (!gate.isCompleted) gate.complete(Unit)
            }
        }
        val req = Request.Builder().url(settings.wsUrl).build()
        val ws = client.newWebSocket(req, listener)
        webSocket = ws
        try {
            gate.await()
        } finally {
            ws.cancel()
            if (webSocket === ws) webSocket = null
        }
        return everOpen
    }

    fun send(text: String): Boolean {
        return webSocket?.send(text) == true
    }

    fun deviceToken(): String = current?.deviceToken.orEmpty()

    fun currentHost(): String = current?.host.orEmpty()

    fun emitExternalVideo(pkt: VideoPacket) {
        if (screenWatching && appForeground) {
            val sink = directVideoSink
            if (sink != null) {
                sink(pkt)
            } else {
                _video.tryEmit(pkt)
            }
        }
    }

    private fun emit(text: String) {
        runCatching {
            val obj = ApiClient.json.parseToJsonElement(text).jsonObject
            val event = obj["event"]?.jsonPrimitive?.content ?: return
            _events.tryEmit(SocketMessage(event, obj["data"]))
        }
    }
}
