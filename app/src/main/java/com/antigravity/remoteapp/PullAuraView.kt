package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.View
import android.view.animation.LinearInterpolator
import kotlin.math.abs
import kotlin.math.exp

/** Fragment-shader driven aurora + droplet ripple overlay for pull-to-refresh. */
internal class PullAuraView(context: Context) : View(context) {
    var auraPalette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            invalidate()
        }

    private var targetPullPx = 0f
    private var targetProgress = 0f
    private var targetGrow = 0f
    private var shownPullPx = 0f
    private var shownProgress = 0f
    private var shownGrow = 0f
    private var dispersing = false
    private var disperse = 0f
    private var disperseElapsedSec = 0f
    private var disperseStartPullPx = 0f
    private var disperseStartProgress = 0f
    private var disperseStartGrow = 0f
    private var lastTickMs = 0L
    private var flowAnim: ValueAnimator? = null
    private val density = resources.displayMetrics.density
    // Conversations pull-to-refresh: top boundary is a downward-dipping arc.
    private val renderer = VerticalAuraRenderer().apply { arcDepth = 0.32f }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
        setLayerType(LAYER_TYPE_HARDWARE, null)
        pivotX = 0f
        pivotY = 0f
        scaleX = 1f / VerticalAuraRenderer.RENDER_SCALE
        scaleY = 1f / VerticalAuraRenderer.RENDER_SCALE
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val fullW = MeasureSpec.getSize(widthMeasureSpec)
        val fullH = MeasureSpec.getSize(heightMeasureSpec)
        if (fullW > 0 && fullH > 0) {
            setMeasuredDimension(
                maxOf(1, (fullW * VerticalAuraRenderer.RENDER_SCALE + 0.5f).toInt()),
                maxOf(1, (fullH * VerticalAuraRenderer.RENDER_SCALE + 0.5f).toInt())
            )
        }
    }

    fun setPalette(palette: ShellPalette) {
        auraPalette = palette
        invalidate()
    }

    fun setPull(pullPx: Float, progress: Float) {
        val active = pullPx > 1f && progress > 0.001f
        if (active) {
            dispersing = false
            disperse = 0f
            disperseElapsedSec = 0f
            targetPullPx = pullPx
            targetProgress = progress.coerceIn(0f, 1f)
            targetGrow = targetProgress
            if (lastTickMs == 0L) lastTickMs = SystemClock.uptimeMillis()
            ensureFlowRunning()
            invalidate()
        } else {
            targetPullPx = 0f
            targetProgress = 0f
            targetGrow = 0f
            if (!dispersing && (shownGrow > SNAP_EPS || shownProgress > SNAP_EPS || shownPullPx > 0.05f)) {
                dispersing = true
                disperse = 0f
                disperseElapsedSec = 0f
                disperseStartGrow = shownGrow
                disperseStartProgress = shownProgress
                disperseStartPullPx = shownPullPx
            }
            if (dispersing) {
                if (lastTickMs == 0L) lastTickMs = SystemClock.uptimeMillis()
                ensureFlowRunning()
                invalidate()
            } else {
                shownProgress = 0f
                shownPullPx = 0f
                shownGrow = 0f
                disperse = 0f
                lastTickMs = 0L
                stopFlowIfIdle()
            }
        }
    }

    /** Frame-synchronous easing; when idle the glow disperses in place instead of retracting down. */
    private fun advance(dtSec: Float) {
        val dt = dtSec.coerceIn(0f, MAX_FRAME_DT_SEC)
        if (dt <= 0f) return
        if (dispersing) {
            disperseElapsedSec += dt
            val t = (disperseElapsedSec / DISPERSE_DURATION_SEC).coerceIn(0f, 1f)
            disperse = t * t * (3f - 2f * t)
            // Hold spatial extent steady so the shader diffuses/blur-fades it in place.
            shownGrow = disperseStartGrow
            shownProgress = disperseStartProgress
            shownPullPx = disperseStartPullPx
            if (t >= 1f) {
                dispersing = false
                disperse = 0f
                shownGrow = 0f
                shownProgress = 0f
                shownPullPx = 0f
                lastTickMs = 0L
                stopFlowIfIdle()
            }
            return
        }
        val fadeK = 1f - exp(-dt / PULL_FADE_TAU_SEC)
        val growK = 1f - exp(-dt / (if (targetGrow >= shownGrow) GROW_RISE_TAU_SEC else GROW_FALL_TAU_SEC))
        shownProgress += (targetProgress - shownProgress) * fadeK
        shownPullPx += (targetPullPx - shownPullPx) * fadeK
        shownGrow += (targetGrow - shownGrow) * growK
        if (abs(shownProgress - targetProgress) < SNAP_EPS) shownProgress = targetProgress
        if (abs(shownPullPx - targetPullPx) < 0.05f) shownPullPx = targetPullPx
        if (abs(shownGrow - targetGrow) < SNAP_EPS) shownGrow = targetGrow
        if (targetProgress <= 0.0005f && targetGrow <= 0.0005f &&
            shownProgress <= SNAP_EPS && shownGrow <= SNAP_EPS) {
            shownProgress = 0f
            shownPullPx = 0f
            shownGrow = 0f
            lastTickMs = 0L
            stopFlowIfIdle()
        }
    }

    private fun ensureFlowRunning() {
        if (flowAnim != null) return
        flowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = VerticalAuraRenderer.FLOW_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                val now = SystemClock.uptimeMillis()
                val dt = (now - lastTickMs) / 1000f
                lastTickMs = now
                advance(dt)
                invalidate()
            }
            start()
        }
    }

    private fun stopFlowIfIdle() {
        if (shownProgress <= SNAP_EPS && shownGrow <= SNAP_EPS) {
            flowAnim?.cancel()
            flowAnim = null
        }
    }

    override fun onDetachedFromWindow() {
        flowAnim?.cancel()
        flowAnim = null
        lastTickMs = 0L
        dispersing = false
        disperse = 0f
        disperseElapsedSec = 0f
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || shownProgress <= 0.001f || shownGrow <= 0.001f) return
        val pullNorm = (shownPullPx / dp(86f)).coerceIn(0f, 1f)
        renderer.draw(canvas, w, h, VerticalAuraRenderer.nowSeconds(), shownProgress, pullNorm, shownGrow, disperse)
    }

    private fun dp(value: Float): Float = value * density

    private companion object {
        const val PULL_FADE_TAU_SEC = 0.085f
        const val GROW_RISE_TAU_SEC = 0.14f
        const val GROW_FALL_TAU_SEC = 0.09f
        const val DISPERSE_DURATION_SEC = 0.62f
        const val MAX_FRAME_DT_SEC = 0.032f
        const val SNAP_EPS = 0.0012f
    }
}
