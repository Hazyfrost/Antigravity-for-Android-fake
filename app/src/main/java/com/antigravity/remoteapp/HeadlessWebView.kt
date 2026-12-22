package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView

/**
 * Non-rendering WebView engine.
 *
 * The engine stays attached, VISIBLE and full-size so Chromium does not throttle JavaScript
 * timers, rAF, WebSocket or fetch traffic, while every drawing path is suppressed and the view
 * is isolated from touches, focus, keyboard, accessibility and autofill. Combined with the
 * opaque native UI layered above it in MainActivity, no WebView pixel can reach the screen or
 * recents thumbnails.
 */
class HeadlessWebView(context: Context) : WebView(context) {

    init {
        isolateFromUserInput()
        suppressDrawing()
        super.setAlpha(0f)
        setBackgroundColor(Color.TRANSPARENT)
    }

    private fun suppressDrawing() {
        setWillNotDraw(true)
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        isSoundEffectsEnabled = false
        isHapticFeedbackEnabled = false
    }

    private fun isolateFromUserInput() {
        isClickable = false
        isLongClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        contentDescription = null
        setOnTouchListener { _, _ -> true }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // Defense in depth: re-assert isolation and non-drawing state when reattached to an Activity.
        suppressDrawing()
        isolateFromUserInput()
        super.setAlpha(0f)
    }

    override fun setAlpha(value: Float) {
        // Never become visible, even if animation/veil code requests alpha = 1f.
        super.setAlpha(0f)
    }

    override fun setVisibility(visibility: Int) {
        // Stay VISIBLE so Blink keeps full-speed timers/network; pixels are suppressed separately.
        super.setVisibility(VISIBLE)
    }

    override fun draw(canvas: Canvas) {
        // Headless: never record or emit draw commands.
    }

    override fun onDraw(canvas: Canvas) {
        // Headless: never record or emit draw commands.
    }

    override fun dispatchDraw(canvas: Canvas) {
        // Headless: never draw child/popup content.
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean = false

    override fun onTouchEvent(event: MotionEvent?): Boolean = false

    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean = false

    override fun dispatchHoverEvent(event: MotionEvent?): Boolean = false

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean = false
}
