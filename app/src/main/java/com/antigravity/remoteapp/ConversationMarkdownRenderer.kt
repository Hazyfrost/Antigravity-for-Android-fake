package com.antigravity.remoteapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

internal object ConversationRenderer {

    private fun px(ctx: Context, v: Float): Float = ConvStyle.px(ctx, v)
    private fun dp(ctx: Context, v: Float): Int = ConvStyle.dp(ctx, v)
    private fun lpW(): Int = ViewGroup.LayoutParams.WRAP_CONTENT

    fun copyToClipboard(ctx: Context, text: String) {
        try {
            val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
            cm.setPrimaryClip(ClipData.newPlainText("Antigravity", text))
            Toast.makeText(ctx, "Copied", Toast.LENGTH_SHORT).show()
        } catch (_: Exception) {}
    }

    private fun openLink(ctx: Context, url: String) {
        try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
            if (ctx !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
        } catch (_: Exception) {}
    }

    private fun actionIcon(
        ctx: Context,
        resId: Int,
        desc: String,
        tint: Int = ConvStyle.MUTED,
        sizeDp: Int = 38,
        paddingDp: Float = 10f,
        onClick: (() -> Unit)? = null
    ): ImageView = ImageView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp.toFloat()), dp(ctx, sizeDp.toFloat()))
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        setPadding(dp(ctx, paddingDp), dp(ctx, paddingDp), dp(ctx, paddingDp), dp(ctx, paddingDp))
        setImageResource(resId)
        setColorFilter(tint)
        background = cvgOvalRipple(ctx)
        contentDescription = desc
        isClickable = onClick != null
        if (onClick != null) setOnClickListener { onClick() }
    }

    private class LinkSpan(private val url: String) : ClickableSpan() {
        override fun onClick(widget: View) = openLink(widget.context, url)
        override fun updateDrawState(ds: TextPaint) {
            ds.color = ConvStyle.ACCENT_DARK
            ds.isUnderlineText = false
        }
    }

    private fun buildSpannable(
        ctx: Context,
        runs: JSONArray?,
        baseCssPx: Float,
        hasLinks: BooleanArray
    ): CharSequence {
        if (runs == null) return ""
        val sb = SpannableStringBuilder()
        val density = ctx.resources.displayMetrics.density
        for (i in 0 until runs.length()) {
            val run = runs.optJSONObject(i) ?: continue
            val text = run.optString("t", "")
            if (text.isEmpty()) continue
            val start = sb.length
            sb.append(text)
            val end = sb.length
            if (run.optBoolean("b", false)) {
                sb.setSpan(ConvTypefaceSpan(ConvStyle.semibold(ctx)), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.optBoolean("i", false)) {
                sb.setSpan(StyleSpan(Typeface.ITALIC), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.optBoolean("s", false)) {
                sb.setSpan(StrikethroughSpan(), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.optBoolean("code", false)) {
                sb.setSpan(
                    RoundCodeSpan(density, px(ctx, baseCssPx) * 0.9f),
                    start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
                )
            }
            val link = run.optString("link", "")
            if (link.isNotEmpty() && (link.startsWith("http://", true) || link.startsWith("https://", true) || link.startsWith("mailto:", true))) {
                sb.setSpan(LinkSpan(link), start, end, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE)
                hasLinks[0] = true
            }
        }
        return sb
    }

    private fun styledRunsText(
        ctx: Context,
        runs: JSONArray?,
        baseCssPx: Float,
        color: Int,
        face: Typeface,
        lineExtraCss: Float,
        padTopDp: Float = 0f,
        padBottomDp: Float = 0f,
        padLeftDp: Float = 0f,
        padRightDp: Float = 0f
    ): TextView? {
        if (runs == null || runs.length() == 0) return null
        val hasLinks = booleanArrayOf(false)
        val span = buildSpannable(ctx, runs, baseCssPx, hasLinks)
        if (span.isEmpty()) return null
        return TextView(ctx).apply {
            applyConvType(baseCssPx, color, face, lineExtraCss)
            setText(span, TextView.BufferType.SPANNABLE)
            setPadding(dp(ctx, padLeftDp), dp(ctx, padTopDp), dp(ctx, padRightDp), dp(ctx, padBottomDp))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            if (hasLinks[0]) {
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
            } else {
                setTextIsSelectable(true)
            }
        }
    }

    // ---- User message -------------------------------------------------------

    fun buildUserMessage(
        ctx: Context,
        msg: JSONObject,
        maxBubbleWidthPx: Int,
        onCopy: (String) -> Unit,
        onRevert: (() -> Unit)? = null,
        onEdit: (() -> Unit)? = null
    ): View {
        val text = msg.optString("text", "")
        val time = msg.optString("time", "")
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                bottomMargin = dp(ctx, 2f)
            }
        }
        val bubbleRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
        }
        val bubble = TextView(ctx).apply {
            applyConvType(18.4f, ConvStyle.TEXT, ConvStyle.typeface(ctx), 3.8f)
            this.text = text
            maxWidth = maxBubbleWidthPx
            setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 12f), dp(ctx, 8f))
            background = cvgRoundedBg(ctx, ConvStyle.WHITE, 20f, 1f, ConvStyle.BUBBLE_BORDER)
            elevation = ConvStyle.px(ctx, 1f)
            if (Build.VERSION.SDK_INT >= 28) {
                outlineSpotShadowColor = 0x16000000
                outlineAmbientShadowColor = 0x10000000
            }
            val lineCount = text.count { it == '\n' } + 1
            if (text.length > 230 || lineCount > 6) {
                maxLines = 9
                ellipsize = android.text.TextUtils.TruncateAt.END
                isClickable = true
                var expanded = false
                setOnClickListener {
                    expanded = !expanded
                    maxLines = if (expanded) Int.MAX_VALUE else 9
                    ellipsize = if (expanded) null else android.text.TextUtils.TruncateAt.END
                    requestLayout()
                }
            }
        }
        bubbleRow.addView(bubble)
        outer.addView(bubbleRow)

        val actions = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            setPadding(0, 0, dp(ctx, 2f), 0)
        }
        if (time.isNotBlank()) {
            actions.addView(TextView(ctx).apply {
                applyConvType(14f, ConvStyle.MUTED)
                this.text = time
                setPadding(0, 0, dp(ctx, 3f), 0)
            })
        }
        actions.addView(actionIcon(ctx, R.drawable.ic_content_copy, "Copy message", ConvStyle.MUTED, 38, 10.5f) {
            onCopy(text)
        })
        if (onRevert != null) {
            actions.addView(actionIcon(ctx, R.drawable.ic_undo, "Undo to this point", ConvStyle.MUTED, 38, 10.5f) {
                onRevert.invoke()
            })
        }
        if (onEdit != null) {
            actions.addView(actionIcon(ctx, R.drawable.ic_edit, "Edit message", ConvStyle.MUTED, 38, 10.5f) {
                onEdit.invoke()
            })
        }
        outer.addView(actions)
        return outer
    }

    // ---- Assistant message --------------------------------------------------

    fun buildAssistantMessage(
        ctx: Context,
        msg: JSONObject,
        onCopy: (String) -> Unit,
        onReview: (Int) -> Unit,
        msgKey: String = "",
        expandState: WorkExpandState? = null,
        onOpenFile: ((JSONObject) -> Unit)? = null
    ): View {
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 4f)
                bottomMargin = dp(ctx, 8f)
            }
        }
        val working = msg.optBoolean("working", false)
        val blocks = msg.optJSONArray("blocks") ?: JSONArray()
        val cards = msg.optJSONArray("cards") ?: JSONArray()
        val workedFor = msg.optString("workedFor", "").trim()
        val hasOutputText = blocks.length() > 0 || cards.length() > 0 || msg.optString("text", "").isNotBlank()

        if (working) {
            outer.addView(ConversationWorkUi.buildWorkingSection(ctx, msg, msgKey, expandState, onOpenFile, hasOutputText))
        } else {
            ConversationWorkUi.buildCompletedSection(ctx, msg, msgKey, expandState, onOpenFile, hasOutputText)?.let { outer.addView(it) }
        }

        if (blocks.length() > 0) {
            val blocksHost = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
                setPadding(dp(ctx, 8f), 0, dp(ctx, 8f), 0)
            }
            for (i in 0 until blocks.length()) {
                val block = blocks.optJSONObject(i) ?: continue
                val view = buildBlock(ctx, block) ?: continue
                blocksHost.addView(view)
            }
            outer.addView(blocksHost)
        }

        if (cards.length() > 0) {
            for (i in 0 until cards.length()) {
                val card = cards.optJSONObject(i) ?: continue
                outer.addView(buildChangedFilesCard(ctx, card, i, onReview))
            }
        }

        if (!working && (blocks.length() > 0 || cards.length() > 0 || workedFor.isNotEmpty())) {
            val actions = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL or Gravity.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                    topMargin = dp(ctx, 2f)
                }
            }
            val time = msg.optString("time", "")
            if (time.isNotBlank()) {
                actions.addView(TextView(ctx).apply {
                    applyConvType(14f, ConvStyle.MUTED)
                    text = time
                    setPadding(0, 0, dp(ctx, 3f), 0)
                })
            }
            val copyText = flattenMessageText(msg)
            actions.addView(actionIcon(ctx, R.drawable.ic_content_copy, "Copy response", ConvStyle.MUTED, 38, 10.5f) {
                onCopy(copyText)
            })
            actions.addView(actionIcon(ctx, R.drawable.ic_fork, "Fork conversation", ConvStyle.MUTED, 38, 10.5f) {
                Toast.makeText(ctx, "Fork is available from the conversation list", Toast.LENGTH_SHORT).show()
            })
            var upIcon: ImageView? = null
            var downIcon: ImageView? = null
            var upOn = false
            var downOn = false
            upIcon = actionIcon(ctx, R.drawable.ic_thumb_up, "Good response", ConvStyle.MUTED, 38, 10.5f) {
                upOn = !upOn
                upIcon?.setColorFilter(if (upOn) ConvStyle.ACCENT else ConvStyle.MUTED)
                if (upOn && downOn) {
                    downOn = false
                    downIcon?.setColorFilter(ConvStyle.MUTED)
                }
            }
            downIcon = actionIcon(ctx, R.drawable.ic_thumb_down, "Bad response", ConvStyle.MUTED, 38, 10.5f) {
                downOn = !downOn
                downIcon?.setColorFilter(if (downOn) ConvStyle.ACCENT else ConvStyle.MUTED)
                if (downOn && upOn) {
                    upOn = false
                    upIcon?.setColorFilter(ConvStyle.MUTED)
                }
            }
            actions.addView(upIcon)
            actions.addView(downIcon)
            outer.addView(actions)
        }
        return outer
    }

    private fun flattenMessageText(msg: JSONObject): String {
        val sb = StringBuilder()
        val blocks = msg.optJSONArray("blocks") ?: JSONArray()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            when (b.optString("k")) {
                "code" -> sb.append(b.optString("t")).append("\n\n")
                "hr" -> {}
                "table" -> {
                    val rows = b.optJSONArray("rows") ?: JSONArray()
                    for (r in 0 until rows.length()) {
                        val cells = rows.optJSONArray(r) ?: continue
                        val line = ArrayList<String>()
                        for (c in 0 until cells.length()) line.add(cells.optString(c))
                        sb.append(line.joinToString(" | ")).append("\n")
                    }
                    sb.append("\n")
                }
                else -> {
                    val runs = b.optJSONArray("runs") ?: continue
                    val line = StringBuilder()
                    for (r in 0 until runs.length()) line.append(runs.optJSONObject(r)?.optString("t", "").orEmpty())
                    sb.append(line).append("\n\n")
                }
            }
        }
        val cards = msg.optJSONArray("cards") ?: JSONArray()
        for (i in 0 until cards.length()) {
            val c = cards.optJSONObject(i) ?: continue
            sb.append(c.optString("files")).append(" ").append(c.optString("added")).append(" ").append(c.optString("removed")).append("\n")
        }
        return sb.toString().trim()
    }

    // ---- Markdown blocks ----------------------------------------------------

    private fun buildBlock(ctx: Context, block: JSONObject): View? {
        val k = block.optString("k", "p")
        when (k) {
            "p" -> {
                val tv = styledRunsText(
                    ctx, block.optJSONArray("runs"), 18.4f, ConvStyle.TEXT,
                    ConvStyle.typeface(ctx), 5.8f, padTopDp = 3f, padBottomDp = 3f
                ) ?: return null
                return tv
            }
            "h" -> {
                val level = block.optInt("l", 2).coerceIn(1, 6)
                val size = when (level) {
                    1 -> 24f; 2 -> 20f; 3 -> 18.4f; 4 -> 16.5f; 5 -> 15.5f; else -> 14.5f
                }
                val face = when (level) {
                    1, 2 -> ConvStyle.semibold(ctx)
                    3, 4 -> ConvStyle.medium(ctx)
                    else -> ConvStyle.typeface(ctx)
                }
                val top = if (level <= 2) 16f else 10f
                val bottom = if (level <= 2) 4f else 2f
                return styledRunsText(
                    ctx, block.optJSONArray("runs"), size, ConvStyle.TEXT, face, 3.2f,
                    padTopDp = top, padBottomDp = bottom
                )
            }
            "li" -> return buildListItem(ctx, block)
            "code" -> return buildCodeBlock(ctx, block)
            "quote" -> return buildQuote(ctx, block)
            "table" -> return buildTable(ctx, block)
            "hr" -> return View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f)).apply {
                    topMargin = dp(ctx, 10f); bottomMargin = dp(ctx, 10f)
                }
                setBackgroundColor(ConvStyle.DIVIDER)
            }
            else -> {
                val runs = block.optJSONArray("runs")
                if (runs != null) {
                    return styledRunsText(
                        ctx, runs, 18.4f, ConvStyle.TEXT, ConvStyle.typeface(ctx), 5.8f,
                        padTopDp = 3f, padBottomDp = 3f
                    )
                }
            }
        }
        return null
    }

    private fun buildListItem(ctx: Context, block: JSONObject): View? {
        val level = block.optInt("lvl", 0).coerceIn(0, 5)
        val ordered = block.optBoolean("ord", false)
        val idx = block.optInt("idx", 1).coerceAtLeast(1)
        val hasTask = block.has("task")
        val taskChecked = block.optInt("task", 0) == 1
        val runs = block.optJSONArray("runs") ?: JSONArray()
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 1.5f)
                bottomMargin = dp(ctx, 1.5f)
                marginStart = dp(ctx, level * 16f)
            }
        }
        val markerText = when {
            hasTask -> if (taskChecked) "\u2611" else "\u2610"
            ordered -> "$idx."
            else -> when (level) { 0 -> "\u2022"; 1 -> "\u25E6"; else -> "\u25AA" }
        }
        val marker = TextView(ctx).apply {
            applyConvType(18.4f, if (hasTask && taskChecked) ConvStyle.ACCENT else ConvStyle.TEXT, ConvStyle.typeface(ctx), 5.8f)
            text = markerText
            minWidth = dp(ctx, if (ordered) 24f else 20f)
            gravity = Gravity.TOP or Gravity.END
            setPadding(0, dp(ctx, 3f), dp(ctx, 6f), dp(ctx, 3f))
            layoutParams = LinearLayout.LayoutParams(lpW(), lpW())
        }
        row.addView(marker)
        val content = styledRunsText(
            ctx, runs, 18.4f, ConvStyle.TEXT, ConvStyle.typeface(ctx), 5.8f,
            padTopDp = 3f, padBottomDp = 3f
        )
        if (content != null) {
            content.layoutParams = LinearLayout.LayoutParams(0, lpW(), 1f)
            if (hasTask && taskChecked) content.alpha = 0.55f
            row.addView(content)
        } else {
            row.addView(View(ctx), LinearLayout.LayoutParams(0, dp(ctx, 4f), 1f))
        }
        return row
    }

    private fun buildCodeBlock(ctx: Context, block: JSONObject): View {
        val code = block.optString("t", "")
        val lang = block.optString("lang", "").trim()
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 6f)
                bottomMargin = dp(ctx, 6f)
            }
            background = cvgRoundedBg(ctx, ConvStyle.CODE_BG, 8f, 1f, ConvStyle.CODE_BORDER)
            setPadding(dp(ctx, 10f), dp(ctx, 6f), dp(ctx, 6f), dp(ctx, 10f))
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
        }
        header.addView(TextView(ctx).apply {
            applyConvType(11.5f, ConvStyle.MUTED, ConvStyle.medium(ctx))
            text = lang.uppercase()
            layoutParams = LinearLayout.LayoutParams(0, lpW(), 1f)
            setPadding(dp(ctx, 2f), 0, 0, 0)
        })
        header.addView(actionIcon(ctx, R.drawable.ic_content_copy, "Copy code", ConvStyle.MUTED, 28, 7f) {
            copyToClipboard(ctx, code)
        })
        outer.addView(header)

        val codeView = TextView(ctx).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, px(ctx, 14.5f))
            setTextColor(0xFF24292F.toInt())
            typeface = Typeface.MONOSPACE
            includeFontPadding = false
            setLineSpacing(px(ctx, 4.2f), 1f)
            text = code
            setTextIsSelectable(true)
            setHorizontallyScrolling(true)
            setPadding(dp(ctx, 2f), dp(ctx, 2f), dp(ctx, 6f), dp(ctx, 2f))
            layoutParams = LinearLayout.LayoutParams(lpW(), lpW())
        }
        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            addView(codeView)
        }
        outer.addView(scroll)
        return outer
    }

    private fun buildQuote(ctx: Context, block: JSONObject): View? {
        val runs = block.optJSONArray("runs") ?: return null
        val hasLinks = booleanArrayOf(false)
        val span = buildSpannable(ctx, runs, 18.4f, hasLinks)
        if (span.isEmpty()) return null
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 4f); bottomMargin = dp(ctx, 4f)
            }
            minimumHeight = dp(ctx, 24f)
        }
        outer.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 3f), ViewGroup.LayoutParams.MATCH_PARENT)
            background = cvgRoundedBg(ctx, 0xFFCBD5E1.toInt(), 1.5f)
        })
        val tv = TextView(ctx).apply {
            applyConvType(18.4f, 0xFF4A4E55.toInt(), Typeface.create(ConvStyle.typeface(ctx), Typeface.ITALIC), 5.4f)
            setText(span, TextView.BufferType.SPANNABLE)
            setPadding(dp(ctx, 12f), dp(ctx, 2f), 0, dp(ctx, 2f))
            layoutParams = LinearLayout.LayoutParams(0, lpW(), 1f)
            if (hasLinks[0]) {
                movementMethod = LinkMovementMethod.getInstance()
                highlightColor = Color.TRANSPARENT
            } else {
                setTextIsSelectable(true)
            }
        }
        outer.addView(tv)
        return outer
    }

    private fun buildTable(ctx: Context, block: JSONObject): View? {
        val rows = block.optJSONArray("rows") ?: return null
        if (rows.length() == 0) return null
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 6f); bottomMargin = dp(ctx, 6f)
            }
            background = cvgRoundedBg(ctx, 0xFFFAFBFC.toInt(), 8f, 1f, ConvStyle.CARD_BORDER)
            clipToOutline = true
        }
        for (r in 0 until rows.length()) {
            val cells = rows.optJSONArray(r) ?: continue
            if (r > 0) {
                outer.addView(View(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(ctx, 1f))
                    setBackgroundColor(ConvStyle.DIVIDER)
                })
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            }
            for (c in 0 until cells.length()) {
                val cellText = cells.optString(c, "")
                row.addView(TextView(ctx).apply {
                    applyConvType(14.5f, ConvStyle.TEXT, if (r == 0) ConvStyle.semibold(ctx) else ConvStyle.typeface(ctx), 3.2f)
                    text = cellText
                    setPadding(dp(ctx, 8f), dp(ctx, 6f), dp(ctx, 8f), dp(ctx, 6f))
                    layoutParams = LinearLayout.LayoutParams(0, lpW(), 1f)
                })
            }
            outer.addView(row)
        }
        return outer
    }

    // ---- Changed files card -------------------------------------------------

    private fun buildChangedFilesCard(
        ctx: Context,
        card: JSONObject,
        index: Int,
        onReview: (Int) -> Unit
    ): View {
        val files = card.optString("files", "Files changed").ifBlank { "Files changed" }
        val added = card.optString("added", "")
        val removed = card.optString("removed", "")
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW()).apply {
                topMargin = dp(ctx, 6f)
            }
            minimumHeight = dp(ctx, 46f)
            setPadding(dp(ctx, 12f), dp(ctx, 8f), dp(ctx, 8f), dp(ctx, 8f))
            background = cvgRippleBg(ctx, ConvStyle.WHITE, 12f, 0x14000000, 1f, ConvStyle.CARD_BORDER)
            isClickable = true
            setOnClickListener { onReview(index) }
        }
        val left = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, lpW(), 1f)
        }
        left.addView(TextView(ctx).apply {
            applyConvType(15f, ConvStyle.SECONDARY, ConvStyle.typeface(ctx))
            text = files
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (added.isNotBlank()) {
            left.addView(TextView(ctx).apply {
                applyConvType(15f, ConvStyle.GREEN, ConvStyle.medium(ctx))
                text = added
                setPadding(dp(ctx, 6f), 0, 0, 0)
            })
        }
        if (removed.isNotBlank()) {
            left.addView(TextView(ctx).apply {
                applyConvType(15f, ConvStyle.RED, ConvStyle.medium(ctx))
                text = removed
                setPadding(dp(ctx, 4f), 0, 0, 0)
            })
        }
        left.addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 16f), dp(ctx, 16f)).apply { marginStart = dp(ctx, 3f) }
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(ConvStyle.MUTED)
            scaleType = ImageView.ScaleType.FIT_CENTER
        })
        row.addView(left)

        val review = TextView(ctx).apply {
            applyConvType(14f, ConvStyle.TEXT_SOFT, ConvStyle.medium(ctx))
            text = "Review"
            compoundDrawablePadding = dp(ctx, 4f)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_review, 0, 0, 0)
            compoundDrawableTintList = ColorStateList.valueOf(ConvStyle.SECONDARY)
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 9f), dp(ctx, 5f), dp(ctx, 9f), dp(ctx, 5f))
            background = cvgRippleBg(ctx, 0xFFF8F9FA.toInt(), 8f, 0x18000000, 1f, 0xFFDADCE0.toInt())
            isClickable = true
            setOnClickListener { onReview(index) }
        }
        row.addView(review)
        return row
    }

    // ---- Welcome / status ---------------------------------------------------

    fun buildWelcome(ctx: Context, firstName: String): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            setPadding(dp(ctx, 24f), dp(ctx, 168f), dp(ctx, 24f), dp(ctx, 24f))
        }
        root.addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 68f), dp(ctx, 68f))
            setImageResource(R.drawable.ag_logo_gray)
            scaleType = ImageView.ScaleType.FIT_CENTER
            adjustViewBounds = true
            contentDescription = null
        })
        val greeting = if (firstName.isNotBlank()) {
            "Hey $firstName, what should we build today?"
        } else {
            "Hey, what should we build today?"
        }
        root.addView(TextView(ctx).apply {
            applyConvType(22f, ConvStyle.TEXT, ConvStyle.medium(ctx), 6.5f)
            text = greeting
            gravity = Gravity.CENTER
            setPadding(dp(ctx, 10f), dp(ctx, 14f), dp(ctx, 10f), 0)
        })
        return root
    }

    fun buildStatus(ctx: Context, message: String, showSpinner: Boolean): View {
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, lpW())
            setPadding(dp(ctx, 24f), dp(ctx, 172f), dp(ctx, 24f), dp(ctx, 24f))
        }
        if (showSpinner) {
            root.addView(ProgressBar(ctx, null, android.R.attr.progressBarStyleSmall).apply {
                isIndeterminate = true
                indeterminateTintList = ColorStateList.valueOf(ConvStyle.ACCENT)
                layoutParams = LinearLayout.LayoutParams(dp(ctx, 22f), dp(ctx, 22f))
            })
        }
        if (message.isNotBlank()) {
            root.addView(TextView(ctx).apply {
                applyConvType(15f, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3f)
                text = message
                gravity = Gravity.CENTER
                setPadding(0, if (showSpinner) dp(ctx, 12f) else 0, 0, 0)
            })
        }
        return root
    }
}
