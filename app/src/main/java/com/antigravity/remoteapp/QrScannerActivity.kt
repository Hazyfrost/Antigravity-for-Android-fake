package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.hardware.Camera
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.ResultPoint
import com.journeyapps.barcodescanner.BarcodeCallback
import com.journeyapps.barcodescanner.BarcodeResult
import com.journeyapps.barcodescanner.BarcodeView
import com.journeyapps.barcodescanner.DefaultDecoderFactory
import com.journeyapps.barcodescanner.camera.CameraSettings
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Modern full-screen Gemini-style QR scanner with continuous auto-focus,
 * manual tap-to-focus (with animated reticle & hardware metering), pinch/2x zoom, and torch.
 */
class QrScannerActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_PROMPT = "extra_qr_prompt"
        const val EXTRA_TITLE = "extra_qr_title"
        const val EXTRA_QR_RESULT = "extra_qr_result"

        fun createIntent(
            context: Context,
            title: String = "Scan to connect",
            prompt: String = "For remote / bridge connection only (not for sign-in)"
        ): Intent = Intent(context, QrScannerActivity::class.java).apply {
            putExtra(EXTRA_TITLE, title)
            putExtra(EXTRA_PROMPT, prompt)
        }
    }

    private lateinit var barcodeView: BarcodeView
    private lateinit var overlayView: ScannerOverlayView
    private lateinit var focusRingView: FocusRingView
    private lateinit var torchBtn: TextView
    private lateinit var zoomBtn: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private var resumeAutoFocusRunnable: Runnable? = null
    private var torchOn = false
    private var zoomedIn = false
    private var currentZoomRatio = 0f // 0f..1f mapped to hardware maxZoom
    private var decoded = false

    private val scaleDetector by lazy {
        ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val delta = (detector.scaleFactor - 1f) * 0.75f
                setNormalizedZoom((currentZoomRatio + delta).coerceIn(0f, 1f))
                return true
            }
        })
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        @Suppress("DEPRECATION")
        window.statusBarColor = Color.TRANSPARENT
        @Suppress("DEPRECATION")
        window.navigationBarColor = Color.TRANSPARENT

        val titleText = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Scan to connect" }
        val promptText = intent.getStringExtra(EXTRA_PROMPT).orEmpty()
            .ifBlank { "For remote / bridge connection only (not for sign-in)" }

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.BLACK)
        }

        barcodeView = BarcodeView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            decoderFactory = DefaultDecoderFactory(listOf(BarcodeFormat.QR_CODE))
            cameraSettings = CameraSettings().apply {
                isAutoFocusEnabled = true
                isContinuousFocusEnabled = true
                focusMode = CameraSettings.FocusMode.CONTINUOUS
                isAutoTorchEnabled = false
                isBarcodeSceneModeEnabled = true
            }
        }
        root.addView(barcodeView)

        overlayView = ScannerOverlayView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(overlayView)

        focusRingView = FocusRingView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(focusRingView)

        // Touch handler: pinch-to-zoom + manual tap-to-focus anywhere on camera preview
        var downX = 0f
        var downY = 0f
        var moved = false
        overlayView.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            if (scaleDetector.isInProgress) {
                moved = true
                return@setOnTouchListener true
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = ev.x
                    downY = ev.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.hypot((ev.x - downX).toDouble(), (ev.y - downY).toDouble()) > dp(12)) {
                        moved = true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!moved) {
                        triggerManualFocus(ev.x, ev.y)
                    }
                }
            }
            true
        }

        // Top bar (frosted circular back button + centered title)
        val topBar = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
            setPadding(dp(16), dp(14), dp(16), dp(10))
        }

        val backBtn = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.START or Gravity.CENTER_VERTICAL)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0x66000000)
                setStroke(dp(1), 0x33FFFFFF)
            }
            isClickable = true
            isFocusable = true
            contentDescription = "Back"
            val iv = ImageView(this@QrScannerActivity).apply {
                layoutParams = FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER)
                setImageResource(R.drawable.ic_arrow_back)
                setColorFilter(Color.WHITE)
            }
            addView(iv)
            setOnClickListener { finish() }
        }
        topBar.addView(backBtn)

        val titleView = TextView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            )
            text = titleText
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = ShellFonts.bold(this@QrScannerActivity)
        }
        topBar.addView(titleView)
        root.addView(topBar)

        // Bottom controls & prompt caption
        val bottomArea = LinearLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(12), dp(24), dp(28))
        }

        val promptPill = TextView(this).apply {
            text = promptText
            setTextColor(0xF0FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ShellFonts.medium(this@QrScannerActivity)
            gravity = Gravity.CENTER
            setPadding(dp(16), dp(9), dp(16), dp(9))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(20).toFloat()
                setColor(0x7A000000)
                setStroke(dp(1), 0x29FFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) }
        }
        bottomArea.addView(promptPill)

        val focusHint = TextView(this).apply {
            text = "Auto-focus active · Tap anywhere to focus"
            setTextColor(0xB8FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ShellFonts.regular(this@QrScannerActivity)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(20) }
        }
        bottomArea.addView(focusHint)

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
        }

        torchBtn = createActionPill("Flashlight").apply {
            setOnClickListener {
                torchOn = !torchOn
                try {
                    barcodeView.setTorch(torchOn)
                } catch (_: Exception) {
                    torchOn = false
                }
                updateActionPillStyle(this, torchOn)
            }
        }
        actionRow.addView(torchBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(44)
        ).apply { marginEnd = dp(14) })

        zoomBtn = createActionPill("1.0x").apply {
            setOnClickListener {
                zoomedIn = !zoomedIn
                setNormalizedZoom(if (zoomedIn) 0.45f else 0f)
            }
        }
        actionRow.addView(zoomBtn, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(44)
        ))

        bottomArea.addView(actionRow)
        root.addView(bottomArea)

        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val sys = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            topBar.setPadding(dp(16), sys.top + dp(12), dp(16), dp(10))
            bottomArea.setPadding(dp(24), dp(12), dp(24), sys.bottom + dp(28))
            insets
        }

        setContentView(root)

        barcodeView.decodeContinuous(object : BarcodeCallback {
            override fun barcodeResult(result: BarcodeResult?) {
                val raw = result?.text?.trim().orEmpty()
                if (raw.isEmpty() || decoded) return
                decoded = true
                root.performHapticFeedback(HapticFeedbackConstants.CONFIRM)
                val out = Intent().putExtra(EXTRA_QR_RESULT, raw)
                setResult(RESULT_OK, out)
                finish()
            }

            override fun possibleResultPoints(resultPoints: MutableList<ResultPoint>?) = Unit
        })
    }

    private fun createActionPill(label: String): TextView {
        return TextView(this).apply {
            text = label
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ShellFonts.medium(this@QrScannerActivity)
            gravity = Gravity.CENTER
            minWidth = dp(96)
            setPadding(dp(18), 0, dp(18), 0)
            isClickable = true
            isFocusable = true
            updateActionPillStyle(this, false)
        }
    }

    private fun updateActionPillStyle(btn: TextView, active: Boolean) {
        btn.setTextColor(if (active) 0xFF0B57D0.toInt() else Color.WHITE)
        btn.background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(22).toFloat()
            setColor(if (active) 0xFFE8F0FE.toInt() else 0x7A000000)
            setStroke(dp(1), if (active) 0xFF8AB4F8.toInt() else 0x38FFFFFF)
        }
    }

    @Suppress("DEPRECATION")
    private fun setNormalizedZoom(ratio: Float) {
        currentZoomRatio = ratio.coerceIn(0f, 1f)
        zoomedIn = currentZoomRatio > 0.15f
        val displayZoom = 1.0f + currentZoomRatio * 2.2f
        zoomBtn.text = String.format("%.1fx", displayZoom)
        updateActionPillStyle(zoomBtn, zoomedIn)
        try {
            barcodeView.cameraInstance?.changeCameraParameters { params ->
                if (params != null && params.isZoomSupported) {
                    val maxZ = params.maxZoom.coerceAtLeast(1)
                    params.zoom = (currentZoomRatio * maxZ).roundToInt().coerceIn(0, maxZ)
                }
                params
            }
        } catch (_: Exception) {
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerManualFocus(x: Float, y: Float) {
        focusRingView.showAt(x, y)
        val w = max(1, barcodeView.width)
        val h = max(1, barcodeView.height)
        // Map portrait screen (x, y) into Camera sensor [-1000, 1000] coordinates (rotated 90 deg)
        val sensorX = ((y / h) * 2000f - 1000f).roundToInt()
        val sensorY = (((w - x) / w) * 2000f - 1000f).roundToInt()
        val half = 140
        val areaRect = Rect(
            (sensorX - half).coerceIn(-1000, 1000),
            (sensorY - half).coerceIn(-1000, 1000),
            (sensorX + half).coerceIn(-1000, 1000),
            (sensorY + half).coerceIn(-1000, 1000)
        )

        resumeAutoFocusRunnable?.let { uiHandler.removeCallbacks(it) }
        try {
            barcodeView.cameraInstance?.changeCameraParameters { params ->
                if (params != null) {
                    if (params.maxNumFocusAreas > 0) {
                        params.focusAreas = listOf(Camera.Area(areaRect, 1000))
                    }
                    if (params.maxNumMeteringAreas > 0) {
                        params.meteringAreas = listOf(Camera.Area(areaRect, 1000))
                    }
                    val modes = params.supportedFocusModes ?: emptyList()
                    if (modes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                        params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                    }
                }
                params
            }
            // Schedule gentle return to continuous auto-focus after manual lock settles
            val r = Runnable {
                try {
                    barcodeView.cameraInstance?.changeCameraParameters { params ->
                        if (params != null) {
                            val modes = params.supportedFocusModes ?: emptyList()
                            if (modes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                                params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                            }
                        }
                        params
                    }
                } catch (_: Exception) {
                }
            }
            resumeAutoFocusRunnable = r
            uiHandler.postDelayed(r, 2400L)
        } catch (_: Exception) {
        }
    }

    override fun onResume() {
        super.onResume()
        decoded = false
        barcodeView.resume()
        overlayView.startBeamAnimation()
    }

    override fun onPause() {
        overlayView.stopBeamAnimation()
        resumeAutoFocusRunnable?.let { uiHandler.removeCallbacks(it) }
        barcodeView.pause()
        super.onPause()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    /** Frosted dark scrim with rounded square viewfinder, Google-blue brackets, and smooth scan beam. */
    private class ScannerOverlayView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val scrimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x8C000000.toInt()
        }
        private val clearPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * density
            color = 0x44FFFFFF
        }
        private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 4f * density
            strokeCap = Paint.Cap.ROUND
            color = 0xFF8AB4F8.toInt()
        }
        private val beamPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
            color = 0xCC60A5FA.toInt()
        }
        private val frameRect = RectF()
        private var beamProgress = 0f
        private var beamAnimator: ValueAnimator? = null

        init {
            setLayerType(LAYER_TYPE_SOFTWARE, null)
        }

        fun startBeamAnimation() {
            beamAnimator?.cancel()
            beamAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 2100L
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    beamProgress = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        fun stopBeamAnimation() {
            beamAnimator?.cancel()
            beamAnimator = null
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            val boxSize = min(w * 0.72f, 272f * density)
            val left = (w - boxSize) / 2f
            val top = (h - boxSize) * 0.42f
            frameRect.set(left, top, left + boxSize, top + boxSize)
            val radius = 28f * density

            canvas.drawRect(0f, 0f, w, h, scrimPaint)
            canvas.drawRoundRect(frameRect, radius, radius, clearPaint)
            canvas.drawRoundRect(frameRect, radius, radius, borderPaint)

            // Four sleek rounded corner brackets
            val arm = 26f * density
            val r = radius
            // Top-left
            canvas.drawArc(left, top, left + 2 * r, top + 2 * r, 180f, 90f, false, bracketPaint)
            canvas.drawLine(left + r, top, left + r + arm * 0.55f, top, bracketPaint)
            canvas.drawLine(left, top + r, left, top + r + arm * 0.55f, bracketPaint)
            // Top-right
            canvas.drawArc(frameRect.right - 2 * r, top, frameRect.right, top + 2 * r, 270f, 90f, false, bracketPaint)
            canvas.drawLine(frameRect.right - r - arm * 0.55f, top, frameRect.right - r, top, bracketPaint)
            canvas.drawLine(frameRect.right, top + r, frameRect.right, top + r + arm * 0.55f, bracketPaint)
            // Bottom-left
            canvas.drawArc(left, frameRect.bottom - 2 * r, left + 2 * r, frameRect.bottom, 90f, 90f, false, bracketPaint)
            canvas.drawLine(left + r, frameRect.bottom, left + r + arm * 0.55f, frameRect.bottom, bracketPaint)
            canvas.drawLine(left, frameRect.bottom - r - arm * 0.55f, left, frameRect.bottom - r, bracketPaint)
            // Bottom-right
            canvas.drawArc(frameRect.right - 2 * r, frameRect.bottom - 2 * r, frameRect.right, frameRect.bottom, 0f, 90f, false, bracketPaint)
            canvas.drawLine(frameRect.right - r - arm * 0.55f, frameRect.bottom, frameRect.right - r, frameRect.bottom, bracketPaint)
            canvas.drawLine(frameRect.right, frameRect.bottom - r - arm * 0.55f, frameRect.right, frameRect.bottom - r, bracketPaint)

            // Subtle animated scan beam inside viewfinder
            val inset = 22f * density
            val beamY = top + inset + (boxSize - 2 * inset) * beamProgress
            canvas.drawLine(left + inset, beamY, frameRect.right - inset, beamY, beamPaint)
        }
    }

    /** Crisp animated tap-to-focus ring. */
    private class FocusRingView(context: Context) : View(context) {
        private val density = context.resources.displayMetrics.density
        private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.2f * density
            color = 0xFF8AB4F8.toInt()
        }
        private var cx = -1f
        private var cy = -1f
        private var radius = 0f
        private var ringAlpha = 0
        private var animator: ValueAnimator? = null

        fun showAt(x: Float, y: Float) {
            cx = x
            cy = y
            animator?.cancel()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 620L
                addUpdateListener {
                    val t = it.animatedValue as Float
                    radius = (38f - 14f * min(1f, t * 2.4f)) * density
                    ringAlpha = when {
                        t < 0.25f -> (t / 0.25f * 255f).roundToInt()
                        t > 0.65f -> ((1f - t) / 0.35f * 255f).roundToInt()
                        else -> 255
                    }.coerceIn(0, 255)
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (cx < 0f || ringAlpha <= 0) return
            ringPaint.alpha = ringAlpha
            canvas.drawCircle(cx, cy, radius, ringPaint)
        }
    }
}
