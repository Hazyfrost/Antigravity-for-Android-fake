package com.antigravity.remoteapp

import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface

/**
 * Dependency-free ANSI/VT chunk parser for terminal output:
 *  - strips OSC sequences and non-SGR CSI controls
 *  - tracks SGR foreground colors (30-37, 90-97) and bold across chunks
 *  - handles carriage return overwrite and bounded line count
 */
class AnsiTerminalBuffer(private val maxLines: Int = 2000, private val maxLineChars: Int = 4096) {
    private val lines = ArrayList<Spanned>(maxLines + 1)
    private val curChars = StringBuilder()
    private val curStyles = ArrayList<Int>()
    private var cursor = 0
    private var pending = ""
    private var fgColor = 0
    private var bold = false
    var version: Long = 0L
        private set

    init {
        lines.add(buildSpanned())
    }

    fun clear() {
        lines.clear()
        curChars.setLength(0)
        curStyles.clear()
        cursor = 0
        pending = ""
        lines.add(buildSpanned())
        version++
    }

    fun lineCount(): Int = lines.size
    fun getLine(index: Int): Spanned = if (index in lines.indices) lines[index] else buildSpanned()

    /** Feeds a raw chunk; returns true when display lines changed. */
    fun append(raw: String): Boolean {
        if (raw.isEmpty()) return false
        val data = pending + raw
        pending = ""
        var i = 0
        var changed = false
        while (i < data.length) {
            val ch = data[i]
            if (ch == '\u001b') {
                if (i + 1 >= data.length) { pending = data.substring(i); break }
                val next = data[i + 1]
                if (next == ']') {
                    // OSC: terminate by BEL or ESC \
                    var j = i + 2
                    var found = false
                    while (j < data.length) {
                        if (data[j] == '\u0007') { j++; found = true; break }
                        if (data[j] == '\u001b' && j + 1 < data.length && data[j + 1] == '\\') { j += 2; found = true; break }
                        j++
                    }
                    if (!found) { pending = data.substring(i); break }
                    i = j
                    continue
                }
                if (next == '[') {
                    var j = i + 2
                    while (j < data.length && (data[j] in '0'..'9' || data[j] in ';'..'?')) j++
                    if (j >= data.length) { pending = data.substring(i); break }
                    val finalByte = data[j]
                    if (finalByte in '@'..'~') {
                        if (finalByte == 'm') applySgr(data.substring(i + 2, j))
                        i = j + 1
                        continue
                    }
                    // Malformed sequence: drop ESC [
                    i += 2
                    continue
                }
                // Other two-byte escape
                i += 2
                continue
            }
            when (ch) {
                '\r' -> cursor = 0
                '\n' -> newLine()
                '\b' -> if (cursor > 0) cursor--
                '\t' -> {
                    val spaces = 4 - (cursor % 4)
                    repeat(spaces) { putChar(' ') }
                }
                else -> if (ch.code >= 0x20 || ch == '\u0000') {
                    if (ch.code >= 0x20) putChar(ch)
                }
            }
            i++
            changed = true
        }
        if (changed) {
            lines[lines.size - 1] = buildSpanned()
            version++
        }
        return changed
    }

    private fun styleFlag(): Int = (fgColor and 0xFFFFFF) or (if (bold) 0x01000000 else 0)

    private fun putChar(c: Char) {
        if (curChars.length >= maxLineChars) {
            if (cursor >= maxLineChars) return
            // replace at bounded line end
        }
        if (cursor < curChars.length) {
            curChars.setCharAt(cursor, c)
            curStyles[cursor] = styleFlag()
        } else {
            while (curChars.length < cursor && curChars.length < maxLineChars) {
                curChars.append(' ')
                curStyles.add(styleFlag())
            }
            if (curChars.length < maxLineChars) {
                curChars.append(c)
                curStyles.add(styleFlag())
            }
        }
        cursor++
    }

    private fun newLine() {
        lines[lines.size - 1] = buildSpanned()
        curChars.setLength(0)
        curStyles.clear()
        cursor = 0
        lines.add(buildSpanned())
        while (lines.size > maxLines) lines.removeAt(0)
    }

    private fun applySgr(params: String) {
        if (params.isEmpty()) { fgColor = 0; bold = false; return }
        val parts = params.replace(':', ';').split(';')
        for (p in parts) {
            val v = p.toIntOrNull() ?: 0
            when {
                v == 0 -> { fgColor = 0; bold = false }
                v == 1 -> bold = true
                v == 22 -> bold = false
                v == 39 -> fgColor = 0
                v in 30..37 -> fgColor = ANSI_COLORS[v - 30]
                v in 90..97 -> fgColor = ANSI_BRIGHT[v - 90]
            }
        }
    }

    private fun buildSpanned(): Spanned {
        val sb = SpannableStringBuilder()
        val text = curChars.toString()
        sb.append(text)
        var i = 0
        while (i < curStyles.size && i < text.length) {
            val flag = curStyles[i]
            var j = i + 1
            while (j < curStyles.size && curStyles[j] == flag) j++
            val color = flag and 0xFFFFFF
            val isBold = (flag and 0x01000000) != 0
            if (color != 0) {
                sb.setSpan(ForegroundColorSpan(color), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (isBold) {
                sb.setSpan(StyleSpan(Typeface.BOLD), i, j, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            i = j
        }
        return sb
    }

    companion object {
        private val ANSI_COLORS = intArrayOf(
            0, 0xFFCC0000.toInt(), 0xFF4E9A06.toInt(), 0xFFC4A000.toInt(),
            0xFF3465A4.toInt(), 0xFF75507B.toInt(), 0xFF06989A.toInt(), 0xFFD3D7CF.toInt()
        )
        private val ANSI_BRIGHT = intArrayOf(
            0xFF7F7F7F.toInt(), 0xFFEF2929.toInt(), 0xFF8AE234.toInt(), 0xFFFCE94F.toInt(),
            0xFF729FCF.toInt(), 0xFFAD7FA8.toInt(), 0xFF34E2E2.toInt(), 0xFFFFFFFF.toInt()
        )
    }
}
