package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Native Google-style Profile screen with synced account header and navigation entries. */
class ProfileView(context: Context) : LinearLayout(context) {

    var palette: ShellPalette = ShellPalette.of(false)
        set(value) {
            field = value
            applyPalette()
        }

    var onAddAccount: (() -> Unit)? = null
    var onScanConnect: (() -> Unit)? = null
    var onSignIn: (() -> Unit)? = null
    var onSignOut: (() -> Unit)? = null
    var onUpgrade: (() -> Unit)? = null
    var onSettings: (() -> Unit)? = null
    var onAvatarLoaded: ((Bitmap) -> Unit)? = null

    private val scrollView = ScrollView(context)
    private val header = LinearLayout(context)
    private val avatarRing = FrameLayout(context)
    private val avatarCircle = FrameLayout(context)
    private val avatarImage = ImageView(context)
    private val avatarInitial = TextView(context)
    private val nameView = TextView(context)
    private val emailView = TextView(context)
    private val planView = TextView(context)
    private val divider = View(context)
    private val rowsContainer = LinearLayout(context)

    private val addAccountRow: ShellRowView
    private val scanRow: ShellRowView
    private val signOutRow: ShellRowView
    private val upgradeRow: ShellRowView
    private val settingsRow: ShellRowView

    private var avatarUrl: String = ""
    private var avatarBitmap: Bitmap? = null
    private var currentName: String = "Google Account"
    private var currentEmail: String = ""
    private var currentPlan: String = ""
    private var signedOut: Boolean = false

    init {
        orientation = VERTICAL
        background = ColorDrawable(palette.background)

        scrollView.isFillViewport = true
        scrollView.overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        addView(scrollView, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        val content = LinearLayout(context).apply {
            orientation = VERTICAL
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        scrollView.addView(content, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ))

        // Account header: Google-style avatar with blue ring, name, email, plan badge.
        header.apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(context.shellDp(24), context.shellDp(30), context.shellDp(24), context.shellDp(24))
        }
        avatarRing.apply {
            layoutParams = LinearLayout.LayoutParams(context.shellDp(104), context.shellDp(104))
            contentDescription = context.getString(R.string.profile_title)
        }
        avatarCircle.apply {
            layoutParams = FrameLayout.LayoutParams(context.shellDp(84), context.shellDp(84), Gravity.CENTER)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: android.graphics.Outline) {
                    outline.setOval(0, 0, view.width, view.height)
                }
            }
        }
        avatarInitial.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 34f)
            typeface = ShellFonts.medium(context)
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarImage.apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        avatarCircle.addView(avatarInitial)
        avatarCircle.addView(avatarImage)
        avatarRing.addView(avatarCircle)
        header.addView(avatarRing)

        nameView.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 22f)
            typeface = ShellFonts.medium(context)
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.shellDp(14), 0, 0)
        }
        header.addView(nameView)

        emailView.apply {
            gravity = Gravity.CENTER
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = ShellFonts.regular(context)
            maxLines = 1
            isSingleLine = true
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(0, context.shellDp(4), 0, 0)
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
        ).apply { topMargin = context.shellDp(10) })

        val headerLp = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            setMargins(context.shellDp(16), context.shellDp(18), context.shellDp(16), context.shellDp(12))
        }
        header.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        content.addView(header, headerLp)

        // Hidden legacy divider kept for applyPalette() compatibility.
        divider.layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0)
        divider.visibility = View.GONE
        content.addView(divider)

        rowsContainer.orientation = VERTICAL
        rowsContainer.setPadding(context.shellDp(16), context.shellDp(0), context.shellDp(16), context.shellDp(28))
        content.addView(rowsContainer, LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        addAccountRow = ShellRowView(context, palette, R.drawable.ic_person_add, context.getString(R.string.profile_add_account))
        scanRow = ShellRowView(context, palette, R.drawable.ic_qr_scan, context.getString(R.string.profile_scan_connect))
        signOutRow = ShellRowView(context, palette, R.drawable.ic_logout, context.getString(R.string.profile_sign_out))
        upgradeRow = ShellRowView(context, palette, R.drawable.ic_gemini_sparkle, context.getString(R.string.profile_upgrade_ultra), titleColor = palette.accent)
        settingsRow = ShellRowView(context, palette, R.drawable.ic_settings, context.getString(R.string.profile_settings))

        addAccountRow.setOnClickListener { onAddAccount?.invoke() }
        scanRow.setOnClickListener { onScanConnect?.invoke() }
        signOutRow.setOnClickListener {
            if (isSignedOutState()) onSignIn?.invoke() else onSignOut?.invoke()
        }
        upgradeRow.setOnClickListener { onUpgrade?.invoke() }
        settingsRow.setOnClickListener { onSettings?.invoke() }

        fun makeCardGroup(): LinearLayout = LinearLayout(context).apply {
            orientation = VERTICAL
            background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
            clipToOutline = true
            layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = context.shellDp(12)
            }
        }
        fun addCardDivider(card: LinearLayout) {
            card.addView(View(context).apply {
                setBackgroundColor(palette.background)
                layoutParams = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, context.shellDp(2))
            })
        }

        val upgradeCard = makeCardGroup().apply {
            addView(upgradeRow)
        }
        val actionsCard = makeCardGroup().apply {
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
    }

    fun applyProfileJson(json: String?) {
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
            val hasAvatar = (obj.has("avatarUrl") && !obj.isNull("avatarUrl")) ||
                (obj.has("avatar") && !obj.isNull("avatar"))
            val incomingName = if (hasName) obj.optString("name", "").trim() else currentName
            val email = if (hasEmail) obj.optString("email", "").trim() else currentEmail
            val plan = if (hasPlan) obj.optString("plan", "").trim() else currentPlan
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
        refreshAuthRow()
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
        if (avatarUrl.isNotEmpty() && avatarUrl != this.avatarUrl) {
            this.avatarUrl = avatarUrl
            loadAvatar(avatarUrl)
        } else if (avatarUrl.isEmpty()) {
            this.avatarUrl = ""
            avatarBitmap = null
            avatarImage.setImageDrawable(null)
            avatarImage.visibility = View.GONE
            avatarInitial.visibility = View.VISIBLE
        }
    }

    private fun loadAvatar(url: String) {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return
        val cached = AvatarMemoryCache.get(url)
        if (cached != null) {
            applyAvatarBitmap(cached)
            return
        }
        Thread({
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 5000
                    readTimeout = 5000
                    instanceFollowRedirects = true
                    setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36")
                }
                if (conn.responseCode !in 200..299) return@Thread
                val bytes = conn.inputStream.use { input ->
                    val buf = java.io.ByteArrayOutputStream()
                    val tmp = ByteArray(8192)
                    var total = 0
                    while (true) {
                        val n = input.read(tmp)
                        if (n <= 0) break
                        total += n
                        if (total > 512 * 1024) break
                        buf.write(tmp, 0, n)
                    }
                    buf.toByteArray()
                }
                val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@Thread
                AvatarMemoryCache.put(url, bitmap)
                post {
                    if (this.avatarUrl == url) applyAvatarBitmap(bitmap)
                }
            } catch (e: Exception) {
                // Keep initials fallback on failure.
            } finally {
                conn?.disconnect()
            }
        }, "profile-avatar").apply { isDaemon = true }.start()
    }

    private fun applyAvatarBitmap(bitmap: Bitmap) {
        avatarBitmap = bitmap
        avatarImage.setImageBitmap(bitmap)
        avatarImage.visibility = View.VISIBLE
        avatarInitial.visibility = View.GONE
        onAvatarLoaded?.invoke(bitmap)
    }

    fun applyPalette() {
        setBackgroundColor(palette.background)
        scrollView.setBackgroundColor(palette.background)
        header.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
        divider.setBackgroundColor(palette.divider)
        avatarRing.background = GoogleOneAvatarRingDrawable(
            strokeWidthPx = context.shellDp(4).toFloat(),
            gapBgColor = palette.surface
        )
        avatarCircle.background = shellOvalBg(palette.surfaceAlt)
        avatarInitial.setTextColor(palette.accent)
        nameView.setTextColor(palette.text)
        emailView.setTextColor(palette.textSecondary)
        planView.setTextColor(palette.accent)
        planView.background = shellRoundedBg(palette.accentContainer, context.shellDp(999).toFloat())
        rowsContainer.setBackgroundColor(palette.background)
        for (i in 0 until rowsContainer.childCount) {
            val card = rowsContainer.getChildAt(i) as? LinearLayout ?: continue
            card.background = shellRoundedBg(palette.surface, context.shellDp(24).toFloat())
            for (j in 0 until card.childCount) {
                val child = card.getChildAt(j)
                if (child !is ShellRowView) child.setBackgroundColor(palette.background)
            }
        }
        val rowBg = shellRippleBg(Color.TRANSPARENT, 0f, palette.ripple)
        addAccountRow.background = rowBg
        scanRow.background = rowBg
        signOutRow.background = rowBg
        upgradeRow.background = rowBg
        settingsRow.background = rowBg
        listOf(addAccountRow, scanRow, signOutRow, upgradeRow, settingsRow).forEach { it.applyPalette(palette) }
        upgradeRow.setIconTint(if (palette.dark) 0xFF8AB4F8.toInt() else 0xFF1A73E8.toInt())
        upgradeRow.titleView.setTextColor(if (palette.dark) 0xFF8AB4F8.toInt() else 0xFF1A73E8.toInt())
        addAccountRow.setIconTint(palette.textSecondary)
        scanRow.setIconTint(palette.textSecondary)
        settingsRow.setIconTint(palette.textSecondary)
        signOutRow.setIconTint(if (palette.dark) 0xFFF28B82.toInt() else 0xFFD93025.toInt())
    }
}

/** Tiny in-memory cache for fetched profile avatars (keeps memory bounded). */
internal object AvatarMemoryCache {
    private val map = object : android.util.LruCache<String, Bitmap>(8) {}
    fun get(url: String): Bitmap? = map.get(url)
    fun put(url: String, bitmap: Bitmap) { map.put(url, bitmap) }
}
