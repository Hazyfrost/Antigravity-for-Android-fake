package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.view.Gravity
import android.view.animation.LinearInterpolator
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout

class MeowView(context: Context) : FrameLayout(context) {
    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette(value)
        }

    private var webView = WebView(context)
    private var rendererGone = false
    private val topGlow = GlacierGlowView(context, fromBottom = false)
    private val bottomGlow = GlacierGlowView(context, fromBottom = true)
    private val auroraCurtain = AuroraCurtainView(context)
    private var active = true
    private var petting = false
    private var glowAnim: ValueAnimator? = null
    private val handler = Handler(Looper.getMainLooper())
    private var petXNorm = 0.5f
    private val purrPulseRunnable = object : Runnable {
        override fun run() {
            if (!petting || !active || visibility != VISIBLE) return
            auroraCurtain.triggerRipple(petXNorm, PURR_RIPPLE_STRENGTH, PURR_RIPPLE_SPEED)
            vibratePurrPulse()
            handler.postDelayed(this, PURR_PULSE_INTERVAL_MS)
        }
    }

    init {
        setBackgroundColor(Color.WHITE)
        clipChildren = true
        setupWebView(webView)
        addView(webView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(topGlow, LayoutParams(LayoutParams.MATCH_PARENT, context.shellDp(73), Gravity.TOP))
        addView(bottomGlow, LayoutParams(LayoutParams.MATCH_PARENT, context.shellDp(180), Gravity.BOTTOM))
        addView(auroraCurtain, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        webView.loadUrl("file:///android_asset/meow3.html")
        startGlowLoop()
    }

    private fun setupWebView(webView: WebView) {
        webView.setBackgroundColor(Color.WHITE)
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            allowFileAccess = true
            allowContentAccess = true
            builtInZoomControls = false
            displayZoomControls = false
        }
        webView.isVerticalScrollBarEnabled = false
        webView.isHorizontalScrollBarEnabled = false
        webView.isHapticFeedbackEnabled = false
        webView.isLongClickable = false
        webView.setOnLongClickListener { true }
        webView.addJavascriptInterface(PetBridge(), "AgPetBridge")
        webView.webChromeClient = WebChromeClient()
        webView.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                view?.evaluateJavascript(
                    "window.__agMeowSetActive && window.__agMeowSetActive(${if (active) "true" else "false"});",
                    null
                )
            }

            // All WebViews share one renderer process. Without this handler Android kills the
            // whole app when the renderer dies (e.g. OOM in background).
            override fun onRenderProcessGone(view: WebView?, detail: android.webkit.RenderProcessGoneDetail?): Boolean {
                if (view != null && view === this@MeowView.webView) {
                    rendererGone = true
                    try {
                        removeView(view)
                        view.destroy()
                    } catch (_: Exception) {
                    }
                } else {
                    try { view?.destroy() } catch (_: Exception) {}
                }
                return true
            }
        }
    }

    /** Rebuilds the cat page after its renderer was killed (lazily, when the page is shown). */
    private fun rebuildWebViewIfNeeded() {
        if (!rendererGone) return
        rendererGone = false
        val fresh = WebView(context)
        setupWebView(fresh)
        val oldLp = webView.layoutParams as? LayoutParams
        webView = fresh
        addView(fresh, 0, oldLp ?: LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        fresh.loadUrl("file:///android_asset/meow3.html")
    }

    fun applyPalette(palette: ShellPalette) {
        setBackgroundColor(Color.WHITE)
        webView.setBackgroundColor(Color.WHITE)
    }

    fun setPageActive(active: Boolean) {
        this.active = active
        if (active) {
            rebuildWebViewIfNeeded()
            webView.onResume()
            // Never call WebView.pauseTimers()/resumeTimers() on a secondary WebView:
            // Android's pauseTimers() is process-global and freezes the main Antigravity WebView.
            webView.evaluateJavascript("window.__agMeowSetActive && window.__agMeowSetActive(true);", null)
            auroraCurtain.resume()
            startGlowLoop()
        } else {
            webView.evaluateJavascript("window.__agMeowSetActive && window.__agMeowSetActive(false);", null)
            webView.onPause()
            glowAnim?.pause()
            setPettingState(false)
            cancelVibration()
            auroraCurtain.pause()
        }
    }

    fun setSafeInsets(top: Int, bottom: Int) {
        val lp = (webView.layoutParams as? LayoutParams) ?: return
        val nextTop = top.coerceAtLeast(0)
        if (lp.topMargin != nextTop) {
            lp.topMargin = nextTop
            webView.layoutParams = lp
        }
    }

    private fun setPettingState(pettingNow: Boolean) {
        if (petting == pettingNow) return
        petting = pettingNow
        auroraCurtain.setPettingActive(pettingNow && active)
        handler.removeCallbacks(purrPulseRunnable)
        if (pettingNow && active && visibility == VISIBLE) {
            purrPulseRunnable.run()
        } else if (!pettingNow) {
            cancelVibration()
        }
    }

    private fun getVibrator(): Vibrator? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                (context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator)
            }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cancelVibration() {
        try {
            getVibrator()?.cancel()
        } catch (_: Throwable) {
        }
    }

    private fun vibrateWaveform(timings: LongArray, amplitudes: IntArray? = null) {
        try {
            val vib = getVibrator() ?: return
            if (!vib.hasVibrator()) return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val effect = if (amplitudes != null && vib.hasAmplitudeControl()) {
                    VibrationEffect.createWaveform(timings, amplitudes, -1)
                } else {
                    VibrationEffect.createWaveform(timings, -1)
                }
                vib.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(timings, -1)
            }
        } catch (_: Throwable) {
        }
    }

    private fun vibratePurrPulse() {
        vibrateWaveform(PURR_VIBRATION_PATTERN)
    }

    private fun vibrateReaction(type: String, hitIndex: Int) {
        if (!active || visibility != VISIBLE) return
        if (petting) setPettingState(false)
        cancelVibration()
        when (type) {
            "bite" -> {
                if (hitIndex == 0) vibrateWaveform(BITE_FIRST_TIMINGS, BITE_FIRST_AMPLITUDES)
                else vibrateWaveform(BITE_SECOND_TIMINGS, BITE_SECOND_AMPLITUDES)
            }
            "swat" -> {
                if (hitIndex == 0) vibrateWaveform(SWAT_FIRST_TIMINGS, SWAT_FIRST_AMPLITUDES)
                else vibrateWaveform(SWAT_SECOND_TIMINGS, SWAT_SECOND_AMPLITUDES)
            }
        }
    }

    private fun startGlowLoop() {
        if (glowAnim != null) {
            if (active && glowAnim?.isPaused == true) glowAnim?.resume()
            return
        }
        glowAnim = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 2100L
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.REVERSE
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                val p = anim.animatedValue as Float
                topGlow.phase = p
                bottomGlow.phase = 1f - p
            }
            start()
        }
    }

    /** Releases the cat WebView; call from the owning Activity's onDestroy. */
    fun destroyWebView() {
        try {
            removeView(webView)
            webView.destroy()
        } catch (_: Exception) {
        }
    }

    override fun onDetachedFromWindow() {
        glowAnim?.cancel()
        glowAnim = null
        handler.removeCallbacks(purrPulseRunnable)
        cancelVibration()
        auroraCurtain.release()
        super.onDetachedFromWindow()
    }

    private inner class PetBridge {
        @JavascriptInterface
        fun setPetting(activePetting: Boolean) {
            this@MeowView.post {
                if (activePetting) {
                    if (active && this@MeowView.visibility == VISIBLE) setPettingState(true)
                } else {
                    setPettingState(false)
                }
            }
        }

        @JavascriptInterface
        fun setPetX(xNorm: Float) {
            this@MeowView.post { petXNorm = xNorm.coerceIn(0.04f, 0.96f) }
        }

        @JavascriptInterface
        fun triggerReaction(type: String?, hitIndex: Int) {
            val safeType = type ?: ""
            this@MeowView.post { vibrateReaction(safeType, hitIndex) }
        }
    }

    companion object {
        private const val PURR_PULSE_INTERVAL_MS = 540L
        private const val PURR_RIPPLE_STRENGTH = 1.2f
        private const val PURR_RIPPLE_SPEED = 1.0f
        private val PURR_VIBRATION_PATTERN = longArrayOf(0L, 18L, 52L, 18L, 52L, 18L)
        private val BITE_FIRST_TIMINGS = longArrayOf(0L, 65L, 38L, 95L)
        private val BITE_FIRST_AMPLITUDES = intArrayOf(0, 235, 0, 255)
        private val BITE_SECOND_TIMINGS = longArrayOf(0L, 85L)
        private val BITE_SECOND_AMPLITUDES = intArrayOf(0, 255)
        private val SWAT_FIRST_TIMINGS = longArrayOf(0L, 55L, 34L, 78L)
        private val SWAT_FIRST_AMPLITUDES = intArrayOf(0, 225, 0, 255)
        private val SWAT_SECOND_TIMINGS = longArrayOf(0L, 72L)
        private val SWAT_SECOND_AMPLITUDES = intArrayOf(0, 245)
    }
}
