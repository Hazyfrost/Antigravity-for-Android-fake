package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Path
import android.graphics.RectF
import android.os.SystemClock
import android.view.Choreographer
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Host for the shared-element Conversations -> Profile transition.
 * Layer 0: ProfileView, Layer 1: ConversationsView (MeowView is another normal child),
 * Layer 2: shared avatar overlay added last.
 *
 * All anchor/avatar math uses host content coordinates (origin = padded content top-left,
 * so gapTop = 0f).
 */
internal class ConversationProfileTransitionLayout(context: Context) : FrameLayout(context) {
    companion object {
        const val DAMPING_C_DP = 320f       // rubber-band C
        const val BASE_THRESH_DP = 140f     // base D_thresh
        const val OVER_MAX_FACTOR = 1.35f   // d_overMax = 1.35 * d_target
        const val OVER_K_DP = 60f           // overpull soft-limit K
        const val CORNER_RADIUS_DP = 28f
        const val CARD_MAX_ELEVATION_DP = 2.5f
        const val SHARED_AVATAR_Z_LIFT_DP = 16f
        const val CARD_SCALE_TOP = 0.965f
        const val CARD_SCALE_OVER = 0.945f
        const val FLICK_VELOCITY_DP_S = 800f
        const val FLICK_MIN_D_DP = 60f
        const val CARD_DRAG_GAIN = 1.15f
        const val REVERSE_COMMIT_SCREEN_FRACTION = 0.25f
        const val STATUS_BLEND_DP = 24f
        const val CLICK_DURATION_MS = 340L
        const val REVERSE_DURATION_MS = 340L
        const val ENTER_SLIDE_MS = 360L
        const val ENTER_DAMPING = 0.75f
        const val CANCEL_DAMPING = 0.85f
        const val SPRING_STIFFNESS = 360f
    }

    private enum class State {
        IDLE, DRAGGING, SETTLE_CANCEL, SETTLE_ENTER, CLICK_ENTER, PROFILE, REVERSE,
        REVERSE_DRAG, REVERSE_SETTLE_CANCEL, REVERSE_SETTLE_COMMIT
    }
    private enum class Phase { IDLE, DRAG, CANCEL, ENTER, CLICK, REVERSE }

    private class ScalarSpring(
        var value: Float,
        var velocity: Float,
        var target: Float,
        private val stiffness: Float = SPRING_STIFFNESS,
        private val dampingRatio: Float = ENTER_DAMPING
    ) {
        fun step(dt: Float): Boolean {
            val clamped = dt.coerceIn(0f, 0.032f)
            val omega = sqrt(stiffness)
            val damping = 2f * dampingRatio * omega
            var remaining = clamped
            val maxSubstep = 1f / 120f
            while (remaining > 0f) {
                val h = min(remaining, maxSubstep)
                val accel = -stiffness * (value - target) - damping * velocity
                velocity += accel * h
                value += velocity * h
                remaining -= h
            }
            if (abs(value - target) < 0.5f && abs(velocity) < 8f) {
                value = target
                velocity = 0f
                return true
            }
            return false
        }
    }

    var palette: ShellPalette = ShellPalette.originalLightPalette()
        set(value) {
            field = value
            if (state == State.IDLE || state == State.PROFILE) {
                setBackgroundColor(if (state == State.PROFILE) value.background else Color.WHITE)
            }
        }

    var onNavBarTransform: ((visible: Boolean, dyPx: Float, alpha: Float, interactive: Boolean) -> Unit)? = null
    var onProfileEntered: (() -> Unit)? = null
    var onExitCompleted: (() -> Unit)? = null
    var onAbortToConversations: (() -> Unit)? = null
    var onTransitionBusyChanged: ((busy: Boolean) -> Unit)? = null

    private var profileView: ProfileView? = null
    private var conversationsView: ConversationsView? = null
    private var sharedLayer: FrameLayout? = null
    private var sharedAvatar: SharedAvatarView? = null
    private var sharedRingLoopStartMs: Long = 0L
    private var sharedRingLoopActive: Boolean = false

    private var state: State = State.IDLE
    private var gestureEnabled: Boolean = true
    private var anchorsReady: Boolean = false
    private var outlineRadiusPx: Float = 0f

    // Dynamic metrics in host content coordinates.
    private var x0: Float = 0f
    private var y0: Float = 0f
    private var d0: Float = 1f
    private var xt: Float = 0f
    private var yt: Float = 0f
    private var dTarget: Float = 1f
    private var dOverMax: Float = 1f
    private var gapTop: Float = 0f
    private var dEscape: Float = 0f
    private var dThresh: Float = 1f
    private var kPx: Float = 1f
    private var outerBase: Float = 1f
    private var ringRatio: Float = 156f / 126f
    private var totalSlide: Float = 0f

    // Gesture state.
    private var velocityTracker: VelocityTracker? = null
    private val touchSlop: Float = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private var downX: Float = 0f
    private var downY: Float = 0f
    private var lastDragDy: Float = 0f
    private var lastD: Float = 0f
    private var hapticArmed: Boolean = true

    // Animation state.
    private val frameCallback = Choreographer.FrameCallback { frameTimeNanos -> onFrame(frameTimeNanos) }
    private var lastFrameNanos: Long = 0L
    private var cancelSpring: ScalarSpring? = null
    private var enterX: ScalarSpring? = null
    private var enterY: ScalarSpring? = null
    private var enterD: ScalarSpring? = null
    private var cardStartD: Float = 0f
    private var cardEndD: Float = 0f
    private var cardElapsed: Float = 0f
    private var contentElapsed: Float = 0f
    private var clickElapsed: Float = 0f
    private var reverseElapsed: Float = 0f
    private var revDownX: Float = 0f
    private var revDownY: Float = 0f
    private var revTracking: Boolean = false
    private var revLastRawDy: Float = 0f
    private var revLastD: Float = 0f
    private var revCommitDist: Float = 1f
    private var revHapticArmed: Boolean = true
    private var revSpring: ScalarSpring? = null
    private var commitStartCardD: Float = 0f

    private val anchorChangeListener = OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        if (!isTransitionBusy()) refreshAnchors()
    }
    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        if (!isTransitionBusy()) refreshAnchors()
    }

    private val cardOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            val w = view.width
            val h = view.height
            if (w <= 0 || h <= 0) return
            val r = outlineRadiusPx
            if (r <= 0.5f) {
                outline.setRect(0, 0, w, h)
            } else {
                val path = Path()
                path.addRoundRect(
                    RectF(0f, 0f, w.toFloat(), h.toFloat()),
                    floatArrayOf(r, r, r, r, 0f, 0f, 0f, 0f),
                    Path.Direction.CW
                )
                outline.setPath(path)
            }
        }
    }

    init {
        clipChildren = false
        clipToPadding = false
        setWillNotDraw(false)
        setBackgroundColor(Color.WHITE)
    }

    fun attach(profileView: ProfileView, conversationsView: ConversationsView) {
        this.profileView = profileView
        this.conversationsView = conversationsView
        profileView.visibility = INVISIBLE
        profileView.setTransitionLayerContent(0f, 1f, 0f)
        profileView.setNativeAvatarVisible(false)
        profileView.resetScrollForTransition()
        conversationsView.setSourceAvatarVisible(true)
        conversationsView.outlineProvider = cardOutlineProvider
        conversationsView.clipToOutline = false
        conversationsView.scaleY = 1f

        val sharedZ = dp(CARD_MAX_ELEVATION_DP + SHARED_AVATAR_Z_LIFT_DP)
        val layer = FrameLayout(context).apply {
            clipChildren = false
            clipToPadding = false
            elevation = 0f
            translationZ = sharedZ
            outlineProvider = null
            clipToOutline = false
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = INVISIBLE
        }
        val avatar = SharedAvatarView(context).apply {
            layoutParams = FrameLayout.LayoutParams(1, 1, Gravity.TOP or Gravity.START)
            elevation = 0f
            translationZ = sharedZ
            outlineProvider = null
            clipToOutline = false
        }
        layer.addView(avatar)
        addView(layer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        layer.bringToFront()
        sharedLayer = layer
        sharedAvatar = avatar
        sharedRingLoopActive = false
        sharedRingLoopStartMs = 0L

        conversationsView.getSourceAvatarCircleView()?.addOnLayoutChangeListener(anchorChangeListener)
        profileView.getTargetAvatarCircleView()?.addOnLayoutChangeListener(anchorChangeListener)
        profileView.getTargetAvatarRingView()?.addOnLayoutChangeListener(anchorChangeListener)
        viewTreeObserver.addOnGlobalLayoutListener(globalLayoutListener)
        refreshAnchors()
    }

    fun setGestureEnabled(enabled: Boolean) {
        gestureEnabled = enabled
    }

    fun isTransitionBusy(): Boolean = state != State.IDLE && state != State.PROFILE

    fun isShowingProfileStable(): Boolean = state == State.PROFILE

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (state == State.IDLE && !isTransitionBusy()) refreshAnchors()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility != VISIBLE && state != State.IDLE && state != State.PROFILE) {
            abortToConversations()
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        cancelFrameLoop()
        stopRingPlayback()
        recycleVelocityTracker()
    }

    fun refreshAnchors() {
        val profile = profileView ?: return
        val conversations = conversationsView ?: return
        val avatar = sharedAvatar ?: return
        val source = conversations.getSourceAvatarCircleView() ?: return
        val target = profile.getTargetAvatarCircleView() ?: return
        if (source.width <= 0 || source.height <= 0 ||
            target.width <= 0 || target.height <= 0 ||
            width <= 0 || height <= 0
        ) {
            anchorsReady = false
            return
        }
        val hostLoc = IntArray(2)
        getLocationInWindow(hostLoc)
        val contentOriginX = hostLoc[0] + paddingLeft
        val contentOriginY = hostLoc[1] + paddingTop
        val sourceRect = rectInContent(source, contentOriginX, contentOriginY)
        val targetRect = rectInContent(target, contentOriginX, contentOriginY)

        x0 = sourceRect.centerX()
        y0 = sourceRect.centerY()
        d0 = minOf(sourceRect.width(), sourceRect.height())
        xt = targetRect.centerX()
        yt = targetRect.centerY()
        dTarget = minOf(targetRect.width(), targetRect.height())
        val ring = profile.getTargetAvatarRingView()
        ringRatio = if (ring != null && targetRect.width() > 0f) {
            ring.width.toFloat() / maxOf(1f, targetRect.width())
        } else {
            156f / 126f
        }
        dOverMax = OVER_MAX_FACTOR * dTarget
        gapTop = 0f
        dEscape = 2f * (y0 - gapTop)
        dThresh = maxOf(dp(BASE_THRESH_DP), dTarget + dp(32f), dEscape + dp(48f))
        kPx = dp(OVER_K_DP)
        outerBase = dOverMax * ringRatio
        totalSlide = (height - paddingTop - paddingBottom).toFloat() + dp(32f)
        revCommitDist = maxOf(1f, height * REVERSE_COMMIT_SCREEN_FRACTION)
        anchorsReady = dTarget > 0f && d0 > 0f
        if (!anchorsReady) return

        val size = ceil(outerBase).toInt().coerceAtLeast(1)
        val lp = avatar.layoutParams
        if (lp == null || lp.width != size || lp.height != size) {
            if (isInLayout || isTransitionBusy()) {
                post { refreshAnchors() }
                return
            }
            avatar.layoutParams = FrameLayout.LayoutParams(size, size, Gravity.TOP or Gravity.START)
            avatar.requestLayout()
        }
        val sourceColors = conversations.snapshotAvatarSourceColors()
        avatar.configure(
            profile.snapshotAvatarVisual(),
            sourceColors.first,
            sourceColors.second,
            dOverMax,
            outerBase,
            dTarget
        )
    }

    /** Re-applies the latest profile bitmap/visual without disturbing transition geometry. */
    internal fun refreshSharedAvatarVisual() {
        val profile = profileView ?: return
        val avatar = sharedAvatar ?: return
        val sourceColors = conversationsView?.snapshotAvatarSourceColors() ?: return
        avatar.configure(
            profile.snapshotAvatarVisual(),
            sourceColors.first,
            sourceColors.second,
            dOverMax,
            outerBase,
            dTarget
        )
    }

    // --- Formula helpers (all px) ---

    private fun dp(v: Float): Float = v * resources.displayMetrics.density
    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t
    private fun clamp01(v: Float): Float = v.coerceIn(0f, 1f)
    private fun smoothstep(t: Float): Float {
        val c = clamp01(t)
        return c * c * (3f - 2f * c)
    }
    private fun easeOutCubic(t: Float): Float {
        val c = clamp01(t)
        return 1f - (1f - c).pow(3)
    }
    private fun easeInOutCubic(t: Float): Float {
        val c = clamp01(t)
        return if (c < 0.5f) 4f * c * c * c else 1f - (-2f * c + 2f).pow(3) / 2f
    }
    private fun blendColor(from: Int, to: Int, t: Float): Int {
        val f = clamp01(t)
        val a = lerp(((from ushr 24) and 0xFF).toFloat(), ((to ushr 24) and 0xFF).toFloat(), f).toInt()
        val r = lerp(((from ushr 16) and 0xFF).toFloat(), ((to ushr 16) and 0xFF).toFloat(), f).toInt()
        val g = lerp(((from ushr 8) and 0xFF).toFloat(), ((to ushr 8) and 0xFF).toFloat(), f).toInt()
        val b = lerp((from and 0xFF).toFloat(), (to and 0xFF).toFloat(), f).toInt()
        return (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    private fun rubberD(dy: Float, c: Float = dp(DAMPING_C_DP)): Float =
        if (dy <= 0f) 0f else dy * c / (dy + c)

    private fun cardProps(cardD: Float): Pair<Float, Float> {
        val cp = clamp01(cardD / maxOf(1f, dThresh))
        val radius = dp(CORNER_RADIUS_DP) * cp
        val scaleX = if (cardD <= dThresh) {
            lerp(1f, CARD_SCALE_TOP, cp)
        } else {
            lerp(CARD_SCALE_TOP, CARD_SCALE_OVER, clamp01((cardD - dThresh) / dp(180f)))
        }
        return radius to scaleX
    }

    private fun navAlpha(cardD: Float): Float = 1f - smoothstep((cardD - dThresh) / dp(180f))

    /** Returns (x, y, diameter) for the given driven avatar distance D. */
    private fun avatarGeometryFor(avatarD: Float): Triple<Float, Float, Float> {
        val d = avatarD.coerceAtLeast(0f)
        val p = clamp01(d / maxOf(1f, dThresh))
        val x = x0 + (xt - x0) * easeOutCubic(p)
        val y: Float
        val diameter: Float
        when {
            d <= dEscape -> {
                y = y0
                diameter = d0
            }
            d <= dThresh -> {
                val q = clamp01((d - dEscape) / maxOf(1f, dThresh - dEscape))
                y = d / 2f
                diameter = d0 + (dTarget - d0) * q
            }
            else -> {
                val over = d - dThresh
                y = d / 2f
                val raw = dTarget + (dOverMax - dTarget) * (over / (over + kPx))
                diameter = min(raw, d - dp(16f)).coerceAtLeast(1f)
            }
        }
        return Triple(x, y, diameter)
    }

    /** GPU-property scene application only; never requests layout during transitions. */
    private fun applyScene(
        cardD: Float,
        cardAlpha: Float,
        avatarX: Float,
        avatarY: Float,
        avatarDiam: Float,
        profileProgress: Float,
        phase: Phase
    ) {
        val conversations = conversationsView ?: return
        val profile = profileView ?: return
        val cp = clamp01(cardD / maxOf(1f, dThresh))
        val (radius, cardScaleX) = cardProps(cardD)
        conversations.translationY = cardD
        conversations.scaleX = cardScaleX
        conversations.scaleY = 1f
        conversations.alpha = cardAlpha
        if (abs(radius - outlineRadiusPx) > 0.5f) {
            outlineRadiusPx = radius
            conversations.invalidateOutline()
        }
        conversations.clipToOutline = radius > 0.5f
        conversations.elevation = if (cp <= 0f) 0f else dp(CARD_MAX_ELEVATION_DP) * cp

        sharedLayer?.visibility = VISIBLE
        sharedAvatar?.let { av ->
            val lp = av.layoutParams
            val base = (lp?.width?.toFloat() ?: outerBase).coerceAtLeast(1f)
            av.translationX = avatarX - base / 2f
            av.translationY = avatarY - base / 2f
            val scale = (avatarDiam / maxOf(1f, dOverMax)).coerceAtLeast(0.01f)
            av.scaleX = scale
            av.scaleY = scale
            av.alpha = 1f
            av.colorBlend = if (dTarget > d0 + 0.5f) {
                ((avatarDiam - d0) / (dTarget - d0)).coerceIn(0f, 1f)
            } else {
                1f
            }
        }

        val pp = clamp01(profileProgress)
        profile.setTransitionLayerContent(pp, 0.96f + 0.04f * pp, dp(10f) * (1f - pp))
        profile.visibility = VISIBLE
        profile.setNativeAvatarVisible(false)

        val bgFactor = if (phase == Phase.REVERSE) {
            pp
        } else {
            maxOf(clamp01(cardD / dp(STATUS_BLEND_DP)), pp)
        }
        setBackgroundColor(blendColor(Color.WHITE, palette.background, bgFactor))
        onNavBarTransform?.invoke(true, cardD, navAlpha(cardD), false)
    }

    // --- Gesture ---

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (state == State.PROFILE) {
            val profile = profileView ?: return false
            if (!anchorsReady || profile.visibility != VISIBLE) return false
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    recycleVelocityTracker()
                    velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                    revDownX = ev.x
                    revDownY = ev.y
                    revTracking = profile.isProfileScrollAtBottom()
                    profile.ensureHighResAvatar()
                }
                MotionEvent.ACTION_MOVE -> {
                    val vt = velocityTracker ?: return false
                    if (ev.pointerCount > 1) {
                        recycleVelocityTracker()
                        revTracking = false
                        return false
                    }
                    vt.addMovement(ev)
                    if (tryStartReverseDrag(ev)) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker()
                    revTracking = false
                }
            }
            return false
        }
        if (state != State.IDLE) return true
        if (!gestureEnabled || !anchorsReady || conversationsView?.visibility != VISIBLE) return false
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().also { it.addMovement(ev) }
                downX = ev.x
                downY = ev.y
                if (conversationsView?.isConversationListAtTop() == true) {
                    profileView?.ensureHighResAvatar()
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val vt = velocityTracker ?: return false
                if (ev.pointerCount > 1) {
                    recycleVelocityTracker()
                    return false
                }
                vt.addMovement(ev)
                val dx = ev.x - downX
                val rawDy = ev.y - downY
                if (rawDy > touchSlop && rawDy > abs(dx) &&
                    conversationsView?.isConversationListAtTop() == true
                ) {
                    parent?.requestDisallowInterceptTouchEvent(true)
                    beginDrag(downY)
                    updateDrag(rubberD(rawDy))
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> recycleVelocityTracker()
        }
        return false
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (state == State.IDLE) return false
        if (state == State.PROFILE) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> return true
                MotionEvent.ACTION_MOVE -> {
                    val vt = velocityTracker
                    if (vt != null && ev.pointerCount <= 1) {
                        vt.addMovement(ev)
                        tryStartReverseDrag(ev)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    recycleVelocityTracker()
                    revTracking = false
                    return true
                }
            }
            return true
        }
        if (state == State.REVERSE_DRAG) {
            val vt = velocityTracker ?: return true
            vt.addMovement(ev)
            when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    // Reverse drag is triggered at Profile bottom by swiping finger up (page scrolling down).
                    val dy = (revDownY - ev.y).coerceAtLeast(0f)
                    updateReverseDrag(dy)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    vt.computeCurrentVelocity(1000)
                    val vy = vt.getYVelocity()
                    recycleVelocityTracker()
                    revTracking = false
                    val rawDy = revLastRawDy
                    if (ev.actionMasked == MotionEvent.ACTION_CANCEL || rawDy < revCommitDist) {
                        startReverseSettleCancel(vy)
                    } else {
                        startReverseSettleCommit()
                    }
                }
            }
            return true
        }
        if (state != State.DRAGGING) return true
        val vt = velocityTracker ?: return true
        vt.addMovement(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val dy = (ev.y - downY).coerceAtLeast(0f)
                lastDragDy = dy
                updateDrag(rubberD(dy))
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                vt.computeCurrentVelocity(1000)
                val vy = vt.getYVelocity()
                recycleVelocityTracker()
                val d = lastD
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    startSettleCancel(vy)
                } else if (d >= dThresh ||
                    (abs(vy) / resources.displayMetrics.density > FLICK_VELOCITY_DP_S &&
                        vy > 0f && d > dp(FLICK_MIN_D_DP))
                ) {
                    startSettleEnter(vy)
                } else {
                    startSettleCancel(vy)
                }
            }
        }
        return true
    }

    /** Starts the Google One ring cycle for the shared avatar while entering Profile. */
    private fun startSharedRingLoop() {
        val now = SystemClock.uptimeMillis()
        sharedRingLoopStartMs = now
        sharedRingLoopActive = true
        sharedAvatar?.startRingLoop(now)
    }

    /** Stops both shared and native ring playback and returns either ring to rest. */
    private fun stopRingPlayback() {
        sharedRingLoopActive = false
        sharedRingLoopStartMs = 0L
        sharedAvatar?.stopRingAnimation()
        profileView?.stopRingAnimation()
    }

    private fun beginDrag(originY: Float) {
        downY = originY
        profileView?.ensureHighResAvatar()
        profileView?.resetScrollForTransition()
        profileView?.visibility = VISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        conversationsView?.setSourceAvatarVisible(false)
        // Run while still IDLE so refreshAnchors can size/configure the shared avatar before handoff.
        refreshAnchors()
        state = State.DRAGGING
        onTransitionBusyChanged?.invoke(true)
        sharedLayer?.visibility = VISIBLE
        startSharedRingLoop()
        hapticArmed = true
        lastDragDy = 0f
        lastD = 0f
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun updateDrag(d: Float) {
        if (d >= dThresh && hapticArmed) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            hapticArmed = false
        } else if (d < dThresh * 0.9f) {
            hapticArmed = true
        }
        updateDragVisual(d, Phase.DRAG)
    }

    private fun updateDragVisual(d: Float, phase: Phase) {
        lastD = d
        val (x, y, diameter) = avatarGeometryFor(d)
        applyScene(d, 1f, x, y, diameter, 0f, phase)
    }

    // --- Reverse drag (Profile -> Conversations) ---

    private fun tryStartReverseDrag(ev: MotionEvent): Boolean {
        val profile = profileView ?: return false
        if (!profile.isProfileScrollAtBottom()) {
            revTracking = false
            return false
        }
        if (!revTracking) {
            revTracking = true
            revDownX = ev.x
            revDownY = ev.y
            return false
        }
        val dx = ev.x - revDownX
        // Upward finger travel positive: Profile scrolled to bottom, continue pulling up.
        val rawDy = revDownY - ev.y
        if (rawDy > touchSlop && rawDy > abs(dx)) {
            parent?.requestDisallowInterceptTouchEvent(true)
            beginReverseDrag(revDownY)
            updateReverseDrag(rawDy)
            return true
        }
        return false
    }

    private fun beginReverseDrag(originY: Float) {
        val profile = profileView ?: return
        val conversations = conversationsView ?: return
        // Run while still in PROFILE so refreshAnchors can size/configure the shared avatar.
        stopRingPlayback()
        refreshAnchors()
        revDownY = originY
        state = State.REVERSE_DRAG
        onTransitionBusyChanged?.invoke(true)
        profile.visibility = VISIBLE
        profile.setNativeAvatarVisible(false)
        conversations.visibility = VISIBLE
        resetConversationsCard()
        conversations.setSourceAvatarVisible(false)
        sharedLayer?.visibility = VISIBLE
        revTracking = true
        revLastRawDy = 0f
        revLastD = 0f
        revHapticArmed = true
        applyReverseDragVisual(0f)
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
    }

    private fun updateReverseDrag(rawDy: Float) {
        val dy = rawDy.coerceAtLeast(0f)
        val d = rubberD(dy)
        revLastRawDy = dy
        revLastD = d
        if (dy >= revCommitDist && revHapticArmed) {
            performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            revHapticArmed = false
        } else if (dy < revCommitDist * 0.9f) {
            revHapticArmed = true
        }
        applyReverseDragVisual(dy * CARD_DRAG_GAIN)
    }

    /** Card tracks finger with a slight boost; release commits once finger travel reaches a quarter screen. */
    private fun applyReverseDragVisual(offsetPx: Float) {
        val cardD = (totalSlide - offsetPx.coerceAtLeast(0f)).coerceAtLeast(0f)
        applyScene(cardD, 1f, xt, yt, dTarget, 1f, Phase.REVERSE)
    }

    /** Commit animation after releasing beyond threshold: continues from current card position to full Conversations. */
    private fun applyReverseCommitScene(startCardD: Float, progress: Float) {
        val u = clamp01(progress)
        val cardD = startCardD.coerceAtLeast(0f) * (1f - easeOutCubic(u))
        val avatarT = easeOutCubic(clamp01(u / 0.88f))
        val x = lerp(xt, x0, avatarT)
        val y = lerp(yt, y0, avatarT)
        val diameter = lerp(dTarget, d0, avatarT)
        val profileP = 1f - smoothstep(clamp01(u / 0.58f))
        applyScene(cardD, 1f, x, y, diameter, profileP, Phase.REVERSE)
    }

    private fun applyReverseScene(progress: Float) {
        val t = clamp01(progress)
        val cardD = totalSlide * (1f - easeInOutCubic(t))
        val avatarT = easeInOutCubic(clamp01(t / 0.88f))
        val x = lerp(xt, x0, avatarT)
        val y = lerp(yt, y0, avatarT)
        val diameter = lerp(dTarget, d0, avatarT)
        val profileP = 1f - smoothstep(clamp01(t / 0.58f))
        applyScene(cardD, 1f, x, y, diameter, profileP, Phase.REVERSE)
    }

    private fun startReverseSettleCancel(vyPx: Float) {
        state = State.REVERSE_SETTLE_CANCEL
        val startOffset = revLastRawDy * CARD_DRAG_GAIN
        // Upward screen velocity is negative; card offset increases upward with a slight gain.
        val v0 = (-vyPx * CARD_DRAG_GAIN).coerceIn(-12000f, 12000f)
        revSpring = ScalarSpring(startOffset, v0, 0f, SPRING_STIFFNESS, CANCEL_DAMPING)
        startFrameLoop()
    }

    private fun startReverseSettleCommit() {
        state = State.REVERSE_SETTLE_COMMIT
        recycleVelocityTracker()
        revSpring = null
        commitStartCardD = (totalSlide - revLastRawDy * CARD_DRAG_GAIN).coerceAtLeast(0f)
        reverseElapsed = 0f
        startFrameLoop()
    }

    // --- Choreographer frame loop ---

    private fun startFrameLoop() {
        cancelFrameLoop()
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    private fun cancelFrameLoop() {
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        lastFrameNanos = 0L
    }

    private fun onFrame(frameTimeNanos: Long) {
        val dtMs = if (lastFrameNanos == 0L) {
            16.666f
        } else {
            ((frameTimeNanos - lastFrameNanos) / 1_000_000f).coerceIn(0f, 32f)
        }
        lastFrameNanos = frameTimeNanos
        val dt = dtMs / 1000f
        when (state) {
            State.SETTLE_CANCEL -> {
                val spring = cancelSpring
                if (spring == null || spring.step(dt)) {
                    finishCancelToConversations()
                    return
                }
                updateDragVisual(maxOf(0f, spring.value), Phase.CANCEL)
            }
            State.SETTLE_ENTER -> {
                val sx = enterX
                val sy = enterY
                val sd = enterD
                if (sx == null || sy == null || sd == null) {
                    finishEnterToProfile()
                    return
                }
                cardElapsed += dtMs
                contentElapsed += dtMs
                val cardT = clamp01(cardElapsed / ENTER_SLIDE_MS)
                val cardD = lerp(cardStartD, cardEndD, easeOutCubic(cardT))
                val cardAlpha = 1f - clamp01((cardT - 0.55f) / 0.45f)
                val xDone = sx.step(dt)
                val yDone = sy.step(dt)
                val dDone = sd.step(dt)
                val contentT = clamp01(contentElapsed / 300f)
                val progress = smoothstep(contentT)
                applyScene(cardD, cardAlpha, sx.value, sy.value, sd.value, progress, Phase.ENTER)
                if (cardT >= 1f && xDone && yDone && dDone && progress >= 1f) {
                    finishEnterToProfile()
                    return
                }
            }
            State.CLICK_ENTER -> {
                clickElapsed += dtMs
                val t = clamp01(clickElapsed / CLICK_DURATION_MS)
                val cardD = totalSlide * easeInOutCubic(t)
                val avatarT = easeOutCubic(clamp01(t / 0.62f))
                val x = lerp(x0, xt, avatarT)
                val y = lerp(y0, yt, avatarT)
                val diameter = lerp(d0, dTarget, avatarT)
                val contentP = smoothstep((t - 0.36f) / 0.64f)
                val cardAlpha = 1f - smoothstep((t - 0.55f) / 0.45f)
                applyScene(cardD, cardAlpha, x, y, diameter, contentP, Phase.CLICK)
                if (t >= 1f) {
                    finishEnterToProfile()
                    return
                }
            }
            State.REVERSE -> {
                reverseElapsed += dtMs
                val t = clamp01(reverseElapsed / REVERSE_DURATION_MS)
                applyReverseScene(t)
                if (t >= 1f) {
                    finishReverseToConversations()
                    return
                }
            }
            State.REVERSE_SETTLE_CANCEL -> {
                val spring = revSpring
                if (spring == null || spring.step(dt)) {
                    finishReverseCancelToProfile()
                    return
                }
                applyReverseDragVisual(spring.value)
            }
            State.REVERSE_SETTLE_COMMIT -> {
                reverseElapsed += dtMs
                val u = clamp01(reverseElapsed / REVERSE_DURATION_MS)
                applyReverseCommitScene(commitStartCardD, u)
                if (u >= 1f) {
                    finishReverseToConversations()
                    return
                }
            }
            else -> {
                cancelFrameLoop()
                return
            }
        }
        Choreographer.getInstance().postFrameCallback(frameCallback)
    }

    // --- Springs & animations ---

    private fun startSettleCancel(vyPx: Float) {
        stopRingPlayback()
        state = State.SETTLE_CANCEL
        val c = dp(DAMPING_C_DP)
        val derivative = if (lastDragDy > 0f) {
            (c * c) / ((lastDragDy + c) * (lastDragDy + c))
        } else {
            0f
        }
        val v0 = (vyPx * derivative).coerceIn(-8000f, 8000f)
        cancelSpring = ScalarSpring(maxOf(0f, lastD), v0, 0f, SPRING_STIFFNESS, CANCEL_DAMPING)
        startFrameLoop()
    }

    private fun startSettleEnter(vyPx: Float) {
        state = State.SETTLE_ENTER
        val (curX, curY, curD) = avatarGeometryFor(lastD)
        enterX = ScalarSpring(curX, 0f, xt, SPRING_STIFFNESS, ENTER_DAMPING)
        enterY = ScalarSpring(curY, vyPx.coerceIn(-6000f, 6000f), yt, SPRING_STIFFNESS, ENTER_DAMPING)
        enterD = ScalarSpring(curD, 0f, dTarget, SPRING_STIFFNESS, ENTER_DAMPING)
        cardStartD = lastD
        cardEndD = maxOf(totalSlide + dp(32f), cardStartD + 1f)
        cardElapsed = 0f
        contentElapsed = 0f
        startFrameLoop()
    }

    fun startClickEnterProfile(): Boolean {
        val conversations = conversationsView ?: return false
        if (state != State.IDLE || !anchorsReady || conversations.visibility != VISIBLE) return false
        state = State.CLICK_ENTER
        prepareEnterWithoutDrag()
        clickElapsed = 0f
        applyScene(0f, 1f, x0, y0, d0, 0f, Phase.CLICK)
        startFrameLoop()
        return true
    }

    private fun prepareEnterWithoutDrag() {
        onTransitionBusyChanged?.invoke(true)
        profileView?.resetScrollForTransition()
        profileView?.visibility = VISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        conversationsView?.setSourceAvatarVisible(false)
        refreshAnchors()
        sharedLayer?.visibility = VISIBLE
        startSharedRingLoop()
    }

    fun startReverseToConversations(): Boolean {
        val profile = profileView ?: return false
        if (!anchorsReady) refreshAnchors()
        if (state != State.PROFILE || !anchorsReady || profile.visibility != VISIBLE) return false
        state = State.REVERSE
        stopRingPlayback()
        revTracking = false
        revSpring = null
        recycleVelocityTracker()
        onTransitionBusyChanged?.invoke(true)
        profile.resetScrollForTransition()
        refreshAnchors()
        profile.visibility = VISIBLE
        profile.setNativeAvatarVisible(false)
        conversationsView?.visibility = VISIBLE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(false)
        sharedLayer?.visibility = VISIBLE
        reverseElapsed = 0f
        applyScene(totalSlide, 1f, xt, yt, dTarget, 1f, Phase.REVERSE)
        startFrameLoop()
        return true
    }

    private fun resetConversationsCard() {
        val conversations = conversationsView ?: return
        conversations.translationX = 0f
        conversations.translationY = 0f
        conversations.scaleX = 1f
        conversations.scaleY = 1f
        conversations.alpha = 1f
        conversations.elevation = 0f
        outlineRadiusPx = 0f
        conversations.clipToOutline = false
        conversations.invalidateOutline()
    }

    private fun finishEnterToProfile() {
        cancelFrameLoop()
        state = State.PROFILE
        revTracking = false
        revSpring = null
        profileView?.visibility = VISIBLE
        profileView?.setTransitionLayerContent(1f, 1f, 0f)
        profileView?.let { profile ->
            profile.setNativeAvatarVisible(true)
            val cycleMs = GoogleOneAvatarRingDrawable.CYCLE_MS
            val now = SystemClock.uptimeMillis()
            if (sharedRingLoopActive) {
                val start = minOf(sharedRingLoopStartMs, now)
                val elapsed = (now - start).coerceAtLeast(0L)
                val cyclePos = elapsed % cycleMs
                val cycles = elapsed / cycleMs
                // Mid-cycle: finish this pass, then play one complete cycle.
                // At a cycle boundary: play one complete cycle after entry.
                val endAt = start + (cycles + if (cyclePos == 0L) 1L else 2L) * cycleMs
                profile.startRingTimedLoop(start, endAt)
            } else {
                profile.startRingTimedLoop(now, now + cycleMs)
            }
        }
        sharedRingLoopActive = false
        sharedAvatar?.stopRingAnimation()
        conversationsView?.visibility = GONE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(palette.background)
        onNavBarTransform?.invoke(false, 0f, 0f, false)
        onProfileEntered?.invoke()
        onTransitionBusyChanged?.invoke(false)
    }

    private fun finishCancelToConversations() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.IDLE
        revTracking = false
        revSpring = null
        applyScene(0f, 1f, x0, y0, d0, 0f, Phase.IDLE)
        profileView?.visibility = INVISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        profileView?.resetScrollForTransition()
        conversationsView?.visibility = VISIBLE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(Color.WHITE)
        onNavBarTransform?.invoke(true, 0f, 1f, true)
        onTransitionBusyChanged?.invoke(false)
    }

    private fun finishReverseCancelToProfile() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.PROFILE
        revTracking = false
        revSpring = null
        recycleVelocityTracker()
        profileView?.visibility = VISIBLE
        profileView?.setTransitionLayerContent(1f, 1f, 0f)
        profileView?.setNativeAvatarVisible(true)
        conversationsView?.visibility = GONE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(palette.background)
        onNavBarTransform?.invoke(false, 0f, 0f, false)
        onTransitionBusyChanged?.invoke(false)
    }

    private fun finishReverseToConversations() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.IDLE
        revTracking = false
        revSpring = null
        recycleVelocityTracker()
        applyScene(0f, 1f, x0, y0, d0, 0f, Phase.IDLE)
        profileView?.visibility = INVISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        profileView?.resetScrollForTransition()
        conversationsView?.visibility = VISIBLE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(Color.WHITE)
        onNavBarTransform?.invoke(true, 0f, 1f, true)
        onExitCompleted?.invoke()
        onTransitionBusyChanged?.invoke(false)
    }

    fun cancelActiveTransitionToConversations() {
        if (state == State.IDLE || state == State.PROFILE) return
        abortToConversations()
    }

    private fun abortToConversations() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.IDLE
        revTracking = false
        revSpring = null
        recycleVelocityTracker()
        profileView?.visibility = INVISIBLE
        profileView?.resetScrollForTransition()
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        conversationsView?.visibility = VISIBLE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(Color.WHITE)
        onNavBarTransform?.invoke(true, 0f, 1f, true)
        onAbortToConversations?.invoke()
        onTransitionBusyChanged?.invoke(false)
    }

    fun onHostStopped() {
        if (state != State.IDLE && state != State.PROFILE) abortToConversations()
    }

    // --- Static presentation methods ---

    fun onShowConversationsStatic() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.IDLE
        profileView?.visibility = INVISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        profileView?.resetScrollForTransition()
        conversationsView?.visibility = VISIBLE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(Color.WHITE)
        refreshAnchors()
        onNavBarTransform?.invoke(true, 0f, 1f, true)
        onTransitionBusyChanged?.invoke(false)
    }

    fun onShowProfileStatic() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.PROFILE
        revTracking = false
        revSpring = null
        recycleVelocityTracker()
        profileView?.visibility = VISIBLE
        profileView?.setTransitionLayerContent(1f, 1f, 0f)
        profileView?.setNativeAvatarVisible(true)
        conversationsView?.visibility = GONE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(palette.background)
        onNavBarTransform?.invoke(false, 0f, 0f, false)
        onTransitionBusyChanged?.invoke(false)
    }

    fun onOtherTabStatic() {
        cancelFrameLoop()
        stopRingPlayback()
        state = State.IDLE
        profileView?.visibility = INVISIBLE
        profileView?.setTransitionLayerContent(0f, 1f, 0f)
        profileView?.setNativeAvatarVisible(false)
        profileView?.resetScrollForTransition()
        conversationsView?.visibility = GONE
        resetConversationsCard()
        conversationsView?.setSourceAvatarVisible(true)
        sharedLayer?.visibility = INVISIBLE
        setBackgroundColor(Color.WHITE)
        onNavBarTransform?.invoke(true, 0f, 1f, true)
        onTransitionBusyChanged?.invoke(false)
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun rectInContent(view: View, originX: Int, originY: Int): RectF {
        val loc = IntArray(2)
        view.getLocationInWindow(loc)
        val left = (loc[0] - originX).toFloat()
        val top = (loc[1] - originY).toFloat()
        return RectF(left, top, left + view.width.toFloat(), top + view.height.toFloat())
    }
}
