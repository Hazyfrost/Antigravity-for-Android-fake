package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

/** Glacier-blue diffuse breathing glow anchored at the top or bottom screen edge. */
internal class GlacierGlowView(context: Context, private val fromBottom: Boolean) : View(context) {
    var phase: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val density = resources.displayMetrics.density
    private val intensityScale = if (fromBottom) 1f else 2f / 3f
    private var shaderReady = false

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val cx = w / 2f
        val cy = if (fromBottom) h.toFloat() else 0f
        paint.shader = RadialGradient(
            cx, cy, h.toFloat(),
            intArrayOf(
                Color.argb(182, 118, 214, 255),
                Color.argb(97, 86, 188, 255),
                Color.argb(42, 70, 166, 255),
                Color.argb(0, 70, 166, 255)
            ),
            floatArrayOf(0f, 0.38f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )
        shaderReady = true
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || !shaderReady) return
        val pulse = 0.58f + phase * 0.42f
        paint.alpha = (pulse * intensityScale * 255f).toInt().coerceIn(0, 255)
        val sx = maxOf(1f, (w * 0.76f) / h)
        val cx = w / 2f
        val cy = if (fromBottom) h else 0f
        val halfScaled = (w * 0.5f) / sx
        val save = canvas.save()
        canvas.scale(sx, 1f, cx, cy)
        canvas.drawRect(cx - halfScaled, 0f, cx + halfScaled, h, paint)
        canvas.restoreToCount(save)
    }
}

/**
 * Periodic 0.8s wave with up to 0.2s per-cycle random deviation; shared by the conversation loading halo.
 * Produces a smooth 0..1..0 curve that returns to zero at every cycle boundary so jitter never snaps.
 */
internal class LoadingGlowWave(
    private val random: Random = Random.Default,
    private val baseCycleMs: Long = BASE_CYCLE_MS,
    private val jitterMs: Long = RANDOM_JITTER_MS
) {
    private var cycleStartMs = 0L
    private var cycleDurationMs = baseCycleMs
    private var started = false

    val activeCycleDurationMs: Long get() = cycleDurationMs

    fun start(nowMs: Long) {
        started = true
        cycleStartMs = nowMs
        cycleDurationMs = nextCycleDuration()
    }

    fun reset() {
        started = false
        cycleStartMs = 0L
        cycleDurationMs = baseCycleMs
    }

    fun waveAt(nowMs: Long): Float {
        if (!started) return 0f
        if (nowMs < cycleStartMs) cycleStartMs = nowMs
        var elapsed = nowMs - cycleStartMs
        while (elapsed >= cycleDurationMs) {
            cycleStartMs += cycleDurationMs
            cycleDurationMs = nextCycleDuration()
            elapsed = nowMs - cycleStartMs
        }
        val progress = (elapsed.toDouble() / cycleDurationMs.toDouble()).coerceIn(0.0, 1.0)
        return (0.5 - 0.5 * cos(progress * PI * 2.0)).toFloat().coerceIn(0f, 1f)
    }

    private fun nextCycleDuration(): Long {
        val jitter = if (jitterMs > 0L) random.nextLong(0L, jitterMs + 1L) else 0L
        return baseCycleMs + jitter
    }

    companion object {
        const val BASE_CYCLE_MS = 800L
        const val RANDOM_JITTER_MS = 200L
    }
}

/**
 * Glacier-blue radial halo behind the gray Antigravity mark on the conversation loading mask.
 * Reuses GlacierGlowView's palette/stops and 0.58..1.0 pulse; driven by [LoadingGlowWave] on
 * Choreographer frames so only View alpha/scale update (no per-frame redraw traffic).
 */
internal class LoadingGlowView(context: Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val wave = LoadingGlowWave()
    private val choreographer = Choreographer.getInstance()
    private var running = false
    private var frameScheduled = false
    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            frameScheduled = false
            if (!running) return
            applyWave(wave.waveAt(SystemClock.uptimeMillis()))
            scheduleFrame()
        }
    }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
        setWillNotDraw(false)
        alpha = 0f
        scaleX = REST_SCALE
        scaleY = REST_SCALE
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val radius = minOf(w, h) * 0.5f
        paint.shader = RadialGradient(
            w / 2f, h / 2f, radius,
            intArrayOf(
                Color.argb(182, 118, 214, 255),
                Color.argb(97, 86, 188, 255),
                Color.argb(42, 70, 166, 255),
                Color.argb(0, 70, 166, 255)
            ),
            floatArrayOf(0f, 0.38f, 0.74f, 1f),
            Shader.TileMode.CLAMP
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || paint.shader == null) return
        canvas.drawRect(0f, 0f, w, h, paint)
    }

    fun startWave() {
        if (running) return
        running = true
        wave.start(SystemClock.uptimeMillis())
        applyWave(0f)
        scheduleFrame()
    }

    fun stopWave(resetVisual: Boolean = true) {
        running = false
        wave.reset()
        if (frameScheduled) {
            choreographer.removeFrameCallback(frameCallback)
            frameScheduled = false
        }
        if (resetVisual) {
            alpha = 0f
            scaleX = REST_SCALE
            scaleY = REST_SCALE
        }
    }

    private fun scheduleFrame() {
        if (!running || frameScheduled) return
        frameScheduled = true
        choreographer.postFrameCallback(frameCallback)
    }

    private fun applyWave(w: Float) {
        alpha = 0.58f + w * 0.42f
        val scale = 0.95f + w * 0.08f
        scaleX = scale
        scaleY = scale
    }

    override fun onDetachedFromWindow() {
        stopWave()
        super.onDetachedFromWindow()
    }

    private companion object {
        const val REST_SCALE = 0.95f
    }
}

/** Slowly rising and waving aurora light curtain shown while petting the cat. */
internal class AuroraCurtainView(context: Context) : View(context) {
    private val density = resources.displayMetrics.density
    private var reveal = 0f
    private var targetReveal = 0f
    private var revealAnim: ValueAnimator? = null
    private var flowAnim: ValueAnimator? = null
    private val renderer = VerticalAuraRenderer()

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

    fun setPettingActive(active: Boolean) {
        targetReveal = if (active) 1f else 0f
        ensureFlowRunning()
        revealAnim?.cancel()
        revealAnim = ValueAnimator.ofFloat(reveal, targetReveal).apply {
            duration = if (active) 1600L else 1300L
            interpolator = if (active) DecelerateInterpolator(1.4f) else AccelerateInterpolator(1.2f)
            addUpdateListener { anim ->
                reveal = anim.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    fun triggerRipple(xNorm: Float, strength: Float = 1.2f, speed: Float = 1.0f) {
        renderer.triggerRipple(xNorm, strength, speed)
        ensureFlowRunning()
        invalidate()
    }

    private fun ensureFlowRunning() {
        if (flowAnim != null) return
        flowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = VerticalAuraRenderer.FLOW_CYCLE_MS
            repeatCount = ValueAnimator.INFINITE
            interpolator = LinearInterpolator()
            addUpdateListener {
                if (reveal > 0.001f || targetReveal > 0.001f) invalidate()
            }
            start()
        }
    }

    fun pause() {
        revealAnim?.pause()
        flowAnim?.pause()
    }

    fun resume() {
        revealAnim?.resume()
        flowAnim?.resume()
    }

    fun release() {
        revealAnim?.cancel()
        flowAnim?.cancel()
        revealAnim = null
        flowAnim = null
    }

    private fun dp(value: Float): Float = value * density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f || reveal <= 0.001f) return
        renderer.draw(canvas, w, h, VerticalAuraRenderer.nowSeconds(), reveal, 1f)
    }
}
