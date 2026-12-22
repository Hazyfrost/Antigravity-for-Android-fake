package com.antigravity.remoteapp

import android.content.Context
import android.widget.LinearLayout

/**
 * 100% native Google/Gemini grouped-card Settings root page:
 * Darker soft backdrop (`palette.background`), small gray category headers above each
 * rounded white card (`Preferences`, `Agent`, `System`, `App`), leading icons,
 * right chevrons, and subtle dividers between items inside the same card.
 */
class SettingsRootView(context: Context) : ShellSubPageView(context, R.string.profile_settings) {

    var onOpenOfficialSection: ((String) -> Unit)? = null
    var onOpenConnection: (() -> Unit)? = null
    var onOpenNotifications: (() -> Unit)? = null
    var onOpenDataStorage: (() -> Unit)? = null

    private val rows = ArrayList<ShellRowView>()

    init {
        val prefCard = addCardSection("Preferences")
        addCardItem(prefCard, R.drawable.ic_settings, "General") { onOpenOfficialSection?.invoke("General") }
        addCardDivider(prefCard)
        addCardItem(prefCard, R.drawable.ic_palette, "Appearance") { onOpenOfficialSection?.invoke("Appearance") }
        addCardDivider(prefCard)
        addCardItem(prefCard, R.drawable.ic_mic, "Voice") { onOpenOfficialSection?.invoke("Voice") }
        addCardDivider(prefCard)
        addCardItem(prefCard, R.drawable.ic_keyboard, "Keyboard Shortcuts") { onOpenOfficialSection?.invoke("Keyboard Shortcuts") }

        val agentCard = addCardSection("Agent")
        addCardItem(agentCard, R.drawable.ic_upgrade, "Models & Usage") { onOpenOfficialSection?.invoke("Models & Usage") }
        addCardDivider(agentCard)
        addCardItem(agentCard, R.drawable.ic_shield_check, "Permissions") { onOpenOfficialSection?.invoke("Permissions") }

        val systemCard = addCardSection("System")
        addCardItem(systemCard, R.drawable.ic_monitor, "Environments") { onOpenOfficialSection?.invoke("Environments") }
        addCardDivider(systemCard)
        addCardItem(systemCard, R.drawable.ic_feedback, "Give Feedback") { onOpenOfficialSection?.invoke("Give Feedback") }

        val appCard = addCardSection("App")
        addCardItem(appCard, R.drawable.ic_link, "Connection") { onOpenConnection?.invoke() }
        addCardDivider(appCard)
        addCardItem(appCard, R.drawable.ic_notifications, "Notifications") { onOpenNotifications?.invoke() }
        addCardDivider(appCard)
        addCardItem(appCard, R.drawable.ic_storage, "Data & Storage") { onOpenDataStorage?.invoke() }

        applyPalette()
    }

    private fun addCardItem(card: LinearLayout, iconRes: Int, title: String, onClick: () -> Unit) {
        val row = ShellRowView(context, palette, iconRes, title, summary = null, showChevron = true)
        row.setOnClickListener { onClick() }
        rows.add(row)
        card.addView(row)
    }

    override fun applyPalette() {
        super.applyPalette()
        rows.forEach { it.applyPalette(palette) }
    }
}
