package com.antigravity.remoteapp

import org.json.JSONObject
import java.net.URI

/**
 * Parser for the dedicated bridge-pairing QR payload (distinct from official
 * Antigravity pairing QR codes to prevent intent confusion).
 */
object BridgePairParser {
    data class Parsed(
        val url: String? = null,
        val pairCode: String? = null,
        val expiresAt: Long = 0L,
        val error: String? = null
    )

    private const val MAX_PAYLOAD_LENGTH = 1024
    private val CODE_RE = Regex("^[A-Za-z0-9_-]{32,128}$")

    fun parse(raw: String?): Parsed {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty() || text.length > MAX_PAYLOAD_LENGTH) return Parsed(error = "Invalid payload")
        if (text.any { it.code < 0x20 || it.code == 0x7F }) return Parsed(error = "Payload contains invalid characters")
        val obj = try { JSONObject(text) } catch (e: Exception) { return Parsed(error = "Not a bridge pairing QR code") }
        val type = obj.optString("type", "")
        if (type != "ag_bridge_pair") return Parsed(error = "Not a bridge pairing QR code")
        val version = obj.optInt("v", 0)
        if (version != 1) return Parsed(error = "Unsupported pairing code version")
        val code = obj.optString("pair_code", "").trim()
        if (!CODE_RE.matches(code)) return Parsed(error = "Invalid pairing code format")
        val rawUrl = obj.optString("url", "").trim()
        val normalized = try {
            BridgeClient.normalizeBaseUrl(rawUrl, allowPrivateHttp = true)
        } catch (e: Exception) {
            return Parsed(error = "Invalid pairing URL")
        }
        try {
            val uri = URI(normalized)
            if (uri.rawUserInfo != null) return Parsed(error = "Pairing URL must not contain credentials")
        } catch (e: Exception) {
            return Parsed(error = "Invalid pairing URL")
        }
        val expiresAt = obj.optLong("expires_at", 0L)
        if (expiresAt > 0L && expiresAt < System.currentTimeMillis() / 1000 - 300) {
            return Parsed(error = "Pairing code expired; regenerate it on your PC")
        }
        return Parsed(url = normalized, pairCode = code, expiresAt = expiresAt)
    }
}
