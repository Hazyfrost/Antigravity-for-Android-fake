package com.antigravity.remoteapp

import android.content.Context
import android.view.ViewGroup

/** Degraded native Settings list used only when the official Settings page cannot be opened. */
class SettingsFallbackView(context: Context) : ShellSubPageView(context, R.string.settings_title) {

    var onOpenConnection: (() -> Unit)? = null
    var onOpenNotifications: (() -> Unit)? = null
    var onRetryOfficial: (() -> Unit)? = null

    private val hint = context.shellText(
        context.getString(R.string.settings_fallback_hint),
        palette.textSecondary,
        13f,
        maxLines = 3
    ).apply {
        setPadding(context.shellDp(20), context.shellDp(8), context.shellDp(20), context.shellDp(14))
        setLineSpacing(context.shellSp(2f), 1f)
    }
    private val connectionRow = ShellRowView(context, palette, R.drawable.ic_link, context.getString(R.string.settings_connection), context.getString(R.string.settings_connection_desc))
    private val notificationsRow = ShellRowView(context, palette, R.drawable.ic_notifications, context.getString(R.string.settings_notifications), context.getString(R.string.settings_notifications_desc))
    private val retryRow = ShellRowView(context, palette, R.drawable.ic_refresh, context.getString(R.string.settings_open_official))

    init {
        connectionRow.setOnClickListener { onOpenConnection?.invoke() }
        notificationsRow.setOnClickListener { onOpenNotifications?.invoke() }
        retryRow.setOnClickListener { onRetryOfficial?.invoke() }
        contentContainer.addView(hint, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentContainer.addView(connectionRow)
        addDivider()
        contentContainer.addView(notificationsRow)
        addDivider()
        contentContainer.addView(retryRow)
        applyPalette()
    }

    override fun applyPalette() {
        super.applyPalette()
        hint.setTextColor(palette.textSecondary)
        listOf(connectionRow, notificationsRow, retryRow).forEach { it.applyPalette(palette) }
    }
}
