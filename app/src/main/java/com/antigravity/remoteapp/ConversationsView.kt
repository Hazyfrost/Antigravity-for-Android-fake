package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.drawable.ColorDrawable
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.PopupWindow
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

private const val LONG_PRESS_DELAY_MS = 350L

/** Native Conversations screen: Google-style search field, pinned-first list, and New chat FAB. */
class ConversationsView(context: Context) : FrameLayout(context) {

    data class ConversationItem(
        val id: String,
        val title: String,
        val preview: String,
        val url: String,
        val pinned: Boolean,
        val updatedAt: Long,
        val timeText: String,
        val unread: Boolean = false,
        val running: Boolean = false,
        val deviceKey: String = ConversationDeviceParser.KEY_REMOTE,
        val deviceLabel: String = ConversationDeviceParser.LABEL_REMOTE,
        val cleanPreview: String = preview
    )

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette()
        }

    var onConversationSelected: ((ConversationItem) -> Unit)? = null
    var onNewChatRequested: (() -> Unit)? = null
    var onTerminalRequested: (() -> Unit)? = null
    var onLoadMoreRequested: (() -> Unit)? = null
    var onConversationAction: ((ConversationItem, String, String?) -> Unit)? = null
    var onPullAuraChanged: ((Float, Float) -> Unit)? = null
    var onProfileClick: (() -> Unit)? = null
    var onAvatarPreload: (() -> Unit)? = null
    /** User picked another computer (official instance id) from the pill menu. */
    var onInstanceSelected: ((String) -> Unit)? = null

    data class RemoteInstance(val id: String, val name: String, val online: Boolean)
    private var remoteInstances: List<RemoteInstance> = emptyList()
    private var currentInstanceId: String = ""

    /** Computers from the official ListInstances poll; [current] = instance id in the page URL. */
    fun setInstances(list: List<RemoteInstance>, current: String) {
        remoteInstances = list
        currentInstanceId = current
    }

    private val topHeaderRow = LinearLayout(context)
    private val deviceFilterPill = LinearLayout(context)
    private val deviceFilterText = TextView(context)
    private val deviceIcon = ImageView(context)
    private val profileAvatarButton = FrameLayout(context)
    private val profileAvatarRing = FrameLayout(context)
    private val profileAvatarCircle = FrameLayout(context)
    private val profileAvatarInitial = TextView(context)
    private val profileAvatarImage = ImageView(context)
    private val profileAvatarImageHigh = ImageView(context)
    private val profileAvatarHighLayer = AvatarCrossfadeLayer(profileAvatarImageHigh)
    private val searchAndTerminalRow = LinearLayout(context)
    private val searchBox = LinearLayout(context)
    private val searchIcon: ImageView = context.shellIcon(R.drawable.ic_search, palette.textSecondary, 21)
    private val searchInput = EditText(context)
    private val clearButton = ImageView(context)
    private val terminalIconButton = FrameLayout(context)
    private val terminalIcon = ImageView(context)
    private val scrollView = ScrollView(context)
    private val listContainer = LinearLayout(context)
    private val emptyContainer = LinearLayout(context)
    private val emptyTitle = TextView(context)
    private val emptySubtitle = TextView(context)
    private val bottomFadeMask = FadeMaskView(context)
    private val fab = FrameLayout(context)
    private var bottomContentInsetPx = 0
    private val fabIcon = ImageView(context)

    // Fog geometry: fade zone sits above the FAB so the FAB rests on solid page background.
    private val fabBottomMarginPx get() = context.shellDp(12)
    private val fabHeightPx get() = context.shellDp(76)
    private val fogFadePx get() = context.shellDp(96)
    private val fogTotalHeightPx get() = bottomContentInsetPx + fabBottomMarginPx + fabHeightPx + fogFadePx
    private val listBottomPaddingPx get() = fogTotalHeightPx + context.shellDp(8)

    private var allItems: List<ConversationItem> = emptyList()
    private var renderedItems: MutableList<ConversationItem> = ArrayList()
    private data class CachedRow(val item: ConversationItem, val view: View)
    private val rowCache = HashMap<String, CachedRow>()
    private val pendingGestureCleanups = ArrayList<() -> Unit>()
    private enum class LongPressPhase { IDLE, MENU, DRAGGING, SETTLING }
    private var longPressPhase = LongPressPhase.IDLE
    private var liftedRow: RowLift? = null
    private var menuPopup: PopupWindow? = null
    private var menuRestoreOnDismiss = true
    private var pendingRender = false
    private var dragSession: DragSession? = null
    private var customOrder: MutableList<String> = loadCustomOrder()
    private val localUnreadOverrides: MutableMap<String, Boolean> = HashMap()
    private var query: String = ""
    private var selectedDeviceKey: String = ConversationDeviceParser.KEY_ALL
    private var deviceLabels: LinkedHashMap<String, String> = LinkedHashMap()
    private var profileName: String? = null
    private var profileEmail: String? = null
    private var profileSignedIn: Boolean = false
    private var profileGoogleMember: Boolean = false
    private var profileAvatarKey: String = ""
    private var profileAvatarLowBitmap: Bitmap? = null
    private var profileAvatarHighBitmap: Bitmap? = null
    private var loading: Boolean = false
    private var loadMorePending: Boolean = false
    private var topContentInsetPx: Int = 0
    private var pullStartY: Float = -1f
    private var pullDistance: Float = 0f
    private var pullingUp: Boolean = false
    private val pullAuraView = View(context).apply {
        visibility = View.GONE
        alpha = 0f
    }
    private val resetLoadMoreRunnable = Runnable {
        finishLoadMoreAnimation()
    }

    init {
        setBackgroundColor(palette.background)
        isFocusableInTouchMode = true

        // Top header: device filter pill + profile avatar.
        topHeaderRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.shellDp(16), context.shellDp(8), context.shellDp(16), context.shellDp(4))
        }
        deviceFilterPill.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            elevation = 0f
            contentDescription = context.getString(R.string.cd_device_filter)
            setPadding(context.shellDp(12), 0, context.shellDp(8), 0)
            background = shellRoundedBg(palette.surfaceAlt, context.shellDp(18).toFloat())
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.shellDp(36))
            setOnClickListener { showDeviceFilterMenu() }
        }
        deviceFilterText.apply {
            text = context.getString(R.string.device_filter_all)
            setTextColor(palette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ShellFonts.regular(context)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = context.shellDp(160)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        deviceIcon.apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(palette.text)
            rotation = 90f
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LinearLayout.LayoutParams(context.shellDp(16), context.shellDp(16)).apply {
                marginStart = context.shellDp(4)
            }
        }
        deviceFilterPill.addView(deviceFilterText)
        deviceFilterPill.addView(deviceIcon)
        topHeaderRow.addView(deviceFilterPill)

        topHeaderRow.addView(View(context), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))

        profileAvatarButton.apply {
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.cd_open_profile)
            layoutParams = LinearLayout.LayoutParams(context.shellDp(44), context.shellDp(44))
            setOnClickListener { onProfileClick?.invoke() }
            setOnHoverListener { _, _ ->
                onAvatarPreload?.invoke()
                false
            }
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_DOWN) onAvatarPreload?.invoke()
                false
            }
        }
        profileAvatarRing.apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(40), context.shellDp(40), Gravity.CENTER)
        }
        profileAvatarCircle.apply {
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
            background = shellOvalBg(palette.accent)
            layoutParams = FrameLayout.LayoutParams(context.shellDp(32), context.shellDp(32), Gravity.CENTER)
        }
        profileAvatarInitial.apply {
            text = "G"
            gravity = Gravity.CENTER
            setTextColor(Color.WHITE)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        profileAvatarImage.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        profileAvatarImageHigh.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        profileAvatarCircle.addView(profileAvatarInitial)
        profileAvatarCircle.addView(profileAvatarImage)
        profileAvatarCircle.addView(profileAvatarImageHigh)
        profileAvatarRing.addView(profileAvatarCircle)
        profileAvatarButton.addView(profileAvatarRing)
        topHeaderRow.addView(profileAvatarButton)

        // Search field + compact terminal icon button.
        searchAndTerminalRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(context.shellDp(16), context.shellDp(4), context.shellDp(16), context.shellDp(8))
        }
        searchBox.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            elevation = 0f
            background = shellRoundedBg(palette.surfaceAlt, context.shellDp(24).toFloat())
            layoutParams = LinearLayout.LayoutParams(0, context.shellDp(48), 1f)
        }
        searchIcon.apply {
            (layoutParams as? LinearLayout.LayoutParams)?.marginStart = context.shellDp(15)
        }
        searchInput.apply {
            hint = context.getString(R.string.conversations_search_hint)
            setHintTextColor(palette.textSecondary)
            setTextColor(palette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            background = null
            isSingleLine = true
            isCursorVisible = false
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setPadding(context.shellDp(10), 0, context.shellDp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    query = s?.toString().orEmpty().trim()
                    clearButton.visibility = if (query.isEmpty()) View.INVISIBLE else View.VISIBLE
                    renderList()
                }
                override fun afterTextChanged(s: Editable?) {}
            })
        }
        clearButton.apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(palette.textSecondary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = context.getString(R.string.action_close)
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(context.shellDp(42), ViewGroup.LayoutParams.MATCH_PARENT).apply {
                marginEnd = context.shellDp(4)
            }
            setOnClickListener {
                searchInput.setText("")
                searchInput.clearFocus()
            }
        }
        searchBox.addView(searchIcon)
        searchBox.addView(searchInput)
        searchBox.addView(clearButton)
        searchAndTerminalRow.addView(searchBox)
        searchAndTerminalRow.addView(
            View(context),
            LinearLayout.LayoutParams(context.shellDp(10), context.shellDp(48))
        )
        terminalIconButton.apply {
            isClickable = true
            isFocusable = true
            elevation = 0f
            contentDescription = context.getString(R.string.cd_open_terminal)
            background = shellOvalBg(palette.surfaceAlt)
            layoutParams = LinearLayout.LayoutParams(context.shellDp(48), context.shellDp(48))
            setOnClickListener { onTerminalRequested?.invoke() }
        }
        terminalIcon.apply {
            setImageResource(R.drawable.ic_nav_terminal)
            setColorFilter(palette.textSecondary)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = FrameLayout.LayoutParams(context.shellDp(22), context.shellDp(22), Gravity.CENTER)
        }
        terminalIconButton.addView(terminalIcon)
        searchAndTerminalRow.addView(terminalIconButton)

        scrollView.apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        listContainer.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(4), 0, listBottomPaddingPx)
        }
        emptyContainer.apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.shellDp(32), context.shellDp(64), context.shellDp(32), context.shellDp(48))
        }
        val emptyIcon = context.shellIcon(R.drawable.ic_nav_chat, palette.textSecondary, 44).apply {
            alpha = 0.55f
        }
        emptyTitle.apply {
            gravity = Gravity.CENTER
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, context.shellDp(14), 0, 0)
        }
        emptySubtitle.apply {
            gravity = Gravity.CENTER
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, context.shellDp(6), 0, 0)
            setLineSpacing(context.shellSp(2f), 1f)
        }
        emptyContainer.addView(emptyIcon)
        emptyContainer.addView(emptyTitle)
        emptyContainer.addView(emptySubtitle)
        listContainer.addView(emptyContainer, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        scrollView.addView(listContainer, ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        val maxPullPx = context.shellDp(86).toFloat()
        val triggerPullPx = context.shellDp(42).toFloat()
        val loadingHoldPx = context.shellDp(52).toFloat()
        scrollView.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pullStartY = -1f
                    pullDistance = 0f
                    pullingUp = false
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val atBottom = !scrollView.canScrollVertically(1)
                    if (query.isEmpty() && allItems.isNotEmpty() && (atBottom || pullingUp)) {
                        if (pullStartY < 0f) pullStartY = ev.rawY
                        val dy = pullStartY - ev.rawY
                        if (dy > 0f) {
                            if (!pullingUp) {
                                scrollView.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            }
                            pullingUp = true
                            val damped = (maxPullPx * (1f - exp((-dy / (maxPullPx * 2.1f)).toDouble()).toFloat()))
                                .coerceIn(0f, maxPullPx)
                            pullDistance = damped
                            listContainer.animate().cancel()
                            listContainer.translationY = -damped
                            val progress = (damped / triggerPullPx).coerceIn(0f, 1f)
                            updatePullAura(damped, progress)
                            true
                        } else if (pullingUp) {
                            pullingUp = false
                            pullDistance = 0f
                            listContainer.translationY = if (loadMorePending) -loadingHoldPx else 0f
                            if (!loadMorePending) {
                                updatePullAura(0f, 0f)
                            }
                            false
                        } else {
                            false
                        }
                    } else {
                        pullStartY = -1f
                        false
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (pullingUp) {
                        val shouldLoad = ev.actionMasked == MotionEvent.ACTION_UP &&
                            pullDistance >= triggerPullPx &&
                            !loadMorePending
                        pullingUp = false
                        pullStartY = -1f
                        pullDistance = 0f
                        if (shouldLoad) {
                            listContainer.animate()
                                .translationY(-loadingHoldPx)
                                .setDuration(200L)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
                            updatePullAura(loadingHoldPx, 0.85f)
                            requestLoadMore()
                        } else if (!loadMorePending) {
                            finishLoadMoreAnimation()
                        } else {
                            listContainer.animate()
                                .translationY(-loadingHoldPx)
                                .setDuration(200L)
                                .setInterpolator(DecelerateInterpolator())
                                .start()
                        }
                        true
                    } else {
                        pullStartY = -1f
                        false
                    }
                }
                else -> false
            }
        }

        val scrollHost = FrameLayout(context).apply {
            clipChildren = true
            clipToPadding = true
        }
        scrollHost.addView(
            pullAuraView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(1), Gravity.BOTTOM)
        )
        scrollHost.addView(
            scrollView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
        bottomFadeMask.fadeHeightPx = fogTotalHeightPx.toFloat()
        scrollHost.addView(
            bottomFadeMask,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, fogTotalHeightPx, Gravity.BOTTOM)
        )
        // Rounded New chat FAB anchored bottom-end above the nav bar.
        fab.apply {
            isClickable = true
            isFocusable = true
            elevation = context.shellDp(2).toFloat()
            contentDescription = context.getString(R.string.cd_new_chat)
            background = shellOvalBg(palette.accent)
            layoutParams = LayoutParams(
                fabHeightPx,
                fabHeightPx,
                Gravity.BOTTOM or Gravity.END
            ).apply {
                bottomMargin = fabBottomMarginPx
                marginEnd = context.shellDp(16)
            }
            setOnClickListener { onNewChatRequested?.invoke() }
        }
        fabIcon.apply {
            setImageResource(R.drawable.ic_new_chat)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            layoutParams = LayoutParams(context.shellDp(32), context.shellDp(32), Gravity.CENTER)
        }
        fab.addView(fabIcon)

        val mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        mainColumn.addView(topHeaderRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        mainColumn.addView(searchAndTerminalRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        mainColumn.addView(scrollHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        addView(mainColumn)
        // New chat FAB is now rendered by ShellNavBarView.

        applyPalette()
        renderList()
        searchInput.clearFocus()
    }

    fun updateProfileAvatar(
        name: String?,
        email: String?,
        bitmap: Bitmap?,
        avatarKey: String? = null,
        instant: Boolean = true
    ) {
        val previousName = profileName
        val previousEmail = profileEmail
        profileName = name
        profileEmail = email
        val newKey = avatarKey.orEmpty()
        val identityChanged = newKey != profileAvatarKey || name != previousName || email != previousEmail
        val source = name?.trim().orEmpty().ifEmpty { email?.trim().orEmpty() }
        profileAvatarInitial.text = source.take(1).uppercase(Locale.ROOT).ifEmpty { "G" }
        if (bitmap == null) {
            profileAvatarKey = newKey
            profileAvatarLowBitmap = null
            profileAvatarHighBitmap = null
            profileAvatarHighLayer.clear()
            profileAvatarImage.alpha = 1f
            profileAvatarImage.setImageDrawable(null)
            profileAvatarImage.visibility = View.GONE
            profileAvatarInitial.visibility = View.VISIBLE
            return
        }
        if (identityChanged || profileAvatarLowBitmap == null) {
            // Switching target or first image: clear old high layer, then sync low layer immediately.
            profileAvatarKey = newKey
            profileAvatarHighBitmap = null
            profileAvatarHighLayer.clear()
            profileAvatarLowBitmap = bitmap
            profileAvatarImage.setImageBitmap(bitmap)
            profileAvatarImage.alpha = 1f
            profileAvatarImage.visibility = View.VISIBLE
            profileAvatarInitial.visibility = View.GONE
            return
        }
        // Same target with low already shown: upgrade on the top layer without swapping low.
        if (profileAvatarHighBitmap === bitmap || profileAvatarLowBitmap === bitmap) return
        profileAvatarHighBitmap = bitmap
        profileAvatarHighLayer.show(bitmap, instant)
    }

    fun setProfileMembership(signedIn: Boolean, googleMember: Boolean) {
        profileSignedIn = signedIn
        profileGoogleMember = googleMember
        profileAvatarRing.background = if (signedIn && googleMember) {
            GoogleOneAvatarRingDrawable(
                strokeWidthPx = context.shellDp(2).toFloat(),
                gapBgColor = palette.surface
            )
        } else {
            null
        }
    }

    internal fun getSourceAvatarCircleView(): View = profileAvatarCircle

    internal fun snapshotAvatarSourceColors(): Pair<Int, Int> = palette.accent to palette.onAccent

    fun setSourceAvatarVisible(visible: Boolean) {
        profileAvatarRing.alpha = if (visible) 1f else 0f
    }

    fun isConversationListAtTop(): Boolean = !scrollView.canScrollVertically(-1)

    private fun showDeviceFilterMenu() {
        val labels = ArrayList<String>()
        val keys = ArrayList<String>()
        labels.add(context.getString(R.string.device_filter_all))
        keys.add(ConversationDeviceParser.KEY_ALL)
        val seenLabels = HashSet<String>()
        seenLabels.add(labels[0])
        for ((key, label) in deviceLabels) {
            if (seenLabels.add(label)) {
                labels.add(label)
                keys.add(key)
            }
        }
        if (allItems.any { it.deviceKey == ConversationDeviceParser.KEY_REMOTE } &&
            seenLabels.add(ConversationDeviceParser.LABEL_REMOTE)
        ) {
            labels.add(ConversationDeviceParser.LABEL_REMOTE)
            keys.add(ConversationDeviceParser.KEY_REMOTE)
        }
        val pad = context.shellDp(6)
        val menuBg = shellRoundedBg(palette.surface, context.shellDp(18).toFloat(), palette.divider, context.shellDp(1).coerceAtLeast(1))
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            background = menuBg
            elevation = context.shellDp(8).toFloat()
            clipToOutline = true
            minimumWidth = context.shellDp(192)
        }
        val popup = PopupWindow(
            container,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            true
        ).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            elevation = context.shellDp(8).toFloat()
        }
        if (remoteInstances.isNotEmpty()) {
            container.addView(TextView(context).apply {
                text = context.getString(R.string.instance_switch_header)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = ShellFonts.medium(context)
                setTextColor(palette.textSecondary)
                setPadding(context.shellDp(16), context.shellDp(8), context.shellDp(16), context.shellDp(4))
            })
            for (inst in remoteInstances) {
                val isCurrent = inst.id == currentInstanceId
                val row = TextView(context).apply {
                    text = (if (inst.online) "\u25CF  " else "\u25CB  ") + inst.name.ifBlank { inst.id.take(8) }
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = if (isCurrent) ShellFonts.medium(context) else ShellFonts.regular(context)
                    setTextColor(if (isCurrent) palette.accent else palette.text)
                    setPadding(context.shellDp(16), context.shellDp(12), context.shellDp(16), context.shellDp(12))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    background = shellRippleBg(Color.TRANSPARENT, context.shellDp(12).toFloat(), palette.ripple)
                    setOnClickListener {
                        popup.dismiss()
                        if (!isCurrent) onInstanceSelected?.invoke(inst.id)
                    }
                }
                container.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.shellDp(46)))
            }
            container.addView(View(context).apply { setBackgroundColor(palette.divider) },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(1).coerceAtLeast(1)).apply {
                    topMargin = context.shellDp(4); bottomMargin = context.shellDp(4)
                })
            container.addView(TextView(context).apply {
                text = context.getString(R.string.instance_filter_header)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = ShellFonts.medium(context)
                setTextColor(palette.textSecondary)
                setPadding(context.shellDp(16), context.shellDp(8), context.shellDp(16), context.shellDp(4))
            })
        }
        for (i in labels.indices) {
            val selected = keys[i] == selectedDeviceKey
            val labelView = TextView(context).apply {
                text = labels[i]
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = if (selected) ShellFonts.medium(context) else ShellFonts.regular(context)
                setTextColor(if (selected) palette.accent else palette.text)
                setPadding(context.shellDp(16), context.shellDp(12), context.shellDp(16), context.shellDp(12))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                background = shellRippleBg(Color.TRANSPARENT, context.shellDp(12).toFloat(), palette.ripple)
                setOnClickListener {
                    if (selectedDeviceKey != keys[i]) {
                        selectedDeviceKey = keys[i]
                        renderList()
                    }
                    popup.dismiss()
                }
            }
            container.addView(labelView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, context.shellDp(46)))
        }
        popup.showAsDropDown(deviceFilterPill, 0, context.shellDp(6))
    }

    fun setLoading(isLoading: Boolean) {
        if (loading == isLoading) return
        loading = isLoading
        if (allItems.isEmpty()) renderList()
    }

    fun setTopContentInset(px: Int) {
        val next = px.coerceAtLeast(0)
        if (next == topContentInsetPx) return
        topContentInsetPx = next
        setPadding(0, next, 0, 0)
    }

    fun setBottomContentInset(px: Int) {
        val next = px.coerceAtLeast(0)
        if (next == bottomContentInsetPx) return
        bottomContentInsetPx = next
        listContainer.setPadding(0, context.shellDp(4), 0, listBottomPaddingPx)
        bottomFadeMask.fadeHeightPx = fogTotalHeightPx.toFloat()
        (bottomFadeMask.layoutParams as LayoutParams).height = fogTotalHeightPx
        bottomFadeMask.layoutParams = bottomFadeMask.layoutParams
        val lp = fab.layoutParams as? LayoutParams
        if (lp != null) {
            lp.bottomMargin = next + fabBottomMarginPx
            fab.layoutParams = lp
        }
    }

    fun setConversationsJson(json: String?) {
        val parsed = parseConversations(json)
        if (loadMorePending) {
            finishLoadMoreAnimation()
        }
        if (parsed.isEmpty()) return
        // Partial/virtualized sidebar syncs must never remove already-known rows.
        // Incoming rows keep their order at the top; existing items missing from this
        // payload are preserved after them so the list never disappears then reappears.
        val merged = LinkedHashMap<String, ConversationItem>(allItems.size + parsed.size)
        for (item in parsed) merged[item.id] = item
        for (old in allItems) {
            if (!merged.containsKey(old.id)) merged[old.id] = old
        }
        val next = merged.values.toList()
        if (next == allItems) return
        allItems = next
        renderList()
    }

    private fun requestLoadMore() {
        if (loadMorePending) return
        loadMorePending = true
        removeCallbacks(resetLoadMoreRunnable)
        postDelayed(resetLoadMoreRunnable, 1600L)
        onLoadMoreRequested?.invoke()
    }

    private fun updatePullAura(pullPx: Float, progress: Float) {
        pullAuraView.visibility = View.GONE
        onPullAuraChanged?.invoke(pullPx, progress)
    }

    private fun finishLoadMoreAnimation() {
        removeCallbacks(resetLoadMoreRunnable)
        loadMorePending = false
        listContainer.animate()
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(DecelerateInterpolator())
            .start()
        onPullAuraChanged?.invoke(0f, 0f)
    }

    fun setConversations(items: List<ConversationItem>) {
        if (items == allItems) return
        allItems = items
        renderList()
    }

    fun currentItems(): List<ConversationItem> = allItems

    private fun parseConversations(json: String?): List<ConversationItem> {
        if (json.isNullOrBlank()) return emptyList()
        val result = ArrayList<ConversationItem>()
        try {
            val array: JSONArray = if (json.trim().startsWith("[")) {
                JSONArray(json)
            } else {
                JSONObject(json).optJSONArray("items") ?: JSONArray()
            }
            for (i in 0 until array.length()) {
                val obj = array.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val url = obj.optString("url", "").trim()
                if (id.isEmpty() && url.isEmpty()) continue
                val title = obj.optString("title", "").trim()
                    .ifEmpty { context.getString(R.string.conversations_untitled) }
                val preview = obj.optString("preview", "").trim()
                val lowerTitle = title.lowercase()
                val lowerPreview = preview.lowercase()
                if (lowerTitle.startsWith("loading older messages") ||
                    lowerTitle == "loading" ||
                    lowerTitle == "loading..." ||
                    lowerTitle == "conversation log" ||
                    lowerPreview == "conversation log"
                ) {
                    continue
                }
                val statusText = obj.optString("status", "").trim().lowercase(Locale.ROOT)
                val isRunning = obj.optBoolean("running", false) ||
                    obj.optBoolean("isRunning", false) ||
                    obj.optBoolean("streaming", false) ||
                    statusText == "running" ||
                    statusText == "streaming" ||
                    statusText == "working" ||
                    statusText == "generating" ||
                    statusText == "in_progress"
                val explicitDevice = listOf("device", "deviceName", "host", "machine", "computerName")
                    .mapNotNull { key -> obj.optString(key).trim().takeIf { it.isNotEmpty() } }
                    .firstOrNull()
                val parsedDevice = ConversationDeviceParser.extractDevice(explicitDevice, preview, url)
                result.add(
                    ConversationItem(
                        id = id.ifEmpty { url },
                        title = title.take(240),
                        preview = preview.take(240),
                        url = url,
                        pinned = obj.optBoolean("pinned", false),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        timeText = obj.optString("timeText", "").trim().take(40),
                        unread = obj.optBoolean("unread", false),
                        running = isRunning,
                        deviceKey = parsedDevice.deviceKey,
                        deviceLabel = parsedDevice.deviceLabel,
                        cleanPreview = parsedDevice.cleanPreview
                    )
                )
            }
        } catch (e: Exception) {
            return emptyList()
        }
        return result
    }

    private fun loadCustomOrder(): MutableList<String> {
        val raw = AppPrefs.get(context.applicationContext).getString("conversations_custom_order", "").orEmpty()
        if (raw.isBlank()) return ArrayList()
        return try {
            val arr = JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val id = arr.optString(i, "").trim()
                if (id.isNotEmpty()) list.add(id)
            }
            list
        } catch (_: Exception) {
            ArrayList()
        }
    }

    private fun saveCustomOrder(ids: List<String>) {
        customOrder = ids.toMutableList()
        val arr = JSONArray()
        ids.forEach { arr.put(it) }
        AppPrefs.get(context.applicationContext)
            .edit()
            .putString("conversations_custom_order", arr.toString())
            .apply()
    }

    private fun orderedItems(): List<ConversationItem> {
        val withOverrides = allItems.map { item ->
            val override = localUnreadOverrides[item.id]
            if (override != null) item.copy(unread = override) else item
        }
        if (customOrder.isEmpty()) {
            return withOverrides.sortedByDescending { it.pinned }
        }
        val rank = HashMap<String, Int>(customOrder.size)
        customOrder.forEachIndexed { idx, id -> rank[id] = idx }
        val baseIndex = HashMap<String, Int>(withOverrides.size)
        withOverrides.forEachIndexed { idx, it -> baseIndex[it.id] = idx }
        return withOverrides.sortedWith(
            compareByDescending<ConversationItem> { it.pinned }
                .thenBy { rank[it.id] ?: (100000 + (baseIndex[it.id] ?: 0)) }
        )
    }

    private fun renderList() {
        if (longPressPhase != LongPressPhase.IDLE) {
            // Never rebuild rows while a card is lifted/dragged; flush after the gesture ends.
            pendingRender = true
            return
        }
        // Keep empty placeholder as child 0; diff/reuse row views silently in place.
        val normalized = query.lowercase(Locale.ROOT)
        val source = orderedItems()
        val labels = LinkedHashMap<String, String>()
        for (item in allItems) {
            if (!labels.containsKey(item.deviceKey)) labels[item.deviceKey] = item.deviceLabel
        }
        deviceLabels = labels
        if (selectedDeviceKey != ConversationDeviceParser.KEY_ALL && !labels.containsKey(selectedDeviceKey)) {
            selectedDeviceKey = ConversationDeviceParser.KEY_ALL
        }
        deviceFilterText.text = if (selectedDeviceKey == ConversationDeviceParser.KEY_ALL) {
            context.getString(R.string.device_filter_all)
        } else {
            labels[selectedDeviceKey] ?: context.getString(R.string.device_filter_all)
        }
        val filtered = source.filter { item ->
            (selectedDeviceKey == ConversationDeviceParser.KEY_ALL || item.deviceKey == selectedDeviceKey) &&
                (normalized.isEmpty() ||
                    item.title.lowercase(Locale.ROOT).contains(normalized) ||
                    item.preview.lowercase(Locale.ROOT).contains(normalized) ||
                    item.cleanPreview.lowercase(Locale.ROOT).contains(normalized) ||
                    item.id.lowercase(Locale.ROOT).contains(normalized))
        }
        renderedItems = filtered.toMutableList()
        if (filtered.isEmpty()) {
            while (listContainer.childCount > 1) {
                listContainer.removeViewAt(listContainer.childCount - 1)
            }
            rowCache.clear()
            emptyContainer.visibility = View.VISIBLE
            when {
                loading && allItems.isEmpty() -> {
                    emptyTitle.text = context.getString(R.string.conversations_loading)
                    emptySubtitle.text = ""
                    emptySubtitle.visibility = View.GONE
                }
                normalized.isNotEmpty() -> {
                    emptyTitle.text = "No matching conversations"
                    emptySubtitle.text = ""
                    emptySubtitle.visibility = View.GONE
                }
                else -> {
                    emptyTitle.text = context.getString(R.string.conversations_empty)
                    emptySubtitle.text = context.getString(R.string.conversations_empty_hint)
                    emptySubtitle.visibility = View.VISIBLE
                }
            }
            return
        }
        emptyContainer.visibility = View.GONE
        // Silent refresh must not move what the user is looking at: anchor the first visible
        // row and restore its on-screen offset after rows are inserted/reordered above it.
        val scrollY = scrollView.scrollY
        var anchorId: String? = null
        var anchorOffset = 0
        if (scrollY > 0) {
            for ((id, row) in rowCache) {
                val v = row.view
                if (v.parent !== listContainer || v.bottom <= scrollY) continue
                if (anchorId == null || v.top < (rowCache[anchorId]?.view?.top ?: Int.MAX_VALUE)) {
                    anchorId = id
                    anchorOffset = v.top - scrollY
                }
            }
        }
        bindRowsAndDividers(filtered)
        val restoreId = anchorId
        if (restoreId != null) {
            val offset = anchorOffset
            scrollView.post {
                val v = rowCache[restoreId]?.view ?: return@post
                if (v.parent !== listContainer) return@post
                val target = (v.top - offset).coerceAtLeast(0)
                if (target != scrollView.scrollY) scrollView.scrollTo(0, target)
            }
        }
    }

    /** Reuses cached row views and divider views, interleaving one divider between adjacent rows. */
    private fun bindRowsAndDividers(items: List<ConversationItem>) {
        val desiredViews = ArrayList<View>(items.size * 2 - 1)
        val activeIds = HashSet<String>(items.size)
        val existingDividers = ArrayList<ConversationDividerView>()
        for (i in 1 until listContainer.childCount) {
            (listContainer.getChildAt(i) as? ConversationDividerView)?.let { existingDividers.add(it) }
        }
        var dividerCursor = 0
        for (i in items.indices) {
            val item = items[i]
            activeIds.add(item.id)
            val cached = rowCache[item.id]
            val view = if (cached != null && cached.item == item) cached.view else buildRow(item)
            rowCache[item.id] = CachedRow(item, view)
            desiredViews.add(view)
            if (i < items.lastIndex) {
                val divider = if (dividerCursor < existingDividers.size) {
                    existingDividers[dividerCursor++]
                } else {
                    ConversationDividerView(context).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            maxOf(1, context.shellDp(1))
                        )
                    }
                }
                divider.lineColor = palette.divider
                desiredViews.add(divider)
            }
        }
        rowCache.keys.retainAll(activeIds)
        val desiredSet = HashSet<View>(desiredViews.size)
        desiredSet.addAll(desiredViews)
        val existing = ArrayList<View>(listContainer.childCount)
        for (i in 1 until listContainer.childCount) {
            existing.add(listContainer.getChildAt(i))
        }
        for (v in existing) {
            if (!desiredSet.contains(v)) listContainer.removeView(v)
        }
        for (i in desiredViews.indices) {
            val want = desiredViews[i]
            val targetIndex = i + 1
            if (targetIndex < listContainer.childCount && listContainer.getChildAt(targetIndex) === want) {
                continue
            }
            if (want.parent === listContainer) {
                listContainer.removeView(want)
            }
            val insertIndex = targetIndex.coerceAtMost(listContainer.childCount)
            listContainer.addView(want, insertIndex)
        }
        while (listContainer.childCount > desiredViews.size + 1) {
            listContainer.removeViewAt(listContainer.childCount - 1)
        }
    }

    private fun buildRow(item: ConversationItem): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.shellDp(64)
            setPadding(context.shellDp(18), context.shellDp(14), context.shellDp(18), context.shellDp(14))
            isClickable = true
            isFocusable = true
            background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
            setOnClickListener {
                if (item.unread) {
                    localUnreadOverrides[item.id] = false
                    renderList()
                }
                onConversationSelected?.invoke(item)
            }
        }
        attachUnifiedGesture(row, item)

        val textColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleView = TextView(context).apply {
            text = item.title
            setTextColor(palette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)
        if (item.running || item.unread) {
            val indicator: View = if (item.running) {
                RunningDotsView(context, palette.dark)
            } else {
                UnreadIndicatorView(context, palette.dark)
            }
            indicator.layoutParams = LinearLayout.LayoutParams(context.shellDp(18), context.shellDp(18)).apply {
                marginStart = context.shellDp(8)
                marginEnd = context.shellDp(4)
                gravity = Gravity.CENTER_VERTICAL
            }
            titleRow.addView(indicator)
        }
        textColumn.addView(titleRow)

        val secondLine = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.shellDp(4) }
        }
        val previewText = TextView(context).apply {
            text = item.cleanPreview.ifEmpty { item.preview }
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ShellFonts.regular(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val timeText = TextView(context).apply {
            text = ConversationDeviceParser.formatRelativeTime(item.updatedAt, item.timeText)
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = ShellFonts.regular(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = context.shellDp(8) }
        }
        secondLine.addView(previewText)
        secondLine.addView(timeText)
        textColumn.addView(secondLine)
        row.addView(textColumn)
        if (item.pinned) {
            val pin = context.shellIcon(R.drawable.ic_pin, palette.textSecondary, 18).apply {
                contentDescription = context.getString(R.string.conversations_pinned)
                layoutParams = LinearLayout.LayoutParams(context.shellDp(18), context.shellDp(18)).apply {
                    marginStart = context.shellDp(10)
                }
            }
            row.addView(pin)
        }
        return row
    }

    // ---------------------------------------------------------------------------------------------
    // Long press: lift + bubble menu; keep holding and move >14dp: seamless drag reorder.
    // ---------------------------------------------------------------------------------------------

    private fun canDragReorder(): Boolean = query.isEmpty() && renderedItems.size >= 2

    private fun flushPendingRender() {
        if (pendingRender && longPressPhase == LongPressPhase.IDLE) {
            pendingRender = false
            renderList()
        }
    }

    private fun attachUnifiedGesture(row: View, item: ConversationItem) {
        val density = resources.displayMetrics.density
        val cancelSlopPx = 8f * density
        val dragStartPx = 14f * density
        var downX = 0f
        var downY = 0f
        var tracking = false
        var armed = false
        var longPressRunnable: Runnable? = null
        var cleanupEntry: (() -> Unit)? = null

        fun cancelPending() {
            longPressRunnable?.let { row.removeCallbacks(it) }
            longPressRunnable = null
        }

        fun finishTracking() {
            cancelPending()
            tracking = false
            armed = false
            row.isPressed = false
            cleanupEntry?.let { pendingGestureCleanups.remove(it) }
            cleanupEntry = null
        }

        row.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    if (longPressPhase != LongPressPhase.IDLE) return@setOnTouchListener true
                    cancelPending()
                    downX = ev.rawX
                    downY = ev.rawY
                    tracking = true
                    armed = false
                    row.isPressed = true
                    if (cleanupEntry == null) {
                        cleanupEntry = { finishTracking() }
                        pendingGestureCleanups.add(cleanupEntry!!)
                    }
                    val r = Runnable {
                        if (!tracking || longPressPhase != LongPressPhase.IDLE) return@Runnable
                        armed = true
                        row.isPressed = false
                        row.parent?.requestDisallowInterceptTouchEvent(true)
                        row.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        beginLiftedMenu(row, item)
                    }
                    longPressRunnable = r
                    row.postDelayed(r, LONG_PRESS_DELAY_MS)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!tracking) return@setOnTouchListener false
                    if (!armed) {
                        if (hypot(ev.rawX - downX, ev.rawY - downY) > cancelSlopPx) {
                            // Moved before 350ms: hand the gesture back to the list for scrolling.
                            finishTracking()
                            return@setOnTouchListener false
                        }
                        return@setOnTouchListener true
                    }
                    row.parent?.requestDisallowInterceptTouchEvent(true)
                    when (longPressPhase) {
                        LongPressPhase.MENU -> {
                            if (abs(ev.rawY - downY) > dragStartPx && canDragReorder()) {
                                startDragFromMenu(row, ev.rawY)
                            }
                        }
                        LongPressPhase.DRAGGING -> dragSession?.update(ev.rawY)
                        else -> Unit
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    val wasArmed = armed
                    val wasTracking = tracking
                    val total = hypot(ev.rawX - downX, ev.rawY - downY)
                    cancelPending()
                    if (longPressPhase == LongPressPhase.DRAGGING) {
                        dragSession?.drop()
                    } else if (!wasArmed && wasTracking && total <= cancelSlopPx) {
                        row.performClick()
                    }
                    // wasArmed && MENU: finger lifted, menu + lifted card stay until dismissed.
                    finishTracking()
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (longPressPhase == LongPressPhase.DRAGGING) {
                        dragSession?.cancel()
                    } else if (armed && longPressPhase == LongPressPhase.MENU) {
                        dismissLongPressMenu()
                    }
                    finishTracking()
                    true
                }
                else -> false
            }
        }
    }

    private fun beginLiftedMenu(row: View, item: ConversationItem) {
        longPressPhase = LongPressPhase.MENU
        val lift = RowLift(
            row = row,
            cardColor = palette.surface,
            insetPx = context.shellDp(10).toFloat(),
            radiusPx = context.shellDp(14).toFloat(),
            elevationPx = context.shellDp(10).toFloat()
        )
        liftedRow = lift
        lift.lift()
        showLongPressMenu(row, item)
    }

    /** Closes the long-press bubble (if any) and restores the lifted card. Returns true if it was open. */
    fun dismissLongPressMenu(): Boolean {
        val popup = menuPopup ?: return false
        if (!popup.isShowing) return false
        popup.dismiss()
        return true
    }

    private fun releaseLift() {
        val lift = liftedRow
        liftedRow = null
        longPressPhase = LongPressPhase.IDLE
        if (lift == null) {
            flushPendingRender()
        } else {
            lift.settle { flushPendingRender() }
        }
    }

    private fun startDragFromMenu(row: View, rawY: Float) {
        val lift = liftedRow ?: return
        val session = DragSession(row, lift)
        if (!session.valid) return
        // Bubble shrinks + fades out within 100ms; the lifted card seamlessly becomes the dragged row.
        val popup = menuPopup
        if (popup != null && popup.isShowing) {
            menuRestoreOnDismiss = false
            popup.contentView.animate().cancel()
            popup.contentView.animate()
                .alpha(0f).scaleX(0.9f).scaleY(0.9f)
                .setDuration(100L)
                .withEndAction { if (popup.isShowing) popup.dismiss() }
                .start()
        }
        longPressPhase = LongPressPhase.DRAGGING
        dragSession = session
        session.begin(rawY)
    }

    private fun showLongPressMenu(row: View, item: ConversationItem) {
        val dangerColor = Color.parseColor("#D93025")
        val shadowPad = context.shellDp(12)
        val menuWidth = context.shellDp(208)
        val menu = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(6), 0, context.shellDp(6))
            background = shellRoundedBg(palette.surface, context.shellDp(16).toFloat(), palette.divider, 1)
            elevation = context.shellDp(10).toFloat()
        }
        val wrap = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(shadowPad, shadowPad, shadowPad, shadowPad)
            addView(menu, FrameLayout.LayoutParams(menuWidth, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        var popup: PopupWindow? = null

        fun addMenuItem(label: String, textColor: Int, onTap: () -> Unit) {
            val entry = TextView(context).apply {
                text = label
                setTextColor(textColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = ShellFonts.regular(context)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.shellDp(46)
                setPadding(context.shellDp(18), context.shellDp(10), context.shellDp(18), context.shellDp(10))
                isClickable = true
                isFocusable = true
                background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                setOnClickListener {
                    popup?.dismiss()
                    onTap()
                }
            }
            menu.addView(entry, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // Exact order: Rename -> Pin/Unpin -> Mark as unread -> Fork -> Archive -> Delete (red)
        addMenuItem("Rename", palette.text) { showRenameDialog(item) }
        addMenuItem(if (item.pinned) "Unpin" else "Pin", palette.text) {
            val nextPinned = !item.pinned
            allItems = allItems.map { if (it.id == item.id) it.copy(pinned = nextPinned) else it }
            renderList()
            onConversationAction?.invoke(item, if (nextPinned) "pin" else "unpin", null)
        }
        addMenuItem("Mark as unread", palette.text) {
            localUnreadOverrides[item.id] = true
            renderList()
            onConversationAction?.invoke(item, "mark_unread", null)
        }
        addMenuItem("Fork", palette.text) { onConversationAction?.invoke(item, "fork", null) }
        addMenuItem("Archive", palette.text) {
            allItems = allItems.filterNot { it.id == item.id }
            renderList()
            onConversationAction?.invoke(item, "archive", null)
        }
        menu.addView(View(context).apply { setBackgroundColor(palette.divider) },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = context.shellDp(4)
                bottomMargin = context.shellDp(4)
            })
        addMenuItem("Delete", dangerColor) { showDeleteConfirmDialog(item, dangerColor) }

        wrap.measure(
            View.MeasureSpec.makeMeasureSpec(menuWidth + shadowPad * 2, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val popupW = wrap.measuredWidth
        val popupH = wrap.measuredHeight
        val contentH = popupH - shadowPad * 2

        val rowLoc = IntArray(2)
        row.getLocationOnScreen(rowLoc)
        val rowTop = rowLoc[1]
        val rowBottom = rowTop + row.height
        val frame = android.graphics.Rect()
        getWindowVisibleDisplayFrame(frame)
        val rootLoc = IntArray(2)
        rootView.getLocationOnScreen(rootLoc)
        val margin = context.shellDp(10)
        val gap = context.shellDp(4)
        val fromTop: Boolean
        val contentY: Int
        when {
            rowBottom + gap + contentH <= frame.bottom - margin -> {
                fromTop = true
                contentY = rowBottom + gap
            }
            rowTop - gap - contentH >= frame.top + margin -> {
                fromTop = false
                contentY = rowTop - gap - contentH
            }
            else -> {
                fromTop = true
                contentY = (frame.bottom - margin - contentH).coerceAtLeast(frame.top + margin)
            }
        }
        val contentX = (rowLoc[0] + context.shellDp(18))
            .coerceIn(frame.left + margin, (frame.right - margin - menuWidth).coerceAtLeast(frame.left + margin))

        popup = PopupWindow(wrap, popupW, popupH, true).apply {
            isOutsideTouchable = true
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setOnDismissListener {
                menuPopup = null
                val restore = menuRestoreOnDismiss
                menuRestoreOnDismiss = true
                if (restore && longPressPhase == LongPressPhase.MENU) releaseLift()
            }
        }
        menuPopup = popup
        menuRestoreOnDismiss = true
        wrap.alpha = 0f
        wrap.scaleX = 0.92f
        wrap.scaleY = 0.92f
        wrap.pivotX = popupW / 2f
        wrap.pivotY = if (fromTop) shadowPad.toFloat() else (popupH - shadowPad).toFloat()
        popup.showAtLocation(
            this,
            Gravity.TOP or Gravity.START,
            contentX - shadowPad - rootLoc[0],
            contentY - shadowPad - rootLoc[1]
        )
        wrap.animate().alpha(1f).scaleX(1f).scaleY(1f)
            .setDuration(120L).setInterpolator(DecelerateInterpolator(1.6f)).start()
    }

    /** One drag-reorder session: only translationY/scale/elevation/alpha are touched while moving. */
    private inner class DragSession(private val row: View, private val lift: RowLift) {
        private val rows = ArrayList<View>()
        private val dividers = ArrayList<View?>()
        private val snapshot: List<ConversationItem> = renderedItems.toList()
        private var a = -1
        private var h = FloatArray(0)
        private var origTop = FloatArray(0)
        private var d = 1f
        private var firstTop = 0f
        private var order = IntArray(0)
        private var slot = 0
        private var gMin = 0
        private var gMax = 0
        private var grab = 0f
        private var lastRawY = 0f
        private var dividerAlpha = FloatArray(0)
        private var settleAnimator: ValueAnimator? = null
        private var liftDone = false
        private var dragSettled = false
        private var driverIdle = false
        private var committed = false
        private val hysteresisPx = context.shellDp(7).toFloat()
        private val maxOverPx = context.shellDp(16).toFloat()
        private lateinit var driver: ReorderSpringDriver
        var valid = false
            private set

        init {
            for (i in 1 until listContainer.childCount) {
                val c = listContainer.getChildAt(i)
                if (c is ConversationDividerView) {
                    if (rows.isNotEmpty()) dividers[rows.size - 1] = c
                } else {
                    rows.add(c)
                    dividers.add(null)
                }
            }
            a = rows.indexOf(row)
            val n = rows.size
            if (a >= 0 && n == snapshot.size && n >= 2) {
                h = FloatArray(n) { rows[it].height.toFloat() }
                origTop = FloatArray(n) { rows[it].top.toFloat() }
                d = dividers.firstOrNull { it != null }?.height?.toFloat() ?: context.shellDp(1).toFloat()
                firstTop = origTop[0]
                order = IntArray(n) { it }
                slot = a
                val pinned = snapshot[a].pinned
                gMin = snapshot.indexOfFirst { it.pinned == pinned }.coerceAtLeast(0)
                gMax = snapshot.indexOfLast { it.pinned == pinned }.coerceAtLeast(gMin)
                dividerAlpha = FloatArray(n) { 1f }
                driver = ReorderSpringDriver(n) { k, v ->
                    rows[k].translationY = v
                    dividers[k]?.translationY = v
                }
                valid = true
            }
        }

        private fun listTop(): Float {
            val loc = IntArray(2)
            listContainer.getLocationOnScreen(loc)
            return loc[1].toFloat()
        }

        fun begin(rawY: Float) {
            lastRawY = rawY
            grab = (rawY - listTop()) - origTop[a]
            scrollView.requestDisallowInterceptTouchEvent(true)
            row.parent?.requestDisallowInterceptTouchEvent(true)
            driver.keepAlive = true
            driver.onTick = { dt -> autoScroll(dt) }
            driver.start()
            updateDividers()
            update(rawY)
        }

        fun update(rawY: Float) {
            lastRawY = rawY
            val raw = (rawY - listTop()) - grab
            val minTop = origTop[gMin]
            val maxTop = origTop[gMax] + h[gMax] - h[a]
            val clamped = raw.coerceIn(minTop, maxTop)
            val over = raw - clamped
            // Section boundary: light damping instead of hard stop.
            val shown = if (over == 0f) clamped
            else clamped + (if (over > 0f) 1f else -1f) * minOf(abs(over) * 0.25f, maxOverPx)
            val tr = shown - origTop[a]
            row.translationY = tr
            dividers[a]?.translationY = tr
            val newSlot = ReorderMath.reorder(
                order, slot, h, d, firstTop, clamped + h[a] / 2f, hysteresisPx, gMin, gMax
            )
            if (newSlot != slot) {
                slot = newSlot
                row.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                retarget()
            }
        }

        private fun retarget() {
            val tops = ReorderMath.slotTops(order, h, d, firstTop)
            for (s in order.indices) {
                val k = order[s]
                if (k == a) continue
                driver.setTarget(k, tops[s] - origTop[k])
            }
            updateDividers()
        }

        private fun updateDividers() {
            val hidden = HashSet<Int>()
            hidden.add(a)
            if (slot > 0) hidden.add(order[slot - 1])
            for (k in rows.indices) {
                val view = dividers[k] ?: continue
                val want = if (k in hidden) 0f else 1f
                if (dividerAlpha[k] != want) {
                    dividerAlpha[k] = want
                    view.animate().cancel()
                    view.animate().alpha(want).setDuration(110L).start()
                }
            }
        }

        private fun autoScroll(dt: Float) {
            val loc = IntArray(2)
            scrollView.getLocationOnScreen(loc)
            val top = loc[1].toFloat()
            val bottom = top + scrollView.height
            val zone = context.shellDp(72).toFloat()
            val y = lastRawY
            val factor = when {
                y < top + zone -> -((top + zone - y) / zone).coerceIn(0f, 1.3f)
                y > bottom - zone -> ((y - (bottom - zone)) / zone).coerceIn(0f, 1.3f)
                else -> 0f
            }
            if (factor == 0f) return
            val before = scrollView.scrollY
            scrollView.scrollBy(0, (factor * context.shellDp(520) * dt).toInt())
            if (scrollView.scrollY != before) update(lastRawY)
        }

        fun cancel() {
            for (i in order.indices) order[i] = i
            slot = a
            retarget()
            drop()
        }

        /** Settles the dragged card into the empty slot (150ms strong ease-out) and commits afterwards. */
        fun drop() {
            if (longPressPhase == LongPressPhase.SETTLING) return
            longPressPhase = LongPressPhase.SETTLING
            val tops = ReorderMath.slotTops(order, h, d, firstTop)
            val finalTr = tops[slot] - origTop[a]
            for (k in rows.indices) {
                val v = dividers[k] ?: continue
                if (dividerAlpha[k] != 1f) {
                    dividerAlpha[k] = 1f
                    v.animate().cancel()
                    v.animate().alpha(1f).setDuration(150L).start()
                }
            }
            val from = row.translationY
            settleAnimator = ValueAnimator.ofFloat(from, finalTr).apply {
                duration = 150L
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener {
                    val v = it.animatedValue as Float
                    row.translationY = v
                    dividers[a]?.translationY = v
                }
                addListener(object : android.animation.AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: android.animation.Animator) {
                        dragSettled = true
                        tryCommit()
                    }
                })
                start()
            }
            lift.settle {
                liftDone = true
                tryCommit()
            }
            driver.keepAlive = false
            driver.onTick = null
            driver.onIdle = {
                driverIdle = true
                tryCommit()
            }
            driver.start()
        }

        private fun tryCommit() {
            if (committed || !liftDone || !dragSettled || !driverIdle) return
            committed = true
            driver.stop()
            settleAnimator?.cancel()
            for (k in rows.indices) {
                rows[k].translationY = 0f
                dividers[k]?.let {
                    it.animate().cancel()
                    it.translationY = 0f
                    it.alpha = 1f
                }
            }
            val changed = !order.indices.all { order[it] == it }
            if (changed) {
                renderedItems = order.map { snapshot[it] }.toMutableList()
                persistVisibleOrder()
                bindRowsAndDividers(renderedItems)
            }
            liftedRow = null
            dragSession = null
            longPressPhase = LongPressPhase.IDLE
            scrollView.requestDisallowInterceptTouchEvent(false)
            flushPendingRender()
        }

        fun forceReset() {
            committed = true
            driver.stop()
            settleAnimator?.cancel()
            for (k in rows.indices) {
                rows[k].translationY = 0f
                dividers[k]?.let {
                    it.animate().cancel()
                    it.translationY = 0f
                    it.alpha = 1f
                }
            }
            lift.restoreNow()
        }
    }

    /** Persists the new order of the visible rows while keeping hidden (filtered) rows where they were. */
    private fun persistVisibleOrder() {
        val full = orderedItems().map { it.id }
        val visible = renderedItems.map { it.id }
        val visibleSet = visible.toHashSet()
        var cursor = 0
        saveCustomOrder(full.map { if (it in visibleSet) visible[cursor++] else it })
    }

    private fun showRenameDialog(item: ConversationItem) {
        ShellDialog.showInput(
            context = context,
            palette = palette,
            title = "Rename conversation",
            initialText = item.title,
            hint = "Conversation title",
            positiveLabel = "Rename"
        ) { raw ->
            val newTitle = raw.trim()
            if (newTitle.isNotEmpty() && newTitle != item.title) {
                allItems = allItems.map { if (it.id == item.id) it.copy(title = newTitle) else it }
                renderList()
                onConversationAction?.invoke(item, "rename", newTitle)
            }
        }
    }

    private fun showDeleteConfirmDialog(item: ConversationItem, @Suppress("UNUSED_PARAMETER") dangerColor: Int) {
        ShellDialog.showConfirm(
            context = context,
            palette = palette,
            title = "Delete conversation?",
            message = "\"${item.title}\" will be permanently deleted.",
            positiveLabel = "Delete",
            negativeLabel = "Cancel",
            isDestructive = true
        ) {
            allItems = allItems.filterNot { it.id == item.id }
            renderList()
            onConversationAction?.invoke(item, "delete", null)
        }
    }

    fun applyPalette() {
        val pageBg = if (palette.dark) palette.background else Color.WHITE
        setBackgroundColor(pageBg)
        deviceFilterPill.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(18).toFloat())
        deviceFilterText.setTextColor(palette.text)
        deviceIcon.setColorFilter(palette.text)
        profileAvatarCircle.background = shellOvalBg(palette.accent)
        profileAvatarInitial.setTextColor(palette.onAccent)
        setProfileMembership(profileSignedIn, profileGoogleMember)
        searchBox.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(24).toFloat())
        searchIcon.setColorFilter(palette.textSecondary)
        searchInput.setHintTextColor(palette.textSecondary)
        searchInput.setTextColor(palette.text)
        clearButton.setColorFilter(palette.textSecondary)
        terminalIconButton.background = shellOvalBg(palette.surfaceAlt)
        terminalIcon.setColorFilter(palette.textSecondary)
        emptyTitle.setTextColor(palette.textSecondary)
        emptySubtitle.setTextColor(palette.textSecondary)
        val auraColors = if (palette.dark) {
            intArrayOf(0x5838A8F0, 0x2638A8F0, 0x0038A8F0)
        } else {
            intArrayOf(0x9494DEFF.toInt(), 0x4AB6EAFF, 0x00D4F4FF)
        }
        pullAuraView.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            auraColors
        )
        fab.background = shellOvalBg(palette.accent)
        bottomFadeMask.maskColor = pageBg
        for (i in 1 until listContainer.childCount) {
            (listContainer.getChildAt(i) as? ConversationDividerView)?.lineColor = palette.divider
        }
        rowCache.clear()
        renderList()
    }

    override fun onDetachedFromWindow() {
        menuRestoreOnDismiss = false
        menuPopup?.dismiss()
        menuPopup = null
        dragSession?.forceReset()
        dragSession = null
        liftedRow?.restoreNow()
        liftedRow = null
        longPressPhase = LongPressPhase.IDLE
        for (cleanup in pendingGestureCleanups) cleanup()
        pendingGestureCleanups.clear()
        super.onDetachedFromWindow()
    }
}

private class FadeMaskView(context: Context) : View(context) {
    var maskColor: Int = Color.WHITE
        set(value) {
            field = value
            invalidate()
        }
    var fadeHeightPx: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return
        val r = Color.red(maskColor)
        val g = Color.green(maskColor)
        val b = Color.blue(maskColor)
        val fadeEnd = fadeHeightPx.coerceIn(1f, height.toFloat())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            shader = LinearGradient(
                0f, 0f, 0f, fadeEnd,
                intArrayOf(
                    Color.argb(0x00, r, g, b),
                    Color.argb(0x2E, r, g, b),
                    Color.argb(0x80, r, g, b),
                    Color.argb(0xBF, r, g, b),
                    Color.argb(0xE6, r, g, b)
                ),
                floatArrayOf(0f, 0.25f, 0.55f, 0.8f, 1f),
                Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, width.toFloat(), fadeEnd, paint)
        if (fadeEnd < height) {
            canvas.drawRect(
                0f, fadeEnd, width.toFloat(), height.toFloat(),
                Paint().apply { color = Color.argb(0xE6, r, g, b) }
            )
        }
    }
}
