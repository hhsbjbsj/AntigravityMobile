package de.xyourp.antigravitymobile.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import de.xyourp.antigravitymobile.NavRequests
import de.xyourp.antigravitymobile.PortraitCaptureActivity
import de.xyourp.antigravitymobile.data.AppRepository
import de.xyourp.antigravitymobile.data.ConnectionSettings
import de.xyourp.antigravitymobile.ui.components.FullLoading
import de.xyourp.antigravitymobile.ui.settings.SettingsScreen
import de.xyourp.antigravitymobile.ui.settings.SettingsViewModel

/**
 * Top-level navigation gate: loading → settings overlay → not-connected → main app.
 * Settings is always reachable (even when offline) so the IP can be configured.
 */
@Composable
fun AppRoot(repo: AppRepository) {
    val settings by repo.settings.collectAsStateWithLifecycle<ConnectionSettings?>(initialValue = null)
    val connected by repo.socket.connected.collectAsStateWithLifecycle()
    var showSettings by rememberSaveable { mutableStateOf(false) }

    val settingsVm: SettingsViewModel = viewModel(factory = appViewModelFactory { SettingsViewModel(repo) })
    val settingsUi by settingsVm.state.collectAsStateWithLifecycle()
    val ctx = LocalContext.current

    // Handle antigravity://c?... deep links tapped from WeChat / browser
    LaunchedEffect(Unit) {
        NavRequests.pendingConnectUri.collect { uri ->
            if (!uri.isNullOrBlank()) {
                NavRequests.pendingConnectUri.value = null
                settingsVm.connectFromQr(
                    raw = uri,
                    onConnected = { showSettings = false },
                    onNeedsSettings = { showSettings = true },
                )
            }
        }
    }

    // Automatically discover LAN PCs whenever disconnected
    LaunchedEffect(connected, settings?.isConfigured) {
        if (!connected) settingsVm.discoverLanHosts()
    }

    val qrLauncher = rememberLauncherForActivityResult(ScanContract()) { result ->
        val raw = result.contents ?: return@rememberLauncherForActivityResult
        settingsVm.connectFromQr(
            raw = raw,
            onConnected = { showSettings = false },
            onNeedsSettings = { showSettings = true },
        )
    }
    val launchQrScan: () -> Unit = {
        val opts = ScanOptions().apply {
            setCaptureActivity(PortraitCaptureActivity::class.java)
            setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            setPrompt("对准电脑终端或 http://localhost:5000/connect 上的二维码")
            setBeepEnabled(false)
            setOrientationLocked(true)
            addExtra(Intents.Scan.SCAN_TYPE, Intents.Scan.MIXED_SCAN)
        }
        qrLauncher.launch(opts)
    }

    // Self-healing connection: when the app returns to the foreground after being
    // backgrounded, the socket may be dead or stuck in a long reconnect backoff.
    // Force an immediate fresh reconnect so reopening "just works" without the
    // user going to Settings → Test Connection.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        var wasBackgrounded = false
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_STOP -> {
                    wasBackgrounded = true
                    // Stop decoding the screen stream while backgrounded — the
                    // bridge keeps pushing frames to every connected client
                    // regardless, so this is what actually stops the CPU burn.
                    repo.socket.appForeground = false
                }
                Lifecycle.Event.ON_START -> {
                    repo.socket.appForeground = true
                    if (wasBackgrounded) {
                        wasBackgrounded = false
                        repo.onAppForegrounded()
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val current = settings
    when {
        current == null -> FullLoading()

        showSettings -> SettingsScreen(vm = settingsVm, onClose = { showSettings = false })

        !current.isConfigured -> NotConnectedScreen(
            configured = false,
            address = null,
            connecting = false,
            discoveredHosts = settingsUi.discoveredHosts,
            discovering = settingsUi.discovering,
            onDiscover = { settingsVm.discoverLanHosts() },
            onPickHost = { settingsVm.connectFromDiscovered(it, onConnected = { showSettings = false }, onNeedsSettings = { showSettings = true }) },
            onRetry = {},
            onScanQr = launchQrScan,
            onPasteLink = { settingsVm.connectFromClipboard(ctx, onConnected = { showSettings = false }, onNeedsSettings = { showSettings = true }) },
            onOpenSettings = { showSettings = true },
        )

        !connected -> NotConnectedScreen(
            configured = true,
            address = "${current.host}:${current.wsPort}",
            connecting = true,
            hostMac = settingsUi.hostMac,
            wakeStatus = settingsUi.powerMessage,
            waking = settingsUi.powerBusy,
            onWakePc = { settingsVm.wakePc() },
            discoveredHosts = settingsUi.discoveredHosts,
            discovering = settingsUi.discovering,
            onDiscover = { settingsVm.discoverLanHosts() },
            onPickHost = { settingsVm.connectFromDiscovered(it, onConnected = { showSettings = false }, onNeedsSettings = { showSettings = true }) },
            onRetry = { repo.reconnectNow() },
            onScanQr = launchQrScan,
            onPasteLink = { settingsVm.connectFromClipboard(ctx, onConnected = { showSettings = false }, onNeedsSettings = { showSettings = true }) },
            onOpenSettings = { showSettings = true },
        )

        else -> MainScaffold(repo, onOpenSettings = { showSettings = true })
    }
}
