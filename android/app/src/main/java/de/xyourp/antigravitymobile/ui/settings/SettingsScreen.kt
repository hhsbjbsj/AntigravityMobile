package de.xyourp.antigravitymobile.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Error
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.NightsStay
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.font.FontWeight
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.xyourp.antigravitymobile.PortraitCaptureActivity
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.xyourp.antigravitymobile.ui.theme.AcceptGreen
import de.xyourp.antigravitymobile.ui.theme.RejectRed

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    vm: SettingsViewModel,
    onClose: () -> Unit,
) {
    val state by vm.state.collectAsStateWithLifecycle()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) { vm.discoverLanHosts() }
    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        vm.connectFromQr(raw, onConnected = onClose)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("连接设置") },
                navigationIcon = {
                    IconButton(onClick = onClose) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "关闭设置")
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .imePadding().padding(20.dp),
        ) {
            Button(
                onClick = {
                    val opts = ScanOptions().apply {
                        setCaptureActivity(PortraitCaptureActivity::class.java)
                        setDesiredBarcodeFormats(ScanOptions.QR_CODE)
                        setPrompt("对准电脑终端或 http://localhost:5000/connect 上的二维码")
                        setBeepEnabled(false)
                        setOrientationLocked(true)
                        addExtra(Intents.Scan.SCAN_TYPE, Intents.Scan.MIXED_SCAN)
                    }
                    qrLauncher.launch(opts)
                },
                enabled = state.test != TestResult.Testing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.QrCodeScanner, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("扫码一键连接（支持黑底/白底二维码）")
            }
            Spacer(Modifier.height(10.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(
                    onClick = { vm.discoverLanHosts() },
                    enabled = !state.discovering,
                    modifier = Modifier.weight(1f),
                ) {
                    if (state.discovering) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(6.dp))
                        Text("搜索中…")
                    } else {
                        Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("搜局域网电脑")
                    }
                }
                OutlinedButton(
                    onClick = { vm.connectFromClipboard(ctx, onConnected = onClose) },
                    enabled = state.test != TestResult.Testing,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.ContentPaste, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("粘贴配对链接")
                }
            }

            if (state.discoveredHosts.isNotEmpty()) {
                Spacer(Modifier.height(12.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("发现局域网电脑（点击一键连接）", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                        state.discoveredHosts.forEach { host ->
                            Surface(
                                onClick = { vm.connectFromDiscovered(host, onConnected = onClose) },
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surface,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                ) {
                                    Icon(Icons.Filled.Computer, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text(host.hostname, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                        Text(host.primaryLabel(), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    Text("连接", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(16.dp))

            Text(
                "也可手动填写电脑的局域网或 Tailscale IP。Antigravity 移动版桥接服务使用同一端口（默认 5000）同时提供 HTTP 与 WebSocket 服务。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))

            OutlinedTextField(
                value = state.host,
                onValueChange = vm::onHost,
                label = { Text("电脑 IP（局域网 / Tailscale）") },
                placeholder = { Text("100.x.x.x") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Next),
            )
            Spacer(Modifier.height(14.dp))

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(
                    value = state.restPort,
                    onValueChange = vm::onRestPort,
                    label = { Text("REST 端口") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Next),
                )
                OutlinedTextField(
                    value = state.wsPort,
                    onValueChange = vm::onWsPort,
                    label = { Text("WebSocket 端口") },
                    singleLine = true,
                    modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "提示：桥接服务使用同一端口提供 HTTP 与 WebSocket，因此两个端口通常保持一致。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Spacer(Modifier.height(20.dp))

            OutlinedButton(
                onClick = vm::testConnection,
                enabled = state.test != TestResult.Testing,
                modifier = Modifier.fillMaxWidth(),
            ) {
                if (state.test == TestResult.Testing) {
                    CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(10.dp))
                    Text("正在测试…")
                } else {
                    Text("测试连接")
                }
            }

            when (val t = state.test) {
                is TestResult.Success -> ResultLine(t.message, ok = true)
                is TestResult.Failure -> ResultLine(t.message, ok = false)
                else -> {}
            }

            Spacer(Modifier.height(24.dp))

            Text("远程控制配对", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            if (state.paired) {
                ResultLine("当前设备已配对，已启用完整远程桌面控制权限。", ok = true)
            } else {
                Text(
                    "输入电脑桥接控制台显示的 6 位配对码，授权本设备远程操控桌面。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = state.pairCode,
                    onValueChange = { vm.onPairCode(it) },
                    label = { Text("配对码") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                OutlinedButton(
                    onClick = vm::pairDevice,
                    enabled = !state.pairing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    if (state.pairing) {
                        CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(10.dp))
                        Text("正在配对…")
                    } else {
                        Text("配对设备")
                    }
                }
                state.pairError?.let { ResultLine(it, ok = false) }
            }

            Spacer(Modifier.height(24.dp))

            // Background keep-alive + Live Updates capsule toggle
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("后台常驻提醒与实况胶囊", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        "开启后可在锁屏/后台持续接收智能体提问与审批，支持在通知栏直接点选选项、打字回复，并在 Android 16 上显示实况胶囊。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.keepAliveEnabled,
                    onCheckedChange = { vm.setKeepAlive(ctx, it) },
                )
            }

            Spacer(Modifier.height(18.dp))

            // Host PC/Mac anti-sleep & anti-display-lock toggle (Caffeine mode)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f).padding(end = 12.dp)) {
                    Text("电脑防休眠 / 防锁屏断连（挂机模式）", style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        if (state.hostKeepAwakeAvailable) {
                            "开启后自动阻止 Windows / Mac 休眠和息屏锁屏，防止挂机跑 AI 时远程画面黑屏或 Tailscale 断连。"
                        } else {
                            "连接电脑并启动桌面助手后自动生效（默认开启），防止自动休眠或息屏锁屏导致断连。"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = state.hostKeepAwake,
                    enabled = state.hostKeepAwakeAvailable,
                    onCheckedChange = { vm.setHostKeepAwake(it) },
                )
            }

            Spacer(Modifier.height(24.dp))

            // Remote PC Power Control + Auto-MAC Wake-on-LAN (WoL)
            PowerControlCard(
                mac = state.hostMac,
                busy = state.powerBusy,
                message = state.powerMessage,
                messageOk = state.powerOk,
                scheduledShutdownAt = state.scheduledShutdownAt,
                autoStart = state.hostAutoStart,
                autoStartAvailable = state.hostAutoStartAvailable,
                onMacChange = vm::onHostMac,
                onWake = vm::wakePc,
                onPowerAction = vm::sendPowerAction,
                onToggleAutoStart = vm::setHostAutoStart,
            )

            Spacer(Modifier.height(24.dp))

            // Clipboard sync (moved here from the top-bar overflow menu).
            Text("剪贴板同步", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { vm.pushClipboard(ctx) }, modifier = Modifier.weight(1f)) {
                    Text("发送到电脑")
                }
                OutlinedButton(onClick = { vm.pullClipboard(ctx) }, modifier = Modifier.weight(1f)) {
                    Text("从电脑复制")
                }
            }
            state.clipboardMessage?.let {
                Spacer(Modifier.height(8.dp))
                Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }

            Spacer(Modifier.height(24.dp))

            Button(
                onClick = { vm.save(onClose) },
                enabled = state.host.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("保存")
            }

            Spacer(Modifier.height(20.dp))

            // In-app GitHub Releases updater
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column {
                            Text("应用更新", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                            Text(
                                "当前版本：v${de.xyourp.antigravitymobile.BuildConfig.VERSION_NAME} (Build ${de.xyourp.antigravitymobile.BuildConfig.VERSION_CODE})",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        OutlinedButton(
                            onClick = vm::checkForUpdate,
                            enabled = state.updateState !is UpdateUiState.Checking && state.updateState !is UpdateUiState.Downloading,
                        ) {
                            Text(if (state.updateState is UpdateUiState.Checking) "检查中…" else "检查更新")
                        }
                    }

                    when (val u = state.updateState) {
                        is UpdateUiState.UpToDate -> ResultLine("当前已是最新版本（${u.latest}）", ok = true)
                        is UpdateUiState.Error -> ResultLine(u.message, ok = false)
                        is UpdateUiState.Downloading -> {
                            Text("正在下载安装包… ${u.progress}%", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                        is UpdateUiState.Available -> {
                            Text("发现新版本 ${u.info.versionTag}！", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
                            if (u.info.notes.isNotBlank()) {
                                Text(u.info.notes.take(180), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Button(
                                onClick = { vm.downloadAndInstallUpdate(ctx, u.info) },
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text("一键下载并安装 ${u.info.versionTag}")
                            }
                        }
                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
private fun PowerControlCard(
    mac: String,
    busy: Boolean,
    message: String?,
    messageOk: Boolean,
    scheduledShutdownAt: Long?,
    autoStart: Boolean,
    autoStartAvailable: Boolean,
    onMacChange: (String) -> Unit,
    onWake: () -> Unit,
    onPowerAction: (String, Int?) -> Unit,
    onToggleAutoStart: (Boolean) -> Unit,
) {
    var pendingConfirm by remember { mutableStateOf<Triple<String, String, Int?>?>(null) }

    pendingConfirm?.let { (action, title, delaySec) ->
        AlertDialog(
            onDismissRequest = { pendingConfirm = null },
            title = { Text("确认$title？") },
            text = {
                Text(
                    when (action) {
                        "shutdown" -> if ((delaySec ?: 5) <= 10) "电脑将在 5 秒后关机，请确认电脑上的重要文件已保存。" else "电脑将在 ${(delaySec ?: 900) / 60} 分钟后自动关机（期间可随时取消）。"
                        "reboot" -> "电脑将在 5 秒后重新启动。"
                        "sleep" -> "电脑将立即进入低功耗睡眠状态，之后可在局域网通过「远程开机」唤醒。"
                        else -> "确认向电脑发送「$title」指令吗？"
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingConfirm = null
                        onPowerAction(action, delaySec)
                    },
                ) { Text("确认执行") }
            },
            dismissButton = {
                TextButton(onClick = { pendingConfirm = null }) { Text("取消") }
            },
        )
    }

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Filled.PowerSettingsNew, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                Column(Modifier.weight(1f)) {
                    Text("远程开关机与电源控制", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        "关机/锁屏/睡眠支持局域网与 Tailscale；局域网 WoL 远程开机需主机插电待机。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = mac,
                onValueChange = onMacChange,
                label = { Text("电脑网卡 MAC（连接后自动获取）") },
                placeholder = { Text("例如 74:56:3C:F7:87:49") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            Button(
                onClick = onWake,
                enabled = !busy && mac.isNotBlank(),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.PowerSettingsNew, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("局域网一键远程开机（WoL）")
            }

            // Remote toggle for Windows Boot + Logon auto-start (so WoL-booted PC auto-starts script!)
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surface.copy(alpha = 0.75f),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f).padding(end = 10.dp)) {
                        Text(
                            "电脑开机自动启动伴侣脚本",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Medium,
                        )
                        Text(
                            if (autoStartAvailable) {
                                "开启后每次远程开机自动拉起电脑端服务，不用碰电脑即可再次远程关机与控屏。"
                            } else {
                                "连上电脑端后可一键远程开关机自启。"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = autoStart,
                        enabled = !busy && autoStartAvailable,
                        onCheckedChange = onToggleAutoStart,
                    )
                }
            }

            if (scheduledShutdownAt != null && scheduledShutdownAt > System.currentTimeMillis()) {
                val minsLeft = (((scheduledShutdownAt - System.currentTimeMillis()) / 60000L) + 1).coerceAtLeast(1)
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "⏰ 已预约约 $minsLeft 分钟后关机",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        TextButton(onClick = { onPowerAction("cancel_shutdown", null) }, enabled = !busy) {
                            Text("取消关机", color = MaterialTheme.colorScheme.error, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onPowerAction("lock", null) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.Lock, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("锁屏")
                }
                OutlinedButton(
                    onClick = { pendingConfirm = Triple("sleep", "电脑睡眠", null) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.NightsStay, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("睡眠")
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { pendingConfirm = Triple("reboot", "重启电脑", 5) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.RestartAlt, null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("重启")
                }
                OutlinedButton(
                    onClick = { pendingConfirm = Triple("shutdown", "立即关机", 5) },
                    enabled = !busy,
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Filled.PowerSettingsNew, null, tint = RejectRed, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("立即关机", color = RejectRed)
                }
            }

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(15 to "15分关机", 30 to "30分关机", 60 to "60分关机").forEach { (mins, lbl) ->
                    OutlinedButton(
                        onClick = { pendingConfirm = Triple("shutdown", "${mins}分钟后定时关机", mins * 60) },
                        enabled = !busy,
                        modifier = Modifier.weight(1f),
                        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 4.dp, vertical = 6.dp),
                    ) {
                        Icon(Icons.Filled.Schedule, null, modifier = Modifier.size(13.dp))
                        Spacer(Modifier.width(3.dp))
                        Text(lbl, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                    }
                }
            }

            message?.let { ResultLine(it, ok = messageOk) }
        }
    }
}

@Composable
private fun ResultLine(message: String, ok: Boolean) {
    Spacer(Modifier.height(12.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Error,
            contentDescription = null,
            tint = if (ok) AcceptGreen else RejectRed,
        )
        Spacer(Modifier.width(8.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
