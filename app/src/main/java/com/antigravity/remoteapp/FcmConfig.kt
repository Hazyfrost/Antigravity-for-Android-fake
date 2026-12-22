package com.antigravity.remoteapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject

/**
 * Runtime Firebase configuration without the google-services Gradle plugin or hardcoded keys.
 *
 * The app builds with no Firebase secrets. If the user later places their own
 * `app/src/main/assets/fcm-config.json` (generated from google-services.json via
 * `pc/make_fcm_config.py`), Firebase is initialized at runtime and FCM tokens/messages work.
 */
object FcmConfig {
    private const val TAG = "FcmConfig"
    private const val ASSET_NAME = "fcm-config.json"

    @Volatile
    private var attempted = false

    @Volatile
    private var initialized = false

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun initIfConfigured(context: Context): Boolean {
        if (initialized) return true
        synchronized(this) {
            if (initialized) return true
            if (attempted) return false
            attempted = true
            val app = context.applicationContext
            return try {
                val raw = app.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
                val json = JSONObject(raw)
                val applicationId = firstNonPlaceholder(
                    json, "application_id", "mobilesdk_app_id", "app_id"
                ) ?: return false
                val apiKey = firstNonPlaceholder(json, "api_key", "apiKey", "current_key")
                    ?: return false
                val senderId = firstNonPlaceholder(
                    json, "gcm_defaultSenderId", "gcmSenderId", "sender_id", "project_number"
                ) ?: return false
                val projectId = firstNonPlaceholder(json, "project_id", "projectId")
                    ?: return false
                val existing = FirebaseApp.getApps(app).firstOrNull { it.name == "[DEFAULT]" }
                if (existing == null) {
                    val builder = FirebaseOptions.Builder()
                        .setApplicationId(applicationId)
                        .setApiKey(apiKey)
                        .setGcmSenderId(senderId)
                        .setProjectId(projectId)
                    firstNonPlaceholder(json, "storage_bucket", "storageBucket")?.let {
                        builder.setStorageBucket(it)
                    }
                    firstNonPlaceholder(json, "database_url", "databaseUrl")?.let {
                        builder.setDatabaseUrl(it)
                    }
                    FirebaseApp.initializeApp(app, builder.build())
                }
                initialized = true
                Log.i(TAG, "Firebase initialized from assets/$ASSET_NAME")
                true
            } catch (e: java.io.FileNotFoundException) {
                Log.d(TAG, "No assets/$ASSET_NAME; FCM disabled (optional)")
                false
            } catch (e: Exception) {
                // Do not log raw JSON or credential values.
                Log.w(TAG, "FCM config invalid or unavailable: ${e.javaClass.simpleName}")
                false
            }
        }
    }

    fun getSavedToken(context: Context): String =
        AppPrefs.get(context).getString(AppPrefs.KEY_FCM_TOKEN, "").orEmpty()

    fun saveToken(context: Context, token: String) {
        if (token.isBlank()) return
        AppPrefs.get(context).edit().putString(AppPrefs.KEY_FCM_TOKEN, token.trim()).apply()
    }

    /** Pushes the current FCM token to the configured PC bridge (best effort, background). */
    fun syncTokenIfBridgeConfigured(context: Context, token: String) {
        val app = context.applicationContext
        if (token.isBlank() || !BridgeClient.isConfigured(app)) return
        Thread({
            try {
                val version = try {
                    app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()
                } catch (e: Exception) { "unknown" }
                val res = BridgeClient.registerFcmToken(
                    app,
                    token,
                    AppPrefs.deviceId(app),
                    android.os.Build.MODEL.orEmpty(),
                    version
                )
                if (res.optBoolean("ok", false)) {
                    AppPrefs.get(app).edit()
                        .putString(AppPrefs.KEY_FCM_SYNCED_TOKEN, token)
                        .putLong(AppPrefs.KEY_FCM_SYNCED_AT, System.currentTimeMillis())
                        .apply()
                    Log.i(TAG, "FCM token synced to PC bridge")
                }
            } catch (e: Exception) {
                Log.d(TAG, "FCM token bridge sync skipped: ${e.javaClass.simpleName}")
            }
        }, "fcm-sync").apply { isDaemon = true }.start()
    }

    /**
     * Requests the current FCM registration token on a background Firebase task thread.
     * Callback is always delivered on the main thread; null means unavailable/not configured.
     */
    fun requestToken(context: Context, callback: (String?) -> Unit) {
        val app = context.applicationContext
        if (!initIfConfigured(app)) {
            mainHandler.post { callback(null) }
            return
        }
        try {
            FirebaseMessaging.getInstance().token.addOnCompleteListener { task ->
                val token = if (task.isSuccessful) task.result?.trim().orEmpty() else ""
                if (token.isNotEmpty()) {
                    saveToken(app, token)
                    mainHandler.post { callback(token) }
                } else {
                    Log.w(TAG, "FCM token request failed: ${task.exception?.javaClass?.simpleName}")
                    mainHandler.post { callback(null) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "FCM token request threw: ${e.javaClass.simpleName}")
            mainHandler.post { callback(null) }
        }
    }

    private fun firstNonPlaceholder(json: JSONObject, vararg keys: String): String? {
        for (key in keys) {
            val value = json.optString(key, "").trim()
            if (value.isEmpty()) continue
            val upper = value.uppercase()
            if (upper.startsWith("YOUR_") || upper.contains("REPLACE_ME") ||
                upper.contains("PLACEHOLDER") || upper == "TODO"
            ) {
                continue
            }
            return value
        }
        return null
    }
}
