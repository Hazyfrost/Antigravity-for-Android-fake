package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.Toast

/**
 * Native Google/Gemini grouped-card Settings sub-pages matching ProfileView:
 * Soft darker backdrop, small gray category headers above rounded white cards,
 * leading icons, right chevrons / switches, and dividers inside each card.
 */
class SettingsDetailView(
    context: Context,
    private val section: String,
    private val callbacks: Callbacks
) : ShellSubPageView(context, section) {

    interface Callbacks {
        fun activeModelName(): String
        fun connectedUrl(): String
        fun isNotificationGranted(): Boolean
        fun onOpenNotificationSystemSettings()
        fun onOpenBatterySettings()
        fun onOpenUpgradePlans()
        fun onScanQr()
        fun onOpenTerminal()
        fun onThemeChanged(mode: String)
    }

    private val appContext = context.applicationContext
    private val prefs = AppPrefs.get(appContext)
    private val rows = ArrayList<ShellRowView>()
    private val switches = ArrayList<Switch>()
    private var currentCard: LinearLayout? = null

    init {
        when (section) {
            "General" -> buildGeneral()
            "Appearance" -> buildAppearance()
            "Voice" -> buildVoice()
            "Keyboard Shortcuts" -> buildKeyboardShortcuts()
            "Models & Usage" -> buildModelsUsage()
            "Permissions" -> buildPermissions()
            "Environments" -> buildEnvironments()
            "Give Feedback" -> buildFeedback()
            else -> buildGeneral()
        }
        applyPalette()
    }

    private fun startSection(title: String) {
        currentCard = addCardSection(title)
    }

    private fun appendRow(row: ShellRowView) {
        val card = currentCard ?: addCardSection(null).also { currentCard = it }
        if (card.childCount > 0) addCardDivider(card)
        rows.add(row)
        card.addView(row)
    }

    private fun buildGeneral() {
        startSection("Startup & Behavior")
        addPickerRow(
            iconRes = R.drawable.ic_nav_chat,
            title = "Default startup screen",
            prefKey = "pref_startup_screen",
            defaultValue = "New chat",
            options = arrayOf("New chat", "Conversations list")
        )
        addSwitchRow(
            iconRes = R.drawable.ic_refresh,
            title = "Auto-reconnect on launch",
            summary = "Restore your Antigravity session when opening the app",
            prefKey = "pref_auto_reconnect",
            defaultValue = true
        )
        addSwitchRow(
            iconRes = R.drawable.ic_schedule,
            title = "Keep session warm",
            summary = "Keep active conversations running smoothly in the background",
            prefKey = "pref_keep_session_warm",
            defaultValue = true
        )
        startSection("About")
        addInfoRow(R.drawable.ic_settings, "App version", "Antigravity ${appVersionLabel()}")
        addInfoRow(R.drawable.ic_monitor, "Platform", "Android native shell")
    }

    private fun buildAppearance() {
        startSection("Display")
        addPickerRow(
            iconRes = R.drawable.ic_palette,
            title = "Theme",
            prefKey = "pref_theme_override",
            defaultValue = "System default",
            options = arrayOf("System default", "Light", "Dark")
        ) { selected ->
            callbacks.onThemeChanged(selected)
        }
        addPickerRow(
            iconRes = R.drawable.ic_settings,
            title = "Message text size",
            prefKey = "pref_font_scale",
            defaultValue = "Standard",
            options = arrayOf("Compact", "Standard", "Large")
        )
        addSwitchRow(
            iconRes = R.drawable.ic_nav_automation,
            title = "Smooth page transitions",
            summary = "Use horizontal slide animations between tabs and settings",
            prefKey = "pref_smooth_transitions",
            defaultValue = true
        )
    }

    private fun buildVoice() {
        startSection("Voice Input")
        addPickerRow(
            iconRes = R.drawable.ic_mic,
            title = "Recognition language",
            prefKey = "pref_voice_lang",
            defaultValue = "Auto-detect",
            options = arrayOf("Auto-detect", "English (US)", "Chinese (Mandarin)", "Japanese")
        )
        addSwitchRow(
            iconRes = R.drawable.ic_nav_chat,
            title = "Auto-send after dictation",
            summary = "Automatically send transcribed text when you stop speaking",
            prefKey = "pref_voice_autosend",
            defaultValue = false
        )
        addSwitchRow(
            iconRes = R.drawable.ic_notifications,
            title = "Play sound on voice start",
            summary = "Short audio cue when microphone listening begins",
            prefKey = "pref_voice_cue",
            defaultValue = true
        )
    }

    private fun buildKeyboardShortcuts() {
        startSection("Touch & Gesture Controls")
        addInfoRow(R.drawable.ic_arrow_back, "Swipe right in chat", "Slide card away to return to Conversations")
        addInfoRow(R.drawable.ic_nav_chat, "Swipe left / right on tabs", "Switch between Conversations, Automations, Plugins, Profile")
        addInfoRow(R.drawable.ic_refresh, "Pull up at list bottom", "Elastic bounce to load older conversations")
        addInfoRow(R.drawable.ic_pin, "Long-press conversation", "Rename, Pin, Mark as unread, Fork, Archive, or Delete")
        startSection("External Keyboard")
        addInfoRow(R.drawable.ic_keyboard, "Enter", "Send message")
        addInfoRow(R.drawable.ic_keyboard, "Shift + Enter", "Insert a new line")
        addInfoRow(R.drawable.ic_keyboard, "Escape", "Go back or close current sheet")
    }

    private fun buildModelsUsage() {
        startSection("Active Model")
        val model = callbacks.activeModelName().ifBlank { "Auto (synced from PC)" }
        addInfoRow(R.drawable.ic_upgrade, "Current model", model)
        addPickerRow(
            iconRes = R.drawable.ic_nav_automation,
            title = "Default thinking effort",
            prefKey = "pref_default_thinking",
            defaultValue = "Synced with PC",
            options = arrayOf("Synced with PC", "Low", "Medium", "High")
        )
        startSection("Plan & Quota")
        addActionRow(
            iconRes = R.drawable.ic_upgrade,
            title = "Manage Google AI plan",
            summary = "View usage limits or upgrade your Google One AI subscription"
        ) {
            callbacks.onOpenUpgradePlans()
        }
    }

    private fun buildPermissions() {
        startSection("Agent Execution")
        addPickerRow(
            iconRes = R.drawable.ic_shield_check,
            title = "Command approval policy",
            prefKey = "pref_agent_approval",
            defaultValue = "Synced with PC",
            options = arrayOf("Synced with PC", "Always ask", "Auto-approve safe reads")
        )
        startSection("Android App Permissions")
        addActionRow(
            iconRes = R.drawable.ic_notifications,
            title = "Notifications",
            summary = if (callbacks.isNotificationGranted()) "Allowed — tap to manage system channels" else "Disabled — tap to enable in system settings"
        ) {
            callbacks.onOpenNotificationSystemSettings()
        }
        addActionRow(
            iconRes = R.drawable.ic_schedule,
            title = "Background battery access",
            summary = "Keep remote connection & agent alerts alive while screen is off"
        ) {
            callbacks.onOpenBatterySettings()
        }
    }

    private fun buildEnvironments() {
        startSection("Connected Workstation")
        val url = callbacks.connectedUrl().ifBlank { KeepAliveService.START_URL }
        addInfoRow(R.drawable.ic_monitor, "Remote endpoint", url)
        startSection("Quick Actions")
        addActionRow(
            iconRes = R.drawable.ic_qr_scan,
            title = "Scan PC QR code",
            summary = "Pair or switch to a desktop Antigravity Remote Control session"
        ) {
            callbacks.onScanQr()
        }
        addActionRow(
            iconRes = R.drawable.ic_nav_terminal,
            title = "Open remote terminal",
            summary = "Launch interactive terminal session on your paired PC"
        ) {
            callbacks.onOpenTerminal()
        }
    }

    private fun buildFeedback() {
        startSection("Send Feedback")
        addActionRow(
            iconRes = R.drawable.ic_feedback,
            title = "Write feedback note",
            summary = "Share a bug report or feature request"
        ) {
            ShellDialog.showInput(
                context = context,
                palette = palette,
                title = "Give Feedback",
                hint = "Describe what happened or what you'd like improved...",
                minLines = 3,
                positiveLabel = "Submit"
            ) {
                Toast.makeText(context, "Thank you for your feedback!", Toast.LENGTH_SHORT).show()
            }
        }
        addActionRow(
            iconRes = R.drawable.ic_diagnostics,
            title = "Copy diagnostic info",
            summary = "Copy app version and connection endpoint to clipboard"
        ) {
            val diag = "Antigravity Android ${appVersionLabel()}\nEndpoint: ${callbacks.connectedUrl()}"
            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            cm?.setPrimaryClip(ClipData.newPlainText("Antigravity Diagnostics", diag))
            Toast.makeText(context, "Diagnostic info copied", Toast.LENGTH_SHORT).show()
        }
    }

    private fun appVersionLabel(): String {
        return try {
            val info = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
            "v${info.versionName ?: "1.3.0"}"
        } catch (_: Exception) {
            "v1.3.0"
        }
    }

    private fun addInfoRow(iconRes: Int, title: String, value: String) {
        val row = ShellRowView(context, palette, iconRes, title, summary = value, showChevron = false)
        row.isClickable = false
        row.isFocusable = false
        appendRow(row)
    }

    private fun addActionRow(iconRes: Int, title: String, summary: String, onClick: () -> Unit) {
        val row = ShellRowView(context, palette, iconRes, title, summary = summary, showChevron = true)
        row.setOnClickListener { onClick() }
        appendRow(row)
    }

    private fun addPickerRow(
        iconRes: Int,
        title: String,
        prefKey: String,
        defaultValue: String,
        options: Array<String>,
        onSelected: ((String) -> Unit)? = null
    ) {
        val current = prefs.getString(prefKey, defaultValue) ?: defaultValue
        val row = ShellRowView(context, palette, iconRes, title, summary = current, showChevron = true)
        row.setOnClickListener {
            val active = prefs.getString(prefKey, defaultValue) ?: defaultValue
            val checked = options.indexOf(active).coerceAtLeast(0)
            ShellDialog.showSingleChoice(
                context = context,
                palette = palette,
                title = title,
                options = options,
                selectedIndex = checked
            ) { which ->
                val picked = options[which]
                prefs.edit().putString(prefKey, picked).apply()
                row.updateSummary(picked)
                onSelected?.invoke(picked)
            }
        }
        appendRow(row)
    }

    private fun addSwitchRow(iconRes: Int, title: String, summary: String, prefKey: String, defaultValue: Boolean) {
        val row = ShellRowView(context, palette, iconRes, title, summary = summary, showChevron = false)
        val sw = Switch(context).apply {
            isChecked = prefs.getBoolean(prefKey, defaultValue)
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL
            )
        }
        switches.add(sw)
        row.trailingContainer.addView(sw)
        row.setOnClickListener {
            val next = !sw.isChecked
            sw.isChecked = next
            prefs.edit().putBoolean(prefKey, next).apply()
        }
        appendRow(row)
    }

    override fun applyPalette() {
        super.applyPalette()
        rows.forEach { it.applyPalette(palette) }
        val thumb = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, 0xFF9AA0A6.toInt()))
        val track = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, if (palette.dark) 0x4DFFFFFF else 0x33000000))
        switches.forEach {
            it.thumbTintList = thumb
            it.trackTintList = track
        }
    }
}
