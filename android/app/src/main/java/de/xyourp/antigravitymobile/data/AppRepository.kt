package de.xyourp.antigravitymobile.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import de.xyourp.antigravitymobile.net.ApiClient
import de.xyourp.antigravitymobile.net.LanDiscovery
import de.xyourp.antigravitymobile.net.LiveSocket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.selects.select
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single source of truth for the app: holds the latest [ConnectionSettings],
 * wires them into the [ApiClient] and [LiveSocket], monitors Android network/VPN
 * changes for instant reconnection, and automatically fails over between LAN and
 * Tailscale addresses when the active route drops.
 */
class AppRepository(private val settingsStore: SettingsStore) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var currentSettings: ConnectionSettings = ConnectionSettings()
    private val networkAttached = AtomicBoolean(false)
    @Volatile
    private var lastFailoverAtMs: Long = 0L

    val api = ApiClient(settingsProvider = { currentSettings })
    val socket = LiveSocket(scope)

    val settings: Flow<ConnectionSettings> = settingsStore.settings
    val selectedModel: Flow<String?> = settingsStore.selectedModel
    
    val cursorSize: Flow<Int> = settingsStore.cursorSize
    val cursorAlpha: Flow<Float> = settingsStore.cursorAlpha
    val cursorTilt: Flow<Float> = settingsStore.cursorTilt
    val cursorOffsetY: Flow<Float> = settingsStore.cursorOffsetY
    val isMouseMode: Flow<Boolean> = settingsStore.isMouseMode
    val keepAliveEnabled: Flow<Boolean> = settingsStore.keepAliveEnabled
    val savedHosts: Flow<List<SavedHost>> = settingsStore.savedHosts
    val lastTab: Flow<String?> = settingsStore.lastTab
    val gameOverlayJson: Flow<String?> = settingsStore.gameOverlayJson
    val hostMac: Flow<String> = settingsStore.hostMac

    init {
        settingsStore.settings
            .onEach { s ->
                currentSettings = s
                socket.connect(s)
            }
            .launchIn(scope)

        // Auto-learn both LAN and Tailscale endpoints reported by the PC bridge on connect
        // so turning Tailscale on/off or switching Wi-Fi/5G can failover seamlessly.
        socket.events
            .onEach { msg ->
                if (msg.event == "host_endpoints") {
                    val obj = runCatching { msg.data?.jsonObject }.getOrNull() ?: return@onEach
                    val hostname = runCatching { obj["hostname"]?.jsonPrimitive?.content }.getOrNull().orEmpty()
                    val port = runCatching { obj["port"]?.jsonPrimitive?.intOrNull }.getOrNull()
                        ?: currentSettings.restPort
                    val lanIp = runCatching { obj["lanIP"]?.jsonPrimitive?.content }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    val tsIp = runCatching { obj["tailscaleIP"]?.jsonPrimitive?.content }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    val mac = runCatching { obj["mac"]?.jsonPrimitive?.content }.getOrNull()
                        ?.takeIf { it.isNotBlank() && it != "null" }
                        ?.uppercase()
                    val token = currentSettings.deviceToken

                    if (mac != null) {
                        settingsStore.saveHostMac(mac)
                    }
                    if (lanIp != null) {
                        val label = if (hostname.isNotBlank()) "$hostname (局域网)" else lanIp
                        settingsStore.upsertSavedHost(SavedHost(name = label, host = lanIp, port = port, deviceToken = token, mac = mac.orEmpty()))
                    }
                    if (tsIp != null) {
                        val label = if (hostname.isNotBlank()) "$hostname (Tailscale)" else tsIp
                        settingsStore.upsertSavedHost(SavedHost(name = label, host = tsIp, port = port, deviceToken = token, mac = mac.orEmpty()))
                    }
                }
            }
            .launchIn(scope)

        // Automatic LAN <-> Tailscale failover when the current address fails consecutively.
        socket.onFailoverNeeded = { failed -> tryFailover(failed) }
    }

    /**
     * Watches Android network & VPN (Tailscale) state transitions so toggling
     * Tailscale, Wi-Fi, or 5G flushes stale sockets and reconnects within <1s.
     */
    fun attachNetworkMonitor(context: Context) {
        if (!networkAttached.compareAndSet(false, true)) return
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        var lastHadVpn: Boolean? = null

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                api.resetConnections()
                // If already disconnected, immediately reconnect on the newly available route;
                // if connected, only force-reset when VPN state actually changes.
                socket.onNetworkChanged(force = false)
            }

            override fun onLost(network: Network) {
                api.resetConnections()
                socket.onNetworkChanged(force = true)
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                val hasVpn = caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
                if (lastHadVpn != null && lastHadVpn != hasVpn) {
                    api.resetConnections()
                    socket.onNetworkChanged(force = true)
                }
                lastHadVpn = hasVpn
            }
        }

        // Listen for both default internet changes AND VPN (Tailscale) interface changes
        runCatching {
            val req = NetworkRequest.Builder()
                .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            cm.registerNetworkCallback(req, callback)
        }.onFailure {
            runCatching { cm.registerDefaultNetworkCallback(callback) }
        }
    }

    fun reconnectNow() {
        api.resetConnections()
        socket.reconnectNow()
    }

    fun onAppForegrounded() {
        api.resetConnections()
        socket.ensureHealthy()
    }

    /**
     * Probes alternate saved hosts (e.g. LAN <-> Tailscale) plus fast UDP LAN discovery
     * in parallel and switches automatically to the first reachable bridge endpoint.
     */
    private suspend fun tryFailover(failed: ConnectionSettings): Boolean {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - lastFailoverAtMs < 6_000L) return false
        lastFailoverAtMs = now

        val candidates = linkedMapOf<String, SavedHost>()
        val saved = runCatching { settingsStore.savedHosts.first() }.getOrDefault(emptyList())
        for (h in saved) {
            if (h.host.equals(failed.host, ignoreCase = true) && h.port == failed.restPort) continue
            candidates["${h.host}:${h.port}"] = h
        }

        // Also run a fast 1.1s UDP LAN discovery to catch changed DHCP LAN IPs on Wi-Fi
        val discovered = runCatching { LanDiscovery.discover(timeoutMs = 1100) }.getOrDefault(emptyList())
        for (d in discovered) {
            for (ip in listOfNotNull(d.lanIP, d.tailscaleIP)) {
                if (ip.equals(failed.host, ignoreCase = true) && d.port == failed.restPort) continue
                val key = "$ip:${d.port}"
                if (!candidates.containsKey(key)) {
                    candidates[key] = SavedHost(
                        name = d.hostname,
                        host = ip,
                        port = d.port,
                        deviceToken = failed.deviceToken,
                    )
                }
            }
        }

        if (candidates.isEmpty()) return false

        api.resetConnections()
        val winner: SavedHost? = coroutineScope {
            val jobs = candidates.values.take(6).map { cand ->
                async {
                    val probe = ConnectionSettings(
                        host = cand.host,
                        restPort = cand.port,
                        wsPort = cand.port,
                        deviceToken = cand.deviceToken.ifBlank { failed.deviceToken },
                    )
                    val isTailscale = cand.host.startsWith("100.")
                    runCatching { api.pingFast(probe, timeoutSec = if (isTailscale) 6 else 2) }.getOrNull()?.let { cand }
                }
            }
            var found: SavedHost? = null
            val remaining = jobs.toMutableList()
            while (remaining.isNotEmpty() && found == null) {
                val res = select<Pair<kotlinx.coroutines.Deferred<SavedHost?>, SavedHost?>> {
                    for (j in remaining) {
                        j.onAwait { v -> j to v }
                    }
                }
                remaining.remove(res.first)
                if (res.second != null) found = res.second
            }
            remaining.forEach { it.cancel() }
            found
        }

        if (winner != null) {
            val token = winner.deviceToken.ifBlank { failed.deviceToken }
            settingsStore.saveConnection(
                ConnectionSettings(host = winner.host, restPort = winner.port, wsPort = winner.port, deviceToken = token)
            )
            if (token.isNotBlank() && token != currentSettings.deviceToken) {
                settingsStore.saveDeviceToken(token)
            }
            return true
        }
        return false
    }

    fun currentSettings(): ConnectionSettings = currentSettings

    suspend fun saveConnection(settings: ConnectionSettings, hostLabel: String? = null) {
        settingsStore.saveConnection(settings)
        if (settings.host.isNotBlank()) {
            settingsStore.upsertSavedHost(
                SavedHost(
                    name = hostLabel?.takeIf { it.isNotBlank() } ?: settings.host,
                    host = settings.host.trim(),
                    port = settings.restPort,
                    deviceToken = settings.deviceToken.ifBlank { currentSettings.deviceToken },
                )
            )
        }
    }

    suspend fun switchToSavedHost(saved: SavedHost) {
        settingsStore.saveConnection(ConnectionSettings(host = saved.host, restPort = saved.port, wsPort = saved.port))
        settingsStore.saveDeviceToken(saved.deviceToken)
    }

    suspend fun removeSavedHost(host: String, port: Int) {
        settingsStore.removeSavedHost(host, port)
    }

    suspend fun saveSelectedModel(model: String) {
        settingsStore.saveSelectedModel(model)
    }

    suspend fun saveCursorSize(size: Int) {
        settingsStore.saveCursorSize(size)
    }

    suspend fun saveCursorAlpha(alpha: Float) {
        settingsStore.saveCursorAlpha(alpha)
    }

    suspend fun saveCursorTilt(tilt: Float) {
        settingsStore.saveCursorTilt(tilt)
    }

    suspend fun saveCursorOffsetY(offsetY: Float) {
        settingsStore.saveCursorOffsetY(offsetY)
    }

    suspend fun saveIsMouseMode(isMouseMode: Boolean) {
        settingsStore.saveIsMouseMode(isMouseMode)
    }

    suspend fun saveKeepAliveEnabled(enabled: Boolean) {
        settingsStore.saveKeepAliveEnabled(enabled)
    }

    suspend fun saveLastTab(tab: String) {
        settingsStore.saveLastTab(tab)
    }

    suspend fun saveGameOverlayJson(jsonStr: String) {
        settingsStore.saveGameOverlayJson(jsonStr)
    }

    suspend fun saveHostMac(mac: String) {
        settingsStore.saveHostMac(mac)
    }

    /**
     * Pair against [target] (the host the user entered/tested). On success,
     * persists both the connection and the issued token. Returns null on
     * success, or a human-readable error string on failure.
     */
    suspend fun pair(target: ConnectionSettings, code: String, name: String): String? {
        val out = api.pair(target, code, name)
        return if (out.ok && out.token != null) {
            settingsStore.saveConnection(target)   // make sure the paired host is the saved host
            settingsStore.saveDeviceToken(out.token)
            null
        } else {
            out.detail
        }
    }

    fun isPaired(): Boolean = currentSettings.deviceToken.isNotBlank()
}
