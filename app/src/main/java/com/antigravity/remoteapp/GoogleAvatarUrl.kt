package com.antigravity.remoteapp

import java.util.Locale
import kotlin.math.ceil

/**
 * Pure URL/tier helpers for Google profile avatars.
 *
 * - Only googleusercontent.com hosts are rewritten.
 * - Every rewritten avatar keeps square center-crop (`-c`); `=s0` is never emitted.
 * - Both modern `=s<size>` (including `-c` / extra suffixes) and legacy `?sz=` are handled.
 */
object GoogleAvatarUrl {
    const val SMALL_TIER = 128
    const val CARD_TIER = 256
    const val PROFILE_TIER = 512
    const val LARGE_PREVIEW_TIER = 1024

    private val DEFAULT_TIERS = intArrayOf(SMALL_TIER, CARD_TIER, PROFILE_TIER, LARGE_PREVIEW_TIER)
    private val SIZE_TOKEN = Regex("""=s\d+(?:-[A-Za-z0-9._-]+)*$""", RegexOption.IGNORE_CASE)

    private data class Parts(
        val prefix: String,
        val authority: String,
        val host: String,
        val path: String,
        val query: String,
        val fragment: String
    )

    fun isHttpUrl(raw: String?): Boolean {
        val parts = split(raw) ?: return false
        return parts.host.isNotEmpty()
    }

    fun isGoogleAvatar(raw: String?): Boolean {
        val parts = split(raw) ?: return false
        return isGoogleHost(parts.host)
    }

    /**
     * Returns the URL for [sizePx] (physical pixels), or the original string untouched for
     * non-googleusercontent sources / invalid URLs. Only positive sizes are accepted.
     */
    fun forTier(raw: String?, size: Int): String {
        val url = raw ?: return ""
        if (size <= 0) return url
        val parts = split(url) ?: return url
        if (!isGoogleHost(parts.host)) return url

        val newPath = if (SIZE_TOKEN.containsMatchIn(parts.path)) {
            SIZE_TOKEN.replace(parts.path, "=s$size-c")
        } else {
            parts.path + "=s$size-c"
        }
        val newQuery = stripSzQuery(parts.query)
        return parts.prefix + newPath + newQuery + parts.fragment
    }

    /**
     * Canonical cache/user key that ignores Google size tokens and legacy `sz` params.
     * Non-google URLs stay untouched.
     */
    fun baseKey(raw: String?): String {
        val url = raw ?: return ""
        val parts = split(url) ?: return url
        if (!isGoogleHost(parts.host)) return url
        val path = SIZE_TOKEN.replace(parts.path, "")
        return parts.prefix.lowercase(Locale.ROOT) + path + stripSzQuery(parts.query) + parts.fragment
    }

    /** Rounds logical dp × DPR pixels up to the smallest tier (max 1024). */
    fun tierFor(renderDp: Float, density: Float, tiers: IntArray = DEFAULT_TIERS): Int {
        val safeDensity = if (density > 0f) density else 1f
        val requiredPx = ceil(renderDp.coerceAtLeast(0f) * safeDensity).toInt().coerceAtLeast(1)
        for (tier in tiers) {
            if (tier >= requiredPx) return tier
        }
        return tiers.maxOrNull() ?: LARGE_PREVIEW_TIER
    }

    private fun isGoogleHost(host: String): Boolean =
        host == "googleusercontent.com" || host.endsWith(".googleusercontent.com")

    private fun stripSzQuery(query: String): String {
        if (query.isEmpty()) return ""
        val params = query.removePrefix("?").split('&').filter { part ->
            part.isNotEmpty() && !part.substringBefore('=').equals("sz", ignoreCase = true)
        }
        return if (params.isEmpty()) "" else "?" + params.joinToString("&")
    }

    private fun split(rawIn: String?): Parts? {
        val raw = rawIn ?: return null
        val schemeEnd = raw.indexOf("://")
        if (schemeEnd <= 0) return null
        val scheme = raw.substring(0, schemeEnd).lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null

        val authorityStart = schemeEnd + 3
        var authorityEnd = raw.length
        for (i in authorityStart until raw.length) {
            val ch = raw[i]
            if (ch == '/' || ch == '?' || ch == '#') {
                authorityEnd = i
                break
            }
        }
        val authority = raw.substring(authorityStart, authorityEnd)
        if (authority.isEmpty()) return null
        val hostPort = authority.substringAfterLast('@')
        val host = hostPort.substringBefore(':').lowercase(Locale.ROOT)

        var pathEnd = raw.length
        for (i in authorityEnd until raw.length) {
            val ch = raw[i]
            if (ch == '?' || ch == '#') {
                pathEnd = i
                break
            }
        }
        val path = raw.substring(authorityEnd, pathEnd)
        var pos = pathEnd
        var query = ""
        var fragment = ""
        if (pos < raw.length && raw[pos] == '?') {
            val hash = raw.indexOf('#', pos)
            val queryEnd = if (hash >= 0) hash else raw.length
            query = raw.substring(pos, queryEnd)
            pos = queryEnd
        }
        if (pos < raw.length && raw[pos] == '#') {
            fragment = raw.substring(pos)
        }
        return Parts(
            prefix = raw.substring(0, authorityEnd),
            authority = authority,
            host = host,
            path = path,
            query = query,
            fragment = fragment
        )
    }
}
