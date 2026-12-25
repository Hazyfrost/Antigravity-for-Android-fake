package com.antigravity.remoteapp

import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.webkit.JavascriptInterface
import org.json.JSONObject

/**
 * JS bridge exposed to the page as `window.AndroidBridge`.
 *
 * Every method validates that the current main-frame URL is an official Antigravity HTTPS
 * origin (snapshot check on the JavaBridge thread + main-thread WebView URL re-check).
 * Top-level class holds only the application Context, so it can never leak an Activity.
 */
class AndroidBridge(private val appContext: android.content.Context) {

    @JavascriptInterface
    fun requestReload() {
        if (!isCallerOfficial()) {
            Log.w(TAG, "requestReload rejected: non-official caller")
            return
        }
        val now = SystemClock.elapsedRealtime()
        synchronized(lock) {
            val last = lastReloadAt
            if (last != 0L && now - last < COOLDOWN_MS) {
                Log.d(TAG, "requestReload ignored (cooldown ${now - last}ms < ${COOLDOWN_MS}ms)")
                return
            }
            lastReloadAt = now
        }
        mainHandler.post {
            val wv = WebViewHolder.get() ?: return@post
            if (!QrPayloadParser.isOfficialUrl(wv.url)) return@post
            Log.i("AG_PERF", "ForceReloadTriggered")
            Log.i(TAG, "requestReload accepted -> reloadOrLoad(current official url)")
            WebViewHolder.reloadOrLoad(KeepAliveService.START_URL)
        }
    }

    @JavascriptInterface
    fun requestContextUsage(conversationId: String?, modelName: String?, requestId: String?) {
        if (!isCallerOfficial()) {
            Log.w(TAG, "requestContextUsage rejected: non-official caller")
            return
        }
        val id = conversationId.orEmpty().trim()
        val model = modelName.orEmpty().trim()
        val reqId = requestId.orEmpty()
        if (reqId.isEmpty()) return
        BridgeClient.requestContextUsage(appContext.applicationContext, id, model) { json ->
            deliverContextUsage(reqId, json)
        }
    }

    @JavascriptInterface
    fun updateTheme(isDark: Boolean, backgroundColor: String?) {
        if (!isCallerOfficial()) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            AppPrefs.saveTheme(appContext, false, android.graphics.Color.WHITE)
            themeListener?.invoke(false, android.graphics.Color.WHITE)
        }
    }

    /** Receives the JSON snapshot exported by snapshot_extract.js (official origin only). */
    @JavascriptInterface
    fun saveChatSnapshot(json: String?) {
        if (!isCallerOfficial() || WebViewHolder.portBridgeActive) return
        if (json.isNullOrBlank() || json.length > 300_000) return
        ChatSnapshotStore.saveAsync(appContext, json)
    }

    /** Called by injected JS once the official page has rendered interactive content. */
    @JavascriptInterface
    fun notifyPageInteractive(conversationId: String?) {
        if (!isCallerOfficial() || WebViewHolder.portBridgeActive) return
        val cid = conversationId.orEmpty().trim().take(64)
        mainHandler.post {
            pageInteractiveListener?.invoke(cid)
        }
    }

    @JavascriptInterface
    fun isLightweightMode(): Boolean = AppPrefs.isLightweight(appContext)

    /** Conversations list synced from the official sidebar DOM (official origin only). */
    @JavascriptInterface
    fun syncConversations(json: String?) {
        if (!isCallerOfficial()) return
        if (json.isNullOrBlank() || json.length > 120_000) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            conversationsListener?.invoke(json)
        }
    }

    /** Account/profile fields synced from the official page (official origin only). */
    @JavascriptInterface
    fun syncProfile(json: String?) {
        if (!isCallerOfficial()) return
        if (json.isNullOrBlank() || json.length > 16_000) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            profileListener?.invoke(json)
        }
    }

    /** Lightweight route/mode state report from shell_ui.js (official origin only). */
    @JavascriptInterface
    fun syncShellState(json: String?) {
        if (!isCallerOfficial()) return
        if (json.isNullOrBlank() || json.length > 8_000) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            shellStateListener?.invoke(json)
        }
    }

    /** Automation page structure synced from the official DOM (official origin only). */
    @JavascriptInterface
    fun syncAutomations(json: String?) {
        if (!isCallerOfficial()) return
        if (json.isNullOrBlank() || json.length > 120_000) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            try { automationsListener?.invoke(json) } catch (_: Throwable) {}
        }
    }

    /** Locks native swipe-back while the user is scrolling a code block or table. */
    @JavascriptInterface
    fun setSwipeLock(locked: Boolean) {
        if (!isCallerOfficial()) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            swipeLockListener?.invoke(locked)
        }
    }

    @JavascriptInterface
    fun openConnectionSettings() {
        if (!isCallerOfficial()) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            connectionSettingsListener?.invoke()
        }
    }

    @JavascriptInterface
    fun openNotificationSettings() {
        if (!isCallerOfficial()) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            notificationSettingsListener?.invoke()
        }
    }

    /** Structured web action Ack from the official page (main thread, official origin only). */
    @JavascriptInterface
    fun onWebActionAck(json: String?) {
        if (!isCallerOfficial() || WebViewHolder.portBridgeActive) return
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 16_384) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            try { webActionAckListener?.invoke(raw) } catch (_: Throwable) {}
        }
    }

    /** Native-mirrored web dialog / approval / ask-question payload from web_dialog_bridge.js. */
    @JavascriptInterface
    fun onWebDialog(json: String?) {
        if (!isCallerOfficial() || WebViewHolder.portBridgeActive) return
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 32_768) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            try { webDialogListener?.invoke(raw) } catch (_: Throwable) {}
        }
    }

    /** Notifies Android when a previously mirrored web dialog has closed in DOM. */
    @JavascriptInterface
    fun onWebDialogClosed(json: String?) {
        if (!isCallerOfficial() || WebViewHolder.portBridgeActive) return
        val raw = json?.trim().orEmpty()
        if (raw.isEmpty() || raw.length > 4_096) return
        mainHandler.post {
            if (!WebViewHolder.isOfficialPage()) return@post
            try { webDialogClosedListener?.invoke(raw) } catch (_: Throwable) {}
        }
    }

    private fun isCallerOfficial(): Boolean =
        QrPayloadParser.isOfficialUrl(WebViewHolder.lastKnownMainUrl)

    private fun deliverContextUsage(requestId: String, json: String?) {
        WebViewHolder.postContextUsageToFrames(requestId, json)
        mainHandler.post {
            val wv = WebViewHolder.get() ?: return@post
            if (!QrPayloadParser.isOfficialUrl(wv.url)) return@post
            val payload = if (json.isNullOrBlank()) "null" else "JSON.parse(${JSONObject.quote(json)})"
            val js = "(function(){try{if(typeof window.__agOnContextUsage==='function'){" +
                "window.__agOnContextUsage(${JSONObject.quote(requestId)}, $payload);" +
                "}}catch(e){}})();"
            try {
                wv.evaluateJavascript(js, null)
            } catch (e: Exception) {
                Log.d(TAG, "Failed to deliver context usage: ${e.javaClass.simpleName}")
            }
        }
    }

    companion object {
        private const val TAG = "AndroidBridge"
        const val COOLDOWN_MS = 120_000L

        @Volatile
        private var lastReloadAt = 0L
        private val lock = Any()
        private val mainHandler = Handler(Looper.getMainLooper())

        /** Set/cleared by MainActivity; invoked on the main thread with (isDark, resolvedColor). */
        @Volatile
        var themeListener: ((Boolean, Int) -> Unit)? = null

        /** Set/cleared by MainActivity; invoked when official page reports interactivity. */
        @Volatile
        var pageInteractiveListener: ((String) -> Unit)? = null

        /** Set/cleared by MainActivity; shell bridge listeners (main thread, official origin only). */
        @Volatile
        var conversationsListener: ((String) -> Unit)? = null
        @Volatile
        var profileListener: ((String) -> Unit)? = null
        @Volatile
        var conversationViewListener: ((String) -> Unit)? = null

        @Volatile
        var selectorOptionsListener: ((String) -> Unit)? = null

        @Volatile
        var shellStateListener: ((String) -> Unit)? = null
        @Volatile
        var webConversationReadyListener: ((String) -> Unit)? = null
        @Volatile
        var webModelsListener: ((String) -> Unit)? = null
        @Volatile
        var webActionAckListener: ((String) -> Unit)? = null
        @Volatile
        var swipeLockListener: ((Boolean) -> Unit)? = null
        @Volatile
        var connectionSettingsListener: (() -> Unit)? = null
        @Volatile
        var notificationSettingsListener: (() -> Unit)? = null
        @Volatile
        var shellActionResultListener: ((String, Boolean) -> Unit)? = null
        @Volatile
        var contextUsageLiveListener: ((String) -> Unit)? = null
        @Volatile
        var composerDataListener: ((String) -> Unit)? = null

        /** Invoked on main thread when the official page returns a fetched file preview. */
        @Volatile
        var filePreviewListener: ((String) -> Unit)? = null

        /** Invoked on main thread when the official Automations page DOM is harvested. */
        @Volatile
        var automationsListener: ((String) -> Unit)? = null

        /** Invoked on main thread with dropdown options harvested from the Automations form. */
        @Volatile
        var automationsDropdownListener: ((String) -> Unit)? = null

        /** Invoked on main thread with location popup rows harvested from the Plugins page. */
        @Volatile
        var locationPopupListener: ((String) -> Unit)? = null

        /** Invoked on main thread when web_dialog_bridge.js detects a web modal or ask-question card. */
        @Volatile
        var webDialogListener: ((String) -> Unit)? = null
        /** Computer list JSON from instances_tap.js (official ListInstances poll). */
        @Volatile var instancesListener: ((String) -> Unit)? = null
        /** DOM dump JSON from dom_dump.js; second arg = came from a sub-frame (the app iframe). */
        @Volatile var domDumpListener: ((String, Boolean) -> Unit)? = null

        /** Invoked on main thread when a mirrored web dialog closes in the DOM. */
        @Volatile
        var webDialogClosedListener: ((String) -> Unit)? = null
    }
}
