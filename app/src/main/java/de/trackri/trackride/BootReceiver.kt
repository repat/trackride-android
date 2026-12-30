package de.trackri.trackride

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * Restarts location tracking after a reboot or app update — but only if
 * the driver had tracking switched on. Concept adapted from the Traccar
 * Client SDK's boot receiver (Apache-2.0); implementation is ours.
 *
 * Note: starting a foreground service from a background broadcast is
 * restricted on newer Android versions; failures are caught and logged
 * rather than crashing, and tracking resumes next time the app opens.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }

        val store = SessionStore(context)
        if (!store.isPaired || !store.trackingEnabled) {
            return
        }

        try {
            val serviceIntent = Intent(context, LocationService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }
            store.logEvent("Tracking restarted after $action.")
        } catch (e: Exception) {
            store.logEvent("Boot restart failed: ${e.message}")
        }
    }
}
