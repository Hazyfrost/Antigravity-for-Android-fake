package com.antigravity.remoteapp

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Handles notification quick actions (mute session 15m / dismiss) without opening the app. */
class NotificationActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val notifId = intent.getIntExtra(EXTRA_NOTIF_ID, -1)
        val sessionId = intent.getStringExtra(EXTRA_SESSION_ID).orEmpty()
        val manager = app.getSystemService(NotificationManager::class.java)
        when (intent.action) {
            ACTION_MUTE_15M -> {
                if (sessionId.isNotBlank()) {
                    AppPrefs.muteSession(app, sessionId, 15 * 60_000L)
                }
                if (notifId >= 0) manager?.cancel(notifId)
                Log.d(TAG, "Session muted for 15m from notification action")
            }
            ACTION_DISMISS -> {
                if (notifId >= 0) manager?.cancel(notifId)
            }
        }
    }

    companion object {
        private const val TAG = "NotificationAction"
        const val ACTION_MUTE_15M = "com.antigravity.remoteapp.action.NOTIF_MUTE_15M"
        const val ACTION_DISMISS = "com.antigravity.remoteapp.action.NOTIF_DISMISS"
        const val EXTRA_NOTIF_ID = "com.antigravity.remoteapp.extra.NOTIF_ID"
        const val EXTRA_SESSION_ID = "com.antigravity.remoteapp.extra.NOTIF_SESSION_ID"
    }
}
