package com.antigravity.remoteapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Process-wide network supervisor, started from [AntigravityApp.onCreate] and kept for the
 * whole process lifetime (foreground or background, with or without KeepAliveService).
 *
 * It follows only the *default* network (so losing a secondary network does not count) and,
 * whenever the default network changes or comes back validated, runs one recovery:
 *  1. soft: ask the page to reconnect its own streams (`__agForceReconnect`), no reload;
 *  2. notify listeners (MainActivity resumes stalled conversation loads);
 *  3. only when no Activity is in front: full reload, at most once per [HARD_RELOAD_COOLDOWN_MS].
 */
object ConnectionSupervisor {
    private const val TAG = "AG_CONN"
    private const val DEBOUNCE_MS = 1_500L
    private const val HARD_RELOAD_COOLDOWN_MS = 60_000L

    /** Listener: called on the main thread with true when a validated default network is ready. */
    val listeners = CopyOnWriteArraySet<(Boolean) -> Unit>()

    @Volatile
    var isOnline: Boolean = true
        private set

    private var started = false
    private var appContext: Context? = null
    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private var lastNetworkId: String = ""
    private var lostSinceReady = false
    private var lastHardReloadAt = 0L

    private val readyRunnable = Runnable { onReady() }

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            handler.post {
                if (!validated) return@post
                val id = network.toString()
                if (!isOnline || id != lastNetworkId) {
                    if (lastNetworkId.isNotEmpty() && id != lastNetworkId) lostSinceReady = true
                    lastNetworkId = id
                    isOnline = true
                    handler.removeCallbacks(readyRunnable)
                    handler.postDelayed(readyRunnable, DEBOUNCE_MS)
                }
            }
        }

        override fun onLost(network: Network) {
            handler.post {
                if (network.toString() != lastNetworkId) return@post
                Log.i(TAG, "default network lost")
                isOnline = false
                lostSinceReady = true
                handler.removeCallbacks(readyRunnable)
                notifyListeners(false)
            }
        }

        override fun onUnavailable() {
            handler.post { isOnline = false }
        }
    }

    fun start(context: Context) {
        if (started) return
        val app = context.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        appContext = app
        isOnline = cm.getNetworkCapabilities(cm.activeNetwork)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } ?: false
        lastNetworkId = cm.activeNetwork?.toString().orEmpty()
        try {
            cm.registerDefaultNetworkCallback(callback)
            started = true
        } catch (e: Exception) {
            Log.e(TAG, "registerDefaultNetworkCallback failed", e)
        }
    }

    private fun onReady() {
        val recovery = lostSinceReady
        lostSinceReady = false
        Log.i(TAG, "default network ready recovery=$recovery")
        if (!recovery) {
            WebViewHolder.loadInitialIfNeeded(KeepAliveService.START_URL)
            notifyListeners(true)
            return
        }
        softReconnect()
        notifyListeners(true)
        if (!MainActivity.isForeground) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHardReloadAt >= HARD_RELOAD_COOLDOWN_MS) {
                lastHardReloadAt = now
                Log.i(TAG, "background recovery -> reload")
                WebViewHolder.warmReloadForRecovery(KeepAliveService.START_URL)
            }
        }
    }

    /** Asks the official page to reconnect its own streams without reloading. */
    fun softReconnect() {
        val wv = WebViewHolder.get() ?: return
        try {
            wv.evaluateJavascript(
                "(function(){try{if(typeof window.__agForceReconnect==='function')" +
                    "window.__agForceReconnect();}catch(e){}})();",
                null
            )
        } catch (e: Exception) {
            Log.d(TAG, "soft reconnect skipped: ${e.javaClass.simpleName}")
        }
    }

    private fun notifyListeners(online: Boolean) {
        for (l in listeners) {
            try {
                l(online)
            } catch (e: Exception) {
                Log.d(TAG, "listener failed: ${e.javaClass.simpleName}")
            }
        }
    }
}
