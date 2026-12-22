package com.antigravity.remoteapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runtime Firebase configuration without the google-services Gradle plugin or hardcoded keys.
 *
 * Resolution order (all sanitized and non-secret):
 *   1. `app/src/main/assets/fcm-config.json` bundled at build time (optional)
 *   2. App-private runtime cache fetched earlier from the paired PC bridge
 *   3. Authenticated `GET /fcm/client-config` from the paired PC bridge
 *
 * The service-account private key never reaches the phone or this class.
 */
object FcmConfig {
    private const val TAG = "FcmConfig"
    private const val ASSET_NAME = "fcm-config.json"
    private const val RUNTIME_PREFS = "fcm_runtime_config"
    private const val KEY_CLIENT_CONFIG = "client_config_json"
    private const val BRIDGE_RETRY_INTERVAL_MS = 30_000L

    private val PROJECT_ID_RE = Regex("^[a-z][a-z0-9-]{4,28}[a-z0-9]$")
    private val APP_ID_RE = Regex("^[A-Za-z0-9:_-]{8,256}$")
    private val SENDER_ID_RE = Regex("^[0-9]{6,20}$")
    private val API_KEY_RE = Regex("^[A-Za-z0-9_-]{20,256}$")
    private val BUCKET_RE = Regex("^[a-z0-9][a-z0-9._-]{2,127}$")

    @Volatile
    private var initialized = false

    @Volatile
    private var assetChecked = false

    @Volatile
    private var cacheChecked = false

    @Volatile
    private var lastBridgeAttemptMs = 0L

    private val bridgeFetchInFlight = AtomicBoolean(false)

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    fun initIfConfigured(context: Context): Boolean {
        if (initialized) return true
        synchronized(this) {
            if (initialized) return true
            val app = context.applicationContext

            if (!assetChecked) {
                assetChecked = true
                val raw = readAssetText(app)
                if (raw != null) {
                    val clean = parseClientConfig(raw)
                    if (clean != null) {
                        if (initializeFirebase(app, clean, "assets/$ASSET_NAME")) return true
                    } else {
                        Log.w(TAG, "Ignoring invalid assets/$ASSET_NAME")
                    }
                }
            }

            if (!cacheChecked) {
                cacheChecked = true
                val prefs = runtimePrefs(app)
                val raw = prefs.getString(KEY_CLIENT_CONFIG, "").orEmpty().trim()
                if (raw.isNotEmpty()) {
                    val clean = parseClientConfig(raw)
                    if (clean != null) {
                        if (initializeFirebase(app, clean, "runtime cache")) return true
                    } else {
                        prefs.edit().remove(KEY_CLIENT_CONFIG).apply()
                        Log.w(TAG, "Ignoring invalid cached FCM client config")
                    }
                }
            }
            return false
        }
    }

    /**
     * Best-effort background fetch of the sanitized public Firebase client config from the
     * paired, authenticated PC bridge. Safe to call repeatedly; no-op once initialized or when
     * no bridge is paired. Never logs or persists the PC service-account private key.
     */
    fun ensureFromBridgeIfNeeded(context: Context, force: Boolean = false) {
        val app = context.applicationContext
        if (initialized) return
        if (!BridgeClient.isConfigured(app)) return
        val now = System.currentTimeMillis()
        if (!force && now - lastBridgeAttemptMs < BRIDGE_RETRY_INTERVAL_MS) return
        if (!bridgeFetchInFlight.compareAndSet(false, true)) return
        lastBridgeAttemptMs = now
        Thread({
            try {
                if (!initialized) {
                    val res = BridgeClient.fetchFcmClientConfig(app)
                    if (res.optBoolean("ok", false) && res.optBoolean("configured", false)) {
                        val cfg = res.optJSONObject("config")
                        val clean = if (cfg != null) sanitizeClientConfig(cfg) else null
                        if (clean == null) {
                            Log.w(TAG, "PC bridge returned invalid FCM client config; ignoring")
                        } else if (initializeFirebase(app, clean, "PC bridge /fcm/client-config")) {
                            persistClientConfig(app, clean)
                            requestToken(app) { token ->
                                if (!token.isNullOrEmpty()) {
                                    Log.i(TAG, "FCM token ready (${token.length} chars)")
                                    syncTokenIfBridgeConfigured(app, token)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                // Never log response bodies or values.
                Log.d(TAG, "Bridge FCM config fetch skipped: ${e.javaClass.simpleName}")
            } finally {
                bridgeFetchInFlight.set(false)
            }
        }, "fcm-bridge-config").apply { isDaemon = true }.start()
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

    private fun runtimePrefs(app: Context) =
        app.getSharedPreferences(RUNTIME_PREFS, Context.MODE_PRIVATE)

    private fun readAssetText(app: Context): String? = try {
        app.assets.open(ASSET_NAME).bufferedReader().use { it.readText() }
    } catch (e: java.io.FileNotFoundException) {
        Log.d(TAG, "No assets/$ASSET_NAME; trying runtime cache or PC bridge")
        null
    } catch (e: Exception) {
        Log.w(TAG, "Unable to read assets/$ASSET_NAME: ${e.javaClass.simpleName}")
        null
    }

    private fun parseClientConfig(raw: String): JSONObject? {
        if (raw.isBlank()) return null
        return try {
            sanitizeClientConfig(JSONObject(raw))
        } catch (e: Exception) {
            null
        }
    }

    private fun sanitizeClientConfig(json: JSONObject): JSONObject? {
        val projectId = firstValid(json, PROJECT_ID_RE, "project_id", "projectId") ?: return null
        val appId = firstValid(json, APP_ID_RE, "mobilesdk_app_id", "application_id", "app_id")
            ?: return null
        val senderId = firstValid(
            json, SENDER_ID_RE, "gcm_defaultSenderId", "gcmSenderId", "sender_id", "project_number"
        ) ?: return null
        val apiKey = firstValid(json, API_KEY_RE, "api_key", "apiKey", "current_key") ?: return null
        val clean = JSONObject()
            .put("project_id", projectId)
            .put("mobilesdk_app_id", appId)
            .put("gcm_defaultSenderId", senderId)
            .put("api_key", apiKey)
        firstValid(json, BUCKET_RE, "storage_bucket", "storageBucket")?.let {
            clean.put("storage_bucket", it)
        }
        return clean
    }

    private fun firstValid(json: JSONObject, pattern: Regex, vararg keys: String): String? {
        for (key in keys) {
            val value = json.optString(key, "").trim()
            if (value.isEmpty() || isPlaceholder(value)) continue
            if (pattern.matches(value)) return value
        }
        return null
    }

    private fun isPlaceholder(value: String): Boolean {
        val upper = value.uppercase()
        return upper.startsWith("YOUR_") || upper.contains("REPLACE_ME") ||
            upper.contains("PLACEHOLDER") || upper == "TODO" || upper.startsWith("TODO_")
    }

    @Synchronized
    private fun initializeFirebase(app: Context, clean: JSONObject, source: String): Boolean {
        if (initialized) return true
        return try {
            val existing = FirebaseApp.getApps(app).firstOrNull { it.name == "[DEFAULT]" }
            if (existing == null) {
                val builder = FirebaseOptions.Builder()
                    .setApplicationId(clean.getString("mobilesdk_app_id"))
                    .setApiKey(clean.getString("api_key"))
                    .setGcmSenderId(clean.getString("gcm_defaultSenderId"))
                    .setProjectId(clean.getString("project_id"))
                clean.optString("storage_bucket", "").trim().takeIf { it.isNotEmpty() }?.let {
                    builder.setStorageBucket(it)
                }
                FirebaseApp.initializeApp(app, builder.build())
            }
            initialized = true
            Log.i(TAG, "Firebase initialized from $source")
            true
        } catch (e: Exception) {
            Log.w(TAG, "FCM config invalid or unavailable: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun persistClientConfig(app: Context, clean: JSONObject) {
        try {
            runtimePrefs(app).edit().putString(KEY_CLIENT_CONFIG, clean.toString()).apply()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to cache FCM client config: ${e.javaClass.simpleName}")
        }
    }
}
