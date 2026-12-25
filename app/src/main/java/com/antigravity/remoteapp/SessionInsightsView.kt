package com.antigravity.remoteapp

import android.content.Context
import android.text.TextUtils
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

internal fun renderInsights(context: Context, palette: ShellPalette, box: LinearLayout, json: String?) {
    box.removeAllViews()
    val obj = try { if (json.isNullOrBlank()) null else JSONObject(json) } catch (_: Exception) { null }
    fun tv(s: String, sp: Float, c: Int, bold: Boolean = false) = TextView(context).apply {
        text = s; setTextColor(c); setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        if (bold) typeface = ShellFonts.medium(context)
        includeFontPadding = false
    }
    if (obj == null) { box.addView(tv("No session data available.", 12.5f, palette.textSecondary)); return }
    fun getArr(vararg ks: String): JSONArray { for (k in ks) obj.optJSONArray(k)?.let { return it }; return JSONArray() }
    fun items(a: JSONArray, fields: List<String>): List<Pair<String, String>> = (0 until a.length()).map { i ->
        val o = a.opt(i)
        if (o is JSONObject) {
            val main = fields.firstNotNullOfOrNull { k -> o.optString(k).takeIf { it.isNotBlank() } } ?: ""
            val sub = o.optString("path").ifBlank { o.optString("filePath") }.ifBlank { o.optString("description") }.ifBlank { o.optString("status") }
            main to sub
        } else o.toString() to ""
    }
    fun section(title: String, list: List<Pair<String, String>>) {
        val sec = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.shellDp(6), 0, context.shellDp(8)) }
        sec.addView(tv("$title  ${list.size}", 12.5f, palette.textSecondary, true))
        val rows = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        sec.addView(rows)
        var open = false
        fun fill() {
            rows.removeAllViews()
            if (list.isEmpty()) { rows.addView(tv("None", 12.5f, palette.textSecondary).apply { setPadding(0, context.shellDp(6), 0, 0) }); return }
            (if (open) list else list.take(4)).forEach { (a, b) ->
                val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL; setPadding(0, context.shellDp(6), 0, 0) }
                col.addView(tv(a.ifBlank { "(unnamed)" }, 13.2f, palette.text))
                if (b.isNotBlank()) col.addView(tv(b, 11.3f, palette.textSecondary).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, context.shellDp(2), 0, 0) })
                rows.addView(col)
            }
        }
        fill()
        if (list.size > 4) sec.addView(tv("See all", 12.2f, palette.accent, true).apply {
            setPadding(0, context.shellDp(8), 0, 0)
            setOnClickListener { open = !open; text = if (open) "Show less" else "See all"; fill() }
        })
        box.addView(sec)
        box.addView(LinearLayout(context).apply { setBackgroundColor(palette.divider); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1) })
    }
    section("Background Tasks", items(getArr("tasks", "backgroundTasks"), listOf("title", "name", "command")))
    section("Modified Files", items(getArr("modifiedFiles", "files"), listOf("name", "path", "filePath")))
    section("Uploads", items(getArr("uploads"), listOf("name", "title", "path")))
    section("Skills Used", items(getArr("skillsUsed", "skills"), listOf("name", "id")))
}
