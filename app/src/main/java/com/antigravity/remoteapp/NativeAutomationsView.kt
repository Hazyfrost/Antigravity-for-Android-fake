package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/**
 * Fully native Automations screen matching the official mobile UI:
 *  - list header "Automations" + pale "+ New" pill, empty state text
 *  - native New form with name, Remote/Local, model, project, trigger and instructions
 *  - official webpage stays alive only as a hidden DOM executor (see MainActivity)
 */
class NativeAutomationsView(context: Context) : FrameLayout(context) {

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            setBackgroundColor(Color.WHITE)
        }

    var onNew: (() -> Unit)? = null
    var onSetField: ((String, String) -> Unit)? = null
    var onAddTrigger: (() -> Unit)? = null
    var onRemoveTrigger: (() -> Unit)? = null
    var onSubmit: ((String, String) -> Unit)? = null
    var onCancel: (() -> Unit)? = null
    var onOpenDropdown: ((String) -> Unit)? = null
    var onChooseOption: ((String, String, String, Int) -> Unit)? = null
    var onAction: ((String, String?, String?) -> Unit)? = null

    private val handler = Handler(Looper.getMainLooper())
    private val fieldDebounce = HashMap<String, Runnable>()
    private val localCustomValues = HashMap<String, String>()

    private var lastRaw: String? = null
    private var lastState = "idle" // idle | loading | error | render
    private var lastMessage = ""
    private var currentScreen = ""
    private var lastListSig = ""
    private var formOpen = false
    private var serverForm: JSONObject? = null
    private var formSignature = ""
    private var localName = ""
    private var localPrompt = ""
    private var nameSent = ""
    private var promptSent = ""
    private var suppressWatchers = false

    private var listScroll: ScrollView? = null
    private var formScroll: ScrollView? = null
    private var listScrollY = 0
    private var formScrollY = 0

    private var nameEditView: EditText? = null
    private var promptEditView: EditText? = null
    private var nameReqView: TextView? = null
    private var triggerReqView: TextView? = null
    private var promptReqView: TextView? = null
    private var formErrorView: TextView? = null
    private var projectErrorView: TextView? = null
    private var submitBtnView: TextView? = null
    private var cancelBtnView: TextView? = null
    private var customInputs: ArrayList<Pair<EditText, String>> = ArrayList()

    private var dropdownDialog: AlertDialog? = null
    private var lastDropdownField = ""
    private var lastDialogSig = ""

    private val colorText = 0xFF1F1F1F.toInt()
    private val colorSecondary = 0xFF5F6368.toInt()
    private val colorMuted = 0xFF80868B.toInt()
    private val colorStroke = 0xFFE3E5E8.toInt()
    private val colorSurfacePill = 0xFFF1F3F4.toInt()
    private val colorRequiredBg = 0xFFF7F2E3.toInt()
    private val colorRequiredFg = 0xFF8C6D1F.toInt()
    private val colorBlueDisabled = 0xFFA6C8F0.toInt()
    private val colorBlue = 0xFF0B57D0.toInt()
    private val colorError = 0xFFC5221F.toInt()

    init {
        setBackgroundColor(Color.WHITE)
        clipChildren = false
    }

    private fun dp(v: Int): Int = context.shellDp(v)
    private fun pxSp(v: Float): Float = context.shellSp(v)

    private fun lp(
        width: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        height: Int = ViewGroup.LayoutParams.WRAP_CONTENT,
        top: Int = 0,
        left: Int = 0,
        right: Int = 0,
        bottom: Int = 0,
        weight: Float = 0f
    ): LinearLayout.LayoutParams {
        val p = if (weight > 0f) LinearLayout.LayoutParams(width, height, weight)
        else LinearLayout.LayoutParams(width, height)
        p.setMargins(dp(left), dp(top), dp(right), dp(bottom))
        return p
    }

    private fun tv(
        value: CharSequence,
        sizeSp: Float,
        color: Int,
        medium: Boolean = false,
        bold: Boolean = false,
        maxLines: Int = Int.MAX_VALUE
    ): TextView = TextView(context).apply {
        text = value
        setTextColor(color)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(sizeSp))
        typeface = when {
            bold -> ShellFonts.bold(context)
            medium -> ShellFonts.medium(context)
            else -> ShellFonts.regular(context)
        }
        this.maxLines = maxLines
        if (maxLines == 1) {
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
        }
        includeFontPadding = false
    }

    private fun pill(
        label: String,
        bgColor: Int,
        textColor: Int,
        sizeSp: Float = 15.5f,
        padH: Int = 16,
        padV: Int = 8,
        medium: Boolean = true,
        onClick: (() -> Unit)? = null
    ): TextView = TextView(context).apply {
        text = label
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(textColor)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(sizeSp))
        typeface = if (medium) ShellFonts.medium(context) else ShellFonts.regular(context)
        background = shellRoundedBg(bgColor, dp(24).toFloat())
        setPadding(dp(padH), dp(padV), dp(padH), dp(padV))
        minHeight = dp(38)
        if (onClick != null) {
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick.invoke() }
        }
    }

    private fun requiredChip(): TextView = TextView(context).apply {
        text = "• Required"
        gravity = Gravity.CENTER
        includeFontPadding = false
        setTextColor(colorRequiredFg)
        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(14.5f))
        typeface = ShellFonts.medium(context)
        background = shellRoundedBg(colorRequiredBg, dp(24).toFloat())
        setPadding(dp(12), dp(5), dp(12), dp(5))
    }

    private fun borderedBox(radiusDp: Float = 16f): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = shellRoundedBg(Color.WHITE, dp(radiusDp.toInt()).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
    }

    private fun cancelPendingUpdates() {
        for (r in fieldDebounce.values) handler.removeCallbacks(r)
        fieldDebounce.clear()
    }

    private fun scheduleSetField(field: String, value: String, delayMs: Long = 360L) {
        fieldDebounce[field]?.let { handler.removeCallbacks(it) }
        val r = Runnable {
            fieldDebounce.remove(field)
            if (!formOpen) return@Runnable
            if (field == "name") nameSent = value
            if (field == "prompt") promptSent = value
            onSetField?.invoke(field, value)
        }
        fieldDebounce[field] = r
        if (delayMs <= 0L) handler.post(r) else handler.postDelayed(r, delayMs)
    }

    private fun showNotice(message: String) {
        currentScreen = "notice"
        formOpen = false
        listScroll = null
        formScroll = null
        cancelPendingUpdates()
        removeAllViews()
        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(22), dp(26), dp(24))
        }
        wrap.addView(tv("Automations", 28f, colorText, medium = true))
        wrap.addView(tv(message, 16f, colorSecondary).apply {
            setLineSpacing(pxSp(3f), 1f)
        }, lp(top = 28))
        addView(wrap, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
    }

    fun showLoading() {
        lastRaw = null
        lastState = "loading"
        lastMessage = ""
        showNotice("Loading automations…")
    }

    fun showError(msg: String) {
        lastState = "error"
        lastMessage = msg
        showNotice(msg.ifBlank { "Couldn't load automations." })
    }

    fun render(rawJson: String) {
        if (rawJson.isBlank()) return
        if (rawJson == lastRaw && lastState == "render") return
        lastRaw = rawJson
        val obj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            showError("Couldn't read automations data.")
            return
        }
        if (obj.has("field") && !obj.has("screen") && !obj.has("form")) return
        val ok = obj.optBoolean("ok", true)
        if (!ok) {
            val reason = obj.optString("reason", "")
            if (reason == "not_on_automations_route" || reason.isBlank()) {
                lastState = "loading"
                showNotice("Loading automations…")
            } else {
                lastState = "error"
                lastMessage = reason
                showNotice("Connecting to Automations…")
            }
            return
        }
        lastState = "render"
        lastMessage = ""
        val screen = obj.optString("screen", "").trim().lowercase()
        if (screen == "new" || obj.optJSONObject("form") != null && screen != "list") {
            val form = obj.optJSONObject("form") ?: JSONObject()
            renderNewForm(form)
        } else {
            renderList(obj)
        }
    }

    // -------------------------------------------------------------------------
    // List screen
    // -------------------------------------------------------------------------

    private fun listSignature(obj: JSONObject): String {
        val sb = StringBuilder()
        sb.append(obj.optString("title", "Automations")).append('|')
        sb.append(obj.optString("subtitle", "")).append('|')
        sb.append(obj.optString("emptyTitle", "")).append('|')
        sb.append(obj.optString("emptyBody", "")).append('|')
        sb.append(obj.optJSONArray("headerActions")?.toString() ?: "[]").append('|')
        sb.append(obj.optJSONArray("items")?.toString() ?: "[]")
        return sb.toString()
    }

    private fun renderList(obj: JSONObject) {
        val sig = listSignature(obj)
        if (currentScreen == "list" && sig == lastListSig) {
            maybeShowDialog(obj.optJSONObject("dialog"))
            return
        }
        if (currentScreen == "list") listScroll?.let { listScrollY = it.scrollY } else listScrollY = 0
        currentScreen = "list"
        formOpen = false
        cancelPendingUpdates()
        localCustomValues.clear()
        lastListSig = sig
        clearFormRefs()
        lastDialogSig = ""
        removeAllViews()

        val scroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        listScroll = scroll
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            // Extra bottom room so the last row scrolls clear of the native nav bar.
            setPadding(dp(24), dp(20), dp(24), dp(140))
        }
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = tv(obj.optString("title", "Automations").ifBlank { "Automations" }, 28f, colorText, medium = true, maxLines = 1)
        header.addView(title, lp(width = 0, weight = 1f))
        val newLabelRaw = obj.optString("newLabel", "").trim()
        val newLabel = if (newLabelRaw.isNotBlank() && !newLabelRaw.equals("New", true)) newLabelRaw else "+ New"
        val newBtn = pill(
            label = if (newLabel.startsWith("+")) newLabel.replace(Regex("^\\+\\s*New$", RegexOption.IGNORE_CASE), "+ New")
            else "+ New",
            bgColor = colorSurfacePill,
            textColor = colorText,
            sizeSp = 16f,
            padH = 16,
            padV = 8,
            medium = true
        ) { onNew?.invoke() }
        header.addView(newBtn)
        content.addView(header)

        // Preserve any extra official header controls (besides New) as native pills.
        val extraRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val headerActions = obj.optJSONArray("headerActions")
        for (i in 0 until (headerActions?.length() ?: 0)) {
            val a = headerActions!!.optJSONObject(i) ?: continue
            val label = a.optString("label", a.optString("text", "")).trim()
            if (label.isBlank() || Regex("^\\+?\\s*new$", RegexOption.IGNORE_CASE).matches(label)) continue
            val disabled = a.optBoolean("disabled", false)
            val b = pill(label, colorSurfacePill, if (disabled) colorMuted else colorText, 14.5f, 14, 8, medium = true) {
                onAction?.invoke(a.optString("id"), null, null)
            }.apply {
                isEnabled = !disabled
                alpha = if (disabled) 0.5f else 1f
            }
            extraRow.addView(b, lp(left = if (extraRow.childCount == 0) 0 else 8, top = 0))
        }
        if (extraRow.childCount > 0) content.addView(extraRow, lp(top = 12))

        val items = obj.optJSONArray("items") ?: JSONArray()
        if (items.length() == 0) {
            val spacer = View(context)
            content.addView(spacer, lp(height = dp(112)))
            val emptyTitle = obj.optString("emptyTitle", "No automations yet").ifBlank { "No automations yet" }
            content.addView(tv(emptyTitle, 24f, colorText, medium = false, maxLines = 2))
            val bodyText = obj.optString(
                "emptyBody",
                "Run a prompt on a schedule, like a morning summary of yesterday's changes. Runs show up here."
            )
            val body = tv(bodyText, 17f, colorSecondary).apply {
                setLineSpacing(pxSp(4.5f), 1f)
                maxLines = 8
            }
            content.addView(body, lp(top = 10, right = 8))
        } else {
            content.addView(View(context), lp(height = dp(14)))
            val count = minOf(items.length(), 30)
            for (i in 0 until count) {
                val item = items.optJSONObject(i) ?: continue
                content.addView(buildAutomationCard(item), lp(top = if (i == 0) 0 else 12))
            }
        }

        scroll.post { scroll.scrollTo(0, listScrollY) }
        maybeShowDialog(obj.optJSONObject("dialog"))
    }

    private fun buildAutomationCard(item: JSONObject): LinearLayout {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = shellRoundedBg(Color.WHITE, dp(20).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = item.optString("title", "").ifBlank { "Automation" }
        top.addView(tv(title, 17f, colorText, medium = true, maxLines = 2), lp(width = 0, weight = 1f))
        val status = item.optString("status", "").trim()
        if (status.isNotEmpty()) {
            val st = tv(status, 12f, 0xFF1967D2.toInt(), medium = true, maxLines = 1).apply {
                background = shellRoundedBg(0xFFE8F0FE.toInt(), dp(14).toFloat())
                setPadding(dp(9), dp(4), dp(9), dp(4))
            }
            top.addView(st, lp(left = 8))
        }
        card.addView(top)

        val subtitle = item.optString("subtitle", "").trim()
        if (subtitle.isNotEmpty()) {
            card.addView(tv(subtitle, 14.5f, colorSecondary).apply {
                setLineSpacing(pxSp(3f), 1f)
                maxLines = 4
            }, lp(top = 5))
        }
        val meta = item.optString("meta", "").trim()
        if (meta.isNotEmpty()) {
            card.addView(tv(meta, 12.5f, colorMuted, maxLines = 2), lp(top = 5))
        }

        val actions = item.optJSONArray("actions")
        for (j in 0 until (actions?.length() ?: 0)) {
            val a = actions!!.optJSONObject(j) ?: continue
            val id = a.optString("id", "")
            val label = a.optString("label", a.optString("text", "")).ifBlank { "Action" }
            val disabled = a.optBoolean("disabled", false)
            val kind = a.optString("kind", a.optString("type", "button")).lowercase()
            when (kind) {
                "switch", "checkbox" -> {
                    val sw = Switch(context).apply {
                        text = label
                        setTextColor(colorText)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(14.5f))
                        typeface = ShellFonts.regular(context)
                        isChecked = a.optBoolean("checked", false)
                        isEnabled = !disabled
                        alpha = if (disabled) 0.5f else 1f
                        setOnCheckedChangeListener { _, v ->
                            if (!disabled) onAction?.invoke(id, v.toString(), null)
                        }
                    }
                    card.addView(sw, lp(top = 8))
                }
                "select" -> {
                    val labels = ArrayList<String>()
                    val values = ArrayList<String>()
                    val opts = a.optJSONArray("options")
                    for (k in 0 until (opts?.length() ?: 0)) {
                        val o = opts!!.optJSONObject(k) ?: continue
                        val lbl = o.optString("label", o.optString("value", "")).trim()
                        if (lbl.isEmpty()) continue
                        labels.add(lbl)
                        values.add(o.optString("value", lbl))
                    }
                    if (labels.isNotEmpty()) {
                        val row = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        row.addView(tv(label, 14f, colorText, maxLines = 1), lp(width = 0, weight = 1f))
                        val spinner = Spinner(context).apply {
                            adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).also {
                                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                            }
                            isEnabled = !disabled
                            alpha = if (disabled) 0.5f else 1f
                            val cur = a.optString("value", a.optString("selected", ""))
                            val idx = values.indexOf(cur)
                            if (idx >= 0) setSelection(idx)
                            var ready = false
                            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                                override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, itemId: Long) {
                                    if (ready && pos in values.indices) onAction?.invoke(id, values[pos], null)
                                }
                                override fun onNothingSelected(parent: AdapterView<*>) {}
                            }
                            post { ready = true }
                        }
                        row.addView(spinner)
                        card.addView(row, lp(top = 8, width = ViewGroup.LayoutParams.MATCH_PARENT))
                    }
                }
                else -> {
                    val b = pill(label, colorSurfacePill, if (disabled) colorMuted else colorText, 14.5f, 14, 8, medium = true) {
                        onAction?.invoke(id, null, null)
                    }.apply {
                        alpha = if (disabled) 0.5f else 1f
                    }
                    card.addView(b, lp(top = 8))
                }
            }
        }
        return card
    }

    // -------------------------------------------------------------------------
    // New form screen
    // -------------------------------------------------------------------------

    private fun clearFormRefs() {
        nameEditView = null
        promptEditView = null
        nameReqView = null
        triggerReqView = null
        promptReqView = null
        formErrorView = null
        projectErrorView = null
        submitBtnView = null
        cancelBtnView = null
        customInputs = ArrayList()
    }

    private fun formSig(form: JSONObject): String {
        val sb = StringBuilder()
        sb.append(form.optString("kind", "cloud")).append('|')
        sb.append(form.optString("helper", "")).append('|')
        sb.append(form.optString("modelLabel", "")).append('|')
        sb.append(form.optString("projectLabel", "")).append('|')
        sb.append(form.optString("projectError", "")).append('|')
        sb.append(form.optString("conversationModeLabel", "")).append('|')
        sb.append(form.optString("promptPlaceholder", "")).append('|')
        sb.append(form.optString("namePlaceholder", "")).append('|')
        val trig = form.optJSONObject("trigger") ?: JSONObject()
        sb.append(trig.optBoolean("present", false)).append('|')
        sb.append(trig.optBoolean("canAdd", true)).append('|')
        sb.append(trig.optString("addLabel", "")).append('|')
        sb.append(trig.optString("timezone", "")).append('|')
        for (k in arrayOf("repeat", "weekday", "time")) {
            val o = trig.optJSONObject(k)
            sb.append(k).append(':')
            if (o == null) sb.append("null")
            else {
                sb.append(o.optString("label", "")).append(',')
                sb.append(o.optString("value", "")).append(',')
                sb.append(o.optString("testid", "")).append(',')
                sb.append(o.optString("tag", "")).append(',')
                sb.append(o.optString("role", ""))
            }
            sb.append('|')
        }
        val custom = trig.optJSONArray("custom")
        for (i in 0 until (custom?.length() ?: 0)) {
            val c = custom!!.optJSONObject(i) ?: continue
            sb.append(c.optString("testid", "")).append(',')
            sb.append(c.optString("label", "")).append(',')
            sb.append(c.optString("tag", "")).append(',')
            sb.append(c.optString("inputType", "")).append(',')
            sb.append(c.optString("value", "")).append(',')
            sb.append(c.optString("role", "")).append('|')
        }
        return sb.toString()
    }

    private fun renderNewForm(form: JSONObject) {
        val sig = formSig(form)
        val openingFresh = !formOpen || currentScreen != "new"
        if (openingFresh) {
            cancelPendingUpdates()
            localCustomValues.clear()
            fieldDebounce.clear()
            formOpen = true
            currentScreen = "new"
            formSignature = sig
            serverForm = form
            localName = form.optString("name", "")
            localPrompt = form.optString("prompt", "")
            nameSent = localName
            promptSent = localPrompt
            formScrollY = 0
            buildNewForm(form)
            return
        }
        if (sig != formSignature) {
            formSignature = sig
            serverForm = form
            formScroll?.let { formScrollY = it.scrollY }
            buildNewForm(form)
            schedulePendingTextSync()
            return
        }
        serverForm = form
        updateDynamicForm()
    }

    private fun schedulePendingTextSync() {
        if (!fieldDebounce.containsKey("name") && localName != nameSent) {
            scheduleSetField("name", localName, 0L)
        }
        if (!fieldDebounce.containsKey("prompt") && localPrompt != promptSent) {
            scheduleSetField("prompt", localPrompt, 0L)
        }
        for ((k, v) in localCustomValues) {
            if (!fieldDebounce.containsKey(k)) {
                val base = k.removePrefix("testid:")
                val c = serverForm?.optJSONObject("trigger")?.optJSONArray("custom")
                var current = ""
                for (i in 0 until (c?.length() ?: 0)) {
                    val o = c!!.optJSONObject(i) ?: continue
                    if (o.optString("testid", "") == base) {
                        current = o.optString("valueText", "")
                        break
                    }
                }
                if (current != v) scheduleSetField(k, v, 0L)
            }
        }
    }

    private fun buildNewForm(form: JSONObject) {
        clearFormRefs()
        formOpen = true
        currentScreen = "new"
        removeAllViews()
        val scroll = ScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            isVerticalScrollBarEnabled = false
        }
        formScroll = scroll
        val content = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(26), dp(20), dp(26), dp(140))
        }
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        suppressWatchers = true

        // Top row: name field + Required pill + Cancel + Create.
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val nameEdit = EditText(context).apply {
            background = null
            setPadding(0, 0, 0, 0)
            includeFontPadding = false
            hint = form.optString("namePlaceholder", "Untitled").ifBlank { "Untitled" }
            setHintTextColor(0xFF9AA0A6.toInt())
            setTextColor(colorText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(27f))
            typeface = ShellFonts.medium(context)
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSelectAllOnFocus(false)
            minWidth = dp(48)
            if (localName.isNotEmpty()) setText(localName)
        }
        nameEditView = nameEdit
        header.addView(nameEdit, lp(width = 0, weight = 1f, right = 6))

        val nameReq = requiredChip()
        nameReqView = nameReq
        header.addView(nameReq, lp(right = 8))
        val cancel = pill(
            form.optString("cancelLabel", "Cancel").ifBlank { "Cancel" },
            colorSurfacePill,
            colorText,
            16f,
            16,
            10,
            medium = true
        ) { onCancel?.invoke() }
        cancelBtnView = cancel
        header.addView(cancel, lp(right = 8))
        val submit = pill(
            form.optString("submitLabel", "Create").ifBlank { "Create" },
            colorBlueDisabled,
            Color.WHITE,
            16f,
            17,
            10,
            medium = true
        ) {
            if (isSubmitEnabled()) onSubmit?.invoke(localName, localPrompt)
        }
        submitBtnView = submit
        header.addView(submit)
        content.addView(header, lp(width = ViewGroup.LayoutParams.MATCH_PARENT))

        val formError = tv("", 13f, colorError, maxLines = 3).apply { visibility = View.GONE }
        formErrorView = formError
        content.addView(formError, lp(top = 6, right = 4, width = ViewGroup.LayoutParams.MATCH_PARENT))

        // Location row: Remote / Local.
        val kind = form.optString("kind", "cloud").lowercase()
        val kindText = if (kind == "local") "Local" else "Remote"
        val kindRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(0, dp(2), 0, dp(4))
            setOnClickListener { onOpenDropdown?.invoke("kind") }
        }
        val kindIcon = context.shellIcon(if (kind == "local") R.drawable.ic_monitor else R.drawable.ic_cloud, colorSecondary, 20)
        kindRow.addView(kindIcon)
        kindRow.addView(tv(kindText, 17.5f, colorSecondary, maxLines = 1), lp(left = 8))
        content.addView(kindRow, lp(top = 12))

        // Model pill.
        val modelPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shellRoundedBg(0xFFF8F9FA.toInt(), dp(24).toFloat(), 0xFFE8EAED.toInt(), dp(1).coerceAtLeast(1))
            setPadding(dp(18), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
            setOnClickListener { onOpenDropdown?.invoke("model") }
        }
        val modelLabel = form.optString("modelLabel", "Gemini Flash").ifBlank { "Gemini Flash" }
        modelPill.addView(tv(modelLabel, 16.5f, colorText, maxLines = 1))
        modelPill.addView(tv("⌄", 15f, colorSecondary, maxLines = 1), lp(left = 6))
        content.addView(modelPill, lp(top = 10))

        // Project outlined pill.
        val projectLabel = form.optString("projectLabel", "Standalone").ifBlank { "Standalone" }
        val projectPill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shellRoundedBg(Color.WHITE, dp(14).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
            setPadding(dp(14), dp(9), dp(14), dp(9))
            isClickable = true
            isFocusable = true
            setOnClickListener { onOpenDropdown?.invoke("project") }
        }
        projectPill.addView(context.shellIcon(R.drawable.ic_folder, colorSecondary, 18))
        projectPill.addView(tv(projectLabel, 16.5f, colorText, maxLines = 1), lp(left = 9))
        projectPill.addView(tv("⌄", 15f, colorSecondary, maxLines = 1), lp(left = 6))
        content.addView(projectPill, lp(top = 10))

        val projectError = form.optString("projectError", "").trim()
        val projErrView = tv(projectError, 14.5f, colorSecondary, maxLines = 3).apply {
            setLineSpacing(pxSp(2.5f), 1f)
            visibility = if (projectError.isBlank()) View.GONE else View.VISIBLE
        }
        projectErrorView = projErrView
        content.addView(projErrView, lp(top = 6, right = 14))

        val cm = form.optString("conversationModeLabel", "").trim()
        if (cm.isNotEmpty()) {
            val cmPill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = shellRoundedBg(Color.WHITE, dp(14).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
                setPadding(dp(14), dp(9), dp(14), dp(9))
                isClickable = true
                isFocusable = true
                setOnClickListener { onOpenDropdown?.invoke("conversationMode") }
            }
            cmPill.addView(tv(cm, 16.5f, colorText, maxLines = 1))
            cmPill.addView(tv("⌄", 15f, colorSecondary, maxLines = 1), lp(left = 6))
            content.addView(cmPill, lp(top = 10))
        }

        val helper = form.optString("helper", "Runs even when your computer is off. Schedules only.").trim()
        if (helper.isNotEmpty()) {
            val helperView = tv(helper, 17f, 0xFF6B6E73.toInt()).apply {
                setLineSpacing(pxSp(4f), 1f)
                maxLines = 5
                maxWidth = dp(228)
            }
            content.addView(helperView, lp(top = 14, right = 40))
        }

        // Trigger section.
        val trig = form.optJSONObject("trigger") ?: JSONObject()
        val triggerPresent = trig.optBoolean("present", false)
        val trigHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        trigHeader.addView(tv("Trigger", 21.5f, 0xFF444746.toInt(), medium = true, maxLines = 1))
        val trigReq = requiredChip()
        triggerReqView = trigReq
        trigHeader.addView(trigReq, lp(left = 8))
        content.addView(trigHeader, lp(top = 24))

        if (!triggerPresent) {
            val addLabel = trig.optString("addLabel", "Add schedule").trim().ifBlank { "Add schedule" }
            val addBox = borderedBox(16f).apply {
                setPadding(dp(18), dp(16), dp(18), dp(16))
                isClickable = true
                isFocusable = true
                alpha = if (trig.optBoolean("canAdd", true)) 1f else 0.5f
                setOnClickListener { onAddTrigger?.invoke() }
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            row.addView(tv("+", 21f, colorSecondary, maxLines = 1), lp(right = 14))
            row.addView(tv(addLabel, 18f, colorSecondary, maxLines = 1))
            addBox.addView(row)
            content.addView(addBox, lp(top = 12, width = ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            val card = borderedBox(16f).apply {
                setPadding(dp(16), dp(12), dp(16), dp(12))
            }
            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            topRow.addView(tv("Scheduled", 15.5f, colorSecondary, medium = true, maxLines = 1), lp(width = 0, weight = 1f))
            val removeBtn = pill("Remove", colorSurfacePill, colorText, 13.5f, 12, 5, medium = true) {
                onRemoveTrigger?.invoke()
            }
            topRow.addView(removeBtn)
            card.addView(topRow)

            val repeat = trig.optJSONObject("repeat")
            if (repeat != null) {
                card.addView(buildScheduleRow("Repeat", repeat, "repeat"))
            }
            val weekday = trig.optJSONObject("weekday")
            if (weekday != null) {
                card.addView(buildScheduleRow("Day", weekday, "weekday"))
            }
            val time = trig.optJSONObject("time")
            if (time != null) {
                card.addView(buildScheduleRow("Time", time, "time"))
            }
            val tz = trig.optString("timezone", "").trim()
            if (tz.isNotEmpty()) {
                card.addView(tv(tz, 13.5f, colorMuted, maxLines = 2), lp(top = 6))
            }

            val custom = trig.optJSONArray("custom")
            for (i in 0 until (custom?.length() ?: 0)) {
                val c = custom!!.optJSONObject(i) ?: continue
                val testid = c.optString("testid", "").trim()
                if (testid.isEmpty()) continue
                val fieldKey = "testid:$testid"
                val label = c.optString("label", "").trim().ifBlank { testid.replace('-', ' ') }
                val tag = c.optString("tag", "").lowercase()
                val inputTypeRaw = c.optString("inputType", "").lowercase()
                val isInput = tag == "input" || tag == "textarea"
                if (isInput) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    row.addView(tv(label, 14.5f, colorSecondary, maxLines = 1), lp(width = 0, weight = 1f))
                    val et = EditText(context).apply {
                        setText(localCustomValues[fieldKey] ?: c.optString("valueText", ""))
                        setSelection(text.length)
                        setTextColor(colorText)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(15.5f))
                        typeface = ShellFonts.regular(context)
                        setHintTextColor(colorMuted)
                        background = shellRoundedBg(0xFFF6F7F9.toInt(), dp(10).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
                        setPadding(dp(12), dp(7), dp(12), dp(7))
                        minWidth = dp(92)
                        if (inputTypeRaw == "number" || c.optString("role").equals("spinbutton", true)) {
                            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
                        } else {
                            inputType = InputType.TYPE_CLASS_TEXT
                        }
                    }
                    customInputs.add(et to fieldKey)
                    et.addTextChangedListener(simpleWatcher { s ->
                        if (suppressWatchers) return@simpleWatcher
                        localCustomValues[fieldKey] = s
                        scheduleSetField(fieldKey, s)
                        updateDynamicForm()
                    })
                    row.addView(et, lp(left = 10, width = dp(110)))
                    card.addView(row, lp(top = 10))
                } else {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, dp(8), 0, dp(4))
                        isClickable = true
                        isFocusable = true
                        setOnClickListener { onOpenDropdown?.invoke(fieldKey) }
                    }
                    val valTxt = c.optString("value", "").ifBlank { c.optString("valueText", "") }
                    row.addView(tv(label, 14.5f, colorSecondary, maxLines = 1), lp(width = 0, weight = 1f))
                    row.addView(tv(valTxt, 15.5f, colorText, medium = true, maxLines = 1), lp(left = 8))
                    row.addView(tv("⌄", 14f, colorSecondary, maxLines = 1), lp(left = 6))
                    card.addView(row)
                }
            }
            content.addView(card, lp(top = 12, width = ViewGroup.LayoutParams.MATCH_PARENT))
        }

        // Instructions section.
        val instrHeader = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        instrHeader.addView(tv("Instructions", 21.5f, 0xFF444746.toInt(), medium = true, maxLines = 1))
        val promptReq = requiredChip()
        promptReqView = promptReq
        instrHeader.addView(promptReq, lp(left = 8))
        content.addView(instrHeader, lp(top = 24))

        val promptHint = form.optString("promptPlaceholder", "").trim().ifBlank {
            "What should the agent do on each run? For example: summarize new bugs assigned to me and anything that changed overnight."
        }
        val promptEdit = EditText(context).apply {
            setHint(promptHint)
            setHintTextColor(0xFF9AA0A6.toInt())
            setTextColor(colorText)
            setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(17.5f))
            typeface = ShellFonts.regular(context)
            includeFontPadding = false
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4
            maxLines = 10
            setLineSpacing(pxSp(4f), 1f)
            background = shellRoundedBg(Color.WHITE, dp(16).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
            setPadding(dp(16), dp(15), dp(16), dp(20))
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            if (localPrompt.isNotEmpty()) setText(localPrompt)
        }
        promptEditView = promptEdit
        content.addView(promptEdit, lp(top = 12, width = ViewGroup.LayoutParams.MATCH_PARENT))

        // Keep a small spacer so the last field still has breathing room above the nav bar.
        content.addView(View(context), lp(height = dp(12)))

        // Watchers after refs are registered.
        nameEdit.addTextChangedListener(simpleWatcher { s ->
            if (suppressWatchers) return@simpleWatcher
            localName = s
            updateDynamicForm()
            scheduleSetField("name", s)
        })
        promptEdit.addTextChangedListener(simpleWatcher { s ->
            if (suppressWatchers) return@simpleWatcher
            localPrompt = s
            updateDynamicForm()
            scheduleSetField("prompt", s)
        })

        suppressWatchers = false
        updateDynamicForm()
        scroll.post { scroll.scrollTo(0, formScrollY) }
    }

    private fun simpleWatcher(onChanged: (String) -> Unit): TextWatcher =
        object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                onChanged(s?.toString().orEmpty())
            }
        }

    private fun buildScheduleRow(label: String, info: JSONObject, field: String): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(4))
            isClickable = true
            isFocusable = true
            setOnClickListener { onOpenDropdown?.invoke(field) }
        }
        row.addView(tv(label, 14.5f, colorSecondary, maxLines = 1), lp(width = 0, weight = 1f))
        val valTxt = info.optString("value", "").ifBlank { info.optString("label", "") }
        row.addView(tv(valTxt, 15.5f, colorText, medium = true, maxLines = 1), lp(left = 8))
        row.addView(tv("⌄", 14f, colorSecondary, maxLines = 1), lp(left = 6))
        return row
    }

    private fun isSubmitEnabled(): Boolean {
        val form = serverForm ?: return false
        val serverCan = form.optBoolean("canSubmit", false)
        val trig = form.optJSONObject("trigger") ?: JSONObject()
        val localReady = localName.trim().isNotEmpty() && localPrompt.trim().isNotEmpty() && trig.optBoolean("present", false)
        return serverCan || localReady
    }

    private fun updateDynamicForm() {
        val form = serverForm ?: return
        if (!formOpen || currentScreen != "new") return

        val nameReq = nameReqView
        if (nameReq != null) {
            val show = form.optBoolean("nameRequired", false) || localName.trim().isEmpty()
            nameReq.visibility = if (show) View.VISIBLE else View.GONE
            nameReq.background = shellRoundedBg(colorRequiredBg, dp(24).toFloat())
        }
        val trig = form.optJSONObject("trigger") ?: JSONObject()
        triggerReqView?.visibility = if (form.optBoolean("triggerRequired", false) || !trig.optBoolean("present", false)) View.VISIBLE else View.GONE
        promptReqView?.visibility = if (form.optBoolean("promptRequired", false) || localPrompt.trim().isEmpty()) View.VISIBLE else View.GONE

        val projErr = form.optString("projectError", "").trim()
        projectErrorView?.let {
            it.text = projErr
            it.visibility = if (projErr.isEmpty()) View.GONE else View.VISIBLE
        }
        val errText = listOf(form.optString("error", "").trim(), form.optString("nameExists", "").trim())
            .filter { it.isNotEmpty() }
            .distinct()
            .joinToString("\n")
        formErrorView?.let {
            it.text = errText
            it.visibility = if (errText.isEmpty()) View.GONE else View.VISIBLE
        }

        cancelBtnView?.text = form.optString("cancelLabel", "Cancel").ifBlank { "Cancel" }
        submitBtnView?.let { btn ->
            btn.text = form.optString("submitLabel", "Create").ifBlank { "Create" }
            val enabled = isSubmitEnabled()
            btn.background = shellRoundedBg(if (enabled) colorBlue else colorBlueDisabled, dp(24).toFloat())
            btn.alpha = 1f
            btn.isClickable = enabled
            btn.isEnabled = enabled
        }
        // Ensure text fields keep focus & local values; do not overwrite user input while typing.
    }

    // -------------------------------------------------------------------------
    // Dropdowns
    // -------------------------------------------------------------------------

    fun showDropdown(field: String, rawJson: String) {
        val obj = try {
            JSONObject(rawJson)
        } catch (_: Exception) {
            return
        }
        val f = field.ifBlank { obj.optString("field", "") }.trim()
        if (!obj.optBoolean("ok", false)) {
            if (obj.optString("reason", "") != "trigger_missing") {
                // Silently ignore backdrop cases; show a light hint only when the field really failed.
                // (No toast spam for hidden OCR/headless frames.)
            }
            return
        }
        val arr = obj.optJSONArray("options") ?: return
        val options = ArrayList<JSONObject>()
        val labels = ArrayList<String>()
        var selectedIdx = -1
        val selectedLabel = obj.optString("selected", "").trim()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val label = o.optString("label", o.optString("value", "")).trim()
            if (label.isEmpty()) continue
            options.add(o)
            labels.add(label)
            if (selectedIdx < 0 && o.optBoolean("selected", false)) selectedIdx = options.size - 1
        }
        if (options.isEmpty() || labels.isEmpty()) return
        if (selectedIdx < 0 && selectedLabel.isNotEmpty()) {
            selectedIdx = labels.indexOfFirst { it.equals(selectedLabel, true) || selectedLabel.startsWith(it, true) }
        }
        if (selectedIdx < 0) selectedIdx = 0
        val title = when {
            f == "kind" -> "Location"
            f == "model" -> "Model"
            f == "project" -> "Project"
            f == "conversationMode" -> "Conversation"
            f == "repeat" -> "Repeat"
            f == "weekday" -> "Day"
            f == "time" -> "Time"
            f.startsWith("testid:") -> f.removePrefix("testid:").replace('-', ' ').replaceFirstChar { it.uppercase() }
            else -> "Choose option"
        }
        lastDropdownField = f
        dropdownDialog?.let { runCatching { it.dismiss() } }
        val dlg = ShellDialog.showSingleChoice(
            context = context,
            palette = palette,
            title = title,
            options = labels.toTypedArray(),
            selectedIndex = selectedIdx
        ) { idx ->
            val o = options.getOrNull(idx) ?: return@showSingleChoice
            val value = o.optString("value", o.optString("label", ""))
            val label = o.optString("label", value)
            val optionIndex = o.optInt("index", idx)
            onChooseOption?.invoke(f, value, label, optionIndex)
        }
        dropdownDialog = dlg
        dlg.setOnDismissListener {
            if (dropdownDialog === dlg) dropdownDialog = null
        }
    }

    // -------------------------------------------------------------------------
    // Optional official dialogs (preserved)
    // -------------------------------------------------------------------------

    private fun maybeShowDialog(dialog: JSONObject?) {
        if (dialog == null) {
            lastDialogSig = ""
            return
        }
        val hasSomething = dialog.has("title") || dialog.has("text") || dialog.has("content") ||
            dialog.has("fields") || dialog.has("actions")
        if (!hasSomething) {
            lastDialogSig = ""
            return
        }
        val sig = dialog.toString()
        if (sig == lastDialogSig) return
        lastDialogSig = sig
        val contentObj = dialog.opt("content")
        val fields = dialog.optJSONArray("fields")
            ?: (contentObj as? JSONObject)?.optJSONArray("fields")
            ?: (contentObj as? JSONArray)
        val actions = dialog.optJSONArray("actions")
            ?: (contentObj as? JSONObject)?.optJSONArray("actions")
        val bodyText = dialog.optString("text", (contentObj as? JSONObject)?.optString("text", "") ?: "")
        val title = dialog.optString("title", "").trim().ifBlank { null }

        val wrap = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(4), dp(22), dp(8))
        }
        if (bodyText.isNotBlank()) {
            wrap.addView(tv(bodyText, 15f, colorSecondary).apply { setLineSpacing(pxSp(3f), 1f) })
        }
        val fieldValues = LinkedHashMap<String, Any>()
        for (i in 0 until (fields?.length() ?: 0)) {
            val f = fields!!.optJSONObject(i) ?: continue
            val fid = f.optString("id", f.optString("name", ""))
            val flabel = f.optString("label", fid)
            when (f.optString("type", f.optString("kind", "text"))) {
                "checkbox" -> {
                    val cb = CheckBox(context).apply {
                        text = flabel
                        setTextColor(colorText)
                        isChecked = f.optBoolean("checked", f.optBoolean("value", false))
                    }
                    fieldValues[fid] = cb.isChecked
                    cb.setOnCheckedChangeListener { _, v -> fieldValues[fid] = v }
                    wrap.addView(cb, lp(top = 8))
                }
                "select" -> {
                    val labels = ArrayList<String>()
                    val values = ArrayList<String>()
                    val opts = f.optJSONArray("options")
                    for (k in 0 until (opts?.length() ?: 0)) {
                        val o = opts!!.optJSONObject(k) ?: continue
                        val lbl = o.optString("label", o.optString("value", "")).trim()
                        if (lbl.isEmpty()) continue
                        labels.add(lbl)
                        values.add(o.optString("value", lbl))
                    }
                    wrap.addView(tv(flabel, 12.5f, colorSecondary), lp(top = 8))
                    val sp = Spinner(context).apply {
                        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_item, labels).also {
                            it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
                        }
                        val idx = values.indexOf(f.optString("value", ""))
                        if (idx >= 0) setSelection(idx)
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                                if (pos in values.indices) fieldValues[fid] = values[pos]
                            }
                            override fun onNothingSelected(parent: AdapterView<*>) {}
                        }
                    }
                    fieldValues[fid] = values.getOrElse(0) { "" }
                    wrap.addView(sp, lp(top = 2))
                }
                else -> {
                    wrap.addView(tv(flabel, 12.5f, colorSecondary), lp(top = 8))
                    val et = EditText(context).apply {
                        setText(f.optString("value", ""))
                        setTextColor(colorText)
                        setHintTextColor(colorMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_PX, pxSp(15.5f))
                        background = shellRoundedBg(0xFFF6F7F9.toInt(), dp(12).toFloat(), colorStroke, dp(1).coerceAtLeast(1))
                        setPadding(dp(12), dp(9), dp(12), dp(9))
                        if (f.optString("type") == "textarea") {
                            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
                            minLines = 3
                            maxLines = 6
                        } else {
                            inputType = InputType.TYPE_CLASS_TEXT
                        }
                    }
                    fieldValues[fid] = f.optString("value", "")
                    et.addTextChangedListener(simpleWatcher { s -> fieldValues[fid] = s })
                    wrap.addView(et, lp(top = 2, width = ViewGroup.LayoutParams.MATCH_PARENT))
                }
            }
        }
        val actionsArr = actions
        var dlgRef: AlertDialog? = null
        if (actionsArr != null && actionsArr.length() > 0) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.END
                setPadding(0, dp(12), 0, 0)
            }
            for (i in 0 until minOf(actionsArr.length(), 4)) {
                val a = actionsArr.optJSONObject(i) ?: continue
                val dis = a.optBoolean("disabled", false)
                val primary = i == 0
                val b = pill(
                    a.optString("label", "OK"),
                    if (primary) colorBlue else colorSurfacePill,
                    if (primary) Color.WHITE else colorText,
                    14.5f,
                    14,
                    8
                ) {
                    val payload = JSONObject()
                    for ((k, v) in fieldValues) payload.put(k, v)
                    dlgRef?.dismiss()
                    onAction?.invoke(a.optString("id"), null, payload.toString())
                }.apply {
                    isEnabled = !dis
                    alpha = if (dis) 0.5f else 1f
                }
                row.addView(b, lp(left = if (row.childCount == 0) 0 else 8))
            }
            wrap.addView(row, lp(top = 4))
        }
        dlgRef = ShellDialog.showCustom(
            context = context,
            palette = palette,
            title = title,
            content = wrap,
            positiveLabel = null,
            negativeLabel = null,
            onPositive = null
        )
    }

    // -------------------------------------------------------------------------
    // Back / lifecycle
    // -------------------------------------------------------------------------

    /** Handles hardware/gesture back. Returns true when the form/dropdown consumed it. */
    fun back(): Boolean {
        val dlg = dropdownDialog
        if (dlg != null && runCatching { dlg.isShowing }.getOrDefault(false)) {
            runCatching { dlg.dismiss() }
            dropdownDialog = null
            return true
        }
        if (formOpen && currentScreen == "new") {
            onCancel?.invoke()
            return true
        }
        return false
    }

    override fun onDetachedFromWindow() {
        cancelPendingUpdates()
        super.onDetachedFromWindow()
    }
}
