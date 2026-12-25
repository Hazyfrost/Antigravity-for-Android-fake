package com.antigravity.remoteapp

import android.app.TimePickerDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Switch
import android.widget.TextView
import com.antigravity.remoteapp.R
import java.util.Locale

/** Native Notifications subpage opened from Settings: permission + quiet hours. */
class NotificationSettingsView(context: Context) : ShellSubPageView(context, R.string.notifications_title) {

    var onRequestNotificationPermission: (() -> Unit)? = null
    private val appContext = context.applicationContext

    private val permissionRow = ShellRowView(context, palette, R.drawable.ic_notifications, context.getString(R.string.notifications_permission), context.getString(R.string.notifications_permission_denied))
    private val quietRow = ShellRowView(context, palette, R.drawable.ic_schedule, context.getString(R.string.notifications_quiet_hours), "", showChevron = false)
    private val quietSwitch = Switch(context)
    private val startRow = ShellRowView(context, palette, R.drawable.ic_schedule, context.getString(R.string.notifications_start_time), null, showChevron = false)
    private val endRow = ShellRowView(context, palette, R.drawable.ic_schedule, context.getString(R.string.notifications_end_time), null, showChevron = false)
    private val startValue = TextView(context)
    private val endValue = TextView(context)
    private val testChoiceRow = ShellRowView(
        context,
        palette,
        R.drawable.ic_notifications,
        "Test choice / approval sound",
        "Plays the attention chime when Antigravity needs your input",
        showChevron = false
    )
    private val testDoneRow = ShellRowView(
        context,
        palette,
        R.drawable.ic_notifications,
        "Test task complete sound",
        "Plays the completion chime when Antigravity finishes work",
        showChevron = false
    )
    private val hintView = TextView(context)
    private var suppressToggle = false

    init {
        quietSwitch.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
        quietSwitch.isClickable = false
        quietSwitch.isFocusable = false
        quietRow.trailingContainer.addView(quietSwitch)
        styleTimeValue(startValue).also { startRow.trailingContainer.addView(it) }
        styleTimeValue(endValue).also { endRow.trailingContainer.addView(it) }

        permissionRow.setOnClickListener { onRequestNotificationPermission?.invoke() }
        quietRow.setOnClickListener {
            val next = !quietSwitch.isChecked
            quietSwitch.isChecked = next
            if (!suppressToggle) setQuietEnabled(next)
        }
        startRow.setOnClickListener { pickTime(isStart = true) }
        endRow.setOnClickListener { pickTime(isStart = false) }
        testChoiceRow.setOnClickListener {
            if (!AlertNotificationManager.hasOfficialSound(appContext, "choice")) {
                android.widget.Toast.makeText(appContext, "未内置官方原版铃声，请先提供 Antigravity 原版音频文件", android.widget.Toast.LENGTH_LONG).show()
            }
            if (!AlertNotificationManager.sendTestAlert(appContext, "choice")) {
                onRequestNotificationPermission?.invoke()
            }
        }
        testDoneRow.setOnClickListener {
            if (!AlertNotificationManager.hasOfficialSound(appContext, "done")) {
                android.widget.Toast.makeText(appContext, "未内置官方原版铃声，请先提供 Antigravity 原版音频文件", android.widget.Toast.LENGTH_LONG).show()
            }
            if (!AlertNotificationManager.sendTestAlert(appContext, "done")) {
                onRequestNotificationPermission?.invoke()
            }
        }

        hintView.apply {
            text = context.getString(R.string.notifications_quiet_hint)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(context.shellDp(24), context.shellDp(14), context.shellDp(24), context.shellDp(16))
            setLineSpacing(context.shellSp(2f), 1f)
        }

        val permCard = addCardSection("Permission")
        permCard.addView(permissionRow)

        val quietCard = addCardSection("Quiet hours")
        quietCard.addView(quietRow)
        addCardDivider(quietCard)
        quietCard.addView(startRow)
        addCardDivider(quietCard)
        quietCard.addView(endRow)

        val soundCard = addCardSection("Notification sounds")
        soundCard.addView(testChoiceRow)
        addCardDivider(soundCard)
        soundCard.addView(testDoneRow)

        contentContainer.addView(hintView)
        refreshState(notificationsAllowed = false, batteryIgnored = true)
        refreshQuietHours()
        applyPalette()
    }

    private fun styleTimeValue(view: TextView): TextView = view.apply {
        setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        setPadding(context.shellDp(12), context.shellDp(6), context.shellDp(12), context.shellDp(6))
    }

    fun refreshState(notificationsAllowed: Boolean, batteryIgnored: Boolean) {
        permissionRow.updateSummary(context.getString(
            if (notificationsAllowed) R.string.notifications_permission_granted else R.string.notifications_permission_denied
        ))
    }

    fun refreshQuietHours() {
        val enabled = AppPrefs.isQuietEnabled(appContext)
        suppressToggle = true
        quietSwitch.isChecked = enabled
        suppressToggle = false
        val start = formatTime(AppPrefs.quietStartMinute(appContext))
        val end = formatTime(AppPrefs.quietEndMinute(appContext))
        quietRow.updateSummary(
            if (enabled) context.getString(R.string.notifications_quiet_on, start, end)
            else context.getString(R.string.notifications_quiet_off)
        )
        startValue.text = start
        endValue.text = end
    }

    private fun setQuietEnabled(enabled: Boolean) {
        AppPrefs.get(appContext).edit().putBoolean(AppPrefs.KEY_QUIET_ENABLED, enabled).apply()
        refreshQuietHours()
    }

    private fun pickTime(isStart: Boolean) {
        val initial = if (isStart) AppPrefs.quietStartMinute(appContext) else AppPrefs.quietEndMinute(appContext)
        val safe = ((initial % 1440) + 1440) % 1440
        TimePickerDialog(
            context,
            { _, hour, minute ->
                val key = if (isStart) AppPrefs.KEY_QUIET_START_MIN else AppPrefs.KEY_QUIET_END_MIN
                AppPrefs.get(appContext).edit().putInt(key, hour * 60 + minute).apply()
                refreshQuietHours()
            },
            safe / 60,
            safe % 60,
            true
        ).show()
    }

    private fun formatTime(totalMinutes: Int): String {
        val safe = ((totalMinutes % 1440) + 1440) % 1440
        return String.format(Locale.getDefault(), "%02d:%02d", safe / 60, safe % 60)
    }

    override fun applyPalette() {
        super.applyPalette()
        val states = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, 0xFF9AA0A6.toInt()))
        val trackStates = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, if (palette.dark) 0x4DFFFFFF else 0x33000000))
        quietSwitch.thumbTintList = states
        quietSwitch.trackTintList = trackStates
        listOf(permissionRow, quietRow, startRow, endRow, testChoiceRow, testDoneRow).forEach { it.applyPalette(palette) }
        startValue.setTextColor(palette.text)
        startValue.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(8).toFloat())
        endValue.setTextColor(palette.text)
        endValue.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(8).toFloat())
        hintView.setTextColor(palette.textSecondary)
    }
}
