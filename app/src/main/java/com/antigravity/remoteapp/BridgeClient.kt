package com.antigravity.remoteapp

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.URI
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Error with a stable code consumed by JS/UI (`not_configured`, `offline`, `unauthorized`, ...). */
class BridgeException(val code: String, message: String) : IOException(message)

/**
 * HTTP/SSE client for the self-hosted Windows PC bridge (`pc/bridge_server.py`).
 * Security: HTTPS or private-network HTTP only (never sends the token to public cleartext),
 * redirects disabled, bounded response size, bounded worker pool.
 */
object BridgeClient {
    private const val TAG = "BridgeClient"
    private const val CONNECT_TIMEOUT_MS = 3500
    private const val READ_TIMEOUT_MS = 6000
    private const val SSE_READ_TIMEOUT_MS = 25_000
    private const val MAX_RESPONSE_CHARS = 3 * 1024 * 1024
    private const val CONTEXT_CACHE_TTL_MS = 3500L
    private const val CONTEXT_CACHE_MAX = 24

    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }
    private val executor = ThreadPoolExecutor(
        2, 6, 30L, TimeUnit.SECONDS, LinkedBlockingQueue(64),
        { r -> Thread(r, "bridge-client").apply { isDaemon = true } }
    )

    private data class CacheEntry(val at: Long, val json: String)

    private val contextCache = object : LinkedHashMap<String, CacheEntry>(32, 0.75f, true) {}
    private val cacheLock = Any()

    fun isConfigured(context: Context): Boolean {
        return try {
            normalizeBaseUrl(AppPrefs.bridgeUrl(context), AppPrefs.isAllowPrivateHttp(context))
            AppPrefs.bridgeToken(context).isNotEmpty()
        } catch (e: Exception) {
            false
        }
    }

    fun normalizeBaseUrl(raw: String, allowPrivateHttp: Boolean = true): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) throw BridgeException("invalid_url", "empty")
        val url = try {
            URL(trimmed)
        } catch (e: Exception) {
            throw BridgeException("invalid_url", "Invalid URL format")
        }
        val protocol = url.protocol.lowercase()
        if (protocol != "http" && protocol != "https") {
            throw BridgeException("invalid_url", "Only http/https is supported")
        }
        if (url.host.isNullOrBlank()) throw BridgeException("invalid_url", "Missing hostname")
        if (url.userInfo != null) throw BridgeException("invalid_url", "Address must not contain credentials")
        if (url.query != null || url.ref != null) throw BridgeException("invalid_url", "Address must not contain query parameters")
        val port = url.port
        if (port < -1 || port > 65535) throw BridgeException("invalid_url", "Invalid port")
        if (protocol == "http") {
            if (!allowPrivateHttp) {
                throw BridgeException("insecure_url", "Bridge URL must use HTTPS, or enable HTTP only on a private network")
            }
            if (!isPrivateHostLiteral(url.host)) {
                // Hostnames are resolved before sending; reject obvious public literals up front.
                if (looksLikePublicIpLiteral(url.host)) {
                    throw BridgeException("insecure_url", "Refusing to send token over public HTTP")
                }
            }
        }
        return trimmed
    }

    private fun looksLikePublicIpLiteral(host: String): Boolean {
        return try {
            InetAddress.getByName(host).let { addr ->
                !isPrivateAddress(addr)
            }
        } catch (e: Exception) {
            false
        }
    }

    private fun isPrivateHostLiteral(host: String): Boolean {
        val h = host.lowercase()
        if (h == "localhost" || h == "127.0.0.1" || h == "::1" || h == "10.0.2.2") return true
        return looksLikeIpLiteral(h)
    }

    private fun looksLikeIpLiteral(host: String): Boolean {
        return host.all { it.isDigit() || it == '.' } || host.contains(':')
    }

    private fun isPrivateAddress(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isSiteLocalAddress || addr.isLinkLocalAddress || addr.isAnyLocalAddress) return true
        val bytes = addr.address
        if (bytes.size == 4) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            // CGNAT 100.64.0.0/10 (Tailscale)
            if (b0 == 100 && b1 in 64..127) return true
        } else if (bytes.size == 16) {
            val b0 = bytes[0].toInt() and 0xFF
            // Unique local fc00::/7
            if ((b0 and 0xFE) == 0xFC) return true
        }
        return false
    }

    /** Resolves host and verifies every address is loopback/private before sending cleartext. */
    private fun assertCleartextHostAllowed(base: String) {
        val url = URL(base)
        if (url.protocol.lowercase() != "http") return
        val host = url.host
        if (host.equals("localhost", ignoreCase = true) || host.equals("10.0.2.2", ignoreCase = true)) return
        val addresses = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            throw BridgeException("offline", "DNS resolution failed")
        }
        if (addresses.isEmpty() || addresses.any { !isPrivateAddress(it) }) {
            throw BridgeException("insecure_url", "Refusing to send token over public HTTP")
        }
    }

    fun requestContextUsage(
        context: Context,
        conversationId: String,
        modelName: String,
        onResult: (String?) -> Unit
    ) {
        val id = conversationId.trim()
        if (id.isEmpty()) {
            mainHandler.post { onResult(null) }
            return
        }
        val app = context.applicationContext
        val base: String
        val token: String
        try {
            base = normalizeBaseUrl(AppPrefs.bridgeUrl(app), AppPrefs.isAllowPrivateHttp(app))
            token = requireToken(app)
        } catch (e: BridgeException) {
            mainHandler.post { onResult(errorJson(id, e.code)) }
            return
        }

        val model = modelName.trim()
        val cacheKey = "$base\n$id\n$model"
        val cached = synchronized(cacheLock) {
            val entry = contextCache[cacheKey]
            if (entry != null && SystemClock.elapsedRealtime() - entry.at < CONTEXT_CACHE_TTL_MS) entry.json else null
        }
        if (cached != null) {
            mainHandler.post { onResult(cached) }
            return
        }

        try {
            executor.execute {
                val result = try {
                    val query = mapOf("conversationId" to id, "modelName" to model)
                    val obj = requestJson(base, token, "GET", "/context", query, null, READ_TIMEOUT_MS)
                    val returnedId = obj.optString("conversationId", "").trim()
                    if (returnedId.isNotEmpty() && returnedId != id) {
                        throw BridgeException("invalid_response", "conversation mismatch")
                    }
                    obj.put("ok", true)
                    val out = obj.toString()
                    synchronized(cacheLock) {
                        contextCache[cacheKey] = CacheEntry(SystemClock.elapsedRealtime(), out)
                        while (contextCache.size > CONTEXT_CACHE_MAX) {
                            val oldest = contextCache.keys.firstOrNull() ?: break
                            contextCache.remove(oldest)
                        }
                    }
                    out
                } catch (e: BridgeException) {
                    errorJson(id, e.code)
                } catch (e: Exception) {
                    Log.d(TAG, "Context fetch failed: ${e.javaClass.simpleName}")
                    errorJson(id, "unavailable")
                }
                mainHandler.post { onResult(result) }
            }
        } catch (e: RejectedExecutionException) {
            mainHandler.post { onResult(errorJson(id, "busy")) }
        }
    }

    fun clearContextCache() {
        synchronized(cacheLock) { contextCache.clear() }
    }

    // ---- Health / diagnostics / FCM sync / status --------------------------

    fun checkHealth(context: Context): JSONObject {
        return execute(context, "GET", "/health", emptyMap(), null, READ_TIMEOUT_MS)
    }

    fun registerFcmToken(
        context: Context,
        token: String,
        deviceId: String,
        deviceName: String,
        appVersion: String
    ): JSONObject {
        val body = JSONObject()
            .put("token", token)
            .put("device_id", deviceId)
            .put("device_name", deviceName)
            .put("app_version", appVersion)
        return execute(context, "POST", "/fcm/register", emptyMap(), body, READ_TIMEOUT_MS)
    }

    /** Fetches the sanitized public Firebase client config from the authenticated PC bridge. */
    fun fetchFcmClientConfig(context: Context): JSONObject {
        return execute(context, "GET", "/fcm/client-config", emptyMap(), null, READ_TIMEOUT_MS)
    }

    fun fetchPcStatus(context: Context): JSONObject {
        return execute(context, "GET", "/status", emptyMap(), null, 3500)
    }

    fun rotatePairingQr(context: Context, rotateToken: Boolean = false): JSONObject {
        val body = JSONObject().put("rotate_token", rotateToken)
        val res = execute(context, "POST", "/pair/rotate", emptyMap(), body, 6000)
        if (rotateToken && res.optBoolean("token_rotated", false)) {
            val newTok = res.optString("new_token", "").trim()
            if (newTok.isNotEmpty()) {
                AppPrefs.saveBridgeToken(context.applicationContext, newTok)
            }
        }
        return res
    }

    fun fetchRecentConversation(context: Context, conversationId: String, limit: Int = 30): JSONObject {
        val query = mapOf("conversationId" to conversationId, "limit" to limit.coerceIn(1, 50).toString())
        return execute(context, "GET", "/conversation/recent", query, null, READ_TIMEOUT_MS)
    }

    fun exchangePairCode(
        baseUrl: String,
        pairCode: String,
        deviceId: String,
        deviceName: String,
        allowPrivateHttp: Boolean = true
    ): JSONObject {
        val base = normalizeBaseUrl(baseUrl, allowPrivateHttp)
        val body = JSONObject()
            .put("pair_code", pairCode)
            .put("device_id", deviceId)
            .put("device_name", deviceName)
        return try {
            requestJson(base, "", "POST", "/pair/exchange", emptyMap(), body, 9000)
        } catch (e: BridgeException) {
            throw e
        } catch (e: IOException) {
            throw BridgeException("offline", e.message ?: "offline")
        } catch (e: Exception) {
            throw BridgeException("offline", e.javaClass.simpleName)
        }
    }

    // ---- Terminal API -------------------------------------------------------

    fun terminalNew(context: Context, shell: String = "powershell", cwd: String = ""): JSONObject {
        val body = JSONObject().put("shell", shell)
        if (cwd.isNotBlank()) body.put("cwd", cwd)
        return execute(context, "POST", "/terminal/new", emptyMap(), body, 9000)
    }

    fun terminalInput(context: Context, sessionId: String, data: String): JSONObject {
        val body = JSONObject().put("session_id", sessionId).put("data", data)
        return execute(context, "POST", "/terminal/input", emptyMap(), body, READ_TIMEOUT_MS)
    }

    fun terminalOutput(context: Context, sessionId: String, since: Long): JSONObject {
        val query = mapOf("session_id" to sessionId, "since" to since.toString())
        return execute(context, "GET", "/terminal/output", query, null, READ_TIMEOUT_MS)
    }

    fun terminalClose(context: Context, sessionId: String): JSONObject {
        val body = JSONObject().put("session_id", sessionId)
        return execute(context, "POST", "/terminal/close", emptyMap(), body, READ_TIMEOUT_MS)
    }

    fun terminalList(context: Context): JSONObject {
        return execute(context, "GET", "/terminal/list", emptyMap(), null, READ_TIMEOUT_MS)
    }

    /**
     * Opens an SSE terminal stream. Callbacks are invoked on the stream thread; callers must
     * post to the main thread. Returns a Closeable that disconnects the blocking read.
     */
    fun openTerminalStream(
        context: Context,
        sessionId: String,
        since: Long,
        onEvent: (type: String, data: JSONObject) -> Unit,
        onError: (BridgeException) -> Unit
    ): Closeable {
        val app = context.applicationContext
        val base = normalizeBaseUrl(AppPrefs.bridgeUrl(app), AppPrefs.isAllowPrivateHttp(app))
        val token = requireToken(app)
        assertCleartextHostAllowed(base)
        val query = mapOf("session_id" to sessionId, "since" to since.toString())
        val urlString = buildUrl(base, "/terminal/stream", query)
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = SSE_READ_TIMEOUT_MS
            requestMethod = "GET"
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "text/event-stream")
            setRequestProperty("X-Bridge-Token", token)
        }
        val closed = AtomicBoolean(false)
        val thread = Thread({
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    val stream = conn.errorStream
                    val text = try { readLimited(stream, 4096) } catch (e: Exception) { "" }
                    val serverMsg = try { JSONObject(text).optString("error", "") } catch (e: Exception) { "" }
                    val ex = when (code) {
                        401, 403 -> BridgeException("unauthorized", "HTTP $code")
                        404, 405 -> BridgeException("unsupported", "HTTP $code $serverMsg".trim())
                        429 -> BridgeException("busy", "HTTP 429 $serverMsg".trim())
                        else -> BridgeException("server", "HTTP $code $serverMsg".trim())
                    }
                    if (!closed.get()) onError(ex)
                    return@Thread
                }
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    var eventType = "message"
                    val dataBuf = StringBuilder()
                    while (!closed.get()) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) {
                            if (dataBuf.isNotEmpty()) {
                                val obj = try { JSONObject(dataBuf.toString()) } catch (e: Exception) { JSONObject() }
                                dataBuf.setLength(0)
                                try { onEvent(eventType, obj) } catch (e: Exception) { /* callback error */ }
                            }
                            eventType = "message"
                            continue
                        }
                        when {
                            line.startsWith("event:") -> eventType = line.removePrefix("event:").trim()
                            line.startsWith("data:") -> {
                                if (dataBuf.isNotEmpty()) dataBuf.append('\n')
                                dataBuf.append(line.removePrefix("data:").trim())
                            }
                            else -> { /* ignore comments/id */ }
                        }
                    }
                }
                if (!closed.get()) onError(BridgeException("offline", "stream closed"))
            } catch (e: BridgeException) {
                if (!closed.get()) onError(e)
            } catch (e: Exception) {
                if (!closed.get()) onError(BridgeException("offline", e.javaClass.simpleName))
            }
        }, "terminal-sse").apply {
            isDaemon = true
            start()
        }
        return Closeable {
            closed.set(true)
            try { conn.disconnect() } catch (e: Exception) { /* noop */ }
            try { thread.interrupt() } catch (e: Exception) { /* noop */ }
        }
    }

    private fun execute(
        context: Context,
        method: String,
        path: String,
        query: Map<String, String>,
        body: JSONObject?,
        readTimeoutMs: Int
    ): JSONObject {
        val app = context.applicationContext
        val base = normalizeBaseUrl(AppPrefs.bridgeUrl(app), AppPrefs.isAllowPrivateHttp(app))
        val token = requireToken(app)
        return try {
            requestJson(base, token, method, path, query, body, readTimeoutMs)
        } catch (e: BridgeException) {
            throw e
        } catch (e: IOException) {
            throw BridgeException("offline", e.message ?: "offline")
        } catch (e: Exception) {
            throw BridgeException("offline", e.javaClass.simpleName)
        }
    }

    private fun requireToken(context: Context): String {
        val token = AppPrefs.bridgeToken(context)
        if (token.isEmpty()) throw BridgeException("not_configured", "missing token")
        return token
    }

    private fun requestJson(
        base: String,
        token: String,
        method: String,
        path: String,
        query: Map<String, String>,
        body: JSONObject?,
        readTimeoutMs: Int
    ): JSONObject {
        assertCleartextHostAllowed(base)
        val urlString = buildUrl(base, path, query)
        val conn = (URL(urlString).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = readTimeoutMs
            requestMethod = method
            instanceFollowRedirects = false
            useCaches = false
            setRequestProperty("Accept", "application/json")
            if (token.isNotEmpty()) setRequestProperty("X-Bridge-Token", token)
        }
        try {
            if (body != null) {
                val bytes = body.toString().toByteArray(Charsets.UTF_8)
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.setFixedLengthStreamingMode(bytes.size)
                conn.outputStream.use { it.write(bytes) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = readLimited(stream, MAX_RESPONSE_CHARS)
            if (code !in 200..299) {
                val serverMsg = try {
                    JSONObject(text).optString("error", "").take(160)
                } catch (e: Exception) {
                    ""
                }
                when (code) {
                    401, 403 -> throw BridgeException("unauthorized", "HTTP $code $serverMsg".trim())
                    404, 405 -> throw BridgeException("unsupported", "HTTP $code $serverMsg".trim())
                    410 -> throw BridgeException("expired", "HTTP 410 $serverMsg".trim())
                    429 -> throw BridgeException("busy", "HTTP 429 $serverMsg".trim())
                    else -> throw BridgeException("server", "HTTP $code $serverMsg".trim())
                }
            }
            if (text.isBlank()) return JSONObject().put("ok", true)
            return try {
                JSONObject(text)
            } catch (e: Exception) {
                throw BridgeException("invalid", "bad json")
            }
        } finally {
            try { conn.disconnect() } catch (e: Exception) { /* noop */ }
        }
    }

    private fun buildUrl(base: String, path: String, query: Map<String, String>): String {
        val sb = StringBuilder(base)
        if (!path.startsWith("/")) sb.append('/')
        sb.append(path)
        if (query.isNotEmpty()) {
            sb.append('?')
            var first = true
            for ((k, v) in query) {
                if (!first) sb.append('&')
                first = false
                sb.append(URLEncoder.encode(k, "UTF-8"))
                sb.append('=')
                sb.append(URLEncoder.encode(v, "UTF-8").replace("+", "%20"))
            }
        }
        return sb.toString()
    }

    private fun readLimited(stream: InputStream?, maxChars: Int): String {
        if (stream == null) return ""
        val sb = StringBuilder()
        stream.bufferedReader(Charsets.UTF_8).use { reader ->
            val buf = CharArray(4096)
            while (sb.length < maxChars) {
                val n = reader.read(buf, 0, minOf(buf.size, maxChars - sb.length))
                if (n < 0) break
                sb.append(buf, 0, n)
            }
        }
        return sb.toString()
    }

    private fun errorJson(conversationId: String, code: String): String {
        return JSONObject()
            .put("ok", false)
            .put("conversationId", conversationId)
            .put("source", "unavailable")
            .put("error", code)
            .toString()
    }
}
