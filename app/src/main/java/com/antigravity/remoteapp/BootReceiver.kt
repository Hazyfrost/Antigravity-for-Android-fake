package com.antigravity.remoteapp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat

/** Starts the foreground service after boot (broadcast fires after first unlock). */
class BootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        Log.d(TAG, "onReceive BOOT_COMPLETED")
        if (AppPrefs.isLightweight(context)) {
            Log.d(TAG, "Lightweight mode active: skipping KeepAliveService boot start")
            return
        }
        try {
            // Android 15 forbids starting a dataSync FGS from BOOT_COMPLETED; the service
            // switches to its declared specialUse type when launched from boot on API 35+.
            KeepAliveService.markBootStart()
            ContextCompat.startForegroundService(
                context,
                Intent(context, KeepAliveService::class.java).putExtra(
                    KeepAliveService.EXTRA_BOOT_START,
                    true
                )
            )
        } catch (e: Exception) {
            KeepAliveService.clearBootStart()
            Log.e(TAG, "Failed to start KeepAliveService on boot", e)
        }
    }

    private companion object {
        const val TAG = "BootReceiver"
    }
}
