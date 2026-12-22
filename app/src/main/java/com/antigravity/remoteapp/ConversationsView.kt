package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.exp
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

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
        val unread: Boolean = false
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

    private val searchBox = LinearLayout(context)
    private val searchInput = EditText(context)
    private val clearButton = ImageView(context)
    private val terminalButton = LinearLayout(context)
    private val terminalIcon = ImageView(context)
    private val terminalLabel = TextView(context)
    private val terminalChevron = ImageView(context)
    private val scrollView = ScrollView(context)
    private val listContainer = LinearLayout(context)
    private val emptyContainer = LinearLayout(context)
    private val emptyTitle = TextView(context)
    private val emptySubtitle = TextView(context)
    private val fab = LinearLayout(context)
    private val fabIcon = ImageView(context)
    private val fabLabel = TextView(context)

    private var allItems: List<ConversationItem> = emptyList()
    private var renderedItems: MutableList<ConversationItem> = ArrayList()
    private var customOrder: MutableList<String> = loadCustomOrder()
    private val localUnreadOverrides: MutableMap<String, Boolean> = HashMap()
    private var query: String = ""
    private var loading: Boolean = false
    private var loadMorePending: Boolean = false
    private var pullStartY: Float = -1f
    private var pullDistance: Float = 0f
    private var pullingUp: Boolean = false
    private val pullAuraView = View(context).apply {
        visibility = View.GONE
        alpha = 0f
    }
    private val pullSpinner = ProgressBar(context).apply {
        isIndeterminate = true
        visibility = View.GONE
        alpha = 0f
    }
    private val resetLoadMoreRunnable = Runnable {
        finishLoadMoreAnimation()
    }

    init {
        setBackgroundColor(palette.background)

        val searchOuter = FrameLayout(context).apply {
            setPadding(context.shellDp(16), context.shellDp(10), context.shellDp(16), context.shellDp(6))
        }
        searchBox.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(48))
            background = shellRoundedBg(palette.surfaceAlt, context.shellDp(24).toFloat())
        }
        val searchIcon = context.shellIcon(R.drawable.ic_search, palette.textSecondary, 21).apply {
            layoutParams = LinearLayout.LayoutParams(context.shellDp(21), context.shellDp(21)).apply {
                marginStart = context.shellDp(15)
            }
        }
        searchInput.apply {
            hint = context.getString(R.string.conversations_search_hint)
            setHintTextColor(palette.textSecondary)
            setTextColor(palette.text)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
            background = null
            isSingleLine = true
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
        searchOuter.addView(searchBox)

        // Terminal quick-entry button directly below the search bar.
        val terminalOuter = FrameLayout(context).apply {
            setPadding(context.shellDp(16), context.shellDp(4), context.shellDp(16), context.shellDp(6))
        }
        terminalButton.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.nav_terminal)
            setPadding(context.shellDp(16), context.shellDp(12), context.shellDp(14), context.shellDp(12))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setOnClickListener { onTerminalRequested?.invoke() }
        }
        terminalIcon.apply {
            setImageResource(R.drawable.ic_nav_terminal)
            layoutParams = LinearLayout.LayoutParams(context.shellDp(20), context.shellDp(20)).apply {
                marginEnd = context.shellDp(12)
            }
        }
        terminalLabel.apply {
            text = context.getString(R.string.nav_terminal)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14.5f)
            typeface = ShellFonts.medium(context)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            includeFontPadding = false
        }
        terminalChevron.apply {
            setImageResource(R.drawable.ic_chevron_right)
            layoutParams = LinearLayout.LayoutParams(context.shellDp(20), context.shellDp(20))
        }
        terminalButton.addView(terminalIcon)
        terminalButton.addView(terminalLabel)
        terminalButton.addView(terminalChevron)
        terminalOuter.addView(terminalButton)

        scrollView.apply {
            isFillViewport = true
            clipToPadding = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        listContainer.apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(4), 0, context.shellDp(12))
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
                            pullingUp = true
                            val damped = (maxPullPx * (1f - exp((-dy / (maxPullPx * 2.1f)).toDouble()).toFloat()))
                                .coerceIn(0f, maxPullPx)
                            pullDistance = damped
                            listContainer.animate().cancel()
                            listContainer.translationY = -damped
                            val progress = (damped / triggerPullPx).coerceIn(0f, 1f)
                            updatePullAura(damped, progress)
                            pullSpinner.visibility = View.VISIBLE
                            pullSpinner.alpha = progress
                            val scale = 0.72f + 0.28f * progress
                            pullSpinner.scaleX = scale
                            pullSpinner.scaleY = scale
                            true
                        } else if (pullingUp) {
                            pullingUp = false
                            pullDistance = 0f
                            listContainer.translationY = if (loadMorePending) -loadingHoldPx else 0f
                            if (!loadMorePending) {
                                pullSpinner.alpha = 0f
                                pullSpinner.visibility = View.GONE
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
                            pullSpinner.visibility = View.VISIBLE
                            pullSpinner.alpha = 1f
                            pullSpinner.scaleX = 1f
                            pullSpinner.scaleY = 1f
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
            pullSpinner,
            LayoutParams(context.shellDp(28), context.shellDp(28), Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = context.shellDp(12)
            }
        )
        scrollHost.addView(
            scrollView,
            LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // Extended New chat FAB (Google-style pill) anchored bottom-end above the nav bar.
        fab.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            contentDescription = context.getString(R.string.conversations_new_chat)
            elevation = context.shellDp(4).toFloat()
            setPadding(context.shellDp(18), 0, context.shellDp(20), 0)
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                context.shellDp(52),
                Gravity.BOTTOM or Gravity.END
            ).apply {
                bottomMargin = context.shellDp(18)
                marginEnd = context.shellDp(16)
            }
            setOnClickListener { onNewChatRequested?.invoke() }
        }
        fabIcon.layoutParams = LinearLayout.LayoutParams(context.shellDp(20), context.shellDp(20))
        fabLabel.apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ShellFonts.medium(context)
            setPadding(context.shellDp(8), 0, 0, 0)
        }
        fab.addView(fabIcon)
        fab.addView(fabLabel)

        val mainColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        mainColumn.addView(searchOuter, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        mainColumn.addView(terminalOuter, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))
        mainColumn.addView(scrollHost, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))
        addView(mainColumn)
        addView(fab)

        applyPalette()
        renderList()
    }

    fun setLoading(isLoading: Boolean) {
        loading = isLoading
        renderList()
    }

    fun setConversationsJson(json: String?) {
        val parsed = parseConversations(json)
        if (loadMorePending) {
            finishLoadMoreAnimation()
        }
        if (parsed.isNotEmpty()) {
            allItems = parsed
            renderList()
        }
    }

    private fun requestLoadMore() {
        if (loadMorePending) return
        loadMorePending = true
        pullSpinner.indeterminateTintList = ColorStateList.valueOf(palette.accent)
        pullSpinner.visibility = View.VISIBLE
        pullSpinner.alpha = 1f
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
        pullSpinner.animate()
            .alpha(0f)
            .setDuration(180L)
            .withEndAction {
                if (!loadMorePending && !pullingUp) {
                    pullSpinner.visibility = View.GONE
                }
            }
            .start()
    }

    fun setConversations(items: List<ConversationItem>) {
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
                result.add(
                    ConversationItem(
                        id = id.ifEmpty { url },
                        title = title.take(240),
                        preview = preview.take(240),
                        url = url,
                        pinned = obj.optBoolean("pinned", false),
                        updatedAt = obj.optLong("updatedAt", 0L),
                        timeText = obj.optString("timeText", "").trim().take(40),
                        unread = obj.optBoolean("unread", false)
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
        // Keep empty placeholder as first child; remove previously rendered rows.
        while (listContainer.childCount > 1) {
            listContainer.removeViewAt(1)
        }
        val normalized = query.lowercase(Locale.ROOT)
        val source = orderedItems()
        val filtered = if (normalized.isEmpty()) source else source.filter { item ->
            item.title.lowercase(Locale.ROOT).contains(normalized) ||
                item.preview.lowercase(Locale.ROOT).contains(normalized) ||
                item.id.lowercase(Locale.ROOT).contains(normalized)
        }
        renderedItems = filtered.toMutableList()
        if (filtered.isEmpty()) {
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
        for (item in filtered) {
            listContainer.addView(buildRow(item))
        }
    }

    private fun buildRow(item: ConversationItem): View {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.shellDp(64)
            setPadding(context.shellDp(8), context.shellDp(10), context.shellDp(18), context.shellDp(10))
            isClickable = true
            isFocusable = true
            isLongClickable = true
            background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
            setOnClickListener {
                if (item.unread) {
                    localUnreadOverrides[item.id] = false
                    renderList()
                }
                onConversationSelected?.invoke(item)
            }
            setOnLongClickListener {
                showConversationMenu(item)
                true
            }
        }

        // Left vertical drag-reorder handle: long-press and drag up/down to reorder.
        val handle = ImageView(context).apply {
            setImageResource(R.drawable.ic_drag_handle)
            setColorFilter(palette.textSecondary)
            alpha = 0.48f
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = "Long press to reorder"
            setPadding(context.shellDp(4), context.shellDp(10), context.shellDp(6), context.shellDp(10))
            layoutParams = LinearLayout.LayoutParams(context.shellDp(30), context.shellDp(44)).apply {
                marginEnd = context.shellDp(4)
            }
        }
        attachDragReorder(handle, row, item)
        row.addView(handle)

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
            typeface = ShellFonts.medium(context)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleRow.addView(titleView)
        if (item.unread) {
            val dotColor = if (palette.dark) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8")
            val unreadDot = View(context).apply {
                background = shellOvalBg(dotColor)
                contentDescription = "Unread"
                layoutParams = LinearLayout.LayoutParams(context.shellDp(8), context.shellDp(8)).apply {
                    marginStart = context.shellDp(8)
                    marginEnd = context.shellDp(6)
                }
            }
            titleRow.addView(unreadDot)
        }
        textColumn.addView(titleRow)
        val secondaryText = item.preview.ifBlank { item.timeText }
        if (secondaryText.isNotBlank()) {
            val sub = TextView(context).apply {
                text = secondaryText
                setTextColor(palette.textSecondary)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f)
                typeface = ShellFonts.regular(context)
                maxLines = 1
                isSingleLine = true
                ellipsize = android.text.TextUtils.TruncateAt.END
                includeFontPadding = false
                setPadding(0, context.shellDp(3), 0, 0)
            }
            textColumn.addView(sub)
        }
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

    private fun attachDragReorder(handle: View, row: View, item: ConversationItem) {
        var dragging = false
        var downRawY = 0f
        var dragStartRawY = 0f
        var startItemIdx = -1
        var targetItemIdx = -1
        var rowStepHeight = 0f
        var groupMinIdx = 0
        var groupMaxIdx = 0
        var longPressRunnable: Runnable? = null

        fun updatePartingAnimations(newTargetIdx: Int) {
            if (newTargetIdx == targetItemIdx) return
            targetItemIdx = newTargetIdx
            handle.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            for (idx in groupMinIdx..groupMaxIdx) {
                if (idx == startItemIdx) continue
                val child = listContainer.getChildAt(idx + 1) ?: continue
                val shift = when {
                    startItemIdx < targetItemIdx && idx in (startItemIdx + 1)..targetItemIdx -> -rowStepHeight
                    startItemIdx > targetItemIdx && idx in targetItemIdx until startItemIdx -> rowStepHeight
                    else -> 0f
                }
                child.animate()
                    .translationY(shift)
                    .setDuration(150L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
        }

        handle.setOnTouchListener { _, ev ->
            if (query.isNotEmpty()) return@setOnTouchListener false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downRawY = ev.rawY
                    val r = Runnable {
                        val childIdx = listContainer.indexOfChild(row)
                        if (childIdx <= 0) return@Runnable
                        startItemIdx = childIdx - 1
                        targetItemIdx = startItemIdx
                        rowStepHeight = (row.height.takeIf { it > 0 } ?: context.shellDp(64)).toFloat()
                        groupMinIdx = renderedItems.indexOfFirst { it.pinned == item.pinned }.coerceAtLeast(0)
                        groupMaxIdx = renderedItems.indexOfLast { it.pinned == item.pinned }.coerceAtLeast(startItemIdx)
                        dragging = true
                        dragStartRawY = ev.rawY
                        handle.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        scrollView.requestDisallowInterceptTouchEvent(true)
                        row.z = context.shellDp(12).toFloat()
                        row.elevation = context.shellDp(10).toFloat()
                        row.animate().scaleX(1.025f).scaleY(1.025f).alpha(0.95f).setDuration(120L).start()
                        row.background = shellRoundedBg(
                            if (palette.dark) Color.parseColor("#24262A") else Color.parseColor("#FAFCFF"),
                            context.shellDp(16).toFloat()
                        )
                    }
                    longPressRunnable = r
                    handle.postDelayed(r, 200L)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!dragging) {
                        if (kotlin.math.abs(ev.rawY - downRawY) > context.shellDp(10)) {
                            longPressRunnable?.let { handle.removeCallbacks(it) }
                            longPressRunnable = null
                            return@setOnTouchListener false
                        }
                        return@setOnTouchListener true
                    }
                    val totalDy = ev.rawY - dragStartRawY
                    row.translationY = totalDy
                    val deltaSlots = kotlin.math.round(totalDy / rowStepHeight).toInt()
                    val desiredIdx = (startItemIdx + deltaSlots).coerceIn(groupMinIdx, groupMaxIdx)
                    updatePartingAnimations(desiredIdx)
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    longPressRunnable?.let { handle.removeCallbacks(it) }
                    longPressRunnable = null
                    if (dragging) {
                        dragging = false
                        scrollView.requestDisallowInterceptTouchEvent(false)
                        val commit = ev.actionMasked == MotionEvent.ACTION_UP &&
                            startItemIdx >= 0 && targetItemIdx >= 0 && startItemIdx != targetItemIdx
                        val dropDy = if (commit) (targetItemIdx - startItemIdx) * rowStepHeight else 0f
                        val finalStart = startItemIdx
                        val finalTarget = targetItemIdx
                        row.animate()
                            .translationY(dropDy)
                            .scaleX(1f)
                            .scaleY(1f)
                            .alpha(1f)
                            .setDuration(175L)
                            .setInterpolator(DecelerateInterpolator(1.4f))
                            .withEndAction {
                                for (i in 1 until listContainer.childCount) {
                                    val c = listContainer.getChildAt(i)
                                    c.animate().cancel()
                                    c.translationY = 0f
                                }
                                row.z = 0f
                                row.elevation = 0f
                                row.background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                                if (commit && finalStart < renderedItems.size && finalTarget < renderedItems.size) {
                                    val moved = renderedItems.removeAt(finalStart)
                                    renderedItems.add(finalTarget, moved)
                                    saveCustomOrder(renderedItems.map { it.id })
                                    renderList()
                                }
                            }
                            .start()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun showConversationMenu(item: ConversationItem) {
        val dialogBg = if (palette.dark) Color.parseColor("#282A2C") else Color.WHITE
        val dangerColor = if (palette.dark) Color.parseColor("#F28B82") else Color.parseColor("#D93025")
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, context.shellDp(12), 0, context.shellDp(10))
            background = shellRoundedBg(dialogBg, context.shellDp(20).toFloat())
        }
        val header = TextView(context).apply {
            text = item.title
            setTextColor(palette.textSecondary)
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = ShellFonts.medium(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(context.shellDp(22), context.shellDp(4), context.shellDp(22), context.shellDp(10))
        }
        container.addView(header)

        var dialog: AlertDialog? = null

        fun addMenuItem(label: String, textColor: Int, onTap: () -> Unit) {
            val row = TextView(context).apply {
                text = label
                setTextColor(textColor)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = ShellFonts.regular(context)
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.shellDp(48)
                setPadding(context.shellDp(22), context.shellDp(12), context.shellDp(22), context.shellDp(12))
                isClickable = true
                isFocusable = true
                background = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                setOnClickListener {
                    dialog?.dismiss()
                    onTap()
                }
            }
            container.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        // Exact order: Rename -> Pin/Unpin -> Mark as unread -> Fork -> Archive -> Delete (red)
        addMenuItem("Rename", palette.text) {
            showRenameDialog(item)
        }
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
        addMenuItem("Fork", palette.text) {
            onConversationAction?.invoke(item, "fork", null)
        }
        addMenuItem("Archive", palette.text) {
            allItems = allItems.filterNot { it.id == item.id }
            renderList()
            onConversationAction?.invoke(item, "archive", null)
        }
        val divider = View(context).apply {
            setBackgroundColor(palette.divider)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1).apply {
                topMargin = context.shellDp(4)
                bottomMargin = context.shellDp(4)
            }
        }
        container.addView(divider)
        addMenuItem("Delete", dangerColor) {
            showDeleteConfirmDialog(item, dangerColor)
        }

        dialog = AlertDialog.Builder(context)
            .setView(container)
            .create()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            setDimAmount(0.45f)
        }
        dialog.show()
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
        searchBox.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(24).toFloat())
        searchInput.setHintTextColor(palette.textSecondary)
        searchInput.setTextColor(palette.text)
        clearButton.setColorFilter(palette.textSecondary)
        terminalButton.background = shellRippleBg(
            if (palette.dark) Color.parseColor("#212630") else Color.parseColor("#EEF4FF"),
            context.shellDp(16).toFloat(),
            palette.ripple
        )
        terminalIcon.setColorFilter(if (palette.dark) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8"))
        terminalLabel.setTextColor(palette.text)
        terminalChevron.setColorFilter(if (palette.dark) Color.parseColor("#8AB4F8") else Color.parseColor("#1A73E8"))
        emptyTitle.setTextColor(palette.textSecondary)
        emptySubtitle.setTextColor(palette.textSecondary)
        pullSpinner.indeterminateTintList = ColorStateList.valueOf(Color.parseColor("#1A73E8"))
        val auraColors = if (palette.dark) {
            intArrayOf(0x5838A8F0, 0x2638A8F0, 0x0038A8F0)
        } else {
            intArrayOf(0x9494DEFF.toInt(), 0x4AB6EAFF, 0x00D4F4FF)
        }
        pullAuraView.background = android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            auraColors
        )
        val vibrantFabBg = if (palette.dark) Color.parseColor("#4C8DF6") else Color.parseColor("#1A73E8")
        fab.background = shellRoundedBg(vibrantFabBg, context.shellDp(18).toFloat())
        fabIcon.setImageResource(R.drawable.ic_nav_chat)
        fabIcon.setColorFilter(Color.WHITE)
        fabLabel.setTextColor(Color.WHITE)
        fabLabel.text = context.getString(R.string.conversations_new_chat)
        renderList()
    }
}
