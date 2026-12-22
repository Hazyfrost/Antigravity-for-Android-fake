package com.antigravity.remoteapp

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Card container that supports a horizontal swipe-right gesture to slide the conversation card
 * off to the right and reveal the Conversations layer underneath. Vertical scrolling and touches
 * inside horizontally scrollable code blocks stay untouched.
 */
class SwipeBackCardLayout(context: Context) : FrameLayout(context) {

    var swipeEnabled: Boolean = true
    var swipeLocked: Boolean = false
    var onSwipeStart: (() -> Unit)? = null
    var onSwipeBackCompleted: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val edgeGuardPx = context.shellDp(24).toFloat()
    private var intercepting = false
    private var downX = 0f
    private var downY = 0f
    private var downRawX = 0f

    private fun cardWidth(): Int {
        val w = width
        return if (w > 0) w else resources.displayMetrics.widthPixels.coerceAtLeast(1)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled || visibility != VISIBLE || translationX > 1f) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                intercepting = false
                downRawX = ev.rawX
                downX = ev.rawX
                downY = ev.rawY
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (intercepting) return true
                if (swipeLocked) return false
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (downRawX > edgeGuardPx && dx > touchSlop && dx > abs(dy) * 2f) {
                    intercepting = true
                    onSwipeStart?.invoke()
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> intercepting = false
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!intercepting) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                val w = cardWidth().toFloat()
                val tx = dx.coerceIn(0f, w)
                translationX = tx
                alpha = (1f - (tx / w) * 0.82f).coerceIn(0.18f, 1f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                intercepting = false
                val w = cardWidth().toFloat()
                val dx = ev.rawX - downX
                val finish = ev.actionMasked == MotionEvent.ACTION_UP && dx > w * 0.26f
                if (finish) {
                    animate().cancel()
                    animate()
                        .translationX(w)
                        .alpha(0f)
                        .setDuration(200L)
                        .withEndAction { onSwipeBackCompleted?.invoke() }
                        .start()
                } else {
                    animate().cancel()
                    animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(180L)
                        .start()
                }
                return true
            }
        }
        return true
    }
}

/**
 * Container supporting horizontal finger swipe left/right between the 4 main shell tabs
 * (Conversations <-> Automations <-> Plugins <-> Profile). Avoids system edge gesture zones
 * and yields when swipeLocked (horizontal code/table scroll) or inside card/subpage modes.
 */
internal class TabSwipeContainer(context: Context) : FrameLayout(context) {

    var swipeEnabled: Boolean = false
    var swipeLocked: Boolean = false
    var onSwipeLeft: (() -> Unit)? = null
    var onSwipeRight: (() -> Unit)? = null

    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val edgeMarginPx = context.shellDp(24).toFloat()

    private var downX = 0f
    private var downY = 0f
    private var tracking = false
    private var intercepting = false

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!swipeEnabled || swipeLocked) {
            tracking = false
            intercepting = false
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                val w = width.toFloat().coerceAtLeast(1f)
                downX = ev.rawX
                downY = ev.rawY
                tracking = downX > edgeMarginPx && downX < (w - edgeMarginPx)
                intercepting = false
                return false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!tracking) return false
                val dx = ev.rawX - downX
                val dy = ev.rawY - downY
                if (kotlin.math.abs(dx) > touchSlop * 1.4f && kotlin.math.abs(dx) > 2.2f * kotlin.math.abs(dy)) {
                    intercepting = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
                if (kotlin.math.abs(dy) > touchSlop * 1.2f) {
                    tracking = false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracking = false
                intercepting = false
            }
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!intercepting) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downX
                // Subtle horizontal follow feedback while dragging.
                translationX = (dx * 0.18f).coerceIn(-width * 0.14f, width * 0.14f)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                intercepting = false
                tracking = false
                val dx = ev.rawX - downX
                val threshold = (width.coerceAtLeast(1) * 0.14f).coerceAtLeast(context.shellDp(48).toFloat())
                animate().cancel()
                translationX = 0f
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    if (dx < -threshold) {
                        onSwipeLeft?.invoke()
                    } else if (dx > threshold) {
                        onSwipeRight?.invoke()
                    }
                }
                return true
            }
        }
        return true
    }
}
