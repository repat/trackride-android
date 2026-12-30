package de.trackri.trackride

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {
    private lateinit var store: SessionStore
    private lateinit var api: TrackRideApi
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var pairingSection: View
    private lateinit var driverSection: View
    private lateinit var serverUrlInput: EditText
    private lateinit var pairTokenInput: EditText
    private lateinit var importTokenInput: EditText
    private lateinit var statusText: TextView
    private lateinit var currentStopText: TextView
    private lateinit var nextStopText: TextView
    private lateinit var messageText: TextView
    private lateinit var logText: TextView
    private lateinit var trackingButton: Button

    private var currentRoute: RouteInfo? = null
    private var tracking = false
    private var pendingScanPurpose: String = PURPOSE_PAIR

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            launchScanner()
        } else {
            showMessage("Camera permission is required to scan QR codes. You can paste the token manually instead.")
        }
    }

    private val locationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true) {
            toggleTracking()
        } else {
            showMessage("Location permission is required for tracking.")
        }
    }

    private val scanLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val payload = result.data?.getStringExtra(QrScannerActivity.EXTRA_PAYLOAD)
            if (!payload.isNullOrBlank()) {
                handleScannedPayload(payload, pendingScanPurpose)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        store = SessionStore(this)
        api = TrackRideApi(store)

        pairingSection = findViewById(R.id.pairingSection)
        driverSection = findViewById(R.id.driverSection)
        serverUrlInput = findViewById(R.id.serverUrlInput)
        pairTokenInput = findViewById(R.id.pairTokenInput)
        importTokenInput = findViewById(R.id.importTokenInput)
        statusText = findViewById(R.id.statusText)
        currentStopText = findViewById(R.id.currentStopText)
        nextStopText = findViewById(R.id.nextStopText)
        messageText = findViewById(R.id.messageText)
        logText = findViewById(R.id.logText)
        trackingButton = findViewById(R.id.trackingButton)

        findViewById<Button>(R.id.pairButton).setOnClickListener { pair() }
        findViewById<Button>(R.id.scanPairButton).setOnClickListener { startScan(PURPOSE_PAIR) }
        findViewById<Button>(R.id.refreshButton).setOnClickListener { refreshRoute() }
        findViewById<Button>(R.id.startRouteButton).setOnClickListener { routeAction(start = true) }
        findViewById<Button>(R.id.endRouteButton).setOnClickListener { routeAction(start = false) }
        findViewById<Button>(R.id.departButton).setOnClickListener { stopAction("depart") }
        findViewById<Button>(R.id.arriveButton).setOnClickListener { stopAction("arrive") }
        findViewById<Button>(R.id.completeButton).setOnClickListener { stopAction("complete") }
        findViewById<Button>(R.id.skipButton).setOnClickListener { stopAction("skip") }
        findViewById<Button>(R.id.navigateButton).setOnClickListener { openNavigation() }
        findViewById<Button>(R.id.importButton).setOnClickListener { importRoute() }
        findViewById<Button>(R.id.scanImportButton).setOnClickListener { startScan(PURPOSE_IMPORT) }
        findViewById<Button>(R.id.unpairButton).setOnClickListener { unpair() }
        trackingButton.setOnClickListener { toggleTracking() }

        if (store.serverUrl.isNotEmpty()) {
            serverUrlInput.setText(store.serverUrl)
        }

        updateUi()
        if (store.isPaired) {
            refreshRoute()
        }
    }

    private fun startScan(purpose: String) {
        pendingScanPurpose = purpose
        if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchScanner()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchScanner() {
        scanLauncher.launch(Intent(this, QrScannerActivity::class.java))
    }

    private fun handleScannedPayload(raw: String, purpose: String) {
        val trimmed = raw.trim()
        var serverUrl: String? = null
        var token = trimmed

        if (trimmed.startsWith("{")) {
            try {
                val json = org.json.JSONObject(trimmed)
                serverUrl = json.optString("server_url").takeIf { it.isNotEmpty() }
                token = json.optString("token", trimmed)
            } catch (e: Exception) {
                // Not JSON — treat the whole payload as the token.
            }
        }

        if (purpose == PURPOSE_IMPORT) {
            importTokenInput.setText(token)
            importRoute()
        } else {
            if (serverUrl != null) {
                serverUrlInput.setText(serverUrl)
            }
            pairTokenInput.setText(token)
            if (serverUrlInput.text.isNotBlank() && pairTokenInput.text.isNotBlank()) {
                pair()
            }
        }
    }

    private fun pair() {
        val url = serverUrlInput.text.toString().trim()
        val token = pairTokenInput.text.toString().trim()
        if (url.isEmpty() || token.isEmpty()) {
            showMessage("Enter server URL and pairing token.")
            return
        }

        runAsync("Pairing…") {
            val (deviceToken, driverName) = api.pair(url, token)
            store.serverUrl = url
            store.deviceToken = deviceToken
            store.driverName = driverName
            "Paired${if (driverName.isNotEmpty()) " as $driverName" else ""}."
        }
    }

    private fun refreshRoute() {
        runAsync("Loading route…") {
            val route = api.currentRoute()
            currentRoute = route
            store.activeRouteId = route?.id
            route?.let { "Route: ${it.title ?: ("#" + it.id)} (${it.status})" } ?: "No route today."
        }
    }

    private fun routeAction(start: Boolean) {
        val route = currentRoute ?: run {
            showMessage("No route loaded — tap “Refresh route” first.")
            return
        }
        runAsync(if (start) "Starting route…" else "Ending route…") {
            currentRoute = if (start) api.startRoute(route.id) else api.endRoute(route.id)
            if (!start) store.activeRouteId = null
            "Route ${currentRoute?.status}."
        }
    }

    private fun stopAction(action: String) {
        val stop = currentRoute?.currentStop ?: run {
            showMessage("No current stop.")
            return
        }
        runAsync("Sending $action…") {
            api.stopAction(stop.id, action)
            currentRoute = api.currentRoute()
            "Stop ${stop.position}: $action."
        }
    }

    private fun importRoute() {
        val token = importTokenInput.text.toString().trim()
        if (token.isEmpty()) {
            showMessage("Paste the route-import token from the QR e-mail.")
            return
        }
        runAsync("Loading route from QR token…") {
            val route = api.importRoute(token)
            currentRoute = route
            store.activeRouteId = route.id
            "Route loaded: ${route.title ?: ("#" + route.id)}."
        }
    }

    private fun openNavigation() {
        val stop = currentRoute?.currentStop
        if (stop == null) {
            showMessage("No current stop to navigate to.")
            return
        }
        val uri = if (stop.latitude != null && stop.longitude != null) {
            Uri.parse("geo:${stop.latitude},${stop.longitude}?q=${stop.latitude},${stop.longitude}(${Uri.encode(stop.customerName)})")
        } else {
            val query = Uri.encode("${stop.addressLine}, ${stop.postalCode} ${stop.city}")
            Uri.parse("geo:0,0?q=$query")
        }
        startActivity(Intent(Intent.ACTION_VIEW, uri))
    }

    private fun toggleTracking() {
        if (tracking) {
            store.trackingEnabled = false
            stopService(Intent(this, LocationService::class.java))
            tracking = false
            showMessage("Location tracking stopped.")
        } else {
            if (!hasLocationPermission()) {
                requestLocationPermission()
                return
            }
            val routeId = currentRoute?.id ?: store.activeRouteId
            if (routeId == null && currentRoute == null) {
                showMessage("Load or start a route first — location is only reported during a route.")
                return
            }
            store.activeRouteId = routeId
            store.trackingEnabled = true
            val intent = Intent(this, LocationService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
            tracking = true
            showMessage("Location tracking started.")
        }
        updateUi()
    }

    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationPermission() {
        val permissions = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        locationPermissionLauncher.launch(permissions.toTypedArray())
    }


    private fun unpair() {
        if (tracking) {
            stopService(Intent(this, LocationService::class.java))
            tracking = false
        }
        store.clear()
        currentRoute = null
        pairTokenInput.text.clear()
        importTokenInput.text.clear()
        updateUi()
        showMessage("Unpaired. This phone will no longer report locations.")
    }

    private fun runAsync(pendingMessage: String, work: () -> String) {
        showMessage(pendingMessage)
        executor.execute {
            val result = try {
                work()
            } catch (e: ApiException) {
                "Error ${e.statusCode}: ${e.message}"
            } catch (e: Exception) {
                "Failed: ${e.message}"
            }
            runOnUiThread {
                showMessage(result)
                updateUi()
            }
        }
    }

    private fun updateUi() {
        val paired = store.isPaired
        pairingSection.visibility = if (paired) View.GONE else View.VISIBLE
        driverSection.visibility = if (paired) View.VISIBLE else View.GONE

        statusText.text = if (paired) {
            "Paired${if (store.driverName.isNotEmpty()) " as ${store.driverName}" else ""} · ${store.serverUrl}"
        } else {
            "Not paired"
        }

        val route = currentRoute
        currentStopText.text = when {
            route == null -> "No route loaded."
            route.currentStop == null -> "No upcoming stops."
            else -> formatStop("Current", route.currentStop)
        }
        nextStopText.text = route?.nextStop?.let { formatStop("Next", it) } ?: ""
        trackingButton.text = if (tracking) "Stop location tracking" else "Start location tracking"

        val logs = store.recentLogs()
        logText.text = logs.joinToString("\n")
        logText.visibility = if (logs.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun formatStop(label: String, stop: StopInfo): String =
        "$label stop ${stop.position}: ${stop.customerName}\n${stop.addressLine}, ${stop.postalCode} ${stop.city} (${stop.status})"

    private fun showMessage(message: String) {
        messageText.text = message
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val PURPOSE_PAIR = "pair"
        private const val PURPOSE_IMPORT = "import"
    }
}
