package com.antigravity.remoteapp

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

data class NativeThinkingLevel(val id: String, val label: String)

data class NativeModelOption(
    val id: String,
    val name: String,
    val displayName: String,
    val subtitle: String,
    val supportsThinking: Boolean,
    val thinkingLevels: List<NativeThinkingLevel>,
    val defaultThinkingLevel: String
)

data class NativeUsageBucket(
    val bucketId: String,
    val window: String,
    val remainingPercent: Double,
    val remainingFraction: Double,
    val resetAt: Long
)

data class NativeUsageGroup(val displayName: String, val buckets: List<NativeUsageBucket>)

data class NativeUsageData(
    val available: Boolean,
    val observedAt: Long?,
    val groups: List<NativeUsageGroup>
)

/** Native popups for model selection, thinking level and PC quota usage. */
object NativeModelMenu {
    private const val TEXT_DARK = 0xFF1F1F1F.toInt()
    private const val TEXT_SECONDARY = 0xFF80868B.toInt()
    private const val TEXT_USAGE = 0xFF5F6368.toInt()
    private const val DIVIDER = 0xFFEEEEEE.toInt()
    private const val AMBER = 0xFFC58B00.toInt()
    private const val GREEN = 0xFF4C9A5B.toInt()
    private const val TRACK = 0xFFDADCE0.toInt()
    private const val RED = 0xFFD93025.toInt()

    private val activePopups = ArrayList<PopupWindow>()
    private var modelMenuPopup: PopupWindow? = null
    private var modelMenuColumn: LinearLayout? = null
    private var modelMenuScroll: ScrollView? = null
    private var modelMenuScrollbar: ModelMenuScrollbarView? = null
    private var modelMenuListHost: FrameLayout? = null
    private var modelMenuCard: LinearLayout? = null
    private var modelMenuCtx: Context? = null
    private var modelMenuPalette: ShellPalette? = null
    private var modelMenuWidth = 0
    private var modelMenuFooterH = 0
    private var modelMenuLastOptions: List<NativeModelOption> = emptyList()
    private var modelMenuLastSelectedId: String? = null
    private var modelMenuOnSelect: ((NativeModelOption) -> Unit)? = null

    fun isModelMenuShowing(): Boolean = modelMenuPopup?.isShowing == true

    fun parseModels(json: String?): List<NativeModelOption>? {
        if (json.isNullOrBlank()) return null
        return try {
            val root = JSONObject(json)
            if (!root.optBoolean("ok", false)) return null
            if (!root.has("models") || root.isNull("models")) return null
            val array = root.getJSONArray("models")
            val result = ArrayList<NativeModelOption>()
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                    .ifBlank { obj.optString("name", "").trim() }
                    .ifBlank { obj.optString("displayName", "").trim() }
                val name = obj.optString("name", "").trim()
                    .ifBlank { obj.optString("displayName", "").trim() }
                    .ifBlank { id }
                val displayName = obj.optString("displayName", "").trim()
                    .ifBlank { name }
                    .ifBlank { id }
                if (id.isBlank() || name.isBlank()) continue
                val subtitle = obj.optString("subtitle", "").trim()
                    .ifBlank { obj.optString("description", "").trim() }
                val supportsThinking = obj.optBoolean("supportsThinking", false) ||
                    obj.optBoolean("thinking", false)
                val levels = parseThinkingLevels(
                    obj.optJSONArray("thinkingLevels")
                        ?: obj.optJSONArray("thinking_levels")
                        ?: obj.optJSONArray("reasoningEfforts")
                )
                val defaultLevel = obj.optString("defaultThinkingLevel", "").trim()
                    .ifBlank { obj.optString("default_thinking_level", "").trim() }
                    .ifBlank { levels.firstOrNull()?.id.orEmpty() }
                result.add(
                    NativeModelOption(
                        id = id,
                        name = name,
                        displayName = displayName,
                        subtitle = subtitle,
                        supportsThinking = supportsThinking,
                        thinkingLevels = levels,
                        defaultThinkingLevel = defaultLevel
                    )
                )
            }
            result
        } catch (_: Exception) {
            null
        }
    }

    fun parseWebModels(json: String?): List<NativeModelOption>? {
        if (json.isNullOrBlank()) return null
        return try {
            val obj = JSONObject(json)
            if (!obj.optBoolean("ok", false)) return null
            val arr = obj.optJSONArray("models") ?: return null
            val out = ArrayList<NativeModelOption>()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                val m = arr.optJSONObject(i) ?: continue
                val id = m.optString("id", "").trim()
                val name = m.optString("name", id).trim().ifEmpty { id }
                val display = m.optString("displayName", name).trim().ifEmpty { name }
                if (id.isBlank() && display.isBlank()) continue
                val key = display.lowercase()
                if (!seen.add(key)) continue
                val rawSubtitle = m.optString("subtitle", "").trim()
                val supportsThinking = m.optBoolean("supportsThinking", false) ||
                    m.optBoolean("thinking", false)
                val levels = parseThinkingLevels(
                    m.optJSONArray("thinkingLevels")
                        ?: m.optJSONArray("thinking_levels")
                        ?: m.optJSONArray("reasoningEfforts")
                )
                val defaultLevel = m.optString("defaultThinkingLevel", "").trim()
                    .ifBlank { m.optString("default_thinking_level", "").trim() }
                out.add(
                    NativeModelOption(
                        id = id.ifBlank { display },
                        name = name,
                        displayName = display,
                        subtitle = rawSubtitle,
                        supportsThinking = supportsThinking,
                        thinkingLevels = levels,
                        defaultThinkingLevel = defaultLevel
                    )
                )
            }
            out
        } catch (_: Exception) {
            null
        }
    }

    private fun parseThinkingLevels(array: JSONArray?): List<NativeThinkingLevel> {
        if (array == null) return emptyList()
        val result = ArrayList<NativeThinkingLevel>()
        for (i in 0 until array.length()) {
            val item = array.opt(i)
            val id: String
            val label: String
            if (item is JSONObject) {
                id = item.optString("id", "").trim()
                    .ifBlank { item.optString("value", "").trim() }
                    .ifBlank { item.optString("key", "").trim() }
                    .ifBlank { item.optString("name", "").trim() }
                label = item.optString("label", "").trim()
                    .ifBlank { item.optString("displayName", "").trim() }
                    .ifBlank { id }
            } else {
                id = item?.toString()?.trim().orEmpty()
                label = id
            }
            if (id.isNotBlank()) result.add(NativeThinkingLevel(id, label.ifBlank { id }))
        }
        return result
    }

    fun parseUsage(json: String?): NativeUsageData? {
        if (json.isNullOrBlank()) return null
        return try {
            val root = JSONObject(json)
            if (!root.optBoolean("ok", false)) return null
            val available = root.optBoolean("available", true)
            val observedAt = root.optLong("observedAt", 0L)
                .takeIf { it > 0L }
                ?: root.optLong("observed_at", 0L).takeIf { it > 0L }
            val groupsArray = root.optJSONArray("groups")
            val groups = ArrayList<NativeUsageGroup>()
            if (groupsArray != null) {
                for (i in 0 until groupsArray.length()) {
                    val groupObj = groupsArray.optJSONObject(i) ?: continue
                    val displayName = groupObj.optString("displayName", "").trim()
                        .ifBlank { groupObj.optString("name", "").trim() }
                        .ifBlank { "Quota" }
                    val bucketsArray = groupObj.optJSONArray("buckets")
                    val buckets = ArrayList<NativeUsageBucket>()
                    if (bucketsArray != null) {
                        for (j in 0 until bucketsArray.length()) {
                            val bucketObj = bucketsArray.optJSONObject(j) ?: continue
                            val rawPercent = bucketObj.optDouble("remainingPercent", Double.NaN)
                            val rawFraction = bucketObj.optDouble("remainingFraction", Double.NaN)
                            val percent = when {
                                rawPercent.isFinite() -> rawPercent.coerceIn(0.0, 100.0)
                                rawFraction.isFinite() -> (rawFraction * 100.0).coerceIn(0.0, 100.0)
                                else -> 0.0
                            }
                            val fraction = if (rawFraction.isFinite()) {
                                rawFraction.coerceIn(0.0, 1.0)
                            } else {
                                percent / 100.0
                            }
                            var resetAt = bucketObj.optLong("resetAt", 0L)
                            if (resetAt <= 0L) resetAt = bucketObj.optLong("resetTimeMs", 0L)
                            if (resetAt > 0L && resetAt < 100_000_000_000L) resetAt *= 1000L
                            buckets.add(
                                NativeUsageBucket(
                                    bucketId = bucketObj.optString("bucketId", "").trim()
                                        .ifBlank { bucketObj.optString("id", "").trim() },
                                    window = bucketObj.optString("window", "").trim(),
                                    remainingPercent = percent,
                                    remainingFraction = fraction,
                                    resetAt = resetAt
                                )
                            )
                        }
                    }
                    if (buckets.isNotEmpty()) groups.add(NativeUsageGroup(displayName, buckets))
                }
            }
            NativeUsageData(available, observedAt, groups)
        } catch (_: Exception) {
            null
        }
    }

    fun dismissAll() {
        val copy = synchronized(activePopups) { ArrayList(activePopups) }
        for (popup in copy) {
            try {
                if (popup.isShowing) popup.dismiss()
            } catch (_: Exception) {
            }
        }
        synchronized(activePopups) { activePopups.clear() }
        modelMenuPopup = null
        modelMenuColumn = null
        modelMenuScroll = null
        modelMenuScrollbar = null
        modelMenuListHost = null
        modelMenuCard = null
        modelMenuCtx = null
        modelMenuPalette = null
        modelMenuOnSelect = null
    }

    fun showModelMenu(
        activity: Activity,
        anchor: View,
        dark: Boolean,
        models: List<NativeModelOption>,
        selectedModelId: String,
        selectedThinkingId: String,
        onModelSelected: (NativeModelOption) -> Unit,
        onViewUsage: () -> Unit
    ) {
        dismissAll()
        val ctx = activity
        val palette = ShellPalette.of(dark)
        val dp = { v: Int -> ctx.shellDp(v) }

        val scroll = ScrollView(ctx).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
        }
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(8), dp(6), dp(6))
        }
        var selectedRow: View? = null
        for (model in models) {
            val selected = selectedModelId == model.id ||
                selectedModelId == model.name ||
                selectedModelId == model.displayName
            val row = modelRow(ctx, palette, model.displayName, model.subtitle, selected) {
                dismissAll()
                onModelSelected(model)
            }
            if (selected && selectedRow == null) selectedRow = row
            column.addView(row)
        }
        scroll.addView(
            column,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )

        val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
        }
        footer.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(1)
            ).apply {
                marginStart = dp(12)
                marginEnd = dp(12)
            }
            setBackgroundColor(DIVIDER)
        })
        val usageRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(12), dp(16), dp(12))
            background = shellRippleBg(Color.TRANSPARENT, dp(14).toFloat(), palette.ripple)
            isClickable = true
            setOnClickListener {
                dismissAll()
                onViewUsage()
            }
            addView(ctx.shellText("view usage", TEXT_DARK, 16f).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                typeface = ShellFonts.medium(ctx)
            })
            addView(ctx.shellText("▾", TEXT_SECONDARY, 18f).apply {
                gravity = Gravity.END
            })
        }
        footer.addView(usageRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        val listHost = FrameLayout(ctx)
        val scrollbar = ModelMenuScrollbarView(ctx, scroll, dp(12), dp(10))
        listHost.addView(scroll, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
        ))
        listHost.addView(scrollbar, FrameLayout.LayoutParams(
            dp(18), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.END or Gravity.TOP
        ))
        scroll.setOnScrollChangeListener { _, _, _, _, _ -> scrollbar.invalidate() }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = shellRoundedBg(Color.WHITE, dp(22).toFloat())
            clipToOutline = true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = dp(8).toFloat()
            }
            addView(listHost, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            addView(footer, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
        }

        val metrics = ctx.resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val margin = dp(12)
        val maxWidth = minOf(screenW - margin * 2, dp(360))
        val width = maxOf(maxWidth, dp(160))
        val maxCardH = (screenH * 0.72f).toInt()

        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val naturalListH = scroll.measuredHeight
        val footerH = footer.measuredHeight
        val maxListH = (maxCardH - footerH).coerceAtLeast(dp(140))
        val listH = minOf(naturalListH, maxListH)
        listHost.layoutParams = listHost.layoutParams.apply { height = listH }
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )

        modelMenuCtx = ctx
        modelMenuPalette = palette
        modelMenuColumn = column
        modelMenuScroll = scroll
        modelMenuScrollbar = scrollbar
        modelMenuListHost = listHost
        modelMenuCard = card
        modelMenuWidth = width
        modelMenuFooterH = footerH
        modelMenuLastOptions = models
        modelMenuLastSelectedId = selectedModelId
        modelMenuOnSelect = onModelSelected

        modelMenuPopup = presentCardPopup(activity, anchor, card, width)
        card.post {
            try {
                val target = selectedRow
                if (target != null && scroll.height > 0) {
                    val contentH = scroll.getChildAt(0)?.height ?: 0
                    val maxScroll = (contentH - scroll.height).coerceAtLeast(0)
                    val desired = (target.top - dp(8)).coerceIn(0, maxScroll)
                    scroll.scrollTo(0, desired)
                }
                scrollbar.invalidate()
            } catch (_: Exception) {
            }
        }
    }

    /** Updates the visible model menu rows in place, without dismissing the popup. */
    fun refreshModelMenuInPlace(
        options: List<NativeModelOption>,
        selectedId: String?,
        onSelect: (NativeModelOption) -> Unit
    ): Boolean {
        val popup = modelMenuPopup
        val column = modelMenuColumn
        val scroll = modelMenuScroll
        val listHost = modelMenuListHost
        val card = modelMenuCard
        val ctx = modelMenuCtx
        val palette = modelMenuPalette
        val width = modelMenuWidth
        if (popup == null || !popup.isShowing || column == null || scroll == null ||
            listHost == null || card == null || ctx == null || palette == null || width <= 0
        ) return false
        modelMenuOnSelect = onSelect
        if (options == modelMenuLastOptions && selectedId == modelMenuLastSelectedId) return true
        modelMenuLastOptions = options
        modelMenuLastSelectedId = selectedId

        val dp = { v: Int -> ctx.shellDp(v) }
        column.removeAllViews()
        var selectedRow: View? = null
        for (model in options) {
            val selected = selectedId == model.id ||
                selectedId == model.name ||
                selectedId == model.displayName
            val row = modelRow(ctx, palette, model.displayName, model.subtitle, selected) {
                dismissAll()
                onSelect(model)
            }
            if (selected && selectedRow == null) selectedRow = row
            column.addView(row)
        }

        listHost.layoutParams = listHost.layoutParams.apply {
            height = ViewGroup.LayoutParams.WRAP_CONTENT
        }
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val naturalListH = scroll.measuredHeight
        val maxCardH = (ctx.resources.displayMetrics.heightPixels * 0.72f).toInt()
        val maxListH = (maxCardH - modelMenuFooterH).coerceAtLeast(dp(140))
        val listH = minOf(naturalListH, maxListH)
        listHost.layoutParams = listHost.layoutParams.apply { height = listH }
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        if (card.measuredHeight > 0) {
            try { popup.update(width, card.measuredHeight) } catch (_: Exception) {}
        }
        scroll.post {
            try {
                val target = selectedRow
                if (target != null && scroll.height > 0) {
                    val contentH = scroll.getChildAt(0)?.height ?: 0
                    val maxScroll = (contentH - scroll.height).coerceAtLeast(0)
                    scroll.scrollTo(0, (target.top - dp(8)).coerceIn(0, maxScroll))
                }
                modelMenuScrollbar?.invalidate()
            } catch (_: Exception) {
            }
        }
        return true
    }

    fun showThinkingMenu(
        activity: Activity,
        anchor: View,
        dark: Boolean,
        model: NativeModelOption,
        selectedLevelId: String,
        onLevelSelected: (NativeThinkingLevel) -> Unit
    ) {
        if (model.thinkingLevels.isEmpty()) return
        val ctx = activity
        val palette = ShellPalette.of(dark)
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.shellDp(14), ctx.shellDp(12), ctx.shellDp(10), ctx.shellDp(8))
        }
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.shellDp(4), 0, ctx.shellDp(4), ctx.shellDp(8))
            addView(ctx.shellText(model.displayName, TEXT_DARK, 15f).apply {
                typeface = ShellFonts.medium(ctx)
            })
            addView(ctx.shellText("Thinking level", TEXT_SECONDARY, 12.5f).apply {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.topMargin = ctx.shellDp(2)
                layoutParams = lp
            })
        }
        column.addView(header)
        for (level in model.thinkingLevels) {
            val selected = selectedLevelId == level.id || selectedLevelId == level.label
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.shellDp(10), ctx.shellDp(11), ctx.shellDp(14), ctx.shellDp(11))
                background = shellRippleBg(
                    Color.TRANSPARENT, ctx.shellDp(14).toFloat(), palette.ripple
                )
                isClickable = true
                setOnClickListener {
                    dismissAll()
                    onLevelSelected(level)
                }
                addView(ctx.shellText(level.label, TEXT_DARK, 16f).apply {
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    typeface = ShellFonts.medium(ctx)
                })
                if (selected) {
                    addView(ctx.shellText("✓", TEXT_DARK, 18f))
                }
            }
            column.addView(row)
        }
        showCard(activity, anchor, column, maxHeightRatio = 0.6f)
    }

    fun showUsagePopup(
        activity: Activity,
        anchor: View,
        dark: Boolean,
        usage: NativeUsageData?,
        loading: Boolean,
        error: Boolean
    ) {
        val ctx = activity
        val palette = ShellPalette.of(dark)
        val column = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(ctx.shellDp(16), ctx.shellDp(14), ctx.shellDp(16), ctx.shellDp(14))
        }
        column.addView(ctx.shellText("Usage", TEXT_SECONDARY, 14f).apply {
            typeface = ShellFonts.medium(ctx)
        })
        val content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = ctx.shellDp(10) }
        }
        column.addView(content)
        when {
            loading -> content.addView(ctx.shellText("Loading usage...", TEXT_SECONDARY, 14f))
            error || usage == null -> content.addView(
                ctx.shellText("Usage data unavailable", TEXT_SECONDARY, 14f)
            )
            !usage.available || usage.groups.isEmpty() -> {
                content.addView(ctx.shellText("Usage data unavailable", TEXT_SECONDARY, 14f))
                content.addView(
                    ctx.shellText("No usage snapshot reported by the PC yet.", TEXT_SECONDARY, 12.5f)
                        .apply {
                            val lp = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                            lp.topMargin = ctx.shellDp(4)
                            layoutParams = lp
                        }
                )
            }
            else -> {
                for ((index, group) in usage.groups.withIndex()) {
                    val groupBlock = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply {
                            if (index > 0) topMargin = ctx.shellDp(14)
                        }
                    }
                    groupBlock.addView(ctx.shellText(group.displayName, TEXT_DARK, 15.5f).apply {
                        typeface = ShellFonts.medium(ctx)
                    })
                    for (bucket in group.buckets) {
                        groupBlock.addView(bucketRow(ctx, palette, bucket))
                    }
                    content.addView(groupBlock)
                }
            }
        }
        showCard(activity, anchor, column, maxHeightRatio = 0.65f)
    }

    private class ModelMenuScrollbarView(
        context: Context,
        private val scroll: ScrollView,
        private val trackInsetTopPx: Int,
        private val trackInsetBottomPx: Int
    ) : View(context) {
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFC2C6CC.toInt()
            style = Paint.Style.FILL
        }
        private val thumbWidthPx = context.shellDp(4)
        private val thumbRightInsetPx = context.shellDp(1)
        private val minThumbPx = context.shellDp(30)
        private val trackRect = RectF()
        private val thumbRect = RectF()
        private var downY = 0f
        private var startScrollY = 0
        private var dragging = false

        private fun computeTrack(): Boolean {
            val contentH = scroll.getChildAt(0)?.height ?: 0
            val viewH = scroll.height
            if (contentH <= viewH || viewH <= 0 || width <= 0) return false
            val top = trackInsetTopPx.toFloat()
            val bottom = (height - trackInsetBottomPx).toFloat()
            if (bottom - top < 8f) return false
            trackRect.set(0f, top, width.toFloat(), bottom)
            val trackH = bottom - top
            val ratio = viewH.toFloat() / contentH.toFloat()
            val thumbH = (trackH * ratio).coerceAtLeast(minThumbPx.toFloat().coerceAtMost(trackH))
            val maxScroll = (contentH - viewH).coerceAtLeast(1)
            val frac = (scroll.scrollY.toFloat() / maxScroll.toFloat()).coerceIn(0f, 1f)
            val thumbTop = top + (trackH - thumbH) * frac
            val right = width.toFloat() - thumbRightInsetPx
            val left = right - thumbWidthPx
            thumbRect.set(left, thumbTop, right, thumbTop + thumbH)
            return true
        }

        override fun onDraw(canvas: Canvas) {
            if (!computeTrack()) return
            canvas.drawRoundRect(
                thumbRect,
                thumbRect.width() / 2f,
                thumbRect.width() / 2f,
                thumbPaint
            )
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            val contentH = scroll.getChildAt(0)?.height ?: 0
            val viewH = scroll.height
            val maxScroll = contentH - viewH
            if (maxScroll <= 0) return false
            if (!computeTrack()) return false
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    if (event.y < trackRect.top || event.y > trackRect.bottom) return false
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    if (event.y < thumbRect.top || event.y > thumbRect.bottom) {
                        val trackH = trackRect.height() - thumbRect.height()
                        if (trackH > 0f) {
                            val rel = ((event.y - trackRect.top - thumbRect.height() / 2f) / trackH)
                                .coerceIn(0f, 1f)
                            scroll.scrollTo(0, (rel * maxScroll).toInt())
                        }
                    }
                    downY = event.y
                    startScrollY = scroll.scrollY
                    invalidate()
                    return true
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragging) return false
                    val trackH = trackRect.height() - thumbRect.height()
                    if (trackH > 0f) {
                        val delta = ((event.y - downY) / trackH * maxScroll).toInt()
                        scroll.scrollTo(0, (startScrollY + delta).coerceIn(0, maxScroll))
                    }
                    invalidate()
                    return true
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    dragging = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    invalidate()
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    private fun modelRow(
        ctx: Context,
        palette: ShellPalette,
        title: String,
        subtitle: String,
        selected: Boolean,
        onClick: () -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(ctx.shellDp(10), ctx.shellDp(12), ctx.shellDp(12), ctx.shellDp(12))
        background = shellRippleBg(Color.TRANSPARENT, ctx.shellDp(14).toFloat(), palette.ripple)
        isClickable = true
        setOnClickListener { onClick() }
        addView(ctx.shellText("✓", TEXT_DARK, 18f).apply {
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ctx.shellDp(28), ViewGroup.LayoutParams.WRAP_CONTENT)
            visibility = if (selected) View.VISIBLE else View.INVISIBLE
        })
        val textColumn = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textColumn.addView(ctx.shellText(title, TEXT_DARK, 16f).apply {
            typeface = ShellFonts.medium(ctx)
        })
        if (subtitle.isNotBlank()) {
            textColumn.addView(ctx.shellText(subtitle, TEXT_SECONDARY, 13f).apply {
                val lp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                )
                lp.topMargin = ctx.shellDp(2)
                layoutParams = lp
            })
        }
        addView(textColumn)
    }

    private fun bucketRow(
        ctx: Context,
        palette: ShellPalette,
        bucket: NativeUsageBucket
    ): LinearLayout {
        val key = "${bucket.window} ${bucket.bucketId}".lowercase()
        val isWeekly = key.contains("week")
        val label = when {
            key.contains("weekly") || isWeekly -> "Weekly limit"
            key.contains("5h") -> "5h limit"
            bucket.window.isNotBlank() -> bucket.window
            bucket.bucketId.isNotBlank() -> bucket.bucketId
            else -> "Limit"
        }
        val percent = bucket.remainingPercent.coerceIn(0.0, 100.0)
        val rounded = percent.roundToInt().coerceIn(0, 100)
        val low = percent < 50.0
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(ctx.shellDp(4), ctx.shellDp(9), 0, ctx.shellDp(9))
            val left = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            left.addView(ctx.shellText(label, TEXT_SECONDARY, 14f))
            if (isWeekly && bucket.resetAt > 0L) {
                val remaining = bucket.resetAt - System.currentTimeMillis()
                val resetLabel = if (remaining <= 0L) "Resets soon" else "Resets in ${formatReset(remaining)}"
                left.addView(ctx.shellText(resetLabel, TEXT_SECONDARY, 13f).apply {
                    val lp = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                    lp.topMargin = ctx.shellDp(2)
                    layoutParams = lp
                })
            }
            addView(left)
            val right = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginStart = ctx.shellDp(8) }
            }
            right.addView(ctx.shellText("$rounded% left", if (low) AMBER else TEXT_USAGE, 13.5f))
            right.addView(UsageRingView(ctx).apply {
                this.percent = bucket.remainingPercent
                layoutParams = LinearLayout.LayoutParams(ctx.shellDp(20), ctx.shellDp(20)).apply {
                    marginStart = ctx.shellDp(8)
                }
            })
            addView(right)
        }
    }

    private fun formatReset(diffMs: Long): String {
        if (diffMs <= 0L) return "soon"
        val days = diffMs / 86_400_000L
        val hours = (diffMs % 86_400_000L) / 3_600_000L
        val minutes = (diffMs % 3_600_000L) / 60_000L
        return when {
            days > 0 -> buildString {
                append("${days}d")
                if (hours > 0) append(" ${hours}h")
            }
            hours > 0 -> buildString {
                append("${hours}h")
                if (minutes > 0) append(" ${minutes}m")
            }
            minutes > 0 -> "${minutes}m"
            else -> "soon"
        }
    }

    private fun showCard(
        activity: Activity,
        anchor: View,
        content: View,
        maxHeightRatio: Float
    ) {
        dismissAll()
        val metrics = activity.resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val margin = activity.shellDp(12)
        val maxWidth = minOf(screenW - margin * 2, activity.shellDp(360))
        val width = maxOf(maxWidth, activity.shellDp(160))

        val scroll = ScrollView(activity).apply {
            addView(
                content,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        val card = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = shellRoundedBg(Color.WHITE, activity.shellDp(22).toFloat())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = activity.shellDp(8).toFloat()
            }
            addView(
                scroll,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }
        card.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val maxScrollHeight = (screenH * maxHeightRatio).toInt()
        if (scroll.measuredHeight > maxScrollHeight) {
            scroll.layoutParams = scroll.layoutParams.apply { height = maxScrollHeight }
            card.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
        }
        presentCardPopup(activity, anchor, card, width)
    }

    private fun presentCardPopup(
        activity: Activity,
        anchor: View,
        card: View,
        width: Int
    ): PopupWindow {
        val metrics = activity.resources.displayMetrics
        val screenW = metrics.widthPixels
        val screenH = metrics.heightPixels
        val margin = activity.shellDp(12)
        val popup = PopupWindow(card, width, ViewGroup.LayoutParams.WRAP_CONTENT, true).apply {
            isOutsideTouchable = true
            isFocusable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                elevation = activity.shellDp(8).toFloat()
            }
        }
        synchronized(activePopups) { activePopups.add(popup) }
        popup.setOnDismissListener {
            synchronized(activePopups) { activePopups.remove(popup) }
            if (modelMenuPopup === popup) modelMenuPopup = null
        }
        if (!anchor.isAttachedToWindow || (anchor.width <= 0 && anchor.height <= 0)) {
            popup.showAtLocation(activity.window.decorView, Gravity.TOP or Gravity.START, margin, margin)
            return popup
        }
        val loc = IntArray(2)
        anchor.getLocationOnScreen(loc)
        val gap = activity.shellDp(6)
        val x = loc[0].coerceIn(margin, (screenW - width - margin).coerceAtLeast(margin))
        val belowY = loc[1] + anchor.height + gap
        val measuredH = card.measuredHeight
        val aboveY = loc[1] - measuredH - gap
        val y = when {
            belowY + measuredH <= screenH - margin -> belowY
            aboveY >= margin -> aboveY
            else -> belowY.coerceAtMost((screenH - measuredH - margin).coerceAtLeast(margin))
        }
        popup.showAtLocation(anchor, Gravity.NO_GRAVITY, x, y)
        return popup
    }

    private class UsageRingView(context: Context) : View(context) {
        var percent: Double = 0.0
            set(value) {
                field = value
                invalidate()
            }

        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = TRACK
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = RED
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val stroke = context.shellDp(2).toFloat() * 1.1f
            val radius = (minOf(width, height).toFloat() - stroke) / 2f
            if (radius <= 0f) return
            val cx = width / 2f
            val cy = height / 2f
            trackPaint.strokeWidth = stroke
            canvas.drawCircle(cx, cy, radius, trackPaint)
            val p = percent.coerceIn(0.0, 100.0)
            if (p <= 0.0) {
                dotPaint.isAntiAlias = true
                canvas.drawCircle(cx, cy - radius, stroke * 0.75f, dotPaint)
                return
            }
            arcPaint.strokeWidth = stroke
            arcPaint.color = if (p >= 50.0) GREEN else AMBER
            val arc = RectF(cx - radius, cy - radius, cx + radius, cy + radius)
            canvas.drawArc(arc, -90f, (p / 100.0 * 360.0).toFloat(), false, arcPaint)
        }
    }
}
