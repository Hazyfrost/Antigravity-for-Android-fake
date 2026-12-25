package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View

/** Centered ~2/3-width hairline divider with a horizontal fade on both ends. */
class ConversationDividerView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    var lineColor: Int = 0xFFD8DCE0.toInt()
        set(value) {
            field = value
            invalidate()
        }

    init {
        setWillNotDraw(false)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val inset = w / 6f
        val left = inset
        val right = w - inset
        val thin = (density * 1f).coerceAtLeast(1f)
        val top = (h - thin) / 2f
        val solid = (lineColor and 0x00FFFFFF) or 0xFF000000.toInt()
        val clear = lineColor and 0x00FFFFFF
        paint.shader = LinearGradient(
            left, 0f, right, 0f,
            intArrayOf(clear, solid, clear),
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(left, top, right, top + thin, paint)
    }
}
