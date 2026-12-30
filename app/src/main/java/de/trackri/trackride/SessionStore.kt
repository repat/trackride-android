package de.trackri.trackride

import android.content.Context
import org.json.JSONArray
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/**
 * Persists the server URL + device token, the tracking toggle, the
 * diagnostics log, and owns the offline location queue.
 *
 * NOTE: token storage here is plain SharedPreferences for now. Before
 * release, migrate to EncryptedSharedPreferences (or Android
 * Keystore-backed storage) — see README "Known limitations".
 */
class SessionStore(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("trackride", Context.MODE_PRIVATE)

    val locationQueue: LocationQueue = LocationQueue(appContext)

    var serverUrl: String
        get() = prefs.getString(KEY_SERVER_URL, "") ?: ""
        set(value) = prefs.edit().putString(KEY_SERVER_URL, value.trimEnd('/')).apply()

    var deviceToken: String
        get() = prefs.getString(KEY_DEVICE_TOKEN, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DEVICE_TOKEN, value).apply()

    var driverName: String
        get() = prefs.getString(KEY_DRIVER_NAME, "") ?: ""
        set(value) = prefs.edit().putString(KEY_DRIVER_NAME, value).apply()

    var activeRouteId: Long?
        get() = prefs.getLong(KEY_ROUTE_ID, -1L).takeIf { it >= 0 }
        set(value) = prefs.edit().putLong(KEY_ROUTE_ID, value ?: -1L).apply()

    /** Whether the user turned tracking on — used by BootReceiver to resume after reboot. */
    var trackingEnabled: Boolean
        get() = prefs.getBoolean(KEY_TRACKING_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_TRACKING_ENABLED, value).apply()

    val isPaired: Boolean get() = deviceToken.isNotEmpty() && serverUrl.isNotEmpty()

    fun clear() {
        prefs.edit().clear().apply()
    }

    // --- Diagnostics log (bounded, most recent last) ---

    fun logEvent(message: String) {
        val events = recentLogsRaw()
        val stamp = LocalTime.now().format(TIME_FORMAT)
        events.put("$stamp  $message")
        while (events.length() > MAX_LOG_ENTRIES) {
            events.remove(0)
        }
        prefs.edit().putString(KEY_LOG, events.toString()).apply()
    }

    fun recentLogs(limit: Int = 12): List<String> {
        val raw = recentLogsRaw()
        return (0 until raw.length()).map { raw.optString(it) }.takeLast(limit)
    }

    private fun recentLogsRaw(): JSONArray {
        val raw = prefs.getString(KEY_LOG, null) ?: return JSONArray()
        return try {
            JSONArray(raw)
        } catch (e: Exception) {
            JSONArray()
        }
    }

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_DRIVER_NAME = "driver_name"
        private const val KEY_ROUTE_ID = "route_id"
        private const val KEY_TRACKING_ENABLED = "tracking_enabled"
        private const val KEY_LOG = "diagnostics_log"
        private const val MAX_LOG_ENTRIES = 50
        private val TIME_FORMAT = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
