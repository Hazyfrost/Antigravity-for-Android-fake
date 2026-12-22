package com.antigravity.remoteapp

import android.app.Application
import android.content.pm.ApplicationInfo
import android.util.Log
import android.webkit.WebView

class AntigravityApp : Application() {

    override fun onCreate() {
        super.onCreate()
        if ((applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0) {
            try {
                WebView.setWebContentsDebuggingEnabled(true)
            } catch (e: Exception) {
                Log.d(TAG, "WebView debugging enable skipped: ${e.javaClass.simpleName}")
            }
        }
        KeepAliveService.ensureNotificationChannel(this)
        AlertNotificationManager.ensureChannels(this)

        // Runtime-only FCM init: does nothing when assets/fcm-config.json is absent.
        val fcmReady = FcmConfig.initIfConfigured(this)
        if (fcmReady) {
            FcmConfig.requestToken(this) { token ->
                if (!token.isNullOrEmpty()) {
                    Log.i(TAG, "FCM token ready (${token.length} chars)")
                }
            }
        }

        // Warm DNS cache while the process starts (best-effort, background daemon thread).
        try {
            Thread({
                try { java.net.InetAddress.getByName("antigravity.google.com") }
                catch (e: Exception) { /* offline is fine */ }
            }, "dns-prefetch").apply { isDaemon = true }.start()
        } catch (e: Exception) { /* noop */ }

        // Lightweight mode deliberately defers WebView creation until the user opens the app,
        // keeping idle memory/battery cost close to a normal IM app.
        if (AppPrefs.isLightweight(this)) {
            Log.d(TAG, "Lightweight keepalive enabled: deferring WebView init")
        } else {
            WebViewHolder.init(this)
        }
    }

    private companion object {
        const val TAG = "AntigravityApp"
    }
}
