package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView

/**
 * Unified app-wide dialog system:
 *  - 24dp rounded surface card matching the main app palette
 *  - Same sans-serif / sans-serif-medium typography as the main UI
 *  - Monochrome neutral buttons (no accent colors) EXCEPT red for destructive actions
 *  - Dimmed backdrop behind every dialog
 */
object ShellDialog {

    fun dangerColor(palette: ShellPalette): Int =
        if (palette.dark) Color.parseColor("#F28B82") else Color.parseColor("#D93025")

    fun cardBgColor(palette: ShellPalette): Int =
        if (palette.dark) Color.parseColor("#282A2C") else Color.WHITE

    fun showConfirm(
        context: Context,
        palette: ShellPalette,
        title: String,
        message: String,
        positiveLabel: String = "OK",
        negativeLabel: String? = "Cancel",
        isDestructive: Boolean = false,
        onConfirm: (() -> Unit)? = null
    ): AlertDialog {
        val body = TextView(context).apply {
            text = message
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = ShellFonts.regular(context)
            setLineSpacing(context.shellSp(3f), 1f)
            setPadding(context.shellDp(24), context.shellDp(4), context.shellDp(24), context.shellDp(8))
        }
        return showCustom(
            context = context,
            palette = palette,
            title = title,
            content = body,
            positiveLabel = positiveLabel,
            negativeLabel = negativeLabel,
            isDestructive = isDestructive,
            onPositive = onConfirm
        )
    }

    fun showInput(
        context: Context,
        palette: ShellPalette,
        title: String,
        initialText: String = "",
        hint: String = "",
        minLines: Int = 1,
        positiveLabel: String = "Save",
        negativeLabel: String = "Cancel",
        onSubmit: (String) -> Unit
    ): AlertDialog {
        val wrap = FrameLayout(context).apply {
            setPadding(context.shellDp(22), context.shellDp(8), context.shellDp(22), context.shellDp(8))
        }
        val input = EditText(context).apply {
            setText(initialText)
            setSelection(text.length)
            this.hint = hint
            setTextColor(palette.text)
            setHintTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = ShellFonts.regular(context)
            if (minLines <= 1) {
                isSingleLine = true
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            } else {
                this.minLines = minLines
                gravity = Gravity.TOP or Gravity.START
            }
            background = shellRoundedBg(palette.surfaceAlt, context.shellDp(14).toFloat())
            setPadding(context.shellDp(14), context.shellDp(12), context.shellDp(14), context.shellDp(12))
        }
        wrap.addView(input, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        return showCustom(
            context = context,
            palette = palette,
            title = title,
            content = wrap,
            positiveLabel = positiveLabel,
            negativeLabel = negativeLabel,
            isDestructive = false,
            onPositive = { onSubmit(input.text?.toString().orEmpty()) }
        )
    }

    fun showSingleChoice(
        context: Context,
        palette: ShellPalette,
        title: String,
        options: Array<String>,
        selectedIndex: Int,
        onSelect: (Int) -> Unit
    ): AlertDialog {
        var dlgRef: AlertDialog? = null
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(4), 0, context.shellDp(4))
        }
        val radioTint = ColorStateList.valueOf(palette.text)
        options.forEachIndexed { idx, label ->
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.shellDp(52)
                setPadding(context.shellDp(20), context.shellDp(8), context.shellDp(22), context.shellDp(8))
                isClickable = true
                isFocusable = true
                background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                setOnClickListener {
                    dlgRef?.dismiss()
                    onSelect(idx)
                }
            }
            val rb = RadioButton(context).apply {
                isChecked = idx == selectedIndex
                isClickable = false
                isFocusable = false
                buttonTintList = radioTint
            }
            val tv = TextView(context).apply {
                text = label
                setTextColor(palette.text)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = ShellFonts.regular(context)
                setPadding(context.shellDp(10), 0, 0, 0)
            }
            row.addView(rb)
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(context).apply { addView(list) }
        val dlg = showCustom(
            context = context,
            palette = palette,
            title = title,
            content = scroll,
            positiveLabel = null,
            negativeLabel = "Cancel",
            isDestructive = false,
            onPositive = null
        )
        dlgRef = dlg
        return dlg
    }

    fun showMultiChoice(
        context: Context,
        palette: ShellPalette,
        title: String,
        options: Array<String>,
        checked: BooleanArray,
        positiveLabel: String = "Save",
        onSave: (BooleanArray) -> Unit
    ): AlertDialog {
        val state = checked.copyOf()
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(4), 0, context.shellDp(4))
        }
        val boxTint = ColorStateList.valueOf(palette.text)
        options.forEachIndexed { idx, label ->
            val cb = CheckBox(context).apply {
                isChecked = state.getOrElse(idx) { false }
                isClickable = false
                isFocusable = false
                buttonTintList = boxTint
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.shellDp(52)
                setPadding(context.shellDp(20), context.shellDp(8), context.shellDp(22), context.shellDp(8))
                isClickable = true
                isFocusable = true
                background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                setOnClickListener {
                    val next = !cb.isChecked
                    cb.isChecked = next
                    if (idx < state.size) state[idx] = next
                }
            }
            val tv = TextView(context).apply {
                text = label
                setTextColor(palette.text)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = ShellFonts.regular(context)
                setPadding(context.shellDp(10), 0, 0, 0)
            }
            row.addView(cb)
            row.addView(tv, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            list.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        val scroll = ScrollView(context).apply { addView(list) }
        return showCustom(
            context = context,
            palette = palette,
            title = title,
            content = scroll,
            positiveLabel = positiveLabel,
            negativeLabel = "Cancel",
            isDestructive = false,
            onPositive = { onSave(state) }
        )
    }

    fun showList(
        context: Context,
        palette: ShellPalette,
        title: String,
        items: Array<String>,
        closeLabel: String = "Close",
        onItemClick: ((Int) -> Unit)? = null
    ): AlertDialog {
        var dlgRef: AlertDialog? = null
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(4), 0, context.shellDp(4))
        }
        items.forEachIndexed { idx, item ->
            val tv = TextView(context).apply {
                text = item
                setTextColor(palette.text)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = ShellFonts.regular(context)
                setLineSpacing(context.shellSp(2f), 1f)
                setPadding(context.shellDp(24), context.shellDp(11), context.shellDp(24), context.shellDp(11))
                if (onItemClick != null) {
                    isClickable = true
                    isFocusable = true
                    background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                    setOnClickListener {
                        dlgRef?.dismiss()
                        onItemClick(idx)
                    }
                }
            }
            list.addView(tv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            if (idx < items.lastIndex) {
                val div = View(context).apply {
                    setBackgroundColor(palette.divider)
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                        marginStart = context.shellDp(24)
                        marginEnd = context.shellDp(24)
                    }
                }
                list.addView(div)
            }
        }
        val scroll = ScrollView(context).apply { addView(list) }
        val maxH = (context.resources.displayMetrics.heightPixels * 0.56f).toInt()
        val holder = FrameLayout(context).apply {
            addView(scroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        scroll.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        holder.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (scroll.height > maxH) {
                scroll.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxH)
            }
        }
        val dlg = showCustom(
            context = context,
            palette = palette,
            title = title,
            content = holder,
            positiveLabel = if (onItemClick == null) closeLabel else null,
            negativeLabel = if (onItemClick != null) "Cancel" else null,
            isDestructive = false,
            onPositive = null
        )
        dlgRef = dlg
        return dlg
    }

    fun showCustom(
        context: Context,
        palette: ShellPalette,
        title: String?,
        content: View,
        positiveLabel: String? = "OK",
        negativeLabel: String? = "Cancel",
        neutralLabel: String? = null,
        isDestructive: Boolean = false,
        onPositive: (() -> Unit)? = null,
        onNeutral: (() -> Unit)? = null
    ): AlertDialog {
        var dlgRef: AlertDialog? = null
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shellRoundedBg(cardBgColor(palette), context.shellDp(24).toFloat())
            clipToOutline = true
            setPadding(0, context.shellDp(20), 0, context.shellDp(14))
        }
        if (!title.isNullOrBlank()) {
            val titleTv = TextView(context).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 19f)
                typeface = ShellFonts.medium(context)
                setPadding(context.shellDp(24), 0, context.shellDp(24), context.shellDp(12))
                includeFontPadding = false
            }
            card.addView(titleTv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(content, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        if (positiveLabel != null || negativeLabel != null || neutralLabel != null) {
            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(context.shellDp(16), context.shellDp(14), context.shellDp(16), 0)
            }
            fun makeBtn(label: String, color: Int, bold: Boolean, onClick: () -> Unit): TextView = TextView(context).apply {
                text = label
                setTextColor(color)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = if (bold) ShellFonts.medium(context) else ShellFonts.regular(context)
                gravity = Gravity.CENTER
                minHeight = context.shellDp(42)
                setPadding(context.shellDp(16), context.shellDp(8), context.shellDp(16), context.shellDp(8))
                isClickable = true
                isFocusable = true
                background = shellRippleBg(Color.TRANSPARENT, context.shellDp(20).toFloat(), palette.ripple)
                setOnClickListener { onClick() }
            }
            if (neutralLabel != null) {
                val neutralBtn = makeBtn(neutralLabel, palette.textSecondary, bold = false) {
                    dlgRef?.dismiss()
                    onNeutral?.invoke()
                }
                btnRow.addView(neutralBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.shellDp(4)
                })
            }
            if (negativeLabel != null) {
                val negBtn = makeBtn(negativeLabel, palette.textSecondary, bold = false) {
                    dlgRef?.dismiss()
                }
                btnRow.addView(negBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.shellDp(4)
                })
            }
            if (positiveLabel != null) {
                val posColor = if (isDestructive) dangerColor(palette) else palette.text
                val posBtn = makeBtn(positiveLabel, posColor, bold = true) {
                    dlgRef?.dismiss()
                    onPositive?.invoke()
                }
                btnRow.addView(posBtn)
            }
            card.addView(btnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val dlg = AlertDialog.Builder(context)
            .setView(card)
            .create()
        dlgRef = dlg
        dlg.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        dlg.show()
        return dlg
    }

    /** Applies the exact same 24dp rounded card, neutral monochrome buttons, and dimmed backdrop to an existing AlertDialog. */
    fun styleAlertDialog(dialog: AlertDialog, palette: ShellPalette, isPositiveDestructive: Boolean = false) {
        styleDialogCommon(
            dialog.context,
            dialog.window,
            dialog.getButton(AlertDialog.BUTTON_POSITIVE),
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE),
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL),
            palette,
            isPositiveDestructive
        )
    }

    fun styleAlertDialog(dialog: androidx.appcompat.app.AlertDialog, palette: ShellPalette, isPositiveDestructive: Boolean = false) {
        styleDialogCommon(
            dialog.context,
            dialog.window,
            dialog.getButton(AlertDialog.BUTTON_POSITIVE),
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE),
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL),
            palette,
            isPositiveDestructive
        )
    }

    private fun styleDialogCommon(
        ctx: Context,
        window: android.view.Window?,
        posBtn: android.widget.Button?,
        negBtn: android.widget.Button?,
        neuBtn: android.widget.Button?,
        palette: ShellPalette,
        isPositiveDestructive: Boolean
    ) {
        window?.apply {
            setBackgroundDrawable(shellRoundedBg(cardBgColor(palette), ctx.shellDp(24).toFloat()))
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        posBtn?.apply {
            setTextColor(if (isPositiveDestructive) dangerColor(palette) else palette.text)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            isAllCaps = false
        }
        negBtn?.apply {
            setTextColor(palette.textSecondary)
            typeface = ShellFonts.regular(context)
            isAllCaps = false
        }
        neuBtn?.apply {
            setTextColor(palette.textSecondary)
            typeface = ShellFonts.regular(context)
            isAllCaps = false
        }
    }
}
