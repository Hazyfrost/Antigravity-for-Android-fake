package com.antigravity.remoteapp

import org.json.JSONObject
import java.net.URI

/**
 * Strict parser/validator for official Antigravity pairing QR codes.
 *
 * Accepts only HTTPS links on antigravity.google.com (or its subdomains), with no
 * embedded credentials, custom port, whitespace/control characters or other hosts.
 */
object QrPayloadParser {

    data class Parsed(val url: String?, val errorRes: Int?)

    private val OFFICIAL_HOSTS = setOf(
        "antigravity.google.com",
        "antigravity.google"
    )
    private const val MAX_PAYLOAD_LENGTH = 4096
    private val JSON_URL_FIELDS = listOf("url", "link", "deepLink", "deeplink", "href", "uri")

    fun parse(raw: String?): Parsed {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_PAYLOAD_LENGTH) {
            return Parsed(null, R.string.qr_scan_invalid)
        }
        if (hasControlChars(trimmed)) {
            return Parsed(null, R.string.qr_scan_invalid)
        }

        val candidate = if (trimmed.startsWith("{")) {
            val extracted = extractUrlFromJson(trimmed) ?: return Parsed(null, R.string.qr_scan_invalid)
            if (hasControlChars(extracted) || extracted.any { it.isWhitespace() }) {
                return Parsed(null, R.string.qr_scan_invalid)
            }
            extracted
        } else {
            if (trimmed.any { it.isWhitespace() }) return Parsed(null, R.string.qr_scan_invalid)
            trimmed
        }

        if (!looksLikeHttpUrl(candidate)) {
            return Parsed(null, R.string.qr_scan_invalid)
        }
        if (!isOfficialQrUrl(candidate)) {
            return Parsed(null, R.string.qr_scan_not_official)
        }
        return Parsed(candidate, null)
    }

    /** Allows antigravity.google(.com) plus official accounts.google.com QR sign-in links. */
    fun isOfficialQrUrl(url: String?): Boolean {
        if (isOfficialUrl(url)) return true
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_PAYLOAD_LENGTH) return false
        if (hasControlChars(trimmed) || trimmed.any { it.isWhitespace() }) return false
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return false
        }
        if (!uri.isAbsolute || !"https".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.rawUserInfo != null || uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase() ?: return false
        return host == "accounts.google.com"
    }

    fun isOfficialUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > MAX_PAYLOAD_LENGTH) return false
        if (hasControlChars(trimmed) || trimmed.any { it.isWhitespace() }) return false
        if (!looksLikeHttpUrl(trimmed)) return false
        val uri = try {
            URI(trimmed)
        } catch (e: Exception) {
            return false
        }
        if (!uri.isAbsolute) return false
        if (!"https".equals(uri.scheme, ignoreCase = true)) return false
        if (uri.rawUserInfo != null || uri.userInfo != null) return false
        if (uri.port != -1 && uri.port != 443) return false
        val host = uri.host?.lowercase() ?: return false
        return OFFICIAL_HOSTS.any { official -> host == official || host.endsWith(".$official") }
    }

    private fun hasControlChars(value: String): Boolean =
        value.any { it.code < 0x20 || it.code == 0x7F }

    private fun looksLikeHttpUrl(value: String): Boolean {
        val lower = value.lowercase()
        return lower.startsWith("https://") || lower.startsWith("http://")
    }

    private fun extractUrlFromJson(json: String): String? {
        return try {
            val obj = JSONObject(json)
            for (field in JSON_URL_FIELDS) {
                val value = obj.optString(field, "").trim()
                if (value.isNotEmpty()) return value
            }
            val nested = obj.optJSONObject("data")
            if (nested != null) {
                for (field in JSON_URL_FIELDS) {
                    val value = nested.optString(field, "").trim()
                    if (value.isNotEmpty()) return value
                }
            }
            null
        } catch (e: Exception) {
            null
        }
    }
}
