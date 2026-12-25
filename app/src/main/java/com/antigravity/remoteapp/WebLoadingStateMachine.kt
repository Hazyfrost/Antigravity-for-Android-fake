package com.antigravity.remoteapp

import java.util.Locale

enum class WebLoadingPhase {
    IDLE, LOADING, SOFT_TIMEOUT, RETRYING, ERROR_RECOVERABLE, BLOCKED, SIGNED_OUT, READY
}

enum class WebBlockKind(val key: String) {
    REGION("region"),
    PROXY("proxy"),
    AUTH("auth"),
    RATE_LIMIT("rate_limit"),
    SERVER("server"),
    ACCESS_DENIED("access_denied"),
    OTHER("other");

    companion object {
        fun fromKey(value: String?): WebBlockKind? {
            val clean = value?.trim()?.lowercase(Locale.US).orEmpty()
            if (clean.isEmpty()) return null
            return values().firstOrNull { it.key == clean }
        }
    }
}

data class WebBlockInfo(
    val kind: WebBlockKind,
    val message: String = "",
    val httpStatus: Int = 0
)

data class WebReadySnapshot(
    val mode: String = "",
    val conversationId: String = "",
    val route: String = "",
    val url: String = "",
    val hasConversationView: Boolean = false,
    val hasComposer: Boolean = false,
    val composerCovered: Boolean = false,
    val sidebarHidden: Boolean = false,
    val connecting: Boolean = false,
    val signedOut: Boolean = false,
    val welcomeVisible: Boolean = false,
    val blockKind: String = "",
    val blockMessage: String = ""
)

sealed class WebReadyDecision {
    object Ignore : WebReadyDecision()
    data class Wait(val reason: String) : WebReadyDecision()
    data class Ready(val needsCssRefresh: Boolean) : WebReadyDecision()
    data class Blocked(val kind: WebBlockKind, val message: String) : WebReadyDecision()
    data class SignedOut(val reason: String) : WebReadyDecision()
}

sealed class WebLoadErrorDecision {
    object Ignore : WebLoadErrorDecision()
    data class ScheduleRetry(
        val attempt: Int,
        val delayMs: Long,
        val message: String = ""
    ) : WebLoadErrorDecision()

    data class GiveUp(
        val code: Int,
        val message: String,
        val kind: WebBlockKind? = null
    ) : WebLoadErrorDecision()
}

class WebLoadingStateMachine(
    private val softTimeoutMs: Long = 8000L,
    private val hardTimeoutMs: Long = 15000L,
    private val softGraceMs: Long = 1200L
) {
    var phase: WebLoadingPhase = WebLoadingPhase.IDLE
        private set
    var navigationToken: Long = 0L
        private set
    var lastReason: String = ""
        private set
    var currentTargetKey: String = ""
        private set
    var retryCount: Int = 0
        private set
    var lastBlockKind: WebBlockKind? = null
        private set
    var lastBlockMessage: String = ""
        private set
    var lastBlockHttpStatus: Int = 0
        private set

    private var startedAtMs: Long = 0L
    private var hardReadySinceMs: Long = 0L

    fun beginNavigation(targetKey: String, nowMs: Long): Long {
        navigationToken++
        retryCount = 0
        phase = WebLoadingPhase.LOADING
        currentTargetKey = canonicalConversationKey(targetKey, targetKey)
        startedAtMs = nowMs
        hardReadySinceMs = 0L
        lastReason = ""
        clearBlockState()
        return navigationToken
    }

    fun evaluateReady(token: Long, snapshot: WebReadySnapshot, nowMs: Long): WebReadyDecision {
        if (token != navigationToken) return WebReadyDecision.Ignore
        if (phase == WebLoadingPhase.IDLE || phase == WebLoadingPhase.READY) return WebReadyDecision.Ignore

        val snapshotBlock = WebBlockKind.fromKey(snapshot.blockKind)
        if (snapshotBlock != null) {
            val message = WebBlockClassifier.displayMessage(snapshotBlock, snapshot.blockMessage, lastBlockHttpStatus)
            phase = WebLoadingPhase.BLOCKED
            lastBlockKind = snapshotBlock
            lastBlockMessage = message
            lastReason = "block_${snapshotBlock.key}"
            return WebReadyDecision.Blocked(snapshotBlock, message)
        }

        if (snapshot.signedOut) {
            phase = WebLoadingPhase.SIGNED_OUT
            lastReason = "signed_out"
            clearBlockState()
            return WebReadyDecision.SignedOut("signed_out")
        }

        if (snapshot.connecting) return WebReadyDecision.Wait("connecting")

        val target = currentTargetKey
        val snapKey = snapshotKey(snapshot)
        val hasContent = if (target == NEW_KEY) {
            snapshot.mode == "newchat" && (snapshot.welcomeVisible || snapshot.hasComposer)
        } else {
            snapKey == target && (snapshot.hasConversationView || snapshot.hasComposer)
        }
        if (!hasContent) {
            val reason = when {
                target == NEW_KEY && snapshot.mode != "newchat" -> "key_mismatch"
                target != NEW_KEY && snapKey != target -> "key_mismatch"
                target == NEW_KEY -> "no_composer"
                else -> "no_content"
            }
            return WebReadyDecision.Wait(reason)
        }

        val softMet = snapshot.composerCovered && snapshot.sidebarHidden
        if (softMet) {
            phase = WebLoadingPhase.READY
            clearBlockState()
            return WebReadyDecision.Ready(false)
        }
        if (hardReadySinceMs == 0L) hardReadySinceMs = nowMs
        if (nowMs - hardReadySinceMs >= softGraceMs) {
            phase = WebLoadingPhase.READY
            clearBlockState()
            return WebReadyDecision.Ready(true)
        }
        return WebReadyDecision.Wait("css_cover_pending")
    }

    /**
     * Marks the active conversation navigation as blocked by a region, proxy, auth or HTTP
     * rejection. More specific (page-level) blocks may upgrade a generic HTTP block, while a
     * late generic event never overwrites a specific page message.
     */
    fun onBlocked(
        token: Long,
        kind: WebBlockKind,
        detail: String = "",
        httpStatus: Int = 0,
        nowMs: Long = 0L
    ): Boolean {
        if (token != navigationToken) return false
        if (phase == WebLoadingPhase.IDLE || phase == WebLoadingPhase.READY) return false
        val cleanDetail = WebBlockClassifier.normalizeDetail(detail)
        if (phase == WebLoadingPhase.BLOCKED) {
            val existing = lastBlockKind
            if (existing != null && blockRank(kind) < blockRank(existing)) return false
            if (cleanDetail.isEmpty() && existing == kind) {
                if (httpStatus > 0) lastBlockHttpStatus = httpStatus
                return false
            }
            val status = httpStatus.takeIf { it > 0 } ?: lastBlockHttpStatus
            val candidate = WebBlockClassifier.displayMessage(kind, cleanDetail, status)
            if (existing == kind && candidate == lastBlockMessage) {
                lastBlockHttpStatus = status
                return false
            }
            phase = WebLoadingPhase.BLOCKED
            lastBlockKind = kind
            lastBlockMessage = candidate
            lastBlockHttpStatus = status
            lastReason = "block_${kind.key}"
            return true
        }
        phase = WebLoadingPhase.BLOCKED
        lastBlockKind = kind
        lastBlockMessage = WebBlockClassifier.displayMessage(kind, cleanDetail, httpStatus)
        lastBlockHttpStatus = httpStatus
        lastReason = "block_${kind.key}"
        return true
    }

    fun forceSignedOut(token: Long, reason: String): Boolean {
        if (token != navigationToken) return false
        if (phase == WebLoadingPhase.IDLE || phase == WebLoadingPhase.READY || phase == WebLoadingPhase.SIGNED_OUT) {
            return false
        }
        phase = WebLoadingPhase.SIGNED_OUT
        lastReason = reason
        clearBlockState()
        return true
    }

    fun onMainFrameError(token: Long, errorCode: Int, description: String?, nowMs: Long): WebLoadErrorDecision {
        if (token != navigationToken) return WebLoadErrorDecision.Ignore
        if (phase == WebLoadingPhase.IDLE ||
            phase == WebLoadingPhase.READY ||
            phase == WebLoadingPhase.BLOCKED ||
            phase == WebLoadingPhase.SIGNED_OUT ||
            phase == WebLoadingPhase.ERROR_RECOVERABLE
        ) return WebLoadErrorDecision.Ignore
        if (errorCode == -3) return WebLoadErrorDecision.Ignore

        val kind = WebBlockClassifier.kindForNetworkError(errorCode, description)
        val message = WebBlockClassifier.networkErrorMessage(errorCode, description)
        if (retryCount >= MAX_RETRIES) {
            if (kind != null) {
                phase = WebLoadingPhase.BLOCKED
                lastBlockKind = kind
                lastBlockMessage = message
                lastBlockHttpStatus = 0
                lastReason = message
                return WebLoadErrorDecision.GiveUp(errorCode, message, kind)
            }
            phase = WebLoadingPhase.ERROR_RECOVERABLE
            lastReason = message
            return WebLoadErrorDecision.GiveUp(errorCode, message, null)
        }
        retryCount++
        phase = WebLoadingPhase.RETRYING
        lastReason = message
        val delayMs = if (retryCount == 1) 1200L else 3500L
        return WebLoadErrorDecision.ScheduleRetry(
            retryCount,
            delayMs,
            if (kind != null) message else ""
        )
    }

    fun onTick(token: Long, nowMs: Long): WebLoadingPhase {
        if (token != navigationToken) return phase
        if (phase == WebLoadingPhase.IDLE ||
            phase == WebLoadingPhase.READY ||
            phase == WebLoadingPhase.SIGNED_OUT ||
            phase == WebLoadingPhase.BLOCKED ||
            phase == WebLoadingPhase.ERROR_RECOVERABLE
        ) return phase

        val elapsed = nowMs - startedAtMs
        if (elapsed >= hardTimeoutMs) {
            val wasRetrying = phase == WebLoadingPhase.RETRYING
            phase = WebLoadingPhase.ERROR_RECOVERABLE
            lastReason = if (wasRetrying) "retry_timeout" else "load_timeout"
            return phase
        }
        if (elapsed >= softTimeoutMs && phase == WebLoadingPhase.LOADING) {
            phase = WebLoadingPhase.SOFT_TIMEOUT
        }
        return phase
    }

    fun onNetworkAvailable(nowMs: Long): Boolean {
        if (phase != WebLoadingPhase.ERROR_RECOVERABLE &&
            !(phase == WebLoadingPhase.BLOCKED && lastBlockKind == WebBlockKind.PROXY)
        ) return false
        retryCount = 0
        phase = WebLoadingPhase.RETRYING
        startedAtMs = nowMs
        hardReadySinceMs = 0L
        lastReason = ""
        clearBlockState()
        return true
    }

    fun reset() {
        navigationToken++
        phase = WebLoadingPhase.IDLE
        retryCount = 0
        lastReason = ""
        currentTargetKey = ""
        startedAtMs = 0L
        hardReadySinceMs = 0L
        clearBlockState()
    }

    private fun clearBlockState() {
        lastBlockKind = null
        lastBlockMessage = ""
        lastBlockHttpStatus = 0
    }

    private fun blockRank(kind: WebBlockKind): Int = when (kind) {
        WebBlockKind.REGION,
        WebBlockKind.PROXY,
        WebBlockKind.AUTH,
        WebBlockKind.RATE_LIMIT -> 2
        WebBlockKind.SERVER,
        WebBlockKind.ACCESS_DENIED -> 1
        WebBlockKind.OTHER -> 0
    }

    private fun snapshotKey(snapshot: WebReadySnapshot): String {
        val fromId = canonicalConversationKey(null, snapshot.conversationId)
        if (fromId != NEW_KEY) return fromId
        val fromUrl = canonicalConversationKey(snapshot.url, null)
        if (fromUrl != NEW_KEY) return fromUrl
        return canonicalConversationKey(snapshot.route, null)
    }

    companion object {
        private const val NEW_KEY = "__new__"
        private const val MAX_RETRIES = 2
        private val UUID_REGEX = Regex(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
        )

        fun canonicalConversationKey(urlOrRoute: String?, conversationId: String?): String {
            val fromId = conversationId?.let { UUID_REGEX.find(it)?.value }
            val fromTarget = if (fromId != null) null else {
                val cleanUrl = urlOrRoute?.substringBefore('?')?.substringBefore('#')
                cleanUrl?.let { UUID_REGEX.find(it)?.value }
            }
            val uuid = fromId ?: fromTarget
            return if (uuid != null) "conversation:${uuid.lowercase()}" else NEW_KEY
        }
    }
}

/**
 * Maps proxy/region/HTTP rejection signals from WebViewClient and the webpage into user-facing
 * loading-mask messages matching the page wording whenever the page provides one.
 */
object WebBlockClassifier {
    private val NET_ERROR_REGEX = Regex("ERR_[A-Z0-9_]+")

    fun kindForNetworkError(errorCode: Int, description: String?): WebBlockKind? {
        val d = description?.uppercase(Locale.US).orEmpty()
        return when {
            errorCode == -111 || d.contains("ERR_TUNNEL_CONNECTION_FAILED") -> WebBlockKind.PROXY
            errorCode == -130 || d.contains("ERR_PROXY_CONNECTION_FAILED") -> WebBlockKind.PROXY
            errorCode == -131 || d.contains("ERR_MANDATORY_PROXY_CONFIGURATION_FAILED") -> WebBlockKind.PROXY
            errorCode == -155 || errorCode == -5 ||
                d.contains("ERR_UNEXPECTED_PROXY_AUTH") ||
                d.contains("ERR_PROXY_AUTH") -> WebBlockKind.PROXY
            else -> null
        }
    }

    fun networkErrorMessage(errorCode: Int, description: String?): String {
        val raw = description?.trim().orEmpty()
        if (kindForNetworkError(errorCode, description) != null) {
            val code = NET_ERROR_REGEX.find(raw)?.value
                ?: raw.takeIf { it.startsWith("ERR_") }
                ?: when (errorCode) {
                    -111 -> "ERR_TUNNEL_CONNECTION_FAILED"
                    -130 -> "ERR_PROXY_CONNECTION_FAILED"
                    -131 -> "ERR_MANDATORY_PROXY_CONFIGURATION_FAILED"
                    -155, -5 -> "ERR_UNEXPECTED_PROXY_AUTH"
                    else -> "ERR_PROXY"
                }
            return when {
                code.contains("TUNNEL") -> "网络代理隧道连接失败（$code），请检查系统代理/VPN 设置"
                code.contains("MANDATORY") -> "网络代理配置异常（$code），请检查系统代理设置"
                code.contains("AUTH") -> "网络代理需要认证（$code），请检查系统代理设置"
                code.contains("PROXY_CONNECTION_FAILED") -> "无法连接网络代理（$code），请检查系统代理设置"
                else -> "网络代理连接失败（$code），请检查系统代理设置"
            }
        }
        val mapped = when (errorCode) {
            -100 -> "ERR_CONNECTION_CLOSED"
            -101 -> "ERR_CONNECTION_RESET"
            -102 -> "ERR_CONNECTION_REFUSED"
            -105 -> "ERR_NAME_NOT_RESOLVED"
            -110, -106 -> "ERR_INTERNET_DISCONNECTED"
            -118 -> "ERR_CONNECTION_TIMED_OUT"
            -8 -> "ERR_TIMED_OUT"
            else -> null
        }
        return mapped ?: raw.takeIf { it.isNotBlank() } ?: "ERR_LOAD_FAILED($errorCode)"
    }

    fun fromHttpStatus(status: Int, url: String? = null): WebBlockInfo? {
        return when (status) {
            401 -> WebBlockInfo(WebBlockKind.AUTH, defaultMessage(WebBlockKind.AUTH, status), status)
            403 -> WebBlockInfo(
                WebBlockKind.ACCESS_DENIED,
                defaultMessage(WebBlockKind.ACCESS_DENIED, status),
                status
            )
            407 -> WebBlockInfo(WebBlockKind.PROXY, defaultMessage(WebBlockKind.PROXY, status), status)
            429 -> WebBlockInfo(
                WebBlockKind.RATE_LIMIT,
                defaultMessage(WebBlockKind.RATE_LIMIT, status),
                status
            )
            451 -> WebBlockInfo(WebBlockKind.REGION, defaultMessage(WebBlockKind.REGION, status), status)
            in 500..599 -> WebBlockInfo(
                WebBlockKind.SERVER,
                defaultMessage(WebBlockKind.SERVER, status),
                status
            )
            else -> null
        }
    }

    fun defaultMessage(kind: WebBlockKind, httpStatus: Int = 0): String = when (kind) {
        WebBlockKind.REGION -> if (httpStatus > 0) {
            "当前地区暂不支持访问 Antigravity（HTTP $httpStatus，区域限制），请更换网络或地区后重试"
        } else {
            "当前地区暂不支持访问 Antigravity，请更换网络或地区后重试"
        }
        WebBlockKind.PROXY -> when (httpStatus) {
            407 -> "网络代理需要认证（HTTP 407），请检查系统代理设置后重试"
            else -> if (httpStatus > 0) {
                "网络代理连接失败（HTTP $httpStatus），请检查系统代理/VPN 设置后重试"
            } else {
                "网络代理连接失败，请检查系统代理/VPN 设置后重试"
            }
        }
        WebBlockKind.AUTH -> if (httpStatus > 0) {
            "需要重新登录（HTTP $httpStatus），请重新登录 Google 账号后重试"
        } else {
            "登录已过期，请重新登录"
        }
        WebBlockKind.RATE_LIMIT -> if (httpStatus > 0) {
            "请求过于频繁（HTTP $httpStatus），服务暂时限流，请稍后重试"
        } else {
            "请求过于频繁，服务暂时限流，请稍后重试"
        }
        WebBlockKind.SERVER -> if (httpStatus > 0) {
            "网络代理或上游服务异常（HTTP $httpStatus），请检查网络代理后重试"
        } else {
            "上游服务暂时不可用，请检查网络代理后重试"
        }
        WebBlockKind.ACCESS_DENIED -> if (httpStatus > 0) {
            "访问被拒绝（HTTP $httpStatus），可能是网络代理或所在地区暂不支持，请检查代理设置或切换网络后重试"
        } else {
            "访问被拒绝，可能是网络代理或所在地区暂不支持，请检查代理设置或切换网络后重试"
        }
        WebBlockKind.OTHER -> if (httpStatus > 0) {
            "会话加载被拒绝（HTTP $httpStatus），请检查网络代理或切换网络后重试"
        } else {
            "会话加载被拒绝，请检查网络代理或切换网络后重试"
        }
    }

    fun displayMessage(kind: WebBlockKind, detail: String?, httpStatus: Int = 0): String {
        val cleaned = normalizeDetail(detail)
        if (cleaned.isEmpty()) return defaultMessage(kind, httpStatus)
        return when (kind) {
            WebBlockKind.ACCESS_DENIED, WebBlockKind.SERVER, WebBlockKind.OTHER -> {
                val hint = defaultMessage(kind, httpStatus)
                if (cleaned.length <= 100 && !cleaned.contains("代理") && !cleaned.equals(hint, ignoreCase = true)) {
                    "$hint\n网页提示：$cleaned"
                } else {
                    cleaned
                }
            }
            else -> cleaned
        }
    }

    fun normalizeDetail(raw: String?): String =
        raw.orEmpty().replace(Regex("\\s+"), " ").trim().take(300)
}
