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
import android.net.ConnectivityManager
import android.net.Network
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import androidx.core.app.NotificationCompat
import org.json.JSONObject
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import kotlin.math.abs

/**
 * Foreground location reporting while a route is active.
 *
 * Reliability concepts adapted from the Traccar Client SDK (Apache-2.0;
 * see https://github.com/traccar/traccar-client-sdk) and implemented
 * here directly: SQLite FIFO offline queue with network-aware retry and
 * exponential backoff, a distance/time/heading acceptance filter,
 * fast first fix, START_REDELIVER_INTENT, and boot restart via
 * [BootReceiver]. Uploads use TrackRide's own JSON API — not the
 * OsmAnd/Traccar server protocol.
 *
 * Uses the platform LocationManager (GPS + network providers) — no
 * Google Play Services required. Accuracy/speed/heading come straight
 * from the platform Location object and are sent only when present.
 */
class LocationService : Service() {
    private lateinit var store: SessionStore
    private lateinit var api: TrackRideApi
    private var locationManager: LocationManager? = null
    private var connectivityManager: ConnectivityManager? = null
    private val executor = Executors.newSingleThreadExecutor()

    // Acceptance-filter + backoff state (service-lifetime only).
    private var lastAccepted: Location? = null
    private var nextRetryAtMs: Long = 0L
    private var retryDelayMs: Long = INITIAL_RETRY_DELAY_MS

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            handleLocation(location)
        }

        override fun onLocationChanged(locations: List<Location>) {}
        override fun onFlushComplete(requestCode: Int) {}
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            executor.execute {
                flushQueue(force = true)
            }
        }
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
        registerConnectivityCallback()
        store.logEvent("Tracking service started.")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startListening()
        requestFastFirstFix()
        executor.execute { flushQueue(force = true) }
        return START_REDELIVER_INTENT
    }

    override fun onDestroy() {
        locationManager?.removeUpdates(listener)
        connectivityManager?.unregisterNetworkCallback(networkCallback)
        executor.shutdownNow()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    @SuppressLint("MissingPermission")
    private fun startListening() {
        val manager = getSystemService(LOCATION_SERVICE) as LocationManager
        locationManager = manager

        // ~10 s / 5 m cadence while moving (tune after device testing);
        // the acceptance filter below decides what actually gets uploaded.
        for (provider in enabledProviders(manager)) {
            try {
                manager.requestLocationUpdates(provider, 10_000L, 5f, listener)
            } catch (e: Exception) {
                // Provider unavailable — the other one may still deliver.
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun requestFastFirstFix() {
        val manager = locationManager ?: return
        val provider = bestProvider(manager) ?: return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                manager.getCurrentLocation(provider, null, executor) { location ->
                    if (location != null) {
                        handleLocation(location)
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                manager.requestSingleUpdate(provider, listener, mainLooper)
            }
        } catch (e: Exception) {
            // Periodic updates will deliver the first fix shortly anyway.
        }
    }

    private fun enabledProviders(manager: LocationManager): List<String> {
        val providers = listOfNotNull(
            if (manager.isProviderEnabled(LocationManager.GPS_PROVIDER)) LocationManager.GPS_PROVIDER else null,
            if (manager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) LocationManager.NETWORK_PROVIDER else null,
        )
        return providers.ifEmpty { listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) }
    }

    private fun bestProvider(manager: LocationManager): String? =
        enabledProviders(manager).firstOrNull { it == LocationManager.GPS_PROVIDER }
            ?: enabledProviders(manager).firstOrNull()

    /**
     * Distance/time/heading acceptance filter (Traccar-style): upload when
     * the device moved far enough, enough time passed (heartbeat while
     * stationary), or it turned sharply while moving. While stationary
     * this yields roughly one upload per minute instead of one per 10 s.
     */
    private fun shouldAccept(location: Location): Boolean {
        val last = lastAccepted ?: return true
        val distance = location.distanceTo(last)
        if (distance >= MIN_DISTANCE_METERS) return true

        val elapsedMs = location.time - last.time
        if (elapsedMs >= HEARTBEAT_INTERVAL_MS) return true

        if (location.hasBearing() && last.hasBearing() && location.hasSpeed() && location.speed > 1f) {
            var diff = abs(location.bearing - last.bearing) % 360f
            if (diff > 180f) diff = 360f - diff
            if (diff >= MIN_HEADING_CHANGE_DEGREES) return true
        }

        return false
    }

    private fun handleLocation(location: Location) {
        if (!shouldAccept(location)) {
            return
        }
        lastAccepted = location

        val payload = payloadFrom(location)
        executor.execute {
            flushQueue()
            try {
                api.postLocation(payload)
                onUploadSuccess()
            } catch (e: Exception) {
                store.locationQueue.enqueue(payload)
                onUploadFailure()
                store.logEvent("Queued location (upload failed): ${e.message}")
            }
        }
    }

    /**
     * Drain the offline queue oldest-first. Stops at the first failure
     * and backs off exponentially (5 s → 5 min) unless forced by a
     * connectivity regain.
     */
    private fun flushQueue(force: Boolean = false) {
        if (!force && System.currentTimeMillis() < nextRetryAtMs) {
            return
        }

        var uploaded = 0
        while (true) {
            val (id, payload) = store.locationQueue.peekOldest() ?: break
            try {
                api.postLocation(payload)
                store.locationQueue.delete(id)
                uploaded++
            } catch (e: Exception) {
                onUploadFailure()
                store.logEvent("Queue flush stopped (${store.locationQueue.count()} pending): ${e.message}")
                return
            }
        }

        if (uploaded > 0) {
            onUploadSuccess()
            store.logEvent("Uploaded $uploaded queued location(s).")
        }
    }

    private fun onUploadSuccess() {
        retryDelayMs = INITIAL_RETRY_DELAY_MS
        nextRetryAtMs = 0L
    }

    private fun onUploadFailure() {
        nextRetryAtMs = System.currentTimeMillis() + retryDelayMs
        retryDelayMs = minOf(retryDelayMs * 2, MAX_RETRY_DELAY_MS)
    }

    private fun registerConnectivityCallback() {
        val manager = getSystemService(ConnectivityManager::class.java) ?: return
        connectivityManager = manager
        try {
            manager.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            // Connectivity callbacks unsupported — next ping retries anyway.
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

        private const val MIN_DISTANCE_METERS = 15f
        private const val HEARTBEAT_INTERVAL_MS = 60_000L
        private const val MIN_HEADING_CHANGE_DEGREES = 30f

        private const val INITIAL_RETRY_DELAY_MS = 5_000L
        private const val MAX_RETRY_DELAY_MS = 300_000L
    }
}
