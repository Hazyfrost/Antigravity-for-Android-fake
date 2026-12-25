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
 * WebView engine that stays attached, VISIBLE and full-size so Chromium never throttles
 * timers, rAF, WebSocket or fetch traffic, while rendering, touch, focus, keyboard and
 * accessibility are completely suppressed whenever native UI owns the screen.
 *
 * Rendering can be explicitly enabled ONLY for official web-only surfaces (Automations /
 * Plugins / external links) that have no native replacement. Conversation pages, native
 * new-chat, the conversation list and settings always keep this WebView fully headless.
 */
class HeadlessWebView(context: Context) : WebView(context) {

    private var renderingAllowed: Boolean = false

    init {
        super.setBackgroundColor(Color.TRANSPARENT)
        applyMode(false)
    }

    fun setRenderingAllowed(allowed: Boolean) {
        if (renderingAllowed == allowed) {
            if (!allowed) applyMode(false)
            return
        }
        renderingAllowed = allowed
        applyMode(allowed)
    }

    fun isRenderingAllowed(): Boolean = renderingAllowed

    private fun applyMode(allowed: Boolean) {
        if (allowed) {
            setWillNotDraw(false)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isSoundEffectsEnabled = true
            isHapticFeedbackEnabled = true
            super.setAlpha(1f)
            super.setVisibility(VISIBLE)
            isClickable = true
            isLongClickable = true
            isFocusable = true
            isFocusableInTouchMode = true
            descendantFocusability = ViewGroup.FOCUS_BEFORE_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_AUTO
            contentDescription = null
            setOnTouchListener(null)
            super.setBackgroundColor(Color.WHITE)
        } else {
            setWillNotDraw(true)
            isVerticalScrollBarEnabled = false
            isHorizontalScrollBarEnabled = false
            overScrollMode = OVER_SCROLL_NEVER
            isSoundEffectsEnabled = false
            isHapticFeedbackEnabled = false
            isClickable = false
            isLongClickable = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            contentDescription = null
            setOnTouchListener { _, _ -> true }
            super.setAlpha(0f)
            super.setVisibility(VISIBLE)
            super.setBackgroundColor(Color.TRANSPARENT)
        }
        invalidate()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        applyMode(renderingAllowed)
    }

    override fun setAlpha(value: Float) {
        super.setAlpha(if (renderingAllowed) value else 0f)
    }

    override fun setVisibility(visibility: Int) {
        // Stay VISIBLE so Blink keeps full-speed timers/network; drawing is suppressed separately.
        super.setVisibility(if (renderingAllowed) visibility else VISIBLE)
    }

    override fun draw(canvas: Canvas) {
        if (renderingAllowed) super.draw(canvas)
    }

    override fun onDraw(canvas: Canvas) {
        if (renderingAllowed) super.onDraw(canvas)
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (renderingAllowed) super.dispatchDraw(canvas)
    }

    override fun dispatchTouchEvent(event: MotionEvent?): Boolean =
        if (renderingAllowed) super.dispatchTouchEvent(event) else false

    override fun onTouchEvent(event: MotionEvent?): Boolean =
        if (renderingAllowed) super.onTouchEvent(event) else false

    override fun dispatchGenericMotionEvent(event: MotionEvent?): Boolean =
        if (renderingAllowed) super.dispatchGenericMotionEvent(event) else false

    override fun dispatchHoverEvent(event: MotionEvent?): Boolean =
        if (renderingAllowed) super.dispatchHoverEvent(event) else false

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean =
        if (renderingAllowed) super.dispatchKeyEvent(event) else false

    override fun requestFocus(direction: Int, previouslyFocusedRect: Rect?): Boolean =
        if (renderingAllowed) super.requestFocus(direction, previouslyFocusedRect) else false
}
