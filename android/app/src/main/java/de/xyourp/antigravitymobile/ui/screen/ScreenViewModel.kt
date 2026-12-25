package de.xyourp.antigravitymobile.ui.screen

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.xyourp.antigravitymobile.data.AppRepository
import de.xyourp.antigravitymobile.net.ApiClient
import de.xyourp.antigravitymobile.net.MonitorInfo
import de.xyourp.antigravitymobile.net.UdpAudioPlayer
import de.xyourp.antigravitymobile.net.UdpVideoReceiver
import de.xyourp.antigravitymobile.net.VideoPacket
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Drives the live screen ("Screen" tab). Frames are collected from the
 * bridge via a binary WebSocket stream. Tap/scroll/type/key are sent
 * to the bridge (fire-and-forget).
 */
class ScreenViewModel(private val repo: AppRepository) : ViewModel() {

    private val _currentFrame = MutableStateFlow<Bitmap?>(null)
    val currentFrame: StateFlow<Bitmap?> = _currentFrame.asStateFlow()

    /** Hardware H.264 Annex-B video stream packets from desktop-helper (direct UDP 5002 or WS fallback). */
    val videoPackets: SharedFlow<VideoPacket> = repo.socket.video

    private val audioPlayer = UdpAudioPlayer()

    private val _audioEnabled = MutableStateFlow(true)
    val audioEnabled: StateFlow<Boolean> = _audioEnabled.asStateFlow()

    private val udpReceiver = UdpVideoReceiver(
        onVideoPacket = { pkt -> repo.socket.emitExternalVideo(pkt) },
        onUdpStateChanged = { active ->
            repo.socket.udpVideoActive = active
            repo.socket.send("""{"action":"udp_active","active":$active}""")
        },
        onAudioPacket = { buf, len -> audioPlayer.enqueue(buf, len) },
    )

    private val _gamepadActive = MutableStateFlow(false)
    /** True once a physical Bluetooth/USB-C controller sends live input (auto-hides touch overlay!). */
    val gamepadActive: StateFlow<Boolean> = _gamepadActive.asStateFlow()

    private val hardwareGamepad = HardwareGamepadController(
        scope = viewModelScope,
        onKeyHold = { key, down -> keyHold(key, down) },
        onRelMove = { dx, dy -> relMove(dx, dy) },
        onRelButton = { btn, down -> relButton(btn, down) },
        sensitivityProvider = { _gameProfile.value.cameraSensitivity },
        profileIdProvider = { _gameProfile.value.id },
        onGamepadActive = { if (!_gamepadActive.value) _gamepadActive.value = true },
    )

    fun clearGamepadActive() {
        _gamepadActive.value = false
    }

    private var lastAutoDetectedGame: String? = null

    // Auto LAN vs Remote (5G/Tailscale) quality memory: LAN defaults to crisp 超清 11M HEVC,
    // outside Tailscale/5G automatically switches to smooth 省流 720p30 — manual tweaks remembered per tier!
    private var preferredLanPreset = StreamQualityPreset.STREAM_60_HD
    private var preferredRemotePreset = StreamQualityPreset.STREAM_30_SAVER
    private var lastNetworkWasLan: Boolean? = null

    // Event-driven 60Hz camera delta coalescer: sleeps at 0.00% CPU when not swiping camera,
    // wakes instantly on finger move and sends 8-byte direct UDP 5002 packets every 16ms!
    private val pendingRelX = AtomicInteger(0)
    private val pendingRelY = AtomicInteger(0)
    private val relMoveSignal = Channel<Unit>(Channel.CONFLATED)
    @Volatile private var activeDecoderName: String = ""
    @Volatile private var activeDecoderQueue: Int = 0
    @Volatile private var lastStableDecFps: Int = 0

    /** Active streaming preset (default: ultra-low-latency 60fps H.264 hardware decode!). */
    private val _streamPreset = MutableStateFlow(StreamQualityPreset.STREAM_60_FAST)
    val streamPreset: StateFlow<StreamQualityPreset> = _streamPreset.asStateFlow()

    private val _liveFps = MutableStateFlow(0)
    val liveFps: StateFlow<Int> = _liveFps.asStateFlow()

    private val _gameMode = MutableStateFlow(false)
    val gameMode: StateFlow<Boolean> = _gameMode.asStateFlow()

    /** Standalone 3D camera swipe look mode (works even without virtual gamepad buttons!). */
    private val _cameraLookMode = MutableStateFlow(false)
    val cameraLookMode: StateFlow<Boolean> = _cameraLookMode.asStateFlow()

    private val _gameLibrary = MutableStateFlow(GameProfileLibrary())
    val gameLibrary: StateFlow<GameProfileLibrary> = _gameLibrary.asStateFlow()

    private val _gameProfile = MutableStateFlow(genshinPreset())
    val gameProfile: StateFlow<GameOverlayProfile> = _gameProfile.asStateFlow()

    private val _auto = MutableStateFlow(true)
    val autoRefresh: StateFlow<Boolean> = _auto.asStateFlow()

    private val _monitors = MutableStateFlow<List<MonitorInfo>>(emptyList())
    val monitors: StateFlow<List<MonitorInfo>> = _monitors.asStateFlow()

    private val _activeMonitor = MutableStateFlow(0)
    val activeMonitor: StateFlow<Int> = _activeMonitor.asStateFlow()

    /** True if desktop-helper.exe is connected for whole-desktop capture + native input. */
    private val _helperConnected = MutableStateFlow<Boolean?>(null)
    val helperConnected: StateFlow<Boolean?> = _helperConnected.asStateFlow()

    /** True if desktop-helper.exe is elevated (Administrator); false if standard user (UIPI blocks admin windows). */
    private val _helperElevated = MutableStateFlow<Boolean?>(null)
    val helperElevated: StateFlow<Boolean?> = _helperElevated.asStateFlow()

    /** True if this phone is authorized to inject remote mouse/keyboard input. */
    private val _inputAuthorized = MutableStateFlow<Boolean?>(null)
    val inputAuthorized: StateFlow<Boolean?> = _inputAuthorized.asStateFlow()

    /** Host OS platform reported by bridge ("win32" | "darwin" | "linux"). */
    private val _hostPlatform = MutableStateFlow<String?>(null)
    val hostPlatform: StateFlow<String?> = _hostPlatform.asStateFlow()

    /** Reported desktop-helper version (null means outdated pre-v2.1 helper running on PC!). */
    private val _helperVersion = MutableStateFlow<String?>(null)
    val helperVersion: StateFlow<String?> = _helperVersion.asStateFlow()

    /** Active video encoder reported by desktop-helper ("h264_nvenc" / "h264_amf" / "openh264" / "jpeg"). */
    private val _activeEncoder = MutableStateFlow<String?>(null)
    val activeEncoder: StateFlow<String?> = _activeEncoder.asStateFlow()

    /** True when the PC OS cursor is visible & unlocked (e.g. Genshin Map/Menu); false when hidden/locked in 3D camera mode. */
    private val _cursorFree = MutableStateFlow(false)
    val cursorFree: StateFlow<Boolean> = _cursorFree.asStateFlow()

    @Volatile private var lastAuthWarnMs: Long = 0L

    private val _active = MutableStateFlow(false)

    /** One-shot user-facing errors (e.g. input failed to reach the remote). */
    private val _errors = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val errors: SharedFlow<String> = _errors.asSharedFlow()

    val cursorSize: StateFlow<Int> = repo.cursorSize.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 32)
    val cursorAlpha: StateFlow<Float> = repo.cursorAlpha.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 1.0f)
    val cursorTilt: StateFlow<Float> = repo.cursorTilt.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 0f)
    val cursorOffsetY: StateFlow<Float> = repo.cursorOffsetY.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), 0f)
    val isMouseMode: StateFlow<Boolean> = repo.isMouseMode.stateIn(viewModelScope, kotlinx.coroutines.flow.SharingStarted.WhileSubscribed(5000), false)

    init {
        viewModelScope.launch {
            repo.socket.frames.collect { bitmap ->
                if (_active.value && _auto.value) {
                    _currentFrame.value = bitmap
                }
            }
        }

        repo.socket.events.onEach { msg ->
            when (msg.event) {
                "monitors_changed" -> loadMonitors()
                "cursor_mode" -> {
                    val free = runCatching {
                        msg.data?.jsonObject?.get("free")?.jsonPrimitive?.booleanOrNull
                    }.getOrNull()
                    if (free != null) _cursorFree.value = free
                }
                "game_detected" -> {
                    val prof = runCatching {
                        msg.data?.jsonObject?.get("profile")?.jsonPrimitive?.content
                    }.getOrNull()
                    if (!prof.isNullOrBlank()) applyAutoDetectedGame(prof)
                }
                "input_rejected" -> {
                    _inputAuthorized.value = false
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastAuthWarnMs > 4000L) {
                        lastAuthWarnMs = now
                        _errors.tryEmit("当前未配对，无法操控屏幕：请到「设置」扫码或输入电脑 6 位配对码")
                    }
                }
            }
        }.launchIn(viewModelScope)

        viewModelScope.launch {
            repo.gameOverlayJson.collect { raw ->
                if (!raw.isNullOrBlank()) {
                    // First try loading multi-game GameProfileLibrary (when JSON contains "profiles");
                    // otherwise gracefully migrate legacy single GameOverlayProfile preserving custom tweaks!
                    val loadedLib = (if (raw.contains("\"profiles\"")) {
                        runCatching { ApiClient.json.decodeFromString<GameProfileLibrary>(raw) }.getOrNull()
                    } else null)?.takeIf { it.profiles.isNotEmpty() }
                        ?: runCatching {
                            val legacy = ApiClient.json.decodeFromString<GameOverlayProfile>(raw)
                            if (legacy.items.isNotEmpty()) {
                                GameProfileLibrary().withUpdatedActive(legacy.copy(id = "genshin"))
                            } else null
                        }.getOrNull()
                    if (loadedLib != null) {
                        val norm = loadedLib.normalized()
                        _gameLibrary.value = norm
                        _gameProfile.value = norm.activeProfile()
                        if (norm.schemaVersion != loadedLib.schemaVersion) {
                            runCatching { repo.saveGameOverlayJson(ApiClient.json.encodeToString(norm)) }
                        }
                    }
                }
            }
        }

        viewModelScope.launch {
            repo.socket.connected.collect { isConn ->
                if (isConn && _active.value) {
                    applyAutoNetworkPreset()
                    pushStreamConfig(_streamPreset.value)
                    updateWatching()
                    loadMonitors()
                }
            }
        }

        viewModelScope.launch(Dispatchers.IO) {
            for (_sig in relMoveSignal) {
                while (isActive) {
                    val dx = pendingRelX.getAndSet(0)
                    val dy = pendingRelY.getAndSet(0)
                    if (dx == 0 && dy == 0) break
                    if (!udpReceiver.sendRelMove(dx, dy)) {
                        val token = repo.socket.deviceToken()
                        val payload = buildJsonObject {
                            put("action", "rel_move")
                            put("dx", dx)
                            put("dy", dy)
                            if (token.isNotBlank()) put("token", token)
                        }.toString()
                        repo.socket.send(payload)
                    }
                    delay(16)
                }
            }
        }

        viewModelScope.launch {
            while (true) {
                if (_active.value && _auto.value) {
                    repo.socket.send("""{"action":"watch_screen"}""")
                    val st = udpReceiver.drainStats()
                    val statsJson = buildJsonObject {
                        put("action", "stream_stats")
                        put("codec", activeDecoderName)
                        put("transport", if (st.active) "udp" else "tcp")
                        put("rxFps", (st.rxFrames + 1) / 2)
                        put("decFps", if (_liveFps.value > 0) _liveFps.value else lastStableDecFps)
                        put("fecHealed", st.fecHealed)
                        put("droppedFrames", st.droppedFrames)
                        put("queueSize", activeDecoderQueue)
                        put("preset", _streamPreset.value.shortLabel)
                    }.toString()
                    repo.socket.send(statsJson)
                }
                delay(2000)
            }
        }
    }

    private fun isLanHost(host: String): Boolean {
        val h = host.trim().lowercase()
        if (h.isEmpty() || h == "localhost" || h.endsWith(".local") || h.startsWith("127.")) return true
        if (h.startsWith("192.168.") || h.startsWith("10.")) return true
        if (h.startsWith("172.")) {
            val second = h.split('.').getOrNull(1)?.toIntOrNull() ?: return false
            return second in 16..31
        }
        // 100.64.0.0/10 (Tailscale CGNAT) and public IPs/domains are treated as remote WAN!
        return false
    }

    private fun applyAutoNetworkPreset() {
        val host = repo.socket.currentHost()
        if (host.isBlank()) return
        val isLan = isLanHost(host)
        if (lastNetworkWasLan != isLan) {
            lastNetworkWasLan = isLan
            val target = if (isLan) preferredLanPreset else preferredRemotePreset
            if (_streamPreset.value != target) {
                _streamPreset.value = target
                if (target.codec != "h264") _liveFps.value = 0
            }
        }
    }

    fun toggleAudio() {
        val next = !_audioEnabled.value
        _audioEnabled.value = next
        udpReceiver.sendAudioToggleNow(next)
        if (next && _active.value && _auto.value && _streamPreset.value.codec == "h264") {
            audioPlayer.start()
        } else {
            audioPlayer.stop()
        }
    }

    fun setActive(b: Boolean) {
        _active.value = b
        if (b) {
            applyAutoNetworkPreset()
            hardwareGamepad.attach()
        } else {
            hardwareGamepad.detach()
            _gamepadActive.value = false
            _liveFps.value = 0
        }
        updateWatching()
        if (b) {
            pushStreamConfig(_streamPreset.value)
            loadMonitors()
            viewModelScope.launch {
                delay(1500)
                if (_active.value && _monitors.value.size <= 1) loadMonitors()
            }
        }
    }

    fun setStreamPreset(preset: StreamQualityPreset) {
        _streamPreset.value = preset
        val host = repo.socket.currentHost()
        if (host.isNotBlank()) {
            if (isLanHost(host)) preferredLanPreset = preset else preferredRemotePreset = preset
        }
        if (preset.codec != "h264") _liveFps.value = 0
        pushStreamConfig(preset)
        updateWatching()
    }

    fun cycleStreamPreset() {
        val all = StreamQualityPreset.entries
        val next = all[(all.indexOf(_streamPreset.value) + 1) % all.size]
        setStreamPreset(next)
    }

    fun setGameMode(enabled: Boolean) {
        _gameMode.value = enabled
        if (enabled) _cameraLookMode.value = false
        // Entering Game Mode automatically switches to 60fps H.264 ultra-low-latency streaming!
        if (enabled && _streamPreset.value.codec != "h264") {
            setStreamPreset(StreamQualityPreset.STREAM_60_FAST)
        }
    }

    fun setCameraLookMode(enabled: Boolean) {
        _cameraLookMode.value = enabled
        if (enabled && _streamPreset.value.codec != "h264") {
            setStreamPreset(StreamQualityPreset.STREAM_60_FAST)
        }
    }

    fun updateGameProfile(profile: GameOverlayProfile) {
        _gameProfile.value = profile
        _gameLibrary.value = _gameLibrary.value.withUpdatedActive(profile)
    }

    fun persistGameProfile(profile: GameOverlayProfile) {
        val nextLib = _gameLibrary.value.withUpdatedActive(profile)
        _gameLibrary.value = nextLib
        _gameProfile.value = profile
        viewModelScope.launch {
            runCatching { repo.saveGameOverlayJson(ApiClient.json.encodeToString(nextLib)) }
        }
    }

    private fun applyAutoDetectedGame(profileId: String) {
        if (lastAutoDetectedGame == profileId) return
        lastAutoDetectedGame = profileId
        if (_gameProfile.value.id != profileId && _gameLibrary.value.profiles.any { it.id == profileId }) {
            selectGameProfile(profileId)
        }
    }

    fun selectGameProfile(profileId: String) {
        val nextLib = _gameLibrary.value.withActiveId(profileId)
        _gameLibrary.value = nextLib
        _gameProfile.value = nextLib.activeProfile()
        viewModelScope.launch {
            runCatching { repo.saveGameOverlayJson(ApiClient.json.encodeToString(nextLib)) }
        }
    }

    fun createCustomGameProfile() {
        val cur = _gameLibrary.value
        val customNum = cur.profiles.count { it.id.startsWith("custom_") } + 1
        val base = cur.activeProfile()
        val created = base.copy(
            id = "custom_${System.currentTimeMillis() % 100000}",
            presetName = "配置$customNum",
            icon = "🎮",
        )
        val nextLib = cur.copy(activeId = created.id, profiles = cur.profiles + created)
        _gameLibrary.value = nextLib
        _gameProfile.value = created
        viewModelScope.launch {
            runCatching { repo.saveGameOverlayJson(ApiClient.json.encodeToString(nextLib)) }
        }
    }

    fun deleteGameProfile(profileId: String) {
        if (builtinDefaultForId(profileId) != null) return // Keep built-in profiles safe
        val cur = _gameLibrary.value
        val remaining = cur.profiles.filterNot { it.id == profileId }
        if (remaining.isEmpty()) return
        val nextActive = if (cur.activeId == profileId) remaining.first().id else cur.activeId
        val nextLib = cur.copy(activeId = nextActive, profiles = remaining)
        _gameLibrary.value = nextLib
        _gameProfile.value = nextLib.activeProfile()
        viewModelScope.launch {
            runCatching { repo.saveGameOverlayJson(ApiClient.json.encodeToString(nextLib)) }
        }
    }

    fun resetActiveGameProfile() {
        val cur = _gameProfile.value
        val factory = builtinDefaultForId(cur.id) ?: return
        persistGameProfile(factory)
    }

    fun updateLiveFps(fps: Int) {
        _liveFps.value = fps
        if (fps > 0) lastStableDecFps = fps
    }

    fun registerDirectVideoSink(sink: ((VideoPacket) -> Unit)?) {
        repo.socket.directVideoSink = sink
    }

    fun updateDecoderTelemetry(codecName: String, queueSize: Int) {
        activeDecoderName = codecName
        activeDecoderQueue = queueSize
    }

    fun requestKeyframe() {
        repo.socket.send("""{"action":"request_keyframe"}""")
    }

    private fun pushStreamConfig(preset: StreamQualityPreset) {
        val payload = buildJsonObject {
            put("action", "video_config")
            put("codec", preset.codec)
            put("fps", preset.fps)
            put("bitrateKbps", preset.bitrateKbps)
            put("maxW", preset.maxW)
        }.toString()
        repo.socket.send(payload)
    }

    /** Ultra-low-latency WS press/release keyboard hold for game controls (WASD/E/Q/Space/1-4 + Alt/Ctrl/Shift combos). */
    fun keyHold(
        key: String,
        down: Boolean,
        ctrl: Boolean = false,
        alt: Boolean = false,
        shift: Boolean = false,
    ) {
        val token = repo.socket.deviceToken()
        val payload = buildJsonObject {
            put("action", "key")
            put("key", key)
            put("down", down)
            if (ctrl) put("ctrl", true)
            if (alt) put("alt", true)
            if (shift) put("shift", true)
            if (token.isNotBlank()) put("token", token)
        }.toString()
        repo.socket.send(payload)
    }

    /** Event-driven 60Hz coalesced relative mouse delta for 3D camera rotation (8-byte direct UDP 5002!). */
    fun relMove(dx: Int, dy: Int) {
        if (dx == 0 && dy == 0) return
        pendingRelX.addAndGet(dx)
        pendingRelY.addAndGet(dy)
        relMoveSignal.trySend(Unit)
    }

    /** Ultra-low-latency WS mouse button press/release without warping 3D game cursor. */
    fun relButton(button: String, down: Boolean) {
        val token = repo.socket.deviceToken()
        val payload = buildJsonObject {
            put("action", "rel_button")
            put("button", button)
            put("down", down)
            if (token.isNotBlank()) put("token", token)
        }.toString()
        repo.socket.send(payload)
    }

    fun loadMonitors() {
        viewModelScope.launch {
            runCatching { repo.api.screenMonitors() }.onSuccess { resp ->
                if (resp.monitors.isNotEmpty()) {
                    _monitors.value = resp.monitors
                }
                _activeMonitor.value = resp.activeMonitor
                _helperConnected.value = resp.connected
                _helperVersion.value = resp.helperVersion
                _activeEncoder.value = resp.encoder
                if (resp.cursorFree != null) _cursorFree.value = resp.cursorFree
                if (!resp.detectedGame.isNullOrBlank()) applyAutoDetectedGame(resp.detectedGame)
                if (resp.platform != null) {
                    _hostPlatform.value = resp.platform
                }
                if (resp.authorized != null) {
                    _inputAuthorized.value = resp.authorized
                }
                if (resp.connected && resp.elevated != null) {
                    _helperElevated.value = resp.elevated
                } else if (!resp.connected) {
                    _helperElevated.value = null
                }
            }
        }
    }

    fun selectMonitor(index: Int) {
        _activeMonitor.value = index
        viewModelScope.launch {
            runCatching { repo.api.selectMonitor(index) }
                .onSuccess { resp ->
                    if (resp.monitors.isNotEmpty()) _monitors.value = resp.monitors
                    _activeMonitor.value = resp.activeMonitor
                }
                .onFailure {
                    _errors.tryEmit("切换显示器失败，请确认桌面助手正在运行")
                    loadMonitors()
                }
        }
    }

    fun setMouseMode(b: Boolean) {
        viewModelScope.launch { repo.saveIsMouseMode(b) }
    }

    fun toggleAuto() {
        _auto.value = !_auto.value
        updateWatching()
    }

    /** Tells both the local decoder and the PC bridge whether the Screen tab is active,
     * so the bridge stops pushing screen frames the instant the user switches away. */
    private fun updateWatching() {
        val watching = _active.value && _auto.value
        repo.socket.screenWatching = watching
        repo.socket.send(if (watching) """{"action":"watch_screen"}""" else """{"action":"unwatch_screen"}""")
        val wantUdp = watching && _streamPreset.value.codec == "h264"
        if (wantUdp) {
            udpReceiver.audioEnabled = _audioEnabled.value
            if (_audioEnabled.value) audioPlayer.start() else audioPlayer.stop()
            val host = repo.socket.currentHost()
            if (host.isNotBlank()) udpReceiver.start(host)
        } else {
            audioPlayer.stop()
            udpReceiver.stop()
        }
    }

    override fun onCleared() {
        hardwareGamepad.detach()
        audioPlayer.stop()
        udpReceiver.stop()
        super.onCleared()
    }

    fun refreshNow() {
        repo.socket.send("""{"action":"watch_screen"}""")
        loadMonitors()
    }

    fun click(nx: Float, ny: Float) = input { repo.api.screenClick(nx.toDouble(), ny.toDouble()) }

    private data class MouseEvent(
        val type: String, val nx: Double, val ny: Double,
        val button: String, val dx: Double?, val dy: Double?,
    )

    /**
     * All mouse events go through one queue drained by a single coroutine, so
     * mousePressed/mouseReleased can never arrive at the PC out of order (each
     * event used to be its own parallel HTTP call — a release overtaking its
     * press left the remote button stuck down). Button presses/releases are
     * retried; a release that still fails is surfaced instead of swallowed.
     */
    private val mouseQueue = Channel<MouseEvent>(Channel.UNLIMITED)

    init {
        viewModelScope.launch {
            for (e in mouseQueue) {
                val send: suspend () -> Unit = {
                    repo.api.screenMouse(e.type, e.nx, e.ny, e.button, e.dx, e.dy)
                }
                if (e.type == "mouseMoved") {
                    runCatching { send() }
                } else if (!attempt(send)) {
                    _errors.tryEmit("鼠标${if (e.type == "mousePressed") "按下" else "释放"}未能发送到电脑")
                }
            }
        }
    }

    @Volatile private var lastMoveSentMs: Long = 0L

    fun mouse(type: String, nx: Float, ny: Float, button: String = "none", dx: Float? = null, dy: Float? = null) {
        val now = android.os.SystemClock.uptimeMillis()
        // Throttle high-frequency pointer moves to ~40Hz so dragging stays silky smooth without backlog;
        // press/release events are NEVER throttled.
        if (type == "mouseMoved" && now - lastMoveSentMs < 25L) return
        if (type == "mouseMoved") lastMoveSentMs = now

        val token = repo.socket.deviceToken()
        val wsPayload = buildJsonObject {
            put("action", "mouse")
            put("type", type)
            put("x", nx.toDouble())
            put("y", ny.toDouble())
            put("button", button)
            if (token.isNotBlank()) put("token", token)
        }.toString()
        // Prefer the open WebSocket (strict FIFO TCP order + <10ms latency for smooth window dragging).
        if (repo.socket.send(wsPayload)) return

        // Fallback to HTTP queue when WS is temporarily reconnecting.
        mouseQueue.trySend(MouseEvent(type, nx.toDouble(), ny.toDouble(), button, dx?.toDouble(), dy?.toDouble()))
    }

    fun scroll(nx: Float, ny: Float, deltaY: Float) = input { repo.api.screenScroll(nx.toDouble(), ny.toDouble(), deltaY.toDouble()) }
    fun type(text: String) = guarded("无法发送文本到电脑") { repo.api.screenType(text) }
    fun key(name: String, ctrl: Boolean = false, alt: Boolean = false, shift: Boolean = false, meta: Boolean = false) =
        guarded("无法发送按键到电脑") { repo.api.screenKey(name, ctrl, alt, shift, meta) }

    /**
     * Type [text] then press Enter — the common "send a message to the agent".
     * Each step is retried independently so a half-delivered Send never re-types
     * the text; if either step still can't reach the remote, the user is told.
     */
    fun submit(text: String) {
        viewModelScope.launch {
            if (!attempt { repo.api.screenType(text) }) {
                _errors.tryEmit("无法将消息发送到电脑")
                return@launch
            }
            if (!attempt { repo.api.screenKey("Enter") }) {
                _errors.tryEmit("文本已输入，但回车键未能发送到电脑")
            }
        }
    }

    /** Run [block], retrying once after a short delay. Returns true if it succeeded. */
    private suspend fun attempt(block: suspend () -> Unit): Boolean {
        if (runCatching { block() }.isSuccess) return true
        delay(300)
        return runCatching { block() }.isSuccess
    }

    /** Fire-and-forget for non-critical input, but ALWAYS surface pairing/403 errors so screen never fails silently. */
    private fun input(block: suspend () -> Unit) {
        viewModelScope.launch {
            runCatching { block() }.onFailure { err ->
                val msg = err.message.orEmpty()
                if (msg.contains("403") || msg.contains("pairing_required", ignoreCase = true)) {
                    _inputAuthorized.value = false
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - lastAuthWarnMs > 4000L) {
                        lastAuthWarnMs = now
                        _errors.tryEmit("当前未配对，无法操控屏幕：请到「设置」扫码或输入电脑 6 位配对码")
                    }
                }
            }
        }
    }

    /**
     * Run a critical input action (typing/keys), retrying once, and surface
     * [errorMsg] to the user if it still doesn't reach the remote — so a dropped
     * keystroke is never silent.
     */
    private fun guarded(errorMsg: String, block: suspend () -> Unit) {
        viewModelScope.launch {
            if (!attempt(block)) _errors.tryEmit(errorMsg)
        }
    }
}
