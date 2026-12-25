package com.antigravity.remoteapp

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Small persisted cache for shell DOM data so native layers stay populated across restarts. */
object ShellCache {
    private const val PREFS = "antigravity_shell_cache"
    private const val KEY_CONVERSATIONS = "conversations_json"
    private const val KEY_PROFILE = "profile_json"
    private const val KEY_CONVERSATIONS_AT = "conversations_at"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun conversationsJson(context: Context): String =
        prefs(context).getString(KEY_CONVERSATIONS, "[]").orEmpty()

    fun conversationsUpdatedAt(context: Context): Long =
        prefs(context).getLong(KEY_CONVERSATIONS_AT, 0L)

    private const val MAX_CONVERSATIONS = 1500

    /**
     * Persists the conversation list merged with what is already stored. Sidebar syncs are
     * often partial/virtualized, so rows missing from [json] are kept (after the incoming
     * ones). The list is capped by item count, never by characters: cutting the JSON string
     * produced invalid JSON and an empty list on the next cold start.
     */
    fun saveConversations(context: Context, json: String) {
        val merged = try {
            mergeConversations(conversationsJson(context), json)
        } catch (_: Exception) {
            null
        } ?: return
        prefs(context).edit()
            .putString(KEY_CONVERSATIONS, merged)
            .putLong(KEY_CONVERSATIONS_AT, System.currentTimeMillis())
            .apply()
    }

    private fun itemsOf(json: String): JSONArray {
        val t = json.trim()
        if (t.isEmpty()) return JSONArray()
        return if (t.startsWith("[")) JSONArray(t) else JSONObject(t).optJSONArray("items") ?: JSONArray()
    }

    private fun rowKey(o: JSONObject): String =
        o.optString("id", "").trim().ifEmpty { o.optString("url", "").trim() }

    private fun mergeConversations(storedJson: String, incomingJson: String): String? {
        val incoming = itemsOf(incomingJson)
        if (incoming.length() == 0) return null
        val stored = try { itemsOf(storedJson) } catch (_: Exception) { JSONArray() }
        val out = JSONArray()
        val seen = HashSet<String>()
        for (src in listOf(incoming, stored)) {
            for (i in 0 until src.length()) {
                if (out.length() >= MAX_CONVERSATIONS) break
                val o = src.optJSONObject(i) ?: continue
                val k = rowKey(o)
                if (k.isEmpty() || !seen.add(k)) continue
                out.put(o)
            }
        }
        return out.toString()
    }

    fun profileJson(context: Context): String =
        prefs(context).getString(KEY_PROFILE, "{}").orEmpty()

    fun saveProfile(context: Context, json: String) {
        prefs(context).edit()
            .putString(KEY_PROFILE, json.take(16_000))
            .apply()
    }

    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }
}
