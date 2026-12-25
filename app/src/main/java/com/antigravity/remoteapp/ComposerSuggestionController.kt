package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.util.TypedValue
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView

internal class ComposerSuggestionController(private val context: Context, private val editor: EditText) {
    private data class Item(val group: String, val label: String, val desc: String, val insert: String)
    var onPick: ((String) -> Unit)? = null
    private val main = Handler(Looper.getMainLooper())
    private var popup: PopupWindow? = null
    private var tokenStart = -1
    private var tokenChar = ""
    private var tokenQuery = ""
    private var commands: List<Item>? = null
    private var mentions: List<Item>? = null
    private var lastFetchAt = 0L
    private var current: List<Item> = emptyList()
    private val fallbackCommands = listOf(
        Item("", "btw", "Ask a quick question without interrupting the main conversation.", "/btw "),
        Item("", "goal", "Run until the specified goal is completely finished.", "/goal "),
        Item("", "compact", "Compact the conversation now.", "/compact "),
        Item("", "schedule", "Run an instruction on a recurring schedule or as a one-time timer.", "/schedule "),
        Item("", "browser", "Invoke a browser agent for web tasks.", "/browser "),
        Item("", "plan", "Plan carefully before executing a task.", "/plan "),
        Item("", "grill-me", "Interview me to align on a plan.", "/grill-me "),
        Item("", "teamwork", "Invoke a team of agents to autonomously tackle large projects.", "/teamwork ")
    )
    private val fallbackMentions = listOf(
        Item("Browse", "Rules", "Browse rules", "@[rules] "),
        Item("Browse", "Conversation", "Search conversations", "@[conversation] "),
        Item("Browse", "Google Drive", "", "@[google-drive] ")
    )
    private val watcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
        override fun afterTextChanged(s: Editable?) {
            if (s == null) return
            val sel = editor.selectionStart.coerceIn(0, s.length)
            if (inToken(s, sel)) { tokenStart = -1; dismiss(); return }
            val text = s.toString()
            var st = sel
            while (st > 0 && !text[st - 1].isWhitespace()) st--
            val tok = text.substring(st, sel)
            val ok = tok.length in 1..48 && (tok.startsWith("/") || tok.startsWith("@")) && (st == 0 || text[st - 1].isWhitespace())
            if (!ok) { tokenStart = -1; dismiss(); return }
            tokenStart = st
            tokenChar = tok.substring(0, 1)
            tokenQuery = tok.substring(1)
            ensureLoaded()
            main.post { showFiltered() }
        }
    }
    fun attach() { editor.addTextChangedListener(watcher) }
    private fun ensureLoaded() {
        if (tokenChar == "/" && commands == null) {
            commands = fallbackCommands
            BridgeClient.requestCommands(context) { json -> main.post { parseCommands(json); if (tokenChar == "/") showFiltered() } }
        } else if (tokenChar == "@" && mentions == null) {
            mentions = fallbackMentions
            BridgeClient.requestMentions(context) { json -> main.post { parseMentions(json); if (tokenChar == "@") showFiltered() } }
        }
    }
    private fun parseCommands(json: String?) {
        try {
            val arr = org.json.JSONObject(json ?: return).optJSONArray("commands") ?: return
            val out = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val name = o.optString("name").trim().trimStart('/')
                if (name.isEmpty()) continue
                val ins = o.optString("insert").ifBlank { "/$name" }.let { if (it.endsWith(" ")) it else "$it " }
                out.add(Item("", name, o.optString("description"), ins))
            }
            if (out.isNotEmpty()) commands = out
        } catch (_: Exception) {}
    }
    private fun parseMentions(json: String?) {
        try {
            val arr = org.json.JSONObject(json ?: return).optJSONArray("mentions") ?: return
            val out = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val rawIns = o.optString("insert")
                if (rawIns.isBlank()) continue
                val ins = if (rawIns.endsWith(" ")) rawIns else "$rawIns "
                out.add(Item(o.optString("group", "Browse"), o.optString("label").ifBlank { o.optString("id") }, o.optString("description"), ins))
            }
            if (out.isNotEmpty()) mentions = out
        } catch (_: Exception) {}
    }
    private fun inToken(ed: Editable, pos: Int): Boolean =
        ComposerTokenUtils.findSpanAt(ed, pos) != null || ComposerTokenUtils.findSpanAt(ed, pos - 1) != null

    private fun showFiltered() {
        if (tokenStart < 0) return
        val ed = editor.text ?: return
        if (inToken(ed, editor.selectionStart.coerceIn(0, ed.length))) { tokenStart = -1; dismiss(); return }
        val source = (if (tokenChar == "/") commands else mentions) ?: return
        val q = tokenQuery.trim().lowercase()
        val filtered = source.filter { q.isEmpty() || it.label.lowercase().contains(q) || it.desc.lowercase().contains(q) }.take(14)
        if (filtered.isEmpty()) { dismiss(); return }
        current = filtered
        val dark = (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
        val fg = if (dark) 0xFFE8EAED.toInt() else 0xFF202124.toInt()
        val muted = if (dark) 0xFF9AA0A6.toInt() else 0xFF5F6368.toInt()
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setCornerRadius(dp(16).toFloat())
                setStroke(dp(1), if (dark) 0xFF3C4043.toInt() else 0xFFE3E3E8.toInt())
                setColor(if (dark) 0xFF202124.toInt() else Color.WHITE)
            }
            setPadding(dp(4), dp(4), dp(4), dp(4))
            elevation = dp(8).toFloat()
        }
        val scroll = ScrollView(context).apply {
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
        }
        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        var lastGroup = ""
        for (item in filtered) {
            if (item.group.isNotEmpty() && item.group != lastGroup) {
                lastGroup = item.group
                list.addView(TextView(context).apply {
                    text = item.group; textSize = 12f; setTextColor(muted)
                    setPadding(dp(14), dp(8), dp(14), dp(4)); typeface = ShellFonts.medium(context)
                })
            }
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                minimumHeight = dp(44)
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(8), dp(14), dp(8))
                isClickable = true
                background = rowBackground(dark)
                setOnClickListener { applyPick(item.insert) }
            }
            row.addView(TextView(context).apply {
                text = if (tokenChar == "/") "/" + item.label else item.label
                textSize = 14f; setTextColor(fg); typeface = ShellFonts.medium(context)
            })
            if (item.desc.isNotBlank()) row.addView(TextView(context).apply {
                text = item.desc; textSize = 12f; setTextColor(muted)
                maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            list.addView(row)
        }
        scroll.addView(list, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        val w = (editor.width.takeIf { it > 0 } ?: (context.resources.displayMetrics.widthPixels - dp(48))).coerceAtLeast(dp(260))
        val loc = IntArray(2)
        editor.getLocationOnScreen(loc)
        val maxH = dp(240).coerceAtMost((loc[1] - dp(12)).coerceAtLeast(dp(120)))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(maxH, View.MeasureSpec.AT_MOST))
        val h = root.measuredHeight.coerceIn(dp(64), maxH)
        dismiss()
        val pw = PopupWindow(root, w, h, false).apply {
            inputMethodMode = PopupWindow.INPUT_METHOD_NEEDED
            isOutsideTouchable = true
            isFocusable = false
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = dp(8).toFloat()
        }
        popup = pw
        try { pw.showAsDropDown(editor, 0, -(h + dp(8))) } catch (_: Exception) { pw.dismiss(); popup = null }
    }
    private fun rowBackground(dark: Boolean): Drawable {
        val ripple = ColorStateList.valueOf(if (dark) 0x33FFFFFF else 0x1A202124)
        val mask = GradientDrawable().apply { setCornerRadius(dp(12).toFloat()); setColor(Color.WHITE) }
        if (Build.VERSION.SDK_INT >= 26) return RippleDrawable(ripple, null, mask)
        val tv = TypedValue()
        return if (context.theme.resolveAttribute(android.R.attr.selectableItemBackground, tv, true)) {
            context.getDrawable(tv.resourceId) ?: ColorDrawable(Color.TRANSPARENT)
        } else ColorDrawable(Color.TRANSPARENT)
    }
    private fun applyPick(ins: String) {
        val ed = editor.text ?: return
        val sel = editor.selectionStart.coerceIn(0, ed.length)
        val st = tokenStart.coerceAtLeast(0)
        val item = current.firstOrNull { it.insert == ins }
        val kind = if (tokenChar == "/") "command" else "mention"
        val value = ins.trimEnd()
        val label = if (kind == "command") "/" + (item?.label ?: value.trimStart('/')) else "@" + (item?.label ?: value.trimStart('@'))
        if (st <= sel) {
            ed.replace(st, sel, ins)
            val spanEnd = (st + value.length).coerceAtMost(ed.length)
            if (spanEnd > st) {
                ed.getSpans(st, spanEnd, ComposerTokenSpan::class.java).forEach { ed.removeSpan(it) }
                ed.setSpan(ComposerTokenSpan(kind, value, label), st, spanEnd, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        editor.setSelection((st + ins.length).coerceAtMost(ed.length))
        tokenStart = -1
        dismiss()
        onPick?.invoke(label)
    }
    fun isShowing(): Boolean = popup?.isShowing == true
    fun dismiss() {
        try { popup?.dismiss() } catch (_: Exception) {}
        popup = null
    }
    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
}
