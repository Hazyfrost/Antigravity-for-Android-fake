package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min

private fun indicatorWithAlpha(color: Int, alpha: Float): Int {
    val a = (alpha.coerceIn(0f, 1f) * 255f + 0.5f).toInt()
    return (a shl 24) or (color and 0x00FFFFFF)
}

/**
 * Antigravity-style unread badge: a bright blue center dot wrapped in a slightly dimmer,
 * translucent blue ring (drawn as a soft halo disk behind the dot).
 */
class UnreadIndicatorView(context: Context, dark: Boolean) : View(context) {
    private val accent = if (dark) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8")
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = accent
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = indicatorWithAlpha(accent, if (dark) 0.34f else 0.26f)
    }

    init {
        contentDescription = "Unread"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        canvas.drawCircle(cx, cy, size * 0.44f, ringPaint)
        canvas.drawCircle(cx, cy, size * 0.21f, dotPaint)
    }
}

/**
 * Antigravity-style running conversation indicator: a 2x2 cluster of four gray dots
 * whose opacity ripples diagonally, matching the client's active-session animation.
 */
class RunningDotsView(context: Context, dark: Boolean) : View(context) {
    private val baseColor = if (dark) Color.parseColor("#E8EAED") else Color.parseColor("#3C3C3C")
    private val paints = Array(4) { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL } }
    private val diagonalOffsets = floatArrayOf(0f, 0.24f, 0.30f, 0.54f)
    private var phase = 0f
    private var animator: ValueAnimator? = null
    private var attached = false
    private var aggregatedVisible = true

    init {
        contentDescription = "Running"
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
    }

    private fun syncAnimation() {
        val shouldAnimate = attached && aggregatedVisible && visibility == View.VISIBLE
        if (shouldAnimate) {
            if (animator == null) {
                animator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1250L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener { anim ->
                        phase = anim.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            animator?.cancel()
            animator = null
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        attached = true
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        attached = false
        syncAnimation()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        aggregatedVisible = isVisible
        syncAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        if (size <= 0f) return
        val cx = width / 2f
        val cy = height / 2f
        val offset = size * 0.23f
        val radius = size * 0.145f
        val xs = floatArrayOf(cx - offset, cx + offset, cx - offset, cx + offset)
        val ys = floatArrayOf(cy - offset, cy - offset, cy + offset, cy + offset)
        for (i in 0 until 4) {
            val wave = 0.5f + 0.5f * cos((2.0 * PI * (phase - diagonalOffsets[i])).toFloat())
            val alpha = 0.18f + 0.76f * wave
            paints[i].color = indicatorWithAlpha(baseColor, alpha)
            canvas.drawCircle(xs[i], ys[i], radius, paints[i])
        }
    }
}
