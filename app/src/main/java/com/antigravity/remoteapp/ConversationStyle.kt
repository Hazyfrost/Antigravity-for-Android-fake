package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextPaint
import android.text.style.ReplacementSpan
import android.text.style.TypefaceSpan
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.TextView
import kotlin.math.min

/** Shared visual constants/tokens replicating the official Antigravity conversation page. */
internal object ConvStyle {
    const val WHITE = 0xFFFFFFFF.toInt()
    const val TEXT = 0xFF0A0A0C.toInt()
    const val TEXT_SOFT = 0xFF3F3F46.toInt()
    const val SECONDARY = 0xFF444746.toInt()
    const val MUTED = 0xFF6B6B70.toInt()
    const val PLACEHOLDER = 0x990A0A0C.toInt()
    const val ACCENT = 0xFF1A73E8.toInt()
    const val ACCENT_DARK = 0xFF0B57D0.toInt()
    const val BUBBLE_BORDER = 0x160A0A0C
    const val CARD_BORDER = 0xFFE1E4E8.toInt()
    const val DIVIDER = 0xFFE7E9EC.toInt()
    const val CODE_BG = 0xFFF5F6F8.toInt()
    const val CODE_BORDER = 0xFFE5E8EC.toInt()
    const val PILL_BG = 0xFFF0F4F9.toInt()
    const val GREEN = 0xFF1E8E3E.toInt()
    const val RED = 0xFFD93025.toInt()
    const val STOP_RED = 0xFFEA4335.toInt()

    private var regularTypeface: Typeface? = null

    fun dp(ctx: Context, value: Float): Int =
        (value * ctx.resources.displayMetrics.density + 0.5f).toInt()

    fun px(ctx: Context, value: Float): Float =
        value * ctx.resources.displayMetrics.density

    fun typeface(ctx: Context): Typeface = regularTypeface ?: try {
        Typeface.createFromAsset(ctx.applicationContext.assets, "fonts/gemini_sans.ttf")
    } catch (_: Exception) {
        Typeface.SANS_SERIF
    }.also { regularTypeface = it }

    fun medium(ctx: Context): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(typeface(ctx), 500, false)
        else typeface(ctx)

    fun semibold(ctx: Context): Typeface =
        if (Build.VERSION.SDK_INT >= 28) Typeface.create(typeface(ctx), 600, false)
        else Typeface.create(typeface(ctx), Typeface.BOLD)

    fun bold(ctx: Context): Typeface = Typeface.create(typeface(ctx), Typeface.BOLD)
}

internal fun cvgRoundedBg(
    ctx: Context,
    color: Int,
    radiusDp: Float,
    strokeDp: Float = 0f,
    strokeColor: Int = Color.TRANSPARENT
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    cornerRadius = ConvStyle.px(ctx, radiusDp)
    setColor(color)
    if (strokeDp > 0f) setStroke(ConvStyle.dp(ctx, strokeDp), strokeColor)
}

internal fun cvgRippleBg(
    ctx: Context,
    color: Int,
    radiusDp: Float,
    rippleColor: Int = 0x1F000000,
    strokeDp: Float = 0f,
    strokeColor: Int = Color.TRANSPARENT
): RippleDrawable = RippleDrawable(
    ColorStateList.valueOf(rippleColor),
    cvgRoundedBg(ctx, color, radiusDp, strokeDp, strokeColor),
    null
)

internal fun cvgOvalRipple(ctx: Context, rippleColor: Int = 0x1F000000): RippleDrawable =
    RippleDrawable(
        ColorStateList.valueOf(rippleColor),
        GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.TRANSPARENT)
        },
        null
    )

internal fun TextView.applyConvType(
    sizeCssPx: Float,
    color: Int,
    face: Typeface = ConvStyle.typeface(context),
    lineSpacingExtraPx: Float = 0f
) {
    setTextSize(TypedValue.COMPLEX_UNIT_PX, ConvStyle.px(context, sizeCssPx))
    setTextColor(color)
    typeface = face
    includeFontPadding = false
    if (lineSpacingExtraPx > 0f) {
        setLineSpacing(ConvStyle.px(context, lineSpacingExtraPx), 1f)
    }
}

/** Small 14dp circular progress ring used in the composer context pill. */
class ContextRingView(context: Context) : android.view.View(context) {
    private val stroke = ConvStyle.px(context, 1.8f)
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        color = 0xFFD7DDE7.toInt()
    }
    private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = stroke
        strokeCap = Paint.Cap.ROUND
        color = ConvStyle.ACCENT
    }
    private var percent: Float = 0f

    init {
        layoutParams = ViewGroup.LayoutParams(ConvStyle.dp(context, 14f), ConvStyle.dp(context, 14f))
    }

    fun setPercent(value: Float) {
        val next = value.coerceIn(0f, 100f)
        if (next == percent) return
        percent = next
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = min(width, height) / 2f - stroke
        if (radius <= 0f) return
        canvas.drawCircle(cx, cy, radius, trackPaint)
        if (percent > 0f) {
            arcPaint.color = when {
                percent >= 90f -> ConvStyle.RED
                percent >= 75f -> 0xFFF9AB00.toInt()
                else -> ConvStyle.ACCENT
            }
            val sweep = (360f * percent / 100f).coerceAtLeast(8f).coerceAtMost(359f)
            canvas.drawArc(cx - radius, cy - radius, cx + radius, cy + radius, -90f, sweep, false, arcPaint)
        }
    }
}

/** Official-style circular send / stop button (custom drawn for crisp pixel parity). */
class ComposerActionButton(context: Context) : android.view.View(context) {
    enum class State { EMPTY, READY, STOP, SENDING }

    var state: State = State.EMPTY
        set(value) {
            field = value
            isClickable = value == State.READY || value == State.STOP
            contentDescription = if (value == State.STOP) "Stop generating" else "Send message"
            invalidate()
        }

    private val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = ConvStyle.px(context, 2.1f)
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val stopPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    init {
        isFocusable = true
        isClickable = false
        minimumWidth = ConvStyle.dp(context, 40f)
        minimumHeight = ConvStyle.dp(context, 40f)
        layoutParams = ViewGroup.LayoutParams(ConvStyle.dp(context, 40f), ConvStyle.dp(context, 40f))
    }

    override fun drawableStateChanged() {
        super.drawableStateChanged()
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val radius = ConvStyle.px(context, 15f)
        when (state) {
            State.STOP -> {
                circlePaint.color = if (isPressed) 0x220A0A0C else 0x120A0A0C
                canvas.drawCircle(cx, cy, radius, circlePaint)
                stopPaint.color = ConvStyle.STOP_RED
                val half = ConvStyle.px(context, 5f)
                canvas.drawRoundRect(
                    RectF(cx - half, cy - half, cx + half, cy + half),
                    ConvStyle.px(context, 2.2f), ConvStyle.px(context, 2.2f), stopPaint
                )
            }
            State.READY, State.EMPTY, State.SENDING -> {
                val ready = state == State.READY
                circlePaint.color = if (ready) {
                    if (isPressed) ConvStyle.ACCENT_DARK else ConvStyle.ACCENT
                } else {
                    0xFFE8F0FE.toInt()
                }
                canvas.drawCircle(cx, cy, radius, circlePaint)
                arrowPaint.color = if (ready) Color.WHITE else ConvStyle.ACCENT
                val halfH = ConvStyle.px(context, 4.4f)
                val halfW = ConvStyle.px(context, 3.9f)
                val top = cy - halfH
                val bottom = cy + halfH
                canvas.drawLine(cx, bottom, cx, top, arrowPaint)
                canvas.drawLine(cx, top, cx - halfW, top + halfW, arrowPaint)
                canvas.drawLine(cx, top, cx + halfW, top + halfW, arrowPaint)
            }
        }
    }
}

internal class ConvTypefaceSpan(private val tf: Typeface) : TypefaceSpan("sans-serif") {
    override fun updateDrawState(ds: TextPaint) { ds.typeface = tf }
    override fun updateMeasureState(ds: TextPaint) { ds.typeface = tf }
}

/** Rounded inline-code chip matching official `rounded bg-muted px-1 py-0.5 text-[0.9em]`. */
internal class RoundCodeSpan(
    private val density: Float,
    private val textSizePx: Float
) : ReplacementSpan() {
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val mono = Typeface.MONOSPACE

    override fun getSize(
        paint: Paint, text: CharSequence, start: Int, end: Int, fm: Paint.FontMetricsInt?
    ): Int {
        val p = TextPaint(paint)
        p.typeface = mono
        p.textSize = textSizePx
        return (p.measureText(text, start, end) + 8f * density).toInt()
    }

    override fun draw(
        canvas: Canvas, text: CharSequence, start: Int, end: Int,
        x: Float, top: Int, y: Int, bottom: Int, paint: Paint
    ) {
        val p = TextPaint(paint)
        p.typeface = mono
        p.textSize = textSizePx
        p.color = 0xFF3B4A62.toInt()
        val pad = 4f * density
        val fm = p.fontMetrics
        val width = p.measureText(text, start, end) + pad * 2f
        bgPaint.color = 0x120A0A0C
        val rTop = y + fm.ascent - 1.5f * density
        val rBottom = y + fm.descent + 1.5f * density
        val radius = 4f * density
        canvas.drawRoundRect(x, rTop, x + width, rBottom, radius, radius, bgPaint)
        canvas.drawText(text, start, end, x + pad, y.toFloat(), p)
    }
}
