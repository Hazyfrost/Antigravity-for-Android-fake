package com.antigravity.remoteapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

class ConversationSidePanelView(context: Context) : FrameLayout(context) {
    var onClose: (() -> Unit)? = null
    var onOpenFile: ((String, String) -> Unit)? = null
    var onInsertMention: ((String) -> Unit)? = null
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val content = LinearLayout(context)
    private val scroll = ScrollView(context)
    private var conversationId = ""
    private var cwd = ""
    private var screen = "home"
    private var folderPath = ""
    private var detailId = ""
    private var downX = 0f
    private var downY = 0f
    private var swiping = false
    private var screenTitle = "Conversation tools"
    init {
        setBackgroundColor(Color.WHITE)
        visibility = View.GONE
        clipChildren = false
        val root = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT) }
        val header = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), dp(12), dp(12), dp(12)) }
        header.addView(TextView(context).apply {
            text = "✕"
            textSize = 18f
            setTextColor(0xFF5F6368.toInt())
            setPadding(dp(8), dp(4), dp(10), dp(4))
            setOnClickListener { onClose?.invoke() }
        })
        val titles = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        titleView.text = screenTitle; titleView.textSize = 18f; titleView.setTextColor(0xFF202124.toInt()); titleView.typeface = ShellFonts.medium(context)
        subtitleView.textSize = 12f; subtitleView.setTextColor(0xFF5F6368.toInt())
        titles.addView(titleView); titles.addView(subtitleView)
        header.addView(titles, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(header)
        root.addView(View(context).apply { setBackgroundColor(0xFFE8EAED.toInt()); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1) })
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(12), dp(12), dp(12), dp(24))
        scroll.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        addView(root)
    }
    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()
    private fun tv(s: String, sp: Float, c: Int, bold: Boolean = false) = TextView(context).apply {
        text = s; textSize = sp; setTextColor(c); if (bold) typeface = ShellFonts.medium(context); includeFontPadding = false
    }
    fun isOpen(): Boolean = visibility == View.VISIBLE && translationX < width * 0.6f
    fun open(cid: String, cwdPath: String = "") {
        conversationId = cid
        cwd = cwdPath
        translationX = 0f
        showScreen("home")
        visibility = View.VISIBLE
        translationX = resources.displayMetrics.widthPixels.toFloat()
        animate().translationX(0f).setDuration(240).start()
    }
    fun close() {
        animate().cancel()
        animate().translationX(resources.displayMetrics.widthPixels.toFloat()).setDuration(200).withEndAction { visibility = View.GONE }.start()
        onClose?.invoke()
    }
    fun goBack(): Boolean {
        if (visibility != View.VISIBLE) return false
        when (screen) {
            "home" -> close()
            "folder" -> if (folderPath.isNotBlank()) { folderPath = parentOf(folderPath); loadFolder() } else showScreen("home")
            "detail" -> showScreen("subagents")
            else -> showScreen("home")
        }
        return true
    }
    private fun parentOf(p: String): String {
        val s = p.trimEnd('/', '\\')
        val i = maxOf(s.lastIndexOf('/'), s.lastIndexOf('\\'))
        return if (i > 0) s.substring(0, i) else if (i == 0) s.substring(0, 1) else ""
    }
    private fun showScreen(name: String) {
        screen = name
        content.removeAllViews()
        when (name) {
            "home" -> buildHome()
            "recent" -> buildRecent()
            "folder" -> { screenTitle = "Session folder"; subtitleView.text = folderPath.ifBlank { "Computer files" }; loadFolder() }
            "subagents" -> buildSubagents()
            "detail" -> buildDetail()
        }
        titleView.text = screenTitle
    }
    private fun buildHome() {
        screenTitle = "Conversation tools"
        subtitleView.text = ""
        addMenuRow("Recent files", "Files recently edited by the agent") { showScreen("recent") }
        addMenuRow("Open session folder", "Browse files on your computer") { folderPath = ""; showScreen("folder") }
        addMenuRow("Subagents", "Recent subagent tasks and status") { showScreen("subagents") }
    }
    private fun addMenuRow(title: String, sub: String, onClick: () -> Unit) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(14), dp(12), dp(14))
            background = shellRoundedBg(0xFFF7F8FA.toInt(), dp(18).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(title, 15.5f, 0xFF202124.toInt(), true))
        col.addView(tv(sub, 12.5f, 0xFF5F6368.toInt()).apply { setPadding(0, dp(3), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(tv("\u203A", 22f, 0xFF9AA0A6.toInt()))
        content.addView(row)
    }
    private fun buildRecent() {
        screenTitle = "Recent files"
        subtitleView.text = "Files edited by the agent"
        content.addView(tv("Loading...", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(8), 0, 0) })
        BridgeClient.requestRecentFiles(context, conversationId.ifBlank { null }, 50) { json -> post { renderRecent(json) } }
    }
    private fun renderRecent(json: String?) {
        if (screen != "recent") return
        content.removeAllViews()
        val arr = try { JSONObject(json ?: "").optJSONArray("files") } catch (_: Exception) { null }
        if (arr == null || arr.length() == 0) {
            content.addView(tv("No recent files", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(12), 0, 0) })
            return
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val path = o.optString("path")
            if (path.isBlank()) continue
            val name = o.optString("name").ifBlank { path.substringAfterLast('/').substringAfterLast('\\') }
            addFileRow(name, path, o.optLong("size", 0L))
        }
    }
    private fun addFileRow(name: String, path: String, size: Long) {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = shellRoundedBg(0xFFF7F8FA.toInt(), dp(14).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
            setOnClickListener { onOpenFile?.invoke(path, name) }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(tv(name, 14.5f, 0xFF202124.toInt(), true))
        col.addView(tv(path, 11.5f, 0xFF80868B.toInt()).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.MIDDLE })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        if (size > 0) row.addView(tv(formatSize(size), 11.5f, 0xFF80868B.toInt()).apply { setPadding(dp(8), 0, 0, 0) })
        row.setOnLongClickListener { showFileActions(name, path); true }
        content.addView(row)
    }
    private fun showFileActions(name: String, path: String) {
        android.app.AlertDialog.Builder(context).setTitle(name).setItems(arrayOf("Mentions", "Copy path")) { _, w ->
            if (w == 0) {
                onInsertMention?.invoke(path)
                Toast.makeText(context, "\u5df2\u5728\u8f93\u5165\u6846\u4e2d\u63d0\u53ca\u8be5\u6587\u4ef6", Toast.LENGTH_SHORT).show()
            } else {
                val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                cm.setPrimaryClip(ClipData.newPlainText("path", path))
                Toast.makeText(context, "Path copied", Toast.LENGTH_SHORT).show()
            }
        }.show()
    }
    private fun formatSize(b: Long): String = when {
        b >= 1048576 -> String.format("%.1f MB", b / 1048576.0)
        b >= 1024 -> String.format("%.1f KB", b / 1024.0)
        else -> "$b B"
    }
    private fun loadFolder() {
        subtitleView.text = folderPath.ifBlank { cwd }.ifBlank { "Computer files" }
        content.removeAllViews()
        content.addView(tv("Loading...", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(8), 0, 0) })
        BridgeClient.requestSessionTree(context, conversationId.ifBlank { null }, folderPath.ifBlank { null }, cwd.ifBlank { null }) { json ->
            post {
                if (screen != "folder") return@post
                content.removeAllViews()
                try {
                    val obj = JSONObject(json ?: "")
                    if (!obj.optBoolean("ok", true)) {
                        content.addView(tv(obj.optString("error", "Unable to open folder"), 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(12), 0, 0) })
                        return@post
                    }
                    val currentPath = obj.optString("path").ifBlank { folderPath }
                    if (folderPath.isBlank() && currentPath.isNotBlank()) folderPath = currentPath
                    subtitleView.text = currentPath
                    val entries = obj.optJSONArray("entries") ?: JSONArray()
                    if (entries.length() == 0) {
                        content.addView(tv("Empty folder", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(12), 0, 0) })
                        return@post
                    }
                    for (i in 0 until entries.length()) {
                        val o = entries.optJSONObject(i) ?: continue
                        val name = o.optString("name")
                        val path = o.optString("path").ifBlank { join(folderPath, name) }
                        if (path.isBlank()) continue
                        if (o.optBoolean("dir", false) || o.optString("type") == "dir") {
                            val row = LinearLayout(context).apply {
                                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                                setPadding(dp(12), dp(11), dp(12), dp(11))
                                background = shellRoundedBg(0xFFF1F3F4.toInt(), dp(12).toFloat())
                                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                                setOnClickListener { folderPath = path; loadFolder() }
                            }
                            row.addView(tv("Folder  " + name, 14.5f, 0xFF202124.toInt(), true), LinearLayout.LayoutParams(0, -2, 1f))
                            row.addView(tv("\u203A", 18f, 0xFF80868B.toInt()))
                            content.addView(row)
                        } else {
                            addFileRow(name, path, o.optLong("size", 0L))
                        }
                    }
                } catch (_: Exception) {
                    content.addView(tv("Unable to open folder", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(12), 0, 0) })
                }
            }
        }
    }
    private fun join(base: String, name: String): String {
        if (base.isBlank()) return name
        return if (base.endsWith("/") || base.endsWith("\\")) base + name else base + "/" + name
    }
    private fun buildSubagents() {
        screenTitle = "Subagents"
        subtitleView.text = "Recent subagent tasks"
        content.addView(tv("Loading...", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(8), 0, 0) })
        fetchSubagents(conversationId.ifBlank { null }, false)
    }
    private fun fetchSubagents(cid: String?, retried: Boolean) {
        BridgeClient.requestSubagents(context, cid, 30) { json ->
            post {
                if (screen != "subagents") return@post
                val arr = try { JSONObject(json ?: "").optJSONArray("tasks") } catch (_: Exception) { null }
                if ((arr == null || arr.length() == 0) && !retried && cid != null) { fetchSubagents(null, true); return@post }
                renderSubagents(arr ?: JSONArray())
            }
        }
    }
    private fun renderSubagents(arr: JSONArray) {
        content.removeAllViews()
        if (arr.length() == 0) {
            content.addView(tv("No subagents yet", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(12), 0, 0) })
            return
        }
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val id = o.optString("id").ifBlank { o.optString("conversationId") }
            if (id.isBlank()) continue
            val status = o.optString("status", "stopped")
            val running = status.equals("running", true)
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(12), dp(11), dp(12), dp(11))
                background = shellRoundedBg(0xFFF7F8FA.toInt(), dp(14).toFloat())
                layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(7) }
                setOnClickListener { detailId = id; showScreen("detail") }
            }
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            val title = o.optString("title").ifBlank { o.optString("role") }.ifBlank { "(subagent)" }
            col.addView(tv(title, 14.2f, 0xFF202124.toInt(), true))
            val sub = o.optString("summary").ifBlank { o.optString("role") }
            if (sub.isNotBlank()) col.addView(tv(sub, 11.8f, 0xFF5F6368.toInt()).apply { maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END; setPadding(0, dp(2), 0, 0) })
            row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(tv(status.replaceFirstChar { it.uppercase() }, 11.5f, if (running) 0xFF188038.toInt() else 0xFF5F6368.toInt(), true).apply {
                background = shellRoundedBg(if (running) 0xFFE6F4EA.toInt() else 0xFFE8EAED.toInt(), dp(99).toFloat())
                setPadding(dp(8), dp(4), dp(8), dp(4))
            })
            content.addView(row)
        }
    }
    private fun buildDetail() {
        screenTitle = "Subagent"
        subtitleView.text = detailId
        content.addView(tv("Loading...", 13.5f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(8), 0, 0) })
        BridgeClient.requestSubagentDetail(context, detailId) { json -> post { if (screen == "detail") renderDetail(json) } }
    }
    private fun renderDetail(json: String?) {
        content.removeAllViews()
        val obj = try { JSONObject(json ?: "") } catch (_: Exception) { null }
        if (obj == null) { content.addView(tv("Unable to load subagent", 13f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(10), 0, 0) }); return }
        val task = obj.optJSONObject("task") ?: JSONObject()
        val status = task.optString("status", "unknown")
        val running = status.equals("running", true)
        val head = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(12), dp(14), dp(12))
            background = shellRoundedBg(0xFFF7F8FA.toInt(), dp(16).toFloat())
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) }
        }
        head.addView(tv(task.optString("title").ifBlank { "(subagent)" }, 16f, 0xFF202124.toInt(), true))
        val meta = listOf(status, task.optString("role"), detailId).filter { it.isNotBlank() }.joinToString(" \u00B7 ")
        head.addView(tv(meta, 12f, 0xFF5F6368.toInt()).apply { setPadding(0, dp(4), 0, 0) })
        if (running) {
            val stop = tv("Stop subagent", 13f, Color.WHITE, true).apply {
                gravity = Gravity.CENTER; setPadding(dp(12), dp(9), dp(12), dp(9))
                background = shellRoundedBg(0xFFD93025.toInt(), dp(12).toFloat())
                setOnClickListener { stopSubagent(detailId) }
            }
            head.addView(stop, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
        }
        content.addView(head)
        val thinking = obj.optJSONArray("thinking")
        if (thinking != null && thinking.length() > 0) {
            content.addView(sectionLabel("Thinking"))
            for (i in 0 until minOf(thinking.length(), 20)) {
                val text = (thinking.opt(i) as? String ?: thinking.optJSONObject(i)?.optString("text") ?: "").trim()
                if (text.isBlank()) continue
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = shellRoundedBg(0xFFF1F3F4.toInt(), dp(12).toFloat())
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                }
                row.addView(tv(text.take(800), 12.5f, 0xFF3C4043.toInt()))
                content.addView(row)
            }
        }
        val steps = obj.optJSONArray("steps")
        if (steps != null && steps.length() > 0) {
            content.addView(sectionLabel("Steps"))
            for (i in 0 until minOf(steps.length(), 40)) {
                val st = steps.optJSONObject(i) ?: continue
                val text = st.optString("text").trim(); if (text.isBlank()) continue
                val label = listOf(st.optString("type"), st.optString("role"), st.optString("status")).filter { it.isNotBlank() }.joinToString(" \u00B7 ")
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; setPadding(dp(12), dp(9), dp(12), dp(9))
                    background = shellRoundedBg(0xFFF7F8FA.toInt(), dp(12).toFloat())
                    layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) }
                }
                if (label.isNotBlank()) row.addView(tv(label, 11.5f, 0xFF80868B.toInt(), true))
                row.addView(tv(text.take(800), 12.5f, 0xFF3C4043.toInt()).apply { setPadding(0, dp(3), 0, 0) })
                content.addView(row)
            }
        }
        if ((thinking == null || thinking.length() == 0) && (steps == null || steps.length() == 0)) {
            content.addView(tv(task.optString("summary").ifBlank { "No details available" }, 13f, 0xFF5F6368.toInt()).apply { setPadding(dp(8), dp(10), 0, 0) })
        }
    }
    private fun sectionLabel(s: String) = tv(s, 13.5f, 0xFF202124.toInt(), true).apply { setPadding(dp(4), dp(10), 0, dp(6)) }
    private fun stopSubagent(id: String) {
        BridgeClient.requestStopSubagent(context, id) { json ->
            post {
                val ok = try { JSONObject(json ?: "").optBoolean("ok", false) } catch (_: Exception) { false }
                Toast.makeText(context, if (ok) "Subagent stopped" else "Could not stop subagent", Toast.LENGTH_SHORT).show()
                if (screen == "detail") buildDetail()
            }
        }
    }
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY; swiping = false }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX; val dy = ev.rawY - downY
                if (!swiping && dx > dp(24) && dx > kotlin.math.abs(dy) * 1.5f) { swiping = true; animate().cancel() }
                if (swiping) { translationX = dx.coerceAtLeast(0f); return true }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (swiping) {
                    swiping = false
                    if (ev.rawX - downX > width * 0.22f) close() else animate().translationX(0f).setDuration(160).start()
                    return true
                }
            }
        }
        return super.dispatchTouchEvent(ev)
    }
}
