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
        warmConnectionForPush(message)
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

    /**
     * A high-priority push usually means the user is about to tap the notification: warm the
     * page now (short foreground hold, allowed from high-priority FCM) and ask the official page
     * to reconnect its streams, so the app opens onto a live connection instead of a dead one.
     */
    private fun warmConnectionForPush(message: RemoteMessage) {
        if (message.priority != RemoteMessage.PRIORITY_HIGH) return
        if (MainActivity.isForeground) return
        try {
            KeepAliveService.startWarmHold(applicationContext, 2 * 60_000L)
        } catch (e: Exception) {
            Log.d(TAG, "push warm hold skipped: ${e.javaClass.simpleName}")
        }
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            ConnectionSupervisor.start(applicationContext)
            ConnectionSupervisor.softReconnect()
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
        // Verify the new URL is our paired PC WITHOUT sending the token to it: the server
        // must answer HMAC-SHA256(token, "ag-bridge-identity:" + nonce). A fake URL learns nothing.
        val verified = try {
            val nonce = ByteArray(24).also { java.security.SecureRandom().nextBytes(it) }
                .let { android.util.Base64.encodeToString(it, android.util.Base64.URL_SAFE or android.util.Base64.NO_WRAP or android.util.Base64.NO_PADDING) }
            val conn = (URL("$cleanUrl/identity/challenge?nonce=$nonce").openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                instanceFollowRedirects = false
            }
            try {
                if (conn.responseCode !in 200..299) {
                    false
                } else {
                    val body = conn.inputStream.bufferedReader().use { it.readText().take(4096) }
                    val mac = org.json.JSONObject(body).optString("mac", "")
                    val expected = javax.crypto.Mac.getInstance("HmacSHA256").run {
                        init(javax.crypto.spec.SecretKeySpec(storedToken.toByteArray(Charsets.UTF_8), "HmacSHA256"))
                        doFinal("ag-bridge-identity:$nonce".toByteArray(Charsets.UTF_8))
                    }.joinToString("") { "%02x".format(it) }
                    java.security.MessageDigest.isEqual(
                        expected.toByteArray(Charsets.US_ASCII),
                        mac.lowercase().toByteArray(Charsets.US_ASCII)
                    )
                }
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
