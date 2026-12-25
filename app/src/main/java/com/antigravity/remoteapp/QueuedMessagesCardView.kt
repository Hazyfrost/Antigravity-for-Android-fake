package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * Native card listing messages queued for the current conversation.
 * Mirrors the web UI "Queued Messages · N" card: collapsible header, scrollable
 * rows, and per-row Send now / Edit / Delete actions.
 */
internal class QueuedMessagesCardView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onInterruptSend(id: String)
        fun onEdit(id: String)
        fun onDelete(id: String)
    }

    var listener: Listener? = null

    private var collapsed = false
    private var isDark = false

    private val headerRow = LinearLayout(context)
    private val chevronView = TextView(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val scroll = ScrollView(context)
    private val listContainer = LinearLayout(context)

    init {
        orientation = VERTICAL
        val padH = dp(12f)
        val padV = dp(6f)
        setPadding(padH, padV, padH, padV)
        elevation = dp(4f).toFloat()
        clipToOutline = true
        buildHeader()
        buildListArea()
        applyTheme()
    }

    // ---------------------------------------------------------------- header

    private fun buildHeader() {
        headerRow.orientation = HORIZONTAL
        headerRow.gravity = Gravity.CENTER_VERTICAL
        headerRow.isClickable = true
        headerRow.isFocusable = true
        headerRow.setOnClickListener { toggleCollapsed() }

        chevronView.text = if (collapsed) "▸" else "▾"
        chevronView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        chevronView.gravity = Gravity.CENTER
        headerRow.addView(
            chevronView,
            LayoutParams(dp(18f), LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(2f) }
        )

        titleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        titleView.typeface = mediumTypeface()
        titleView.maxLines = 1
        titleView.ellipsize = TextUtils.TruncateAt.END
        headerRow.addView(
            titleView,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                marginEnd = dp(8f)
            }
        )

        subtitleView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        subtitleView.typeface = regularTypeface()
        subtitleView.maxLines = 1
        subtitleView.ellipsize = TextUtils.TruncateAt.END
        headerRow.addView(
            subtitleView,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        )

        addView(headerRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    private fun buildListArea() {
        scroll.isVerticalScrollBarEnabled = true
        scroll.isScrollbarFadingEnabled = false
        scroll.scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        scroll.clipToPadding = false

        listContainer.orientation = VERTICAL
        scroll.addView(
            listContainer,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        )
        addView(
            scroll,
            LayoutParams(LayoutParams.MATCH_PARENT, dp(168f)).apply { topMargin = dp(4f) }
        )
    }

    private fun toggleCollapsed() {
        collapsed = !collapsed
        chevronView.text = if (collapsed) "▸" else "▾"
        listContainerVisibility()
    }

    private fun listContainerVisibility() {
        val target = if (collapsed) GONE else VISIBLE
        scroll.visibility = target
    }

    // ---------------------------------------------------------------- render

    fun render(items: List<QueuedMessage>, isDark: Boolean) {
        this.isDark = isDark
        applyTheme()

        val count = items.size
        titleView.text = "Queued Messages · $count"
        subtitleView.text = "Sends after agent finishes working"

        listContainer.removeAllViews()
        if (count == 0) {
            visibility = GONE
            listContainerVisibility()
            return
        }

        visibility = VISIBLE
        items.forEach { item -> listContainer.addView(buildRow(item)) }
        listContainerVisibility()

        val contentHeight = dp(48f) * count + dp(8f)
        scroll.layoutParams = scroll.layoutParams.apply {
            height = minOf(dp(168f), contentHeight)
        }
    }

    private fun buildRow(item: QueuedMessage): View {
        val row = LinearLayout(context)
        row.orientation = HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.minimumHeight = dp(48f)
        row.setPadding(dp(4f), dp(2f), dp(4f), dp(2f))

        val busy = item.state == QueueItemState.INTERRUPTING || item.state == QueueItemState.SENDING

        val summary = TextView(context)
        summary.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        summary.typeface = regularTypeface()
        summary.maxLines = 1
        summary.ellipsize = TextUtils.TruncateAt.END
        summary.setTextColor(if (isDark) 0xFFE8EAED.toInt() else 0xFF1F1F1F.toInt())
        val prefix = when (item.state) {
            QueueItemState.INTERRUPTING -> "Interrupting… "
            QueueItemState.SENDING -> "Sending… "
            else -> ""
        }
        summary.text = prefix + item.summary(90)
        row.addView(
            summary,
            LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            }
        )

        val tint = if (isDark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
        row.addView(
            buildIconButton(R.drawable.ic_chevron_right, "›", "Send now", tint, busy) {
                listener?.onInterruptSend(item.id)
            }
        )
        row.addView(
            buildIconButton(R.drawable.ic_edit, "✎", "Edit", tint, busy) {
                listener?.onEdit(item.id)
            }
        )
        row.addView(
            buildIconButton(R.drawable.ic_close, "✕", "Delete", tint, busy) {
                listener?.onDelete(item.id)
            }
        )

        if (busy) row.alpha = 0.55f
        return row
    }

    /**
     * 36dp touch target holding a tinted icon; falls back to a plain glyph when
     * the vector drawable cannot be resolved.
     */
    private fun buildIconButton(
        drawableRes: Int,
        fallbackGlyph: String,
        description: String,
        tint: Int,
        disabled: Boolean,
        onClick: () -> Unit
    ): View {
        val box = FrameLayout(context)
        box.layoutParams = LayoutParams(dp(36f), dp(36f))
        box.isClickable = true
        box.isFocusable = true
        box.contentDescription = description
        box.isEnabled = !disabled
        box.alpha = if (disabled) 0.55f else 1f
        box.setOnClickListener { if (!disabled) onClick() }

        val icon = ImageView(context)
        icon.layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER)
        icon.contentDescription = description
        icon.scaleType = ImageView.ScaleType.FIT_CENTER
        var loaded = false
        try {
            icon.setImageResource(drawableRes)
            loaded = true
        } catch (_: Throwable) {
            loaded = false
        }
        if (loaded) {
            try {
                icon.imageTintList = ColorStateList.valueOf(tint)
            } catch (_: Throwable) {
                // Older platforms may not support tinting; keep the raw drawable.
            }
            box.addView(icon)
        } else {
            val glyph = TextView(context)
            glyph.layoutParams = FrameLayout.LayoutParams(dp(22f), dp(22f), Gravity.CENTER)
            glyph.text = fallbackGlyph
            glyph.gravity = Gravity.CENTER
            glyph.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            glyph.setTextColor(tint)
            box.addView(glyph)
        }
        return box
    }

    // ----------------------------------------------------------------- theme

    private fun applyTheme() {
        val bg = if (isDark) 0xFF202124.toInt() else 0xFFFFFFFF.toInt()
        val stroke = if (isDark) 0xFF3C4043.toInt() else 0xFFE3E3E8.toInt()
        val titleColor = if (isDark) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
        val subColor = if (isDark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()

        val drawable = GradientDrawable()
        drawable.shape = GradientDrawable.RECTANGLE
        drawable.cornerRadius = dp(16f).toFloat()
        drawable.setColor(bg)
        drawable.setStroke(dp(1f), stroke)
        background = drawable
        clipToOutline = true

        chevronView.setTextColor(subColor)
        titleView.setTextColor(titleColor)
        subtitleView.setTextColor(subColor)
    }

    // ----------------------------------------------------------------- utils

    private fun dp(value: Float): Int =
        TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            value,
            resources.displayMetrics
        ).toInt()

    private fun mediumTypeface(): android.graphics.Typeface =
        try {
            ShellFonts.medium(context)
        } catch (_: Throwable) {
            android.graphics.Typeface.DEFAULT_BOLD
        }

    private fun regularTypeface(): android.graphics.Typeface =
        try {
            ShellFonts.regular(context)
        } catch (_: Throwable) {
            android.graphics.Typeface.DEFAULT
        }
}
