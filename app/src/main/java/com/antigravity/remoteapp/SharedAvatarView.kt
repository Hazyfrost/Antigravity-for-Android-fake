package com.antigravity.remoteapp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.animation.DecelerateInterpolator
import kotlin.math.abs

internal data class AvatarVisual(
    val bitmap: android.graphics.Bitmap?,
    val initial: String,
    val googleRing: Boolean,
    val circleColor: Int,
    val initialColor: Int,
    val ringGapColor: Int,
    val key: String = "",
    val instantBitmap: Boolean = true
)

/**
 * Shared-element avatar drawn at its base (profile) size; the host scales and translates it
 * exclusively via GPU properties (translationX/Y, scaleX/Y) during transitions.
 */
internal class SharedAvatarView(context: Context) : View(context) {
    var visual: AvatarVisual? = null
    var circleBasePx: Float = 1f
    var outerBasePx: Float = 1f
    var targetDiameterPx: Float = 1f
    var ringDrawable: GoogleOneAvatarRingDrawable? = null

    private var startCircleColor: Int = 0xFFFFFFFF.toInt()
    private var startInitialColor: Int = 0xFFFFFFFF.toInt()

    var colorBlend: Float = 1f
        set(value) {
            val c = value.coerceIn(0f, 1f)
            if (abs(c - field) > 0.01f) {
                field = c
                invalidate()
            }
        }

    var ringAlpha: Float = 1f
        set(value) {
            field = value.coerceIn(0f, 1f)
            ringDrawable?.alpha = (field * 255f).toInt()
            invalidate()
        }

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = ShellFonts.medium(context)
    }
    private val circlePath = Path()
    private val circleRect = RectF()
    private val srcRect = Rect()
    private val dstRect = RectF()

    private var hasVisual = false
    private var visualKey: String = ""
    private var baseBitmap: Bitmap? = null
    private var overlayBitmap: Bitmap? = null
    private var overlayAlpha: Float = 1f
    private var overlayAnimator: ValueAnimator? = null
    private var overlayToken: Int = 0

    init {
        outlineProvider = null
        clipToOutline = false
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        pivotX = w / 2f
        pivotY = h / 2f
    }

    override fun onDetachedFromWindow() {
        overlayToken++
        overlayAnimator?.cancel()
        overlayAnimator = null
        if (overlayBitmap != null) {
            baseBitmap = overlayBitmap
            overlayBitmap = null
            overlayAlpha = 1f
        }
        ringDrawable?.stopAtRest()
        super.onDetachedFromWindow()
    }

    override fun verifyDrawable(who: Drawable): Boolean =
        who === ringDrawable || super.verifyDrawable(who)

    fun startRingLoop(loopStartMs: Long) {
        ringDrawable?.startLoop(loopStartMs)
    }

    fun stopRingAnimation() {
        ringDrawable?.stopAtRest()
    }

    fun configure(
        visual: AvatarVisual,
        startCircleColor: Int,
        startInitialColor: Int,
        circleBasePx: Float,
        outerBasePx: Float,
        targetDiameterPx: Float
    ) {
        this.visual = visual
        this.startCircleColor = startCircleColor
        this.startInitialColor = startInitialColor
        this.circleBasePx = circleBasePx
        this.outerBasePx = outerBasePx
        this.targetDiameterPx = targetDiameterPx
        val baseScale = circleBasePx / dp(84f)
        if (visual.googleRing) {
            val strokeWidthPx = dp(4f) * baseScale
            val existing = ringDrawable
            if (existing == null) {
                val fresh = GoogleOneAvatarRingDrawable(strokeWidthPx, visual.ringGapColor)
                fresh.callback = this
                fresh.onInvalidated = {
                    invalidate()
                    (parent as? View)?.invalidate()
                }
                fresh.alpha = (ringAlpha.coerceIn(0f, 1f) * 255f).toInt()
                ringDrawable = fresh
            } else {
                existing.updateStyle(strokeWidthPx, visual.ringGapColor)
                existing.alpha = (ringAlpha.coerceIn(0f, 1f) * 255f).toInt()
            }
        } else {
            ringDrawable?.let {
                it.stopAtRest()
                it.callback = null
                it.onInvalidated = null
            }
            ringDrawable = null
        }
        textPaint.typeface = ShellFonts.medium(context)
        textPaint.textSize = sp(34f) * baseScale
        updateBitmapVisual(visual)
        invalidate()
    }

    private fun updateBitmapVisual(visual: AvatarVisual) {
        val nextKey = visual.key
        val nextBitmap = visual.bitmap
        if (!hasVisual || nextKey != visualKey) {
            hasVisual = true
            visualKey = nextKey
            overlayToken++
            overlayAnimator?.cancel()
            overlayAnimator = null
            baseBitmap = nextBitmap
            overlayBitmap = null
            overlayAlpha = 1f
            return
        }
        if (nextBitmap === baseBitmap || nextBitmap === overlayBitmap) return
        if (nextBitmap == null) {
            overlayToken++
            overlayAnimator?.cancel()
            overlayAnimator = null
            baseBitmap = null
            overlayBitmap = null
            overlayAlpha = 1f
            return
        }
        if (baseBitmap == null) {
            baseBitmap = nextBitmap
            overlayBitmap = null
            overlayAlpha = 1f
            return
        }
        startOverlay(nextBitmap, visual.instantBitmap)
    }

    private fun startOverlay(bitmap: Bitmap, instant: Boolean) {
        overlayAnimator?.cancel()
        overlayAnimator = null
        overlayToken++
        overlayBitmap = bitmap
        if (instant) {
            overlayAlpha = 1f
            invalidate()
            return
        }
        overlayAlpha = 0f
        val token = overlayToken
        postOnAnimation {
            if (token != overlayToken) return@postOnAnimation
            postOnAnimation {
                if (token != overlayToken) return@postOnAnimation
                val anim = ValueAnimator.ofFloat(0f, 1f)
                anim.duration = 200L
                anim.interpolator = DecelerateInterpolator(1.8f)
                anim.addUpdateListener { overlayAlpha = it.animatedValue as Float; invalidate() }
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (overlayAnimator === animation) overlayAnimator = null
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        if (overlayAnimator === animation) overlayAnimator = null
                    }
                })
                overlayAnimator = anim
                anim.start()
            }
        }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val v = visual ?: return
        val w = width
        val h = height
        if (w <= 0 || h <= 0) return
        val minSide = minOf(w, h).toFloat()
        val diameter = circleBasePx.coerceAtMost(minSide)
        val inset = (minSide - diameter) / 2f
        circleRect.set(inset, inset, inset + diameter, inset + diameter)

        fillPaint.color = blendColor(startCircleColor, v.circleColor, colorBlend)
        canvas.drawOval(circleRect, fillPaint)

        canvas.save()
        circlePath.reset()
        circlePath.addOval(circleRect, Path.Direction.CW)
        canvas.clipPath(circlePath)
        val bmp = baseBitmap
        val overlay = overlayBitmap
        val hasBitmap = (bmp != null && bmp.width > 0 && bmp.height > 0) ||
            (overlay != null && overlay.width > 0 && overlay.height > 0)
        if (bmp != null && bmp.width > 0 && bmp.height > 0) {
            drawBitmapClipped(canvas, bmp, circleRect, diameter, 255)
        }
        if (overlay != null && overlay.width > 0 && overlay.height > 0 && overlayAlpha > 0.001f) {
            val alpha = (overlayAlpha.coerceIn(0f, 1f) * 255f).toInt()
            drawBitmapClipped(canvas, overlay, circleRect, diameter, alpha)
        }
        if (!hasBitmap) {
            textPaint.color = blendColor(startInitialColor, v.initialColor, colorBlend)
            val fm = textPaint.fontMetrics
            val baseline = circleRect.centerY() - (fm.ascent + fm.descent) / 2f
            canvas.drawText(v.initial, circleRect.centerX(), baseline, textPaint)
        }
        canvas.restore()

        if (v.googleRing) {
            ringDrawable?.let {
                it.setBounds(0, 0, w, h)
                it.draw(canvas)
            }
        }
    }

    private fun drawBitmapClipped(canvas: Canvas, bmp: Bitmap, circleRect: RectF, diameter: Float, alpha: Int) {
        val bmpRatio = bmp.width.toFloat() / bmp.height.toFloat()
        if (bmpRatio > 1f) {
            val srcW = bmp.height
            val left = (bmp.width - srcW) / 2
            srcRect.set(left, 0, left + srcW, bmp.height)
        } else {
            val srcH = bmp.width
            val top = (bmp.height - srcH) / 2
            srcRect.set(0, top, bmp.width, top + srcH)
        }
        dstRect.set(circleRect.left, circleRect.top, circleRect.left + diameter, circleRect.top + diameter)
        bitmapPaint.alpha = alpha
        canvas.drawBitmap(bmp, srcRect, dstRect, bitmapPaint)
        bitmapPaint.alpha = 255
    }

    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        val a = (((from ushr 24) and 0xFF) * (1f - f) + ((to ushr 24) and 0xFF) * f).toInt()
        val r = (((from ushr 16) and 0xFF) * (1f - f) + ((to ushr 16) and 0xFF) * f).toInt()
        val g = (((from ushr 8) and 0xFF) * (1f - f) + ((to ushr 8) and 0xFF) * f).toInt()
        val b = ((from and 0xFF) * (1f - f) + (to and 0xFF) * f).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun sp(v: Float): Float = v * resources.displayMetrics.scaledDensity
}
