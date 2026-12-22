package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView

/**
 * Native read-only preview shown for the first ~150-300ms of a cold start while the real
 * official WebView loads in the background. Always dismissible; never blocks OAuth pages.
 */
class SnapshotOverlayView(
    context: Context,
    private val snapshot: ChatSnapshot,
    dark: Boolean,
    private val offlineMode: Boolean = false,
    private val onQueueMessage: (() -> Unit)? = null,
    private val onSkip: () -> Unit
) : LinearLayout(context) {

    constructor(
        context: Context,
        snapshot: ChatSnapshot,
        dark: Boolean,
        onSkip: () -> Unit
    ) : this(context, snapshot, dark, false, null, onSkip)

    private val bg = if (dark) 0xFF0D1117.toInt() else 0xFFF6F8FA.toInt()
    private val fg = if (dark) 0xFFE6EDF3.toInt() else 0xFF1F2328.toInt()
    private val muted = if (dark) 0xFF8B949E.toInt() else 0xFF57606A.toInt()
    private val barBg = if (dark) 0xFF161B22.toInt() else 0xFFFFFFFF.toInt()
    private val accent = 0xFF1A73E8.toInt()

    init {
        orientation = VERTICAL
        setBackgroundColor(bg)
        isClickable = true
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

    private fun build() {
        removeAllViews()
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(barBg)
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        val status = TextView(context).apply {
            text = if (offlineMode) "Offline cached view" else context.getString(R.string.snapshot_syncing)
            setTextColor(muted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val skip = TextView(context).apply {
            text = if (offlineMode) "Close" else context.getString(R.string.snapshot_skip)
            setTextColor(if (offlineMode) fg else accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            isClickable = true
            setOnClickListener { onSkip() }
        }
        top.addView(status)
        top.addView(skip)
        addView(top, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        if (!offlineMode) {
            val progress = ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal).apply {
                isIndeterminate = true
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3))
            }
            addView(progress)
        }

        val scroll = ScrollView(context).apply {
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply {
                weight = 1f
            }
            isFillViewport = true
        }
        val body = TextView(context).apply {
            setTextColor(fg)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.15f)
            setPadding(dp(14), dp(12), dp(14), dp(24))
            setTextIsSelectable(true)
            text = format(snapshot)
        }
        scroll.addView(body)
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0).apply { weight = 1f })
        if (offlineMode && onQueueMessage != null) {
            val queueBtn = TextView(context).apply {
                text = "Queue message (auto-send when PC is online)"
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = ShellFonts.medium(context)
                gravity = Gravity.CENTER
                setPadding(dp(18), dp(13), dp(18), dp(13))
                background = shellRoundedBg(barBg, dp(24).toFloat())
                isClickable = true
                isFocusable = true
                setOnClickListener { onQueueMessage.invoke() }
            }
            val bar = LinearLayout(context).apply {
                orientation = VERTICAL
                setPadding(dp(16), dp(8), dp(16), dp(14))
                addView(queueBtn, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            }
            addView(bar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun format(snapshot: ChatSnapshot): CharSequence {
        val sb = StringBuilder()
        if (snapshot.title.isNotBlank()) {
            sb.append(snapshot.title).append("\n\n")
        }
        for (m in snapshot.messages) {
            val who = if (m.role == "user") context.getString(R.string.snapshot_role_user)
            else context.getString(R.string.snapshot_role_assistant)
            sb.append(who).append('\n').append(m.text).append("\n\n")
        }
        return sb.toString().trimEnd()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (childCount == 0) build()
    }
}
