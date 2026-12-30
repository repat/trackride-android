package de.trackri.trackride

import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL

data class StopInfo(
    val id: Long,
    val position: Int,
    val status: String,
    val customerName: String,
    val addressLine: String,
    val postalCode: String,
    val city: String,
    val latitude: Double?,
    val longitude: Double?,
    val instructions: String?,
)

data class RouteInfo(
    val id: Long,
    val title: String?,
    val status: String,
    val currentStop: StopInfo?,
    val nextStop: StopInfo?,
    val stops: List<StopInfo>,
)

class ApiException(val statusCode: Int, message: String) : Exception(message)

/** Minimal client for the TrackRide API v1 (see trackride-server docs/api-v1.md). */
class TrackRideApi(private val store: SessionStore) {

    fun pair(serverUrl: String, pairingToken: String): Pair<String, String> {
        val body = JSONObject()
            .put("token", pairingToken)
            .put("device_label", "${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}")
        val json = request("POST", "/api/v1/device/pair", body, serverUrl = serverUrl, useStoredToken = false)
        val driver = json.optJSONObject("driver")
        return json.getString("device_token") to (driver?.optString("name") ?: "")
    }

    fun currentRoute(): RouteInfo? {
        val json = request("GET", "/api/v1/driver/route/current", null)
        val route = json.optJSONObject("route") ?: return null
        return parseRoute(route)
    }

    fun importRoute(importToken: String): RouteInfo {
        val json = request("POST", "/api/v1/device/route-import", JSONObject().put("token", importToken))
        return parseRoute(json.getJSONObject("route"))
    }

    fun startRoute(routeId: Long): RouteInfo =
        parseRoute(request("POST", "/api/v1/driver/route/$routeId/start", JSONObject()).getJSONObject("route"))

    fun endRoute(routeId: Long): RouteInfo =
        parseRoute(request("POST", "/api/v1/driver/route/$routeId/end", JSONObject()).getJSONObject("route"))

    fun stopAction(stopId: Long, action: String) {
        request("POST", "/api/v1/stops/$stopId/$action", JSONObject())
    }

    fun postLocation(payload: JSONObject) {
        request("POST", "/api/v1/device/location", payload)
    }

    private fun parseRoute(json: JSONObject): RouteInfo {
        fun optStop(obj: JSONObject?): StopInfo? {
            if (obj == null || obj.isNull("id")) return null
            return StopInfo(
                id = obj.getLong("id"),
                position = obj.optInt("position"),
                status = obj.optString("status"),
                customerName = obj.optString("customer_name"),
                addressLine = obj.optString("address_line"),
                postalCode = obj.optString("postal_code"),
                city = obj.optString("city"),
                latitude = if (obj.isNull("latitude")) null else obj.optDouble("latitude"),
                longitude = if (obj.isNull("longitude")) null else obj.optDouble("longitude"),
                instructions = if (obj.isNull("instructions")) null else obj.optString("instructions"),
            )
        }

        val stopsJson = json.optJSONArray("stops") ?: JSONArrayEmpty
        val stops = (0 until stopsJson.length()).mapNotNull { optStop(stopsJson.optJSONObject(it)) }

        return RouteInfo(
            id = json.getLong("id"),
            title = if (json.isNull("title")) null else json.optString("title"),
            status = json.optString("status"),
            currentStop = optStop(json.optJSONObject("current_stop")),
            nextStop = optStop(json.optJSONObject("next_stop")),
            stops = stops,
        )
    }

    private fun request(
        method: String,
        path: String,
        body: JSONObject?,
        serverUrl: String = store.serverUrl,
        useStoredToken: Boolean = true,
    ): JSONObject {
        val connection = (URL(serverUrl.trimEnd('/') + path).openConnection() as HttpURLConnection).apply {
            requestMethod = method
            connectTimeout = 10_000
            readTimeout = 15_000
            setRequestProperty("Accept", "application/json")
            if (useStoredToken && store.deviceToken.isNotEmpty()) {
                setRequestProperty("Authorization", "Bearer ${store.deviceToken}")
            }
            if (body != null) {
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
            }
        }

        try {
            if (body != null) {
                OutputStreamWriter(connection.outputStream).use { it.write(body.toString()) }
            }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                val message = try {
                    JSONObject(text).optJSONObject("error")?.optString("message") ?: "HTTP $code"
                } catch (e: Exception) {
                    "HTTP $code"
                }
                throw ApiException(code, message)
            }
            return if (text.isBlank()) JSONObject() else JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

    private companion object {
        val JSONArrayEmpty = org.json.JSONArray()
    }
}
