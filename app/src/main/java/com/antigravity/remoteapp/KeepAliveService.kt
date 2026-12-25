package com.antigravity.remoteapp

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Foreground service that owns process liveness and network-driven page recovery. */
class KeepAliveService : Service() {

    companion object {
        const val CHANNEL_ID = "keepalive_service_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_RELOAD = "com.antigravity.remoteapp.action.RELOAD"
        const val ACTION_STOP = "com.antigravity.remoteapp.action.STOP"
        const val ACTION_WARM_HOLD = "com.antigravity.remoteapp.action.WARM_HOLD"
        const val ACTION_WARM_CANCEL = "com.antigravity.remoteapp.action.WARM_CANCEL"
        const val EXTRA_BOOT_START = "com.antigravity.remoteapp.extra.BOOT_START"
        const val EXTRA_WARM_MS = "com.antigravity.remoteapp.extra.WARM_MS"
        const val DEFAULT_WARM_HOLD_MS = 10 * 60 * 1000L
        const val START_URL = "https://antigravity.google.com/remote"
        private const val TAG = "KeepAliveService"

        @Volatile
        var running = false
            private set

        @Volatile
        private var bootStartPending = false

        /** Starts a short foreground warm-hold window while coming back from background. */
        fun startWarmHold(context: Context, durationMs: Long = DEFAULT_WARM_HOLD_MS) {
            val app = context.applicationContext
            if (!AppPrefs.isWarmHoldEnabled(app)) return
            try {
                val intent = Intent(app, KeepAliveService::class.java)
                    .setAction(ACTION_WARM_HOLD)
                    .putExtra(EXTRA_WARM_MS, durationMs)
                ContextCompat.startForegroundService(app, intent)
            } catch (e: Exception) {
                Log.d(TAG, "startWarmHold skipped: ${e.javaClass.simpleName}")
                WebViewHolder.setRendererIdle()
            }
        }

        /** Cancels a pending warm-hold timeout (and stops warm-only service if applicable). */
        fun cancelWarmHold(context: Context) {
            if (!running) return
            try {
                val app = context.applicationContext
                app.startService(
                    Intent(app, KeepAliveService::class.java).setAction(ACTION_WARM_CANCEL)
                )
            } catch (e: Exception) {
                Log.d(TAG, "cancelWarmHold skipped: ${e.javaClass.simpleName}")
            }
        }

        /** Marks the next service creation as originating from BOOT_COMPLETED. */
        fun markBootStart() {
            bootStartPending = true
        }

        /** Clears a pending boot-start marker if startForegroundService could not be issued. */
        fun clearBootStart() {
            bootStartPending = false
        }

        /** Creates the low-importance, badge-less keepalive channel (idempotent, API 26+). */
        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL_ID) != null) return
            val channel = NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = context.getString(R.string.notification_channel_desc)
                setShowBadge(false)
            }
            manager.createNotificationChannel(channel)
        }
    }

    @Volatile
    private var isRunning = false
    private var monitor: NetworkMonitor? = null
    private var useSpecialUseType = false
    private val handler = Handler(Looper.getMainLooper())
    private var warmTimeout: Runnable? = null
    private var warmOnly = false
    private var regularStarted = false

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        running = true
        useSpecialUseType = Build.VERSION.SDK_INT >= 35 && bootStartPending
        Log.d(TAG, "onCreate bootStartPending=$bootStartPending useSpecialUseType=$useSpecialUseType")
        bootStartPending = false
        WebViewHolder.init(applicationContext)
        ensureNotificationChannel(this)
        startForegroundNow()
        ensureMonitorStarted()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val bootExtra = intent?.getBooleanExtra(EXTRA_BOOT_START, false) == true
        Log.d(TAG, "onStartCommand action=${intent?.action} bootExtra=$bootExtra useSpecialUseType=$useSpecialUseType")
        if (Build.VERSION.SDK_INT >= 35 && bootExtra) {
            useSpecialUseType = true
        }
        // Always-on (non warm-only) starts use specialUse on API 34+: dataSync is capped at
        // 6h/24h on Android 15 and the system would time the service out.
        if (Build.VERSION.SDK_INT >= 34 && intent?.action != ACTION_WARM_HOLD &&
            intent?.action != ACTION_WARM_CANCEL && intent?.action != ACTION_STOP) {
            useSpecialUseType = true
        }
        when (intent?.action) {
            ACTION_WARM_HOLD -> {
                if (!regularStarted) warmOnly = true
                startForegroundNow()
                val durationMs = intent.getLongExtra(EXTRA_WARM_MS, DEFAULT_WARM_HOLD_MS)
                    .coerceIn(5_000L, 60 * 60 * 1000L)
                scheduleWarmTimeout(durationMs)
                return START_STICKY
            }

            ACTION_WARM_CANCEL -> {
                cancelWarmTimeout()
                // Resuming the Activity cancels the warm window; keep the renderer important
                // while the Activity is in the foreground instead of downgrading it.
                if (warmOnly) stopWarmService(degradeRenderer = !MainActivity.isForeground)
                return START_STICKY
            }

            ACTION_RELOAD -> {
                regularStarted = true
                warmOnly = false
                cancelWarmTimeout()
                WebViewHolder.reloadOrLoad(START_URL)
                return START_STICKY
            }

            ACTION_STOP -> {
                cancelWarmTimeout()
                isRunning = false
                running = false
                monitor?.stop()
                monitor = null
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
        }
        regularStarted = true
        warmOnly = false
        cancelWarmTimeout()
        startForegroundNow()
        ensureMonitorStarted()
        return START_STICKY
    }

    private fun scheduleWarmTimeout(durationMs: Long) {
        cancelWarmTimeout()
        val runnable = Runnable {
            warmTimeout = null
            try {
                if (MainActivity.isForeground) {
                    scheduleWarmTimeout(durationMs)
                } else {
                    Log.i(TAG, "Warm hold expired after ${durationMs}ms -> releasing renderer/service")
                    stopWarmService()
                }
            } catch (e: Exception) {
                Log.d(TAG, "warm timeout error: ${e.javaClass.simpleName}")
            }
        }
        warmTimeout = runnable
        handler.postDelayed(runnable, durationMs)
    }

    private fun cancelWarmTimeout() {
        warmTimeout?.let { handler.removeCallbacks(it) }
        warmTimeout = null
    }

    private fun stopWarmService(degradeRenderer: Boolean = true) {
        cancelWarmTimeout()
        if (degradeRenderer && (AppPrefs.isLightweight(this) || warmOnly)) {
            WebViewHolder.setRendererIdle()
        } else if (!degradeRenderer) {
            WebViewHolder.setRendererImportant()
        }
        if (warmOnly) {
            isRunning = false
            running = false
            monitor?.stop()
            monitor = null
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    override fun onDestroy() {
        cancelWarmTimeout()
        isRunning = false
        running = false
        monitor?.stop()
        monitor = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Android 15+: called when a time-limited FGS type (dataSync) hits its daily cap. The
     * service must stop within seconds or the system throws a fatal exception.
     */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "FGS timeout type=$fgsType -> stopping gracefully")
        shutdown()
    }

    override fun onTimeout(startId: Int) {
        Log.w(TAG, "FGS timeout -> stopping gracefully")
        shutdown()
    }

    private fun shutdown() {
        cancelWarmTimeout()
        isRunning = false
        running = false
        monitor?.stop()
        monitor = null
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
        }
        WebViewHolder.setRendererIdle()
        stopSelf()
    }

    private fun startForegroundNow() {
        val foregroundType = if (useSpecialUseType) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        }
        Log.d(TAG, "startForeground type=$foregroundType")
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION_ID,
                buildNotification(),
                foregroundType
            )
        } catch (e: Exception) {
            // e.g. ForegroundServiceStartNotAllowedException (Android 12+ background start).
            // Swallowing it after startForegroundService() would crash the app a few seconds
            // later ("did not then call startForeground"), so stop cleanly instead.
            Log.e(TAG, "startForeground failed -> stopping service", e)
            shutdown()
        }
    }

    private fun ensureMonitorStarted() {
        // Recovery (soft reconnect first, reload only in background with cooldown) is owned by
        // the process-wide ConnectionSupervisor; this monitor only triggers the first load.
        ConnectionSupervisor.start(applicationContext)
        if (monitor != null) return
        val networkMonitor = NetworkMonitor(this) { isRecovery ->
            if (isRunning && !isRecovery) {
                WebViewHolder.loadInitialIfNeeded(START_URL)
            }
        }
        monitor = networkMonitor
        networkMonitor.start()
    }

    private fun buildNotification(): Notification {
        val contentIntent = PendingIntentCompat.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        )
        val reloadIntent = servicePendingIntent(ACTION_RELOAD, 1)
        val stopIntent = servicePendingIntent(ACTION_STOP, 2)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setContentIntent(contentIntent)
            .addAction(R.drawable.ic_notification, getString(R.string.action_reload), reloadIntent)
            .addAction(R.drawable.ic_notification, getString(R.string.action_stop), stopIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun servicePendingIntent(action: String, requestCode: Int): PendingIntent {
        val intent = Intent(this, KeepAliveService::class.java).setAction(action)
        return PendingIntentCompat.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT,
            false
        ) ?: PendingIntent.getService(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
