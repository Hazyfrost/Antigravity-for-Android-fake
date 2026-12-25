package com.antigravity.remoteapp

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ObjectAnimator
import android.graphics.Bitmap
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.ImageView

/**
 * Top ("high") image layer for the two-layer avatar crossfade.
 * The low layer is managed by the host view and never fades out; this layer stays transparent
 * until the decoded high-res bitmap is ready, then fades opacity 0 -> 1 after two animation
 * frames. Cache hits / very fast loads are shown instantly.
 */
internal class AvatarCrossfadeLayer(private val view: ImageView) {
    private var animator: ObjectAnimator? = null
    private var token: Int = 0
    private var bitmap: Bitmap? = null

    fun clear() {
        token++
        animator?.cancel()
        animator = null
        bitmap = null
        view.alpha = 0f
        view.visibility = View.GONE
        view.setImageDrawable(null)
    }

    fun show(bitmap: Bitmap, instant: Boolean) {
        if (this.bitmap === bitmap && view.visibility == View.VISIBLE && view.alpha >= 1f && animator == null) {
            return
        }
        val runToken = ++token
        animator?.cancel()
        animator = null
        this.bitmap = bitmap
        view.setImageBitmap(bitmap)
        view.visibility = View.VISIBLE
        if (instant) {
            view.alpha = 1f
            return
        }
        view.alpha = 0f
        view.postOnAnimation {
            if (runToken != token) return@postOnAnimation
            view.postOnAnimation {
                if (runToken != token) return@postOnAnimation
                val anim = ObjectAnimator.ofFloat(view, View.ALPHA, 0f, 1f)
                anim.duration = 200L
                anim.interpolator = DecelerateInterpolator(1.8f)
                anim.addListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        if (animator === animation) animator = null
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        if (animator === animation) animator = null
                    }
                })
                animator = anim
                anim.start()
            }
        }
    }

    fun cancelPending() {
        token++
        animator?.cancel()
        animator = null
        if (view.visibility == View.VISIBLE) view.alpha = 1f
    }
}
