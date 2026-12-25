package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Color
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.app.AlertDialog
import org.json.JSONArray
import org.json.JSONObject

/** Native permission editor opened by the fixed top-bar shield button. */
internal object PermissionSettingsDialog {
    data class Callbacks(
        val currentPreset: () -> String,
        val onSelectPreset: (String) -> Unit,
        val loadInsights: ((String?) -> Unit) -> Unit
    )

    fun show(context: Context, palette: ShellPalette, cb: Callbacks) {
        var dialog: AlertDialog? = null
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.shellDp(18), context.shellDp(4), context.shellDp(18), context.shellDp(6))
        }

        fun addRow(title: String, subtitle: String, actionLabel: String, actionColor: Int, onAction: () -> Unit) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = shellRoundedBg(palette.background, context.shellDp(16).toFloat())
                setPadding(context.shellDp(14), context.shellDp(10), context.shellDp(10), context.shellDp(10))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.shellDp(8) }
            }
            val textCol = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            textCol.addView(TextView(context).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = ShellFonts.medium(context)
                includeFontPadding = false
            })
            textCol.addView(TextView(context).apply {
                text = subtitle
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
                setPadding(0, context.shellDp(3), 0, 0)
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(textCol)
            row.addView(TextView(context).apply {
                text = actionLabel
                setTextColor(actionColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                typeface = ShellFonts.medium(context)
                gravity = Gravity.CENTER
                setPadding(context.shellDp(12), context.shellDp(8), context.shellDp(12), context.shellDp(8))
                background = shellRippleBg(palette.surface, context.shellDp(99).toFloat(), palette.ripple)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    dialog?.dismiss()
                    onAction()
                }
            })
            body.addView(row)
        }

        val presetTitle = TextView(context).apply {
            text = "Agent permissions"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            typeface = ShellFonts.medium(context)
            setPadding(context.shellDp(4), context.shellDp(6), 0, context.shellDp(6))
        }
        body.addView(presetTitle)
        val current = cb.currentPreset().trim().lowercase()
        val presetRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val desc = mapOf(
            "local" to "Ask before sensitive actions",
            "auto" to "Balance speed and review",
            "turbo" to "Run all commands without restrictions"
        )
        for (preset in listOf("Local", "Auto", "Turbo")) {
            val selected = current == preset.lowercase()
            val chip = TextView(context).apply {
                text = preset
                setTextColor(if (selected) palette.accent else palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                typeface = if (selected) ShellFonts.medium(context) else ShellFonts.regular(context)
                gravity = Gravity.CENTER
                setPadding(context.shellDp(10), context.shellDp(9), context.shellDp(10), context.shellDp(9))
                background = shellRippleBg(
                    if (selected) palette.accentContainer else palette.background,
                    context.shellDp(99).toFloat(),
                    palette.ripple
                )
                contentDescription = "${preset}: ${desc[preset.lowercase()].orEmpty()}"
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.shellDp(6)
                }
                setOnClickListener {
                    dialog?.dismiss()
                    cb.onSelectPreset(preset)
                }
            }
            presetRow.addView(chip)
        }
        body.addView(presetRow)
        val insightsBox = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(insightsBox)
        insightsBox.addView(TextView(context).apply { text = "Loading session activity..."; setTextColor(palette.textSecondary); setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f) })
        cb.loadInsights { json -> insightsBox.post { renderInsights(context, palette, insightsBox, json) } }

        val scroll = ScrollView(context).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (context.resources.displayMetrics.heightPixels * 0.62f).toInt().coerceAtLeast(context.shellDp(260))
            )
            addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        dialog = ShellDialog.showCustom(
            context = context,
            palette = palette,
            title = "Agent permissions",
            content = scroll,
            positiveLabel = "Done",
            negativeLabel = null,
            onPositive = {}
        )
    }
}
