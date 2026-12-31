package de.xyourp.antigravitymobile.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.xyourp.antigravitymobile.data.AppRepository
import de.xyourp.antigravitymobile.data.ConnectionSettings
import de.xyourp.antigravitymobile.net.ApiClient
import de.xyourp.antigravitymobile.net.AppUpdater
import de.xyourp.antigravitymobile.net.DiscoveredHost
import de.xyourp.antigravitymobile.net.LanDiscovery
import de.xyourp.antigravitymobile.net.ReleaseUpdateInfo
import de.xyourp.antigravitymobile.net.WakeOnLan
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

sealed interface TestResult {
    data object Idle : TestResult
    data object Testing : TestResult
    data class Success(val message: String) : TestResult
    data class Failure(val message: String) : TestResult
}

sealed interface UpdateUiState {
    data object Idle : UpdateUiState
    data object Checking : UpdateUiState
    data class UpToDate(val latest: String) : UpdateUiState
    data class Available(val info: ReleaseUpdateInfo) : UpdateUiState
    data class Downloading(val progress: Int) : UpdateUiState
    data class Error(val message: String) : UpdateUiState
}

data class SettingsUiState(
    val host: String = "",
    val restPort: String = "5000",
    val wsPort: String = "5000",
    val loaded: Boolean = false,
    val test: TestResult = TestResult.Idle,
    val saved: Boolean = false,
    val cursorSize: Float = 32f,
    val cursorAlpha: Float = 1.0f,
    val cursorTilt: Float = 0f,
    val cursorOffsetY: Float = 0f,
    val paired: Boolean = false,
    val pairCode: String = "",
    val pairing: Boolean = false,
    val pairError: String? = null,
    val clipboardMessage: String? = null,
    val keepAliveEnabled: Boolean = false,
    val hostKeepAwake: Boolean = true,
    val hostKeepAwakeAvailable: Boolean = false,
    val discoveredHosts: List<DiscoveredHost> = emptyList(),
    val discovering: Boolean = false,
    val updateState: UpdateUiState = UpdateUiState.Idle,
    val hostMac: String = "",
    val powerBusy: Boolean = false,
    val powerMessage: String? = null,
    val powerOk: Boolean = true,
    val scheduledShutdownAt: Long? = null,
    val hostAutoStart: Boolean = false,
    val hostAutoStartAvailable: Boolean = false,
)

class SettingsViewModel(private val repo: AppRepository) : ViewModel() {

    private val _state = MutableStateFlow(SettingsUiState())
    val state: StateFlow<SettingsUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            val s = repo.settings.first()
            val size = repo.cursorSize.first()
            val alpha = repo.cursorAlpha.first()
            val tilt = repo.cursorTilt.first()
            val offsetY = repo.cursorOffsetY.first()
            val keepAlive = repo.keepAliveEnabled.first()
            val savedMac = repo.hostMac.first()
            _state.value = _state.value.copy(
                host = s.host,
                restPort = s.restPort.toString(),
                wsPort = s.wsPort.toString(),
                cursorSize = size.toFloat(),
                cursorAlpha = alpha,
                cursorTilt = tilt,
                cursorOffsetY = offsetY,
                paired = s.deviceToken.isNotBlank(),
                keepAliveEnabled = keepAlive,
                hostMac = savedMac,
                loaded = true,
            )
            // Query live host keep-awake (anti-sleep) status if bridge is reachable
            runCatching { repo.api.screenMonitors() }.onSuccess { resp ->
                if (resp.connected) {
                    _state.value = _state.value.copy(
                        hostKeepAwake = resp.keepAwake ?: true,
                        hostKeepAwakeAvailable = true,
                    )
                }
            }
            refreshPowerStatus()
        }
        // Keep UI MAC synced whenever host_endpoints updates DataStore in the background
        viewModelScope.launch {
            repo.hostMac.collect { mac ->
                if (mac.isNotBlank() && _state.value.hostMac.isBlank()) {
                    _state.value = _state.value.copy(hostMac = mac)
                }
            }
        }
        // Automatically refresh host power/auto-start/keep-awake state whenever PC reconnects!
        viewModelScope.launch {
            repo.socket.connected.collect { isConn ->
                if (isConn) {
                    refreshPowerStatus()
                }
            }
        }
    }

    fun onHostMac(v: String) {
        _state.value = _state.value.copy(hostMac = v.trim().uppercase(), powerMessage = null)
    }

    fun refreshPowerStatus() {
        viewModelScope.launch {
            runCatching { repo.api.powerStatus() }.onSuccess { st ->
                val learned = st.mac?.takeIf { it.isNotBlank() }?.uppercase()
                if (learned != null) {
                    repo.saveHostMac(learned)
                }
                _state.value = _state.value.copy(
                    hostMac = learned ?: _state.value.hostMac,
                    scheduledShutdownAt = st.scheduledShutdownAt,
                    hostAutoStart = st.autoStart ?: _state.value.hostAutoStart,
                    hostAutoStartAvailable = st.autoStart != null,
                )
            }
            runCatching { repo.api.screenMonitors() }.onSuccess { resp ->
                if (resp.connected) {
                    _state.value = _state.value.copy(
                        hostKeepAwake = resp.keepAwake ?: true,
                        hostKeepAwakeAvailable = true,
                    )
                }
            }
        }
    }

    fun setHostAutoStart(enabled: Boolean) {
        if (_state.value.powerBusy) return
        val prev = _state.value.hostAutoStart
        _state.value = _state.value.copy(hostAutoStart = enabled, powerBusy = true, powerMessage = null)
        viewModelScope.launch {
            runCatching { repo.api.setHostAutoStart(enabled) }
                .onSuccess { res ->
                    if (res.success) {
                        _state.value = _state.value.copy(
                            hostAutoStart = res.autoStart ?: enabled,
                            hostAutoStartAvailable = true,
                            powerBusy = false,
                            powerOk = true,
                            powerMessage = res.message ?: if (enabled) "已开启电脑开机自启" else "已关闭电脑开机自启",
                        )
                    } else {
                        _state.value = _state.value.copy(
                            hostAutoStart = prev,
                            powerBusy = false,
                            powerOk = false,
                            powerMessage = res.error ?: "开机自启设置失败",
                        )
                    }
                }
                .onFailure { err ->
                    val raw = err.message.orEmpty()
                    val hint = when {
                        raw.contains("403") -> "请先完成 6 位配对码配对"
                        raw.contains("404") -> "请先重启一次电脑端脚本以启用开机自启开关"
                        else -> raw.ifBlank { "无法连接电脑" }
                    }
                    _state.value = _state.value.copy(
                        hostAutoStart = prev,
                        powerBusy = false,
                        powerOk = false,
                        powerMessage = "开机自启设置失败：$hint",
                    )
                }
        }
    }

    fun wakePc() {
        val rawMac = _state.value.hostMac.trim()
        if (rawMac.isBlank()) {
            _state.value = _state.value.copy(
                powerOk = false,
                powerMessage = "尚未获取到电脑网卡 MAC 地址：请先在电脑开机状态下连过一次，或手动填入 MAC 地址。",
            )
            return
        }
        _state.value = _state.value.copy(powerBusy = true, powerMessage = null)
        viewModelScope.launch {
            val res = WakeOnLan.send(rawMac)
            res.onSuccess { pretty ->
                repo.saveHostMac(pretty)
                _state.value = _state.value.copy(
                    hostMac = pretty,
                    powerBusy = false,
                    powerOk = true,
                    powerMessage = "已向 $pretty 发送局域网唤醒包（WoL），电脑约 10–30 秒后开机上线！",
                )
            }.onFailure { err ->
                _state.value = _state.value.copy(
                    powerBusy = false,
                    powerOk = false,
                    powerMessage = "发送唤醒包失败：${err.message ?: "请确认手机已连入与电脑同一 Wi-Fi"}",
                )
            }
        }
    }

    fun sendPowerAction(action: String, delaySec: Int? = null) {
        if (_state.value.powerBusy) return
        _state.value = _state.value.copy(powerBusy = true, powerMessage = null)
        viewModelScope.launch {
            runCatching { repo.api.powerAction(action, delaySec) }
                .onSuccess { res ->
                    _state.value = _state.value.copy(
                        powerBusy = false,
                        powerOk = res.success,
                        powerMessage = res.message ?: res.error ?: if (res.success) "指令已执行" else "执行失败",
                        scheduledShutdownAt = res.scheduledShutdownAt,
                    )
                }
                .onFailure { err ->
                    val raw = err.message.orEmpty()
                    val hint = when {
                        raw.contains("403") -> "请先完成 6 位配对码配对以解锁远程电源控制"
                        raw.contains("404") -> "请先重启一次电脑端启动脚本以启用电源控制接口"
                        else -> raw.ifBlank { "无法连接电脑" }
                    }
                    _state.value = _state.value.copy(
                        powerBusy = false,
                        powerOk = false,
                        powerMessage = "电源控制失败：$hint",
                    )
                }
        }
    }

    fun onPairCode(v: String) { _state.value = _state.value.copy(pairCode = v.filter { it.isDigit() }.take(6), pairError = null) }

    fun pairDevice() {
        val code = _state.value.pairCode
        if (code.length < 6) { _state.value = _state.value.copy(pairError = "请输入电脑上显示的 6 位配对码。"); return }
        val target = build()
        if (target.host.isBlank()) { _state.value = _state.value.copy(pairError = "请先在上方输入电脑的 IP 地址。"); return }
        _state.value = _state.value.copy(pairing = true, pairError = null)
        viewModelScope.launch {
            // null = success; non-null = human-readable reason.
            val err = runCatching { repo.pair(target, code, android.os.Build.MODEL ?: "phone") }
                .getOrElse { it.message ?: "发生未知错误" }
            _state.value = _state.value.copy(
                pairing = false,
                paired = err == null,
                pairCode = if (err == null) "" else _state.value.pairCode,
                pairError = err,
            )
        }
    }

    fun onHost(v: String) { _state.value = _state.value.copy(host = v.trim(), test = TestResult.Idle, saved = false) }
    fun onRestPort(v: String) { _state.value = _state.value.copy(restPort = v.filter { it.isDigit() }.take(5), test = TestResult.Idle, saved = false) }
    fun onWsPort(v: String) { _state.value = _state.value.copy(wsPort = v.filter { it.isDigit() }.take(5), test = TestResult.Idle, saved = false) }
    
    fun onCursorSize(v: Float) { _state.value = _state.value.copy(cursorSize = v, saved = false) }
    fun onCursorAlpha(v: Float) { _state.value = _state.value.copy(cursorAlpha = v, saved = false) }
    fun onCursorTilt(v: Float) { _state.value = _state.value.copy(cursorTilt = v, saved = false) }
    fun onCursorOffsetY(v: Float) { _state.value = _state.value.copy(cursorOffsetY = v, saved = false) }

    fun setKeepAlive(context: Context, enabled: Boolean) {
        _state.value = _state.value.copy(keepAliveEnabled = enabled)
        viewModelScope.launch {
            repo.saveKeepAliveEnabled(enabled)
        }
        if (enabled) {
            de.xyourp.antigravitymobile.AgentKeepAliveService.start(context)
        } else {
            de.xyourp.antigravitymobile.AgentKeepAliveService.stop(context)
        }
    }

    fun setHostKeepAwake(enabled: Boolean) {
        _state.value = _state.value.copy(hostKeepAwake = enabled)
        viewModelScope.launch {
            val res = runCatching { repo.api.setKeepAwake(enabled) }.getOrNull()
            if (res == null || !res.success) {
                _state.value = _state.value.copy(hostKeepAwake = !enabled)
            } else {
                _state.value = _state.value.copy(hostKeepAwake = res.keepAwake, hostKeepAwakeAvailable = true)
            }
        }
    }

    fun pushClipboard(context: Context) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()
        if (text.isNullOrEmpty()) { _state.value = _state.value.copy(clipboardMessage = "手机剪贴板为空"); return }
        viewModelScope.launch {
            val ok = runCatching { repo.api.setClipboard(text) }.getOrNull()?.success == true
            _state.value = _state.value.copy(clipboardMessage = if (ok) "已发送到电脑剪贴板" else "无法连接到电脑")
        }
    }

    fun pullClipboard(context: Context) {
        viewModelScope.launch {
            val text = runCatching { repo.api.getClipboard() }.getOrNull()?.text
            if (text.isNullOrEmpty()) { _state.value = _state.value.copy(clipboardMessage = "电脑剪贴板为空"); return@launch }
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Antigravity", text))
            _state.value = _state.value.copy(clipboardMessage = "已将电脑剪贴板复制到手机")
        }
    }

    private fun build(): ConnectionSettings {
        var raw = _state.value.host.trim()
            .replace('。', '.')
            .replace('：', ':')
            .removePrefix("http://")
            .removePrefix("https://")
            .removePrefix("ws://")
            .removePrefix("wss://")
            .substringBefore('/')
            .trim()
        var restP = _state.value.restPort.toIntOrNull() ?: 5000
        var wsP = _state.value.wsPort.toIntOrNull() ?: 5000
        // If user pasted "100.112.157.113:5000" into the IP field, split host & port cleanly!
        val colonIdx = raw.lastIndexOf(':')
        if (colonIdx > 0 && !raw.contains(']')) {
            val maybePort = raw.substring(colonIdx + 1).toIntOrNull()
            if (maybePort != null && maybePort in 1..65535) {
                raw = raw.substring(0, colonIdx).trim()
                restP = maybePort
                wsP = maybePort
            }
        }
        return ConnectionSettings(
            host = raw,
            restPort = restP,
            wsPort = wsP,
        )
    }

    fun testConnection() {
        val target = build()
        if (target.host.isBlank()) {
            _state.value = _state.value.copy(test = TestResult.Failure("请先输入电脑 IP 地址。"))
            return
        }
        if (target.host != _state.value.host) {
            _state.value = _state.value.copy(
                host = target.host,
                restPort = target.restPort.toString(),
                wsPort = target.wsPort.toString(),
            )
        }
        _state.value = _state.value.copy(test = TestResult.Testing)
        viewModelScope.launch {
            runCatching { repo.api.ping(target) }
                .onSuccess { r ->
                    if (r.status == "ok") {
                        _state.value = _state.value.copy(
                            test = TestResult.Success("连接成功 — 桥接服务正常运行（已运行 ${r.uptime.toInt()} 秒）。"),
                        )
                    } else {
                        _state.value = _state.value.copy(test = TestResult.Failure("来自 ${target.restBaseUrl} 的响应异常。"))
                    }
                }
                .onFailure {
                    val isTs = target.host.startsWith("100.")
                    val extraHint = if (isTs) {
                        "\n提示：请确认手机与电脑 Tailscale 均已登录在线；电脑端需重启一次最新脚本以自动放行 5000 端口私有网络防火墙；若电脑开了代理软件请将 100.64.0.0/10 设为直连。"
                    } else {
                        ""
                    }
                    _state.value = _state.value.copy(
                        test = TestResult.Failure("无法连接到 ${target.restBaseUrl}：${it.message ?: "无响应"}$extraHint"),
                    )
                }
        }
    }

    fun save(onSaved: () -> Unit) {
        viewModelScope.launch {
            repo.saveConnection(build())
            repo.saveCursorSize(_state.value.cursorSize.toInt())
            repo.saveCursorAlpha(_state.value.cursorAlpha)
            repo.saveCursorTilt(_state.value.cursorTilt)
            repo.saveCursorOffsetY(_state.value.cursorOffsetY)
            if (_state.value.hostMac.isNotBlank()) {
                repo.saveHostMac(WakeOnLan.normalizeMac(_state.value.hostMac) ?: _state.value.hostMac)
            }
            _state.value = _state.value.copy(saved = true)
            onSaved()
        }
    }

    private data class ParsedQr(
        val tailscaleHost: String?,
        val lanHost: String?,
        val primaryHost: String?,
        val port: Int,
        val code: String?,
    ) {
        fun candidates(): List<String> = listOfNotNull(tailscaleHost, primaryHost, lanHost)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct()
    }

    private fun parseQrPayload(raw: String): ParsedQr? {
        val text = raw.trim()
        if (text.isEmpty()) return null

        // Format 1: antigravity://c?t=...&l=...&h=...&p=5000&k=123456 (compact)
        //       or antigravity://connect?host=...&ts=...&lan=...&port=5000&code=123456 (legacy)
        if (text.startsWith("antigravity://", ignoreCase = true)) {
            val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
            val ts = (uri.getQueryParameter("t") ?: uri.getQueryParameter("ts"))?.trim()?.takeIf { it.isNotBlank() }
            val lan = (uri.getQueryParameter("l") ?: uri.getQueryParameter("lan"))?.trim()?.takeIf { it.isNotBlank() }
            val host = (uri.getQueryParameter("h") ?: uri.getQueryParameter("host"))?.trim()?.takeIf { it.isNotBlank() }
            val port = (uri.getQueryParameter("p") ?: uri.getQueryParameter("port"))?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 5000
            val code = (uri.getQueryParameter("k") ?: uri.getQueryParameter("code"))?.filter { it.isDigit() }?.take(6)?.takeIf { it.isNotBlank() }
            val parsed = ParsedQr(ts, lan, host, port, code)
            return if (parsed.candidates().isNotEmpty()) parsed else null
        }

        // Format 2: JSON {"host":...,"ts":...,"lan":...,"port":5000,"code":...}
        if (text.startsWith("{")) {
            val obj = runCatching { ApiClient.json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (obj != null) {
                val ts = obj["ts"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                val lan = obj["lan"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                val host = obj["host"]?.jsonPrimitive?.content?.trim()?.takeIf { it.isNotBlank() }
                val port = obj["port"]?.jsonPrimitive?.content?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 5000
                val code = obj["code"]?.jsonPrimitive?.content?.filter { it.isDigit() }?.take(6)?.takeIf { it.isNotBlank() }
                val parsed = ParsedQr(ts, lan, host, port, code)
                if (parsed.candidates().isNotEmpty()) return parsed
            }
        }

        // Format 3: http(s)://IP:PORT/...
        if (text.startsWith("http://", ignoreCase = true) || text.startsWith("https://", ignoreCase = true)) {
            val uri = runCatching { Uri.parse(text) }.getOrNull() ?: return null
            val host = uri.host?.trim()?.takeIf { it.isNotBlank() } ?: return null
            val port = uri.port.takeIf { it in 1..65535 } ?: 5000
            return ParsedQr(null, null, host, port, null)
        }

        // Format 4: bare IP or IP:PORT
        val parts = text.split(":")
        val bareHost = parts.firstOrNull()?.trim()?.takeIf { it.isNotBlank() && !it.contains(" ") } ?: return null
        val barePort = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 1..65535 } ?: 5000
        return ParsedQr(null, null, bareHost, barePort, null)
    }

    fun discoverLanHosts() {
        if (_state.value.discovering) return
        _state.value = _state.value.copy(discovering = true)
        viewModelScope.launch {
            val hosts = runCatching { LanDiscovery.discover() }.getOrDefault(emptyList())
            _state.value = _state.value.copy(discoveredHosts = hosts, discovering = false)
        }
    }

    fun connectFromDiscovered(host: DiscoveredHost, onConnected: () -> Unit, onNeedsSettings: () -> Unit = {}) {
        connectFromQr(host.toConnectUri(), onConnected = onConnected, onNeedsSettings = onNeedsSettings, hostLabel = host.hostname)
    }

    fun checkForUpdate() {
        if (_state.value.updateState is UpdateUiState.Checking || _state.value.updateState is UpdateUiState.Downloading) return
        _state.value = _state.value.copy(updateState = UpdateUiState.Checking)
        viewModelScope.launch {
            AppUpdater.checkLatest()
                .onSuccess { info ->
                    _state.value = _state.value.copy(
                        updateState = if (info.hasUpdate) UpdateUiState.Available(info) else UpdateUiState.UpToDate(info.versionTag)
                    )
                }
                .onFailure { e ->
                    _state.value = _state.value.copy(updateState = UpdateUiState.Error(e.message ?: "检查更新失败"))
                }
        }
    }

    fun downloadAndInstallUpdate(context: Context, info: ReleaseUpdateInfo) {
        if (_state.value.updateState is UpdateUiState.Downloading) return
        _state.value = _state.value.copy(updateState = UpdateUiState.Downloading(0))
        viewModelScope.launch {
            AppUpdater.downloadApk(context, info) { pct ->
                _state.value = _state.value.copy(updateState = UpdateUiState.Downloading(pct))
            }.onSuccess { apk ->
                _state.value = _state.value.copy(updateState = UpdateUiState.Available(info))
                runCatching { AppUpdater.launchInstaller(context, apk) }
                    .onFailure { e ->
                        _state.value = _state.value.copy(updateState = UpdateUiState.Error("无法调起系统安装器：${e.message}"))
                    }
            }.onFailure { e ->
                _state.value = _state.value.copy(updateState = UpdateUiState.Error("下载失败：${e.message}"))
            }
        }
    }

    fun connectFromClipboard(context: Context, onConnected: () -> Unit, onNeedsSettings: () -> Unit = {}) {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        val text = cm?.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(context)?.toString()?.trim().orEmpty()
        if (text.isBlank()) {
            _state.value = _state.value.copy(test = TestResult.Failure("剪贴板为空，请先复制电脑终端或网页上的 antigravity:// 配对链接。"))
            onNeedsSettings()
            return
        }
        connectFromQr(text, onConnected = onConnected, onNeedsSettings = onNeedsSettings)
    }

    /**
     * Parse a scanned QR code, probe Tailscale & LAN candidates in parallel,
     * auto-pair if a 6-digit code is present, save connection, and jump straight into the app.
     */
    fun connectFromQr(raw: String, onConnected: () -> Unit, onNeedsSettings: () -> Unit = {}, hostLabel: String? = null) {
        val parsed = parseQrPayload(raw)
        if (parsed == null) {
            _state.value = _state.value.copy(
                test = TestResult.Failure("无法识别该二维码内容，请扫描电脑终端或 http://localhost:5000/connect 页面上的二维码。")
            )
            onNeedsSettings()
            return
        }

        val candidates = parsed.candidates()
        val fallbackHost = candidates.first()
        _state.value = _state.value.copy(
            host = fallbackHost,
            restPort = parsed.port.toString(),
            wsPort = parsed.port.toString(),
            pairCode = parsed.code ?: _state.value.pairCode,
            test = TestResult.Testing,
            pairError = null,
        )

        viewModelScope.launch {
            // Probe all candidate IPs in parallel (4s timeout each).
            val reachable = coroutineScope {
                candidates.map { ip ->
                    async {
                        val target = ConnectionSettings(host = ip, restPort = parsed.port, wsPort = parsed.port)
                        val tSec = if (ip.startsWith("100.")) 7L else 3L
                        val ok = runCatching { repo.api.pingFast(target, timeoutSec = tSec).status == "ok" }.getOrDefault(false)
                        if (ok) target else null
                    }
                }.awaitAll().filterNotNull()
            }

            // Prefer Tailscale when both Tailscale & LAN are reachable so roaming off Wi-Fi keeps working.
            val chosen = reachable.firstOrNull { it.host == parsed.tailscaleHost }
                ?: reachable.firstOrNull()

            if (chosen == null) {
                _state.value = _state.value.copy(
                    test = TestResult.Failure(
                        "已识别地址（${candidates.joinToString(" / ")}:${parsed.port}），但暂时无法连通。请确认手机与电脑在同一 Wi-Fi 或已开启 Tailscale。"
                    )
                )
                onNeedsSettings()
                return@launch
            }

            // Update fields to the winning IP & save immediately.
            _state.value = _state.value.copy(
                host = chosen.host,
                restPort = chosen.restPort.toString(),
                wsPort = chosen.wsPort.toString(),
            )

            // Auto-pair with the 6-digit code embedded in the QR if available.
            var pairedNow = _state.value.paired
            if (!parsed.code.isNullOrBlank() && parsed.code.length == 6) {
                val err = runCatching {
                    repo.pair(chosen, parsed.code, android.os.Build.MODEL ?: "phone")
                }.getOrNull()
                if (err == null) pairedNow = true
            }

            repo.saveConnection(chosen, hostLabel = hostLabel)
            repo.socket.reconnectNow()

            val viaLabel = if (chosen.host == parsed.tailscaleHost) "Tailscale" else "局域网"
            _state.value = _state.value.copy(
                paired = pairedNow,
                pairCode = if (pairedNow) "" else _state.value.pairCode,
                test = TestResult.Success("扫码连接成功（$viaLabel ${chosen.host}:${chosen.restPort}）"),
                saved = true,
            )
            onConnected()
        }
    }
}
