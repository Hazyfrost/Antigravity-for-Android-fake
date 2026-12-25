package com.antigravity.remoteapp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.LayerDrawable
import android.view.Choreographer
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import kotlin.math.abs
import kotlin.math.exp

/** Pure geometry for slot-based drag reorder (unit-testable, no Android types). */
internal object ReorderMath {
    /** Top of every slot for the given arrangement (`order[slot]` = original row index). */
    fun slotTops(order: IntArray, h: FloatArray, d: Float, firstTop: Float): FloatArray {
        val tops = FloatArray(order.size)
        var y = firstTop
        for (s in order.indices) {
            tops[s] = y
            y += h[order[s]] + d
        }
        return tops
    }

    /**
     * Moves the dragged row (currently in [slot]) across neighbours whose midline its [center]
     * passed by more than [hyst]. Mutates [order] in place and returns the new slot. Uses measured
     * row heights, so mixed single/double-line rows work.
     */
    fun reorder(
        order: IntArray,
        slot: Int,
        h: FloatArray,
        d: Float,
        firstTop: Float,
        center: Float,
        hyst: Float,
        minSlot: Int,
        maxSlot: Int
    ): Int {
        var cur = slot
        var guard = order.size * 2
        while (guard-- > 0) {
            val tops = slotTops(order, h, d, firstTop)
            if (cur < maxSlot) {
                val n = order[cur + 1]
                if (center > tops[cur + 1] + h[n] / 2f + hyst) {
                    swap(order, cur, cur + 1)
                    cur++
                    continue
                }
            }
            if (cur > minSlot) {
                val p = order[cur - 1]
                if (center < tops[cur - 1] + h[p] / 2f - hyst) {
                    swap(order, cur, cur - 1)
                    cur--
                    continue
                }
            }
            break
        }
        return cur
    }

    private fun swap(a: IntArray, i: Int, j: Int) {
        val t = a[i]
        a[i] = a[j]
        a[j] = t
    }

    /** Exact critically damped spring step (no overshoot). out[0]=position, out[1]=velocity. */
    fun springStep(x: Float, v: Float, target: Float, omega: Float, dt: Float, out: FloatArray) {
        val a = x - target
        val b = v + omega * a
        val e = exp(-omega * dt)
        out[0] = target + (a + b * dt) * e
        out[1] = (b - omega * (a + b * dt)) * e
    }
}

/** Interruptible critically damped springs (translationY) driven by Choreographer. */
internal class ReorderSpringDriver(
    count: Int,
    private val apply: (Int, Float) -> Unit
) : Choreographer.FrameCallback {
    companion object {
        const val OMEGA = 32f
    }

    private val pos = FloatArray(count)
    private val vel = FloatArray(count)
    private val target = FloatArray(count)
    private val out = FloatArray(2)
    private var running = false
    private var lastNanos = 0L

    var keepAlive = false
    var onTick: ((Float) -> Unit)? = null
    var onIdle: (() -> Unit)? = null

    fun setTarget(i: Int, value: Float) {
        target[i] = value
        start()
    }

    fun isSettled(): Boolean {
        for (i in pos.indices) {
            if (abs(pos[i] - target[i]) >= 0.35f || abs(vel[i]) >= 8f) return false
        }
        return true
    }

    fun start() {
        if (running) return
        running = true
        lastNanos = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    fun stop() {
        running = false
        Choreographer.getInstance().removeFrameCallback(this)
    }

    override fun doFrame(frameTimeNanos: Long) {
        if (!running) return
        val dt = if (lastNanos == 0L) 1f / 60f else ((frameTimeNanos - lastNanos) / 1e9f).coerceIn(0.001f, 0.034f)
        lastNanos = frameTimeNanos
        for (i in pos.indices) {
            if (abs(pos[i] - target[i]) < 0.35f && abs(vel[i]) < 8f) {
                if (pos[i] != target[i]) {
                    pos[i] = target[i]
                    vel[i] = 0f
                    apply(i, pos[i])
                }
                continue
            }
            ReorderMath.springStep(pos[i], vel[i], target[i], OMEGA, dt, out)
            pos[i] = out[0]
            vel[i] = out[1]
            apply(i, pos[i])
        }
        onTick?.invoke(dt)
        if (keepAlive || !isSettled()) {
            Choreographer.getInstance().postFrameCallback(this)
        } else {
            running = false
            onIdle?.invoke()
        }
    }
}

/** Rounded inset card drawn on top of the row background while the row is lifted. */
internal class CardLiftDrawable(
    private val color: Int,
    private val insetPx: Float,
    private val radiusPx: Float
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    var progress = 0f
        set(value) {
            field = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        if (progress <= 0f) return
        val b = bounds
        val i = insetPx * progress
        rect.set(b.left + i, b.top.toFloat(), b.right - i, b.bottom.toFloat())
        paint.color = color
        paint.alpha = (255 * progress).toInt().coerceIn(0, 255)
        val r = radiusPx * progress
        canvas.drawRoundRect(rect, r, r, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** Flat row -> floating rounded card (inset, radius, shadow, 1.02 scale) using composite-only properties. */
internal class RowLift(
    private val row: View,
    cardColor: Int,
    private val insetPx: Float,
    private val radiusPx: Float,
    private val elevationPx: Float
) {
    private val card = CardLiftDrawable(cardColor, insetPx, radiusPx)
    private val originalBackground: Drawable? = row.background
    private val originalOutline: ViewOutlineProvider? = row.outlineProvider
    private val originalElevation = row.elevation
    private var progress = 0f
    private var animator: ValueAnimator? = null
    private val ease = PathInterpolator(0.2f, 0f, 0f, 1f)

    init {
        row.background = LayerDrawable(arrayOf(originalBackground ?: ColorDrawable(0), card))
        row.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                val i = (insetPx * progress).toInt()
                outline.setRoundRect(i, 0, view.width - i, view.height, radiusPx * progress)
                outline.alpha = progress
            }
        }
        row.clipToOutline = false
    }

    private fun applyProgress(p: Float) {
        progress = p
        card.progress = p
        val s = 1f + 0.02f * p
        row.scaleX = s
        row.scaleY = s
        row.elevation = originalElevation + elevationPx * p
        row.invalidateOutline()
    }

    private fun animateTo(target: Float, durationMs: Long, end: (() -> Unit)?) {
        animator?.cancel()
        val a = ValueAnimator.ofFloat(progress, target)
        a.duration = durationMs
        a.interpolator = ease
        a.addUpdateListener { applyProgress(it.animatedValue as Float) }
        a.addListener(object : AnimatorListenerAdapter() {
            private var cancelled = false
            override fun onAnimationCancel(animation: Animator) {
                cancelled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (!cancelled) end?.invoke()
            }
        })
        animator = a
        a.start()
    }

    fun lift() = animateTo(1f, 135L, null)

    fun settle(end: () -> Unit) = animateTo(0f, 150L) {
        restoreNow()
        end()
    }

    fun restoreNow() {
        animator?.cancel()
        animator = null
        row.background = originalBackground
        row.outlineProvider = originalOutline ?: ViewOutlineProvider.BACKGROUND
        row.elevation = originalElevation
        row.scaleX = 1f
        row.scaleY = 1f
        row.invalidateOutline()
    }
}
