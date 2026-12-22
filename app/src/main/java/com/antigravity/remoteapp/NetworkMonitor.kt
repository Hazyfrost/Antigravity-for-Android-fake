package com.antigravity.remoteapp

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import android.util.Log

/**
 * Watches for a validated internet connection and reports readiness on the main thread
 * with a 3 second debounce. After a loss, the next validated event is flagged as recovery.
 */
class NetworkMonitor(
    context: Context,
    private val onNetworkReady: (isRecovery: Boolean) -> Unit
) {

    private val appContext = context.applicationContext
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var registeredCallback: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var lostSinceLastValid = false

    private val debouncedReady = Runnable {
        val isRecovery = lostSinceLastValid
        lostSinceLastValid = false
        onNetworkReady(isRecovery)
    }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (isValidated(connectivityManager?.getNetworkCapabilities(network))) {
                scheduleReady()
            }
        }

        override fun onCapabilitiesChanged(
            network: Network,
            networkCapabilities: NetworkCapabilities
        ) {
            if (isValidated(networkCapabilities)) {
                scheduleReady()
            }
        }

        override fun onLost(network: Network) {
            handler.post {
                lostSinceLastValid = true
                // A ready event scheduled before the loss must not fire with a stale state.
                handler.removeCallbacks(debouncedReady)
            }
        }
    }

    /** Registers the network callback; safe to call repeatedly. */
    fun start() {
        if (registeredCallback != null) return
        val cm = connectivityManager ?: return
        if (isValidated(cm.getNetworkCapabilities(cm.activeNetwork))) {
            scheduleReady()
        }
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        try {
            cm.registerNetworkCallback(request, networkCallback)
            registeredCallback = networkCallback
        } catch (e: Exception) {
            Log.e(TAG, "registerNetworkCallback failed", e)
        }
    }

    /** Unregisters the callback and cancels pending callbacks; safe to call repeatedly. */
    fun stop() {
        handler.removeCallbacks(debouncedReady)
        val cm = connectivityManager
        val callback = registeredCallback
        registeredCallback = null
        if (cm != null && callback != null) {
            try {
                cm.unregisterNetworkCallback(callback)
            } catch (e: Exception) {
                Log.e(TAG, "unregisterNetworkCallback failed", e)
            }
        }
        lostSinceLastValid = false
    }

    /** Debounces rapid network events by resetting the 3 second timer. */
    private fun scheduleReady() {
        handler.removeCallbacks(debouncedReady)
        handler.postDelayed(debouncedReady, DEBOUNCE_MS)
    }

    private fun isValidated(capabilities: NetworkCapabilities?): Boolean =
        capabilities != null &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)

    private companion object {
        const val TAG = "NetworkMonitor"
        const val DEBOUNCE_MS = 3_000L
    }
}
