package com.antigravity.remoteapp

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Native 4-tab bottom navigation bar with enlarged icons (+2/3), no top gray divider,
 * and a flowing blue highlight pill that glides smoothly between selected tabs.
 */
internal class ShellNavBarView(context: Context) : LinearLayout(context) {

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette()
        }

    var selectedTab: ShellTab = ShellTab.CONVERSATIONS
        set(value) {
            if (field == value) return
            val prev = field
            field = value
            refreshSelection(animate = true, fromTab = prev)
        }

    var onTabSelected: ((ShellTab) -> Unit)? = null

    private data class ItemHolder(
        val tab: ShellTab,
        val item: LinearLayout,
        val indicator: FrameLayout,
        val icon: ImageView,
        val label: TextView,
        val profileAvatar: FrameLayout? = null,
        val profileRing: FrameLayout? = null,
        val profileImage: ImageView? = null,
        val profileFallback: ImageView? = null
    )

    private val items = ArrayList<ItemHolder>()
    private val barStage = FrameLayout(context)
    private val slidingPill = View(context)
    private val row = LinearLayout(context)
    private var avatarBitmap: Bitmap? = null
    private var pillAnim: AnimatorSet? = null
    private val flowInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)

    private val pillWidthPx = context.shellDp(74)
    private val pillHeightPx = context.shellDp(44)
    private val barHeightPx = context.shellDp(78)

    init {
        orientation = VERTICAL
        elevation = context.shellDp(20).toFloat()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P) {
            outlineAmbientShadowColor = 0x66000000
            outlineSpotShadowColor = 0x88000000.toInt()
        }
        outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        clipToOutline = false
        background = topRoundedSurface(palette.surface)

        barStage.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, barHeightPx)

        slidingPill.layoutParams = FrameLayout.LayoutParams(
            pillWidthPx,
            pillHeightPx,
            Gravity.TOP or Gravity.START
        ).apply {
            topMargin = context.shellDp(6)
        }
        slidingPill.background = shellRoundedBg(palette.accentContainer, context.shellDp(22).toFloat())
        barStage.addView(slidingPill)

        row.orientation = HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        barStage.addView(row)
        addView(barStage)

        addItem(ShellTab.CONVERSATIONS, R.drawable.ic_nav_chat, R.string.nav_conversations)
        addItem(ShellTab.AUTOMATIONS, R.drawable.ic_nav_automation, R.string.nav_automations)
        addItem(ShellTab.PLUGINS, R.drawable.ic_nav_plugins, R.string.nav_plugins)
        addProfileItem()

        addOnLayoutChangeListener { _, left, _, right, _, oldLeft, _, oldRight, _ ->
            if ((right - left) != (oldRight - oldLeft)) {
                positionPillImmediate(selectedTab)
            }
        }

        applyPalette()
        refreshSelection(animate = false, fromTab = null)
    }

    private fun addItem(tab: ShellTab, iconRes: Int, labelRes: Int) {
        val item = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(labelRes)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onTabSelected?.invoke(tab)
            }
        }
        val indicator = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(pillWidthPx, pillHeightPx).apply {
                topMargin = context.shellDp(6)
            }
            gravity = Gravity.CENTER
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val icon = context.shellIcon(iconRes, palette.textSecondary, 38).apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(38), context.shellDp(38), Gravity.CENTER)
        }
        indicator.addView(icon)
        val label = context.shellText(
            context.getString(labelRes), palette.textSecondary, 11.5f, maxLines = 1
        ).apply {
            gravity = Gravity.CENTER
            setPadding(context.shellDp(2), context.shellDp(3), context.shellDp(2), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        item.addView(indicator)
        item.addView(label)
        row.addView(item)
        items.add(ItemHolder(tab, item, indicator, icon, label))
    }

    private fun addProfileItem() {
        val tab = ShellTab.PROFILE
        val labelRes = R.string.nav_profile
        val item = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(labelRes)
            layoutParams = LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                performHapticFeedback(android.view.HapticFeedbackConstants.KEYBOARD_TAP)
                onTabSelected?.invoke(tab)
            }
        }
        val indicator = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(pillWidthPx, pillHeightPx).apply {
                topMargin = context.shellDp(6)
            }
            gravity = Gravity.CENTER
        }
        val ring = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(44), context.shellDp(44), Gravity.CENTER)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val avatar = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(34), context.shellDp(34), Gravity.CENTER)
            clipToOutline = true
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        val fallback = context.shellIcon(R.drawable.ic_nav_profile, palette.textSecondary, 24).apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(24), context.shellDp(24), Gravity.CENTER)
        }
        val image = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            contentDescription = null
        }
        avatar.addView(fallback)
        avatar.addView(image)
        ring.addView(avatar)
        indicator.addView(ring)
        val label = context.shellText(
            context.getString(labelRes), palette.textSecondary, 11.5f, maxLines = 1
        ).apply {
            gravity = Gravity.CENTER
            setPadding(context.shellDp(2), context.shellDp(3), context.shellDp(2), 0)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        item.addView(indicator)
        item.addView(label)
        row.addView(item)
        items.add(ItemHolder(tab, item, indicator, fallback, label, profileAvatar = avatar, profileRing = ring, profileImage = image, profileFallback = fallback))
    }

    fun setAvatarBitmap(bitmap: Bitmap?) {
        avatarBitmap = bitmap
        val holder = items.firstOrNull { it.tab == ShellTab.PROFILE } ?: return
        val image = holder.profileImage ?: return
        val fallback = holder.profileFallback ?: return
        if (bitmap != null) {
            image.setImageBitmap(bitmap)
            image.visibility = View.VISIBLE
            fallback.visibility = View.GONE
        } else {
            image.setImageDrawable(null)
            image.visibility = View.GONE
            fallback.visibility = View.VISIBLE
        }
    }

    fun setBottomInset(bottomPx: Int) {
        if (paddingBottom != bottomPx) setPadding(0, 0, 0, bottomPx)
    }

    private fun topRoundedSurface(color: Int): android.graphics.drawable.GradientDrawable {
        val r = context.shellDp(24).toFloat()
        return android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            setColor(color)
            setStroke(context.shellDp(1).coerceAtLeast(1), if (palette.dark) 0x22FFFFFF else 0x1A000000)
            cornerRadii = floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f)
        }
    }

    fun applyPalette() {
        background = topRoundedSurface(palette.surface)
        slidingPill.background = shellRoundedBg(palette.accentContainer, context.shellDp(22).toFloat())
        refreshSelection(animate = false, fromTab = null)
    }

    private fun targetPillX(tab: ShellTab): Float? {
        val totalW = barStage.width
        if (totalW <= 0 || items.isEmpty()) return null
        val idx = items.indexOfFirst { it.tab == tab }
        if (idx < 0) return null
        val slotW = totalW.toFloat() / items.size.toFloat()
        return slotW * idx + (slotW - pillWidthPx) / 2f
    }

    private fun positionPillImmediate(tab: ShellTab) {
        val tx = targetPillX(tab) ?: return
        pillAnim?.cancel()
        slidingPill.translationX = tx
        slidingPill.scaleX = 1f
        slidingPill.alpha = if (tab == ShellTab.PROFILE) 0.55f else 1f
    }

    private fun animatePillTo(tab: ShellTab) {
        val endX = targetPillX(tab)
        if (endX == null) {
            post { positionPillImmediate(tab) }
            return
        }
        pillAnim?.cancel()
        val moveX = ObjectAnimator.ofFloat(slidingPill, View.TRANSLATION_X, slidingPill.translationX, endX).apply {
            duration = 260L
            interpolator = flowInterpolator
        }
        val stretch = ObjectAnimator.ofFloat(slidingPill, View.SCALE_X, 1f, 1.28f, 1f).apply {
            duration = 260L
            interpolator = flowInterpolator
        }
        val alphaAnim = ObjectAnimator.ofFloat(
            slidingPill,
            View.ALPHA,
            slidingPill.alpha,
            if (tab == ShellTab.PROFILE) 0.55f else 1f
        ).apply {
            duration = 220L
        }
        pillAnim = AnimatorSet().apply {
            playTogether(moveX, stretch, alphaAnim)
            start()
        }
    }

    private fun animateTint(holder: ItemHolder, fromColor: Int, toColor: Int, animate: Boolean) {
        if (!animate || fromColor == toColor) {
            if (holder.tab != ShellTab.PROFILE) holder.icon.setColorFilter(toColor)
            holder.label.setTextColor(toColor)
            return
        }
        ValueAnimator.ofArgb(fromColor, toColor).apply {
            duration = 220L
            interpolator = flowInterpolator
            addUpdateListener { va ->
                val c = va.animatedValue as Int
                if (holder.tab != ShellTab.PROFILE) holder.icon.setColorFilter(c)
                holder.label.setTextColor(c)
            }
            start()
        }
    }

    private fun refreshSelection(animate: Boolean, fromTab: ShellTab?) {
        val profileHolder = items.firstOrNull { it.tab == ShellTab.PROFILE }
        profileHolder?.let { h ->
            h.profileRing?.background = GoogleOneAvatarRingDrawable(
                strokeWidthPx = context.shellDp(2).toFloat(),
                gapBgColor = palette.surface
            )
            h.profileAvatar?.background = shellOvalBg(palette.surfaceAlt)
            h.profileFallback?.setColorFilter(palette.textSecondary)
        }
        for (h in items) {
            val selected = h.tab == selectedTab
            val wasSelected = fromTab != null && h.tab == fromTab
            val toColor = if (selected) palette.accent else palette.textSecondary
            val fromColor = if (wasSelected) palette.accent else if (selected) palette.textSecondary else toColor
            h.indicator.background = ColorDrawable(Color.TRANSPARENT)
            animateTint(h, fromColor, toColor, animate && (selected || wasSelected))
            h.label.typeface = if (selected) ShellFonts.bold(context) else ShellFonts.regular(context)
        }
        if (animate) {
            animatePillTo(selectedTab)
        } else {
            post { positionPillImmediate(selectedTab) }
        }
    }
}
