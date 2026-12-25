package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.OverScroller
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Persists which work/operation/thinking rows are expanded across snapshot rebuilds. */
internal class WorkExpandState {
    private val expanded = HashSet<String>()

    fun isExpanded(key: String): Boolean = key in expanded

    fun setExpanded(key: String, value: Boolean) {
        if (value) expanded.add(key) else expanded.remove(key)
    }

    fun clear() {
        expanded.clear()
    }
}

/** TextView with a subtle left-to-right shimmer sweep, matching the official running row. */
class ShimmerTextView(context: Context) : TextView(context) {
    private var animating = false
    private var shimmerEnabled = false
    private var baseColor = ConvStyle.MUTED
    private var highlightColor = 0xFF1E1E22.toInt()

    fun setShimmerColors(base: Int, highlight: Int) {
        baseColor = base
        highlightColor = highlight
        setTextColor(base)
        invalidate()
    }

    fun setShimmering(enabled: Boolean) {
        if (shimmerEnabled == enabled) return
        shimmerEnabled = enabled
        if (enabled) {
            setTextColor(baseColor)
            if (isAttachedToWindow) startLoop()
        } else {
            stopLoop()
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (shimmerEnabled) startLoop()
    }

    override fun onDetachedFromWindow() {
        stopLoop()
        super.onDetachedFromWindow()
    }

    private fun startLoop() {
        val scale = try {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        } catch (_: Exception) {
            1f
        }
        animating = scale > 0f
        if (animating) invalidate()
    }

    private fun stopLoop() {
        animating = false
    }

    override fun onDraw(canvas: android.graphics.Canvas) {
        if (!animating || !shimmerEnabled || width <= 0) {
            if (paint.shader != null) paint.shader = null
            super.onDraw(canvas)
            return
        }
        val w = width.toFloat()
        val sweep = w * 0.65f
        val phase = (SystemClock.uptimeMillis() % SHIMMER_MS) / SHIMMER_MS.toFloat()
        val cx = -sweep + (w + sweep * 2f) * phase
        paint.shader = android.graphics.LinearGradient(
            cx - sweep, 0f, cx + sweep, 0f,
            intArrayOf(baseColor, highlightColor, baseColor),
            floatArrayOf(0f, 0.5f, 1f),
            android.graphics.Shader.TileMode.CLAMP
        )
        super.onDraw(canvas)
        paint.shader = null
        postInvalidateOnAnimation()
    }

    private companion object {
        const val SHIMMER_MS = 1450L
    }
}

/**
 * Common chain for nested scroll handoff: when an inner layer reaches its top/bottom edge,
 * the unconsumed delta is immediately forwarded to the next outer scrollable layer.
 * Sign convention: positive dy scrolls content down (scrollY increases), negative dy scrolls up.
 */
internal interface ScrollForwardTarget {
    fun forwardScroll(dy: Float): Float
    fun forwardFling(dy: Float) {}
    fun onForwardGestureEnd() {}
    fun onForwardGestureCancel() {}
}

/**
 * ScrollView used for each expanded tree layer. It owns an independent thin scrollbar (always
 * visible while scrollable), caps its own height, and hands any leftover scroll/fling to the
 * nearest outer [ScrollForwardTarget] so edge handoff is seamless and never double-scrolls.
 */
internal class LayerScrollView(context: Context) : ScrollView(context), ScrollForwardTarget {
    var maxHeightPx: Int = (context.resources.displayMetrics.heightPixels * 0.42f).roundToInt()
    var exactHeightPx: Int = 0
    var alwaysShowScrollbar: Boolean = true

    private val scroller = OverScroller(context)
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val minFling = ViewConfiguration.get(context).scaledMinimumFlingVelocity.toFloat()
    private var lastFlingY = 0
    private var flingRunning = false
    private var touchDownY = 0f
    private var touchLastY = 0f
    private var touchDownX = 0f
    private var dragging = false
    private var velocity: VelocityTracker? = null

    private val flingStep = object : Runnable {
        override fun run() {
            if (!flingRunning) return
            if (scroller.computeScrollOffset()) {
                val currY = scroller.currY
                val delta = (currY - lastFlingY).toFloat()
                lastFlingY = currY
                val leftover = scrollSelf(delta)
                if (abs(leftover) > 0.5f) {
                    stopFling()
                    val outer = findOuterTarget()
                    outer?.forwardFling(leftover)
                    return
                }
                postOnAnimation(this)
            } else {
                flingRunning = false
            }
        }
    }

    init {
        isFillViewport = false
        isVerticalScrollBarEnabled = true
        isScrollbarFadingEnabled = false
        scrollBarStyle = View.SCROLLBARS_INSIDE_INSET
        overScrollMode = View.OVER_SCROLL_NEVER
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val spec = when {
            exactHeightPx > 0 -> MeasureSpec.makeMeasureSpec(exactHeightPx, MeasureSpec.EXACTLY)
            maxHeightPx > 0 -> MeasureSpec.makeMeasureSpec(maxHeightPx, MeasureSpec.AT_MOST)
            else -> heightMeasureSpec
        }
        super.onMeasure(widthMeasureSpec, spec)
        if (exactHeightPx == 0 && maxHeightPx > 0 && measuredHeight > maxHeightPx) {
            // FrameLayout may already cap by AT_MOST; keep an explicit guard.
            setMeasuredDimension(measuredWidth, maxHeightPx)
        }
    }

    private fun maxScroll(): Int {
        val child = getChildAt(0) ?: return 0
        return (child.height + paddingTop + paddingBottom - height).coerceAtLeast(0)
    }

    private fun scrollSelf(dy: Float): Float {
        val before = scrollY
        val target = (before + dy).roundToInt().coerceIn(0, maxScroll())
        if (target != before) scrollTo(scrollX, target)
        return dy - (target - before).toFloat()
    }

    override fun forwardScroll(dy: Float): Float {
        val left = scrollSelf(dy)
        if (abs(left) < 0.01f) return 0f
        val outer = findOuterTarget()
        return outer?.forwardScroll(left) ?: left
    }

    override fun forwardFling(dy: Float) {
        if (abs(dy) < 0.5f) return
        val left = scrollSelf(dy)
        if (abs(left) < 0.5f) return
        startFling((left * 14f).toInt().coerceIn(-9000, 9000))
    }

    override fun onForwardGestureEnd() {
        var p = parent
        while (p != null) {
            if (p is LayerScrollView) {
                p.forwardGestureEndFromChild()
                return
            }
            if (p is ScrollForwardTarget) {
                p.onForwardGestureEnd()
                return
            }
            p = p.parent
        }
    }

    override fun onForwardGestureCancel() {
        var p = parent
        while (p != null) {
            if (p is LayerScrollView) {
                p.forwardGestureCancelFromChild()
                return
            }
            if (p is ScrollForwardTarget) {
                p.onForwardGestureCancel()
                return
            }
            p = p.parent
        }
    }

    private fun forwardGestureEndFromChild() {
        onForwardGestureEnd()
    }

    private fun forwardGestureCancelFromChild() {
        onForwardGestureCancel()
    }

    private fun findOuterTarget(): ScrollForwardTarget? {
        var p = parent
        while (p != null) {
            if (p is ScrollForwardTarget) return p
            p = p.parent
        }
        return null
    }

    private fun startFling(velocityY: Int) {
        if (abs(velocityY) < minFling.toInt()) return
        stopFling()
        lastFlingY = 0
        scroller.fling(0, 0, 0, velocityY, 0, 0, Int.MIN_VALUE / 2, Int.MAX_VALUE / 2)
        flingRunning = true
        postOnAnimation(flingStep)
    }

    private fun stopFling() {
        flingRunning = false
        scroller.abortAnimation()
        removeCallbacks(flingStep)
    }

    private fun endGesture(triggerForward: Boolean) {
        val v = velocity
        if (triggerForward && dragging && v != null) {
            v.computeCurrentVelocity(1000)
            val vy = -v.yVelocity
            if (abs(vy) > minFling) {
                val before = scrollY
                val max = maxScroll()
                val wantsDown = vy > 0f
                val canSelf = if (wantsDown) before < max else before > 0
                if (canSelf) {
                    startFling(vy.roundToInt())
                } else {
                    val outer = findOuterTarget()
                    outer?.forwardFling(vy / 60f)
                }
            }
        }
        dragging = false
        velocity?.recycle()
        velocity = null
        if (triggerForward) onForwardGestureEnd() else onForwardGestureCancel()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (maxScroll() > 0) parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                touchDownY = ev.y
                touchLastY = ev.y
                touchDownX = ev.x
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
                if (maxScroll() > 0) parent?.requestDisallowInterceptTouchEvent(true)
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                val dy = ev.y - touchDownY
                val dx = abs(ev.x - touchDownX)
                if (!dragging && abs(dy) > slop && abs(dy) > dx) {
                    val can = if (dy < 0f) scrollY < maxScroll() - 1 else scrollY > 0
                    if (can) {
                        dragging = true
                        touchLastY = ev.y
                        parent?.requestDisallowInterceptTouchEvent(true)
                        return true
                    }
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (!dragging) {
                    velocity?.recycle()
                    velocity = null
                }
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stopFling()
                touchDownY = ev.y
                touchLastY = ev.y
                touchDownX = ev.x
                dragging = false
                velocity?.recycle()
                velocity = VelocityTracker.obtain().also { it.addMovement(ev) }
                if (maxScroll() > 0) parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                velocity?.addMovement(ev)
                val dyTotal = ev.y - touchDownY
                if (!dragging && abs(dyTotal) > slop) {
                    dragging = true
                    touchLastY = ev.y - dyTotal
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    val delta = touchLastY - ev.y
                    touchLastY = ev.y
                    if (abs(delta) > 0.01f) {
                        val leftover = scrollSelf(delta)
                        if (abs(leftover) > 0.01f) {
                            val outer = findOuterTarget()
                            val stillLeft = outer?.forwardScroll(leftover) ?: leftover
                            if (outer == null && abs(stillLeft) > 0.5f) {
                                // No outer target: stop any ongoing inner fling cleanly.
                            }
                        }
                    }
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                velocity?.addMovement(ev)
                endGesture(triggerForward = dragging)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                endGesture(triggerForward = false)
                return true
            }
        }
        return true
    }
}

/**
 * Native work/thinking process UI.
 *
 * Strictly three-level collapsible tree:
 *  L1 total process row -> expands inline into an L2 LayerScrollView
 *  L2 thought / group rows -> expand inline into an L3 LayerScrollView
 *  L3 operation rows -> expand inline detail; file rows open preview directly (leaf).
 * Each expanded layer owns its scrollbar and forwards edge scrolling outward recursively.
 */
internal object ConversationWorkUi {

    private const val SUMMARY_HEADER_CSS = 12.8f
    private const val SUMMARY_ROW_CSS = 12.2f
    private const val DETAIL_CSS = 13.6f
    private const val DETAIL_SMALL_CSS = 12.4f

    private class RenderCtx(
        val ctx: Context,
        val msgKey: String,
        val state: WorkExpandState?,
        val onOpenFile: ((JSONObject) -> Unit)?,
        val hasOutputText: Boolean,
        val working: Boolean
    ) {
        val localExpanded = HashSet<String>()
        val screenH: Int get() = ctx.resources.displayMetrics.heightPixels

        fun isExpanded(key: String): Boolean = state?.isExpanded(key) ?: localExpanded.contains(key)

        fun setExpanded(key: String, open: Boolean) {
            if (state != null) state.setExpanded(key, open) else {
                if (open) localExpanded.add(key) else localExpanded.remove(key)
            }
        }
    }

    fun buildCompletedSection(
        ctx: Context,
        msg: JSONObject,
        msgKey: String,
        state: WorkExpandState?,
        onOpenFile: ((JSONObject) -> Unit)? = null,
        hasOutputText: Boolean = true
    ): View? {
        val workedFor = msg.optString("workedFor", "").trim()
        val work = msg.optJSONObject("work")
        val tools = msg.optJSONArray("tools") ?: JSONArray()
        val thinking = work?.optString("thinking", "")?.trim().orEmpty()
        val groups = work?.optJSONArray("groups")
        var hasGroups = false
        if (groups != null) {
            for (i in 0 until groups.length()) {
                val st = groups.optJSONObject(i)?.optJSONArray("steps")
                if (st != null && st.length() > 0) {
                    hasGroups = true
                    break
                }
            }
        }
        val hasWork = thinking.isNotEmpty() || hasGroups
        val headerText = workedFor.ifEmpty { if (hasWork) "Worked" else "" }
        if (headerText.isEmpty()) return null
        val hasDetails = hasWork || tools.length() > 0
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        if (!hasDetails) {
            val row = smallRowShell(ctx, 0f)
            row.addView(smallLabel(ctx, headerText, SUMMARY_HEADER_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), true))
            outer.addView(row)
            return outer
        }
        val rc = RenderCtx(ctx, msgKey, state, onOpenFile, hasOutputText, working = false)
        outer.addView(buildRootTree(rc, headerText, work, thinking, groups, tools, l1Key = "$msgKey:worked"))
        return outer
    }

    fun buildWorkingSection(
        ctx: Context,
        msg: JSONObject,
        msgKey: String,
        state: WorkExpandState?,
        onOpenFile: ((JSONObject) -> Unit)? = null,
        hasOutputText: Boolean = false
    ): View {
        val work = msg.optJSONObject("work")
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(ctx, 2f) }
        }
        val rc = RenderCtx(ctx, msgKey, state, onOpenFile, hasOutputText, working = true)
        val title = resolveWorkingTitle(msg, work)
        val elapsed = msg.optString("workingElapsed", "").trim()
        val thinking = (work?.optString("thinking", "") ?: "").trim()
        val groups = work?.optJSONArray("groups")
        val tools = msg.optJSONArray("tools") ?: JSONArray()
        outer.addView(
            buildRootTree(
                rc = rc,
                title = title,
                work = work,
                thinking = thinking,
                groups = groups,
                tools = tools,
                l1Key = "$msgKey:working",
                elapsed = elapsed
            )
        )
        return outer
    }

    private fun resolveWorkingTitle(msg: JSONObject, work: JSONObject?): String {
        val raw = msg.optString("workingTitle", "").trim()
        if (raw.isNotEmpty() &&
            !raw.equals("Working", true) &&
            !raw.equals("Agent working", true) &&
            !raw.equals("Thinking", true)
        ) return raw
        val groups = work?.optJSONArray("groups")
        if (groups != null) {
            for (gi in 0 until groups.length()) {
                val steps = groups.optJSONObject(gi)?.optJSONArray("steps") ?: continue
                for (si in 0 until steps.length()) {
                    val st = steps.optJSONObject(si) ?: continue
                    if (st.optInt("r", 0) == 1) {
                        val l = st.optString("l", "").trim()
                        if (l.isNotEmpty()) return l
                    }
                }
            }
        }
        return if (msg.optBoolean("working", false)) "Task running" else "Working"
    }

    /** Layer 1: total process row + inline child LayerScrollView holding layer-2 rows. */
    private fun buildRootTree(
        rc: RenderCtx,
        title: String,
        work: JSONObject?,
        thinking: String,
        groups: JSONArray?,
        tools: JSONArray,
        l1Key: String,
        elapsed: String = ""
    ): View {
        val ctx = rc.ctx
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val headerRow = smallRowShell(ctx, 0f)
        val label: TextView = if (rc.working) {
            ShimmerTextView(ctx).apply {
                applyConvType(SUMMARY_HEADER_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.8f)
                setShimmerColors(0xFF555A61.toInt(), ConvStyle.TEXT)
                text = title
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = labelParams()
                setShimmering(true)
            }
        } else {
            smallLabel(ctx, title, SUMMARY_HEADER_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), true)
        }
        headerRow.addView(label)
        if (elapsed.isNotEmpty()) {
            headerRow.addView(TextView(ctx).apply {
                applyConvType(DETAIL_SMALL_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.4f)
                text = elapsed
                setPadding(dp(ctx, 5f), 0, dp(ctx, 3f), 0)
                maxLines = 1
            })
        }
        val chevron = makeChevron(ctx, 12)
        headerRow.addView(chevron)
        root.addView(headerRow)

        val childHost = LayerScrollView(ctx).apply {
            maxHeightPx = (rc.screenH * 0.48f).roundToInt().coerceAtLeast(dp(ctx, 160f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 10f)
                topMargin = dp(ctx, 2f)
                bottomMargin = dp(ctx, 2f)
            }
        }
        val l2Content = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(ctx, 2f), dp(ctx, 4f))
        }
        childHost.addView(l2Content, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        root.addView(childHost)

        var built = false
        fun populateL2() {
            if (built) return
            built = true
            l2Content.removeAllViews()
            var rows = 0
            if (thinking.isNotEmpty()) {
                l2Content.addView(buildThinkingRow(rc, work, l1Key))
                rows++
            }
            if (groups != null) {
                for (gi in 0 until groups.length()) {
                    val g = groups.optJSONObject(gi) ?: continue
                    val steps = g.optJSONArray("steps") ?: continue
                    if (steps.length() > 0) {
                        l2Content.addView(buildGroupRow(rc, g, steps, gi, l1Key))
                        rows++
                    }
                }
            }
            if (rows == 0 && tools.length() > 0) {
                for (ti in 0 until tools.length()) {
                    val t = tools.optString(ti, "").trim()
                    if (t.isEmpty()) continue
                    l2Content.addView(buildLegacyToolRow(rc, t, "$l1Key:lt$ti"))
                    rows++
                }
            }
            if (rows == 0 && rc.working) {
                l2Content.addView(ShimmerTextView(ctx).apply {
                    applyConvType(SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.6f)
                    setShimmerColors(0xFF6B7078.toInt(), ConvStyle.TEXT)
                    text = "Task running\u2026"
                    setPadding(dp(ctx, 4f), dp(ctx, 6f), dp(ctx, 4f), dp(ctx, 6f))
                    setShimmering(true)
                })
            }
            childHost.isVerticalScrollBarEnabled = true
            childHost.isScrollbarFadingEnabled = false
        }

        fun syncExpanded(animateChevron: Boolean) {
            val open = rc.isExpanded(l1Key)
            if (open) {
                populateL2()
                childHost.visibility = View.VISIBLE
            } else {
                childHost.visibility = View.GONE
            }
            if (animateChevron) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
            else chevron.rotation = if (open) 90f else 0f
        }

        headerRow.isClickable = true
        headerRow.isFocusable = false
        headerRow.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
        headerRow.setOnClickListener {
            rc.setExpanded(l1Key, !rc.isExpanded(l1Key))
            syncExpanded(true)
        }
        syncExpanded(false)
        return root
    }

    /** Layer 2: thought row. Expanded content goes into an inline LayerScrollView (or half-screen blank dock). */
    private fun buildThinkingRow(rc: RenderCtx, work: JSONObject?, parentKey: String): View {
        val ctx = rc.ctx
        val th = work?.optString("thinking", "")?.trim().orEmpty()
        val sec = work?.optInt("thinkingSec", 0) ?: 0
        val dur = formatDuration(sec)
        val labelText = when {
            rc.working && sec > 0 -> "Thinking\u2026 $dur"
            rc.working -> "Thinking\u2026"
            sec > 0 -> "Thought for $dur"
            else -> "Thought process"
        }
        val key = "$parentKey:think"
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val row = smallRowShell(ctx, 16f)
        val label: TextView = if (rc.working) {
            ShimmerTextView(ctx).apply {
                applyConvType(SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.4f)
                setShimmerColors(ConvStyle.MUTED, ConvStyle.TEXT_SOFT)
                text = labelText
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = labelParams()
                setShimmering(true)
            }
        } else {
            smallLabel(ctx, labelText, SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), true)
        }
        val chevron = makeChevron(ctx, 12)
        row.addView(label)
        row.addView(chevron)
        wrap.addView(row)

        val thinkingOnly = !rc.hasOutputText && th.isNotEmpty()
        if (thinkingOnly) {
            // Pure thinking (no assistant output text): reserve exactly half a screen under the
            // thinking row; thinking content may only render inside this blank region.
            val dock = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (rc.screenH * 0.5f).roundToInt().coerceAtLeast(dp(ctx, 240f))
                ).apply {
                    marginStart = dp(ctx, 16f)
                    topMargin = dp(ctx, 4f)
                    bottomMargin = dp(ctx, 4f)
                }
                setBackgroundColor(ConvStyle.WHITE)
            }
            val scroll = LayerScrollView(ctx).apply {
                exactHeightPx = (rc.screenH * 0.5f).roundToInt().coerceAtLeast(dp(ctx, 240f))
                clipToOutline = true
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(dp(ctx, 10f), dp(ctx, 8f), dp(ctx, 10f), dp(ctx, 12f))
            }
            scroll.addView(inner, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            dock.addView(scroll)
            wrap.addView(dock)

            var populated = false
            fun sync(animate: Boolean) {
                val open = rc.isExpanded(key)
                if (open && !populated) {
                    populated = true
                    inner.addView(thinkingCard(rc, th).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    })
                }
                if (animate) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
                else chevron.rotation = if (open) 90f else 0f
                // The half-screen dock stays reserved; content renders inside it only when expanded.
                inner.visibility = if (open) View.VISIBLE else View.INVISIBLE
            }
            row.isClickable = true
            row.isFocusable = false
            row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
            row.setOnClickListener {
                rc.setExpanded(key, !rc.isExpanded(key))
                sync(true)
            }
            sync(false)
        } else {
            val childScroll = LayerScrollView(ctx).apply {
                maxHeightPx = (rc.screenH * 0.34f).roundToInt().coerceAtLeast(dp(ctx, 120f))
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = dp(ctx, 16f)
                    bottomMargin = dp(ctx, 4f)
                }
            }
            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, dp(ctx, 2f), dp(ctx, 2f), dp(ctx, 4f))
            }
            childScroll.addView(inner, ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ))
            wrap.addView(childScroll)
            var populated = false
            fun sync(animate: Boolean) {
                val open = rc.isExpanded(key)
                if (open && !populated) {
                    populated = true
                    inner.addView(thinkingCard(rc, th), LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                    ))
                }
                childScroll.visibility = if (open) View.VISIBLE else View.GONE
                if (animate) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
                else chevron.rotation = if (open) 90f else 0f
            }
            row.isClickable = true
            row.isFocusable = false
            row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
            row.setOnClickListener {
                rc.setExpanded(key, !rc.isExpanded(key))
                sync(true)
            }
            sync(false)
        }
        return wrap
    }

    /** Layer 2: group row; expands into a nested LayerScrollView containing layer-3 step/file rows. */
    private fun buildGroupRow(
        rc: RenderCtx,
        g: JSONObject,
        steps: JSONArray,
        gi: Int,
        parentKey: String
    ): View {
        val ctx = rc.ctx
        val key = "$parentKey:g$gi"
        val title = g.optString("title", "").trim().ifEmpty { "Completed operations" }
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val row = smallRowShell(ctx, 16f)
        val label = smallLabel(ctx, title, SUMMARY_ROW_CSS, ConvStyle.TEXT_SOFT, ConvStyle.medium(ctx), true)
        val chevron = makeChevron(ctx, 12)
        row.addView(label)
        row.addView(chevron)
        wrap.addView(row)

        val childScroll = LayerScrollView(ctx).apply {
            maxHeightPx = (rc.screenH * 0.36f).roundToInt().coerceAtLeast(dp(ctx, 120f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 26f)
                topMargin = dp(ctx, 2f)
                bottomMargin = dp(ctx, 4f)
            }
        }
        val l3 = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(ctx, 2f), dp(ctx, 2f))
        }
        childScroll.addView(l3, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        wrap.addView(childScroll)

        var populated = false
        fun populate() {
            if (populated) return
            populated = true
            var sepCount = 0
            for (si in 0 until steps.length()) {
                val st = steps.optJSONObject(si) ?: continue
                if (st.optInt("sep", 0) == 1) {
                    val txt = st.optString("l", "").trim()
                    if (txt.isNotEmpty()) {
                        l3.addView(TextView(ctx).apply {
                            applyConvType(DETAIL_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 2.8f)
                            text = txt
                            setPadding(dp(ctx, 8f), dp(ctx, 4f), dp(ctx, 4f), dp(ctx, 4f))
                        })
                        sepCount++
                    }
                    continue
                }
                val stepKey = "$key:s$si"
                addStepRows(rc, l3, st, stepKey, si)
            }
            if (l3.childCount == 0) {
                l3.addView(TextView(ctx).apply {
                    applyConvType(DETAIL_SMALL_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.2f)
                    text = "No operations in this group"
                    setPadding(dp(ctx, 4f), dp(ctx, 5f), dp(ctx, 4f), dp(ctx, 5f))
                })
            }
        }

        fun sync(animate: Boolean) {
            val open = rc.isExpanded(key)
            if (open) {
                populate()
                childScroll.visibility = View.VISIBLE
            } else {
                childScroll.visibility = View.GONE
            }
            if (animate) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
            else chevron.rotation = if (open) 90f else 0f
        }
        row.isClickable = true
        row.isFocusable = false
        row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
        row.setOnClickListener {
            rc.setExpanded(key, !rc.isExpanded(key))
            sync(true)
        }
        sync(false)
        return wrap
    }

    private fun buildLegacyToolRow(rc: RenderCtx, text: String, key: String): View {
        val ctx = rc.ctx
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val row = smallRowShell(ctx, 16f)
        val label = smallLabel(ctx, text, SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), true)
        val chevron = makeChevron(ctx, 12)
        row.addView(label)
        row.addView(chevron)
        wrap.addView(row)
        val childScroll = LayerScrollView(ctx).apply {
            maxHeightPx = (rc.screenH * 0.34f).roundToInt().coerceAtLeast(dp(ctx, 120f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 26f)
                bottomMargin = dp(ctx, 4f)
            }
        }
        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(ctx, 2f), 0, dp(ctx, 2f))
        }
        childScroll.addView(inner, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        wrap.addView(childScroll)
        var populated = false
        fun sync(animate: Boolean) {
            val open = rc.isExpanded(key)
            if (open && !populated) {
                populated = true
                inner.addView(smallCardText(ctx, text, false, DETAIL_CSS, ConvStyle.TEXT_SOFT), LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            childScroll.visibility = if (open) View.VISIBLE else View.GONE
            if (animate) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
            else chevron.rotation = if (open) 90f else 0f
        }
        row.isClickable = true
        row.isFocusable = false
        row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
        row.setOnClickListener {
            rc.setExpanded(key, !rc.isExpanded(key))
            sync(true)
        }
        sync(false)
        return wrap
    }

    /** Layer 3: step rows (files open preview directly; operation rows expand detail inline). */
    private fun addStepRows(rc: RenderCtx, host: LinearLayout, st: JSONObject, keyBase: String, stepIndex: Int) {
        val ctx = rc.ctx
        val running = st.optInt("r", 0) == 1
        val labelText = st.optString("l", "").trim().ifEmpty { "Operation" }
        val edits = st.optJSONArray("ed")
        if (edits != null && edits.length() > 0) {
            for (ei in 0 until edits.length()) {
                val ed = edits.optJSONObject(ei) ?: continue
                host.addView(addEditFileRow(rc, st, ed, "$keyBase:ed$ei", running, labelText))
            }
            val hasOtherDetail = st.optString("c", "").isNotBlank() ||
                st.optString("o", "").isNotBlank() ||
                st.optString("m", "").isNotBlank() ||
                st.optString("df", st.optString("diff", "")).isNotBlank()
            if (hasOtherDetail) {
                host.addView(addOperationRow(rc, st, "$keyBase:op", labelText, running))
            }
            return
        }
        host.addView(addOperationRow(rc, st, keyBase, labelText, running))
    }

    /** File leaf: tapping loads/displays immediately; no expand-then-open double tap. */
    private fun addEditFileRow(
        rc: RenderCtx,
        st: JSONObject,
        ed: JSONObject,
        key: String,
        running: Boolean,
        fallbackLabel: String
    ): View {
        val ctx = rc.ctx
        val uri = ed.optString("p", ed.optString("uri", "")).trim()
        val name = ed.optString("n", ed.optString("name", "")).trim()
            .ifEmpty { uri.substringAfterLast('/').ifEmpty { fallbackLabel } }
        val added = ed.optInt("a", ed.optInt("added", 0))
        val removed = ed.optInt("d", ed.optInt("deleted", ed.optInt("removed", 0)))
        val kind = ed.optString("k", ed.optString("kind", "")).trim()
        val action = kind.ifEmpty { if (ed.optBoolean("created", false)) "Created" else "Edited" }
        val diff = ed.optString("df", ed.optString("diff", st.optString("df", st.optString("diff", "")))).trim()
        val cwd = ed.optString("w", ed.optString("cwd", st.optString("w", st.optString("cwd", "")))).trim()
        val fullPath = joinPath(cwd, uri)

        val row = smallRowShell(ctx, 28f)
        val icon = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ctx, 16f), dp(ctx, 16f)).apply {
                marginEnd = dp(ctx, 4f)
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            FileTypeIcons.apply(this, name.ifEmpty { uri })
        }
        row.addView(icon)
        val title = (action + " " + name).trim()
        val label: TextView = if (running) {
            ShimmerTextView(ctx).apply {
                applyConvType(SUMMARY_ROW_CSS, ConvStyle.TEXT_SOFT, ConvStyle.typeface(ctx), 3.2f)
                setShimmerColors(ConvStyle.MUTED, ConvStyle.TEXT)
                text = title
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = labelParams()
                setShimmering(true)
            }
        } else {
            smallLabel(ctx, title, SUMMARY_ROW_CSS, ConvStyle.TEXT_SOFT, ConvStyle.typeface(ctx), true)
        }
        row.addView(label)
        if (added > 0) {
            row.addView(TextView(ctx).apply {
                applyConvType(SUMMARY_ROW_CSS, ConvStyle.GREEN, ConvStyle.medium(ctx), 2.8f)
                text = "+$added"
                setPadding(dp(ctx, 5f), 0, 0, 0)
                maxLines = 1
            })
        }
        if (removed > 0) {
            row.addView(TextView(ctx).apply {
                applyConvType(SUMMARY_ROW_CSS, ConvStyle.RED, ConvStyle.medium(ctx), 2.8f)
                text = "-$removed"
                setPadding(dp(ctx, 3f), 0, 0, 0)
                maxLines = 1
            })
        }
        val meta = JSONObject()
            .put("uri", uri)
            .put("name", name)
            .put("added", added)
            .put("removed", removed)
            .put("text", diff)
            .put("cwd", cwd)
            .put("fullPath", fullPath)
            .put("key", key)
        row.isClickable = true
        row.isFocusable = false
        row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
        row.setOnClickListener {
            rc.onOpenFile?.invoke(meta)
        }
        return row
    }

    private fun joinPath(cwd: String, uri: String): String {
        if (cwd.isEmpty() || uri.isEmpty()) return uri
        val isAbsolute = uri.startsWith("/") ||
            (uri.length >= 2 && uri[0].isLetter() && uri[1] == ':') ||
            uri.startsWith("\\\\")
        return if (isAbsolute) uri else java.io.File(cwd, uri).path
    }

    private fun addOperationRow(
        rc: RenderCtx,
        st: JSONObject,
        key: String,
        labelText: String,
        running: Boolean
    ): View {
        val ctx = rc.ctx
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val row = smallRowShell(ctx, 28f)
        val label: TextView = if (running) {
            ShimmerTextView(ctx).apply {
                applyConvType(SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), 3.2f)
                setShimmerColors(ConvStyle.MUTED, ConvStyle.TEXT)
                text = labelText
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = labelParams()
                setShimmering(true)
            }
        } else {
            smallLabel(ctx, labelText, SUMMARY_ROW_CSS, ConvStyle.MUTED, ConvStyle.typeface(ctx), false)
        }
        val chevron = makeChevron(ctx, 12)
        row.addView(label)
        row.addView(chevron)
        wrap.addView(row)
        val detailScroll = LayerScrollView(ctx).apply {
            maxHeightPx = (rc.screenH * 0.30f).roundToInt().coerceAtLeast(dp(ctx, 100f))
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                marginStart = dp(ctx, 16f)
                topMargin = dp(ctx, 2f)
                bottomMargin = dp(ctx, 4f)
            }
        }
        val inner = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(ctx, 2f), dp(ctx, 4f))
        }
        detailScroll.addView(inner, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        wrap.addView(detailScroll)
        var populated = false
        fun sync(animate: Boolean) {
            val open = rc.isExpanded(key)
            if (open && !populated) {
                populated = true
                val body = buildStepDetailBody(ctx, st)
                inner.addView(body, LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
                ))
            }
            detailScroll.visibility = if (open) View.VISIBLE else View.GONE
            if (animate) chevron.animate().rotation(if (open) 90f else 0f).setDuration(140L).start()
            else chevron.rotation = if (open) 90f else 0f
        }
        row.isClickable = true
        row.isFocusable = false
        row.background = cvgRippleBg(ctx, Color.TRANSPARENT, 8f)
        row.setOnClickListener {
            rc.setExpanded(key, !rc.isExpanded(key))
            sync(true)
        }
        sync(false)
        return wrap
    }

    private fun thinkingCard(rc: RenderCtx, text: String): View {
        val ctx = rc.ctx
        return smallCard(ctx, 0xFFF8F9FB.toInt()).apply {
            addView(smallCardText(ctx, text, false, DETAIL_CSS, ConvStyle.TEXT_SOFT))
        }
    }

    private fun buildStepDetailBody(ctx: Context, step: JSONObject): View {
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val label = step.optString("l", "").trim().ifEmpty { "Operation" }
        val c = step.optString("c", "").trim()
        val o = step.optString("o", "").trim()
        val w = step.optString("w", "").trim()
        val m = step.optString("m", "").trim()
        val f = step.optString("f", "").trim()
        val x = step.optInt("x", 0)
        val n = step.optString("n", "").trim()
        val df = step.optString("df", step.optString("diff", "")).trim()
        var hasCard = false
        if (c.isNotEmpty() || o.isNotEmpty() || x != 0 || f.isNotEmpty() || w.isNotEmpty()) {
            val card = smallCard(ctx, ConvStyle.CODE_BG)
            if (c.isNotEmpty()) card.addView(smallCardText(ctx, "$ $c", true, DETAIL_CSS, ConvStyle.TEXT_SOFT))
            if (w.isNotEmpty()) {
                val cwd = smallCardText(ctx, "cwd: $w", true, DETAIL_SMALL_CSS, ConvStyle.MUTED)
                (cwd.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, 2f)
                card.addView(cwd)
            }
            if (o.isNotEmpty()) {
                val out = smallCardText(ctx, o, true, DETAIL_CSS, ConvStyle.TEXT)
                (out.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, 4f)
                card.addView(out)
            }
            if (x != 0) {
                val ex = smallCardText(ctx, "Exit code $x", true, DETAIL_CSS, ConvStyle.RED)
                (ex.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, 3f)
                card.addView(ex)
            }
            if (f.isNotEmpty()) {
                val fv = smallCardText(ctx, f, true, DETAIL_SMALL_CSS, ConvStyle.MUTED)
                (fv.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, 4f)
                card.addView(fv)
            }
            container.addView(card)
            hasCard = true
        }
        if (m.isNotEmpty()) {
            val card = smallCard(ctx, 0xFFF8F9FB.toInt())
            (card.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, if (hasCard) 4f else 0f)
            card.addView(smallCardText(ctx, m, false, DETAIL_CSS, ConvStyle.TEXT_SOFT))
            container.addView(card)
            hasCard = true
        }
        if (df.isNotEmpty()) {
            val card = smallCard(ctx, ConvStyle.CODE_BG)
            (card.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(ctx, if (hasCard) 4f else 0f)
            card.addView(smallCardText(ctx, df, true, DETAIL_CSS, ConvStyle.TEXT_SOFT))
            container.addView(card)
            hasCard = true
        }
        if (!hasCard) {
            val sb = StringBuilder(label)
            if (f.isNotEmpty()) sb.append("\n").append(f)
            if (n.isNotEmpty()) sb.append("\nTool: ").append(n)
            container.addView(smallCardText(ctx, sb.toString(), false, DETAIL_CSS, ConvStyle.TEXT_SOFT))
        }
        return container
    }

    // ---- styling helpers ---------------------------------------------------

    private fun smallRowShell(ctx: Context, startIndentDp: Float): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        minimumHeight = dp(ctx, 26f)
        setPadding(dp(ctx, 4f + startIndentDp), dp(ctx, 2f), dp(ctx, 4f), dp(ctx, 2f))
        isFocusable = false
        isFocusableInTouchMode = false
    }

    private fun smallLabel(
        ctx: Context,
        text: String,
        sizeCssPx: Float,
        color: Int,
        face: Typeface,
        singleLine: Boolean
    ): TextView = TextView(ctx).apply {
        applyConvType(sizeCssPx, color, face, 3.0f)
        this.text = text
        if (singleLine) {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        } else {
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
        }
        layoutParams = labelParams()
    }

    private fun labelParams(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun makeChevron(ctx: Context, sizeDp: Int): ImageView = ImageView(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(dp(ctx, sizeDp.toFloat()), dp(ctx, sizeDp.toFloat())).apply {
            marginStart = dp(ctx, 3f)
        }
        setImageResource(R.drawable.ic_chevron_right)
        setColorFilter(ConvStyle.MUTED)
        scaleType = ImageView.ScaleType.FIT_CENTER
    }

    private fun smallCard(ctx: Context, bg: Int): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = cvgRoundedBg(ctx, bg, 9f, 1f, ConvStyle.CODE_BORDER)
        setPadding(dp(ctx, 9f), dp(ctx, 7f), dp(ctx, 9f), dp(ctx, 7f))
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
    }

    private fun smallCardText(
        ctx: Context,
        text: String,
        mono: Boolean,
        sizeCssPx: Float,
        color: Int
    ): TextView = TextView(ctx).apply {
        val face = if (mono) Typeface.MONOSPACE else ConvStyle.typeface(ctx)
        applyConvType(sizeCssPx, color, face, 3.2f)
        this.text = text
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        isFocusable = false
        isFocusableInTouchMode = false
    }

    private fun formatDuration(totalSec: Int): String {
        if (totalSec < 60) return "${totalSec}s"
        val minutes = totalSec / 60
        val seconds = totalSec % 60
        if (minutes < 60) return if (seconds == 0) "${minutes}m" else "${minutes}m ${seconds}s"
        val hours = minutes / 60
        val remMin = minutes % 60
        return if (remMin == 0) "${hours}h" else "${hours}h ${remMin}m"
    }

    private fun dp(ctx: Context, value: Float): Int = ConvStyle.dp(ctx, value)
}
