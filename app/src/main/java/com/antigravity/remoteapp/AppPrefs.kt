package com.antigravity.remoteapp

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.UUID

/** Centralized preference keys shared by native components and injected JS bridges. */
object AppPrefs {
    const val NAME = "antigravity_remote_prefs"
    const val KEY_DESKTOP_UA = "desktop_ua"
    const val KEY_LIGHTWEIGHT = "lightweight_mode"
    const val KEY_BRIDGE_URL = "bridge_url"
    const val KEY_BRIDGE_TOKEN = "bridge_token"
    const val KEY_BRIDGE_TOKEN_ENC = "bridge_token_enc"
    const val KEY_ALLOW_PRIVATE_HTTP = "allow_private_http"
    const val KEY_TERMINAL_LOCAL_ECHO = "terminal_local_echo"
    const val KEY_FCM_TOKEN = "fcm_token"
    const val KEY_FCM_SYNCED_TOKEN = "fcm_synced_token"
    const val KEY_FCM_SYNCED_AT = "fcm_synced_at"
    const val KEY_DEVICE_ID = "device_id"
    const val KEY_QUIET_ENABLED = "quiet_hours_enabled"
    const val KEY_QUIET_START_MIN = "quiet_hours_start_min"
    const val KEY_QUIET_END_MIN = "quiet_hours_end_min"
    const val KEY_MUTED_SESSIONS_JSON = "muted_sessions_json"
    const val KEY_LAST_THEME_DARK = "last_theme_dark"
    const val KEY_LAST_THEME_BG = "last_theme_bg"
    const val KEY_WARM_HOLD_ENABLED = "warm_hold_enabled"
    const val KEY_SNAPSHOT_PREVIEW_ENABLED = "snapshot_preview_enabled"
    const val KEY_LAST_OFFICIAL_URL = "last_official_url"
    const val KEY_PERMISSION_ONBOARDED = "permission_onboarding_done"
    const val KEY_WEB_MODELS_CACHE = "web_models_cache"
    const val KEY_WEB_MODELS_AT = "web_models_at"
    const val KEY_NATIVE_MODELS_CACHE = "native_models_cache"
    const val KEY_NATIVE_MODELS_AT = "native_models_at"

    private const val TAG = "AppPrefs"

    fun get(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun isLightweight(context: Context): Boolean =
        get(context).getBoolean(KEY_LIGHTWEIGHT, true)

    fun isWarmHoldEnabled(context: Context): Boolean =
        get(context).getBoolean(KEY_WARM_HOLD_ENABLED, true)

    fun isSnapshotPreviewEnabled(context: Context): Boolean =
        get(context).getBoolean(KEY_SNAPSHOT_PREVIEW_ENABLED, true)

    fun bridgeUrl(context: Context): String =
        get(context).getString(KEY_BRIDGE_URL, "").orEmpty().trim()

    fun isAllowPrivateHttp(context: Context): Boolean =
        get(context).getBoolean(KEY_ALLOW_PRIVATE_HTTP, true)

    fun isTerminalLocalEcho(context: Context): Boolean =
        get(context).getBoolean(KEY_TERMINAL_LOCAL_ECHO, false)

    /** Returns the bridge token, transparently migrating legacy plaintext storage. */
    fun bridgeToken(context: Context): String {
        val prefs = get(context)
        val enc = prefs.getString(KEY_BRIDGE_TOKEN_ENC, "").orEmpty().trim()
        if (enc.isNotEmpty()) {
            when (val r = SecretStore.decryptChecked(enc)) {
                is SecretStore.DecryptResult.Ok -> if (r.value.isNotBlank()) return r.value.trim()
                SecretStore.DecryptResult.Transient -> {
                    // A one-off Keystore error must not unpair the device: keep the blob.
                    Log.w(TAG, "Bridge token decrypt failed transiently; keeping stored token")
                    return ""
                }
                SecretStore.DecryptResult.Permanent -> {
                    Log.w(TAG, "Stored encrypted bridge token is unrecoverable; clearing")
                    prefs.edit().remove(KEY_BRIDGE_TOKEN_ENC).apply()
                }
            }
        }
        val legacy = prefs.getString(KEY_BRIDGE_TOKEN, "").orEmpty().trim()
        if (legacy.isNotEmpty()) {
            saveBridgeToken(context, legacy)
            return legacy
        }
        return ""
    }

    fun saveBridgeToken(context: Context, token: String) {
        val trimmed = token.trim()
        val editor = get(context).edit()
        if (trimmed.isEmpty()) {
            editor.remove(KEY_BRIDGE_TOKEN_ENC).remove(KEY_BRIDGE_TOKEN).apply()
            return
        }
        val encrypted = SecretStore.encrypt(trimmed)
        if (encrypted != null) {
            editor.putString(KEY_BRIDGE_TOKEN_ENC, encrypted).remove(KEY_BRIDGE_TOKEN).apply()
            // Pairing/rotating a bridge token is a good moment to pull the public FCM config.
            FcmConfig.ensureFromBridgeIfNeeded(context.applicationContext, force = true)
        } else {
            Log.w(TAG, "Keystore encrypt failed; token not persisted")
        }
    }

    fun deviceId(context: Context): String {
        val prefs = get(context)
        val existing = prefs.getString(KEY_DEVICE_ID, "").orEmpty().trim()
        if (existing.isNotEmpty()) return existing
        val generated = UUID.randomUUID().toString()
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        return generated
    }

    fun lastThemeDark(context: Context): Boolean =
        get(context).getBoolean(KEY_LAST_THEME_DARK, false)

    fun lastThemeBg(context: Context): Int? {
        val raw = get(context).getString(KEY_LAST_THEME_BG, "").orEmpty().trim()
        if (raw.isEmpty()) return null
        return try { android.graphics.Color.parseColor(raw) } catch (e: Exception) { null }
    }

    fun saveTheme(context: Context, dark: Boolean, bgColor: Int) {
        get(context).edit()
            .putBoolean(KEY_LAST_THEME_DARK, false)
            .putString(KEY_LAST_THEME_BG, String.format("#%06X", 0xFFFFFF))
            .apply()
    }

    fun isPermissionOnboardingDone(context: Context): Boolean =
        get(context).getBoolean(KEY_PERMISSION_ONBOARDED, false)

    fun markPermissionOnboardingDone(context: Context) {
        get(context).edit().putBoolean(KEY_PERMISSION_ONBOARDED, true).apply()
    }

    // ---- Quiet hours & muted sessions (notification enhancements) ----------

    fun isQuietEnabled(context: Context): Boolean =
        get(context).getBoolean(KEY_QUIET_ENABLED, false)

    fun quietStartMinute(context: Context): Int =
        get(context).getInt(KEY_QUIET_START_MIN, 23 * 60)

    fun quietEndMinute(context: Context): Int =
        get(context).getInt(KEY_QUIET_END_MIN, 8 * 60)

    fun isInQuietHours(context: Context, nowMinutes: Int = currentMinuteOfDay()): Boolean {
        if (!isQuietEnabled(context)) return false
        return inRange(nowMinutes, quietStartMinute(context), quietEndMinute(context))
    }

    fun inRange(nowMinutes: Int, startMin: Int, endMin: Int): Boolean {
        val now = ((nowMinutes % 1440) + 1440) % 1440
        val start = ((startMin % 1440) + 1440) % 1440
        val end = ((endMin % 1440) + 1440) % 1440
        if (start == end) return false
        return if (start < end) now in start until end else (now >= start || now < end)
    }

    private fun currentMinuteOfDay(): Int {
        val cal = Calendar.getInstance()
        return cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
    }

    private fun mutedMap(context: Context): MutableMap<String, Long> {
        val result = LinkedHashMap<String, Long>()
        val raw = get(context).getString(KEY_MUTED_SESSIONS_JSON, "").orEmpty()
        if (raw.isBlank()) return result
        try {
            val obj = JSONObject(raw)
            val keys = obj.keys()
            val now = System.currentTimeMillis()
            while (keys.hasNext()) {
                val key = keys.next()
                val expire = obj.optLong(key, 0L)
                if (key.isNotBlank() && expire > now) result[key] = expire
            }
        } catch (e: Exception) {
            Log.d(TAG, "muted sessions parse skipped: ${e.javaClass.simpleName}")
        }
        return result
    }

    fun isSessionMuted(context: Context, sessionId: String): Boolean {
        if (sessionId.isBlank()) return false
        return mutedMap(context).containsKey(sessionId)
    }

    fun muteSession(context: Context, sessionId: String, durationMs: Long) {
        if (sessionId.isBlank()) return
        val map = mutedMap(context)
        map[sessionId] = System.currentTimeMillis() + durationMs.coerceAtLeast(1000L)
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        get(context).edit().putString(KEY_MUTED_SESSIONS_JSON, obj.toString()).apply()
    }

    fun pruneMutedSessions(context: Context) {
        val map = mutedMap(context)
        val obj = JSONObject()
        for ((k, v) in map) obj.put(k, v)
        get(context).edit().putString(KEY_MUTED_SESSIONS_JSON, obj.toString()).apply()
    }

    // ---- Native model list persistence (instant cold-start menu) -----------

    data class ModelCacheEntry(val models: List<NativeModelOption>, val savedAt: Long)

    fun loadWebModelsCache(context: Context): ModelCacheEntry =
        loadModelCache(context, KEY_WEB_MODELS_CACHE, KEY_WEB_MODELS_AT)

    fun loadNativeModelsCache(context: Context): ModelCacheEntry =
        loadModelCache(context, KEY_NATIVE_MODELS_CACHE, KEY_NATIVE_MODELS_AT)

    fun saveWebModelsCache(context: Context, models: List<NativeModelOption>) {
        saveModelCache(context, KEY_WEB_MODELS_CACHE, KEY_WEB_MODELS_AT, models)
    }

    fun saveNativeModelsCache(context: Context, models: List<NativeModelOption>) {
        saveModelCache(context, KEY_NATIVE_MODELS_CACHE, KEY_NATIVE_MODELS_AT, models)
    }

    private fun loadModelCache(
        context: Context,
        keyCache: String,
        keyAt: String
    ): ModelCacheEntry {
        val prefs = get(context)
        val savedAt = prefs.getLong(keyAt, 0L)
        val raw = prefs.getString(keyCache, "").orEmpty()
        if (raw.isBlank() || savedAt <= 0L) return ModelCacheEntry(emptyList(), 0L)
        return try {
            val array = JSONArray(raw)
            val out = ArrayList<NativeModelOption>(array.length())
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val levels = ArrayList<NativeThinkingLevel>()
                val levelsArr = obj.optJSONArray("thinkingLevels")
                if (levelsArr != null) {
                    for (j in 0 until levelsArr.length()) {
                        val level = levelsArr.optJSONObject(j) ?: continue
                        levels.add(NativeThinkingLevel(
                            level.optString("id", ""),
                            level.optString("label", "")
                        ))
                    }
                }
                out.add(NativeModelOption(
                    id = obj.optString("id", ""),
                    name = obj.optString("name", ""),
                    displayName = obj.optString("displayName", ""),
                    subtitle = obj.optString("subtitle", ""),
                    supportsThinking = obj.optBoolean("supportsThinking", false),
                    thinkingLevels = levels,
                    defaultThinkingLevel = obj.optString("defaultThinkingLevel", "")
                ))
            }
            ModelCacheEntry(out, savedAt)
        } catch (e: Exception) {
            Log.d(TAG, "model cache parse skipped: ${e.javaClass.simpleName}")
            ModelCacheEntry(emptyList(), 0L)
        }
    }

    private fun saveModelCache(
        context: Context,
        keyCache: String,
        keyAt: String,
        models: List<NativeModelOption>
    ) {
        if (models.isEmpty()) return
        val array = JSONArray()
        for (m in models) {
            val obj = JSONObject()
                .put("id", m.id)
                .put("name", m.name)
                .put("displayName", m.displayName)
                .put("subtitle", m.subtitle)
                .put("supportsThinking", m.supportsThinking)
                .put("defaultThinkingLevel", m.defaultThinkingLevel)
            val levels = JSONArray()
            for (l in m.thinkingLevels) {
                levels.put(JSONObject().put("id", l.id).put("label", l.label))
            }
            obj.put("thinkingLevels", levels)
            array.put(obj)
        }
        get(context).edit()
            .putString(keyCache, array.toString())
            .putLong(keyAt, System.currentTimeMillis())
            .apply()
    }
}
