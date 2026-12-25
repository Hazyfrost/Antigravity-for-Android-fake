package com.antigravity.remoteapp

import android.content.Context
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject

/** Instant native Automations / Plugins shell rendered from the bundled + saved phone UI cache. */
class PreloadedTabsView(context: Context) : LinearLayout(context) {
    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette()
        }

    private val scrollView = ScrollView(context)
    private val content = LinearLayout(context)
    private var lastData: JSONObject? = null

    init {
        orientation = VERTICAL
        visibility = View.GONE
        background = shellRoundedBg(palette.background, 0f)
        clipToPadding = false
        scrollView.isFillViewport = true
        scrollView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        scrollView.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        content.orientation = VERTICAL
        content.setPadding(context.shellDp(16), context.shellDp(18), context.shellDp(16), context.shellDp(26))
        scrollView.addView(content, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scrollView)
    }

    fun showTab(tab: String) {
        val raw = PreloadCacheStore.tabCacheJson(context, tab)
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: JSONObject()
        render(parsed, tab)
        scrollView.scrollTo(0, 0)
        if (visibility != View.VISIBLE) {
            alpha = 0f
            visibility = View.VISIBLE
            animate().alpha(1f).setDuration(140L).start()
        }
    }

    fun hide() {
        if (visibility != View.VISIBLE) return
        animate().alpha(0f).setDuration(110L).withEndAction {
            if (alpha <= 0.05f) visibility = View.GONE
        }.start()
    }

    private fun render(data: JSONObject, fallbackTab: String) {
        lastData = data
        content.removeAllViews()
        val tabName = data.optString("tab", fallbackTab).ifBlank { fallbackTab }
        val title = data.optString("title", "").trim().ifEmpty { if (tabName == "plugins") "Plugins" else "Automations" }
        val subtitle = data.optString("subtitle", "").trim().ifEmpty {
            if (tabName == "plugins") "Skills, tools, and extensions available to your Antigravity agents."
            else "Schedule prompts and run tasks automatically on your connected computers."
        }
        content.addView(TextView(context).apply {
            text = title
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 28f)
            typeface = ShellFonts.bold(context)
            includeFontPadding = false
        })
        content.addView(TextView(context).apply {
            text = subtitle
            setTextColor(palette.textSecondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
            setPadding(0, context.shellDp(8), 0, context.shellDp(12))
            setLineSpacing(context.shellSp(2f), 1f)
        })
        val cacheChip = TextView(context).apply {
            val bundled = data.optBoolean("bundled", false)
            text = if (bundled) "Bundled UI cache · saved on this phone" else "UI cache · saved on this phone"
            setTextColor(palette.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.4f)
            typeface = ShellFonts.medium(context)
            setPadding(context.shellDp(10), context.shellDp(5), context.shellDp(10), context.shellDp(5))
            background = shellRoundedBg(palette.accentContainer, context.shellDp(99).toFloat())
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.shellDp(14)
            }
        }
        content.addView(cacheChip)

        val items = data.optJSONArray("items") ?: JSONArray()
        for (i in 0 until items.length().coerceAtMost(30)) {
            val item = items.optJSONObject(i)
            val itemTitle: String
            val itemSub: String
            val badge: String
            if (item != null) {
                itemTitle = item.optString("title", "").trim()
                itemSub = item.optString("subtitle", item.optString("text", "")).trim()
                badge = item.optString("badge", "").trim()
            } else {
                val text = items.optString(i, "").trim()
                if (text.isEmpty()) continue
                val parts = text.split('\n', limit = 2)
                itemTitle = parts[0].trim()
                itemSub = parts.getOrNull(1)?.trim().orEmpty()
                badge = ""
            }
            if (itemTitle.isEmpty() && itemSub.isEmpty()) continue
            content.addView(buildItemCard(itemTitle.ifEmpty { itemSub }, itemSub, badge))
        }
        if (items.length() == 0) {
            content.addView(buildItemCard(title, subtitle, "Preloaded"))
        }
    }

    private fun buildItemCard(title: String, subtitle: String, badge: String): View {
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = shellRoundedBg(palette.surface, context.shellDp(22).toFloat())
            setPadding(context.shellDp(16), context.shellDp(14), context.shellDp(16), context.shellDp(14))
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.shellDp(10)
            }
            isClickable = true
            isFocusable = true
        }
        val head = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        head.addView(TextView(context).apply {
            text = title
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = ShellFonts.medium(context)
            includeFontPadding = false
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (badge.isNotEmpty()) {
            head.addView(TextView(context).apply {
                text = badge
                setTextColor(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                typeface = ShellFonts.medium(context)
                setPadding(context.shellDp(8), context.shellDp(3), context.shellDp(8), context.shellDp(3))
                background = shellRoundedBg(palette.accentContainer, context.shellDp(99).toFloat())
            })
        }
        card.addView(head)
        if (subtitle.isNotBlank()) {
            card.addView(TextView(context).apply {
                text = subtitle
                setTextColor(palette.textSecondary)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.8f)
                setPadding(0, context.shellDp(6), 0, 0)
                setLineSpacing(context.shellSp(1.6f), 1f)
            })
        }
        return card
    }

    private fun applyPalette() {
        setBackgroundColor(palette.background)
        lastData?.let { render(it, it.optString("tab", "automations")) }
    }
}
