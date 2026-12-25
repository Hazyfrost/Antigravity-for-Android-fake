package com.antigravity.remoteapp

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.BlurMaskFilter
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.SystemClock
import android.util.TypedValue
import android.view.Choreographer
import android.view.animation.PathInterpolator
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import org.json.JSONObject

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
    CONVERSATIONS, AUTOMATIONS, TERMINAL, PLUGINS, PROFILE, MEOW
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
        fun originalLightPalette(): ShellPalette = of(false).copy(
            background = 0xFFF7F8FA.toInt(),
            surfaceAlt = 0xFFF1F3F4.toInt(),
            textSecondary = 0xFF5F6368.toInt(),
            divider = 0xFFE8EAED.toInt(),
            accent = 0xFF3182FF.toInt(),
            accentContainer = 0xFFE8F1FF.toInt()
        )
        fun of(@Suppress("UNUSED_PARAMETER") dark: Boolean): ShellPalette = ShellPalette(
            dark = false,
            background = 0xFFFFFFFF.toInt(),
            surface = 0xFFFFFFFF.toInt(),
            surfaceAlt = 0xFFF1F3F4.toInt(),
            text = 0xFF1F1F1F.toInt(),
            textSecondary = 0xFF5F6368.toInt(),
            divider = 0xFFD8DCE0.toInt(),
            accent = 0xFF3182FF.toInt(),
            accentContainer = 0xFFEEF2F6.toInt(),
            onAccent = 0xFFFFFFFF.toInt(),
            ripple = 0x1A000000
        )
    }
}

internal data class ProfileMembership(
    val signedIn: Boolean,
    val googleMember: Boolean
)

internal fun isGoogleMemberPlan(plan: String?): Boolean {
    val normalized = plan?.trim()?.lowercase().orEmpty()
    if (normalized.isEmpty()) return false
    // Exclude Free / no-plan states.
    if (normalized.contains("free") || normalized.contains("none")) return false
    if (normalized.contains("google one")) return true
    // Pro / Ultra / Plus / Premium / paid / trial and other Google One family plans.
    return Regex("\\b(pro|ultra|plus|premium|enterprise|team|business|paid|trial|ai|gemini|member|subscription)\\b")
        .containsMatchIn(normalized)
}

internal fun mergeProfileJson(cachedJson: String?, incomingJson: String?, fallbackPlan: String = ""): String {
    val incoming = try {
        JSONObject(incomingJson.orEmpty())
    } catch (_: Exception) {
        return cachedJson.orEmpty()
    }
    if (incoming.optBoolean("signedOut", false)) return incoming.toString()
    val cached = try {
        JSONObject(cachedJson.orEmpty())
    } catch (_: Exception) {
        JSONObject()
    }
    val out = JSONObject(incoming.toString())
    val incomingEmail = incoming.optString("email", "").trim()
    val cachedMatches = incomingEmail.isEmpty() ||
        cached.optString("email", "").trim().equals(incomingEmail, ignoreCase = true)
    val cachedPlan = if (cachedMatches) cached.optString("plan", "").trim() else ""
    val currentPlan = cachedPlan.ifEmpty { fallbackPlan.trim() }
    val hasIncomingPlan = incoming.has("plan") && !incoming.isNull("plan")
    val incomingPlan = if (hasIncomingPlan) incoming.optString("plan", "").trim() else ""
    val tierSource = incoming.optString("tierSource", "").trim()
    val resolvedPlan = if (hasIncomingPlan) {
        resolveSafePlan(currentPlan, incomingPlan, tierSource)
    } else {
        currentPlan
    }
    out.put("plan", resolvedPlan)
    if (cachedMatches) {
        for (key in listOf("name", "email", "avatarUrl")) {
            if (out.optString(key, "").trim().isEmpty()) {
                val prev = cached.optString(key, "").trim()
                if (prev.isNotEmpty()) out.put(key, prev)
            }
        }
    }
    return out.toString()
}

internal fun profileMembershipFromJson(json: String?): ProfileMembership {
    if (json.isNullOrBlank()) return ProfileMembership(false, false)
    return try {
        val obj = JSONObject(json)
        if (obj.optBoolean("signedOut", false)) return ProfileMembership(false, false)
        val email = obj.optString("email", "").trim()
        val name = obj.optString("name", "").trim()
        val signedIn = email.isNotEmpty() || (
            name.isNotEmpty() &&
                !name.equals("Google Account", ignoreCase = true) &&
                !name.equals("Profile", ignoreCase = true)
            )
        val plan = obj.optString("plan", "").trim()
        ProfileMembership(signedIn, signedIn && isGoogleMemberPlan(plan))
    } catch (_: Exception) {
        ProfileMembership(false, false)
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
 * Google One OGB-style avatar ring: continuous #3186FF -> #A9A8FF -> #3186FF sweep with the
 * extracted 1000 ms entrance animation (rotor 220deg -> 580deg linear + bottom-half #5B9BFF
 * glow fading 0 -> 1 at 30% -> 1 at 70% -> 0, CSS ease). At rest it sits at 220deg with glow off.
 */
internal class GoogleOneAvatarRingDrawable(
    strokeWidthPx: Float,
    gapBgColor: Int
) : Drawable() {
    companion object {
        const val CYCLE_MS = 1000L
        private const val BASE_ROTATION_CSS_DEG = 220f
        private val GLOW_EASE = PathInterpolator(0.25f, 0.1f, 0.25f, 1f)
        private val LINE_STOPS = floatArrayOf(0f, 0.37f, 0.47f, 0.53f, 0.63f, 1f)
        private val LINE_COLORS = intArrayOf(
            0xFF3186FF.toInt(), 0xFF3186FF.toInt(), 0xFFA9A8FF.toInt(),
            0xFFA9A8FF.toInt(), 0xFF3186FF.toInt(), 0xFF3186FF.toInt()
        )
        private val GLOW_STOPS = floatArrayOf(0f, 0.37f, 0.47f, 0.53f, 0.63f, 1f)
        private val GLOW_COLORS = intArrayOf(
            0xFF3186FF.toInt(), 0xFF3186FF.toInt(), 0xFF5B9BFF.toInt(),
            0xFF5B9BFF.toInt(), 0xFF3186FF.toInt(), 0xFF3186FF.toInt()
        )
    }

    private var strokeWidthPx: Float = strokeWidthPx
    private var gapBgColor: Int = gapBgColor
    private var drawableAlpha: Int = 255
    private var rotationCssDeg: Float = BASE_ROTATION_CSS_DEG
    private var glowFactor: Float = 0f

    private var animating: Boolean = false
    private var loopStartMs: Long = 0L
    private var stopAtMs: Long = Long.MAX_VALUE

    /** Optional extra invalidation hook for ring glows that intentionally draw outside view bounds. */
    var onInvalidated: (() -> Unit)? = null

    private val outerGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val underGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val gapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val paints = arrayOf(outerGlowPaint, underGlowPaint, gapPaint, ringPaint)

    private val shaderMatrix = Matrix()
    private var ringShader: SweepGradient? = null
    private var glowShader: SweepGradient? = null
    private val frameCallback = Choreographer.FrameCallback { onAnimationFrame() }

    init {
        applyStrokeMetrics()
        applyPaintAlphas()
    }

    fun updateStyle(strokeWidthPx: Float, gapBgColor: Int) {
        if (this.strokeWidthPx == strokeWidthPx && this.gapBgColor == gapBgColor) return
        this.strokeWidthPx = strokeWidthPx
        this.gapBgColor = gapBgColor
        applyStrokeMetrics()
        updateShaders(bounds)
        notifyInvalidated()
    }

    private fun applyStrokeMetrics() {
        ringPaint.strokeWidth = strokeWidthPx
        gapPaint.color = gapBgColor
        gapPaint.strokeWidth = strokeWidthPx * 1.5f
        outerGlowPaint.strokeWidth = strokeWidthPx * 3f
        outerGlowPaint.maskFilter = BlurMaskFilter(strokeWidthPx * 1.15f, BlurMaskFilter.Blur.NORMAL)
        underGlowPaint.strokeWidth = strokeWidthPx * 1.2f
        underGlowPaint.maskFilter = BlurMaskFilter(strokeWidthPx * 0.8f, BlurMaskFilter.Blur.NORMAL)
    }

    private fun applyPaintAlphas() {
        ringPaint.alpha = drawableAlpha
        gapPaint.alpha = drawableAlpha
        val glowAlpha = (drawableAlpha * glowFactor.coerceIn(0f, 1f)).toInt().coerceIn(0, 255)
        outerGlowPaint.alpha = glowAlpha
        underGlowPaint.alpha = glowAlpha
    }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        updateShaders(bounds)
    }

    private fun updateShaders(bounds: Rect) {
        if (bounds.width() <= 0 || bounds.height() <= 0) {
            ringShader = null
            glowShader = null
            ringPaint.shader = null
            outerGlowPaint.shader = null
            underGlowPaint.shader = null
            return
        }
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        // Official stops: #3186FF (0.0 / 0.37) -> #A9A8FF (0.47 - 0.53) -> #3186FF (0.63 / 1.0)
        val ring = SweepGradient(cx, cy, LINE_COLORS, LINE_STOPS)
        ringShader = ring
        ringPaint.shader = ring
        // Glow = official conic gradient masked by linear-gradient(0deg, black, transparent 50%)
        // in the rotor's local space: strongest at the local bottom, zero at left/right, invisible on top.
        val sampleCount = 48
        val positions = FloatArray(sampleCount + 1)
        val colors = IntArray(sampleCount + 1)
        for (i in 0..sampleCount) {
            val p = i.toFloat() / sampleCount
            positions[i] = p
            val cssQ = (p + 0.25f) % 1f
            val rgb = sampleRgb(GLOW_STOPS, GLOW_COLORS, cssQ)
            val envelope = if (p <= 0.5f) kotlin.math.sin(p * (2f * Math.PI.toFloat())) else 0f
            val alpha = (kotlin.math.max(0f, envelope) * 0.62f * 255f).toInt().coerceIn(0, 255)
            colors[i] = (alpha shl 24) or rgb
        }
        val glow = SweepGradient(cx, cy, colors, positions)
        glowShader = glow
        outerGlowPaint.shader = glow
        underGlowPaint.shader = glow
        updateShaderRotation(bounds)
    }

    private fun updateShaderRotation(bounds: Rect) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        ringShader?.let {
            shaderMatrix.setRotate(rotationCssDeg - 90f, cx, cy)
            it.setLocalMatrix(shaderMatrix)
        }
        glowShader?.let {
            shaderMatrix.setRotate(rotationCssDeg, cx, cy)
            it.setLocalMatrix(shaderMatrix)
        }
    }

    override fun draw(canvas: android.graphics.Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val radius = (minOf(b.width(), b.height()) / 2f) - strokeWidthPx / 2f
        if (radius <= 0f) return
        updateShaderRotation(b)
        applyPaintAlphas()
        if (glowFactor > 0.001f) {
            // Rotating lower-half glow; drawn before the gap/ring so its inner spill is covered.
            canvas.drawCircle(cx, cy, radius + strokeWidthPx * 0.5f, outerGlowPaint)
            canvas.drawCircle(cx, cy, radius, underGlowPaint)
        }
        // Surface-coloured gap just inside the ring; the true centre stays transparent.
        canvas.drawCircle(cx, cy, radius - strokeWidthPx, gapPaint)
        // Continuous gradient ring.
        canvas.drawCircle(cx, cy, radius, ringPaint)
    }

    /** Starts a continuous 1000 ms loop synchronized to [loopStartMs] (uptimeMillis timeline). */
    fun startLoop(loopStartMs: Long = SystemClock.uptimeMillis()) {
        startTimedLoop(loopStartMs, Long.MAX_VALUE)
    }

    /** Loops on the [loopStartMs] timeline and stops at the cycle boundary [stopAtMs]. */
    fun startTimedLoop(loopStartMs: Long, stopAtMs: Long) {
        val now = SystemClock.uptimeMillis()
        if (stopAtMs <= now) {
            stopAtRest()
            return
        }
        this.loopStartMs = loopStartMs
        this.stopAtMs = stopAtMs
        animating = true
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        Choreographer.getInstance().postFrameCallback(frameCallback)
        applyPhase(now)
        notifyInvalidated()
    }

    /** Plays exactly one full 1000 ms cycle from the base rotation, then rests. */
    fun playOnce(nowMs: Long = SystemClock.uptimeMillis()) {
        startTimedLoop(nowMs, nowMs + CYCLE_MS)
    }

    /** Cancels playback and returns to the resting OGB base state (rotate 220deg, glow hidden). */
    fun stopAtRest() {
        if (animating || rotationCssDeg != BASE_ROTATION_CSS_DEG || glowFactor != 0f) {
            Choreographer.getInstance().removeFrameCallback(frameCallback)
            animating = false
            stopAtMs = Long.MAX_VALUE
            rotationCssDeg = BASE_ROTATION_CSS_DEG
            glowFactor = 0f
            applyPaintAlphas()
            notifyInvalidated()
        }
    }

    val isAnimating: Boolean get() = animating

    private fun onAnimationFrame() {
        if (!animating) return
        val now = SystemClock.uptimeMillis()
        if (now >= stopAtMs) {
            stopAtRest()
            return
        }
        applyPhase(now)
        notifyInvalidated()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun applyPhase(nowMs: Long) {
        val elapsed = (nowMs - loopStartMs).coerceAtLeast(0L)
        val phase = (elapsed % CYCLE_MS).toFloat() / CYCLE_MS.toFloat()
        rotationCssDeg = BASE_ROTATION_CSS_DEG + phase * 360f
        glowFactor = glowFadeAt(phase)
        applyPaintAlphas()
    }

    private fun glowFadeAt(phase: Float): Float = when {
        phase <= 0f -> 0f
        phase < 0.30f -> GLOW_EASE.getInterpolation(phase / 0.30f)
        phase <= 0.70f -> 1f
        phase < 1f -> 1f - GLOW_EASE.getInterpolation((phase - 0.70f) / 0.30f)
        else -> 0f
    }

    private fun notifyInvalidated() {
        invalidateSelf()
        onInvalidated?.invoke()
    }

    private fun sampleRgb(stops: FloatArray, colors: IntArray, q: Float): Int {
        val t = q.coerceIn(0f, 1f)
        if (t <= stops[0]) return colors[0] and 0x00FFFFFF
        for (i in 0 until stops.size - 1) {
            if (t <= stops[i + 1]) {
                val span = stops[i + 1] - stops[i]
                val f = if (span <= 0f) 0f else (t - stops[i]) / span
                val c0 = colors[i]
                val c1 = colors[i + 1]
                val r = (((c0 ushr 16) and 0xFF) + ((((c1 ushr 16) and 0xFF) - ((c0 ushr 16) and 0xFF)) * f)).toInt().coerceIn(0, 255)
                val g = (((c0 ushr 8) and 0xFF) + ((((c1 ushr 8) and 0xFF) - ((c0 ushr 8) and 0xFF)) * f)).toInt().coerceIn(0, 255)
                val b = ((c0 and 0xFF) + (((c1 and 0xFF) - (c0 and 0xFF)) * f)).toInt().coerceIn(0, 255)
                return (r shl 16) or (g shl 8) or b
            }
        }
        return colors.last() and 0x00FFFFFF
    }

    override fun setAlpha(alpha: Int) {
        val a = alpha.coerceIn(0, 255)
        if (drawableAlpha == a) return
        drawableAlpha = a
        applyPaintAlphas()
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) {
        for (p in paints) p.colorFilter = colorFilter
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
        minimumHeight = context.shellDp(64)
        setPadding(context.shellDp(18), context.shellDp(12), context.shellDp(12), context.shellDp(12))
        isClickable = true
        isFocusable = true
        background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)

        iconView = if (iconRes != null) {
            context.shellIcon(iconRes, palette.text, 24).also {
                (it.layoutParams as LinearLayout.LayoutParams).marginEnd = context.shellDp(20)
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
            trailingContainer.addView(context.shellIcon(R.drawable.ic_chevron_right, palette.textSecondary, 18))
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
        iconView?.setColorFilter(p.text)
        titleView.setTextColor(titleColorOverride ?: p.text)
        summaryView?.setTextColor(p.textSecondary)
        for (i in 0 until trailingContainer.childCount) {
            val child = trailingContainer.getChildAt(i)
            if (child is ImageView) child.setColorFilter(p.textSecondary)
        }
    }
}
