package com.antigravity.remoteapp

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Rounded card background whose bottom edge can stretch without distorting its corners. */
private class StretchHeaderDrawable(
    private val radius: Float,
    fillColor: Int
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = fillColor
        style = Paint.Style.FILL
    }
    private val rect = RectF()

    var extraBottom: Float = 0f
        set(value) {
            if (field != value) {
                field = value
                invalidateSelf()
            }
        }

    fun setFillColor(color: Int) {
        if (paint.color != color) {
            paint.color = color
            invalidateSelf()
        }
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        rect.set(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat() + extraBottom)
        canvas.drawRoundRect(rect, radius, radius, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

private fun isPaidPlan(p: String) = Regex("(ultra|pro|plus|enterprise|team)", RegexOption.IGNORE_CASE).containsMatchIn(p.trim())

internal fun resolveSafePlan(current: String, incoming: String, tierSource: String): String {
    val cur = current.trim()
    val inc = incoming.trim()
    if (inc.isEmpty()) return current
    if (inc.equals("Free", ignoreCase = true)) {
        return if (tierSource == "account_menu") "Free"
        else if (isPaidPlan(cur)) cur else ""
    }
    if (isPaidPlan(cur) && tierSource != "account_menu") return cur
    return inc
}

/** Native Google-style Profile screen with synced account header and navigation entries. */
class ProfileView(context: Context) : LinearLayout(context) {

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette()
        }

    var onSwitchAccount: ((String) -> Unit)? = null
    var onAddAccount: (() -> Unit)? = null
    var onScanConnect: (() -> Unit)? = null
    var onSignIn: (() -> Unit)? = null
    var onSignOut: (() -> Unit)? = null
    var onUpgrade: (() -> Unit)? = null
    var onSettings: (() -> Unit)? = null
    var onAvatarLoaded: ((Bitmap?, Boolean) -> Unit)? = null

    private val scrollView = ScrollView(context)
    private val content = LinearLayout(context)
    private val header = LinearLayout(context)
    private val avatarRing = FrameLayout(context)
    private val avatarCircle = FrameLayout(context)
    private val avatarImage = ImageView(context)
    private val avatarImageHigh = ImageView(context)
    private val avatarHighLayer = AvatarCrossfadeLayer(avatarImageHigh)
    private val avatarInitial = TextView(context)
    private val nameView = TextView(context)
    private val emailView = TextView(context)
    private val planView = TextView(context)
    private val divider = View(context)
    private val rowsContainer = LinearLayout(context)
    var onBackClick: (() -> Unit)? = null
    private var topContentInsetPx: Int = 0
    private var bottomContentInsetPx = 0
    private val accountStore = MultiAccountStore(context)
    private var accountCard: LinearLayout? = null

    private val addAccountRow: ShellRowView
    private val scanRow: ShellRowView
    private val signOutRow: ShellRowView
    private val upgradeRow: ShellRowView
    private val settingsRow: ShellRowView

    private var avatarUrl: String = ""
    private var avatarKey: String = ""
    private var avatarBitmap: Bitmap? = null
    private var avatarBestTier: Int = 0
    private var avatarLowBitmap: Bitmap? = null
    private var avatarHighBitmap: Bitmap? = null
    private var avatarGeneration: Int = 0
    private var avatarInstant: Boolean = true
    private var avatarRingDrawable: GoogleOneAvatarRingDrawable? = null
    private var nativeAvatarVisible: Boolean = true
    private var avatarAnim: AnimatorSet? = null
    private val avatarWobbleInterp = PathInterpolator(0.3f, 0f, 0.2f, 1f)
    private val avatarPressZFactor = 1f
    private var currentName: String = "Google Account"
    private var currentEmail: String = ""
    private var currentPlan: String = ""
    private var signedOut: Boolean = false

    private enum class PullReleaseStage { NONE, COMPRESS, REBOUND }

    private val pullDensity = resources.displayMetrics.density
    private val pullMaxDistPx = PULL_MAX_DIST_DP * pullDensity
    private val pullRefDistPx = PULL_REF_DIST_DP * pullDensity
    private val pullTouchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val pullCompressInterp = PathInterpolator(0.32f, 0f, 0.67f, 1f)
    private var pullCandidate = false
    private var pullDragging = false
    private var pullDownX = 0f
    private var pullDownY = 0f
    private var pullLastY = 0f
    private var pullRawDist = 0f
    private var pullPageOffsetPx = 0f
    private var pullAvatarScale = 1f
    private var pullWobbleDeg = 0f
    private var pullReleaseK = 0f
    private var pullAnimating = false
    private var pullFrameScheduled = false
    private var pullLastFrameNanos = 0L
    private var pullReleaseStage = PullReleaseStage.NONE
    private var pullCompressElapsedMs = 0f
    private var pullCompressDurationMs = 0f
    private var pullCompressStartScale = 1f
    private var pullCompressTargetScale = 1f
    private var pullPageVelocity = 0f
    private var pullAvatarVelocity = 0f
    private var pullWobbleTriggered = false
    private var pullWobbleActive = false
    private var pullWobbleTimeSec = 0f
    private var pullWobbleDurationSec = 0f
    private var pullWobbleFreqHz = 0f
    private var pullWobbleAmpDeg = 0f
    private var pullWobbleDecay = 0f
    private var pullWobbleResetAnimator: ValueAnimator? = null
    private var pullPivotsApplied = false
    private var pullHeaderStretched = false
    private var pullHeaderBgDrawable: StretchHeaderDrawable? = null
    private val pullFrameCallback = Choreographer.FrameCallback { frameTimeNanos ->
        pullFrameScheduled = false
        onPullFrame(frameTimeNanos)
    }

    init {
        orientation = VERTICAL
        clipChildren = false
        clipToPadding = false
        background = ColorDrawable(palette.background)

        scrollView.isFillViewport = true
        scrollView.overScrollMode = View.OVER_SCROLL_NEVER
        scrollView.clipChildren = false
        scrollView.clipToPadding = false
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        content.apply {
            orientation = VERTICAL
            clipChildren = false
            clipToPadding = false
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scrollView.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Account header: Google-style avatar with blue ring, name, email, plan badge.
        header.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            clipChildren = false
            clipToPadding = false
            setPadding(context.shellDp(24), context.shellDp(22), context.shellDp(24), context.shellDp(18))
        }
        avatarRing.apply {
            layoutParams = LinearLayout.LayoutParams(context.shellDp(156), context.shellDp(156))
            contentDescription = context.getString(R.string.profile_title)
            isClickable = true
            isFocusable = true
            foreground = cvgOvalRipple(context)
            setOnTouchListener { v, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        ensureHighResAvatar()
                        avatarAnim?.cancel()
                        avatarCircle.alpha = 1f
                        val pressDepth = context.shellDp(8).toFloat() * avatarPressZFactor
                        val sx = ObjectAnimator.ofFloat(avatarCircle, View.SCALE_X, avatarCircle.scaleX, 0.86f)
                        val sy = ObjectAnimator.ofFloat(avatarCircle, View.SCALE_Y, avatarCircle.scaleY, 0.86f)
                        val tz = ObjectAnimator.ofFloat(avatarCircle, View.TRANSLATION_Z, avatarCircle.translationZ, pressDepth)
                        val alpha = ObjectAnimator.ofFloat(avatarCircle, View.ALPHA, avatarCircle.alpha, 0.96f)
                        avatarAnim = AnimatorSet().apply {
                            duration = 70L
                            playTogether(sx, sy, tz, alpha)
                            start()
                        }
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        playAvatarBounce()
                        v.performClick()
                        true
                    }
                    MotionEvent.ACTION_CANCEL -> {
                        avatarAnim?.cancel()
                        avatarAnim = null
                        avatarCircle.scaleX = 1f
                        avatarCircle.scaleY = 1f
                        avatarCircle.translationZ = 0f
                        avatarCircle.alpha = 1f
                        true
                    }
                    else -> false
                }
            }
        }
        avatarCircle.apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(126), context.shellDp(126), Gravity.CENTER)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        avatarInitial.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 51f)
            typeface = ShellFonts.medium(context)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarImage.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarImageHigh.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarCircle.addView(avatarInitial)
        avatarCircle.addView(avatarImage)
        avatarCircle.addView(avatarImageHigh)
        avatarRing.addView(avatarCircle)
        header.addView(avatarRing)

        nameView.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = ShellFonts.medium(context)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.shellDp(12), 0, 0)
        }
        header.addView(nameView)

        emailView.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ShellFonts.regular(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.shellDp(2), 0, 0)
        }
        header.addView(emailView)

        planView.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = ShellFonts.medium(context)
            setPadding(context.shellDp(12), context.shellDp(4), context.shellDp(12), context.shellDp(4))
            visibility = View.GONE
        }
        header.addView(planView, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.shellDp(8) })

        val headerLp = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(context.shellDp(16), context.shellDp(14), context.shellDp(16), context.shellDp(16))
        }
        header.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        content.addView(header, headerLp)

        // Hidden legacy divider kept for applyPalette() compatibility.
        divider.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        divider.visibility = View.GONE
        content.addView(divider)

        rowsContainer.orientation = VERTICAL
        rowsContainer.setPadding(context.shellDp(16), context.shellDp(0), context.shellDp(16), context.shellDp(8))
        content.addView(rowsContainer, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        addAccountRow = ShellRowView(context, palette, R.drawable.ic_person_add, context.getString(R.string.profile_add_account))
        scanRow = ShellRowView(context, palette, R.drawable.ic_qr_scan, context.getString(R.string.profile_scan_connect))
        signOutRow = ShellRowView(context, palette, R.drawable.ic_logout, context.getString(R.string.profile_sign_out))
        upgradeRow = ShellRowView(context, palette, R.drawable.ic_gemini_sparkle, context.getString(R.string.profile_upgrade_ultra))
        settingsRow = ShellRowView(context, palette, R.drawable.ic_settings, context.getString(R.string.profile_settings))
        listOf(addAccountRow, scanRow, signOutRow, upgradeRow, settingsRow).forEach { row ->
            row.minimumHeight = context.shellDp(68)
            row.setPadding(row.paddingLeft, context.shellDp(10), row.paddingRight, context.shellDp(10))
        }

        addAccountRow.setOnClickListener { onAddAccount?.invoke() }
        scanRow.setOnClickListener { onScanConnect?.invoke() }
        signOutRow.setOnClickListener {
            if (isSignedOutState()) onSignIn?.invoke() else onSignOut?.invoke()
        }
        upgradeRow.setOnClickListener { onUpgrade?.invoke() }
        settingsRow.setOnClickListener { onSettings?.invoke() }

        fun makeCardGroup(bottomMarginDp: Int = 16): LinearLayout = LinearLayout(context).apply {
            orientation = VERTICAL
            background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
            clipToOutline = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.shellDp(bottomMarginDp)
            }
        }
        fun addCardDivider(card: LinearLayout) {
            card.addView(View(context).apply {
                setBackgroundColor(palette.divider)
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(1).coerceAtLeast(1)).apply { marginStart = context.shellDp(60); marginEnd = context.shellDp(20) }
            })
        }

        val upgradeCard = makeCardGroup(bottomMarginDp = 16).apply {
            addView(upgradeRow)
        }
        val actionsCard = makeCardGroup(bottomMarginDp = 10).apply {
            addView(addAccountRow)
            addCardDivider(this)
            addView(scanRow)
            addCardDivider(this)
            addView(settingsRow)
            addCardDivider(this)
            addView(signOutRow)
        }

        rowsContainer.addView(upgradeCard)
        rowsContainer.addView(actionsCard)

        applyProfile(name = "Google Account", email = "", plan = "", avatarUrl = "")
        applyPalette()
        refreshAccountList()
    }

    /** Vertical card listing known accounts above the upgrade row; tap a row to switch accounts. */
    fun refreshAccountList() {
        val accounts = accountStore.list()
        val card = accountCard ?: LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = context.shellDp(16) }
            accountCard = this
        }
        card.removeAllViews()
        if (accounts.isEmpty()) {
            if (card.parent === rowsContainer) rowsContainer.removeView(card)
            return
        }
        card.background = shellRoundedBg(palette.surfaceAlt, context.shellDp(24).toFloat())
        val activeEmail = accountStore.activeEmail()
        for (account in accounts) {
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                isFocusable = true
                foreground = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
                setPadding(context.shellDp(12), context.shellDp(10), context.shellDp(12), context.shellDp(10))
                layoutParams = LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
                setOnClickListener {
                    accountStore.setActive(account.email)
                    refreshAccountList()
                    onSwitchAccount?.invoke(account.email)
                }
            }
            val avatar = TextView(context).apply {
                gravity = Gravity.CENTER
                text = (account.name.ifBlank { account.email }.trim().firstOrNull()
                    ?: 'A').uppercaseChar().toString()
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = ShellFonts.medium(context)
                setTextColor(palette.accent)
                background = shellOvalBg(palette.surface)
                layoutParams = LayoutParams(context.shellDp(42), context.shellDp(42))
            }
            row.addView(avatar)
            val labels = LinearLayout(context).apply {
                orientation = VERTICAL
                layoutParams = LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = context.shellDp(12)
                }
            }
            labels.addView(TextView(context).apply {
                text = account.name.ifBlank { account.email.substringBefore('@') }
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = ShellFonts.bold(context)
                setTextColor(palette.text)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            labels.addView(TextView(context).apply {
                text = account.email
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = ShellFonts.regular(context)
                setTextColor(palette.textSecondary)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
            row.addView(labels)
            if (account.email.equals(activeEmail, ignoreCase = true)) {
                row.addView(TextView(context).apply {
                    text = "✓"
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18f)
                    typeface = ShellFonts.bold(context)
                    setTextColor(palette.accent)
                    setPadding(context.shellDp(8), 0, 0, 0)
                })
            }
            card.addView(row)
        }
        if (card.parent !== rowsContainer) {
            val upgradeCard = upgradeRow.parent
            val index = if (upgradeCard is View) rowsContainer.indexOfChild(upgradeCard) else 0
            rowsContainer.addView(card, index.coerceAtLeast(0))
        }
    }

    fun setTopContentInset(px: Int) {
        val next = px.coerceAtLeast(0)
        if (next == topContentInsetPx) return
        topContentInsetPx = next
        val backButtonHeightPx = context.shellDp(BACK_BUTTON_SIZE_DP)
        val totalShiftPx = (backButtonHeightPx * 1.5f + 0.5f).toInt()
        val extraUpPx = (totalShiftPx - context.shellDp(REMOVED_TOP_BAR_HEIGHT_DP)).coerceAtLeast(0)
        setPadding(0, (next - extraUpPx).coerceAtLeast(0), 0, 0)
    }

    fun setBottomContentInset(px: Int) {
        val next = px.coerceAtLeast(0)
        if (next == bottomContentInsetPx) return
        bottomContentInsetPx = next
        rowsContainer.setPadding(
            context.shellDp(16), context.shellDp(0), context.shellDp(16), next + context.shellDp(8)
        )
    }

    fun applyProfileJson(json: String?) {
        accountStore.upsertFromProfileJson(json.orEmpty())
        refreshAccountList()
        if (json.isNullOrBlank()) return
        try {
            val obj = JSONObject(json)
            if (obj.optBoolean("signedOut", false)) {
                signedOut = true
                applyProfile(name = context.getString(R.string.profile_title), email = "", plan = "", avatarUrl = "")
                return
            }
            signedOut = false
            val hasName = obj.has("name") && !obj.isNull("name")
            val hasEmail = obj.has("email") && !obj.isNull("email")
            val hasPlan = obj.has("plan") && !obj.isNull("plan")
            val tierSource = obj.optString("tierSource", "").trim()
            val hasAvatar = (obj.has("avatarUrl") && !obj.isNull("avatarUrl")) ||
                (obj.has("avatar") && !obj.isNull("avatar"))
            val incomingName = if (hasName) obj.optString("name", "").trim() else currentName
            val email = if (hasEmail) obj.optString("email", "").trim() else currentEmail
            val rawIncoming = if (hasPlan) obj.optString("plan", "").trim() else ""
            val plan = if (hasPlan) resolveSafePlan(currentPlan, rawIncoming, tierSource) else currentPlan
            val avatar = if (hasAvatar) {
                obj.optString("avatarUrl", obj.optString("avatar", "")).trim()
            } else {
                avatarUrl
            }
            val resolvedName = when {
                incomingName.isNotEmpty() && !(incomingName.equals("Google Account", true) && email.isNotEmpty()) -> incomingName
                email.isNotEmpty() -> email.substringBefore('@')
                else -> incomingName
            }
            applyProfile(
                name = resolvedName,
                email = email,
                plan = plan,
                avatarUrl = avatar
            )
        } catch (e: Exception) {
            // Ignore malformed profile payloads; keep last known header.
        }
    }

    private fun isSignedOutState(): Boolean =
        signedOut || (currentEmail.isBlank() && (currentName.isBlank() ||
            currentName.equals("Google Account", ignoreCase = true) ||
            currentName.equals(context.getString(R.string.profile_title), ignoreCase = true)))

    private fun refreshAuthRow() {
        signOutRow.titleView.text = context.getString(
            if (isSignedOutState()) R.string.profile_sign_in else R.string.profile_sign_out
        )
        val planLower = currentPlan.trim().lowercase()
        val upgradeRes = when {
            isSignedOutState() -> R.string.profile_ai_plans
            planLower.contains("ultra") -> R.string.profile_manage_ultra
            planLower.contains("pro") -> R.string.profile_upgrade_ultra
            planLower.contains("free") || planLower.contains("plus") -> R.string.profile_upgrade_pro
            else -> R.string.profile_upgrade_ultra
        }
        upgradeRow.titleView.text = context.getString(upgradeRes)
    }

    private fun applyProfile(name: String, email: String, plan: String, avatarUrl: String) {
        currentName = name
        currentEmail = email
        currentPlan = plan
        refreshAccountList()
        refreshAuthRow()
        applyAvatarRing()
        nameView.text = name.ifBlank { "Google Account" }
        emailView.text = email
        emailView.visibility = if (email.isBlank()) View.GONE else View.VISIBLE
        if (plan.isBlank()) {
            planView.visibility = View.GONE
        } else {
            val pretty = plan.trim().lowercase().replaceFirstChar { it.uppercase() }
            planView.text = pretty
            planView.visibility = View.VISIBLE
        }
        val initial = name.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "A"
        avatarInitial.text = initial
        setAvatarTarget(avatarUrl)
        if (isAttachedToWindow && visibility == View.VISIBLE) ensureHighResAvatar()
    }

    /** Requests the profile-size HD tier for the current avatar (preload or visible Profile). */
    fun ensureHighResAvatar() {
        val raw = avatarUrl
        val key = avatarKey
        if (raw.isEmpty() || key.isEmpty()) return
        val density = resources.displayMetrics.density
        val renderDp = if (avatarCircle.width > 0) avatarCircle.width / density.coerceAtLeast(0.01f) else 126f
        val targetTier = GoogleAvatarUrl.tierFor(renderDp, density)
        val gen = avatarGeneration
        GoogleAvatarRepository.request(raw, targetTier) { result ->
            if (gen != avatarGeneration || key != avatarKey) return@request
            applyHighResult(result)
        }
    }

    internal fun currentAvatarKey(): String = avatarKey

    private fun setAvatarTarget(rawUrl: String) {
        val raw = rawUrl.trim()
        val newKey = if (raw.isEmpty()) "" else GoogleAvatarUrl.baseKey(raw)
        if (newKey == avatarKey) {
            // Same photo (possibly a different size token): keep layers; only refresh raw URL.
            avatarUrl = raw
            return
        }
        val oldKey = avatarKey
        val hadOldVisual = oldKey.isNotEmpty() || avatarBitmap != null || avatarLowBitmap != null || avatarHighBitmap != null
        avatarGeneration++
        val gen = avatarGeneration
        avatarUrl = raw
        avatarKey = newKey
        avatarBitmap = null
        avatarBestTier = 0
        avatarLowBitmap = null
        avatarHighBitmap = null
        avatarHighLayer.clear()
        avatarImage.alpha = 1f
        avatarImage.setImageDrawable(null)
        avatarImage.visibility = View.GONE
        avatarInitial.visibility = View.VISIBLE
        if (hadOldVisual) notifyAvatarChanged(null, true)
        if (newKey.isNotEmpty()) loadLowAvatar(raw, newKey, gen)
    }

    private fun loadLowAvatar(raw: String, key: String, gen: Int) {
        GoogleAvatarRepository.request(raw, GoogleAvatarUrl.SMALL_TIER) { result ->
            if (gen != avatarGeneration || key != avatarKey) return@request
            applyLowResult(result)
        }
    }

    private fun applyLowResult(result: GoogleAvatarRepository.Result) {
        val current = avatarBitmap
        if (current === result.bitmap) return
        if (current != null && avatarBestTier > result.tier) return
        avatarLowBitmap = result.bitmap
        avatarBitmap = result.bitmap
        avatarBestTier = result.tier
        avatarHighBitmap = null
        avatarHighLayer.clear()
        avatarImage.setImageBitmap(result.bitmap)
        avatarImage.alpha = 1f
        avatarImage.visibility = View.VISIBLE
        avatarInitial.visibility = View.GONE
        notifyAvatarChanged(result.bitmap, true)
    }

    private fun applyHighResult(result: GoogleAvatarRepository.Result) {
        val current = avatarBitmap
        if (current === result.bitmap && avatarBestTier >= result.tier) return
        if (avatarHighBitmap === result.bitmap) return
        if (current != null && avatarBestTier > result.tier) return
        val instant = result.fromCache || result.elapsedMs <= 40L
        if (avatarLowBitmap == null) {
            // HD arrived before/without a small bitmap: show it directly on the base layer.
            avatarLowBitmap = result.bitmap
            avatarBitmap = result.bitmap
            avatarBestTier = result.tier
            avatarHighBitmap = null
            avatarHighLayer.clear()
            avatarImage.setImageBitmap(result.bitmap)
            avatarImage.alpha = 1f
            avatarImage.visibility = View.VISIBLE
            avatarInitial.visibility = View.GONE
            notifyAvatarChanged(result.bitmap, true)
            return
        }
        avatarHighBitmap = result.bitmap
        avatarBitmap = result.bitmap
        avatarBestTier = result.tier
        avatarImage.alpha = 1f
        avatarImage.visibility = View.VISIBLE
        avatarHighLayer.show(result.bitmap, instant)
        notifyAvatarChanged(result.bitmap, instant)
    }

    private fun notifyAvatarChanged(bitmap: Bitmap?, instant: Boolean) {
        avatarInstant = instant
        onAvatarLoaded?.invoke(bitmap, instant)
    }

    /** Bouncy release for the avatar only; the ring stays still and plays one OGB cycle instead. */
    private fun playAvatarBounce() {
        avatarAnim?.cancel()
        val sx = ObjectAnimator.ofFloat(avatarCircle, View.SCALE_X, 0.86f, 1.06f, 0.97f, 1f)
        val sy = ObjectAnimator.ofFloat(avatarCircle, View.SCALE_Y, 0.86f, 1.06f, 0.97f, 1f)
        val rot = ObjectAnimator.ofFloat(avatarCircle, View.ROTATION, 0f, 6f, -4f, 1.5f, 0f)
        val tz = ObjectAnimator.ofFloat(avatarCircle, View.TRANSLATION_Z, avatarCircle.translationZ, 0f)
        val alpha = ObjectAnimator.ofFloat(avatarCircle, View.ALPHA, avatarCircle.alpha, 1f)
        avatarAnim = AnimatorSet().apply {
            duration = 420L
            interpolator = avatarWobbleInterp
            playTogether(sx, sy, rot, tz, alpha)
            start()
        }
        if (nativeAvatarVisible) avatarRingDrawable?.playOnce()
    }

    override fun onDetachedFromWindow() {
        resetPullVisuals()
        avatarAnim?.cancel()
        avatarAnim = null
        avatarHighLayer.cancelPending()
        avatarRingDrawable?.stopAtRest()
        super.onDetachedFromWindow()
    }

    private fun applyAvatarRing() {
        val needRing = !isSignedOutState() && isGoogleMemberPlan(currentPlan)
        if (needRing) {
            val stroke = context.shellDp(6).toFloat()
            val gap = palette.surface
            val existing = avatarRingDrawable
            if (existing != null && avatarRing.background === existing) {
                existing.updateStyle(stroke, gap)
            } else {
                existing?.let {
                    it.stopAtRest()
                    it.onInvalidated = null
                }
                val drawable = GoogleOneAvatarRingDrawable(stroke, gap)
                drawable.onInvalidated = {
                    avatarRing.invalidate()
                    (avatarRing.parent as? View)?.invalidate()
                }
                avatarRingDrawable = drawable
                avatarRing.background = drawable
            }
        } else {
            avatarRingDrawable?.let {
                it.stopAtRest()
                it.onInvalidated = null
            }
            avatarRingDrawable = null
            avatarRing.background = null
        }
    }

    internal fun getTargetAvatarCircleView(): View = avatarCircle

    internal fun getTargetAvatarRingView(): View = avatarRing

    internal fun isProfileScrollAtTop(): Boolean = !scrollView.canScrollVertically(-1)

    internal fun isProfileScrollAtBottom(): Boolean = !scrollView.canScrollVertically(1)

    fun setNativeAvatarVisible(visible: Boolean) {
        if (!visible && !nativeAvatarVisible) return
        nativeAvatarVisible = visible
        resetPullVisuals()
        avatarAnim?.cancel()
        avatarAnim = null
        avatarCircle.scaleX = 1f
        avatarCircle.scaleY = 1f
        avatarCircle.rotation = 0f
        avatarCircle.translationZ = 0f
        avatarCircle.alpha = 1f
        avatarRing.scaleX = 1f
        avatarRing.scaleY = 1f
        avatarRing.rotation = 0f
        avatarRing.translationZ = 0f
        avatarRingDrawable?.stopAtRest()
        avatarRing.alpha = if (visible) 1f else 0f
        if (visible) ensureHighResAvatar()
    }

    /** Hands the shared-avatar ring loop over to the native Profile ring on the same timeline. */
    internal fun startRingTimedLoop(loopStartMs: Long, stopAtMs: Long) {
        applyAvatarRing()
        avatarRingDrawable?.startTimedLoop(loopStartMs, stopAtMs)
    }

    internal fun stopRingAnimation() {
        avatarRingDrawable?.stopAtRest()
    }

    /** Clears every pull/overscroll transform without touching normal profile state. */
    private fun resetPullVisuals() {
        pullWobbleResetAnimator?.cancel()
        pullWobbleResetAnimator = null
        cancelPullFrame()
        pullAnimating = false
        pullReleaseStage = PullReleaseStage.NONE
        pullCandidate = false
        pullDragging = false
        pullDownX = 0f
        pullDownY = 0f
        pullLastY = 0f
        pullRawDist = 0f
        pullPageOffsetPx = 0f
        pullPageVelocity = 0f
        pullAvatarScale = 1f
        pullAvatarVelocity = 0f
        pullWobbleDeg = 0f
        pullWobbleActive = false
        pullWobbleTriggered = false
        pullReleaseK = 0f
        pullCompressElapsedMs = 0f
        pullCompressDurationMs = 0f
        pullCompressStartScale = 1f
        pullCompressTargetScale = 1f
        pullLastFrameNanos = 0L
        applyPullTransforms()
        resetAvatarPivotsToCenter()
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (nativeAvatarVisible) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pullCandidate = !scrollView.canScrollVertically(-1)
                    pullDownX = ev.x
                    pullDownY = ev.y
                    pullLastY = ev.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = ev.y - pullDownY
                    val dx = ev.x - pullDownX
                    if (pullCandidate && !pullDragging && dy > pullTouchSlop && dy > abs(dx) &&
                        !scrollView.canScrollVertically(-1)) {
                        beginPullGesture(ev)
                        return true
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pullCandidate = false
            }
        } else {
            pullCandidate = false
        }
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        if (!pullDragging) return super.onTouchEvent(ev)
        when (ev.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                val delta = ev.y - pullLastY
                pullLastY = ev.y
                var nextRaw = pullRawDist + delta
                if (nextRaw < 0f) {
                    // Pushing back up consumes accumulated overscroll first; leftover goes to the list.
                    val leftover = -nextRaw
                    pullRawDist = 0f
                    updatePullDrag()
                    if (leftover > 0.5f && scrollView.canScrollVertically(1)) {
                        scrollView.scrollBy(0, leftover.toInt())
                    }
                } else {
                    pullRawDist = nextRaw
                    updatePullDrag()
                }
            }
            MotionEvent.ACTION_UP -> {
                pullDragging = false
                pullCandidate = false
                if (pullRawDist > 0.01f || pullPageOffsetPx > 0.01f) {
                    startPullRelease()
                } else {
                    resetPullVisuals()
                }
                performClick()
            }
            MotionEvent.ACTION_CANCEL -> {
                resetPullVisuals()
            }
            else -> {}
        }
        return true
    }

    private fun beginPullGesture(ev: MotionEvent) {
        pullDragging = true
        pullCandidate = false
        parent?.requestDisallowInterceptTouchEvent(true)
        interruptPullEffects()
        pullRawDist = if (pullPageOffsetPx > 0.01f) inverseRubberPull(pullPageOffsetPx) else 0f
        pullRawDist += (ev.y - pullDownY - pullTouchSlop).coerceAtLeast(0f)
        pullLastY = ev.y
        updatePullDrag()
    }

    private fun updatePullDrag() {
        pullPageOffsetPx = rubberPull(pullRawDist.coerceAtLeast(0f))
        val k = (pullPageOffsetPx / pullRefDistPx).coerceIn(0f, 1f)
        pullAvatarScale = 1f + 0.35f * k
        applyPullTransforms()
    }

    private fun rubberPull(raw: Float): Float {
        if (raw <= 0f) return 0f
        return (raw * PULL_C * pullMaxDistPx) / (raw * PULL_C + pullMaxDistPx)
    }

    private fun inverseRubberPull(y: Float): Float {
        if (y <= 0f) return 0f
        return (y * pullMaxDistPx) / (PULL_C * (pullMaxDistPx - y).coerceAtLeast(1f))
    }

    private fun interruptPullEffects() {
        cancelPullFrame()
        pullAnimating = false
        pullReleaseStage = PullReleaseStage.NONE
        pullPageVelocity = 0f
        pullAvatarVelocity = 0f
        pullWobbleActive = false
        pullWobbleTriggered = false
        pullLastFrameNanos = 0L
        startWobbleResetIfNeeded()
    }

    private fun startWobbleResetIfNeeded() {
        if (abs(pullWobbleDeg) <= 0.01f) {
            pullWobbleDeg = 0f
            return
        }
        pullWobbleResetAnimator?.cancel()
        val from = pullWobbleDeg
        val anim = ValueAnimator.ofFloat(from, 0f).apply {
            duration = PULL_WOBBLE_RESET_MS
            interpolator = PathInterpolator(0.22f, 0f, 0.36f, 1f)
            addUpdateListener { animator ->
                pullWobbleDeg = animator.animatedValue as Float
                applyPullTransforms()
            }
        }
        pullWobbleResetAnimator = anim
        anim.start()
    }

    private fun startPullRelease() {
        val k = (pullPageOffsetPx / pullRefDistPx).coerceIn(0f, 1f)
        pullReleaseK = k
        pullPageVelocity = 0f
        pullAvatarVelocity = 0f
        pullRawDist = 0f
        pullCompressStartScale = pullAvatarScale
        pullCompressTargetScale = 1f - 0.14f * k
        pullCompressDurationMs = PULL_COMPRESS_MIN_MS + PULL_COMPRESS_EXTRA_MS * k
        pullCompressElapsedMs = 0f
        pullWobbleTriggered = false
        pullWobbleActive = false
        pullReleaseStage = PullReleaseStage.COMPRESS
        pullAnimating = true
        pullLastFrameNanos = 0L
        schedulePullFrame()
    }

    private fun startPullWobble(k: Float) {
        pullWobbleResetAnimator?.cancel()
        pullWobbleResetAnimator = null
        val durationSec = 0.40f + 1.20f * k
        val freqHz = (2.5f + 3.3f * k).coerceAtMost(6.5f)
        val ampDeg = 5f + 15f * k.pow(0.85f)
        pullWobbleDurationSec = durationSec
        pullWobbleFreqHz = freqHz
        pullWobbleAmpDeg = ampDeg
        pullWobbleDecay = 4.5f / durationSec
        pullWobbleTimeSec = 0f
        pullWobbleDeg = 0f
        pullWobbleActive = true
    }

    private fun schedulePullFrame() {
        if (pullFrameScheduled) return
        pullFrameScheduled = true
        Choreographer.getInstance().postFrameCallback(pullFrameCallback)
    }

    private fun cancelPullFrame() {
        if (pullFrameScheduled) {
            Choreographer.getInstance().removeFrameCallback(pullFrameCallback)
            pullFrameScheduled = false
        }
    }

    private fun onPullFrame(frameTimeNanos: Long) {
        if (!pullAnimating) return
        val dt = if (pullLastFrameNanos == 0L) {
            1f / 120f
        } else {
            ((frameTimeNanos - pullLastFrameNanos) / 1_000_000_000f).coerceIn(0f, 0.032f)
        }
        pullLastFrameNanos = frameTimeNanos
        var justStartedWobble = false

        if (pullPageOffsetPx != 0f || pullPageVelocity != 0f) {
            val (nx, nv) = springAdvance(
                pullPageOffsetPx, pullPageVelocity,
                PULL_PAGE_STIFFNESS, PULL_PAGE_DAMPING, dt
            )
            if (abs(nx) < 0.08f && abs(nv) < 0.6f) {
                pullPageOffsetPx = 0f
                pullPageVelocity = 0f
            } else {
                pullPageOffsetPx = nx
                pullPageVelocity = nv
            }
        }

        when (pullReleaseStage) {
            PullReleaseStage.COMPRESS -> {
                val dur = pullCompressDurationMs.coerceAtLeast(1f)
                pullCompressElapsedMs += dt * 1000f
                val t = (pullCompressElapsedMs / dur).coerceIn(0f, 1f)
                val eased = pullCompressInterp.getInterpolation(t)
                pullAvatarScale = pullCompressStartScale +
                    (pullCompressTargetScale - pullCompressStartScale) * eased
                pullAvatarVelocity = 0f
                if (t >= 1f) {
                    pullAvatarScale = pullCompressTargetScale
                    pullReleaseStage = PullReleaseStage.REBOUND
                    if (pullReleaseK > 0.35f) {
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    }
                }
            }
            PullReleaseStage.REBOUND -> {
                val (nx, nv) = springAdvance(
                    pullAvatarScale - 1f, pullAvatarVelocity,
                    PULL_AVATAR_STIFFNESS, PULL_AVATAR_DAMPING, dt
                )
                pullAvatarScale = 1f + nx
                pullAvatarVelocity = nv
                if (!pullWobbleTriggered && pullReleaseK >= PULL_WOBBLE_MIN_K && pullAvatarScale >= 0.98f) {
                    pullWobbleTriggered = true
                    startPullWobble(pullReleaseK)
                    if (nativeAvatarVisible) avatarRingDrawable?.playOnce()
                    justStartedWobble = true
                }
                if (abs(nx) < 0.0008f && abs(nv) < 0.02f) {
                    pullAvatarScale = 1f
                    pullAvatarVelocity = 0f
                    pullReleaseStage = PullReleaseStage.NONE
                }
            }
            PullReleaseStage.NONE -> {}
        }

        if (justStartedWobble) {
            pullWobbleDeg = 0f
        } else if (pullWobbleActive) {
            pullWobbleTimeSec += dt
            if (pullWobbleTimeSec >= pullWobbleDurationSec) {
                pullWobbleDeg = 0f
                pullWobbleActive = false
            } else {
                val envelope = exp(-pullWobbleDecay * pullWobbleTimeSec)
                val phase = 2.0 * PI * pullWobbleFreqHz * pullWobbleTimeSec
                pullWobbleDeg = pullWobbleAmpDeg * envelope * sin(phase).toFloat()
            }
        }

        applyPullTransforms()
        val keepGoing = pullPageOffsetPx != 0f || pullPageVelocity != 0f ||
            pullReleaseStage != PullReleaseStage.NONE || pullWobbleActive
        if (keepGoing) {
            schedulePullFrame()
        } else {
            pullAnimating = false
            pullLastFrameNanos = 0L
            pullAvatarScale = 1f
            pullAvatarVelocity = 0f
            pullWobbleDeg = 0f
            applyPullTransforms()
            resetAvatarPivotsToCenter()
        }
    }

    private fun springAdvance(
        x0: Float, v0: Float, stiffness: Float, dampingRatio: Float, dt: Float
    ): Pair<Float, Float> {
        if (dt <= 0f) return x0 to v0
        val w0 = sqrt(stiffness)
        val zeta = dampingRatio.coerceIn(0.0001f, 1f)
        val alpha = zeta * w0
        val wd = w0 * sqrt(1f - zeta * zeta)
        if (wd < 0.0001f) {
            val decay = exp(-alpha * dt)
            val x = decay * (x0 + (v0 + alpha * x0) * dt)
            val v = decay * (v0 - alpha * (v0 + alpha * x0) * dt)
            return x to v
        }
        val a = x0
        val b = (v0 + alpha * x0) / wd
        val e = exp(-alpha * dt)
        val c = cos(wd * dt)
        val s = sin(wd * dt)
        val x = e * (a * c + b * s)
        val v = e * ((b * wd - alpha * a) * c + (-a * wd - alpha * b) * s)
        return x to v
    }

    @Suppress("DEPRECATION")
    private fun applyPullTransforms() {
        if (!pullPivotsApplied && avatarRing.width > 0 && avatarRing.height > 0) {
            val ringW = avatarRing.width.toFloat()
            val ringH = avatarRing.height.toFloat()
            val pivotWorldX = ringW * 0.5f
            val pivotWorldY = ringH * 0.65f
            avatarRing.pivotX = pivotWorldX
            avatarRing.pivotY = pivotWorldY
            if (avatarCircle.width > 0 && avatarCircle.height > 0) {
                avatarCircle.pivotX = (pivotWorldX - avatarCircle.left).coerceIn(0f, avatarCircle.width.toFloat())
                avatarCircle.pivotY = (pivotWorldY - avatarCircle.top).coerceIn(0f, avatarCircle.height.toFloat())
            }
            pullPivotsApplied = true
        }
        content.translationY = 0f
        rowsContainer.translationY = pullPageOffsetPx
        nameView.translationY = pullPageOffsetPx
        emailView.translationY = pullPageOffsetPx
        planView.translationY = pullPageOffsetPx
        // Header card top stays fixed; the avatar keeps the same 8% follow as before.
        avatarRing.translationY = 0.08f * pullPageOffsetPx
        avatarRing.translationX = pullWobbleDeg * PULL_WOBBLE_DRIFT_DP * pullDensity
        val scale = pullAvatarScale.coerceAtLeast(0.5f)
        avatarRing.scaleX = scale
        avatarRing.scaleY = scale
        avatarRing.rotation = 0.35f * pullWobbleDeg
        avatarCircle.rotation = 0.65f * pullWobbleDeg
        val active = pullPageOffsetPx != 0f || scale != 1f || pullWobbleDeg != 0f ||
            pullDragging || pullAnimating
        avatarRing.translationZ = if (active) 1f else 0f
        if (active) {
            if (!pullHeaderStretched || header.background !== pullHeaderBgDrawable) {
                val radius = context.shellDp(24).toFloat()
                val bg = pullHeaderBgDrawable ?: StretchHeaderDrawable(radius, palette.surface).also {
                    pullHeaderBgDrawable = it
                }
                bg.setFillColor(palette.surface)
                header.background = bg
                pullHeaderStretched = true
            }
            val extra = pullPageOffsetPx.coerceAtLeast(0f)
            val bg = pullHeaderBgDrawable
            if (bg != null && bg.extraBottom != extra) {
                bg.extraBottom = extra
                if (header.width > 0 && header.height > 0) {
                    header.invalidate(0, 0, header.width, header.height + extra.toInt() + 2)
                }
            }
        } else if (pullHeaderStretched) {
            pullHeaderStretched = false
            pullHeaderBgDrawable?.extraBottom = 0f
            header.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        }
    }

    private fun resetAvatarPivotsToCenter() {
        pullPivotsApplied = false
        avatarRing.pivotX = avatarRing.width / 2f
        avatarRing.pivotY = avatarRing.height / 2f
        avatarCircle.pivotX = avatarCircle.width / 2f
        avatarCircle.pivotY = avatarCircle.height / 2f
    }

    fun setTransitionLayerContent(alpha: Float, scale: Float = 1f, translationY: Float = 0f) {
        scrollView.alpha = alpha
        scrollView.scaleX = scale
        scrollView.scaleY = scale
        scrollView.translationY = translationY
    }

    fun resetScrollForTransition() {
        resetPullVisuals()
        scrollView.scrollTo(0, 0)
    }

    internal fun snapshotAvatarVisual(): AvatarVisual {
        val initialText = avatarInitial.text?.toString().orEmpty().ifEmpty { "A" }
        return AvatarVisual(
            bitmap = avatarBitmap,
            initial = initialText,
            googleRing = !isSignedOutState() && isGoogleMemberPlan(currentPlan),
            circleColor = palette.surfaceAlt,
            initialColor = palette.accent,
            ringGapColor = palette.surface,
            key = avatarKey,
            instantBitmap = avatarInstant
        )
    }

    fun applyPalette() {
        setBackgroundColor(palette.background)
        scrollView.setBackgroundColor(palette.background)
        header.background = if (pullHeaderStretched) {
            pullHeaderBgDrawable?.setFillColor(palette.surface)
            pullHeaderBgDrawable
        } else {
            shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        }
        divider.setBackgroundColor(palette.divider)
        applyAvatarRing()
        avatarCircle.background = shellOvalBg(palette.surfaceAlt)
        avatarInitial.setTextColor(palette.accent)
        nameView.setTextColor(palette.text)
        emailView.setTextColor(palette.textSecondary)
        planView.setTextColor(palette.accent)
        planView.background = shellRoundedBg(palette.accentContainer, context.shellDp(999).toFloat())
        rowsContainer.setBackgroundColor(palette.background)
        for (i in 0 until rowsContainer.childCount) {
            val card = rowsContainer.getChildAt(i) as? LinearLayout ?: continue
            if (card === accountCard) continue
            card.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
            for (j in 0 until card.childCount) {
                val child = card.getChildAt(j)
                if (child !is ShellRowView) child.setBackgroundColor(palette.divider)
            }
        }
        val rowBg = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
        addAccountRow.background = rowBg
        scanRow.background = rowBg
        signOutRow.background = rowBg
        upgradeRow.background = rowBg
        settingsRow.background = rowBg
        listOf(addAccountRow, scanRow, signOutRow, upgradeRow, settingsRow).forEach { it.applyPalette(palette) }
        upgradeRow.setIconTint(palette.text)
        upgradeRow.titleView.setTextColor(palette.text)
        addAccountRow.setIconTint(palette.text)
        scanRow.setIconTint(palette.text)
        settingsRow.setIconTint(palette.text)
        signOutRow.setIconTint(palette.text)
        refreshAccountList()
    }

    companion object {
        private const val BACK_BUTTON_SIZE_DP = 48
        private const val REMOVED_TOP_BAR_HEIGHT_DP = 58
        private const val PULL_MAX_DIST_DP = 180f
        private const val PULL_REF_DIST_DP = 120f
        private const val PULL_C = 0.55f
        private const val PULL_PAGE_DAMPING = 0.76f
        private const val PULL_PAGE_STIFFNESS = 380f
        private const val PULL_AVATAR_DAMPING = 0.55f
        private const val PULL_AVATAR_STIFFNESS = 580f
        private const val PULL_WOBBLE_MIN_K = 0.08f
        private const val PULL_COMPRESS_MIN_MS = 105f
        private const val PULL_COMPRESS_EXTRA_MS = 45f
        private const val PULL_WOBBLE_RESET_MS = 100L
        private const val PULL_WOBBLE_DRIFT_DP = 0.4f
    }
}



data class StoredAccount(val email:String,val name:String,val avatarUrl:String,val plan:String)

class MultiAccountStore(context: Context) {
    companion object {
        private const val PREFS_NAME = "antigravity_multi_accounts"
        private const val KEY_ACCOUNTS = "accounts_json"
        private const val KEY_ACTIVE_EMAIL = "active_email"
    }

    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun list(): List<StoredAccount> {
        val raw = prefs.getString(KEY_ACCOUNTS, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            val result = ArrayList<StoredAccount>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val email = obj.optString("email", "").trim()
                if (email.isEmpty()) continue
                result.add(StoredAccount(
                    email = email,
                    name = obj.optString("name", ""),
                    avatarUrl = obj.optString("avatarUrl", obj.optString("avatar", "")),
                    plan = obj.optString("plan", "")
                ))
            }
            result
        } catch (e: Exception) {
            emptyList()
        }
    }

    fun upsertFromProfileJson(json: String) {
        if (json.isBlank()) return
        try {
            val obj = JSONObject(json)
            if (obj.optBoolean("signedOut", false)) return
            val email = obj.optString("email", "").trim()
            if (email.isEmpty()) return
            val name = obj.optString("name", "").trim()
            val avatarUrl = obj.optString("avatarUrl", obj.optString("avatar", "")).trim()
            val tierSource = obj.optString("tierSource", "").trim()
            val incomingPlan = obj.optString("plan", "").trim()
            val existing = list().firstOrNull { it.email.equals(email, true) }?.plan.orEmpty()
            val plan = resolveSafePlan(existing, incomingPlan, tierSource)
            val accounts = list().filterNot { it.email.equals(email, ignoreCase = true) }.toMutableList()
            accounts.add(0, StoredAccount(email, name, avatarUrl, plan))
            save(accounts)
            if (activeEmail().isBlank()) setActive(email)
        } catch (e: Exception) {
            // Ignore malformed profile payloads.
        }
    }

    fun activeEmail(): String = prefs.getString(KEY_ACTIVE_EMAIL, "")?.trim().orEmpty()

    fun active(): StoredAccount? {
        val email = activeEmail()
        return list().firstOrNull { it.email.equals(email, ignoreCase = true) }
    }

    fun setActive(email: String) {
        prefs.edit().putString(KEY_ACTIVE_EMAIL, email.trim()).apply()
    }

    fun remove(email: String) {
        val key = email.trim()
        val remaining = list().filterNot { it.email.equals(key, ignoreCase = true) }
        save(remaining)
        if (activeEmail().equals(key, ignoreCase = true)) {
            setActive(remaining.firstOrNull()?.email.orEmpty())
        }
    }

    private fun save(accounts: List<StoredAccount>) {
        val arr = JSONArray()
        for (account in accounts) {
            arr.put(JSONObject().apply {
                put("email", account.email)
                put("name", account.name)
                put("avatarUrl", account.avatarUrl)
                put("plan", account.plan)
            })
        }
        prefs.edit().putString(KEY_ACCOUNTS, arr.toString()).apply()
    }
}
