package com.antigravity.remoteapp

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout

/** Floating bottom-right action row: four circular tab buttons to the left of the New chat FAB. */
internal class ShellNavBarView(context: Context) : FrameLayout(context) {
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
    var onNewChatClick: (() -> Unit)? = null

    private data class ItemHolder(
        val tab: ShellTab,
        val item: FrameLayout,
        val icon: ImageView,
        val bg: GradientDrawable,
        val outlineRes: Int,
        val filledRes: Int,
        var currentBgColor: Int = Color.WHITE,
        var bgAnim: ValueAnimator? = null
    )

    private val items = ArrayList<ItemHolder>()
    private val row = LinearLayout(context)
    private val fab = FrameLayout(context)
    private val fabIcon = ImageView(context)
    private val fabBg = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(0xFF3182FF.toInt())
    }
    private val buttonPx = context.shellDp(48)
    private val gapPx = context.shellDp(8)
    private val fabGapPx = context.shellDp(10)
    private val fabPx = context.shellDp(61)
    private val iconPx = context.shellDp(25)
    private val fabIconPx = context.shellDp(40)
    private val flowInterpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val wobbleInterpolator = PathInterpolator(0.3f, 0f, 0.2f, 1f)
    private var wobbleAnim: AnimatorSet? = null

    init {
        clipChildren = false
        clipToPadding = false
        setBackgroundColor(Color.TRANSPARENT)

        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = Gravity.CENTER_VERTICAL
        row.clipChildren = false
        row.clipToPadding = false
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START))

        addItem(ShellTab.CONVERSATIONS, R.drawable.ic_nav_chat_outline, R.drawable.ic_nav_chat_filled, context.getString(R.string.nav_conversations))
        addItem(ShellTab.AUTOMATIONS, R.drawable.ic_nav_automation_outline, R.drawable.ic_nav_automation_filled, context.getString(R.string.nav_automations))
        addItem(ShellTab.PLUGINS, R.drawable.ic_nav_plugins_outline, R.drawable.ic_nav_plugins_filled, context.getString(R.string.nav_plugins))
        addItem(ShellTab.MEOW, R.drawable.ic_nav_meow_outline, R.drawable.ic_nav_meow_filled, "Meow")
        items.lastOrNull()?.let { last ->
            val lp = last.item.layoutParams as? LinearLayout.LayoutParams
            if (lp != null) {
                lp.marginEnd = 0
                last.item.layoutParams = lp
            }
        }

        fab.apply {
            layoutParams = LinearLayout.LayoutParams(fabPx, fabPx).apply {
                marginStart = fabGapPx
            }
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.cd_new_chat)
            outlineProvider = ovalOutlineProvider()
            elevation = context.resources.displayMetrics.density * 3f
            setOnClickListener { onNewChatClick?.invoke() }
        }
        fabIcon.apply {
            setImageResource(R.drawable.ic_new_chat)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = FrameLayout.LayoutParams(fabIconPx, fabIconPx, Gravity.CENTER)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        fab.addView(fabIcon)
        row.addView(fab)

        applyPalette()
    }

    private fun ovalOutlineProvider() = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setOval(0, 0, view.width, view.height)
        }
    }

    private fun addItem(tab: ShellTab, outlineRes: Int, filledRes: Int, desc: String) {
        val bg = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.WHITE)
        }
        val item = FrameLayout(context).apply {
            layoutParams = LinearLayout.LayoutParams(buttonPx, buttonPx).apply {
                marginEnd = gapPx
            }
            isClickable = true
            isFocusable = true
            contentDescription = desc
            outlineProvider = ovalOutlineProvider()
            elevation = context.resources.displayMetrics.density * 1.5f
            clipToOutline = false
            setOnClickListener {
                if (selectedTab != tab) performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                wobbleTab(tab)
                onTabSelected?.invoke(tab)
            }
        }
        val icon = ImageView(context).apply {
            layoutParams = FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageResource(outlineRes)
            if (tab != ShellTab.MEOW) {
                translationY = context.resources.displayMetrics.density * 1.5f
            }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        item.addView(icon)
        row.addView(item)
        items.add(ItemHolder(tab, item, icon, bg, outlineRes, filledRes, Color.WHITE))
    }

    fun setAvatarBitmap(bitmap: Bitmap?) {}
    fun setProfileMembership(signedIn: Boolean, googleMember: Boolean) {}

    fun setBottomInset(bottomPx: Int) {
        translationY = -bottomPx.toFloat()
    }

    fun setInteractionEnabled(enabled: Boolean) {
        fun apply(v: View) {
            v.isEnabled = enabled
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) apply(v.getChildAt(i))
            }
        }
        apply(this)
    }

    private fun applyPalette() {
        val ripple = ColorStateList.valueOf(palette.ripple)
        for (holder in items) {
            holder.item.background = RippleDrawable(ripple, holder.bg, null)
        }
        fabBg.setColor(palette.accent)
        fab.background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), fabBg, null)
        fabIcon.setColorFilter(palette.onAccent)
        refreshSelection(animate = false, fromTab = null)
    }

    private fun selectedButtonColor(): Int = blendWithWhite(palette.accent, 0.06f)

    private fun blendWithWhite(color: Int, amount: Float): Int {
        val r = (Color.red(color) * amount + 255f * (1f - amount)).toInt().coerceIn(0, 255)
        val g = (Color.green(color) * amount + 255f * (1f - amount)).toInt().coerceIn(0, 255)
        val b = (Color.blue(color) * amount + 255f * (1f - amount)).toInt().coerceIn(0, 255)
        return Color.argb(255, r, g, b)
    }

    private fun wobbleTab(tab: ShellTab) {
        val holder = items.firstOrNull { it.tab == tab } ?: return
        val target: View = holder.icon
        wobbleAnim?.cancel()
        target.rotation = 0f
        target.scaleX = 1f
        target.scaleY = 1f
        val rot = ObjectAnimator.ofFloat(target, View.ROTATION, 0f, -10f, 8f, -5f, 3f, 0f).apply {
            duration = 460L
            interpolator = wobbleInterpolator
        }
        val sx = ObjectAnimator.ofFloat(target, View.SCALE_X, 1f, 1.14f, 0.95f, 1.05f, 1f).apply {
            duration = 460L
            interpolator = wobbleInterpolator
        }
        val sy = ObjectAnimator.ofFloat(target, View.SCALE_Y, 1f, 1.14f, 0.95f, 1.05f, 1f).apply {
            duration = 460L
            interpolator = wobbleInterpolator
        }
        wobbleAnim = AnimatorSet().apply {
            playTogether(rot, sx, sy)
            start()
        }
    }

    private fun animateBg(holder: ItemHolder, toColor: Int, delay: Long) {
        holder.bgAnim?.cancel()
        val from = holder.currentBgColor
        if (from == toColor) {
            holder.bg.setColor(toColor)
            return
        }
        holder.bgAnim = ValueAnimator.ofArgb(from, toColor).apply {
            duration = 260L
            startDelay = delay
            interpolator = flowInterpolator
            addUpdateListener { anim ->
                val c = anim.animatedValue as Int
                holder.currentBgColor = c
                holder.bg.setColor(c)
            }
            start()
        }
    }

    private fun animateTint(holder: ItemHolder, fromColor: Int, toColor: Int, animate: Boolean) {
        if (!animate || fromColor == toColor) {
            holder.icon.setColorFilter(toColor)
            return
        }
        ValueAnimator.ofArgb(fromColor, toColor).apply {
            duration = 240L
            interpolator = flowInterpolator
            addUpdateListener { holder.icon.setColorFilter(it.animatedValue as Int) }
            start()
        }
    }

    private fun refreshSelection(animate: Boolean, fromTab: ShellTab?) {
        val selectedColor = palette.accent
        val normalColor = palette.text
        val selectedBg = selectedButtonColor()
        val prevIndex = fromTab?.let { t -> items.indexOfFirst { it.tab == t } } ?: -1
        for ((index, holder) in items.withIndex()) {
            val selected = holder.tab == selectedTab
            holder.icon.setImageResource(if (selected) holder.filledRes else holder.outlineRes)
            val fromColor = if (selected || index == prevIndex) {
                if (animate && !selected) selectedColor else normalColor
            } else normalColor
            animateTint(holder, fromColor, if (selected) selectedColor else normalColor, animate && (selected || index == prevIndex))
            val targetBg = if (selected) selectedBg else Color.WHITE
            if (!animate) {
                holder.bgAnim?.cancel()
                holder.bgAnim = null
                holder.currentBgColor = targetBg
                holder.bg.setColor(targetBg)
            } else {
                animateBg(holder, targetBg, if (selected && prevIndex >= 0) 60L else 0L)
            }
        }
    }

    override fun onDetachedFromWindow() {
        for (holder in items) {
            holder.bgAnim?.cancel()
            holder.bgAnim = null
        }
        wobbleAnim?.cancel()
        wobbleAnim = null
        super.onDetachedFromWindow()
    }
}
