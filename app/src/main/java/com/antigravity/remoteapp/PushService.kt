package com.antigravity.remoteapp

import android.content.Intent
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.net.HttpURLConnection
import java.net.URL

/**
 * Receives FCM messages pushed by the self-hosted PC script (`pc/fcm_push.py`).
 * Deep links are validated against the official Antigravity HTTPS allow-list before use.
 */
class PushService : FirebaseMessagingService() {

    override fun onNewToken(token: String) {
        if (token.isBlank()) return
        FcmConfig.saveToken(applicationContext, token)
        AlertNotificationManager.ensureChannels(applicationContext)
        Log.i(TAG, "FCM token refreshed and stored")
        FcmConfig.syncTokenIfBridgeConfigured(applicationContext, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        val data = message.data
        val notification = message.notification
        val title = firstNonBlank(
            data["title"],
            notification?.title,
            getString(R.string.alert_default_title)
        )
        val body = firstNonBlank(
            data["body"],
            notification?.body,
            message.from.orEmpty()
        )
        val usingPc = parseBool(data["using_pc"])
            ?: parseBool(data["silent"])
            ?: false
        val rawDeepLink = data["deep_link"]?.trim().orEmpty()
        val deepLink = if (rawDeepLink.isNotEmpty() && QrPayloadParser.isOfficialUrl(rawDeepLink)) {
            rawDeepLink
        } else {
            if (rawDeepLink.isNotEmpty()) Log.w(TAG, "Ignoring non-official deep_link from push")
            ""
        }
        val sessionId = data["session_id"]?.trim().orEmpty()
        val eventType = data["event_type"]?.trim().orEmpty().take(32)
        if (eventType == EVENT_BRIDGE_URL_UPDATE) {
            handleBridgeUrlUpdate(data["bridge_url"]?.trim().orEmpty())
            return
        }
        val shown = AlertNotificationManager.showAlert(
            applicationContext,
            title,
            body,
            usingPc,
            deepLink,
            sessionId,
            eventType
        )
        if (!shown) {
            Log.w(TAG, "FCM message received but notification was not displayed")
        }
    }

    override fun onDeletedMessages() {
        Log.w(TAG, "Some FCM messages were deleted before delivery")
    }

    private fun firstNonBlank(vararg values: String?): String {
        for (value in values) {
            if (!value.isNullOrBlank()) return value.trim()
        }
        return ""
    }

    private fun parseBool(value: String?): Boolean? {
        return when (value?.trim()?.lowercase()) {
            "1", "true", "yes", "on" -> true
            "0", "false", "no", "off" -> false
            else -> null
        }
    }

    private fun handleBridgeUrlUpdate(newUrlRaw: String) {
        val cleanUrl = newUrlRaw.trim().trimEnd('/')
        if (!cleanUrl.startsWith("https://", ignoreCase = true)) {
            Log.w(TAG, "Ignoring non-HTTPS bridge_url_update push")
            return
        }
        val app = applicationContext
        val storedToken = AppPrefs.bridgeToken(app)
        // Require prior first-time QR pairing on PC before accepting any dynamic URL update.
        if (storedToken.isEmpty()) {
            Log.w(TAG, "Ignoring bridge_url_update: device not paired via QR yet")
            return
        }
        // Cryptographically verify that the new tunnel URL authenticates with our paired PC token.
        val verified = try {
            val conn = (URL("$cleanUrl/health").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("X-Bridge-Token", storedToken)
            }
            try {
                conn.responseCode in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to verify pushed bridge URL: ${e.javaClass.simpleName}")
            false
        }
        if (!verified) {
            Log.w(TAG, "Rejected bridge_url_update: health check with paired token failed")
            return
        }
        AppPrefs.get(app).edit()
            .putString(AppPrefs.KEY_BRIDGE_URL, cleanUrl)
            .apply()
        Log.i(TAG, "Updated PC Bridge URL via verified FCM push")
        val broadcast = Intent(ACTION_BRIDGE_URL_UPDATED)
            .setPackage(app.packageName)
            .putExtra(EXTRA_BRIDGE_URL, cleanUrl)
        app.sendBroadcast(broadcast)
    }

    companion object {
        private const val TAG = "PushService"
        const val EVENT_BRIDGE_URL_UPDATE = "bridge_url_update"
        const val ACTION_BRIDGE_URL_UPDATED = "com.antigravity.remoteapp.ACTION_BRIDGE_URL_UPDATED"
        const val EXTRA_BRIDGE_URL = "bridge_url"
    }
}
