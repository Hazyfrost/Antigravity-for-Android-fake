package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

data class WebDialogCheckbox(val index: Int, val label: String, val checked: Boolean)
data class WebDialogOption(val index: Int, val label: String)
data class WebDialogAction(
    val index: Int,
    val label: String,
    val destructive: Boolean,
    val primary: Boolean
)

data class WebDialogModel(
    val id: String,
    val kind: String,
    val title: String,
    val body: String,
    val checkboxes: List<WebDialogCheckbox>,
    val options: List<WebDialogOption>,
    val hasWriteIn: Boolean,
    val actions: List<WebDialogAction>
)

internal object WebDialogBridgeParser {
    fun parse(rawJson: String?): WebDialogModel? {
        if (rawJson.isNullOrBlank()) return null
        val obj = runCatching { JSONObject(rawJson) }.getOrNull() ?: return null
        val id = obj.optString("id", "").trim()
        val kind = obj.optString("kind", "").trim()
        if (id.isEmpty() || kind.isEmpty()) return null
        val title = obj.optString("title", "").trim().ifEmpty { defaultTitleFor(kind) }
        val body = obj.optString("body", "").trim()

        val checkboxes = ArrayList<WebDialogCheckbox>()
        obj.optJSONArray("checkboxes")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                val lbl = c.optString("label", "").trim()
                if (lbl.isNotEmpty()) {
                    checkboxes.add(
                        WebDialogCheckbox(
                            index = c.optInt("index", i),
                            label = lbl,
                            checked = c.optBoolean("checked", false)
                        )
                    )
                }
            }
        }

        val options = ArrayList<WebDialogOption>()
        obj.optJSONArray("options")?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lbl = o.optString("label", "").trim()
                if (lbl.isNotEmpty()) {
                    options.add(WebDialogOption(index = o.optInt("index", i), label = lbl))
                }
            }
        }

        val actions = ArrayList<WebDialogAction>()
        obj.optJSONArray("actions")?.let { arr ->
            for (i in 0 until arr.length()) {
                val a = arr.optJSONObject(i) ?: continue
                val lbl = a.optString("label", "").trim()
                if (lbl.isNotEmpty()) {
                    actions.add(
                        WebDialogAction(
                            index = a.optInt("index", i),
                            label = lbl,
                            destructive = a.optBoolean("destructive", false),
                            primary = a.optBoolean("primary", false)
                        )
                    )
                }
            }
        }

        return buildModel(
            id = id,
            kind = kind,
            title = title,
            body = body,
            checkboxes = checkboxes,
            options = options,
            hasWriteIn = obj.optBoolean("hasWriteIn", false),
            actions = actions
        )
    }

    /** Pure-Kotlin validation & normalization (unit-testable without Android org.json stubs). */
    fun buildModel(
        id: String,
        kind: String,
        title: String = "",
        body: String = "",
        checkboxes: List<WebDialogCheckbox> = emptyList(),
        options: List<WebDialogOption> = emptyList(),
        hasWriteIn: Boolean = false,
        actions: List<WebDialogAction> = emptyList()
    ): WebDialogModel? {
        val cleanId = id.trim()
        val cleanKind = kind.trim()
        if (cleanId.isEmpty() || cleanKind.isEmpty()) return null
        val cleanCheckboxes = checkboxes.filter { it.label.trim().isNotEmpty() }
            .map { it.copy(label = it.label.trim()) }
        val cleanOptions = options.filter { it.label.trim().isNotEmpty() }
            .map { it.copy(label = it.label.trim()) }
        val cleanActions = actions.filter { it.label.trim().isNotEmpty() }
            .map { it.copy(label = it.label.trim()) }
        if (cleanKind == "ask_question" && cleanOptions.isEmpty() && !hasWriteIn) return null
        if (cleanKind != "ask_question" && cleanActions.isEmpty()) return null
        return WebDialogModel(
            id = cleanId,
            kind = cleanKind,
            title = title.trim().ifEmpty { defaultTitleFor(cleanKind) },
            body = body.trim(),
            checkboxes = cleanCheckboxes,
            options = cleanOptions,
            hasWriteIn = hasWriteIn,
            actions = cleanActions
        )
    }

    fun isWarnKind(kind: String): Boolean =
        kind == "approval" || kind == "workspace_trust" || kind == "plugin_confirm"

    fun parseClosedId(rawJson: String?): String {
        if (rawJson.isNullOrBlank()) return ""
        return runCatching { JSONObject(rawJson).optString("id", "").trim() }.getOrDefault("")
    }

    fun badgeLabelFor(kind: String): String = when (kind) {
        "approval" -> "Permission Required"
        "ask_question" -> "Agent Question"
        "revert" -> "Revert Message"
        "plugin_confirm" -> "Plugin Confirmation"
        "workspace_trust" -> "Workspace Security"
        "upload_limit" -> "Upload Limit"
        "update_confirm" -> "Update Confirmation"
        else -> "Confirmation"
    }

    private fun defaultTitleFor(kind: String): String = badgeLabelFor(kind)
}

/**
 * Renders web_dialog_bridge.js events using unified native ShellDialog cards and routes
 * selections / button clicks / dismissals back into the live WebView DOM.
 */
internal class WebDialogBridgeController(
    private val context: Context,
    private val evalJs: (String) -> Unit
) {
    private var currentDialog: AlertDialog? = null
    private var currentDialogId: String = ""
    private var handledProgrammatically = false

    fun showFromJson(rawJson: String) {
        val model = WebDialogBridgeParser.parse(rawJson) ?: return
        if (currentDialogId == model.id && currentDialog?.isShowing == true) return
        dismissInternal(notifyWeb = false)

        val palette = ShellPalette.of(false)
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(context.shellDp(24), 0, context.shellDp(24), context.shellDp(8))
        }

        // Category badge pill
        val badge = TextView(context).apply {
            text = WebDialogBridgeParser.badgeLabelFor(model.kind)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ShellFonts.medium(context)
            val isWarn = model.kind == "approval" || model.kind == "workspace_trust" || model.kind == "plugin_confirm"
            setTextColor(if (isWarn) Color.parseColor("#B06000") else Color.parseColor("#0B57D0"))
            background = shellRoundedBg(
                if (isWarn) Color.parseColor("#FEF7E0") else Color.parseColor("#E8F0FE"),
                context.shellDp(10).toFloat()
            )
            setPadding(context.shellDp(10), context.shellDp(4), context.shellDp(10), context.shellDp(4))
        }
        container.addView(
            badge,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.shellDp(10)
            }
        )

        if (model.body.isNotEmpty()) {
            val bodyTv = TextView(context).apply {
                text = model.body
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = ShellFonts.regular(context)
                setLineSpacing(0f, 1.25f)
            }
            container.addView(
                bodyTv,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.shellDp(12)
                }
            )
        }

        val checkboxViews = ArrayList<CheckBox>()
        for (cb in model.checkboxes) {
            val check = CheckBox(context).apply {
                text = cb.label
                isChecked = cb.checked
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = ShellFonts.regular(context)
                setPadding(context.shellDp(6), context.shellDp(6), 0, context.shellDp(6))
            }
            checkboxViews.add(check)
            container.addView(
                check,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = context.shellDp(6)
                }
            )
        }

        var writeInEdit: EditText? = null
        if (model.kind == "ask_question") {
            for (opt in model.options) {
                val optRow = TextView(context).apply {
                    text = opt.label
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = ShellFonts.medium(context)
                    setPadding(context.shellDp(14), context.shellDp(12), context.shellDp(14), context.shellDp(12))
                    background = shellRippleBg(Color.parseColor("#F0F4F9"), context.shellDp(14).toFloat(), palette.ripple)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dispatchSelectOption(model.id, opt.index, "")
                    }
                }
                container.addView(
                    optRow,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = context.shellDp(8)
                    }
                )
            }
            if (model.hasWriteIn) {
                writeInEdit = EditText(context).apply {
                    hint = "Or type your own answer..."
                    setTextColor(palette.text)
                    setHintTextColor(palette.textSecondary)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                    background = shellRoundedBg(Color.parseColor("#F0F4F9"), context.shellDp(14).toFloat())
                    setPadding(context.shellDp(14), context.shellDp(10), context.shellDp(14), context.shellDp(10))
                }
                container.addView(
                    writeInEdit,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.shellDp(4)
                        bottomMargin = context.shellDp(8)
                    }
                )
            }
        } else {
            val actionStack = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            for (act in model.actions) {
                val btnBg = when {
                    act.destructive -> Color.parseColor("#FCE8E6")
                    act.primary -> Color.parseColor("#E8F0FE")
                    else -> Color.parseColor("#F0F4F9")
                }
                val btnTextColor = when {
                    act.destructive -> ShellDialog.dangerColor(palette)
                    act.primary -> Color.parseColor("#0B57D0")
                    else -> palette.text
                }
                val btn = TextView(context).apply {
                    text = act.label
                    setTextColor(btnTextColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = if (act.primary || act.destructive) ShellFonts.medium(context) else ShellFonts.regular(context)
                    gravity = Gravity.CENTER
                    minHeight = context.shellDp(44)
                    setPadding(context.shellDp(16), context.shellDp(10), context.shellDp(16), context.shellDp(10))
                    background = shellRippleBg(btnBg, context.shellDp(16).toFloat(), palette.ripple)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        val states = JSONArray()
                        for (c in checkboxViews) states.put(c.isChecked)
                        dispatchAction(model.id, act.index, states.toString())
                    }
                }
                actionStack.addView(
                    btn,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        topMargin = context.shellDp(8)
                    }
                )
            }
            container.addView(
                actionStack,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }

        val scroll = ScrollView(context).apply {
            addView(container, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val positiveLabel = if (model.kind == "ask_question" && model.hasWriteIn) "Send" else null
        val dlg = ShellDialog.showCustom(
            context = context,
            palette = palette,
            title = model.title,
            content = scroll,
            positiveLabel = positiveLabel,
            negativeLabel = if (model.kind == "ask_question") "Dismiss" else null,
            onPositive = if (positiveLabel != null) {
                {
                    val txt = writeInEdit?.text?.toString()?.trim().orEmpty()
                    if (txt.isNotEmpty()) {
                        dispatchSelectOption(model.id, -1, txt)
                    } else {
                        dispatchDismiss(model.id)
                    }
                }
            } else null
        )

        handledProgrammatically = false
        currentDialogId = model.id
        currentDialog = dlg
        dlg.setOnDismissListener {
            val id = currentDialogId
            val wasHandled = handledProgrammatically
            if (currentDialog === dlg) {
                currentDialog = null
                currentDialogId = ""
            }
            if (!wasHandled && id.isNotEmpty()) {
                dispatchDismissJsOnly(id)
            }
        }
    }

    fun onWebDialogClosed(rawJson: String) {
        val closedId = WebDialogBridgeParser.parseClosedId(rawJson)
        if (closedId.isEmpty() || closedId == currentDialogId) {
            dismissInternal(notifyWeb = false)
        }
    }

    fun dismissIfShowing(): Boolean {
        val dlg = currentDialog
        if (dlg != null && dlg.isShowing) {
            dismissInternal(notifyWeb = true)
            return true
        }
        return false
    }

    fun release() {
        dismissInternal(notifyWeb = false)
    }

    private fun dispatchAction(dialogId: String, actionIndex: Int, checkboxStatesJson: String) {
        handledProgrammatically = true
        dismissInternal(notifyWeb = false)
        val js = "(function(){try{if(typeof window.__agWebDialogAction==='function'){" +
            "window.__agWebDialogAction(${JSONObject.quote(dialogId)}, $actionIndex, ${JSONObject.quote(checkboxStatesJson)});" +
            "}}catch(e){}})();"
        evalJs(js)
    }

    private fun dispatchSelectOption(dialogId: String, optionIndex: Int, writeInText: String) {
        handledProgrammatically = true
        dismissInternal(notifyWeb = false)
        val js = "(function(){try{if(typeof window.__agWebDialogSelectOption==='function'){" +
            "window.__agWebDialogSelectOption(${JSONObject.quote(dialogId)}, $optionIndex, ${JSONObject.quote(writeInText)});" +
            "}}catch(e){}})();"
        evalJs(js)
    }

    private fun dispatchDismiss(dialogId: String) {
        handledProgrammatically = true
        dismissInternal(notifyWeb = false)
        dispatchDismissJsOnly(dialogId)
    }

    private fun dispatchDismissJsOnly(dialogId: String) {
        val js = "(function(){try{if(typeof window.__agWebDialogDismiss==='function'){" +
            "window.__agWebDialogDismiss(${JSONObject.quote(dialogId)});" +
            "}}catch(e){}})();"
        evalJs(js)
    }

    private fun dismissInternal(notifyWeb: Boolean) {
        val id = currentDialogId
        val dlg = currentDialog
        handledProgrammatically = true
        currentDialog = null
        currentDialogId = ""
        dlg?.let { runCatching { it.dismiss() } }
        if (notifyWeb && id.isNotEmpty()) {
            dispatchDismissJsOnly(id)
        }
    }
}
