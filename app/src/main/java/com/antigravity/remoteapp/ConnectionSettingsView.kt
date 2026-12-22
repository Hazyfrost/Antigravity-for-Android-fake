package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.FrameLayout
import android.widget.Switch

/** Native Connection subpage opened from Settings; deliberately contains only the six core entries. */
class ConnectionSettingsView(context: Context) : ShellSubPageView(context, R.string.connection_title) {

    var onClearCache: (() -> Unit)? = null
    var onBridgeSettings: (() -> Unit)? = null
    var onRotatePairingQr: (() -> Unit)? = null
    var onDiagnostics: (() -> Unit)? = null
    var onPcStatus: (() -> Unit)? = null
    var onToggleLightweight: ((Boolean) -> Unit)? = null
    var onKeepAlivePermissions: (() -> Unit)? = null

    private val clearCacheRow = ShellRowView(context, palette, R.drawable.ic_refresh, context.getString(R.string.connection_clear_cache), context.getString(R.string.connection_clear_cache_desc))
    private val bridgeRow = ShellRowView(context, palette, R.drawable.ic_link, context.getString(R.string.connection_bridge), context.getString(R.string.connection_bridge_desc))
    private val rotateQrRow = ShellRowView(context, palette, R.drawable.ic_qr_scan, "Refresh pairing QR", "Invalidate old QR code and generate a fresh one")
    private val diagnosticsRow = ShellRowView(context, palette, R.drawable.ic_diagnostics, context.getString(R.string.connection_diagnostics), context.getString(R.string.connection_diagnostics_desc))
    private val pcStatusRow = ShellRowView(context, palette, R.drawable.ic_monitor, context.getString(R.string.connection_pc_status), context.getString(R.string.connection_pc_status_desc))
    private val lightweightRow = ShellRowView(context, palette, R.drawable.ic_nav_automation, context.getString(R.string.connection_lightweight), context.getString(R.string.connection_lightweight_off_desc), showChevron = false)
    private val permissionsRow = ShellRowView(context, palette, R.drawable.ic_shield_check, context.getString(R.string.connection_keepalive_permissions), context.getString(R.string.connection_keepalive_permissions_desc))
    private val lightweightSwitch = Switch(context)
    private var suppressToggle = false

    init {
        lightweightSwitch.apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER_VERTICAL)
            isClickable = false
            isFocusable = false
            setPadding(context.shellDp(6), 0, context.shellDp(6), 0)
        }
        lightweightRow.trailingContainer.addView(lightweightSwitch)

        clearCacheRow.setOnClickListener { onClearCache?.invoke() }
        bridgeRow.setOnClickListener { onBridgeSettings?.invoke() }
        rotateQrRow.setOnClickListener { onRotatePairingQr?.invoke() }
        diagnosticsRow.setOnClickListener { onDiagnostics?.invoke() }
        pcStatusRow.setOnClickListener { onPcStatus?.invoke() }
        lightweightRow.setOnClickListener {
            val next = !lightweightSwitch.isChecked
            lightweightSwitch.isChecked = next
            if (!suppressToggle) onToggleLightweight?.invoke(next)
        }
        permissionsRow.setOnClickListener { onKeepAlivePermissions?.invoke() }

        val remoteCard = addCardSection("Remote bridge & status")
        remoteCard.addView(bridgeRow)
        addCardDivider(remoteCard)
        remoteCard.addView(rotateQrRow)
        addCardDivider(remoteCard)
        remoteCard.addView(pcStatusRow)
        addCardDivider(remoteCard)
        remoteCard.addView(diagnosticsRow)

        val keepAliveCard = addCardSection("Keep-alive & recovery")
        keepAliveCard.addView(lightweightRow)
        addCardDivider(keepAliveCard)
        keepAliveCard.addView(permissionsRow)
        addCardDivider(keepAliveCard)
        keepAliveCard.addView(clearCacheRow)
        applyPalette()
    }

    fun refreshState(lightweight: Boolean, batteryOptimizationIgnored: Boolean, notificationsAllowed: Boolean) {
        suppressToggle = true
        lightweightSwitch.isChecked = lightweight
        suppressToggle = false
        lightweightRow.updateSummary(context.getString(
            if (lightweight) R.string.connection_lightweight_on_desc else R.string.connection_lightweight_off_desc
        ))
        val batteryText = context.getString(
            if (batteryOptimizationIgnored) R.string.connection_permissions_battery_ok else R.string.connection_permissions_battery_needed
        )
        val notifyText = context.getString(
            if (notificationsAllowed) R.string.connection_permissions_notify_ok else R.string.connection_permissions_notify_needed
        )
        permissionsRow.updateSummary("$batteryText · $notifyText")
    }

    override fun applyPalette() {
        super.applyPalette()
        val list = ArrayList<ShellRowView>()
        list.add(clearCacheRow); list.add(bridgeRow); list.add(rotateQrRow); list.add(diagnosticsRow); list.add(pcStatusRow); list.add(lightweightRow); list.add(permissionsRow)
        list.forEach { it.applyPalette(palette) }
        val states = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, 0xFF9AA0A6.toInt()))
        val trackStates = ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(palette.accent, if (palette.dark) 0x4DFFFFFF else 0x33000000)
        )
        lightweightSwitch.thumbTintList = states
        lightweightSwitch.trackTintList = trackStates
    }
}
