package de.trackri.trackride

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persists the server URL + device token and the offline location queue.
 *
 * NOTE: token storage here is plain SharedPreferences for the skeleton.
 * Before release, migrate to EncryptedSharedPreferences (or Android
 * Keystore-backed storage) — see README "Known limitations".
 */
class SessionStore(context: Context) {
    private val prefs = context.getSharedPreferences("trackride", Context.MODE_PRIVATE)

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

    val isPaired: Boolean get() = deviceToken.isNotEmpty() && serverUrl.isNotEmpty()

    fun clear() {
        prefs.edit().clear().apply()
    }

    // --- Offline location queue (persisted JSON array of payload objects) ---

    fun enqueueLocation(payload: JSONObject) {
        val queue = pendingLocations()
        queue.put(payload)
        prefs.edit().putString(KEY_QUEUE, queue.toString()).apply()
    }

    fun pendingLocations(): JSONArray {
        val raw = prefs.getString(KEY_QUEUE, null) ?: return JSONArray()
        return try {
            JSONArray(raw)
        } catch (e: Exception) {
            JSONArray()
        }
    }

    fun replacePendingLocations(queue: JSONArray) {
        prefs.edit().putString(KEY_QUEUE, queue.toString()).apply()
    }

    fun pendingCount(): Int = pendingLocations().length()

    companion object {
        private const val KEY_SERVER_URL = "server_url"
        private const val KEY_DEVICE_TOKEN = "device_token"
        private const val KEY_DRIVER_NAME = "driver_name"
        private const val KEY_ROUTE_ID = "route_id"
        private const val KEY_QUEUE = "pending_locations"
    }
}
