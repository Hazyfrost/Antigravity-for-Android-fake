package com.antigravity.remoteapp

/**
 * Pure-Kotlin transcript merge used by the local text caches so that a partial (virtualized
 * or remote-preview) snapshot never overwrites a longer, already-cached history.
 *
 * Messages are compared by an identity key (role + normalized text). The incoming snapshot is
 * treated as the authoritative tail; the cached history supplies everything before it.
 */
object TranscriptMerge {

    /**
     * Returns how many leading messages of [existing] must be kept before [incoming] is
     * appended, or -1 when the two lists share no overlap.
     *
     * The incoming tail is aligned at the latest position `i` where `incoming[0]` occurs in
     * `existing` and every following overlapping message also matches; only the final
     * overlapped message of `existing` may differ (a reply that was still streaming).
     */
    fun keepPrefix(existing: List<String>, incoming: List<String>): Int {
        if (existing.isEmpty() || incoming.isEmpty()) return -1
        for (i in existing.indices.reversed()) {
            if (existing[i] != incoming[0]) continue
            val overlap = minOf(existing.size - i, incoming.size)
            var ok = true
            for (j in 1 until overlap) {
                if (existing[i + j] == incoming[j]) continue
                val lastOfExisting = i + j == existing.size - 1
                if (!lastOfExisting) {
                    ok = false
                    break
                }
            }
            if (ok) return i
        }
        return -1
    }

    /**
     * Index-level merge plan: returns the indices into [existing] to keep (always a prefix)
     * followed by all of [incoming]. When there is no overlap, a shorter incoming list is
     * appended after the existing history (never replacing it); a list at least as long as
     * the cache replaces it.
     */
    fun plan(existing: List<String>, incoming: List<String>): Plan {
        if (existing.isEmpty()) return Plan(keepExisting = 0, appendIncoming = true)
        if (incoming.isEmpty()) return Plan(keepExisting = existing.size, appendIncoming = false)
        val keep = keepPrefix(existing, incoming)
        return when {
            keep >= 0 -> Plan(keepExisting = keep, appendIncoming = true)
            incoming.size >= existing.size -> Plan(keepExisting = 0, appendIncoming = true)
            else -> Plan(keepExisting = existing.size, appendIncoming = true)
        }
    }

    data class Plan(val keepExisting: Int, val appendIncoming: Boolean)

    /** Identity key for a message: role plus whitespace-normalized text (bounded length). */
    fun key(role: String, text: String): String {
        val r = if (role.equals("user", ignoreCase = true)) "u" else "a"
        val t = text.replace(Regex("\\s+"), " ").trim().take(600)
        return "$r|$t"
    }
}
