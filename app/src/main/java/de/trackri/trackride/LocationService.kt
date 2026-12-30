package de.trackri.trackride

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors

/**
 * Foreground location reporting while a route is active.
 *
 * Uses the platform LocationManager (GPS + network providers) — no Google
 * Play Services required. Accuracy/speed/heading come straight from the
 * platform Location object and are sent only when present (has*()).
 * Failed uploads are queued persistently and retried on the next ping.
 */
class LocationService : Service() {
    private lateinit var store: SessionStore
    private lateinit var api: TrackRideApi
    private var locationManager: LocationManager? = null
    private val executor = Executors.newSingleThreadExecutor()

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val payload = payloadFrom(location)
            executor.execute {
                flushQueue()
                try {
                    api.postLocation(payload)
                } catch (e: Exception) {
                    store.enqueueLocation(payload)
                }
            }
        }

        override fun onLocationChanged(locations: List<Location>) {}
        override fun onFlushComplete(requestCode: Int) {}
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    override fun onCreate() {
        super.onCreate()
        store = SessionStore(this)
        api = TrackRideApi(store)
        createNotificationChannel()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, buildNotification(), foregroundType())
        } else {
            startForeground(NOTIFICATION_ID, buildNotification())
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startListening()
        return START_STICKY
    }

    override fun onDestroy() {
        locationManager?.removeUpdates(listener)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    private fun startListening() {
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = manager
        val providers = listOfNotNull(
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else null,
            if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else null,
        ).ifEmpty { listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) }

        // ~10 s / 5 m cadence while moving (tune after device testing).
        for (provider in providers) {
            try {
                manager.requestLocationUpdates(provider, 10_000L, 5f, listener)
            } catch (e: Exception) {
                // Provider unavailable — the other one may still deliver.
            }
        }
    }

    private fun payloadFrom(location: Location): JSONObject {
        val payload = JSONObject()
            .put("latitude", location.latitude)
            .put("longitude", location.longitude)
            .put("recorded_at", Instant.ofEpochMilli(location.time).toString())
            .put("client_event_id", UUID.randomUUID().toString())
        store.activeRouteId?.let { payload.put("route_id", it) }
        if (location.hasAccuracy()) payload.put("accuracy_meters", location.accuracy.toDouble())
        if (location.hasSpeed()) payload.put("speed_kmh", (location.speed * 3.6).toDouble())
        if (location.hasBearing()) payload.put("heading_degrees", location.bearing.toInt())
        return payload
    }

    private fun flushQueue() {
        val queue = store.pendingLocations()
        if (queue.length() == 0) return
        val remaining = org.json.JSONArray()
        var failed = false
        for (i in 0 until queue.length()) {
            val item = queue.optJSONObject(i) ?: continue
            if (failed) {
                remaining.put(item)
                continue
            }
            try {
                api.postLocation(item)
            } catch (e: Exception) {
                failed = true
                remaining.put(item)
            }
        }
        store.replacePendingLocations(remaining)
    }

    private fun createNotificationChannel() {
        val manager = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Location tracking",
            NotificationManager.IMPORTANCE_LOW,
        ).apply { description = "Shows while TrackRide reports your location on an active route" }
        manager.createNotificationChannel(channel)
    }

    private fun buildNotification(): Notification =
        NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("TrackRide")
            .setContentText("Location tracking active for your route")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .build()

    private fun foregroundType(): Int =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else {
            0
        }

    companion object {
        private const val CHANNEL_ID = "location_tracking"
        private const val NOTIFICATION_ID = 1
    }
}
