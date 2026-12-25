package com.antigravity.remoteapp

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.text.Editable
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ReplacementSpan
import android.widget.EditText
import org.json.JSONArray
import org.json.JSONObject

class ComposerTokenSpan(val kind: String, val value: String, val label: String) : ReplacementSpan() {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ComposerTokenSpan) return false
        return kind == other.kind && value == other.value && label == other.label
    }

    override fun hashCode(): Int {
        var result = kind.hashCode()
        result = 31 * result + value.hashCode()
        result = 31 * result + label.hashCode()
        return result
    }

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int {
        val pad = (paint.textSize * 0.5f).toInt().coerceAtLeast(8)
        return paint.measureText(label).toInt() + pad * 2
    }

    override fun draw(
        canvas: Canvas, text: CharSequence?, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint
    ) {
        val origColor = paint.color
        val origTypeface = paint.typeface
        val pad = (paint.textSize * 0.5f).toInt().coerceAtLeast(8)
        val w = paint.measureText(label).toInt() + pad * 2
        val inset = (((bottom - top) - paint.textSize * 1.3f) / 2f).coerceAtLeast(0f)
        val radius = paint.textSize * 0.45f
        // Blue rounded chip (was dark): light blue fill + Google blue text for / commands and @ mentions.
        paint.color = 0xFFD3E3FD.toInt()
        canvas.drawRoundRect(RectF(x, top + inset, x + w, bottom - inset), radius, radius, paint)
        paint.color = 0xFF0B57D0.toInt()
        canvas.drawText(label, x + pad, y.toFloat(), paint)
        paint.color = origColor
        paint.typeface = origTypeface
    }
}

object ComposerTokenUtils {

    data class TokenHit(val span: ComposerTokenSpan, val start: Int, val end: Int)

    private fun hits(editable: Editable): List<TokenHit> {
        val out = ArrayList<TokenHit>()
        for (sp in editable.getSpans(0, editable.length, ComposerTokenSpan::class.java)) {
            val st = editable.getSpanStart(sp)
            val en = editable.getSpanEnd(sp)
            if (st >= 0 && en > st) out.add(TokenHit(sp, st, en))
        }
        return out.sortedBy { it.start }
    }

    fun collectTokens(editable: Editable): JSONArray {
        val arr = JSONArray()
        for (hit in hits(editable)) {
            val o = JSONObject()
            o.put("kind", hit.span.kind)
            o.put("value", hit.span.value)
            o.put("label", hit.span.label)
            o.put("start", hit.start)
            o.put("end", hit.end)
            arr.put(o)
        }
        return arr
    }

    fun findSpanAt(editable: Editable, pos: Int): TokenHit? =
        hits(editable).firstOrNull { pos >= it.start && pos <= it.end }

    fun deleteTokenAt(editable: Editable, hit: TokenHit) {
        val len = editable.length
        val st = hit.start.coerceIn(0, len)
        val en = hit.end.coerceIn(st, len)
        val end = if (en < len && editable[en] == ' ') en + 1 else en
        editable.delete(st, end)
    }

    fun restoreTokens(editor: EditText, text: String, tokensJson: String?) {
        val builder = SpannableStringBuilder(text)
        if (!tokensJson.isNullOrBlank()) {
            try {
                val arr = JSONArray(tokensJson)
                val len = builder.length
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val st = o.optInt("start", -1).coerceIn(0, len)
                    val en = o.optInt("end", -1).coerceIn(st, len)
                    if (en <= st) continue
                    val span = ComposerTokenSpan(
                        o.optString("kind"),
                        o.optString("value"),
                        o.optString("label")
                    )
                    builder.setSpan(span, st, en, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            } catch (_: Exception) {}
        }
        editor.setText(builder)
        editor.setSelection(editor.text?.length ?: builder.length)
    }
}
