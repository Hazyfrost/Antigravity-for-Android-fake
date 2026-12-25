package com.antigravity.remoteapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.util.TypedValue
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private val PLACEHOLDER_NOISE_REGEX = Regex(
    """(?i)^(?:Ask anything(?:\s*(?:\.{2,}|…)\s*|\s*[,;:.!?]\s*.*)?|What is thy will, my Queen\?|Message Antigravity|Type a message|输入消息|有什么可以帮您)$"""
)

/** True when [text] is a known UI placeholder rather than user-authored composer content. */
fun isPlaceholderNoise(text: String?, lastPlaceholder: String?): Boolean {
    val trimmed = text?.trim().orEmpty()
    if (trimmed.isEmpty()) return false
    val last = lastPlaceholder?.trim().orEmpty()
    if (last.isNotEmpty() && trimmed.equals(last, ignoreCase = true)) return true
    return PLACEHOLDER_NOISE_REGEX.matches(trimmed)
}

/**
 * Faithful native clone of the official Antigravity conversation page.
 *
 * Mounted inside webContainer above the (headless, non-drawing) WebView, below the existing
 * native top bar. It renders user bubbles, assistant markdown, hierarchical work trees, changed
 * files cards and the official composer layout with working send/stop/edit/revert controls.
 */
class ConversationOverlayView(context: Context) : LinearLayout(context) {

    interface Listener {
        fun onSendMessage(id: String, text: String)
        fun onSendMessageWithTokens(requestId: String, text: String, tokensJson: String) { onSendMessage(requestId, text) }
        fun onEditMessage(id: String, userOrdinal: Int, text: String)
        fun onStopGeneration()
        fun onAddContext()
        fun onVoiceInput()
        fun onReviewRequested(index: Int)
        fun onRevertMessage(userOrdinal: Int, text: String)
        fun onLoadOlder()
        fun onMachineSelected(id: String, label: String)
        fun onProjectSelected(id: String, label: String)
        fun onBranchSelected(branch: String)
        fun onSshHostSelected(id: String, label: String)
        fun onNewProject()
        fun onCloneFromRemote()
        fun onWorkInNewWorktree()
        fun onOpenProjectSettings(id: String, label: String)
        fun onOpenFile(uri: String, name: String, added: Int, removed: Int, cwd: String)
        fun onEnqueueMessage(requestId: String, text: String) {}
        fun onInterruptQueued(id: String) {}
        fun onRemoveQueued(id: String) {}
        fun onClearAttachments() {}
    }

    interface MaskActionListener {
        fun onMaskRetry()
        fun onMaskResetConnection()
        fun onMaskBackToList()
    }

    var maskActionListener: MaskActionListener? = null
    var onSwipeLeftSidePanel: (() -> Unit)? = null
    private var swipeStartX = 0f
    private var swipeStartY = 0f
    private var swipeTracking = false
    var listener: Listener? = null

    private data class Option(
        val id: String,
        val label: String,
        val subtitle: String = "",
        val kind: String = "machine"
    )

    private class PillHolder(
        val pill: LinearLayout,
        val icon: ImageView,
        val label: TextView
    )

    private val scrollHost: FrameLayout
    private val pullScroll: PullAtTopScrollView
    private val pullRing: PullLoadRingView
    private val messagesContainer: LinearLayout
    private val composerDock: LinearLayout
    private val queueCard: QueuedMessagesCardView
    private val composerBacking: LinearLayout
    private val selectorRow: LinearLayout
    private val machinePill: PillHolder
    private val projectPill: PillHolder
    private val branchPill: PillHolder
    private val composerStage: FrameLayout
    private val composerGlow: ComposerGlowView
    private val composerCard: LinearLayout
    private val topEdgeShadow: TopEdgeShadowView
    private val editingBanner: LinearLayout
    private val editingBannerText: TextView
    private val attachmentRow: LinearLayout
    private val attachmentText: TextView
    private val editor: EditText
    private val contextPill: LinearLayout
    private val ringView: ContextRingView
    private val contextText: TextView
    private val sendBtn: ComposerActionButton
    private val rainbowPaint = Paint(Paint.ANTI_ALIAS_FLAG)

    private var menuDialogRef: android.app.AlertDialog? = null

    private var expectedMode = "newchat"
    private var expectedConversationId = ""
    private var preparedAt = 0L
    private var lastSnapshotRaw = ""
    private var lastLiveSnapshotRaw = ""
    private var lastNonBlankPlaceholder = DEFAULT_PLACEHOLDER
    private var userFirstName = ""
    private var working = false
    private var sending = false
    private var pendingSendId: String? = null
    private var pendingSendText = ""
    private var pendingSendTokens = "[]"
    private var pendingEditId: String? = null
    private var pendingEditOrdinal = -1
    private var lastSendOkAt = 0L
    private var lastMessageCount = -1
    private var lastTurnCount = 0
    private var lastTailSignature = ""
    private var lastHeadSignature = ""
    private var currentConversationKey = ""
    private var welcomeGreeting: TextView? = null
    private var sendSeq = 0
    private var queuedItems: List<QueuedMessage> = emptyList()
    private val drafts = HashMap<String, String>()
    private val workExpandState = WorkExpandState()

    private var lastSnapshotObj: JSONObject? = null
    private var visibleLimit = 3
    private var loadingOlder = false
    private var olderChainActive = false
    private var olderCatchupInFlight = false
    private var olderCatchupBaseRawCount = 0
    private var noMoreOlder = false
    private var pullOffset = 0f
    private var bottomInsetPx = 0
    private var revealRunning = false
    private var revealRunnable: Runnable? = null
    private var pendingLiveSnapshot: String? = null
    private var webMessageMode = false
    private var nativeCacheVisible = false

    /**
     * True while a cached snapshot is shown and the live page loads behind it. In this mode the
     * full-screen loading mask is never shown for normal loading/retry phases.
     */
    var silentLoading = false
        private set

    fun beginSilentLoading() {
        silentLoading = true
        if (webLoadingMask.visibility == View.VISIBLE) resetWebLoadingMask()
    }

    fun endSilentLoading() {
        silentLoading = false
    }

    /** Live page is ready: leave silent mode and cross-fade the cached copy away. */
    fun onLivePageReady() {
        silentLoading = false
        if (webMessageMode && nativeCacheVisible) hideNativeCacheOverlay(animated = true)
    }

    fun hasNativeCacheVisible(): Boolean = nativeCacheVisible
    private var nativeNewChatVisible = false
    private var attachedCount = 0
    private var attachedLabel = ""
    private val webLoadingMask: FrameLayout
    private val webLoadingWhite: View
    private val webLoadingGlow: LoadingGlowView
    private val webLoadingContent: LinearLayout
    private val webLoadingIcon: ImageView
    private val webLoadingWelcomeContent: LinearLayout
    private val webLoadingWelcomeGreeting: TextView
    private val webLoadingStatusText: TextView
    private val webLoadingActions: LinearLayout
    private val webLoadingRetryBtn: TextView
    private val webLoadingResetBtn: TextView
    private val webLoadingBackBtn: TextView
    private var webLoadingWelcomeMode = false
    private var webLoadingIdleAnimator: ValueAnimator? = null
    private var webLoadingShown = false
    private var webLoadingHiding = false
    private val newChatWelcomeOverlay: LinearLayout
    private val newChatWelcomeGreeting: TextView

    private var editingOrdinal = -1
    private var editingOriginalText = ""

    private var permissionPreset = "Turbo"
    private var localDeviceName = ""
    private var suggestions: ComposerSuggestionController? = null
    private var selectedMachineId = "remote"
    private var selectedMachineLabel = "Remote"
    private var selectedMachineKind = "remote"
    private var selectedProjectId = ""
    private var selectedProjectLabel = "Select project"
    private var selectedBranch = "main"
    private var userPickedMachine = false
    private var userPickedProject = false
    private var userPickedBranch = false
    private var branchLockMain = true
    private val machineOptions = ArrayList<Option>()
    private val sshOptions = ArrayList<Option>()
    private val projectOptions = ArrayList<Option>()
    private val branchOptions = ArrayList<String>()

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun dp(v: Float): Int = ConvStyle.dp(context, v)
    private fun px(v: Float): Float = ConvStyle.px(context, v)

    // Always consume touches so events never fall through to hidden list/WebView layers.
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        // While the live page is still loading silently, let the user scroll the cached copy
        // instead of revealing a not-yet-ready WebView.
        if (nativeCacheVisible && !silentLoading && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            hideNativeCacheOverlay(animated = false)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                swipeStartX = ev.rawX
                swipeStartY = ev.rawY
                swipeTracking = height > 0 && ev.rawY < height - dp(170f)
            }
            MotionEvent.ACTION_UP -> {
                if (swipeTracking) {
                    val dx = ev.rawX - swipeStartX
                    val dy = ev.rawY - swipeStartY
                    if (dx < -dp(76f) && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) {
                        swipeTracking = false
                        onSwipeLeftSidePanel?.invoke()
                    }
                }
                swipeTracking = false
            }
            MotionEvent.ACTION_CANCEL -> swipeTracking = false
        }
        super.dispatchTouchEvent(ev)
        return true
    }

    /** Pastel animated rainbow bloom at the very top while the agent is running. */
    override fun dispatchDraw(canvas: Canvas) {
        if (working && width > 0 && height > 0) {
            drawRunningRainbow(canvas)
            if (isAttachedToWindow) postInvalidateOnAnimation()
        }
        super.dispatchDraw(canvas)
    }

    private fun drawRunningRainbow(canvas: Canvas) {
        val bandH = dp(124f).toFloat().coerceAtMost(height * 0.27f)
        if (bandH <= 1f) return
        val phase = ((SystemClock.uptimeMillis() % 5600L) / 5600f) * 360f
        val stops = 8
        val colors = IntArray(stops + 1)
        val positions = FloatArray(stops + 1)
        for (i in 0..stops) {
            val hue = (phase + i * (360f / stops)) % 360f
            val rgb = Color.HSVToColor(floatArrayOf(hue, 0.34f, 1f))
            val edge = if (i == 0 || i == stops) 0f else 1f
            colors[i] = Color.argb((0.86f * edge * 255f).toInt(), Color.red(rgb), Color.green(rgb), Color.blue(rgb))
            positions[i] = i / stops.toFloat()
        }
        rainbowPaint.shader = LinearGradient(
            0f, 0f, width.toFloat(), 0f, colors, positions, Shader.TileMode.CLAMP
        )
        val bands = 24
        val step = bandH / bands
        for (b in 0 until bands) {
            val f = 1f - (b + 0.65f) / bands
            val alpha = (f * f * 0.52f * 255f).toInt().coerceIn(0, 255)
            rainbowPaint.alpha = alpha
            canvas.drawRect(0f, b * step, width.toFloat(), (b + 1) * step + 0.8f, rainbowPaint)
        }
        rainbowPaint.alpha = 255
        rainbowPaint.shader = null
    }

    init {
        orientation = VERTICAL
        setBackgroundColor(ConvStyle.WHITE)
        // Consume touches that miss interactive children so hidden list/WebView layers never receive them.
        isClickable = true
        clipToPadding = false
        clipChildren = false
        setPadding(0, dp(72f), 0, 0)
        layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        resetSelectorDefaults()
        branchOptions.add("main")
        projectOptions.clear()
        machineOptions.clear()
        machineOptions.add(Option("remote", "Remote", "Runs in a cloud environment", "remote"))
        machineOptions.add(Option("this", "This Computer", "Runs on this machine", "this"))

        messagesContainer = LinearLayout(context).apply {
            orientation = VERTICAL
            isFocusable = false
            isFocusableInTouchMode = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setPadding(dp(16f), dp(4f), dp(16f), dp(16f))
        }
        pullScroll = PullAtTopScrollView(context).apply {
            isFillViewport = true
            overScrollMode = View.OVER_SCROLL_NEVER
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            isFocusable = false
            isFocusableInTouchMode = false
            descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        pullScroll.addView(messagesContainer)
        pullRing = PullLoadRingView(context)
        scrollHost = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            setBackgroundColor(ConvStyle.WHITE)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(pullScroll)
            addView(pullRing)
        }

        webLoadingWhite = View(context).apply {
            setBackgroundColor(ConvStyle.WHITE)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        webLoadingGlow = LoadingGlowView(context).apply {
            layoutParams = FrameLayout.LayoutParams(dp(320f), dp(320f), Gravity.CENTER)
            translationY = dp(-36f).toFloat()
            // Loading screen is icon + white mask only (blue glow removed per user request).
            visibility = View.GONE
        }
        webLoadingIcon = ImageView(context).apply {
            setImageResource(R.drawable.ag_logo_gray)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams(dp(72f), dp(72f))
        }
        webLoadingContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            layoutParams = FrameLayout.LayoutParams(dp(160f), dp(160f), Gravity.CENTER)
            addView(webLoadingIcon)
        }
        webLoadingWelcomeGreeting = TextView(context).apply {
            text = greetingText()
            textSize = 22f
            setTextColor(0xFF1F1F1F.toInt())
            typeface = ConvStyle.medium(context)
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        webLoadingWelcomeContent = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24f), dp(24f), dp(24f), dp(148f))
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ag_logo_gray)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(68f), dp(68f)).apply { bottomMargin = dp(14f) }
            })
            addView(webLoadingWelcomeGreeting)
        }
        webLoadingStatusText = TextView(context).apply {
            textSize = 14f
            setTextColor(if (isDarkTheme()) 0xFFBDC1C6.toInt() else 0xFF5F6368.toInt())
            gravity = Gravity.CENTER
            maxWidth = dp(280f)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { topMargin = dp(76f) }
        }
        webLoadingRetryBtn = buildMaskActionButton("Retry", primary = true)
        webLoadingResetBtn = buildMaskActionButton("Reset connection", primary = false)
        webLoadingBackBtn = buildMaskActionButton("Back", primary = false)
        webLoadingActions = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER
            ).apply { topMargin = dp(128f) }
            addView(webLoadingRetryBtn)
            addView(webLoadingResetBtn)
            addView(webLoadingBackBtn)
        }
        webLoadingRetryBtn.setOnClickListener { maskActionListener?.onMaskRetry() }
        webLoadingResetBtn.setOnClickListener { maskActionListener?.onMaskResetConnection() }
        webLoadingBackBtn.setOnClickListener { maskActionListener?.onMaskBackToList() }
        webLoadingMask = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            clipChildren = false
            clipToPadding = false
            visibility = View.GONE
            isClickable = true
            isFocusable = true
            elevation = dp(80f).toFloat()
            addView(webLoadingWhite)
            addView(webLoadingGlow)
            addView(webLoadingContent)
            addView(webLoadingWelcomeContent)
            addView(webLoadingStatusText)
            addView(webLoadingActions)
        }
        scrollHost.addView(
            webLoadingMask,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        // Preloaded new-chat welcome matching the official #ag-shell-welcome geometry:
        // fixed top 0, bottom gap 136dp + 12dp bottom padding, 24dp side/top padding.
        newChatWelcomeGreeting = TextView(context).apply {
            applyConvType(22f, 0xFF1F1F1F.toInt(), ConvStyle.medium(context))
            setLineSpacing(0f, 1.35f)
            gravity = Gravity.CENTER
            text = greetingText()
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        newChatWelcomeOverlay = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
            isClickable = true
            setBackgroundColor(ConvStyle.WHITE)
            setPadding(dp(24f), dp(24f), dp(24f), dp(148f))
            visibility = View.GONE
            addView(ImageView(context).apply {
                setImageResource(R.drawable.ag_logo_gray)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(dp(68f), dp(68f)).apply {
                    bottomMargin = dp(26f)
                }
            })
            addView(newChatWelcomeGreeting)
        }
        scrollHost.addView(
            newChatWelcomeOverlay,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )

        composerDock = LinearLayout(context).apply {
            orientation = VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(dp(12f), dp(2f), dp(12f), 0)
        }

        machinePill = buildSelectorPill(R.drawable.ic_cloud, "Remote") { showMachineMenu() }
        machinePill.pill.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        projectPill = buildSelectorPill(R.drawable.ic_folder, "Select project") { showProjectMenu() }
        projectPill.pill.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        branchPill = buildSelectorPill(R.drawable.ic_branch, "main") { showBranchMenu() }
        branchPill.pill.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        branchPill.pill.visibility = View.GONE

        selectorRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(3f) }
            setPadding(dp(2f), 0, dp(2f), 0)
            addView(machinePill.pill)
            addView(projectPill.pill)
            addView(branchPill.pill)
        }

        composerStage = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        topEdgeShadow = TopEdgeShadowView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(70f), Gravity.TOP
            )
            cardInsetPx = dp(3f).toFloat()
            cardTopPx = dp(8f).toFloat()
            radiusPx = dp(28f).toFloat()
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        composerGlow = ComposerGlowView(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(128f), Gravity.TOP
            ).apply {
                topMargin = dp(6f)
                leftMargin = -dp(10f)
                rightMargin = -dp(10f)
            }
            cardInsetPx = dp(13f).toFloat()
            cardTopPx = dp(4f).toFloat()
            radiusPx = dp(28f).toFloat()
            bottomGapPx = dp(28f).toFloat()
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        composerCard = LinearLayout(context).apply {
            orientation = VERTICAL
            clipChildren = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8f)
                leftMargin = dp(3f)
                rightMargin = dp(3f)
                bottomMargin = dp(1f)
            }
            background = cvgRoundedBg(context, ConvStyle.WHITE, 28f)
            elevation = 0f
            setPadding(0, dp(2f), 0, dp(4f))
        }

        editingBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = cvgRoundedBg(context, 0xFFF0F4F9.toInt(), 14f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(10f)
                rightMargin = dp(10f)
                topMargin = dp(6f)
            }
            setPadding(dp(12f), dp(4f), dp(4f), dp(4f))
        }
        editingBannerText = TextView(context).apply {
            applyConvType(12.4f, ConvStyle.SECONDARY, ConvStyle.medium(context), 1.5f)
            text = "Editing message"
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val cancelEditBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_close)
            setColorFilter(ConvStyle.MUTED)
            background = cvgOvalRipple(context)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
            minimumWidth = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(dp(28f), dp(28f))
            contentDescription = "Cancel edit"
            setOnClickListener { cancelEditing() }
        }
        editingBanner.addView(editingBannerText)
        editingBanner.addView(cancelEditBtn)
        composerCard.addView(editingBanner)

        attachmentRow = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = cvgRoundedBg(context, 0xFFF0F4F9.toInt(), 14f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = dp(10f)
                rightMargin = dp(10f)
                bottomMargin = dp(6f)
            }
            setPadding(dp(12f), dp(7f), dp(6f), dp(7f))
        }
        attachmentText = TextView(context).apply {
            applyConvType(13.5f, ConvStyle.TEXT, ConvStyle.typeface(context), 2.4f)
            setTextColor(ConvStyle.TEXT_SOFT)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val removeAttachmentBtn = TextView(context).apply {
            text = "×"
            textSize = 20f
            setTextColor(ConvStyle.TEXT_SOFT)
            gravity = Gravity.CENTER
            background = cvgOvalRipple(context)
            layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f))
            contentDescription = "Remove attachments"
            setOnClickListener {
                if (attachedCount > 0) listener?.onClearAttachments()
            }
        }
        attachmentRow.addView(attachmentText)
        attachmentRow.addView(removeAttachmentBtn)
        composerCard.addView(attachmentRow)

        editor = EditText(context).apply {
            isFocusable = true
            isFocusableInTouchMode = true
            background = null
            applyConvType(18.4f, ConvStyle.TEXT, ConvStyle.typeface(context), 5.4f)
            setHintTextColor(ConvStyle.PLACEHOLDER)
            hint = lastNonBlankPlaceholder
            gravity = Gravity.TOP or Gravity.START
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            setSingleLine(false)
            minLines = 1
            maxLines = 8
            minHeight = dp(44f)
            setPadding(dp(14f), dp(10f), dp(14f), dp(4f))
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    refreshComposerState()
                    if (s.isNullOrBlank() && currentConversationKey.isNotBlank()) {
                        drafts.remove(currentConversationKey)
                    }
                }
            })
            setOnFocusChangeListener { _, hasFocus ->
                if (hasFocus) scrollToBottomSoon()
            }
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEND) {
                    suggestions?.dismiss()
                    if (working) enqueueDraft() else submitDraft()
                    true
                } else {
                    false
                }
            }
        }
        composerCard.addView(editor)
        suggestions = ComposerSuggestionController(context, editor).also { it.attach() }
        editor.setOnKeyListener { _, keyCode, event ->
            val editable = editor.text
            if (event.action == android.view.KeyEvent.ACTION_DOWN &&
                keyCode == android.view.KeyEvent.KEYCODE_DEL &&
                editable != null
            ) {
                val sel = editor.selectionStart
                if (sel == editor.selectionEnd && sel >= 0) {
                    val hit = ComposerTokenUtils.findSpanAt(editable, sel)
                    if (hit != null) {
                        ComposerTokenUtils.deleteTokenAt(editable, hit)
                        refreshComposerState()
                        true
                    } else false
                } else false
            } else false
        }

        val footer = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44f))
            setPadding(dp(8f), 0, dp(8f), 0)
        }
        val addBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_add)
            setColorFilter(ConvStyle.TEXT_SOFT)
            background = cvgOvalRipple(context)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            minimumWidth = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
            contentDescription = "Add context"
            setOnClickListener { listener?.onAddContext() }
        }
        footer.addView(addBtn)

        ringView = ContextRingView(context)
        contextText = TextView(context).apply {
            applyConvType(13.8f, ConvStyle.SECONDARY, ConvStyle.medium(context))
            maxLines = 1
            setPadding(dp(5f), 0, 0, 0)
        }
        contextText.text = "--%"
        contextPill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = cvgRoundedBg(context, ConvStyle.PILL_BG, 999f)
            setPadding(dp(10f), 0, dp(10f), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(28f)
            ).apply { marginStart = dp(2f) }
            visibility = View.VISIBLE
            addView(ringView)
            addView(contextText)
        }
        footer.addView(contextPill)

        footer.addView(View(context), LinearLayout.LayoutParams(0, dp(1f), 1f))

        val micBtn = ImageButton(context).apply {
            setImageResource(R.drawable.ic_mic)
            setColorFilter(ConvStyle.TEXT_SOFT)
            background = cvgOvalRipple(context)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(8f), dp(8f), dp(8f), dp(8f))
            minimumWidth = 0
            minimumHeight = 0
            layoutParams = LinearLayout.LayoutParams(dp(38f), dp(38f))
            contentDescription = "Voice input"
            setOnClickListener { listener?.onVoiceInput() }
        }
        footer.addView(micBtn)

        sendBtn = ComposerActionButton(context).apply {
            layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f))
            setOnClickListener {
                when (state) {
                    ComposerActionButton.State.STOP -> listener?.onStopGeneration()
                    ComposerActionButton.State.READY -> if (working) enqueueDraft() else submitDraft()
                    ComposerActionButton.State.SENDING -> {}
                    else -> {}
                }
            }
        }
        footer.addView(sendBtn)
        composerCard.addView(footer)

        composerStage.addView(composerGlow)
        composerStage.addView(topEdgeShadow)
        composerStage.addView(composerCard)

        composerBacking = LinearLayout(context).apply {
            orientation = VERTICAL
            clipChildren = false
            clipToPadding = false
            background = cvgRoundedBg(context, 0xFFECEEF2.toInt(), 30f)
            setPadding(dp(6f), dp(6f), dp(6f), dp(2f))
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            addView(selectorRow)
            addView(composerStage)
        }
        queueCard = QueuedMessagesCardView(context).apply {
            visibility = View.GONE
            listener = object : QueuedMessagesCardView.Listener {
                override fun onInterruptSend(id: String) { this@ConversationOverlayView.listener?.onInterruptQueued(id) }
                override fun onEdit(id: String) {
                    val item = queuedItems.firstOrNull { it.id == id } ?: return
                    editQueuedMessage(item.text) { this@ConversationOverlayView.listener?.onRemoveQueued(id) }
                }
                override fun onDelete(id: String) { this@ConversationOverlayView.listener?.onRemoveQueued(id) }
            }
        }
        composerDock.addView(
            queueCard,
            0,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(5f)
            }
        )
        composerDock.addView(composerBacking)

        composerCard.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val cardH = composerCard.height
            if (cardH > 0) {
                val topMargin = (composerCard.top - dp(4f)).coerceAtLeast(0)
                val desiredHeight = cardH + dp(4f) + dp(28f)
                val lp = composerGlow.layoutParams as? FrameLayout.LayoutParams
                if (lp != null && (lp.height != desiredHeight || lp.topMargin != topMargin)) {
                    lp.height = desiredHeight
                    lp.topMargin = topMargin
                    composerGlow.layoutParams = lp
                }
                composerGlow.cardInsetPx = dp(13f).toFloat()
                composerGlow.cardTopPx = dp(4f).toFloat()
                composerGlow.radiusPx = dp(28f).toFloat()
                composerGlow.bottomGapPx = dp(28f).toFloat()
                composerGlow.invalidate()
            }
        }

        addView(scrollHost)
        addView(composerDock)
        updateSelectorUi()
        refreshComposerState()
    }

    private fun resetSelectorDefaults() {
        selectedMachineId = "remote"
        selectedMachineLabel = "Remote"
        selectedMachineKind = "remote"
        selectedProjectId = ""
        selectedProjectLabel = "Select project"
        selectedBranch = "main"
        userPickedMachine = false
        userPickedProject = false
        userPickedBranch = false
        branchLockMain = true
    }

    private fun buildSelectorPill(iconRes: Int, labelText: String, onClick: () -> Unit): PillHolder {
        val pill = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = cvgRippleBg(context, Color.TRANSPARENT, 12f, 0x1A000000)
            setPadding(dp(8f), dp(6f), dp(6f), dp(6f))
            minimumHeight = dp(34f)
            setOnClickListener { onClick() }
        }
        val icon = ImageView(context).apply {
            setImageResource(iconRes)
            setColorFilter(ConvStyle.SECONDARY)
            layoutParams = LinearLayout.LayoutParams(dp(15f), dp(15f)).apply {
                marginEnd = dp(5f)
            }
        }
        val label = TextView(context).apply {
            applyConvType(12.6f, ConvStyle.TEXT, ConvStyle.medium(context))
            text = labelText
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val chevron = ImageView(context).apply {
            setImageResource(R.drawable.ic_chevron_right)
            setColorFilter(ConvStyle.MUTED)
            rotation = 90f
            layoutParams = LinearLayout.LayoutParams(dp(12f), dp(12f)).apply {
                marginStart = dp(2f)
            }
        }
        pill.addView(icon)
        pill.addView(label)
        pill.addView(chevron)
        return PillHolder(pill, icon, label)
    }

    private fun updateSelectorUi() {
        val mLabel = selectedMachineLabel.ifBlank { "Remote" }
        machinePill.label.text = mLabel
        machinePill.icon.setImageResource(
            when (selectedMachineKind) {
                "remote" -> R.drawable.ic_cloud
                "ssh" -> R.drawable.ic_nav_terminal
                else -> R.drawable.ic_monitor
            }
        )
        val pLabel = selectedProjectLabel.ifBlank { "Select project" }
        projectPill.label.text = pLabel
        projectPill.icon.setImageResource(
            if (selectedProjectId.isNotBlank()) R.drawable.ic_folder else R.drawable.ic_folder
        )
        val showBranch = selectedProjectId.isNotBlank() && selectorRow.visibility == View.VISIBLE
        branchPill.pill.visibility = if (showBranch) View.VISIBLE else View.GONE
        if (showBranch) {
            branchPill.label.text = selectedBranch.ifBlank { "main" }
        }
    }

    // ---- Selector menus (machine / SSH / project / branch) ---------------------

    private fun menuRow(
        iconRes: Int?,
        title: String,
        subtitle: String = "",
        selected: Boolean = false,
        trailingChevron: Boolean = false,
        showGear: Boolean = false,
        emphasized: Boolean = false,
        titleColor: Int = ConvStyle.TEXT,
        onGearClick: (() -> Unit)? = null,
        onClick: (() -> Unit)? = null
    ): LinearLayout {
        val row = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(if (subtitle.isNotBlank()) 54f else 46f)
            setPadding(dp(18f), dp(9f), dp(12f), dp(9f))
            if (onClick != null) {
                isClickable = true
                isFocusable = true
                background = cvgRippleBg(context, Color.TRANSPARENT, 0f, 0x1A000000)
                setOnClickListener {
                    menuDialogRef?.dismiss()
                    menuDialogRef = null
                    onClick.invoke()
                }
            }
        }
        if (iconRes != null) {
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
                setColorFilter(if (selected || emphasized) ConvStyle.TEXT_SOFT else ConvStyle.SECONDARY)
                layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                    marginEnd = dp(12f)
                }
            }
            row.addView(icon)
        } else {
            row.addView(View(context), LinearLayout.LayoutParams(dp(30f), dp(1f)))
        }
        val textCol = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        textCol.addView(TextView(context).apply {
            applyConvType(
                if (subtitle.isNotBlank()) 15f else 14.8f,
                titleColor,
                if (selected || emphasized) ConvStyle.medium(context) else ConvStyle.typeface(context),
                2.2f
            )
            text = title
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        if (subtitle.isNotBlank()) {
            textCol.addView(TextView(context).apply {
                applyConvType(12.3f, ConvStyle.MUTED, ConvStyle.typeface(context), 1.5f)
                text = subtitle
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(2f), 0, 0)
            })
        }
        row.addView(textCol)
        if (showGear) {
            val gear = ImageButton(context).apply {
                setImageResource(R.drawable.ic_settings)
                setColorFilter(ConvStyle.MUTED)
                background = cvgOvalRipple(context)
                scaleType = ImageView.ScaleType.CENTER_INSIDE
                setPadding(dp(6f), dp(6f), dp(6f), dp(6f))
                minimumWidth = 0
                minimumHeight = 0
                layoutParams = LinearLayout.LayoutParams(dp(32f), dp(32f)).apply {
                    marginStart = dp(2f)
                }
                contentDescription = "Project settings"
                setOnClickListener {
                    menuDialogRef?.dismiss()
                    menuDialogRef = null
                    onGearClick?.invoke()
                }
            }
            row.addView(gear)
        }
        if (selected) {
            row.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_check)
                setColorFilter(ConvStyle.TEXT)
                layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                    marginStart = dp(6f)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        } else if (trailingChevron) {
            row.addView(ImageView(context).apply {
                setImageResource(R.drawable.ic_chevron_right)
                setColorFilter(ConvStyle.MUTED)
                layoutParams = LinearLayout.LayoutParams(dp(18f), dp(18f)).apply {
                    marginStart = dp(4f)
                }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            })
        }
        return row
    }

    private fun menuDivider(): View = View(context).apply {
        setBackgroundColor(ConvStyle.DIVIDER)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(1f)
        ).apply {
            topMargin = dp(5f)
            bottomMargin = dp(5f)
            marginStart = dp(12f)
            marginEnd = dp(12f)
        }
    }

    private fun newMenuList(): LinearLayout = LinearLayout(context).apply {
        orientation = VERTICAL
        minimumWidth = dp(292f)
        setPadding(0, dp(6f), 0, dp(6f))
    }

    private fun showMenu(content: View) {
        menuDialogRef = null
        menuDialogRef = ShellDialog.showCustom(
            context = context,
            palette = ShellPalette.of(false),
            title = null,
            content = content,
            positiveLabel = null,
            negativeLabel = null
        )
    }

    private fun showMachineMenu() {
        val list = newMenuList()
        val machines = machineOptions.filter { it.kind != "ssh" }
            .ifEmpty {
                listOf(
                    Option("remote", "Remote", "Runs in a cloud environment", "remote"),
                    Option("this", "This Computer", "Runs on this machine", "this")
                )
            }
        for (opt in machines) {
            val isSel = when (opt.kind) {
                "remote" -> selectedMachineKind == "remote" || selectedMachineId == "remote"
                "this" -> selectedMachineKind == "this" || selectedMachineId == "this"
                else -> selectedMachineId == opt.id || selectedMachineLabel == opt.label
            }
            list.addView(
                menuRow(
                    iconRes = when (opt.kind) {
                        "remote" -> R.drawable.ic_cloud
                        else -> R.drawable.ic_monitor
                    },
                    title = opt.label,
                    subtitle = opt.subtitle,
                    selected = isSel,
                    onClick = { applyMachineSelection(opt) }
                )
            )
        }
        list.addView(menuDivider())
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_nav_terminal,
                title = "SSH Host",
                trailingChevron = true,
                onClick = { showSshMenu() }
            )
        )
        showMenu(list)
    }

    private fun showSshMenu() {
        val list = newMenuList()
        if (sshOptions.isEmpty()) {
            list.addView(
                menuRow(
                    iconRes = R.drawable.ic_nav_terminal,
                    title = "No SSH hosts configured",
                    titleColor = ConvStyle.MUTED,
                    onClick = null
                )
            )
        } else {
            for (opt in sshOptions) {
                list.addView(
                    menuRow(
                        iconRes = R.drawable.ic_nav_terminal,
                        title = opt.label,
                        subtitle = opt.subtitle,
                        selected = selectedMachineKind == "ssh" && (selectedMachineId == opt.id || selectedMachineLabel == opt.label),
                        onClick = { applyMachineSelection(opt) }
                    )
                )
            }
        }
        showMenu(list)
    }

    private fun applyMachineSelection(opt: Option) {
        selectedMachineId = opt.id
        selectedMachineLabel = opt.label
        selectedMachineKind = opt.kind
        userPickedMachine = true
        updateSelectorUi()
        if (opt.kind == "ssh") {
            listener?.onSshHostSelected(opt.id, opt.label)
        } else {
            listener?.onMachineSelected(opt.id, opt.label)
        }
    }

    private fun showProjectMenu() {
        val list = newMenuList()
        val projects = projectOptions.filter { it.label.isNotBlank() && !it.label.equals("No Project", true) && !it.label.equals("No project", true) }
        for (opt in projects) {
            val isSel = selectedProjectId.isNotBlank() && (selectedProjectId == opt.id || selectedProjectLabel == opt.label)
            list.addView(
                menuRow(
                    iconRes = R.drawable.ic_folder,
                    title = opt.label,
                    selected = isSel,
                    showGear = true,
                    onGearClick = { listener?.onOpenProjectSettings(opt.id, opt.label) },
                    onClick = { applyProjectSelection(opt) }
                )
            )
        }
        if (projects.isNotEmpty()) list.addView(menuDivider())
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_add,
                title = "New Project",
                onClick = { listener?.onNewProject() }
            )
        )
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_link,
                title = "Clone from Remote",
                trailingChevron = true,
                onClick = { listener?.onCloneFromRemote() }
            )
        )
        list.addView(menuDivider())
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_folder,
                title = "No Project",
                selected = selectedProjectId.isBlank(),
                onClick = { applyProjectSelection(Option("", "No Project", kind = "none")) }
            )
        )
        showMenu(list)
    }

    private fun applyProjectSelection(opt: Option) {
        val nextId = if (opt.kind == "none" || opt.label.equals("No Project", true) || opt.label.equals("No project", true)) "" else opt.id
        selectedProjectId = nextId
        selectedProjectLabel = opt.label.ifBlank { if (nextId.isBlank()) "No Project" else nextId }
        userPickedProject = true
        selectedBranch = "main"
        userPickedBranch = false
        branchLockMain = true
        branchOptions.clear()
        branchOptions.add("main")
        updateSelectorUi()
        listener?.onProjectSelected(selectedProjectId, selectedProjectLabel)
        if (selectedProjectId.isNotBlank()) listener?.onBranchSelected("main")
    }

    private fun showBranchMenu() {
        if (selectedProjectId.isBlank()) return
        val list = newMenuList()
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_folder,
                title = selectedProjectLabel.ifBlank { "Project" },
                emphasized = true,
                onClick = null
            )
        )
        val branches = ArrayList<String>()
        branches.add("main")
        for (b in branchOptions) {
            if (b.isNotBlank() && branches.none { it == b }) branches.add(b)
        }
        if (selectedBranch.isNotBlank() && branches.none { it == selectedBranch }) branches.add(selectedBranch)
        for (branch in branches) {
            list.addView(
                menuRow(
                    iconRes = R.drawable.ic_branch,
                    title = branch,
                    selected = branch == selectedBranch,
                    onClick = { applyBranchSelection(branch) }
                )
            )
        }
        list.addView(menuDivider())
        list.addView(
            menuRow(
                iconRes = R.drawable.ic_fork,
                title = "Work in a New Worktree",
                subtitle = "Keeps your checkout untouched",
                onClick = { listener?.onWorkInNewWorktree() }
            )
        )
        showMenu(list)
    }

    private fun applyBranchSelection(branch: String) {
        val next = branch.trim()
        if (next.isEmpty()) return
        selectedBranch = next
        userPickedBranch = true
        branchLockMain = false
        updateSelectorUi()
        listener?.onBranchSelected(next)
    }

    fun setLocalDeviceName(name: String) {
        val n = name.trim()
        if (n.isEmpty() || n.equals("This Computer", true) || n.equals("Remote", true)) return
        localDeviceName = n
        val idx = machineOptions.indexOfFirst { it.id == "this" }
        if (idx >= 0) machineOptions[idx] = machineOptions[idx].copy(label = n)
        if (selectedMachineKind == "this" || selectedMachineId == "this") {
            selectedMachineLabel = n
            selectedMachineId = "this"
            selectedMachineKind = "this"
        }
        updateSelectorUi()
    }

    fun currentConversationId(): String = currentConversationKey.removePrefix("conversation:")

    fun currentQueueKey(): String =
        currentConversationKey.ifBlank {
            if (expectedMode == "conversation" && expectedConversationId.isNotBlank()) "conversation:$expectedConversationId" else "__new__"
        }

    /** Refreshes the queued-messages card shown above the composer. */
    fun updateQueuedMessages(items: List<QueuedMessage>) {
        queuedItems = items
        queueCard.render(items, isDarkTheme())
    }

    private fun isDarkTheme(): Boolean =
        (context.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES

    fun setUserFirstName(name: String) {
        val next = name.trim()
        if (next == userFirstName) return
        userFirstName = next
        welcomeGreeting?.text = greetingText()
        webLoadingWelcomeGreeting.text = greetingText()
        newChatWelcomeGreeting.text = greetingText()
    }

    private fun greetingText(): String =
        if (userFirstName.isNotBlank()) {
            "Hey $userFirstName, what should we build today?"
        } else {
            "Hey, what should we build today?"
        }

    fun composerAnchorView(): View = composerCard

    /** FrameLayout hosting the real WebView in web message mode. */
    fun messageWebHost(): FrameLayout = scrollHost

    private fun webLoadingIconRestY(): Float = -dp(36f).toFloat()

    private fun cancelWebLoadingAnimations() {
        webLoadingIdleAnimator?.cancel()
        webLoadingIdleAnimator = null
        webLoadingGlow.animate().cancel()
        webLoadingGlow.stopWave()
        webLoadingIcon.animate().cancel()
        webLoadingWhite.animate().cancel()
        webLoadingWelcomeContent.animate().cancel()
        webLoadingMask.animate().cancel()
    }

    private fun buildMaskActionButton(label: String, primary: Boolean): TextView = TextView(context).apply {
        text = label
        textSize = 13f
        setTextColor(if (primary) 0xFFFFFFFF.toInt() else 0xFF202124.toInt())
        typeface = ConvStyle.medium(context)
        gravity = Gravity.CENTER
        setPadding(dp(14f), dp(10f), dp(14f), dp(10f))
        isClickable = true
        background = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(999f).toFloat()
            setColor(if (primary) 0xFF202124.toInt() else 0xFFF1F3F4.toInt())
            setStroke(dp(1f), 0xFFDADCE0.toInt())
        }
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            leftMargin = dp(4f)
            rightMargin = dp(4f)
        }
    }

    private fun resetWebLoadingRecoveryUi() {
        webLoadingStatusText.text = ""
        webLoadingStatusText.contentDescription = null
        webLoadingStatusText.visibility = View.GONE
        webLoadingRetryBtn.visibility = View.GONE
        webLoadingResetBtn.visibility = View.GONE
        webLoadingBackBtn.visibility = View.GONE
        webLoadingActions.visibility = View.GONE
        webLoadingMask.contentDescription = null
        val actionsLp = webLoadingActions.layoutParams as? FrameLayout.LayoutParams
        if (actionsLp != null && actionsLp.topMargin != dp(128f)) {
            actionsLp.topMargin = dp(128f)
            webLoadingActions.layoutParams = actionsLp
        }
    }

    private fun showWebLoadingStatus(text: String) {
        webLoadingStatusText.text = text
        webLoadingStatusText.contentDescription = text
        webLoadingMask.contentDescription = text
        webLoadingStatusText.visibility = View.VISIBLE
        webLoadingStatusText.measure(
            View.MeasureSpec.makeMeasureSpec(dp(280f), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        )
        val actionsLp = webLoadingActions.layoutParams as? FrameLayout.LayoutParams
        if (actionsLp != null) {
            val desiredTop = maxOf(dp(128f), dp(76f) + webLoadingStatusText.measuredHeight + dp(14f))
            if (actionsLp.topMargin != desiredTop) {
                actionsLp.topMargin = desiredTop
                webLoadingActions.layoutParams = actionsLp
            }
        }
    }

    private fun showWebLoadingActions(retry: Boolean, reset: Boolean, back: Boolean) {
        webLoadingRetryBtn.visibility = if (retry) View.VISIBLE else View.GONE
        webLoadingResetBtn.visibility = if (reset) View.VISIBLE else View.GONE
        webLoadingBackBtn.visibility = if (back) View.VISIBLE else View.GONE
        webLoadingActions.visibility = if (retry || reset || back) View.VISIBLE else View.GONE
    }

    /** Renders the loading mask for a [WebLoadingPhase] with optional status text and recovery actions. */
    fun renderLoadingMaskPhase(
        phase: WebLoadingPhase,
        statusText: String = "",
        showResetAction: Boolean = false
    ) {
        if (phase == WebLoadingPhase.READY) {
            silentLoading = false
            hideWebLoadingMask(true)
            return
        }
        if (silentLoading) {
            // Cached content is on screen: keep loading invisible. Only a hard failure
            // (needs user action) drops silent mode and surfaces the mask.
            val hard = phase == WebLoadingPhase.ERROR_RECOVERABLE ||
                phase == WebLoadingPhase.BLOCKED || phase == WebLoadingPhase.SIGNED_OUT
            if (!hard) return
            silentLoading = false
        }
        if (webLoadingMask.visibility != View.VISIBLE) {
            showWebLoadingMask(false)
        }
        resetWebLoadingRecoveryUi()
        when (phase) {
            WebLoadingPhase.READY -> return
            WebLoadingPhase.LOADING, WebLoadingPhase.IDLE -> {
                if (webLoadingIdleAnimator == null) startWebLoadingIdle()
                if (statusText.isNotBlank()) showWebLoadingStatus(statusText)
                showWebLoadingActions(retry = false, reset = false, back = false)
            }
            WebLoadingPhase.RETRYING -> {
                if (webLoadingIdleAnimator == null) startWebLoadingIdle()
                showWebLoadingStatus(statusText.ifBlank { "连接中断，正在重试…" })
                showWebLoadingActions(retry = false, reset = false, back = false)
            }
            WebLoadingPhase.SOFT_TIMEOUT -> {
                if (webLoadingIdleAnimator == null) startWebLoadingIdle()
                showWebLoadingStatus(statusText.ifBlank { "正在恢复会话…" })
                showWebLoadingActions(retry = true, reset = showResetAction, back = true)
            }
            WebLoadingPhase.ERROR_RECOVERABLE -> {
                cancelWebLoadingAnimations()
                webLoadingIcon.translationY = webLoadingIconRestY()
                webLoadingIcon.scaleX = 1f
                webLoadingIcon.scaleY = 1f
                webLoadingIcon.rotation = 0f
                webLoadingIcon.alpha = 1f
                showWebLoadingStatus(statusText.ifBlank { "加载失败，请重试" })
                showWebLoadingActions(retry = true, reset = showResetAction, back = true)
            }
            WebLoadingPhase.BLOCKED -> {
                cancelWebLoadingAnimations()
                webLoadingIcon.translationY = webLoadingIconRestY()
                webLoadingIcon.scaleX = 1f
                webLoadingIcon.scaleY = 1f
                webLoadingIcon.rotation = 0f
                webLoadingIcon.alpha = 1f
                showWebLoadingStatus(statusText.ifBlank { "访问被拒绝，请检查网络代理或所在地区后重试" })
                showWebLoadingActions(retry = true, reset = true, back = true)
            }
            WebLoadingPhase.SIGNED_OUT -> {
                cancelWebLoadingAnimations()
                webLoadingIcon.translationY = webLoadingIconRestY()
                webLoadingIcon.scaleX = 1f
                webLoadingIcon.scaleY = 1f
                webLoadingIcon.rotation = 0f
                webLoadingIcon.alpha = 1f
                showWebLoadingStatus(statusText.ifBlank { "登录已过期，请重新登录" })
                showWebLoadingActions(retry = false, reset = false, back = true)
            }
        }
    }

    private fun resetWebLoadingMaskVisuals() {
        webLoadingIcon.translationY = webLoadingIconRestY()
        webLoadingIcon.scaleX = 1f
        webLoadingIcon.scaleY = 1f
        webLoadingIcon.rotation = 0f
        webLoadingIcon.alpha = 1f
        webLoadingWhite.alpha = 1f
        webLoadingWelcomeContent.alpha = 1f
        webLoadingMask.alpha = 1f
        webLoadingContent.visibility = View.VISIBLE
        webLoadingWelcomeContent.visibility = View.GONE
        webLoadingWelcomeMode = false
        webLoadingWelcomeGreeting.text = greetingText()
        webLoadingGlow.animate().cancel()
        webLoadingGlow.stopWave()
        webLoadingMask.isClickable = true
        webLoadingMask.isFocusable = true
        resetWebLoadingRecoveryUi()
    }

    private fun startWebLoadingIdle() {
        webLoadingIdleAnimator?.cancel()
        val animator = ValueAnimator.ofFloat(0f, (Math.PI * 2.0).toFloat())
        animator.duration = 1800L
        animator.repeatCount = ValueAnimator.INFINITE
        animator.interpolator = LinearInterpolator()
        animator.addUpdateListener { a ->
            val phase = a.animatedValue as Float
            webLoadingIcon.translationY = webLoadingIconRestY() + Math.sin(phase.toDouble()).toFloat() * dp(8f).toFloat()
            val pulse = 1f + Math.cos((phase * 2f).toDouble()).toFloat() * 0.03f
            webLoadingIcon.scaleX = pulse
            webLoadingIcon.scaleY = pulse
        }
        webLoadingIdleAnimator = animator
        animator.start()
    }

    fun showWebLoadingMask(welcomeMode: Boolean = false) {
        cancelWebLoadingAnimations()
        resetWebLoadingMaskVisuals()
        webLoadingWelcomeMode = false
        webLoadingContent.visibility = View.VISIBLE
        webLoadingWelcomeContent.visibility = View.GONE
        webLoadingWelcomeGreeting.text = greetingText()
        bringLoadingMaskToFront()
        webLoadingMask.visibility = View.VISIBLE
        updateLoadingMaskFullBleed()
        webLoadingMask.post { if (webLoadingMask.visibility == View.VISIBLE) updateLoadingMaskFullBleed() }
        webLoadingMask.isClickable = true
        webLoadingMask.isFocusable = true
        webLoadingShown = true
        webLoadingHiding = false
        startWebLoadingIdle()
    }

    private fun finishWebLoadingHide() {
        webLoadingHiding = false
        webLoadingShown = false
        cancelWebLoadingAnimations()
        resetWebLoadingMaskVisuals()
        webLoadingMask.visibility = View.GONE
        webLoadingMask.isClickable = true
        webLoadingMask.isFocusable = true
    }

    fun hideWebLoadingMask(animated: Boolean = true) {
        if (webLoadingMask.visibility != View.VISIBLE) return
        webLoadingIdleAnimator?.cancel()
        webLoadingIdleAnimator = null
        if (!animated) {
            finishWebLoadingHide()
            return
        }
        if (webLoadingHiding) return
        webLoadingHiding = true
        webLoadingShown = false
        webLoadingMask.isClickable = false
        webLoadingMask.isFocusable = false
        webLoadingGlow.stopWave(resetVisual = false)
        webLoadingGlow.animate().alpha(0f).setDuration(200L).setInterpolator(DecelerateInterpolator()).start()
        webLoadingWhite.animate().alpha(0f).setDuration(200L).setInterpolator(DecelerateInterpolator()).start()
        webLoadingIcon.animate()
            .translationY(webLoadingIconRestY() + dp(16f).toFloat())
            .scaleX(1.06f)
            .scaleY(0.92f)
            .setDuration(120L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction {
                if (!webLoadingHiding) return@withEndAction
                val travel = (webLoadingMask.height.takeIf { it > 0 } ?: dp(320f)) / 2f + dp(90f)
                webLoadingIcon.animate()
                    .translationY(webLoadingIconRestY() - travel)
                    .scaleX(0.94f)
                    .scaleY(1.12f)
                    .rotation(-5f)
                    .alpha(0f)
                    .setDuration(420L)
                    .setInterpolator(AccelerateInterpolator(1.6f))
                    .withEndAction { if (webLoadingHiding) finishWebLoadingHide() }
                    .start()
            }
            .start()
    }

    fun resetWebLoadingMask() {
        cancelWebLoadingAnimations()
        resetWebLoadingMaskVisuals()
        webLoadingMask.visibility = View.GONE
        webLoadingShown = false
        webLoadingHiding = false
        webLoadingMask.isClickable = true
        webLoadingMask.isFocusable = true
    }

    fun isWebLoadingMaskShowing(): Boolean = webLoadingMask.visibility == View.VISIBLE || webLoadingShown

    fun bringWebLoadingMaskToFront() {
        bringLoadingMaskToFront()
    }

    private fun bringLoadingMaskToFront() {
        val host = webLoadingMask.parent as? ViewGroup ?: return
        host.bringChildToFront(webLoadingMask)
        updateLoadingMaskFullBleed()
    }

    /** Extends the mask beyond scrollHost to cover the full window while remaining under native shell siblings. */
    private fun updateLoadingMaskFullBleed() {
        if (scrollHost.height <= 0 || scrollHost.width <= 0) return
        val root = scrollHost.rootView ?: return
        if (root.height <= 0) return
        val hostLoc = IntArray(2)
        val rootLoc = IntArray(2)
        scrollHost.getLocationInWindow(hostLoc)
        root.getLocationInWindow(rootLoc)
        val topExtend = (hostLoc[1] - rootLoc[1]).coerceAtLeast(0)
        val bottomExtend = ((rootLoc[1] + root.height) - (hostLoc[1] + scrollHost.height)).coerceAtLeast(0)
        val lp = webLoadingMask.layoutParams as? FrameLayout.LayoutParams ?: return
        if (lp.topMargin != -topExtend || lp.bottomMargin != -bottomExtend) {
            lp.topMargin = -topExtend
            lp.bottomMargin = -bottomExtend
            webLoadingMask.layoutParams = lp
        }
    }

    fun isWebMessageMode(): Boolean = webMessageMode

    /** Switches the messages viewport between native message views and a hosted WebView. */
    fun setWebMessageMode(enabled: Boolean) {
        webMessageMode = enabled
        nativeCacheVisible = false
        silentLoading = false
        hideNativeNewChatWelcome()
        setBackgroundColor(ConvStyle.WHITE)
        scrollHost.setBackgroundColor(ConvStyle.WHITE)
        if (enabled) {
            cancelReveal()
            pendingLiveSnapshot = null
            pullScroll.allowPull = false
            pullScroll.loadingOlderActive = false
            pullScroll.animate().cancel()
            pullScroll.translationY = 0f
            pullOffset = 0f
            pullRing.stopSpin()
            pullRing.resetRing()
            pullRing.visibility = View.GONE
            pullScroll.visibility = View.GONE
            messagesContainer.removeAllViews()
            welcomeGreeting = null
        } else {
            pullScroll.visibility = View.VISIBLE
            pullRing.visibility = View.GONE
            resetWebLoadingMask()
        }
    }

    fun insertComposerText(text: String, append: Boolean = true) {
        val t = text.trim()
        if (t.isEmpty()) return
        val cur = editor.text?.toString().orEmpty().trim()
        val next = if (append && cur.isNotEmpty()) cur + " " + t else t
        editor.setText(next)
        editor.setSelection(editor.text.length)
        editor.requestFocus()
        refreshComposerState()
    }

    fun appendMentionToComposer(path: String) {
        if (path.isNotBlank()) insertComposerText("@[file:" + path.trim() + "] ", true)
    }

    fun setBottomContentInset(pixels: Int) {
        val next = pixels.coerceAtLeast(0)
        if (next == bottomInsetPx) return
        bottomInsetPx = next
        messagesContainer.setPadding(dp(16f), dp(4f), dp(16f), dp(16f) + next)
        composerBacking.setPadding(dp(6f), dp(6f), dp(6f), dp(2f))
        composerDock.setPadding(dp(12f), dp(2f), dp(12f), next)
    }

    /** Immediately switches to the target view state before the first DOM snapshot arrives. */
    fun prepareForTarget(mode: String, conversationId: String?) {
        suggestions?.dismiss()
        nativeCacheVisible = false
        silentLoading = false
        pullScroll.animate().cancel()
        pullScroll.alpha = 1f
        hideNativeNewChatWelcome()
        val normalizedMode = if (mode == "conversation") "conversation" else "newchat"
        val targetId = conversationId.orEmpty().trim()
        val newKey = "$normalizedMode:$targetId"
        if (currentConversationKey != newKey) workExpandState.clear()
        if (currentConversationKey.isNotBlank() && currentConversationKey != newKey && pendingSendId == null) {
            val currentText = editor.text?.toString().orEmpty()
            val cleanCurrent = if (isPlaceholderNoise(currentText, lastNonBlankPlaceholder)) "" else currentText
            if (cleanCurrent.isEmpty()) drafts.remove(currentConversationKey) else drafts[currentConversationKey] = cleanCurrent
            var restored = drafts[newKey].orEmpty()
            if (isPlaceholderNoise(restored, lastNonBlankPlaceholder)) {
                restored = ""
                drafts.remove(newKey)
            }
            editor.setText(restored)
            editor.setSelection(editor.text.length)
        }
        cancelReveal()
        pendingLiveSnapshot = null
        currentConversationKey = newKey
        expectedMode = normalizedMode
        expectedConversationId = targetId
        preparedAt = SystemClock.uptimeMillis()
        lastSnapshotRaw = ""
        lastLiveSnapshotRaw = ""
        lastSnapshotObj = null
        lastMessageCount = -1
        lastTurnCount = 0
        lastTailSignature = ""
        lastHeadSignature = ""
        visibleLimit = 3
        loadingOlder = false
        olderChainActive = false
        olderCatchupInFlight = false
        olderCatchupBaseRawCount = 0
        noMoreOlder = false
        pullScroll.loadingOlderActive = false
        pullScroll.allowPull = false
        pullScroll.animate().cancel()
        pullScroll.translationY = 0f
        pullOffset = 0f
        pullRing.stopSpin()
        pullRing.resetRing()
        pullRing.visibility = View.GONE
        working = false
        if (pendingSendId == null) {
            sending = false
            pendingEditId = null
            editingOrdinal = -1
            editingOriginalText = ""
            editingBanner.visibility = View.GONE
        }
        if (normalizedMode == "newchat") {
            resetSelectorDefaults()
            branchOptions.clear()
            branchOptions.add("main")
            updateSelectorUi()
        }
        showPendingView()
        refreshComposerState()
    }

    /** Called when the official route resolves (e.g. new chat turned into a real conversation). */
    fun onRouteResolved(mode: String, conversationId: String?) {
        val normalizedMode = if (mode == "conversation") "conversation" else "newchat"
        if (normalizedMode != "conversation") return
        expectedMode = "conversation"
        hideNativeNewChatWelcome()
        selectorRow.visibility = View.GONE
        branchPill.pill.visibility = View.GONE
        val cid = conversationId.orEmpty().trim()
        if (cid.isNotBlank()) expectedConversationId = cid
        currentConversationKey = "conversation:$expectedConversationId"
    }

    /** Last accepted overlay snapshot JSON, used to persist text continuously. */
    fun currentSnapshotJson(): String? {
        if (lastLiveSnapshotRaw.isNotBlank()) return lastLiveSnapshotRaw
        val obj = lastSnapshotObj ?: return null
        if (obj.optBoolean("cached", false)) return null
        val messages = obj.optJSONArray("messages") ?: return null
        if (messages.length() == 0) return null
        return obj.toString()
    }

    /** Live-only snapshot JSON (never a cached preview), safe to persist on exit. */
    fun currentLiveSnapshotJson(): String? = currentSnapshotJson()

    fun setAttachedCount(count: Int, label: String? = null) {
        attachedCount = count.coerceAtLeast(0)
        if (label != null) attachedLabel = label.trim()
        if (attachedCount == 0) attachedLabel = ""
        attachmentRow.visibility = if (attachedCount > 0) View.VISIBLE else View.GONE
        val txt = when {
            attachedCount <= 0 -> ""
            attachedCount == 1 && attachedLabel.isNotBlank() -> attachedLabel
            attachedCount == 1 -> "1 attachment"
            else -> "$attachedCount attachments"
        }
        attachmentText.text = txt
        refreshComposerState()
    }

    fun hasAttachments(): Boolean = attachedCount > 0

    /** Fills the composer after a revert so the user can rewrite the message in place. */
    fun refillComposer(text: String) {
        suggestions?.dismiss()
        if (editingOrdinal >= 0 || editingBanner.visibility == View.VISIBLE) {
            editingOrdinal = -1
            editingOriginalText = ""
            editingBanner.visibility = View.GONE
        }
        val nextText = if (isPlaceholderNoise(text, lastNonBlankPlaceholder)) {
            if (currentConversationKey.isNotBlank()) drafts.remove(currentConversationKey)
            ""
        } else {
            text
        }
        editor.setText(nextText)
        editor.setSelection(editor.text.length)
        editor.requestFocus()
        editor.post {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
        refreshComposerState()
        scrollToBottomSoon()
    }

    private fun cancelEditing() {
        val hadText = editingBanner.visibility == View.VISIBLE
        editingOrdinal = -1
        editingOriginalText = ""
        editingBanner.visibility = View.GONE
        if (hadText && editor.text?.toString().orEmpty() != drafts[currentConversationKey].orEmpty()) {
            editor.setText("")
        }
        refreshComposerState()
    }

    /** Displays the cached snapshot immediately (last turn first), then prepends up to 3 turns. */
    fun showCachedSnapshot(raw: String) {
        if (raw.isBlank()) return
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        if (!acceptSnapshot(obj)) {
            return
        }
        cancelReveal()
        pendingLiveSnapshot = null
        lastSnapshotRaw = raw
        lastLiveSnapshotRaw = ""
        lastSnapshotObj = obj
        applySnapshotMeta(obj)
        val messages = obj.optJSONArray("messages") ?: JSONArray()
        val totalTurns = turnStarts(messages).size
        lastMessageCount = -1
        lastTurnCount = 0
        lastHeadSignature = ""
        lastTailSignature = ""
        noMoreOlder = false
        visibleLimit = 1
        hideNativeNewChatWelcome()
        if (webMessageMode) {
            nativeCacheVisible = true
            pullScroll.animate().cancel()
            pullScroll.alpha = 1f
            pullScroll.visibility = View.VISIBLE
            scrollHost.bringChildToFront(pullScroll)
        }
        renderSnapshot(obj, scrollToBottom = true, allowInWebMessageMode = webMessageMode)
        if (!webMessageMode && totalTurns > 1) {
            revealRunning = true
            scheduleRevealStep(2, totalTurns)
        }
    }

    private fun hideNativeCacheOverlay(animated: Boolean = true) {
        if (!nativeCacheVisible) return
        nativeCacheVisible = false
        if (nativeNewChatVisible) return
        pullScroll.animate().cancel()
        val finish = {
            if (!nativeCacheVisible && !nativeNewChatVisible) {
                pullScroll.visibility = View.GONE
                pullScroll.alpha = 1f
                messagesContainer.removeAllViews()
                welcomeGreeting = null
            }
        }
        if (!animated || pullScroll.visibility != View.VISIBLE) {
            finish()
            return
        }
        // Cross-fade cached copy into the live page (both anchored at the latest turn) so the
        // swap never jumps the reader's position.
        pullScroll.animate()
            .alpha(0f)
            .setDuration(180L)
            .setInterpolator(DecelerateInterpolator())
            .withEndAction { finish() }
            .start()
    }

    /** Immediately shows the preloaded welcome overlay (logo + greeting) aligned with the official new-chat page. */
    private fun showNativeNewChatWelcome() {
        nativeNewChatVisible = true
        nativeCacheVisible = false
        pullScroll.allowPull = false
        pullScroll.visibility = View.GONE
        messagesContainer.removeAllViews()
        welcomeGreeting = null
        newChatWelcomeGreeting.text = greetingText()
        newChatWelcomeOverlay.visibility = View.VISIBLE
        scrollHost.bringChildToFront(newChatWelcomeOverlay)
    }

    private fun hideNativeNewChatWelcome() {
        nativeNewChatVisible = false
        if (newChatWelcomeOverlay.visibility != View.GONE) {
            newChatWelcomeOverlay.visibility = View.GONE
        }
    }

    /** Called when the official new-chat page has rendered its own welcome overlay. */
    fun hidePreloadedNewChat() {
        hideNativeNewChatWelcome()
    }

    private fun cancelReveal() {
        revealRunning = false
        revealRunnable?.let { mainHandler.removeCallbacks(it) }
        revealRunnable = null
    }

    private fun scheduleRevealStep(nextLimit: Int, total: Int) {
        revealRunnable?.let { mainHandler.removeCallbacks(it) }
        val boundedTotal = total.coerceAtLeast(0)
        val target = minOf(nextLimit, boundedTotal, REVEAL_MAX_MESSAGES)
        if (coldRevealFinished(boundedTotal)) {
            finishReveal()
            return
        }
        val runnable = Runnable {
            revealRunnable = null
            if (!revealRunning) return@Runnable
            if (visibleLimit >= minOf(boundedTotal, REVEAL_MAX_MESSAGES)) {
                finishReveal()
                return@Runnable
            }
            visibleLimit = target.coerceAtLeast(visibleLimit)
            val snap = lastSnapshotObj
            if (snap != null) {
                renderSnapshot(snap, scrollToBottom = true)
            }
            val cappedTotal = minOf(boundedTotal, REVEAL_MAX_MESSAGES)
            if (visibleLimit < cappedTotal) {
                scheduleRevealStep(visibleLimit + 1, boundedTotal)
            } else {
                finishReveal()
            }
        }
        revealRunnable = runnable
        mainHandler.postDelayed(runnable, REVEAL_STEP_DELAY_MS)
    }

    private fun coldRevealFinished(total: Int): Boolean =
        visibleLimit >= minOf(total, REVEAL_MAX_MESSAGES)

    private fun finishReveal() {
        cancelReveal()
        val pending = pendingLiveSnapshot
        pendingLiveSnapshot = null
        if (!pending.isNullOrBlank()) {
            onSnapshot(pending)
        }
    }

    fun onSendResult(id: String, ok: Boolean) {
        if (id != pendingSendId) return
        pendingSendId = null
        sending = false
        val wasEdit = pendingEditId == id
        pendingEditId = null
        pendingEditOrdinal = -1
        val pendingTokens = pendingSendTokens
        pendingSendTokens = "[]"
        if (ok) {
            lastSendOkAt = SystemClock.uptimeMillis()
            hideNativeNewChatWelcome()
            pendingSendText = ""
            if (attachedCount > 0) setAttachedCount(0)
            if (wasEdit) {
                editingOrdinal = -1
                editingOriginalText = ""
                editingBanner.visibility = View.GONE
            }
        } else {
            if (editor.text.isNullOrEmpty() && pendingSendText.isNotEmpty()) {
                if (pendingTokens.isNotEmpty() && pendingTokens != "[]") {
                    ComposerTokenUtils.restoreTokens(editor, pendingSendText, pendingTokens)
                } else {
                    editor.setText(pendingSendText)
                    editor.setSelection(editor.text.length)
                }
            }
            if (wasEdit && editingOrdinal >= 0) {
                editingBanner.visibility = View.VISIBLE
            }
            Toast.makeText(context, "Failed to send message. Draft restored.", Toast.LENGTH_SHORT).show()
        }
        refreshComposerState()
        if (ok) {
            scrollToBottomSoon()
        }
    }

    /** Called from the shell bridge when the page's native selector options are scraped. */
    fun onSelectorOptions(raw: String) {
        if (raw.isBlank()) return
        try {
            val obj = JSONObject(raw)
            val sel = obj.optJSONObject("data") ?: obj
            applySelectorObject(sel)
        } catch (_: Exception) {
        }
    }

    fun applyPermissionPreset(preset: String) {
        val next = preset.trim()
        if (next.isNotEmpty()) permissionPreset = next
    }

    private fun applySelectorFromSnapshot(obj: JSONObject) {
        val sel = obj.optJSONObject("selector") ?: return
        applySelectorObject(sel)
    }

    private fun applySelectorObject(sel: JSONObject) {
        var changed = false

        val newSsh = ArrayList<Option>()
        val sshArr = sel.optJSONArray("sshHosts")
        if (sshArr != null) {
            for (i in 0 until sshArr.length()) {
                val o = sshArr.optJSONObject(i) ?: continue
                val label = o.optString("label", "").trim().ifEmpty { o.optString("name", "").trim() }
                if (label.isEmpty()) continue
                val sid = o.optString("id", "").trim().ifEmpty { "ssh:$label" }
                val sub = o.optString("subtitle", "").trim().ifEmpty { "Connect via SSH" }
                val opt = Option(sid, label, sub, "ssh")
                if (newSsh.none { it.id == opt.id || it.label == opt.label }) newSsh.add(opt)
            }
        }

        val reportedThis = sel.optString("machineLabel", "").trim()
        if (sel.optString("machineKind", "").equals("this", true) && reportedThis.isNotEmpty() && !reportedThis.equals("This Computer", true)) localDeviceName = reportedThis
        val newMachines = ArrayList<Option>()
        newMachines.add(Option("remote", "Remote", "Runs in a cloud environment", "remote"))
        newMachines.add(Option("this", localDeviceName.ifBlank { "This Computer" }, "Runs on this machine", "this"))
        val machinesArr = sel.optJSONArray("machines")
        if (machinesArr != null) {
            for (i in 0 until machinesArr.length()) {
                val m = machinesArr.optJSONObject(i) ?: continue
                val rawId = m.optString("id", "").trim()
                val label = m.optString("label", "").trim()
                if (label.isEmpty()) continue
                val kind = m.optString("kind", "").trim().lowercase()
                val low = label.lowercase()
                if (kind == "this" || rawId == "this" ||
                    low == "this computer" || low == "this" || low == "computer"
                ) {
                    if (label.isNotBlank() && !label.equals("This Computer", true) && !label.equals("this", true) && !label.equals("computer", true)) {
                        localDeviceName = label
                    }
                    continue
                }
                if (kind == "cloud" || kind == "remote" || rawId == "cloud" || rawId == "remote" ||
                    low == "cloud" || low == "remote"
                ) continue
                if (kind == "this" || kind == "computer" || rawId == "this" || rawId == "computer" ||
                    low == "this computer" || low == "this" || low == "computer"
                ) continue
                if (kind == "ssh" || rawId.startsWith("ssh:")) {
                    val sid = if (rawId.startsWith("ssh:")) rawId else "ssh:$label"
                    if (newSsh.none { it.id == sid || it.label == label }) {
                        newSsh.add(Option(sid, label, "Connect via SSH", "ssh"))
                    }
                    continue
                }
                val mid = if (rawId.isNotBlank() && !rawId.startsWith("machine:")) rawId else "machine:$label"
                if (newMachines.none { it.id == mid || it.label == label }) {
                    newMachines.add(Option(mid, label, "", kind.ifBlank { "machine" }))
                }
            }
        }
        if (newMachines != machineOptions) {
            machineOptions.clear()
            machineOptions.addAll(newMachines)
            changed = true
        }
        if (selectedMachineKind == "this" || selectedMachineId == "this") {
            selectedMachineLabel = localDeviceName.ifBlank { "This Computer" }
            selectedMachineKind = "this"
        }
        if (newSsh != sshOptions) {
            sshOptions.clear()
            sshOptions.addAll(newSsh)
            changed = true
        }

        if (!userPickedMachine) {
            if (selectedMachineId != "remote" || selectedMachineLabel != "Remote" || selectedMachineKind != "remote") {
                selectedMachineId = "remote"
                selectedMachineLabel = "Remote"
                selectedMachineKind = "remote"
                changed = true
            }
        } else {
            val known = newMachines + newSsh
            if (known.none { it.id == selectedMachineId || (it.label == selectedMachineLabel && it.label.isNotBlank()) }) {
                selectedMachineId = "remote"
                selectedMachineLabel = "Remote"
                selectedMachineKind = "remote"
                userPickedMachine = false
                changed = true
            }
        }

        val projectsArr = sel.optJSONArray("projects")
        if (projectsArr != null) {
            val nextProjects = ArrayList<Option>()
            for (i in 0 until projectsArr.length()) {
                val p = projectsArr.optJSONObject(i) ?: continue
                val label = p.optString("label", "").trim()
                if (label.isEmpty()) continue
                if (label.equals("No Project", true) || label.equals("No project", true)) continue
                val pid = p.optString("id", "").trim().ifEmpty { label }
                if (nextProjects.none { it.label == label }) nextProjects.add(Option(pid, label))
            }
            if (nextProjects != projectOptions) {
                projectOptions.clear()
                projectOptions.addAll(nextProjects)
                changed = true
            }
        }

        if (!userPickedProject) {
            val pl = sel.optString("projectLabel", "").trim()
            if (pl.isNotEmpty() && !pl.equals("Select project", true) && !pl.equals("Select Project", true)) {
                if (pl.equals("No Project", true) || pl.equals("No project", true)) {
                    if (selectedProjectId.isNotEmpty() || selectedProjectLabel != "No Project") {
                        selectedProjectId = ""
                        selectedProjectLabel = "No Project"
                        changed = true
                    }
                } else {
                    val pid = projectOptions.firstOrNull { it.label == pl }?.id ?: selectedProjectId.ifEmpty { pl }
                    if (selectedProjectLabel != pl || selectedProjectId != pid) {
                        selectedProjectId = pid
                        selectedProjectLabel = pl
                        changed = true
                    }
                }
            }
        }

        val branchesArr = sel.optJSONArray("branches")
        if (branchesArr != null) {
            val nextBranches = ArrayList<String>()
            nextBranches.add("main")
            for (i in 0 until branchesArr.length()) {
                val raw = branchesArr.opt(i)
                val name = when (raw) {
                    is String -> raw.trim()
                    is JSONObject -> raw.optString(
                        "label",
                        raw.optString("name", raw.optString("id", ""))
                    ).trim()
                    else -> ""
                }
                if (name.isEmpty()) continue
                if (nextBranches.none { it == name }) nextBranches.add(name)
            }
            if (nextBranches != branchOptions) {
                branchOptions.clear()
                branchOptions.addAll(nextBranches)
                changed = true
            }
        }
        if (selectedProjectId.isNotBlank()) {
            val sb = sel.optString("selectedBranch", "").trim()
            if (branchLockMain) {
                if (sb == "main" || sb.isEmpty()) {
                    if (selectedBranch != "main") {
                        selectedBranch = "main"
                        changed = true
                    }
                    if (sb == "main") branchLockMain = false
                } else if (selectedBranch != "main") {
                    selectedBranch = "main"
                    changed = true
                }
            } else if (!userPickedBranch && sb.isNotEmpty() && sb != selectedBranch) {
                selectedBranch = sb
                changed = true
            }
        } else if (selectedBranch != "main") {
            selectedBranch = "main"
            changed = true
        }
        if (selectedBranch.isBlank()) {
            selectedBranch = "main"
            changed = true
        }
        if (changed) updateSelectorUi()
    }

    // ---- Snapshot acceptance / rendering ---------------------------------------

    private fun acceptSnapshot(obj: JSONObject): Boolean {
        val rawMode = obj.optString("mode", "").trim().lowercase()
        val snapCid = obj.optString("conversationId", "").trim()
        val snapUrl = obj.optString("url", "")
        val hasConvView = obj.optBoolean("hasConversationView", false)
        val snapMode = when {
            rawMode == "conversation" || rawMode == "newchat" -> rawMode
            hasConvView -> "conversation"
            expectedMode == "conversation" -> "conversation"
            else -> "newchat"
        }
        if (expectedMode == "newchat") {
            if (snapMode == "newchat") return true
            val now = SystemClock.uptimeMillis()
            val justSent = !pendingSendId.isNullOrBlank() || now - lastSendOkAt < 4500L
            if (snapMode == "conversation" && snapCid.isNotBlank() && (justSent || hasConvView)) {
                expectedMode = "conversation"
                expectedConversationId = snapCid
                currentConversationKey = "conversation:$snapCid"
                selectorRow.visibility = View.GONE
                return true
            }
            return false
        }
        // expecting a specific conversation
        if (snapMode != "conversation") return false
        if (expectedConversationId.isNotBlank()) {
            if (snapCid.isNotBlank() && snapCid != expectedConversationId) return false
            if (snapCid.isBlank() && !snapUrl.contains(expectedConversationId)) {
                if (hasConvView) return false
            }
        } else if (snapCid.isNotBlank()) {
            expectedConversationId = snapCid
            currentConversationKey = "conversation:$snapCid"
        }
        return true
    }

    fun setContextUsage(pct: Double, text: String? = null) {
        val safe = if (pct.isNaN()) 0.0 else pct.coerceIn(0.0, 100.0)
        ringView.setPercent(safe.toFloat())
        contextText.text = if (!text.isNullOrBlank() && text.length <= 12 && text.contains("%")) {
            text
        } else {
            String.format(Locale.US, "%.1f%%", safe)
        }
        contextPill.visibility = View.VISIBLE
    }

    private fun applySnapshotMeta(obj: JSONObject) {
        working = obj.optBoolean("working", false)
        val ph = obj.optString("placeholder", "").trim()
        if (ph.isNotEmpty() && !isPlaceholderNoise(ph, null)) {
            lastNonBlankPlaceholder = ph
        }
        if (editor.hint?.toString() != lastNonBlankPlaceholder) {
            editor.hint = lastNonBlankPlaceholder
        }
        val preset = obj.optString("permissionPreset", "").trim()
        if (preset.isNotEmpty()) applyPermissionPreset(preset)

        val pct = obj.optDouble("contextPct", 0.0)
        val contextTextVal = obj.optString("contextText", "").trim()
        val safePct = if (pct.isNaN()) 0.0 else pct.coerceIn(0.0, 100.0)
        if (safePct > 0.0) {
            setContextUsage(safePct, contextTextVal)
        } else {
            val match = Regex("""([0-9]+(?:\.[0-9]+)?)\s*%""").find(contextTextVal)
            if (match != null) {
                val parsed = match.groupValues[1].toDoubleOrNull()
                if (parsed != null) setContextUsage(parsed)
            }
        }
        refreshComposerState()
    }

    fun onSnapshot(raw: String) {
        if (raw.isBlank()) return
        val obj = try {
            JSONObject(raw)
        } catch (_: Exception) {
            return
        }
        if (!acceptSnapshot(obj)) return
        if (nativeNewChatVisible && !obj.optBoolean("cached", false)) {
            val snapMode = obj.optString("mode", "").trim().lowercase()
            val snapMessages = obj.optJSONArray("messages")?.length() ?: 0
            val officialNewChatReady = expectedMode == "newchat" && snapMode == "newchat" &&
                obj.optBoolean("welcomeVisible", false) &&
                (obj.optBoolean("composerReady", false) || obj.optBoolean("composerPresent", false)) &&
                !obj.optBoolean("isConnecting", false) && !obj.optBoolean("isSignedOut", false)
            if (expectedMode != "newchat" || snapMode == "conversation" ||
                obj.optBoolean("hasConversationView", false) || snapMessages > 0 ||
                officialNewChatReady) {
                hideNativeNewChatWelcome()
            }
        }
        if (revealRunning) {
            pendingLiveSnapshot = raw
            return
        }
        val msgArr = obj.optJSONArray("messages") ?: JSONArray()
        if (msgArr.length() == 0 && lastMessageCount > 0 && expectedMode == "conversation") {
            // Ignore transient empty snapshots while the official page is re-rendering.
            return
        }
        if (raw == lastSnapshotRaw) return
        val wasCached = lastSnapshotObj?.optBoolean("cached", false) == true
        val liveAfterCache = wasCached && !obj.optBoolean("cached", false)
        if (webMessageMode && !obj.optBoolean("cached", false) && nativeCacheVisible) {
            hideNativeCacheOverlay()
        }
        lastSnapshotRaw = raw
        lastLiveSnapshotRaw = if (obj.optBoolean("cached", false)) "" else raw
        lastSnapshotObj = obj
        applySnapshotMeta(obj)
        renderSnapshot(obj, scrollToBottom = false, liveAfterCache = liveAfterCache)
    }

    private fun showPendingView() {
        messagesContainer.removeAllViews()
        welcomeGreeting = null
        lastMessageCount = -1
        lastTurnCount = 0
        lastTailSignature = ""
        lastHeadSignature = ""
        if (webMessageMode) {
            selectorRow.visibility = if (expectedMode == "newchat") View.VISIBLE else View.GONE
            updateSelectorUi()
            pullScroll.allowPull = false
            if (expectedMode == "newchat") {
                showNativeNewChatWelcome()
            } else {
                hideNativeNewChatWelcome()
                pullScroll.visibility = View.GONE
            }
            return
        }
        if (expectedMode == "newchat") {
            selectorRow.visibility = View.VISIBLE
            updateSelectorUi()
            val welcome = ConversationRenderer.buildWelcome(context, userFirstName)
            welcomeGreeting = findGreetingView(welcome)
            messagesContainer.addView(welcome)
        } else {
            selectorRow.visibility = View.GONE
            updateSelectorUi()
            messagesContainer.addView(
                ConversationRenderer.buildStatus(context, "Loading conversation…", true)
            )
        }
        pullScroll.allowPull = false
        pullScroll.post { pullScroll.scrollTo(0, 0) }
    }

    private fun findGreetingView(view: View?): TextView? {
        if (view is TextView) return view
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                val found = findGreetingView(view.getChildAt(i))
                if (found != null) return found
            }
        }
        return null
    }

    private fun messagePlainText(msg: JSONObject): String {
        val direct = msg.optString("text", "").trim()
        if (direct.isNotEmpty()) return direct.replace(Regex("\\s+"), " ").trim()
        val blocks = msg.optJSONArray("blocks") ?: return ""
        val sb = StringBuilder()
        for (i in 0 until blocks.length()) {
            val b = blocks.optJSONObject(i) ?: continue
            val runs = b.optJSONArray("runs")
            if (runs != null) {
                for (j in 0 until runs.length()) {
                    val r = runs.optJSONObject(j) ?: continue
                    val t = r.optString("t", "")
                    if (t.isNotEmpty()) sb.append(t)
                }
            } else {
                val t = b.optString("t", b.optString("text", ""))
                if (t.isNotEmpty()) sb.append(t)
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun messageSignature(msg: JSONObject?): String {
        if (msg == null) return ""
        val role = msg.optString("role", "")
        val plain = messagePlainText(msg)
        if (plain.isNotEmpty()) return "$role|${plain.hashCode()}|${plain.length}"
        val workingFlag = msg.optBoolean("working", false)
        val workedFor = msg.optString("workedFor", "")
        val workHash = msg.optJSONObject("work")?.toString()?.hashCode() ?: 0
        return "$role|empty|$workingFlag|$workedFor|$workHash"
    }

    private fun headSignature(messages: JSONArray): String =
        messageSignature(messages.optJSONObject(0))

    private fun tailSignature(messages: JSONArray): String =
        if (messages.length() == 0) "" else messageSignature(messages.optJSONObject(messages.length() - 1))

    private fun turnStarts(messages: JSONArray): IntArray {
        val starts = ArrayList<Int>()
        for (i in 0 until messages.length()) {
            val role = messages.optJSONObject(i)?.optString("role", "")?.trim()?.lowercase().orEmpty()
            if (i == 0 || role == "user") starts.add(i)
        }
        return IntArray(starts.size) { starts[it] }
    }

    private fun renderSnapshot(obj: JSONObject, scrollToBottom: Boolean = false, liveAfterCache: Boolean = false, allowInWebMessageMode: Boolean = false) {
        val rawMode = obj.optString("mode", "").trim().lowercase()
        val hasConvView = obj.optBoolean("hasConversationView", false)
        val mode = when {
            rawMode == "conversation" || rawMode == "newchat" -> rawMode
            hasConvView -> "conversation"
            expectedMode == "conversation" -> "conversation"
            else -> "newchat"
        }
        val isSignedOut = obj.optBoolean("isSignedOut", false)
        val isConnecting = obj.optBoolean("isConnecting", false)
        val messages = obj.optJSONArray("messages") ?: JSONArray()
        val total = messages.length()
        val turns = turnStarts(messages)
        val turnCount = turns.size
        val oldTurnCount = if (lastMessageCount >= 0) lastTurnCount else 0

        applySelectorFromSnapshot(obj)
        val showSelector = mode == "newchat" && total == 0 && !isSignedOut && !isConnecting
        selectorRow.visibility = if (showSelector) View.VISIBLE else View.GONE
        updateSelectorUi()

        if (webMessageMode && !allowInWebMessageMode) {
            lastMessageCount = total
            lastTurnCount = turnCount
            lastTailSignature = tailSignature(messages)
            lastHeadSignature = headSignature(messages)
            pullScroll.allowPull = false
            return
        }

        val newHead = headSignature(messages)
        val newTail = tailSignature(messages)
        val stick = isNearBottom()
        val firstRender = lastMessageCount < 0
        val delta = if (lastMessageCount >= 0) total - lastMessageCount else 0
        val grew = delta > 0
        val appended = grew && newTail != lastTailSignature

        if (appended && !liveAfterCache) {
            val added = (turnCount - oldTurnCount).coerceAtLeast(0)
            if (added > 0) visibleLimit = (visibleLimit + added).coerceAtMost(600)
        }
        if (visibleLimit < 1) visibleLimit = 1
        if (total == 0) visibleLimit = 1

        val shouldScrollBottom = scrollToBottom || firstRender || (appended && stick)
        var anchorTag: String? = null
        var anchorOffset = 0
        if (!shouldScrollBottom && messagesContainer.childCount > 0) {
            val sy = pullScroll.scrollY
            for (i in 0 until messagesContainer.childCount) {
                val ch = messagesContainer.getChildAt(i)
                if (ch.bottom > sy) {
                    val tag = ch.tag as? String
                    if (!tag.isNullOrBlank()) {
                        anchorTag = tag
                        anchorOffset = ch.top - sy
                    }
                    break
                }
            }
        }

        messagesContainer.removeAllViews()
        welcomeGreeting = null

        if (isSignedOut) {
            messagesContainer.addView(
                ConversationRenderer.buildStatus(context, "Sign in required to continue.", false)
            )
        } else if (isConnecting && total == 0) {
            messagesContainer.addView(
                ConversationRenderer.buildStatus(context, "Connecting to instance…", true)
            )
        } else if (total == 0) {
            if (mode == "newchat") {
                val welcome = ConversationRenderer.buildWelcome(context, userFirstName)
                welcomeGreeting = findGreetingView(welcome)
                messagesContainer.addView(welcome)
            } else {
                messagesContainer.addView(
                    ConversationRenderer.buildStatus(
                        context,
                        if (hasConvView) "No messages yet" else "Loading conversation…",
                        !hasConvView
                    )
                )
            }
        } else {
            val startTurn = if (turnCount > 0) (turnCount - visibleLimit).coerceAtLeast(0) else 0
            val startIdx = if (turnCount > 0) turns[startTurn] else 0
            val stableKeys = arrayOfNulls<String>(total)
            val seenFromEnd = HashMap<String, Int>()
            for (i in total - 1 downTo 0) {
                val sig = messageSignature(messages.optJSONObject(i))
                val n = seenFromEnd[sig] ?: 0
                seenFromEnd[sig] = n + 1
                stableKeys[i] = "$currentConversationKey|sig:$sig|fe:$n"
            }
            val userOrdinals = IntArray(total)
            val assistantOrdinals = IntArray(total)
            var uCount = 0
            var aCount = 0
            for (i in 0 until total) {
                val m = messages.optJSONObject(i) ?: continue
                if (m.optString("role", "").equals("user", ignoreCase = true)) {
                    userOrdinals[i] = uCount++
                } else {
                    assistantOrdinals[i] = aCount++
                }
            }
            val bubbleWidth = maxBubbleWidthPx()
            val onCopy: (String) -> Unit = { t ->
                ConversationRenderer.copyToClipboard(context, t)
                Toast.makeText(context, "Copied", Toast.LENGTH_SHORT).show()
            }
            val onReview: (Int) -> Unit = { idx -> listener?.onReviewRequested(idx) }
            for (i in startIdx until total) {
                val msg = messages.optJSONObject(i) ?: continue
                val role = msg.optString("role", "").trim().lowercase()
                val text = msg.optString("text", "")
                val rowView: View = if (role == "user") {
                    val ordinal = userOrdinals[i]
                    ConversationRenderer.buildUserMessage(
                        context,
                        msg,
                        bubbleWidth,
                        onCopy,
                        onRevert = { listener?.onRevertMessage(ordinal, text) },
                        onEdit = { beginEditingMessage(text, ordinal) }
                    )
                } else {
                    val msgKey = "$currentConversationKey:m$i"
                    ConversationRenderer.buildAssistantMessage(
                        context,
                        msg,
                        onCopy,
                        onReview,
                        msgKey = msgKey,
                        expandState = workExpandState,
                        onOpenFile = { meta ->
                            val fp = meta.optString("fullPath", "")
                            listener?.onOpenFile(
                                fp.ifBlank { meta.optString("uri", "") },
                                meta.optString("name", ""),
                                meta.optInt("added", 0),
                                meta.optInt("removed", 0),
                                meta.optString("cwd", "")
                            )
                        }
                    )
                }
                rowView.tag = stableKeys[i] ?: "$currentConversationKey|pos:${total - 1 - i}"
                messagesContainer.addView(rowView)
            }
        }

        lastMessageCount = total
        lastTurnCount = turnCount
        lastTailSignature = newTail
        lastHeadSignature = newHead

        pullScroll.allowPull = expectedMode == "conversation" && mode == "conversation" &&
            total > 0 && !noMoreOlder
        pullScroll.loadingOlderActive = loadingOlder

        if (shouldScrollBottom) {
            scrollToBottomSoon()
        } else {
            val restoreTag = anchorTag
            if (restoreTag != null) {
                val restoreOffset = anchorOffset
                val applyAnchor = Runnable {
                    val target = messagesContainer.findViewWithTag<View>(restoreTag)
                    if (target != null) {
                        val desired = (target.top - restoreOffset).coerceAtLeast(0)
                        pullScroll.scrollTo(0, desired)
                    }
                }
                messagesContainer.addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
                    override fun onLayoutChange(
                        v: View, left: Int, top: Int, right: Int, bottom: Int,
                        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
                    ) {
                        messagesContainer.removeOnLayoutChangeListener(this)
                        applyAnchor.run()
                    }
                })
                messagesContainer.post(applyAnchor)
            }
        }

        if (olderChainActive && total != olderCatchupBaseRawCount) {
            olderCatchupBaseRawCount = total
            if (turnCount >= visibleLimit || !obj.optBoolean("hasOlder", false)) {
                olderChainActive = false
            } else {
                mainHandler.postDelayed({ startOlderCatchup() }, 180L)
            }
        }
    }

    private fun beginEditingMessage(text: String, ordinal: Int) {
        suggestions?.dismiss()
        editingOrdinal = ordinal
        editingOriginalText = text
        editingBannerText.text = "Editing message"
        editingBanner.visibility = View.VISIBLE
        editor.setText(text)
        editor.setSelection(editor.text.length)
        editor.requestFocus()
        editor.post {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            imm?.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT)
        }
        refreshComposerState()
        scrollToBottomSoon()
    }

    private fun refreshComposerState() {
        val hasText = editor.text?.toString()?.trim()?.isNotEmpty() == true
        val hasContent = hasText || attachedCount > 0
        sendBtn.state = when {
            sending -> ComposerActionButton.State.SENDING
            working && hasContent -> ComposerActionButton.State.READY
            working -> ComposerActionButton.State.STOP
            hasContent -> ComposerActionButton.State.READY
            else -> ComposerActionButton.State.EMPTY
        }
    }

    private fun enqueueDraft() {
        if (sending) return
        val text = editor.text?.toString().orEmpty().trim()
        if (text.isEmpty() || listener == null) return
        val id = "qe-${++sendSeq}"
        suggestions?.dismiss()
        if (currentConversationKey.isNotBlank()) drafts.remove(currentConversationKey)
        editor.setText("")
        refreshComposerState()
        listener?.onEnqueueMessage(id, text)
        scrollToBottomSoon()
    }

    fun editQueuedMessage(text: String, onAccepted: () -> Unit) {
        val current = editor.text?.toString().orEmpty().trim()
        if (current.isEmpty()) {
            editor.setText(text)
            editor.setSelection(editor.text.length)
            editor.requestFocus()
            refreshComposerState()
            onAccepted()
            return
        }
        android.app.AlertDialog.Builder(context)
            .setTitle("Edit queued message")
            .setMessage("Composer already has text.")
            .setPositiveButton("Replace") { _, _ ->
                editor.setText(text)
                editor.setSelection(editor.text.length)
                refreshComposerState()
                onAccepted()
            }
            .setNeutralButton("Append") { _, _ ->
                val next = if (current.isEmpty()) text else "$current $text"
                editor.setText(next)
                editor.setSelection(editor.text.length)
                refreshComposerState()
                onAccepted()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun submitDraft() {
        suggestions?.dismiss()
        if (sending) return
        val raw = editor.text?.toString().orEmpty()
        val text = raw.trim()
        if (text.isEmpty() && attachedCount <= 0) return
        if (listener == null) return
        val editable = editor.text
        val tokensArr = if (editable != null) ComposerTokenUtils.collectTokens(editable) else JSONArray()
        val trimOffset = raw.length - raw.trimStart().length
        for (i in 0 until tokensArr.length()) {
            val o = tokensArr.optJSONObject(i) ?: continue
            val st = (o.optInt("start") - trimOffset).coerceIn(0, text.length)
            val en = (o.optInt("end") - trimOffset).coerceIn(st, text.length)
            o.put("start", st)
            o.put("end", en)
        }
        val tokensJson = tokensArr.toString()
        pendingSendTokens = tokensJson
        val id = "ol-${++sendSeq}"
        val isEditing = editingOrdinal >= 0
        pendingSendId = id
        pendingSendText = text
        sending = true
        if (isEditing) {
            pendingEditId = id
            pendingEditOrdinal = editingOrdinal
        } else {
            pendingEditId = null
            pendingEditOrdinal = -1
        }
        if (currentConversationKey.isNotBlank()) drafts[currentConversationKey] = ""
        editor.setText("")
        refreshComposerState()
        if (isEditing) {
            listener?.onEditMessage(id, editingOrdinal, text)
        } else {
            listener?.onSendMessageWithTokens(id, text, tokensJson)
        }
        scrollToBottomSoon()
    }

    private fun maxBubbleWidthPx(): Int {
        val screen = resources.displayMetrics.widthPixels
        return (screen * 0.78f).toInt().coerceAtLeast(dp(160f))
    }

    private fun isNearBottom(): Boolean {
        if (messagesContainer.childCount == 0) return true
        val last = messagesContainer.getChildAt(messagesContainer.childCount - 1)
        val viewportBottom = pullScroll.scrollY + pullScroll.height
        return viewportBottom >= last.bottom - dp(120f)
    }

    private fun scrollToBottomSoon() {
        if (webMessageMode && !nativeCacheVisible) return
        val apply = Runnable {
            if (pullOffset > 0f || loadingOlder) return@Runnable
            val target = (messagesContainer.height - pullScroll.height).coerceAtLeast(0)
            pullScroll.scrollTo(0, target)
        }
        pullScroll.post(apply)
        messagesContainer.post(apply)
    }

    // ---- Pull-down older messages ---------------------------------------------

    private fun setPullOffset(offset: Float) {
        val maxPull = dp(130f).toFloat()
        val next = offset.coerceIn(0f, maxPull)
        pullOffset = next
        pullScroll.animate().cancel()
        pullScroll.translationY = next
        if (next <= 0.5f) {
            if (!loadingOlder) {
                pullRing.animate().cancel()
                pullRing.translationY = 0f
                pullRing.visibility = View.GONE
                pullRing.resetRing()
            }
            return
        }
        pullRing.animate().cancel()
        pullRing.visibility = View.VISIBLE
        pullRing.alpha = 1f
        pullRing.translationY = ((next - dp(32f)) * 0.5f).coerceAtLeast(0f)
        if (!loadingOlder) {
            pullRing.setPullProgress(next / dp(70f).toFloat())
        }
    }

    private fun triggerOlderLoad() {
        if (loadingOlder || noMoreOlder || expectedMode != "conversation" || lastMessageCount <= 0 || listener == null) {
            animatePullBack()
            return
        }
        loadingOlder = true
        pullScroll.loadingOlderActive = true
        pullRing.visibility = View.VISIBLE
        pullRing.alpha = 1f
        pullRing.setPullProgress(1f)
        pullRing.startSpin()
        pullOffset = dp(70f).toFloat()
        pullScroll.animate().cancel()
        pullScroll.animate().translationY(dp(44f).toFloat()).setDuration(140L).start()
        pullRing.animate().cancel()
        pullRing.animate().translationY(dp(6f).toFloat()).setDuration(140L).start()
        listener?.onLoadOlder()
    }

    private fun animatePullBack() {
        pullOffset = 0f
        pullRing.stopSpin()
        pullRing.resetRing()
        pullScroll.animate().cancel()
        pullScroll.animate().translationY(0f).setDuration(160L).start()
        pullRing.animate().cancel()
        pullRing.animate().translationY(0f).setDuration(140L).withEndAction {
            if (!loadingOlder && pullOffset <= 0f) pullRing.visibility = View.GONE
        }.start()
    }

    fun onOlderLoadFinished(ok: Boolean) {
        val wasLoading = loadingOlder
        val wasCatchup = olderCatchupInFlight
        olderCatchupInFlight = false
        loadingOlder = false
        pullScroll.loadingOlderActive = false
        pullOffset = 0f
        pullRing.stopSpin()
        pullRing.resetRing()
        pullScroll.animate().cancel()
        pullScroll.animate().translationY(0f).setDuration(150L).start()
        pullRing.animate().cancel()
        pullRing.animate().translationY(0f).setDuration(130L).withEndAction {
            if (!loadingOlder) pullRing.visibility = View.GONE
        }.start()
        if (!wasLoading) return
        if (ok) {
            noMoreOlder = false
            if (!wasCatchup) {
                visibleLimit = (visibleLimit + OLDER_PAGE_SIZE).coerceAtMost(600)
                if (visibleLimit > lastTurnCount) {
                    olderChainActive = true
                    olderCatchupBaseRawCount = lastMessageCount
                } else {
                    olderChainActive = false
                }
            }
            val snap = lastSnapshotObj
            if (snap != null) {
                renderSnapshot(snap, scrollToBottom = false)
            } else {
                val raw = lastLiveSnapshotRaw.ifBlank { lastSnapshotRaw }
                if (raw.isNotBlank()) onSnapshot(raw)
            }
        } else {
            olderChainActive = false
            noMoreOlder = true
            pullScroll.allowPull = false
        }
    }

    private fun startOlderCatchup() {
        if (!olderChainActive || loadingOlder || noMoreOlder || expectedMode != "conversation" ||
            lastMessageCount <= 0 || listener == null
        ) return
        olderCatchupInFlight = true
        loadingOlder = true
        pullScroll.loadingOlderActive = true
        pullRing.visibility = View.VISIBLE
        pullRing.alpha = 1f
        pullRing.setPullProgress(1f)
        pullRing.startSpin()
        listener?.onLoadOlder()
    }

    private inner class PullAtTopScrollView(context: Context) : ScrollView(context), ScrollForwardTarget {
        var allowPull: Boolean = false
        var loadingOlderActive: Boolean = false

        private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
        private val triggerOffset = dp(70f).toFloat()
        private var downRawX = 0f
        private var downRawY = 0f
        private var touchActive = false
        private var ownPulling = false

        private fun maxScrollY(): Int {
            if (childCount == 0) return 0
            val content = getChildAt(0).height
            val viewport = height - paddingTop - paddingBottom
            return (content - viewport).coerceAtLeast(0)
        }

        private fun scrollSelf(dy: Float): Float {
            if (abs(dy) < 0.01f) return 0f
            val maxScroll = maxScrollY()
            if (maxScroll <= 0) return dy
            val before = scrollY
            val target = (before + dy).roundToInt().coerceIn(0, maxScroll)
            if (target != before) scrollTo(0, target)
            return dy - (target - before).toFloat()
        }

        private fun canBeginOwnPull(): Boolean =
            allowPull && !loadingOlderActive && !ownPulling && scrollY <= 0 && pullOffset <= 0.01f

        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    touchActive = true
                    ownPulling = false
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ownPulling && scrollY > 0) {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                    }
                    if (touchActive && canBeginOwnPull()) {
                        val dy = ev.rawY - downRawY
                        val dx = abs(ev.rawX - downRawX)
                        if (dy > touchSlop && dy > dx) {
                            ownPulling = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            setPullOffset((dy - touchSlop) * PULL_DAMPING)
                            return true
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    touchActive = false
                }
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: MotionEvent): Boolean {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    touchActive = true
                    ownPulling = false
                    return super.onTouchEvent(ev)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!ownPulling && scrollY > 0) {
                        downRawX = ev.rawX
                        downRawY = ev.rawY
                    }
                    if (touchActive && canBeginOwnPull()) {
                        val dy = ev.rawY - downRawY
                        val dx = abs(ev.rawX - downRawX)
                        if (dy > touchSlop && dy > dx) {
                            ownPulling = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                        }
                    }
                    if (ownPulling) {
                        val dy = ev.rawY - downRawY
                        setPullOffset((dy - touchSlop) * PULL_DAMPING)
                        return true
                    }
                    return super.onTouchEvent(ev)
                }
                MotionEvent.ACTION_UP -> {
                    if (ownPulling) {
                        ownPulling = false
                        touchActive = false
                        if (allowPull && !loadingOlderActive && pullOffset >= triggerOffset) {
                            triggerOlderLoad()
                        } else {
                            animatePullBack()
                        }
                        return true
                    }
                    touchActive = false
                    return super.onTouchEvent(ev)
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (ownPulling) {
                        ownPulling = false
                        touchActive = false
                        animatePullBack()
                        return true
                    }
                    touchActive = false
                    return super.onTouchEvent(ev)
                }
            }
            return super.onTouchEvent(ev)
        }

        override fun forwardScroll(dy: Float): Float {
            if (abs(dy) < 0.01f) return 0f
            if (dy < 0f) {
                if (loadingOlderActive) return dy
                if (pullOffset > 0f) {
                    if (!allowPull) {
                        setPullOffset(0f)
                        return dy
                    }
                    setPullOffset(pullOffset + (-dy) * PULL_DAMPING)
                    return 0f
                }
                if (scrollY <= 0 && allowPull) {
                    setPullOffset((-dy) * PULL_DAMPING)
                    return 0f
                }
                return scrollSelf(dy)
            }
            if (pullOffset > 0f) {
                val used = minOf(pullOffset, dy)
                setPullOffset(pullOffset - used)
                val left = dy - used
                if (left <= 0.01f) return 0f
                return scrollSelf(left)
            }
            return scrollSelf(dy)
        }

        override fun forwardFling(dy: Float) {
            if (abs(dy) < 0.5f) return
            if (dy < 0f) {
                if (loadingOlderActive) return
                if (pullOffset > 0f) {
                    if (allowPull && pullOffset >= triggerOffset) triggerOlderLoad() else animatePullBack()
                }
                return
            }
            val maxScroll = maxScrollY()
            if (maxScroll <= 0 || scrollY >= maxScroll) return
            val v = (dy * 60f).toInt().coerceIn(150, 12000)
            if (v > 0) fling(v)
        }

        override fun onForwardGestureEnd() {
            if (ownPulling) return
            if (!loadingOlder && !loadingOlderActive && pullOffset > 0f) {
                if (allowPull && pullOffset >= triggerOffset) triggerOlderLoad() else animatePullBack()
            }
        }

        override fun onForwardGestureCancel() {
            if (ownPulling) return
            if (!loadingOlder && loadOlderGuardForCancel()) {
                if (pullOffset > 0f) animatePullBack()
            }
        }

        private fun loadOlderGuardForCancel(): Boolean = !loadingOlderActive
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        super.onLayout(changed, l, t, r, b)
        if (webLoadingMask.visibility == View.VISIBLE) updateLoadingMaskFullBleed()
    }

    override fun onDetachedFromWindow() {
        resetWebLoadingMask()
        super.onDetachedFromWindow()
    }

    private companion object {
        private const val DEFAULT_PLACEHOLDER = "What is thy will, my Queen?"
        private const val REVEAL_MAX_MESSAGES = 3
        private const val REVEAL_STEP_DELAY_MS = 130L
        private const val OLDER_PAGE_SIZE = 3
        private const val PULL_DAMPING = 0.52f
    }
}
