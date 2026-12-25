package com.antigravity.remoteapp

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Smart alert notifications with:
 *  - loud vs silent channels driven by PC presence, quiet hours, session mute and loud cooldown
 *  - session grouping (stable notification id + group summary)
 *  - quick actions: open terminal (still biometric-gated), mute 15m, dismiss
 */
object AlertNotificationManager {

    const val CHANNEL_LOUD = "alert_loud_channel_v4"
    const val CHANNEL_SILENT = "alert_silent_channel_v4"
    const val CHANNEL_AGENT_CHOICE = "ag_agent_choice_v4"
    const val CHANNEL_AGENT_DONE = "ag_agent_done_v4"
    const val EXTRA_DEEP_LINK = "com.antigravity.remoteapp.extra.DEEP_LINK"
    const val EXTRA_SESSION_ID = "com.antigravity.remoteapp.extra.SESSION_ID"
    const val EXTRA_OPEN_TERMINAL = "com.antigravity.remoteapp.extra.OPEN_TERMINAL"
    const val GROUP_ALERTS = "com.antigravity.remoteapp.ALERTS"
    const val SUMMARY_NOTIF_ID = 1999
    private const val TAG = "AlertNotification"
    private const val LOUD_COOLDOWN_MS = 30_000L
    private const val ACTIVE_GROUP_WINDOW_MS = 10 * 60_000L
    private val CHOICE_VIBRATION = longArrayOf(0L, 180L, 110L, 260L)
    private val DONE_VIBRATION = longArrayOf(0L, 140L)

    private val idCounter = AtomicInteger(2000)
    private val channelLock = Any()
    private val stateLock = Any()
    private val lastLoudAlertAt = ConcurrentHashMap<String, Long>()
    private val activeGroups = ConcurrentHashMap<String, Long>()

    fun officialRawId(context: Context, kind: String): Int {
        val name = if (isChoiceEvent(kind)) "ag_sound_input" else "ag_sound_complete"
        return context.resources.getIdentifier(name, "raw", context.packageName)
    }

    fun hasOfficialSound(context: Context, kind: String): Boolean = officialRawId(context, kind) != 0

    fun soundUriForKind(context: Context, kind: String): Uri {
        val resId = officialRawId(context, kind)
        return if (resId != 0) {
            Uri.parse("android.resource://${context.packageName}/$resId")
        } else {
            Settings.System.DEFAULT_NOTIFICATION_URI
        }
    }

    private fun isChoiceEvent(eventType: String): Boolean {
        val e = eventType.trim().lowercase()
        return e.contains("choice") || e.contains("approval") || e.contains("confirm") ||
            e.contains("permission") || e.contains("question") || e.contains("input") ||
            e.contains("action_required")
    }

    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        synchronized(channelLock) {
            listOf(
                "ag_agent_choice", "ag_agent_done", "alert_loud_channel", "alert_silent_channel",
                "ag_agent_choice_v2", "ag_agent_done_v2", "alert_loud_channel_v2", "alert_silent_channel_v2",
                "ag_agent_choice_v3", "ag_agent_done_v3", "alert_loud_channel_v3", "alert_silent_channel_v3"
            )
                .forEach { legacyId ->
                    try {
                        manager.deleteNotificationChannel(legacyId)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to delete legacy channel $legacyId: ${e.message}")
                    }
                }
            if (manager.getNotificationChannel(CHANNEL_AGENT_CHOICE) == null) {
                val choice = NotificationChannel(
                    CHANNEL_AGENT_CHOICE,
                    "Agent needs your choice",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Plays a distinct attention chime when Antigravity requests approval or input."
                    setSound(soundUriForKind(context, "choice"), audioAttrs)
                    enableVibration(true)
                    vibrationPattern = CHOICE_VIBRATION
                    enableLights(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(true)
                }
                manager.createNotificationChannel(choice)
            }
            if (manager.getNotificationChannel(CHANNEL_AGENT_DONE) == null) {
                val done = NotificationChannel(
                    CHANNEL_AGENT_DONE,
                    "Agent finished task",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Plays a completion chime when Antigravity finishes a task."
                    setSound(soundUriForKind(context, "done"), audioAttrs)
                    enableVibration(true)
                    vibrationPattern = DONE_VIBRATION
                    enableLights(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(true)
                }
                manager.createNotificationChannel(done)
            }
            if (manager.getNotificationChannel(CHANNEL_LOUD) == null) {
                val loud = NotificationChannel(
                    CHANNEL_LOUD,
                    context.getString(R.string.alert_channel_loud_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.alert_channel_loud_desc)
                    setSound(soundUriForKind(context, "done"), audioAttrs)
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0L, 350L, 200L, 350L)
                    enableLights(true)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(true)
                }
                manager.createNotificationChannel(loud)
            }
            if (manager.getNotificationChannel(CHANNEL_SILENT) == null) {
                val silent = NotificationChannel(
                    CHANNEL_SILENT,
                    context.getString(R.string.alert_channel_silent_name),
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = context.getString(R.string.alert_channel_silent_desc)
                    setSound(null, null)
                    enableVibration(false)
                    enableLights(false)
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setShowBadge(true)
                }
                manager.createNotificationChannel(silent)
            }
        }
    }

    fun canPostNotifications(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            return ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    private var previewPlayer: MediaPlayer? = null

    fun playPreviewSound(context: Context, kind: String): Boolean {
        val app = context.applicationContext
        val resId = officialRawId(app, kind)
        if (resId == 0) {
            Log.w(TAG, "Official raw sound missing for kind=$kind; preview skipped")
            return false
        }
        try {
            previewPlayer?.let { prev ->
                try {
                    if (prev.isPlaying) prev.stop()
                    prev.release()
                } catch (_: Exception) {
                }
            }
            previewPlayer = null
            val afd = app.resources.openRawResourceFd(resId) ?: return false
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                afd.close()
                setOnCompletionListener { mp ->
                    try { mp.release() } catch (_: Exception) {}
                    if (previewPlayer === mp) previewPlayer = null
                }
                setOnErrorListener { mp, _, _ ->
                    try { mp.release() } catch (_: Exception) {}
                    if (previewPlayer === mp) previewPlayer = null
                    true
                }
                prepare()
                start()
            }
            previewPlayer = player
            return true
        } catch (e: Exception) {
            Log.w(TAG, "Preview sound playback failed: ${e.message}")
            return false
        }
    }

    internal fun extractFirstSentence(rawBody: String, title: String, maxChars: Int = 140): String {
        var text = rawBody.trim()
        while (text.startsWith("[")) {
            val end = text.indexOf(']')
            if (end < 0) break
            text = text.substring(end + 1).trimStart()
        }
        val cleanTitle = title.trim()
        if (cleanTitle.isNotEmpty() && text.startsWith(cleanTitle, ignoreCase = true)) {
            var rest = text.substring(cleanTitle.length).trimStart()
            while (rest.isNotEmpty() && rest[0] in listOf(':', '：', '-', '—', '–')) {
                rest = rest.substring(1).trimStart()
            }
            text = rest
        }
        val firstLine = text.substringBefore('\n')
        val collapsed = buildString {
            var lastWasSpace = false
            for (ch in firstLine) {
                if (ch.isWhitespace()) {
                    if (!lastWasSpace) {
                        append(' ')
                        lastWasSpace = true
                    }
                } else {
                    append(ch)
                    lastWasSpace = false
                }
            }
        }.trim()
        if (collapsed.isEmpty()) return ""
        var endIndex = collapsed.length
        for (i in collapsed.indices) {
            val ch = collapsed[i]
            if (ch == '。' || ch == '！' || ch == '？' || ch == '!' || ch == '?') {
                endIndex = i + 1
                break
            }
            if (ch == '.') {
                val prevDigit = i > 0 && collapsed[i - 1].isDigit()
                val nextIsBoundary = i + 1 == collapsed.length || collapsed[i + 1].isWhitespace()
                if (nextIsBoundary && !prevDigit) {
                    endIndex = i + 1
                    break
                }
            }
        }
        var result = collapsed.substring(0, endIndex).trim()
        if (result.length > maxChars) {
            result = result.take(maxChars).trimEnd() + "…"
        }
        return result
    }

    fun sendTestAlert(context: Context, kind: String): Boolean {
        val app = context.applicationContext
        ensureChannels(app)
        if (!canPostNotifications(app)) return false
        val isChoice = isChoiceEvent(kind)
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        val channelId = if (isChoice) CHANNEL_AGENT_CHOICE else CHANNEL_AGENT_DONE
        val title = if (isChoice) "Antigravity needs your input" else "Antigravity finished task"
        val body = if (isChoice) {
            "Test alert: agent is waiting for your choice or approval."
        } else {
            "Test alert: agent has completed the current task."
        }
        val summary = extractFirstSentence(body, title)
        val notifId = if (isChoice) 1991 else 1992
        val launch = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        val pi = PendingIntent.getActivity(
            app,
            notifId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setContentIntent(pi)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(0)
            .setOnlyAlertOnce(false)
            .setWhen(System.currentTimeMillis())
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            builder.setSound(soundUriForKind(app, kind))
            builder.setVibrate(if (isChoice) CHOICE_VIBRATION else DONE_VIBRATION)
        }
        return try {
            manager.notify(notifId, builder.build())
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Test alert denied: ${e.message}")
            false
        }
    }

    fun showAlert(
        context: Context,
        title: String,
        body: String,
        usingPc: Boolean,
        deepLink: String = "",
        sessionId: String = "",
        eventType: String = ""
    ): Boolean {
        val app = context.applicationContext
        ensureChannels(app)
        if (!canPostNotifications(app)) {
            Log.w(TAG, "Notification permission not granted; alert skipped")
            return false
        }
        val manager = app.getSystemService(NotificationManager::class.java) ?: return false
        val safeTitle = title.ifBlank { app.getString(R.string.alert_default_title) }
        val safeLink = deepLink.trim().takeIf { QrPayloadParser.isOfficialUrl(it) }.orEmpty()
        val sid = sessionId.trim()
        val groupKey = if (sid.isNotEmpty()) "s:$sid" else "general"
        val now = System.currentTimeMillis()

        var forceSilent = usingPc ||
            AppPrefs.isInQuietHours(app) ||
            AppPrefs.isSessionMuted(app, sid)
        if (!forceSilent) {
            synchronized(stateLock) {
                val last = lastLoudAlertAt[groupKey]
                if (last != null && now - last < LOUD_COOLDOWN_MS) {
                    forceSilent = true
                } else {
                    lastLoudAlertAt[groupKey] = now
                }
            }
        }
        val channelId = when {
            forceSilent -> CHANNEL_SILENT
            isChoiceEvent(eventType) -> CHANNEL_AGENT_CHOICE
            else -> CHANNEL_AGENT_DONE
        }
        val notifId = notificationIdForSession(sid)
        val summary = extractFirstSentence(body, safeTitle)

        val launch = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (safeLink.isNotBlank()) putExtra(EXTRA_DEEP_LINK, safeLink)
            if (sid.isNotBlank()) putExtra(EXTRA_SESSION_ID, sid)
        }
        val pendingIntent = PendingIntent.getActivity(
            app,
            notifId,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(app, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(safeTitle)
            .setContentText(summary)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summary))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .setGroup(GROUP_ALERTS)
            .setCategory(NotificationCompat.CATEGORY_MESSAGE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setDefaults(0)
            .setOnlyAlertOnce(false)
            .setWhen(now)
            .setShowWhen(true)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            if (forceSilent) {
                builder.setSound(null).setVibrate(null)
            } else {
                builder.setSound(soundUriForKind(app, eventType))
                builder.setVibrate(if (isChoiceEvent(eventType)) CHOICE_VIBRATION else DONE_VIBRATION)
            }
        }

        // Quick action 1: open terminal (goes through MainActivity biometric gate).
        val openTerminalIntent = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(EXTRA_OPEN_TERMINAL, true)
            if (safeLink.isNotBlank()) putExtra(EXTRA_DEEP_LINK, safeLink)
            if (sid.isNotBlank()) putExtra(EXTRA_SESSION_ID, sid)
        }
        val openTerminalPi = PendingIntent.getActivity(
            app,
            notifId + 1,
            openTerminalIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(R.drawable.ic_notification, app.getString(R.string.notif_action_open_terminal), openTerminalPi)

        // Quick action 2: mute session for 15 minutes.
        if (sid.isNotBlank()) {
            val muteIntent = Intent(app, NotificationActionReceiver::class.java).apply {
                action = NotificationActionReceiver.ACTION_MUTE_15M
                putExtra(NotificationActionReceiver.EXTRA_NOTIF_ID, notifId)
                putExtra(NotificationActionReceiver.EXTRA_SESSION_ID, sid)
            }
            val mutePi = PendingIntent.getBroadcast(
                app,
                notifId + 2,
                muteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(R.drawable.ic_notification, app.getString(R.string.notif_action_mute_15m), mutePi)
        }

        // Quick action 3: dismiss.
        val dismissIntent = Intent(app, NotificationActionReceiver::class.java).apply {
            action = NotificationActionReceiver.ACTION_DISMISS
            putExtra(NotificationActionReceiver.EXTRA_NOTIF_ID, notifId)
        }
        val dismissPi = PendingIntent.getBroadcast(
            app,
            notifId + 3,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        builder.addAction(R.drawable.ic_notification, app.getString(R.string.notif_action_dismiss), dismissPi)

        if (forceSilent) {
            builder.setSilent(true)
        }
        return try {
            synchronized(stateLock) {
                activeGroups[groupKey] = now
                val cutoff = now - ACTIVE_GROUP_WINDOW_MS
                activeGroups.entries.removeIf { it.value < cutoff }
            }
            manager.notify(notifId, builder.build())
            updateGroupSummary(app, manager, summary, safeLink)
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to post alert notification", e)
            false
        }
    }

    private fun updateGroupSummary(
        app: Context,
        manager: NotificationManager,
        summaryText: String,
        safeLink: String
    ) {
        val activeCount = synchronized(stateLock) { activeGroups.size }
        if (activeCount < 2) {
            try { manager.cancel(SUMMARY_NOTIF_ID) } catch (e: Exception) { /* noop */ }
            return
        }
        val launch = Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (safeLink.isNotBlank()) putExtra(EXTRA_DEEP_LINK, safeLink)
        }
        val pi = PendingIntent.getActivity(
            app,
            SUMMARY_NOTIF_ID,
            launch,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val summary = NotificationCompat.Builder(app, CHANNEL_SILENT)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(app.getString(R.string.notif_summary_title, activeCount))
            .setContentText(summaryText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(summaryText))
            .setContentIntent(pi)
            .setGroup(GROUP_ALERTS)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .build()
        try {
            manager.notify(SUMMARY_NOTIF_ID, summary)
        } catch (e: Exception) {
            Log.d(TAG, "summary notify failed: ${e.javaClass.simpleName}")
        }
    }

    fun notificationIdForSession(sessionId: String): Int {
        val sid = sessionId.trim()
        if (sid.isEmpty()) return nextNotificationId()
        val slot = (sid.hashCode() and 0x7fffffff) % 500_000
        return 3000 + slot
    }

    private fun nextNotificationId(): Int {
        val seq = idCounter.updateAndGet { prev -> if (prev >= 900_000) 2000 else prev + 1 }
        return seq
    }
}
