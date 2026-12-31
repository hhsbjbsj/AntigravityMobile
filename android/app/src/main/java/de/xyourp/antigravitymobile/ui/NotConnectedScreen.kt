package de.xyourp.antigravitymobile.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.Row
import de.xyourp.antigravitymobile.net.DiscoveredHost

@Composable
fun NotConnectedScreen(
    configured: Boolean,
    address: String?,
    connecting: Boolean,
    hostMac: String = "",
    wakeStatus: String? = null,
    waking: Boolean = false,
    onWakePc: () -> Unit = {},
    discoveredHosts: List<DiscoveredHost> = emptyList(),
    discovering: Boolean = false,
    onDiscover: () -> Unit = {},
    onPickHost: (DiscoveredHost) -> Unit = {},
    onRetry: () -> Unit,
    onScanQr: () -> Unit,
    onPasteLink: () -> Unit = {},
    onOpenSettings: () -> Unit,
) {
    Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxSize().padding(32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Icon(
                Icons.Filled.CloudOff,
                contentDescription = null,
                modifier = Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(Modifier.height(20.dp))
            Text(
                if (configured) "未连接" else "配置连接",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(10.dp))
            Text(
                if (configured)
                    "无法连接到 Antigravity 桥接服务：\n${address}\n\n请确认电脑上的 Antigravity 与桥接服务正在运行，且网络（局域网或 Tailscale）已连接。"
                else
                    "同 Wi-Fi 下会自动发现电脑点一下即连，也支持扫码或粘贴配对链接一键连接。",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(18.dp))

            // Auto-discovered LAN hosts (1-tap connect without QR or typing!)
            if (discoveredHosts.isNotEmpty() || discovering) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (discovering && discoveredHosts.isEmpty()) "正在自动搜索局域网电脑…" else "发现局域网电脑（点击即连）",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            IconButton(onClick = onDiscover, enabled = !discovering, modifier = Modifier.size(28.dp)) {
                                if (discovering) {
                                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                                } else {
                                    Icon(Icons.Filled.Refresh, "重新搜索", modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                        discoveredHosts.forEach { host ->
                            Surface(
                                onClick = { onPickHost(host) },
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
                Spacer(Modifier.height(14.dp))
            }

            if (configured && hostMac.isNotBlank()) {
                Button(onClick = onWakePc, enabled = !waking, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Filled.PowerSettingsNew, null, modifier = Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (waking) "正在发送局域网唤醒包…" else "一键远程开机（WoL）")
                }
                wakeStatus?.let { msg ->
                    Spacer(Modifier.height(6.dp))
                    Text(
                        msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        textAlign = TextAlign.Center,
                    )
                }
                Spacer(Modifier.height(10.dp))
            }

            Button(onClick = onScanQr, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.QrCodeScanner, null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text("扫码一键连接")
            }
            Spacer(Modifier.height(10.dp))

            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedButton(onClick = onDiscover, enabled = !discovering, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.Refresh, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("搜局域网")
                }
                OutlinedButton(onClick = onPasteLink, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Filled.ContentPaste, null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("粘贴链接")
                }
            }
            Spacer(Modifier.height(10.dp))

            if (configured) {
                OutlinedButton(onClick = onRetry, enabled = !connecting, modifier = Modifier.fillMaxWidth()) {
                    if (connecting) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("正在重连…")
                    } else {
                        Text("重试")
                    }
                }
                Spacer(Modifier.height(10.dp))
            }

            OutlinedButton(onClick = onOpenSettings, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Settings, null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(if (configured) "手动连接设置" else "手动输入 IP")
            }
        }
    }
}
