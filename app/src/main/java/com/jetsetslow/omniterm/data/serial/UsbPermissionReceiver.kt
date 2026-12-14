package com.jetsetslow.omniterm.data.serial

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.IntentCompat

/**
 * Takes Android's answer when OmniTerm asks to use a USB serial adapter. Not exported: only the
 * PendingIntent OmniTerm hands the system reaches it, and that intent names this class.
 */
class UsbPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java) ?: return
        val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
        answer(device.deviceName, granted)
    }

    companion object {
        /** How long Android's permission sheet may wait for an answer before the request fails. */
        private const val PERMISSION_TIMEOUT_MS = 60_000L

        private val requests = UsbPermissionRequests()
        // Main-thread confinement: request, the timeouts, onReceive and cancel are all reached
        // from the main thread, like the callbacks themselves.
        private val timeouts = HashMap<String, Runnable>()
        private val handler = Handler(Looper.getMainLooper())

        /** Asks Android for [device]; [onResult] gets the answer on the main thread. */
        fun request(context: Context, manager: UsbManager, device: UsbDevice, onResult: (Boolean) -> Unit) {
            val deviceName = device.deviceName
            // Asking again for the same device answers the earlier wait with failure instead of
            // dropping it, so its caller is never left waiting on a callback that will not come.
            val replaced = requests.put(deviceName, onResult)
            if (replaced != null) {
                cancelTimeout(deviceName)
                replaced(false)
            }
            val timeout = Runnable {
                if (requests.isPending(deviceName, onResult)) {
                    requests.remove(deviceName)
                    timeouts.remove(deviceName)
                    onResult(false)
                }
            }
            timeouts[deviceName] = timeout
            handler.postDelayed(timeout, PERMISSION_TIMEOUT_MS)
            // Mutable so the system can add the device and the answer; explicit, so only this receiver gets it.
            val intent = Intent(context, UsbPermissionReceiver::class.java)
            // Before Android 12 every PendingIntent is mutable and the flag does not exist.
            val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
            val pending = PendingIntent.getBroadcast(context, device.deviceId, intent, mutable or PendingIntent.FLAG_UPDATE_CURRENT)
            manager.requestPermission(device, pending)
        }

        /**
         * Drops the wait for [deviceName] without answering it: the user walked away (the serial
         * sheet was dismissed), so a grant Android delivers afterwards finds no pending request
         * and opens nothing.
         */
        fun cancel(deviceName: String) {
            cancelTimeout(deviceName)
            requests.remove(deviceName)
        }

        private fun answer(deviceName: String, granted: Boolean) {
            cancelTimeout(deviceName)
            // A late answer after a timeout, replacement or cancel removes nothing and fires nothing.
            requests.remove(deviceName)?.invoke(granted)
        }

        private fun cancelTimeout(deviceName: String) {
            timeouts.remove(deviceName)?.let { handler.removeCallbacks(it) }
        }
    }
}

/**
 * The permission callbacks waiting on Android, one per device. Pure bookkeeping, deliberately
 * free of Android types so the replacement and expiry rules are JVM-testable: registering again
 * returns the wait it replaces (its caller answers it with failure), and removing a wait makes
 * every later answer or expiry for it a no-op.
 */
internal class UsbPermissionRequests {
    private val waiting = HashMap<String, (Boolean) -> Unit>()

    /** Registers [callback] for [deviceName]; returns the wait it replaces, if any. */
    fun put(deviceName: String, callback: (Boolean) -> Unit): ((Boolean) -> Unit)? =
        synchronized(waiting) { waiting.put(deviceName, callback) }

    /** Removes and returns the wait for [deviceName], or null when none is pending. */
    fun remove(deviceName: String): ((Boolean) -> Unit)? =
        synchronized(waiting) { waiting.remove(deviceName) }

    /** True when [callback] is still the pending wait for [deviceName]. */
    fun isPending(deviceName: String, callback: (Boolean) -> Unit): Boolean =
        synchronized(waiting) { waiting[deviceName] === callback }
}
