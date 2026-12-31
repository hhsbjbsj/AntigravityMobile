package de.xyourp.antigravitymobile.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import de.xyourp.antigravitymobile.net.ApiClient
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "antigravity_settings")

/** Persists connection settings and the last-selected model in DataStore. */
class SettingsStore(private val context: Context) {

    private object Keys {
        val HOST = stringPreferencesKey("host")
        val REST_PORT = intPreferencesKey("rest_port")
        val WS_PORT = intPreferencesKey("ws_port")
        val DEVICE_TOKEN = stringPreferencesKey("device_token")
        val MODEL = stringPreferencesKey("selected_model")
        val CURSOR_SIZE = intPreferencesKey("cursor_size")
        val CURSOR_ALPHA = floatPreferencesKey("cursor_alpha")
        val CURSOR_TILT = floatPreferencesKey("cursor_tilt")
        val CURSOR_OFFSET_Y = floatPreferencesKey("cursor_offset_y")
        val IS_MOUSE_MODE = androidx.datastore.preferences.core.booleanPreferencesKey("is_mouse_mode")
        val KEEP_ALIVE_ENABLED = androidx.datastore.preferences.core.booleanPreferencesKey("keep_alive_enabled")
        val SAVED_HOSTS = stringPreferencesKey("saved_hosts_json")
        val LAST_TAB = stringPreferencesKey("last_tab")
        val GAME_OVERLAY_JSON = stringPreferencesKey("game_overlay_json")
        val HOST_MAC = stringPreferencesKey("host_mac")
    }

    val settings: Flow<ConnectionSettings> = context.dataStore.data.map { p ->
        ConnectionSettings(
            host = p[Keys.HOST] ?: "",
            restPort = p[Keys.REST_PORT] ?: 5000,
            wsPort = p[Keys.WS_PORT] ?: 5000,
            deviceToken = p[Keys.DEVICE_TOKEN] ?: "",
        )
    }

    val selectedModel: Flow<String?> = context.dataStore.data.map { it[Keys.MODEL] }

    val cursorSize: Flow<Int> = context.dataStore.data.map { it[Keys.CURSOR_SIZE] ?: 32 }
    val cursorAlpha: Flow<Float> = context.dataStore.data.map { it[Keys.CURSOR_ALPHA] ?: 1.0f }
    val cursorTilt: Flow<Float> = context.dataStore.data.map { it[Keys.CURSOR_TILT] ?: 0f }
    val cursorOffsetY: Flow<Float> = context.dataStore.data.map { it[Keys.CURSOR_OFFSET_Y] ?: 0f }
    val isMouseMode: Flow<Boolean> = context.dataStore.data.map { it[Keys.IS_MOUSE_MODE] ?: false }
    val keepAliveEnabled: Flow<Boolean> = context.dataStore.data.map { it[Keys.KEEP_ALIVE_ENABLED] ?: false }
    val savedHosts: Flow<List<SavedHost>> = context.dataStore.data.map { p ->
        val raw = p[Keys.SAVED_HOSTS].orEmpty()
        if (raw.isBlank()) emptyList()
        else runCatching { ApiClient.json.decodeFromString<List<SavedHost>>(raw) }.getOrDefault(emptyList())
    }
    /** The last tab the user was on, restored on next launch. Null until set. */
    val lastTab: Flow<String?> = context.dataStore.data.map { it[Keys.LAST_TAB] }

    /** Saved JSON for custom virtual gamepad / keyboard overlay layout. */
    val gameOverlayJson: Flow<String?> = context.dataStore.data.map { it[Keys.GAME_OVERLAY_JSON] }

    /** Primary Ethernet MAC address learned from the PC for Wake-on-LAN remote boot. */
    val hostMac: Flow<String> = context.dataStore.data.map { it[Keys.HOST_MAC] ?: "" }

    suspend fun saveConnection(settings: ConnectionSettings) {
        context.dataStore.edit { p ->
            p[Keys.HOST] = settings.host.trim()
            p[Keys.REST_PORT] = settings.restPort
            p[Keys.WS_PORT] = settings.wsPort
        }
    }

    suspend fun saveDeviceToken(token: String) {
        context.dataStore.edit { it[Keys.DEVICE_TOKEN] = token }
    }

    suspend fun saveSelectedModel(model: String) {
        context.dataStore.edit { it[Keys.MODEL] = model }
    }

    suspend fun saveCursorSize(size: Int) {
        context.dataStore.edit { it[Keys.CURSOR_SIZE] = size }
    }

    suspend fun saveCursorAlpha(alpha: Float) {
        context.dataStore.edit { it[Keys.CURSOR_ALPHA] = alpha }
    }

    suspend fun saveCursorTilt(tilt: Float) {
        context.dataStore.edit { it[Keys.CURSOR_TILT] = tilt }
    }

    suspend fun saveCursorOffsetY(offsetY: Float) {
        context.dataStore.edit { it[Keys.CURSOR_OFFSET_Y] = offsetY }
    }

    suspend fun saveIsMouseMode(isMouseMode: Boolean) {
        context.dataStore.edit { it[Keys.IS_MOUSE_MODE] = isMouseMode }
    }

    suspend fun saveKeepAliveEnabled(enabled: Boolean) {
        context.dataStore.edit { it[Keys.KEEP_ALIVE_ENABLED] = enabled }
    }

    suspend fun upsertSavedHost(entry: SavedHost) {
        val current = savedHosts.first().toMutableList()
        val idx = current.indexOfFirst { it.host.equals(entry.host, ignoreCase = true) && it.port == entry.port }
        val merged = if (idx >= 0) {
            val prev = current[idx]
            entry.copy(
                name = entry.name.ifBlank { prev.name },
                deviceToken = entry.deviceToken.ifBlank { prev.deviceToken },
                mac = entry.mac.ifBlank { prev.mac },
            )
        } else {
            entry.copy(name = entry.name.ifBlank { entry.host })
        }
        if (idx >= 0) current[idx] = merged else current.add(0, merged)
        context.dataStore.edit { it[Keys.SAVED_HOSTS] = ApiClient.json.encodeToString(current.take(12)) }
    }

    suspend fun removeSavedHost(host: String, port: Int) {
        val filtered = savedHosts.first().filterNot { it.host.equals(host, ignoreCase = true) && it.port == port }
        context.dataStore.edit { it[Keys.SAVED_HOSTS] = ApiClient.json.encodeToString(filtered) }
    }

    suspend fun saveLastTab(tab: String) {
        context.dataStore.edit { it[Keys.LAST_TAB] = tab }
    }

    suspend fun saveGameOverlayJson(jsonStr: String) {
        context.dataStore.edit { it[Keys.GAME_OVERLAY_JSON] = jsonStr }
    }

    suspend fun saveHostMac(mac: String) {
        context.dataStore.edit { it[Keys.HOST_MAC] = mac.trim().uppercase() }
    }
}
