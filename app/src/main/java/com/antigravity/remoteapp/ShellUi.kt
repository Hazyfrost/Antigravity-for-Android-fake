package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat

/** Rounded Gemini-style geometric typeface bundled locally with explicit weight axes (500/600/700). */
object ShellFonts {
    @Volatile private var regularTf: Typeface? = null
    @Volatile private var mediumTf: Typeface? = null
    @Volatile private var boldTf: Typeface? = null

    private fun buildWeight(context: Context, weight: Int): Typeface {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                return Typeface.Builder(context.applicationContext.assets, "fonts/gemini_sans.ttf")
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            } catch (_: Exception) {
            }
        }
        val fallback = try {
            ResourcesCompat.getFont(context.applicationContext, R.font.gemini_sans)
        } catch (_: Exception) {
            null
        } ?: Typeface.SANS_SERIF
        return if (weight >= 600) Typeface.create(fallback, Typeface.BOLD) else fallback
    }

    fun regular(context: Context): Typeface =
        regularTf ?: buildWeight(context, 500).also { regularTf = it }

    fun medium(context: Context): Typeface =
        mediumTf ?: buildWeight(context, 600).also { mediumTf = it }

    fun bold(context: Context): Typeface =
        boldTf ?: buildWeight(context, 700).also { boldTf = it }
}

/** Bottom navigation tabs for the native shell. Terminal launches its own activity. */
enum class ShellTab {
    CONVERSATIONS, AUTOMATIONS, TERMINAL, PLUGINS, PROFILE
}

/** Light / dark Google-style palette shared by native shell views. */
data class ShellPalette(
    val dark: Boolean,
    val background: Int,
    val surface: Int,
    val surfaceAlt: Int,
    val text: Int,
    val textSecondary: Int,
    val divider: Int,
    val accent: Int,
    val accentContainer: Int,
    val onAccent: Int,
    val ripple: Int
) {
    companion object {
        fun of(dark: Boolean): ShellPalette = if (dark) {
            ShellPalette(
                dark = true,
                background = 0xFF131314.toInt(),
                surface = 0xFF1E1F20.toInt(),
                surfaceAlt = 0xFF282A2C.toInt(),
                text = 0xFFE3E3E3.toInt(),
                textSecondary = 0xFFA8C7FA.toInt().let { 0xFFC4C7C5.toInt() },
                divider = 0xFF2D2F31.toInt(),
                accent = 0xFFA8C7FA.toInt(),
                accentContainer = 0xFF004A77.toInt(),
                onAccent = 0xFF062E6F.toInt(),
                ripple = 0x33FFFFFF
            )
        } else {
            ShellPalette(
                dark = false,
                background = 0xFFF0F4F9.toInt(),
                surface = 0xFFFFFFFF.toInt(),
                surfaceAlt = 0xFFE9EEF6.toInt(),
                text = 0xFF1F1F1F.toInt(),
                textSecondary = 0xFF444746.toInt(),
                divider = 0xFFE3E7EE.toInt(),
                accent = 0xFF0B57D0.toInt(),
                accentContainer = 0xFFD3E3FD.toInt(),
                onAccent = 0xFFFFFFFF.toInt(),
                ripple = 0x1A000000
            )
        }
    }
}

internal fun Context.shellDp(value: Int): Int =
    (value * resources.displayMetrics.density + 0.5f).toInt()

internal fun Context.shellSp(value: Float): Float = TypedValue.applyDimension(
    TypedValue.COMPLEX_UNIT_SP, value, resources.displayMetrics
)

internal fun shellRoundedBg(
    color: Int,
    radiusPx: Float,
    strokeColor: Int? = null,
    strokeWidthPx: Int = 0
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.RECTANGLE
    setColor(color)
    cornerRadius = radiusPx
    if (strokeColor != null && strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
}

/**
 * Google One membership-style blue avatar ring with a luminous top-right lavender/white gradient
 * highlight and a crisp white (or dark surface) gap ring inside.
 */
internal class GoogleOneAvatarRingDrawable(
    private val strokeWidthPx: Float,
    private val gapBgColor: Int
) : Drawable() {
    private val bgPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.FILL
        color = gapBgColor
    }
    private val ringPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        style = android.graphics.Paint.Style.STROKE
        strokeWidth = strokeWidthPx
    }

    override fun onBoundsChange(bounds: android.graphics.Rect) {
        super.onBoundsChange(bounds)
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val colors = intArrayOf(
            0xFF3378F6.toInt(),
            0xFF2B72F0.toInt(),
            0xFF296FE8.toInt(),
            0xFF347BF6.toInt(),
            0xFF4285F4.toInt(),
            0xFF6EA0FF.toInt(),
            0xFFB8C0FF.toInt(),
            0xFF8C9EFF.toInt(),
            0xFF3378F6.toInt()
        )
        val positions = floatArrayOf(0f, 0.14f, 0.30f, 0.48f, 0.62f, 0.74f, 0.86f, 0.94f, 1f)
        ringPaint.shader = android.graphics.SweepGradient(cx, cy, colors, positions)
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val radius = (minOf(bounds.width(), bounds.height()) / 2f) - strokeWidthPx / 2f
        if (radius <= 0f) return
        canvas.drawCircle(cx, cy, radius, bgPaint)
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    override fun setAlpha(alpha: Int) {
        bgPaint.alpha = alpha
        ringPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        bgPaint.colorFilter = colorFilter
        ringPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = android.graphics.PixelFormat.TRANSLUCENT
}

internal fun shellOvalBg(
    color: Int,
    strokeColor: Int? = null,
    strokeWidthPx: Int = 0
): GradientDrawable = GradientDrawable().apply {
    shape = GradientDrawable.OVAL
    setColor(color)
    if (strokeColor != null && strokeWidthPx > 0) setStroke(strokeWidthPx, strokeColor)
}

internal fun shellRippleBg(color: Int, radiusPx: Float, rippleColor: Int): Drawable {
    val content = shellRoundedBg(color, radiusPx)
    return RippleDrawable(ColorStateList.valueOf(rippleColor), content, null)
}

internal fun Context.shellIcon(resId: Int, tint: Int, sizeDp: Int = 24): ImageView = ImageView(this).apply {
    setImageResource(resId)
    setColorFilter(tint)
    scaleType = ImageView.ScaleType.CENTER_INSIDE
    layoutParams = LinearLayout.LayoutParams(shellDp(sizeDp), shellDp(sizeDp))
    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
}

internal fun Context.shellText(
    value: CharSequence,
    color: Int,
    sizeSp: Float,
    bold: Boolean = false,
    maxLines: Int = 1
): TextView = TextView(this).apply {
    text = value
    setTextColor(color)
    setTextSize(TypedValue.COMPLEX_UNIT_SP, sizeSp)
    typeface = if (bold) ShellFonts.bold(this@shellText) else ShellFonts.regular(this@shellText)
    this.maxLines = maxLines
    if (maxLines == 1) {
        isSingleLine = true
        ellipsize = android.text.TextUtils.TruncateAt.END
    }
    includeFontPadding = false
}

/** A Google Settings-style clickable row: leading line icon, title, optional summary, optional trailing view. */
internal class ShellRowView(
    context: Context,
    val palette: ShellPalette,
    iconRes: Int?,
    title: CharSequence,
    private val summary: CharSequence? = null,
    private val showChevron: Boolean = true,
    titleColor: Int? = null
) : LinearLayout(context) {

    val titleView: TextView
    val summaryView: TextView?
    val trailingContainer: FrameLayout
    private val iconView: ImageView?
    private val titleColorOverride: Int? = titleColor

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = context.shellDp(60)
        setPadding(context.shellDp(20), context.shellDp(10), context.shellDp(14), context.shellDp(10))
        isClickable = true
        isFocusable = true
        background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)

        iconView = if (iconRes != null) {
            context.shellIcon(iconRes, palette.textSecondary, 24).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = context.shellDp(18)
                addView(it)
            }
        } else null

        val textColumn = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleView = context.shellText(title, titleColorOverride ?: palette.text, 17.5f, bold = false)
        textColumn.addView(titleView)
        if (!summary.isNullOrBlank()) {
            summaryView = context.shellText(summary, palette.textSecondary, 14f, maxLines = 2).also {
                it.setLineSpacing(context.shellSp(2f), 1f)
                val lp = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                lp.topMargin = context.shellDp(2)
                textColumn.addView(it, lp)
            }
        } else {
            summaryView = null
        }
        addView(textColumn)

        trailingContainer = FrameLayout(context).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            layoutParams = LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.shellDp(10)
            }
        }
        if (showChevron) {
            trailingContainer.addView(context.shellIcon(R.drawable.ic_chevron_right, palette.textSecondary, 22))
        }
        addView(trailingContainer)
    }

    fun setIconTint(color: Int) {
        iconView?.setColorFilter(color)
    }

    fun updateSummary(text: CharSequence?) {
        summaryView?.text = text ?: ""
        summaryView?.visibility = if (text.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    fun applyPalette(p: ShellPalette) {
        background = shellRippleBg(Color.TRANSPARENT, 0f, p.ripple)
        iconView?.setColorFilter(p.textSecondary)
        titleView.setTextColor(titleColorOverride ?: p.text)
        summaryView?.setTextColor(p.textSecondary)
        for (i in 0 until trailingContainer.childCount) {
            val child = trailingContainer.getChildAt(i)
            if (child is ImageView) child.setColorFilter(p.textSecondary)
        }
    }
}
