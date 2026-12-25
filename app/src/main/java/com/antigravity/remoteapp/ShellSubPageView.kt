package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** Full-screen native subpage with a Google-style top app bar and a single-column scroll body. */
open class ShellSubPageView(
    context: Context,
    titleText: String,
    paletteInitial: ShellPalette = ShellPalette.of(false)
) : LinearLayout(context) {

    constructor(
        context: Context,
        titleRes: Int,
        paletteInitial: ShellPalette = ShellPalette.of(false)
    ) : this(context, context.getString(titleRes), paletteInitial)

    var palette: ShellPalette = ShellPalette.originalLightPalette()
        set(value) {
            field = ShellPalette.originalLightPalette()
            applyPalette()
        }

    var onBack: (() -> Unit)? = null

    protected val topBar = LinearLayout(context)
    protected val backButton = ImageView(context)
    protected val titleView = TextView(context)
    protected val scrollView = ScrollView(context)
    val contentContainer = LinearLayout(context)
    private val cardSectionLabels = ArrayList<TextView>()
    private val cardContainers = ArrayList<LinearLayout>()
    private val cardDividers = ArrayList<View>()

    init {
        orientation = VERTICAL
        background = ColorDrawable(palette.background)
        isClickable = true

        topBar.apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.shellDp(58)
            setPadding(context.shellDp(4), context.shellDp(4), context.shellDp(4), context.shellDp(4))
        }
        backButton.apply {
            setImageResource(R.drawable.ic_arrow_back)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.card_back)
            setPadding(context.shellDp(12), context.shellDp(12), context.shellDp(12), context.shellDp(12))
            layoutParams = LinearLayout.LayoutParams(context.shellDp(48), context.shellDp(48)).apply {
                marginEnd = context.shellDp(6)
            }
            setOnClickListener { onBack?.invoke() }
        }
        titleView.apply {
            text = titleText
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = ShellFonts.medium(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        topBar.addView(backButton)
        topBar.addView(titleView)
        topBar.addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(context.shellDp(54), context.shellDp(48)) })
        addView(topBar, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        scrollView.isFillViewport = true
        scrollView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        contentContainer.orientation = VERTICAL
        contentContainer.setPadding(0, context.shellDp(4), 0, context.shellDp(28))
        scrollView.addView(contentContainer, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        applyBasePalette()
    }

    protected fun addCardSection(title: String? = null): LinearLayout {
        if (!title.isNullOrBlank()) {
            val label = TextView(context).apply {
                text = title
                setTextColor(palette.textSecondary)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = ShellFonts.medium(context)
                setPadding(
                    context.shellDp(28),
                    context.shellDp(if (cardContainers.isEmpty()) 8 else 18),
                    context.shellDp(20),
                    context.shellDp(8)
                )
                includeFontPadding = false
            }
            cardSectionLabels.add(label)
            contentContainer.addView(
                label,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
            clipToOutline = true
        }
        cardContainers.add(card)
        contentContainer.addView(
            card,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = context.shellDp(16)
                marginEnd = context.shellDp(16)
                topMargin = if (title.isNullOrBlank()) context.shellDp(if (cardContainers.size == 1) 8 else 14) else 0
            }
        )
        return card
    }

    protected fun addCardDivider(card: LinearLayout) {
        val divider = View(context).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(1).coerceAtLeast(1)).apply { marginStart = context.shellDp(56); marginEnd = context.shellDp(20) }
        }
        cardDividers.add(divider)
        card.addView(divider)
    }

    protected fun addDivider(topGapDp: Int = 0, bottomGapDp: Int = 0) {
        val divider = View(context).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(1).coerceAtLeast(1)).apply {
                topMargin = context.shellDp(topGapDp)
                bottomMargin = context.shellDp(bottomGapDp)
            }
        }
        contentContainer.addView(divider)
    }

    protected open fun applyPalette() {
        applyBasePalette()
    }

    private fun applyBasePalette() {
        setBackgroundColor(palette.background)
        topBar.setBackgroundColor(palette.background)
        scrollView.setBackgroundColor(palette.background)
        contentContainer.setBackgroundColor(palette.background)
        backButton.setColorFilter(palette.text)
        titleView.setTextColor(palette.text)
        cardSectionLabels.forEach { it.setTextColor(palette.textSecondary) }
        val cardBg = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        cardContainers.forEach { it.background = cardBg.constantState?.newDrawable()?.mutate() ?: shellRoundedBg(palette.surface, context.shellDp(24).toFloat()) }
        cardDividers.forEach { it.setBackgroundColor(palette.divider) }
    }
}
