package com.antigravity.remoteapp

import android.content.Context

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

    fun saveConversations(context: Context, json: String) {
        prefs(context).edit()
            .putString(KEY_CONVERSATIONS, json.take(120_000))
            .putLong(KEY_CONVERSATIONS_AT, System.currentTimeMillis())
            .apply()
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
