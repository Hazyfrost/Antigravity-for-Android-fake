package com.antigravity.remoteapp

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ParsedDevice(
    val deviceKey: String,
    val deviceLabel: String,
    val cleanPreview: String
)

/** Extracts the desktop device token / friendly name from conversation previews and formats relative times. */
object ConversationDeviceParser {
    const val KEY_ALL = "__all__"
    const val KEY_REMOTE = "__remote__"
    const val LABEL_REMOTE = "Remote"

    private val TOKEN_REGEX = Regex("(?i)^(desktop-[a-z0-9]+-[a-z0-9][a-z0-9-]*)(?:\\s+|$)")
    private val FRIENDLY_REGEX = Regex("(?i)^desktop-[a-z0-9]+-(.+)$")

    fun extractDevice(explicitDevice: String?, preview: String, url: String): ParsedDevice {
        val rawPreview = preview.trim()
        val explicit = explicitDevice?.trim().orEmpty()
        if (explicit.isNotEmpty()) {
            val tokenOnly = TOKEN_REGEX.find(explicit)?.groupValues?.get(1) ?: explicit
            val stripped = stripLeadingToken(rawPreview, tokenOnly)
            return ParsedDevice(tokenOnly, friendlyLabel(tokenOnly), stripped)
        }
        val match = TOKEN_REGEX.find(rawPreview)
        if (match != null) {
            val token = match.groupValues[1]
            val rest = stripLeadingToken(rawPreview, token)
            return ParsedDevice(token, friendlyLabel(token), rest)
        }
        return ParsedDevice(KEY_REMOTE, LABEL_REMOTE, rawPreview)
    }

    private fun stripLeadingToken(preview: String, token: String): String {
        var rest = preview.trim()
        while (true) {
            val m = TOKEN_REGEX.find(rest) ?: break
            if (!m.groupValues[1].equals(token, ignoreCase = true)) break
            val end = m.range.last + 1
            rest = if (end >= rest.length) "" else rest.substring(end).trimStart()
        }
        return rest.trim()
    }

    fun friendlyLabel(deviceKey: String): String {
        val trimmed = deviceKey.trim()
        val m = FRIENDLY_REGEX.find(trimmed) ?: return trimmed
        return m.groupValues[1]
    }

    fun formatRelativeTime(
        updatedAtMs: Long,
        fallbackTimeText: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (updatedAtMs <= 0L) return fallbackTimeText.trim()
        val diff = (nowMs - updatedAtMs).coerceAtLeast(0L)
        return when {
            diff < 60_000L -> "Just now"
            diff < 3_600_000L -> "${diff / 60_000L}m ago"
            diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
            diff < 172_800_000L -> "Yesterday"
            else -> SimpleDateFormat("MMM d", Locale.US).format(Date(updatedAtMs))
        }
    }
}
