package com.antigravity.remoteapp

import android.Manifest
import android.app.TimePickerDialog
import android.annotation.SuppressLint
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.InputType
import android.text.Spannable
import android.text.SpannableStringBuilder
import android.text.style.ForegroundColorSpan
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/** Native shell modes for MainActivity. */
enum class ShellMode {
    CONVERSATIONS, CONVERSATION_CARD, AUTOMATIONS, PLUGINS, PROFILE, SETTINGS, PLAIN
}

/**
 * Single-activity host around the process-wide WebView and the native v1.3.0 shell.
 *
 * Layout is edge-to-edge with a full-screen root: native base layer (Conversations / Profile),
 * swipe-back WebView card, native chrome (bottom nav + permission guide), native subpage stack,
 * and a top overlay container for OAuth / snapshot overlays. The WebView is never destroyed,
 * paused or asked to pause timers.
 */
class MainActivity : AppCompatActivity() {

    companion object {
        private const val TAG = "MainActivity"
        private const val PATCH_STYLE_ID = "ag_mobile_patch_style"

        /** True while MainActivity is resumed; read by KeepAliveService warm-hold timeout. */
        @Volatile
        var isForeground = false

        private const val SNAPSHOT_TIMEOUT_MS = 6000L
        private const val REMOTE_SNAPSHOT_TIMEOUT_MS = 1500L
        private const val REMOTE_SNAPSHOT_STALE_MS = 10 * 60 * 1000L
        private const val CONTEXT_USAGE_INJECT_DELAY_MS = 1000L
        private const val SETTINGS_FALLBACK_DELAY_MS = 5000L
        private val BLOCKED_FETCH_DESTS = setOf(
            "image", "video", "audio", "track", "font", "embed", "object"
        )
        private val BLOCKED_MEDIA_FONT_EXTENSIONS = setOf(
            // Images
            "png", "jpg", "jpeg", "jfif", "gif", "webp", "bmp", "svg", "svgz", "ico", "cur",
            "avif", "jxl", "heic", "heif", "apng", "tif", "tiff",
            // Video
            "mp4", "m4v", "mov", "webm", "mkv", "avi", "wmv", "flv", "mpg", "mpeg", "ogv",
            "3gp", "3g2", "m3u8", "mpd", "m4s", "m2ts", "mts",
            // Audio
            "mp3", "wav", "ogg", "oga", "flac", "aac", "m4a", "opus", "weba", "wma", "aiff",
            "aif", "mid", "midi", "mka",
            // Fonts
            "woff", "woff2", "ttf", "otf", "eot", "sfnt", "ttc", "pfb", "pfm", "afm"
        )
        private val UUID_IN_URL_RE = Regex("[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}")
        private val CONVERSATION_PATH_RE = Regex("/c/[a-fA-F0-9]{8}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{4}-[a-fA-F0-9]{12}(?=/|$)")
        private val CONVERSATION_QUERY_KEYS = setOf("conversationid", "cascadeid", "conversation_id", "cascade_id")
        private val assetCache = HashMap<String, String>()
    }

    private lateinit var rootContainer: FrameLayout
    private lateinit var tabSwipeHost: TabSwipeContainer
    private lateinit var baseLayer: FrameLayout
    private lateinit var conversationsView: ConversationsView
    private lateinit var profileView: ProfileView
    private lateinit var webContainer: FrameLayout
    private lateinit var headlessEngineHost: FrameLayout
    private lateinit var webCardHost: SwipeBackCardLayout
    private lateinit var webTransitionVeil: FrameLayout
    private lateinit var webTransitionSnapshot: ImageView
    private lateinit var cardBackButton: ImageView
    private lateinit var chatTopBar: LinearLayout
    private lateinit var chatTopBackBtn: ImageView
    private lateinit var chatModelPill: LinearLayout
    private lateinit var chatModelText: TextView
    private lateinit var chatPermissionsBtn: ImageView
    private var veilHideRunnable: Runnable? = null
    private var activeWebCacheKey: String = ""
    private var pendingTargetConversationId: String = ""
    private lateinit var chromeLayer: FrameLayout
    private lateinit var conversationsPullAura: View
    private lateinit var navBar: ShellNavBarView
    private lateinit var subpageHost: FrameLayout
    private lateinit var overlayContainer: FrameLayout

    private val subpageStack = ArrayDeque<ShellSubPageView>()
    private var connectionView: ConnectionSettingsView? = null
    private var notificationView: NotificationSettingsView? = null
    private var settingsFallbackView: SettingsFallbackView? = null
    private var settingsRootView: SettingsRootView? = null
    private var dataStorageView: DataStorageSettingsView? = null

    private var currentMode: ShellMode = ShellMode.CONVERSATIONS
    private var currentTab: ShellTab = ShellTab.CONVERSATIONS
    private var firstCardMode: String = "newchat"
    private var fromSettings: Boolean = false
    private var returnTabOnCardClose: ShellTab = ShellTab.CONVERSATIONS
    private var firstName: String = ""
    private var lastShellRoute: String = ""
    private var pendingSettingsCard: Boolean = false
    private var pendingOpenConversationUrl: String? = null
    private var settingsFallbackRunnable: Runnable? = null

    private var oauthOverlay: FrameLayout? = null
    private var oauthWebView: WebView? = null
    private var pendingFileCallback: ValueCallback<Array<Uri>>? = null

    private var isDesktopUa = false
    private var currentDark = false
    private var currentPaletteDark = false
    private var currentBgColor = Color.WHITE

    private var insetLeft = 0
    private var insetTop = 0
    private var insetRight = 0
    private var insetBarsBottom = 0
    private var imeBottom = 0

    private var guideBar: View? = null
    private var guideNotifyButton: TextView? = null
    private var guideBatteryButton: TextView? = null
    private var guideDismissed = false

    private var deepLinkHandled = false
    private var pendingOpenTerminal = false
    private var snapshotOverlay: View? = null
    private var snapshotDismissRunnable: Runnable? = null
    private var snapshotSessionActive = false

    private val uiHandler = Handler(Looper.getMainLooper())

    private val fileChooserLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            val callback = pendingFileCallback
            pendingFileCallback = null
            if (callback == null) return@registerForActivityResult
            val data = result.data
            if (result.resultCode != RESULT_OK || data == null) {
                callback.onReceiveValue(null)
                return@registerForActivityResult
            }
            val clip = data.clipData
            val uris: Array<Uri>? = when {
                clip != null -> Array(clip.itemCount) { index -> clip.getItemAt(index).uri }
                data.data != null -> arrayOf(data.data!!)
                else -> null
            }
            callback.onReceiveValue(uris)
        }

    private val notificationPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            updatePermissionGuide()
            refreshConnectionState()
            refreshNotificationState()
            if (!granted) {
                Toast.makeText(this, R.string.guide_enable_notification, Toast.LENGTH_SHORT).show()
            }
        }

    private val cameraPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startQrScan()
            } else {
                Toast.makeText(this, R.string.qr_scan_camera_denied, Toast.LENGTH_SHORT).show()
            }
        }

    private val scanLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val contents = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RESULT)
                ?: return@registerForActivityResult
            val trimmed = contents.trim()
            if (trimmed.startsWith("agbridge://", ignoreCase = true) || trimmed.contains("\"ag_bridge_pair\"")) {
                handlePairQrPayload(trimmed)
                return@registerForActivityResult
            }
            val parsed = QrPayloadParser.parse(trimmed)
            val url = parsed.url
            if (url == null) {
                val host = try { Uri.parse(trimmed).host.orEmpty() } catch (_: Exception) { "" }
                if (host.isNotBlank()) Log.w(TAG, "QR rejected host=$host")
                val msg = if (parsed.errorRes == R.string.qr_scan_not_official && host.isNotBlank()) {
                    "${getString(R.string.qr_scan_not_official)} ($host)"
                } else {
                    getString(parsed.errorRes ?: R.string.qr_scan_invalid)
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                return@registerForActivityResult
            }
            Toast.makeText(this, R.string.qr_scan_opened, Toast.LENGTH_SHORT).show()
            openDeepLinkCard(url)
        }

    private val pairCameraPermissionLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                launchPairScanner()
            } else {
                Toast.makeText(this, R.string.qr_scan_camera_denied, Toast.LENGTH_SHORT).show()
            }
        }

    private val pairScanLauncher: ActivityResultLauncher<Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val contents = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RESULT)
                ?: return@registerForActivityResult
            handlePairQrPayload(contents)
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        configureCutoutMode()
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }

        val savedBg = AppPrefs.lastThemeBg(this)
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        currentDark = if (savedBg != null) AppPrefs.lastThemeDark(this) else night
        currentBgColor = savedBg ?: if (night) 0xFF121212.toInt() else Color.WHITE
        window.decorView.setBackgroundColor(currentBgColor)

        rootContainer = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(currentBgColor)
        }

        baseLayer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(currentBgColor)
        }
        conversationsView = ConversationsView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        profileView = ProfileView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }
        baseLayer.addView(conversationsView)
        baseLayer.addView(profileView)

        webContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(currentBgColor)
        }
        webCardHost = SwipeBackCardLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(currentBgColor)
            visibility = View.GONE
            swipeEnabled = false
        }
        webCardHost.addView(webContainer)

        webTransitionSnapshot = ImageView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.MATRIX
            visibility = View.GONE
        }
        webTransitionVeil = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(if (currentDark) 0xFF131314.toInt() else Color.WHITE)
            visibility = View.GONE
            isClickable = false
            isFocusable = false
            addView(webTransitionSnapshot)
        }

        cardBackButton = ImageView(this).apply {
            setImageResource(R.drawable.ic_arrow_back)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = getString(R.string.card_back)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = shellOvalBg(if (currentDark) 0xCC2D2E30.toInt() else 0xCCFFFFFF.toInt())
            setColorFilter(ShellPalette.of(currentDark).text)
            elevation = dp(4).toFloat()
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.START).apply {
                topMargin = dp(8)
                marginStart = dp(8)
            }
            setOnClickListener { handleCardBack() }
        }

        // Translucent top-to-bottom fading conversation top bar (108dp, fades from ~1/3 down)
        val initialPalette = ShellPalette.of(currentDark)
        chatTopBackBtn = shellIcon(R.drawable.ic_arrow_back, initialPalette.text, 24).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = shellOvalBg(if (currentDark) 0xFF282A2C.toInt() else Color.WHITE)
            elevation = dp(3).toFloat()
            contentDescription = getString(R.string.card_back)
            layoutParams = LinearLayout.LayoutParams(dp(40), dp(40))
            setOnClickListener { handleCardBack() }
        }
        chatModelText = shellText("Model", initialPalette.text, 20f, bold = false, maxLines = 1).apply {
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        chatModelPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            elevation = 0f
            setPadding(dp(8), dp(8), dp(8), dp(8))
            background = shellRippleBg(Color.TRANSPARENT, dp(18).toFloat(), initialPalette.ripple)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginStart = dp(8)
            }
            addView(chatModelText)
            addView(
                shellText(" ▾", initialPalette.textSecondary, 18f, bold = false).apply {
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                }
            )
            setOnClickListener {
                WebViewHolder.postToAppFrame(JSONObject().put("cmd", "clickModelSelector"))
            }
        }
        val topSpacer = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        }
        chatPermissionsBtn = shellIcon(R.drawable.ic_shield_check, initialPalette.textSecondary, 32).apply {
            setPadding(dp(11), dp(11), dp(11), dp(11))
            background = shellRippleBg(Color.TRANSPARENT, dp(27).toFloat(), initialPalette.ripple)
            contentDescription = "Permissions"
            layoutParams = LinearLayout.LayoutParams(dp(54), dp(54))
            setOnClickListener {
                WebViewHolder.postToAppFrame(JSONObject().put("cmd", "clickPermissions"))
            }
        }
        chatTopBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.TOP or Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(64))
            background = chatTopBarGradient(currentDark)
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(132),
                Gravity.TOP
            )
            addView(chatTopBackBtn)
            addView(chatModelPill)
            addView(topSpacer)
            addView(chatPermissionsBtn)
        }

        chromeLayer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
            clipChildren = false
            clipToPadding = false
        }
        conversationsPullAura = View(this).apply {
            visibility = View.GONE
            alpha = 0f
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(1),
                Gravity.BOTTOM
            )
        }
        chromeLayer.addView(conversationsPullAura)
        navBar = ShellNavBarView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
            palette = ShellPalette.of(currentDark)
            selectedTab = currentTab
            onTabSelected = { tab -> selectTab(tab) }
        }
        chromeLayer.addView(navBar)

        subpageHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            visibility = View.GONE
        }

        overlayContainer = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            isClickable = false
            isFocusable = false
        }

        headlessEngineHost = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.TRANSPARENT)
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        }

        tabSwipeHost = TabSwipeContainer(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            onSwipeLeft = { swipeToAdjacentTab(+1) }
            onSwipeRight = { swipeToAdjacentTab(-1) }
        }
        tabSwipeHost.addView(baseLayer)
        tabSwipeHost.addView(webCardHost)

        // Keep the headless engine at the bottom of the z-order, always VISIBLE and full-size,
        // behind the opaque native UI layers.
        rootContainer.addView(headlessEngineHost)
        rootContainer.addView(tabSwipeHost)
        rootContainer.addView(chromeLayer)
        rootContainer.addView(subpageHost)
        rootContainer.addView(overlayContainer)
        setContentView(rootContainer)

        conversationsView.palette = ShellPalette.of(currentDark)
        conversationsView.onConversationSelected = { item -> openConversationItem(item) }
        conversationsView.onNewChatRequested = { openNewChatCard() }
        conversationsView.onTerminalRequested = { openTerminalWithAuth() }
        conversationsView.onLoadMoreRequested = {
            WebViewHolder.postToAppFrame(JSONObject().put("cmd", "loadMoreConversations"))
        }
        conversationsView.onPullAuraChanged = { pullPx, progress ->
            updateConversationsPullAura(pullPx, progress)
        }
        conversationsView.onConversationAction = { item, action, newTitle ->
            val payload = JSONObject()
                .put("cmd", "conversationAction")
                .put("id", item.id)
                .put("action", action)
            if (!newTitle.isNullOrBlank()) {
                payload.put("newTitle", newTitle)
            }
            WebViewHolder.postToAppFrame(payload)
        }
        profileView.palette = ShellPalette.of(currentDark)
        profileView.onAddAccount = { handleAddAccount() }
        profileView.onScanConnect = { launchQrScan() }
        profileView.onSignIn = { openSignInFlow() }
        profileView.onSignOut = { confirmSignOut() }
        profileView.onUpgrade = { handleUpgrade() }
        profileView.onSettings = { openSettingsCard() }
        profileView.onAvatarLoaded = { bitmap -> navBar.setAvatarBitmap(bitmap) }

        webCardHost.onSwipeBackCompleted = { handleCardClosedBySwipe() }

        window.decorView.setBackgroundColor(currentBgColor)
        applyWebTheme(currentDark, currentBgColor)

        ViewCompat.setOnApplyWindowInsetsListener(rootContainer) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            applySafeInsets(
                bars.left,
                bars.top,
                bars.right,
                bars.bottom,
                ime.bottom
            )
            insets
        }
        ViewCompat.requestApplyInsets(rootContainer)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                handleBackPressed()
            }
        })

        AndroidBridge.themeListener = { isDark, color -> applyWebTheme(isDark, color) }
        AndroidBridge.pageInteractiveListener = { _ ->
            Log.i("AG_PERF", "PageInteractive")
            dismissSnapshot()
        }
        AndroidBridge.conversationsListener = { json ->
            ShellCache.saveConversations(this, json)
            conversationsView.setConversationsJson(json)
            conversationsView.setLoading(false)
        }
        AndroidBridge.profileListener = { json ->
            ShellCache.saveProfile(this, json)
            profileView.applyProfileJson(json)
            updateFirstNameFromProfile(json)
        }
        AndroidBridge.shellStateListener = { json -> handleShellState(json) }
        AndroidBridge.swipeLockListener = { locked ->
            webCardHost.swipeLocked = locked
            if (::tabSwipeHost.isInitialized) tabSwipeHost.swipeLocked = locked
        }
        AndroidBridge.connectionSettingsListener = { openConnectionSubpage() }
        AndroidBridge.notificationSettingsListener = { openNotificationsSubpage() }
        AndroidBridge.shellActionResultListener = { action, ok ->
            when {
                action == "openSettings" && ok -> {
                    cancelSettingsFallbackCheck()
                    // Wait for handleShellState(isSettings) to reveal so the sheet is painted first.
                }
                action == "openSettings" && !ok && currentMode == ShellMode.SETTINGS -> {
                    hideWebTransitionVeil(0L)
                    showSettingsFallback()
                }
                action == "settingsBack" -> {
                    pendingSettingsBackRunnable?.let { uiHandler.removeCallbacks(it) }
                    pendingSettingsBackRunnable = null
                    if (!ok && currentMode == ShellMode.SETTINGS) {
                        animateCloseWebCard()
                    }
                }
                action == "openConversation" && ok -> {
                    pendingOpenConversationUrl = null
                }
                action == "openConversation" && !ok && currentMode == ShellMode.CONVERSATION_CARD -> {
                    val fallback = pendingOpenConversationUrl
                    pendingOpenConversationUrl = null
                    if (!fallback.isNullOrBlank() && QrPayloadParser.isOfficialUrl(fallback)) {
                        WebViewHolder.loadUrl(fallback)
                    } else {
                        hideWebTransitionVeil(80L)
                    }
                }
                action.startsWith("outboxSent:") -> {
                    val sentId = action.removePrefix("outboxSent:")
                    if (outboxInFlightId == sentId) outboxInFlightId = null
                    if (ok) {
                        OutboxStore.remove(this, sentId)
                        Toast.makeText(this, "Queued message sent to Antigravity", Toast.LENGTH_SHORT).show()
                        if (OutboxStore.count(this) > 0) {
                            uiHandler.postDelayed({ maybeFlushOutbox(lastShellConversationId) }, 1400L)
                        }
                    }
                }
                (action == "openTab:automations" || action == "openTab:plugins") && !ok &&
                    (currentMode == ShellMode.AUTOMATIONS || currentMode == ShellMode.PLUGINS) -> {
                    val targetTab = if (currentMode == ShellMode.PLUGINS) "plugins" else "automations"
                    val cur = WebViewHolder.currentUrl()
                    if (Regex("/(?:remote/)?r(?:/|$)", RegexOption.IGNORE_CASE).containsMatchIn(cur)) {
                        pendingWebTabAfterLoad = targetTab
                        showWebTransitionVeil(targetTab, 4500L)
                        WebViewHolder.loadUrl(KeepAliveService.START_URL)
                    } else {
                        hideWebTransitionVeil(80L)
                    }
                }
            }
        }

        if (!AppPrefs.isLightweight(this)) {
            startKeepAliveService()
        } else {
            stopService(Intent(this, KeepAliveService::class.java))
        }
        Thread { LocalStorageManager.pruneExpiredCache(applicationContext) }.start()
        BridgeAutoDiscovery.discoverAndPairIfNeeded(applicationContext)

        setupPermissionGuide()
        attachMainWebView()
        webContainer.addView(webTransitionVeil)
        webContainer.addView(chatTopBar)
        webContainer.addView(cardBackButton)

        conversationsView.setConversationsJson(ShellCache.conversationsJson(this))
        conversationsView.setLoading(true)
        profileView.applyProfileJson(ShellCache.profileJson(this))

        deepLinkHandled = false
        val initialDeepLink = officialDeepLink(intent)
        handleDeepLink(intent)
        if (initialDeepLink == null && !pendingOpenTerminal) {
            showConversationsScreen()
            openNewChatCard()
        } else if (initialDeepLink != null) {
            showConversationsScreen()
            openDeepLinkCard(initialDeepLink)
        } else {
            showConversationsScreen()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        deepLinkHandled = false
        val link = officialDeepLink(intent)
        handleDeepLink(intent)
        if (link != null) {
            openDeepLinkCard(link)
        }
    }

    override fun onResume() {
        super.onResume()
        isForeground = true
        if (AppPrefs.isLightweight(this)) {
            KeepAliveService.cancelWarmHold(this)
            WebViewHolder.setRendererImportant()
        }
        updatePermissionGuide()
        if (::rootContainer.isInitialized) {
            ViewCompat.requestApplyInsets(rootContainer)
            updateWebInsets()
        }
        val connection = connectionView
        if (connection != null && subpageStack.contains(connection)) {
            refreshConnectionState()
        }
        val notifications = notificationView
        if (notifications != null && subpageStack.contains(notifications)) {
            refreshNotificationState()
        }
        val webView = WebViewHolder.get()
        if (webView != null) {
            webView.postDelayed({
                try {
                    webView.evaluateJavascript(
                        "(function(){try{if(typeof window.__agForceReconnect==='function')" +
                            "window.__agForceReconnect();}catch(e){}})();",
                        null
                    )
                } catch (e: Exception) {
                    Log.d(TAG, "Force reconnect evaluation skipped: ${e.javaClass.simpleName}")
                }
            }, 250L)
        }
        maybeOpenPendingTerminal()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::rootContainer.isInitialized) {
            rootContainer.post {
                ViewCompat.requestApplyInsets(rootContainer)
                updateWebInsets()
            }
        }
    }

    override fun onStop() {
        isForeground = false
        exportSnapshotNow()
        CookieManager.getInstance().flush()
        if (AppPrefs.isLightweight(this)) {
            if (AppPrefs.isWarmHoldEnabled(this)) {
                WebViewHolder.setRendererImportant()
                KeepAliveService.startWarmHold(this)
            } else {
                WebViewHolder.setRendererIdle()
            }
        }
        super.onStop()
    }

    override fun onDestroy() {
        isForeground = false
        snapshotSessionActive = false
        cancelSettingsFallbackCheck()
        snapshotDismissRunnable?.let { uiHandler.removeCallbacks(it) }
        snapshotDismissRunnable = null
        val overlay = snapshotOverlay
        snapshotOverlay = null
        (overlay?.parent as? ViewGroup)?.removeView(overlay)
        closeOAuthPopup(refreshMain = false)
        AndroidBridge.themeListener = null
        AndroidBridge.pageInteractiveListener = null
        AndroidBridge.conversationsListener = null
        AndroidBridge.profileListener = null
        AndroidBridge.shellStateListener = null
        AndroidBridge.swipeLockListener = null
        AndroidBridge.connectionSettingsListener = null
        AndroidBridge.notificationSettingsListener = null
        AndroidBridge.shellActionResultListener = null
        try {
            biometricPrompt?.cancelAuthentication()
        } catch (e: Exception) {
            Log.d(TAG, "Biometric cancel skipped: ${e.javaClass.simpleName}")
        }
        if (::headlessEngineHost.isInitialized) {
            WebViewHolder.detachFromActivity(headlessEngineHost)
        } else if (::webContainer.isInitialized) {
            WebViewHolder.detachFromActivity(webContainer)
        }
        super.onDestroy()
    }

    // ---- Window / layout / theme --------------------------------------------

    private fun configureCutoutMode() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
    }

    private fun applySafeInsets(left: Int, top: Int, right: Int, barsBottom: Int, imeBottom: Int) {
        insetLeft = left
        insetTop = top
        insetRight = right
        insetBarsBottom = barsBottom
        this.imeBottom = imeBottom
        if (::navBar.isInitialized) {
            navBar.setBottomInset(barsBottom)
        }
        val bar = guideBar
        if (bar != null) {
            val lp = bar.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                lp.topMargin = top + dp(8)
                lp.leftMargin = left + dp(8)
                lp.rightMargin = right + dp(8)
                bar.layoutParams = lp
            }
        }
        updateWebInsets()
    }

    private fun updateWebInsets() {
        if (!::rootContainer.isInitialized) return
        val left = insetLeft
        val top = insetTop
        val right = insetRight
        val bottom = maxOf(insetBarsBottom, imeBottom)
        val navTotalHeight = dp(78) + insetBarsBottom
        val cardMode = currentMode == ShellMode.CONVERSATION_CARD || currentMode == ShellMode.SETTINGS
        val activeBg = if (currentMode == ShellMode.PROFILE) {
            ShellPalette.of(currentDark).background
        } else if (currentDark) {
            ShellPalette.of(true).background
        } else {
            Color.WHITE
        }
        rootContainer.setBackgroundColor(activeBg)
        if (::baseLayer.isInitialized) {
            baseLayer.setBackgroundColor(activeBg)
            baseLayer.setPadding(left, top, right, if (cardMode) bottom else navTotalHeight)
        }
        val webBottom = when (currentMode) {
            ShellMode.AUTOMATIONS, ShellMode.PLUGINS -> maxOf(navTotalHeight, imeBottom)
            else -> bottom
        }
        if (::webContainer.isInitialized) {
            webContainer.setPadding(left, top, right, webBottom)
        }
        if (::headlessEngineHost.isInitialized) {
            headlessEngineHost.setPadding(left, top, right, webBottom)
        }
        if (::subpageHost.isInitialized) {
            subpageHost.setPadding(left, top, right, bottom)
        }
        oauthOverlay?.setPadding(left, top, right, bottom)
        snapshotOverlay?.setPadding(left, top, right, bottom)
    }

    private fun applyWebTheme(isDark: Boolean, color: Int) {
        currentDark = isDark
        currentBgColor = color
        if (::rootContainer.isInitialized) {
            rootContainer.setBackgroundColor(color)
        }
        if (::webContainer.isInitialized) {
            webContainer.setBackgroundColor(color)
        }
        if (::webCardHost.isInitialized) {
            webCardHost.setBackgroundColor(color)
        }
        window.decorView.setBackgroundColor(color)
        applyPaletteToShell(isDark)
        currentPaletteDark = isDark
        updateSystemBarIcons()
    }

    private fun applyPaletteToShell(isDark: Boolean) {
        val palette = ShellPalette.of(isDark)
        if (::navBar.isInitialized) {
            navBar.palette = palette
        }
        if (::conversationsPullAura.isInitialized) {
            val colors = if (palette.dark) {
                intArrayOf(0x78429EFF, 0x3866B4FF, 0x0066B4FF)
            } else {
                intArrayOf(0xB85CB2FF.toInt(), 0x6A88CCFF, 0x24B6E2FF, 0x00D2ECFF)
            }
            conversationsPullAura.background = android.graphics.drawable.GradientDrawable(
                android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
                colors
            )
        }
        if (::conversationsView.isInitialized) {
            conversationsView.palette = palette
        }
        if (::profileView.isInitialized) {
            profileView.palette = palette
        }
        if (::cardBackButton.isInitialized) {
            cardBackButton.background = shellOvalBg(
                if (isDark) 0xCC2D2E30.toInt() else 0xCCFFFFFF.toInt()
            )
            cardBackButton.setColorFilter(palette.text)
        }
        if (::chatTopBar.isInitialized) {
            chatTopBar.background = chatTopBarGradient(isDark)
            chatTopBackBtn.setColorFilter(palette.text)
            chatTopBackBtn.background = shellOvalBg(if (isDark) 0xFF282A2C.toInt() else Color.WHITE)
            chatModelPill.background = shellRippleBg(Color.TRANSPARENT, dp(18).toFloat(), palette.ripple)
            chatModelText.setTextColor(palette.text)
            chatPermissionsBtn.setColorFilter(palette.textSecondary)
            chatPermissionsBtn.background = shellRippleBg(Color.TRANSPARENT, dp(27).toFloat(), palette.ripple)
        }
        connectionView?.palette = palette
        notificationView?.palette = palette
        settingsFallbackView?.palette = palette
        settingsRootView?.palette = palette
        dataStorageView?.palette = palette
        for (page in subpageStack) {
            page.palette = palette
        }
    }

    private fun updateSystemBarIcons() {
        val lightIcons = if (oauthOverlay != null) true else !currentDark
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightIcons
            isAppearanceLightNavigationBars = lightIcons
        }
    }

    private fun startKeepAliveService() {
        try {
            ContextCompat.startForegroundService(this, Intent(this, KeepAliveService::class.java))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start KeepAliveService", e)
        }
    }

    private fun officialDeepLink(intent: Intent?): String? {
        val link = intent?.getStringExtra(AlertNotificationManager.EXTRA_DEEP_LINK)?.trim().orEmpty()
        return if (link.isNotEmpty() && QrPayloadParser.isOfficialUrl(link)) link else null
    }

    private fun handleDeepLink(intent: Intent?) {
        if (deepLinkHandled) return
        deepLinkHandled = true
        val link = officialDeepLink(intent)
        if (link != null) {
            dismissSnapshot()
            WebViewHolder.loadUrl(link)
        }
        if (intent != null && intent.getBooleanExtra(AlertNotificationManager.EXTRA_OPEN_TERMINAL, false)) {
            intent.removeExtra(AlertNotificationManager.EXTRA_OPEN_TERMINAL)
            pendingOpenTerminal = true
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                maybeOpenPendingTerminal()
            }
        }
    }

    private fun maybeOpenPendingTerminal() {
        if (!pendingOpenTerminal) return
        pendingOpenTerminal = false
        if (isFinishing || isDestroyed) return
        openTerminalWithAuth()
    }

    // ---- Cold-start snapshot overlay -----------------------------------------

    private fun showSnapshotOverlay(snapshot: ChatSnapshot, replace: Boolean = false) {
        if (isFinishing || isDestroyed) return
        val existing = snapshotOverlay
        if (existing != null) {
            if (!replace) return
            snapshotDismissRunnable?.let { uiHandler.removeCallbacks(it) }
            snapshotDismissRunnable = null
            existing.animate().cancel()
            (existing.parent as? ViewGroup)?.removeView(existing)
            snapshotOverlay = null
        }
        val view = SnapshotOverlayView(this, snapshot, currentDark) { dismissSnapshot() }
        view.setPadding(insetLeft, insetTop, insetRight, maxOf(insetBarsBottom, imeBottom))
        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        overlayContainer.addView(view, lp)
        snapshotOverlay = view
        Log.i("AG_PERF", "SnapshotOverlayVisible replace=$replace messages=${snapshot.messages.size} url=${snapshot.url}")
        val runnable = Runnable { dismissSnapshot() }
        snapshotDismissRunnable = runnable
        uiHandler.postDelayed(runnable, SNAPSHOT_TIMEOUT_MS)
    }

    private fun dismissSnapshot() {
        snapshotSessionActive = false
        snapshotDismissRunnable?.let { uiHandler.removeCallbacks(it) }
        snapshotDismissRunnable = null
        val view = snapshotOverlay ?: return
        snapshotOverlay = null
        view.animate().cancel()
        view.animate().alpha(0f).setDuration(160).withEndAction {
            (view.parent as? ViewGroup)?.removeView(view)
        }.start()
    }

    /** Path B: refresh the preview from the PC transcript cache when local data is missing/stale. */
    private fun maybeFetchRemoteSnapshot(url: String?, local: ChatSnapshot?) {
        if (!BridgeClient.isConfigured(this)) return
        if (local != null && System.currentTimeMillis() - local.updatedAt <= REMOTE_SNAPSHOT_STALE_MS) return
        val cid = extractConversationId(url) ?: local?.conversationId?.takeIf { it.isNotBlank() } ?: return
        val targetUrl = url?.takeIf { QrPayloadParser.isOfficialUrl(it) } ?: local?.url ?: return
        val timedOut = AtomicBoolean(false)
        uiHandler.postDelayed({ timedOut.set(true) }, REMOTE_SNAPSHOT_TIMEOUT_MS)
        val appContext = applicationContext
        Thread({
            val response = try {
                BridgeClient.fetchRecentConversation(appContext, cid, 30)
            } catch (e: Exception) {
                Log.d(TAG, "Remote snapshot skipped: ${e.javaClass.simpleName}")
                null
            } ?: return@Thread
            if (timedOut.get()) return@Thread
            val parsed = parseRemoteSnapshot(response, cid, targetUrl) ?: return@Thread
            runOnUiThread {
                if (isFinishing || isDestroyed || !snapshotSessionActive) return@runOnUiThread
                showSnapshotOverlay(parsed, replace = true)
                // Cache the remote transcript locally so the next cold start is instant/offline.
                ChatSnapshotStore.saveAsync(appContext, snapshotToStoreJson(parsed))
            }
        }, "snapshot-remote").apply { isDaemon = true }.start()
    }

    private fun parseRemoteSnapshot(obj: JSONObject, expectedCid: String, url: String): ChatSnapshot? {
        if (!obj.optBoolean("ok", false)) return null
        val cid = obj.optString("conversationId", "").trim()
        if (cid.isNotEmpty() && cid != expectedCid) return null
        val arr = obj.optJSONArray("messages") ?: return null
        val messages = ArrayList<ChatSnapshot.Message>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val text = item.optString("text", "").trim()
            if (text.isEmpty()) continue
            val role = if (item.optString("role", "").equals("user", ignoreCase = true)) "user" else "assistant"
            messages.add(ChatSnapshot.Message(role, text.take(2000)))
        }
        if (messages.isEmpty()) return null
        val updatedSec = obj.optDouble("updated_at", 0.0)
        val updatedAt = if (updatedSec.isFinite() && updatedSec > 0) {
            (updatedSec * 1000).toLong()
        } else {
            System.currentTimeMillis()
        }
        return ChatSnapshot(
            url = url,
            conversationId = expectedCid,
            title = "",
            updatedAt = updatedAt,
            messages = messages.takeLast(30)
        )
    }

    private fun snapshotToStoreJson(snapshot: ChatSnapshot): String {
        val messages = org.json.JSONArray()
        for (m in snapshot.messages) {
            messages.put(JSONObject().put("role", m.role).put("text", m.text.take(2000)))
        }
        return JSONObject()
            .put("url", snapshot.url)
            .put("conversationId", snapshot.conversationId)
            .put("title", snapshot.title.take(200))
            .put("updatedAt", snapshot.updatedAt)
            .put("messages", messages)
            .toString()
    }

    private fun extractConversationId(url: String?): String? {
        if (url.isNullOrBlank()) return null
        return UUID_IN_URL_RE.find(url)?.groupValues?.getOrNull(1)
    }

    private fun exportSnapshotNow() {
        val wv = WebViewHolder.get() ?: return
        if (!QrPayloadParser.isOfficialUrl(wv.url)) return
        try {
            wv.evaluateJavascript(
                "(function(){try{if(typeof window.__agExportSnapshot==='function')" +
                    "window.__agExportSnapshot();}catch(e){}})();",
                null
            )
        } catch (e: Exception) {
            Log.d(TAG, "Snapshot export skipped: ${e.javaClass.simpleName}")
        }
    }

    private fun webEngineHost(): FrameLayout =
        if (::headlessEngineHost.isInitialized) headlessEngineHost else webContainer

    private fun attachMainWebView() {
        if (WebViewHolder.get() == null) {
            WebViewHolder.init(applicationContext)
        }
        val webView = WebViewHolder.attachToActivity(this, webEngineHost())
        WebViewHolder.configure(webView)
        isDesktopUa = AppPrefs.get(this).getBoolean(AppPrefs.KEY_DESKTOP_UA, false)
        applyUserAgent(webView)
        webView.webViewClient = createMainWebViewClient()
        webView.webChromeClient = createWebChromeClient()
    }

    // ---- WebView clients ----------------------------------------------------

    private fun createMainWebViewClient(): WebViewClient {
        return object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                val current = url ?: view?.url
                WebViewHolder.updateKnownUrl(current)
                Log.i("AG_PERF", "PageStarted")
                if (!isAntigravityHost(current)) {
                    dismissSnapshot()
                    hideWebTransitionVeil(0L)
                } else if (currentMode != ShellMode.SETTINGS) {
                    showWebTransitionVeil(null, 0L)
                }
            }

            override fun onPageCommitVisible(view: WebView?, url: String?) {
                super.onPageCommitVisible(view, url)
                injectPatchCss(view)
                view?.let { evaluateAssetJs(it, "headless_guard.js") }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                val currentUrl = url ?: view?.url
                WebViewHolder.updateKnownUrl(currentUrl)
                CookieManager.getInstance().flush()
                Log.i("AG_PERF", "PageFinished")
                if (!isAntigravityHost(currentUrl)) dismissSnapshot()
                injectAssets(view)
                evaluateShellMode(currentJsMode())
                syncUserToJs()
                val deferredTab = pendingWebTabAfterLoad
                if (deferredTab.isNotBlank() && isAntigravityHost(currentUrl) &&
                    !Regex("/(?:remote/)?r(?:/|$)", RegexOption.IGNORE_CASE).containsMatchIn(currentUrl.orEmpty())
                ) {
                    pendingWebTabAfterLoad = ""
                    val fireTab = {
                        if ((deferredTab == "automations" && currentMode == ShellMode.AUTOMATIONS) ||
                            (deferredTab == "plugins" && currentMode == ShellMode.PLUGINS)
                        ) {
                            WebViewHolder.postToAppFrame(JSONObject().put("cmd", "openTab").put("tab", deferredTab))
                        }
                    }
                    uiHandler.postDelayed(fireTab, 350L)
                    uiHandler.postDelayed(fireTab, 1100L)
                }
                if (oauthWebView != null && isAntigravityHost(currentUrl)) {
                    postCloseOAuthPopup()
                }
            }

            override fun doUpdateVisitedHistory(view: WebView?, url: String?, isReload: Boolean) {
                super.doUpdateVisitedHistory(view, url, isReload)
                val current = url ?: view?.url
                WebViewHolder.updateKnownUrl(current)
                if (!isAntigravityHost(current)) dismissSnapshot()
            }

            override fun shouldInterceptRequest(
                view: WebView?,
                request: WebResourceRequest?
            ): WebResourceResponse? {
                if (request != null && shouldBlockMediaOrFont(request)) {
                    return blockedMediaFontResponse()
                }
                return super.shouldInterceptRequest(view, request)
            }

            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                if (request != null && request.isForMainFrame && !isAntigravityHost(request.url?.toString())) {
                    dismissSnapshot()
                }
                return super.shouldOverrideUrlLoading(view, request)
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: android.webkit.WebResourceResponse?
            ) {
                super.onReceivedHttpError(view, request, errorResponse)
                if (request?.isForMainFrame == true && errorResponse?.statusCode == 404) {
                    val reqUrl = request.url?.toString().orEmpty()
                    Log.w(TAG, "Main-frame 404 on $reqUrl — recovering")
                    runOnUiThread {
                        if (currentMode == ShellMode.SETTINGS) {
                            showSettingsFallback()
                        } else if (isAntigravityHost(reqUrl)) {
                            WebViewHolder.loadUrl(KeepAliveService.START_URL)
                        }
                    }
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                Log.w(TAG, "AG_PERF RenderProcessGone didCrash=${detail?.didCrash() ?: false}")
                if (view == null) return false
                return try {
                    val previewEnabled = AppPrefs.isSnapshotPreviewEnabled(this@MainActivity)
                    snapshotSessionActive = previewEnabled
                    if (previewEnabled) {
                        val local = ChatSnapshotStore.load(this@MainActivity)
                        local?.let { showSnapshotOverlay(it) }
                        maybeFetchRemoteSnapshot(WebViewHolder.lastOfficialUrl, local)
                    }
                    val rebuilt = WebViewHolder.recreateAfterRenderProcessGone(
                        this@MainActivity,
                        webEngineHost(),
                        WebViewHolder.lastOfficialUrl
                    )
                    rebuilt.webViewClient = createMainWebViewClient()
                    rebuilt.webChromeClient = createWebChromeClient()
                    isDesktopUa = AppPrefs.get(this@MainActivity).getBoolean(AppPrefs.KEY_DESKTOP_UA, false)
                    applyUserAgent(rebuilt)
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to recreate WebView after renderer exit", e)
                    false
                }
            }
        }
    }

    private fun headerValue(headers: Map<String, String>, name: String): String {
        for ((key, value) in headers) {
            if (key.equals(name, ignoreCase = true)) return value
        }
        return ""
    }

    private fun shouldBlockMediaOrFont(request: WebResourceRequest): Boolean {
        val url = request.url ?: return false
        val scheme = url.scheme?.lowercase(Locale.US).orEmpty()
        if (scheme != "http" && scheme != "https") return false
        val host = url.host?.lowercase(Locale.US).orEmpty()
        val path = url.path?.lowercase(Locale.US).orEmpty()
        val query = url.query?.lowercase(Locale.US).orEmpty()
        if (host == "fonts.googleapis.com" || host == "fonts.gstatic.com" || host.endsWith(".fonts.gstatic.com")) {
            return true
        }
        if (path.contains("/videoplayback") || query.contains("mime=video") || query.contains("mime=audio")) {
            return true
        }
        val lastSegment = path.substringAfterLast('/')
        val ext = if (lastSegment.contains('.')) lastSegment.substringAfterLast('.') else ""
        if (ext.isNotEmpty() && ext in BLOCKED_MEDIA_FONT_EXTENSIONS) return true
        if (request.isForMainFrame) return false
        val headers = try {
            request.requestHeaders
        } catch (_: Exception) {
            emptyMap<String, String>()
        }
        val dest = headerValue(headers, "Sec-Fetch-Dest").lowercase(Locale.US)
        if (dest in BLOCKED_FETCH_DESTS) return true
        val accept = headerValue(headers, "Accept").lowercase(Locale.US)
        if (accept.startsWith("image/") || accept.startsWith("video/") || accept.startsWith("audio/") ||
            accept.startsWith("font/") || accept.contains("application/font") ||
            accept.contains("application/vnd.ms-fontobject") || accept.contains("application/x-font")
        ) {
            return true
        }
        return false
    }

    private fun blockedMediaFontResponse(): WebResourceResponse {
        val headers = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Cache-Control" to "public, max-age=86400"
        )
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            204,
            "No Content",
            headers,
            ByteArrayInputStream(ByteArray(0))
        )
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebChromeClient(): WebChromeClient {
        return object : WebChromeClient() {
            override fun onShowCustomView(view: View?, callback: WebChromeClient.CustomViewCallback?) {
                // Headless engine: refuse fullscreen media surfaces immediately.
                try {
                    callback?.onCustomViewHidden()
                } catch (_: Exception) {
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: Message?
            ): Boolean {
                if (resultMsg == null) return false
                return openOAuthPopup(resultMsg)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: WebChromeClient.FileChooserParams?
            ): Boolean {
                if (filePathCallback == null) return false
                pendingFileCallback?.onReceiveValue(null)
                pendingFileCallback = filePathCallback

                val accepts = fileChooserParams?.acceptTypes
                    ?.map { it.trim() }
                    ?.filter { it.isNotEmpty() && it != "*/*" }
                    .orEmpty()
                val intent = Intent(Intent.ACTION_GET_CONTENT).apply {
                    addCategory(Intent.CATEGORY_OPENABLE)
                    type = when {
                        accepts.isEmpty() -> "*/*"
                        accepts.size == 1 -> accepts[0]
                        else -> "*/*"
                    }
                    if (accepts.size > 1) {
                        putExtra(Intent.EXTRA_MIME_TYPES, accepts.toTypedArray())
                    }
                    putExtra(
                        Intent.EXTRA_ALLOW_MULTIPLE,
                        fileChooserParams?.mode == WebChromeClient.FileChooserParams.MODE_OPEN_MULTIPLE
                    )
                }
                return try {
                    fileChooserLauncher.launch(
                        Intent.createChooser(intent, getString(R.string.file_chooser_title))
                    )
                    true
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to launch file chooser", e)
                    pendingFileCallback = null
                    filePathCallback.onReceiveValue(null)
                    false
                }
            }
        }
    }

    // ---- Asset injection ----------------------------------------------------

    private fun injectAssets(view: WebView?) {
        if (view == null) return
        injectPatchCss(view)
        evaluateAssetJs(view, "headless_guard.js")
        evaluateAssetJs(view, "keepalive_inject.js")
        evaluateAssetJs(view, "snapshot_extract.js")
        evaluateAssetJs(view, "shell_ui.js")
        view.postDelayed({
            if (WebViewHolder.get() === view && QrPayloadParser.isOfficialUrl(view.url)) {
                evaluateAssetJs(view, "context_usage.js")
            }
        }, CONTEXT_USAGE_INJECT_DELAY_MS)
    }

    private fun injectPatchCss(view: WebView?) {
        if (view == null) return
        try {
            val css = loadAssetCached("mobile_patch.css")
            val quotedCss = JSONObject.quote(css)
            val js = "(function(){try{" +
                "var id='$PATCH_STYLE_ID';" +
                "var s=document.getElementById(id);" +
                "if(!s){s=document.createElement('style');s.id=id;(document.head||document.documentElement).appendChild(s);}" +
                "s.textContent=$quotedCss;" +
                "}catch(e){}})();"
            view.evaluateJavascript(js, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to inject mobile_patch.css", e)
        }
    }

    private fun loadAssetCached(assetName: String): String {
        synchronized(assetCache) {
            assetCache[assetName]?.let { return it }
        }
        val content = assets.open(assetName).bufferedReader().use { it.readText() }
        synchronized(assetCache) { assetCache[assetName] = content }
        return content
    }

    private fun evaluateAssetJs(view: WebView, assetName: String) {
        try {
            val js = loadAssetCached(assetName)
            view.evaluateJavascript(js, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to inject $assetName", e)
        }
    }

    private fun currentJsMode(): String = when (currentMode) {
        ShellMode.CONVERSATION_CARD -> firstCardMode
        ShellMode.SETTINGS -> "settings"
        ShellMode.AUTOMATIONS -> "automations"
        ShellMode.PLUGINS -> "plugins"
        else -> "plain"
    }

    private fun evaluateShellMode(mode: String) {
        WebViewHolder.currentModeForFrames = mode
        WebViewHolder.postToAllFrames(JSONObject().put("cmd", "setMode").put("mode", mode))
        val wv = WebViewHolder.get() ?: return
        try {
            val quoted = JSONObject.quote(mode)
            val js = "(function(){try{if(window.__agShellSetMode){window.__agShellSetMode($quoted);}}catch(e){}})();"
            wv.evaluateJavascript(js, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to evaluate shell mode", e)
        }
    }

    private fun syncUserToJs() {
        if (firstName.isBlank()) return
        WebViewHolder.currentFirstNameForFrames = firstName
        WebViewHolder.postToAllFrames(JSONObject().put("cmd", "setUser").put("name", firstName))
        val wv = WebViewHolder.get() ?: return
        try {
            val payload = JSONObject().put("name", firstName).toString()
            val js = "(function(){try{if(window.__agShellSetUser){window.__agShellSetUser($payload);}}catch(e){}})();"
            wv.evaluateJavascript(js, null)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to sync user to JS", e)
        }
    }

    private fun deriveNewChatUrl(url: String?): String {
        if (url.isNullOrBlank() || !QrPayloadParser.isOfficialUrl(url)) return KeepAliveService.START_URL
        if (Regex("/(?:remote/)?r(?:/|$)", RegexOption.IGNORE_CASE).containsMatchIn(url)) return KeepAliveService.START_URL
        return try {
            val uri = Uri.parse(url)
            val path = uri.path.orEmpty()
                .replace(Regex("/c/[^/]+"), "")
                .replace(Regex("/(?:sidecars|customizations|plugins|automations|settings)(?:/.*)?$", RegexOption.IGNORE_CASE), "")
            val keptQuery = uri.encodedQuery
                ?.split("&")
                ?.filter { part ->
                    val key = part.substringBefore("=").lowercase()
                    val valPart = part.substringAfter("=", "")
                    if (key in CONVERSATION_QUERY_KEYS) return@filter false
                    if (key == "p" && (valPart.startsWith("c/", true) || valPart.startsWith("c%2f", true))) return@filter false
                    true
                }
                ?.joinToString("&")
                .orEmpty()
            val builder = Uri.Builder()
                .scheme(uri.scheme)
                .authority(uri.authority)
                .encodedPath(path.ifEmpty { "/" })
            if (keptQuery.isNotEmpty()) builder.encodedQuery(keptQuery)
            builder.build().toString().ifBlank { KeepAliveService.START_URL }
        } catch (e: Exception) {
            KeepAliveService.START_URL
        }
    }

    // ---- Google OAuth multi-window popup ------------------------------------

    @SuppressLint("SetJavaScriptEnabled")
    private fun openOAuthPopup(resultMsg: Message): Boolean {
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        closeOAuthPopup(refreshMain = false)
        dismissSnapshot()

        val overlay = FrameLayout(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(Color.WHITE)
            setPadding(insetLeft, insetTop, insetRight, maxOf(insetBarsBottom, imeBottom))
        }
        val child = WebView(this)
        child.layoutParams = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        child.setBackgroundColor(Color.WHITE)
        child.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            userAgentString = currentUserAgent()
        }
        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(child, true)
        }
        child.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                CookieManager.getInstance().flush()
                val currentUrl = url ?: view?.url
                if (isAntigravityHost(currentUrl)) {
                    postCloseOAuthPopup()
                }
            }
        }
        child.webChromeClient = object : WebChromeClient() {
            override fun onCloseWindow(window: WebView?) {
                postCloseOAuthPopup()
            }
        }

        val closeButton = TextView(this).apply {
            text = "✕"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            gravity = Gravity.CENTER
            background = roundedDrawable(0xCC222222.toInt(), dp(20).toFloat())
            contentDescription = getString(R.string.guide_dismiss)
            layoutParams = FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END).apply {
                topMargin = dp(12)
                marginEnd = dp(12)
            }
            setOnClickListener { closeOAuthPopup(refreshMain = true) }
        }

        overlay.addView(child)
        overlay.addView(closeButton)
        overlayContainer.addView(overlay)
        oauthOverlay = overlay
        oauthWebView = child
        updateSystemBarIcons()

        transport.webView = child
        resultMsg.sendToTarget()
        return true
    }

    private fun postCloseOAuthPopup() {
        rootContainer.post { closeOAuthPopup(refreshMain = true) }
    }

    private fun closeOAuthPopup(refreshMain: Boolean) {
        val overlay = oauthOverlay
        val child = oauthWebView
        if (overlay == null && child == null) return
        oauthOverlay = null
        oauthWebView = null
        if (overlay != null) {
            (overlay.parent as? ViewGroup)?.removeView(overlay)
            overlay.removeAllViews()
        }
        if (child != null) {
            try {
                child.stopLoading()
                child.destroy()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to destroy OAuth popup WebView", e)
            }
        }
        updateSystemBarIcons()
        if (refreshMain) {
            CookieManager.getInstance().flush()
            WebViewHolder.reloadOrLoad(KeepAliveService.START_URL)
        }
    }

    private fun isAntigravityHost(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val host = try {
            Uri.parse(url).host?.lowercase()
        } catch (e: Exception) {
            null
        } ?: return false
        return host == "antigravity.google.com" ||
            host.endsWith(".antigravity.google.com") ||
            host == "antigravity.google" ||
            host.endsWith(".antigravity.google")
    }

    // ---- Official QR pairing -------------------------------------------------

    private fun launchQrScan() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, R.string.qr_scan_no_camera, Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            startQrScan()
        } else {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun startQrScan() {
        try {
            scanLauncher.launch(
                QrScannerActivity.createIntent(
                    context = this,
                    title = "Scan to connect",
                    prompt = getString(R.string.qr_scan_prompt)
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch QR scanner", e)
            Toast.makeText(this, R.string.qr_scan_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Remote terminal with biometric/device-credential gate --------------

    private fun startPairQrScan() {
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)) {
            Toast.makeText(this, R.string.qr_scan_no_camera, Toast.LENGTH_SHORT).show()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            launchPairScanner()
        } else {
            pairCameraPermissionLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchPairScanner() {
        try {
            pairScanLauncher.launch(
                QrScannerActivity.createIntent(
                    context = this,
                    title = "Pair PC Bridge",
                    prompt = getString(R.string.bridge_pair_prompt)
                )
            )
        } catch (e: Exception) {
            Log.e(TAG, "Failed to launch bridge pair QR scanner", e)
            Toast.makeText(this, R.string.qr_scan_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun handlePairQrPayload(raw: String) {
        val parsed = BridgePairParser.parse(raw)
        val url = parsed.url
        val code = parsed.pairCode
        if (url.isNullOrBlank() || code.isNullOrBlank()) {
            val detail = parsed.error.orEmpty()
            val message = if (detail.isBlank()) {
                getString(R.string.bridge_pair_invalid)
            } else {
                getString(R.string.bridge_pair_invalid) + "（" + detail + "）"
            }
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            return
        }
        ShellDialog.showConfirm(
            context = this,
            palette = ShellPalette.of(currentDark),
            title = getString(R.string.bridge_pair_confirm_title),
            message = getString(R.string.bridge_pair_confirm_msg, url),
            positiveLabel = getString(R.string.bridge_pair_ok),
            negativeLabel = getString(R.string.bridge_cancel),
            isDestructive = false
        ) {
            pairBridgeWithCode(url, code)
        }
    }

    private fun pairBridgeWithCode(baseUrl: String, pairCode: String) {
        val app = applicationContext
        val allowPrivate = AppPrefs.isAllowPrivateHttp(this)
        Thread({
            try {
                val res = BridgeClient.exchangePairCode(
                    baseUrl,
                    pairCode,
                    AppPrefs.deviceId(app),
                    Build.MODEL.orEmpty(),
                    allowPrivate
                )
                val token = res.optString("token", "").trim()
                if (token.isEmpty()) throw BridgeException("invalid_response", "missing token")
                val normalized = BridgeClient.normalizeBaseUrl(baseUrl, allowPrivate)
                AppPrefs.get(app).edit()
                    .putString(AppPrefs.KEY_BRIDGE_URL, normalized)
                    .putBoolean(AppPrefs.KEY_ALLOW_PRIVATE_HTTP, allowPrivate)
                    .apply()
                AppPrefs.saveBridgeToken(app, token)
                BridgeClient.clearContextCache()
                val healthOk = try {
                    BridgeClient.checkHealth(app).optBoolean("ok", false)
                } catch (e: Exception) {
                    false
                }
                Log.i(TAG, "Bridge paired; health=$healthOk server=${res.optString("server_version")}")
                runOnUiThread {
                    if (isFinishing || isDestroyed) return@runOnUiThread
                    Toast.makeText(this, R.string.bridge_pair_success, Toast.LENGTH_LONG).show()
                    FcmConfig.requestToken(this) { fcm ->
                        if (!fcm.isNullOrBlank()) FcmConfig.syncTokenIfBridgeConfigured(this, fcm)
                    }
                }
            } catch (e: Exception) {
                val detail = when (e) {
                    is BridgeException -> e.message?.takeIf { it.isNotBlank() } ?: e.code
                    else -> e.message ?: e.javaClass.simpleName
                }
                Log.w(TAG, "Bridge pair failed: $detail")
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(
                            this,
                            getString(R.string.bridge_pair_failed, detail),
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
        }, "bridge-pair").start()
    }

    private var biometricPrompt: BiometricPrompt? = null

    private fun openTerminalWithAuth() {
        val authenticators = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            BiometricManager.Authenticators.BIOMETRIC_STRONG or
                BiometricManager.Authenticators.DEVICE_CREDENTIAL
        } else {
            BiometricManager.Authenticators.BIOMETRIC_STRONG
        }
        val manager = BiometricManager.from(this)
        if (manager.canAuthenticate(authenticators) != BiometricManager.BIOMETRIC_SUCCESS) {
            Toast.makeText(this, R.string.terminal_auth_unavailable, Toast.LENGTH_LONG).show()
            return
        }
        val prompt = BiometricPrompt(
            this,
            ContextCompat.getMainExecutor(this),
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(
                    result: BiometricPrompt.AuthenticationResult
                ) {
                    super.onAuthenticationSucceeded(result)
                    TerminalGate.grant()
                    try {
                        startActivity(Intent(this@MainActivity, TerminalActivity::class.java))
                    } catch (e: Exception) {
                        TerminalGate.revoke()
                        Log.e(TAG, "Failed to start TerminalActivity", e)
                        Toast.makeText(
                            this@MainActivity,
                            R.string.terminal_offline,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    super.onAuthenticationError(errorCode, errString)
                    if (errorCode != BiometricPrompt.ERROR_NEGATIVE_BUTTON &&
                        errorCode != BiometricPrompt.ERROR_USER_CANCELED &&
                        errorCode != BiometricPrompt.ERROR_CANCELED
                    ) {
                        Toast.makeText(
                            this@MainActivity,
                            R.string.terminal_auth_failed,
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
        )
        biometricPrompt = prompt
        val infoBuilder = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.terminal_auth_title))
            .setSubtitle(getString(R.string.terminal_auth_subtitle))
            .setAllowedAuthenticators(authenticators)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            infoBuilder.setNegativeButtonText(getString(R.string.terminal_auth_cancel))
        }
        try {
            prompt.authenticate(infoBuilder.build())
        } catch (e: Exception) {
            Log.e(TAG, "Biometric prompt failed to start", e)
            Toast.makeText(this, R.string.terminal_auth_failed, Toast.LENGTH_SHORT).show()
        }
    }

    // ---- Floating capsule ---------------------------------------------------

    // ---- Native shell navigation & cards -----------------------------------

    private val mainTabOrder = listOf(
        ShellTab.CONVERSATIONS,
        ShellTab.AUTOMATIONS,
        ShellTab.PLUGINS,
        ShellTab.PROFILE
    )

    private fun mainTabIndex(tab: ShellTab): Int = mainTabOrder.indexOf(tab).coerceAtLeast(0)

    private fun swipeToAdjacentTab(delta: Int) {
        if (subpageStack.isNotEmpty()) return
        if (currentMode == ShellMode.CONVERSATION_CARD || currentMode == ShellMode.SETTINGS) return
        val idx = mainTabIndex(currentTab)
        val nextIdx = idx + delta
        if (nextIdx !in mainTabOrder.indices) return
        selectTab(mainTabOrder[nextIdx])
    }

    private fun updateTabSwipeEnabled() {
        if (!::tabSwipeHost.isInitialized) return
        tabSwipeHost.swipeEnabled = subpageStack.isEmpty() && (
            currentMode == ShellMode.CONVERSATIONS ||
                currentMode == ShellMode.AUTOMATIONS ||
                currentMode == ShellMode.PLUGINS ||
                currentMode == ShellMode.PROFILE
            )
    }

    private fun animateTabSlideIn(targetView: View, direction: Int) {
        if (direction == 0) return
        val width = rootContainer.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
        val offset = width * 0.24f * direction
        targetView.animate().cancel()
        targetView.translationX = offset
        targetView.alpha = 0.72f
        targetView.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(210L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()
    }

    private fun selectTab(tab: ShellTab) {
        if (tab == ShellTab.TERMINAL) {
            openTerminalWithAuth()
            return
        }
        val prevTab = currentTab
        val prevMode = currentMode
        val fromMainTab = prevMode == ShellMode.CONVERSATIONS ||
            prevMode == ShellMode.AUTOMATIONS ||
            prevMode == ShellMode.PLUGINS ||
            prevMode == ShellMode.PROFILE
        val dir = if (fromMainTab && prevTab != tab) {
            if (mainTabIndex(tab) > mainTabIndex(prevTab)) +1 else -1
        } else 0
        when (tab) {
            ShellTab.CONVERSATIONS -> {
                showConversationsScreen(animateCardOut = false)
                if (dir != 0) animateTabSlideIn(conversationsView, dir)
            }
            ShellTab.AUTOMATIONS -> {
                showWebTab(ShellMode.AUTOMATIONS)
                if (dir != 0) animateTabSlideIn(webCardHost, dir)
            }
            ShellTab.PLUGINS -> {
                showWebTab(ShellMode.PLUGINS)
                if (dir != 0) animateTabSlideIn(webCardHost, dir)
            }
            ShellTab.PROFILE -> {
                showProfileScreen()
                if (dir != 0) animateTabSlideIn(profileView, dir)
            }
            ShellTab.TERMINAL -> Unit
        }
    }

    private fun showConversationsScreen(animateCardOut: Boolean = false) {
        captureCurrentWebPageSnapshot()
        if (subpageStack.isNotEmpty()) {
            subpageStack.clear()
            subpageHost.removeAllViews()
            subpageHost.visibility = View.GONE
        }
        currentMode = ShellMode.CONVERSATIONS
        currentTab = ShellTab.CONVERSATIONS
        fromSettings = false
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
        navBar.selectedTab = ShellTab.CONVERSATIONS
        baseLayer.visibility = View.VISIBLE
        conversationsView.visibility = View.VISIBLE
        profileView.visibility = View.GONE
        navBar.visibility = View.VISIBLE
        cardBackButton.visibility = View.GONE
        webCardHost.swipeEnabled = false
        if (webCardHost.visibility == View.VISIBLE && animateCardOut) {
            webCardHost.animate().cancel()
            val width = webCardHost.width.coerceAtLeast(1).toFloat()
            webCardHost.animate()
                .translationX(width)
                .alpha(0f)
                .setDuration(200L)
                .withEndAction { handleCardClosedBySwipe() }
                .start()
            return
        }
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.visibility = View.GONE
        updateWebInsets()
        updateTabSwipeEnabled()
        evaluateShellMode("plain")
    }

    private fun showProfileScreen() {
        captureCurrentWebPageSnapshot()
        if (subpageStack.isNotEmpty()) {
            subpageStack.clear()
            subpageHost.removeAllViews()
            subpageHost.visibility = View.GONE
        }
        currentMode = ShellMode.PROFILE
        currentTab = ShellTab.PROFILE
        fromSettings = false
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
        navBar.selectedTab = ShellTab.PROFILE
        baseLayer.visibility = View.VISIBLE
        profileView.visibility = View.VISIBLE
        conversationsView.visibility = View.GONE
        navBar.visibility = View.VISIBLE
        cardBackButton.visibility = View.GONE
        if (::chatTopBar.isInitialized) chatTopBar.visibility = View.GONE
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.visibility = View.GONE
        webCardHost.swipeEnabled = false
        updateWebInsets()
        updateTabSwipeEnabled()
        evaluateShellMode("plain")
    }

    private fun openNewChatCard() {
        captureCurrentWebPageSnapshot()
        val wasOther = activeWebCacheKey.isNotBlank() && activeWebCacheKey != "newchat"
        activeWebCacheKey = "newchat"
        pendingTargetConversationId = ""
        val url = deriveNewChatUrl(WebViewHolder.lastOfficialUrl)
        baseLayer.visibility = View.VISIBLE
        conversationsView.visibility = View.VISIBLE
        profileView.visibility = View.GONE
        currentMode = ShellMode.CONVERSATION_CARD
        firstCardMode = "newchat"
        fromSettings = false
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        navBar.visibility = View.GONE
        cardBackButton.visibility = View.GONE
        if (::chatTopBar.isInitialized) {
            chatTopBar.visibility = View.VISIBLE
            chatTopBar.bringToFront()
        }
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.swipeEnabled = true
        showWebTransitionVeil("newchat", 0L)
        webCardHost.visibility = View.VISIBLE
        if (WebViewHolder.isOfficialPage() && WebViewHolder.postToAppFrame(JSONObject().put("cmd", "openNewChat"))) {
            // Instant SPA transition inside the live iframe — zero reconnect/reload!
        } else {
            WebViewHolder.loadUrl(url)
        }
        updateWebInsets()
        updateTabSwipeEnabled()
        evaluateShellMode("newchat")
        syncUserToJs()
    }

    private fun updateConversationsPullAura(pullPx: Float, progress: Float) {
        if (!::conversationsPullAura.isInitialized) return
        if (pullPx <= 1f || currentMode != ShellMode.CONVERSATIONS) {
            conversationsPullAura.animate()
                .alpha(0f)
                .setDuration(180L)
                .withEndAction {
                    if (conversationsPullAura.alpha <= 0.02f) {
                        conversationsPullAura.visibility = View.GONE
                    }
                }
                .start()
            return
        }
        conversationsPullAura.animate().cancel()
        val navH = (navBar.height.takeIf { it > 0 } ?: dp(78))
        val halfNav = navH / 2
        val riseAboveNav = (pullPx * 0.85f).toInt().coerceAtLeast(1)
        val totalH = halfNav + riseAboveNav
        val lp = (conversationsPullAura.layoutParams as? FrameLayout.LayoutParams)
            ?: FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, totalH, Gravity.BOTTOM)
        lp.height = totalH
        lp.bottomMargin = halfNav
        conversationsPullAura.layoutParams = lp
        conversationsPullAura.visibility = View.VISIBLE
        conversationsPullAura.alpha = progress.coerceIn(0f, 1f)
    }

    private fun openConversationItem(item: ConversationsView.ConversationItem) {
        if (!isNetworkConnected()) {
            openOfflineConversationSnapshot(item)
            return
        }
        captureCurrentWebPageSnapshot()
        val targetKey = "chat:${item.id}"
        val shortId = item.id.substringAfterLast('~')
        val alreadyOnTarget = activeWebCacheKey == targetKey &&
            (lastShellRoute.contains(shortId, ignoreCase = true) || WebViewHolder.currentUrl().contains(shortId, ignoreCase = true))
        baseLayer.visibility = View.VISIBLE
        conversationsView.visibility = View.VISIBLE
        profileView.visibility = View.GONE
        currentMode = ShellMode.CONVERSATION_CARD
        firstCardMode = "conversation"
        fromSettings = false
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        navBar.visibility = View.GONE
        cardBackButton.visibility = View.GONE
        if (::chatTopBar.isInitialized) {
            chatTopBar.visibility = View.VISIBLE
            chatTopBar.bringToFront()
        }
        webCardHost.animate().cancel()
        val slideW = (webCardHost.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        webCardHost.translationX = slideW * 0.42f
        webCardHost.alpha = 0f
        webCardHost.swipeEnabled = true
        pendingTargetConversationId = shortId
        val directConversationUrl = when {
            QrPayloadParser.isOfficialUrl(item.url) -> item.url
            item.id.startsWith("rc~") -> "https://antigravity.google.com/remote/c/${item.id}"
            else -> ""
        }
        pendingOpenConversationUrl = if (alreadyOnTarget) null else directConversationUrl.takeIf { it.isNotBlank() }
        if (!alreadyOnTarget) {
            showWebTransitionVeil(targetKey, 1500L)
        }
        webCardHost.visibility = View.VISIBLE
        webCardHost.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(220L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .start()
        activeWebCacheKey = targetKey
        updateWebInsets()
        updateTabSwipeEnabled()
        evaluateShellMode("conversation")
        syncUserToJs()
        if (alreadyOnTarget) return

        val cmd = JSONObject()
            .put("cmd", "openConversation")
            .put("id", item.id)
            .put("title", item.title)
            .put("url", directConversationUrl.ifBlank { item.url })
        if (WebViewHolder.postToAppFrame(cmd)) {
            return
        }
        if (directConversationUrl.isNotBlank()) {
            WebViewHolder.loadUrl(directConversationUrl)
        } else {
            pendingOpenConversationUrl = null
            Toast.makeText(this, R.string.toast_conversation_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun showWebTab(mode: ShellMode) {
        val tab: ShellTab
        val tabName: String
        when (mode) {
            ShellMode.AUTOMATIONS -> {
                tab = ShellTab.AUTOMATIONS
                tabName = "automations"
            }
            ShellMode.PLUGINS -> {
                tab = ShellTab.PLUGINS
                tabName = "plugins"
            }
            else -> return
        }
        if (subpageStack.isNotEmpty()) {
            subpageStack.clear()
            subpageHost.removeAllViews()
            subpageHost.visibility = View.GONE
        }
        currentMode = mode
        currentTab = tab
        fromSettings = false
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
        navBar.selectedTab = tab
        baseLayer.visibility = View.GONE
        navBar.visibility = View.VISIBLE
        cardBackButton.visibility = View.GONE
        if (::chatTopBar.isInitialized) chatTopBar.visibility = View.GONE
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.swipeEnabled = false
        captureCurrentWebPageSnapshot()
        pendingTargetConversationId = ""
        val alreadyOnTarget = activeWebCacheKey == tabName && (
            (tabName == "automations" && (lastShellRoute.contains("sidecars", true) || lastShellRoute.contains("automations", true))) ||
                (tabName == "plugins" && (lastShellRoute.contains("customizations", true) || lastShellRoute.contains("plugins", true)))
            )
        val curUrl = WebViewHolder.currentUrl()
        val onPcInstanceRoute = Regex("/(?:remote/)?r(?:/|$)", RegexOption.IGNORE_CASE).containsMatchIn(curUrl)
        if (!alreadyOnTarget) {
            showWebTransitionVeil(tabName, 0L)
        }
        webCardHost.visibility = View.VISIBLE
        activeWebCacheKey = tabName
        updateWebInsets()
        updateTabSwipeEnabled()
        evaluateShellMode(tabName)
        if (alreadyOnTarget) return
        if (!WebViewHolder.isOfficialPage()) {
            pendingWebTabAfterLoad = tabName
            WebViewHolder.loadUrl(KeepAliveService.START_URL)
            return
        }
        if (onPcInstanceRoute && tabName == "automations") {
            // Automations lives on the outer All-Computers lobby, not inside /r/<instance> PC iframes.
            pendingWebTabAfterLoad = tabName
            WebViewHolder.loadUrl(KeepAliveService.START_URL)
            return
        }
        pendingWebTabAfterLoad = ""
        if (!WebViewHolder.postToAppFrame(JSONObject().put("cmd", "openTab").put("tab", tabName))) {
            val wv = WebViewHolder.get()
            if (wv != null) {
                try {
                    val js = "(function(){try{if(window.__agShellOpenTab)" +
                        "window.__agShellOpenTab(${JSONObject.quote(tabName)});}catch(e){}})();"
                    wv.evaluateJavascript(js, null)
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to open shell tab", e)
                }
            }
        }
    }

    private var pendingSettingsBackRunnable: Runnable? = null
    private var settingsSheetConfirmedVisible: Boolean = false
    private var pendingWebTabAfterLoad: String = ""

    private fun handleCardBack() {
        captureCurrentWebPageSnapshot()
        if (currentMode == ShellMode.SETTINGS && webCardHost.visibility == View.VISIBLE) {
            animateCloseWebCard()
            return
        }
        val page = subpageStack.removeLastOrNull()
        if (page != null) {
            (page.parent as? ViewGroup)?.removeView(page)
            if (subpageStack.isEmpty()) {
                subpageHost.visibility = View.GONE
                val inCard = currentMode == ShellMode.CONVERSATION_CARD || currentMode == ShellMode.SETTINGS
                navBar.visibility = if (inCard) View.GONE else View.VISIBLE
                cardBackButton.visibility = if (inCard) View.VISIBLE else View.GONE
            } else {
                subpageStack.last().visibility = View.VISIBLE
            }
            return
        }
        if (webCardHost.visibility != View.VISIBLE) {
            showConversationsScreen()
            return
        }
        if (currentMode == ShellMode.SETTINGS) {
            val sent = WebViewHolder.postToAppFrame(JSONObject().put("cmd", "settingsBack"))
            if (sent) {
                pendingSettingsBackRunnable?.let { uiHandler.removeCallbacks(it) }
                val r = Runnable {
                    pendingSettingsBackRunnable = null
                    if (currentMode == ShellMode.SETTINGS) animateCloseWebCard()
                }
                pendingSettingsBackRunnable = r
                uiHandler.postDelayed(r, 380L)
                return
            }
        }
        animateCloseWebCard()
    }

    private fun animateCloseWebCard() {
        webCardHost.animate().cancel()
        val width = webCardHost.width.coerceAtLeast(1).toFloat()
        webCardHost.animate()
            .translationX(width)
            .alpha(0f)
            .setDuration(200L)
            .withEndAction { handleCardClosedBySwipe() }
            .start()
    }

    private fun handleCardClosedBySwipe() {
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.visibility = View.GONE
        webCardHost.swipeEnabled = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        if (!WebViewHolder.isOfficialPage()) {
            WebViewHolder.loadUrl(WebViewHolder.lastOfficialUrl)
        }
        if (fromSettings) {
            fromSettings = false
            WebViewHolder.postToAllFrames(JSONObject().put("cmd", "closeSettings"))
            if (subpageStack.isNotEmpty()) {
                currentMode = ShellMode.PROFILE
                cardBackButton.visibility = View.GONE
                navBar.visibility = View.GONE
                subpageHost.visibility = View.VISIBLE
                subpageStack.last().visibility = View.VISIBLE
                return
            }
            selectTab(returnTabOnCardClose)
            return
        }
        showConversationsScreen()
    }

    private fun showSettingsFallback() {
        if (currentMode != ShellMode.SETTINGS) return
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
        val view = settingsFallbackView ?: SettingsFallbackView(this).also { settingsFallbackView = it }
        view.onOpenConnection = { openConnectionSubpage() }
        view.onOpenNotifications = { openNotificationsSubpage() }
        view.onRetryOfficial = { openSettingsCard() }
        if (subpageStack.lastOrNull() !== view) {
            pushSubpage(view)
        }
    }

    private fun openSettingsCard() {
        returnTabOnCardClose = currentTab
        val view = settingsRootView ?: SettingsRootView(this).also { sv ->
            sv.onOpenOfficialSection = { section -> openOfficialSettingsSection(section) }
            sv.onOpenConnection = { openConnectionSubpage() }
            sv.onOpenNotifications = { openNotificationsSubpage() }
            sv.onOpenDataStorage = { openDataStorageSubpage() }
            settingsRootView = sv
        }
        pushSubpage(view)
    }

    private fun openDataStorageSubpage() {
        val view = dataStorageView ?: DataStorageSettingsView(this).also { dataStorageView = it }
        view.refreshAll()
        pushSubpage(view)
    }

    private fun openOfficialSettingsSection(section: String) {
        val detail = SettingsDetailView(
            context = this,
            section = section,
            callbacks = object : SettingsDetailView.Callbacks {
                override fun activeModelName(): String {
                    return if (::chatModelText.isInitialized) chatModelText.text?.toString().orEmpty() else ""
                }
                override fun connectedUrl(): String = WebViewHolder.lastOfficialUrl
                override fun isNotificationGranted(): Boolean = isNotificationPermissionGranted()
                override fun onOpenNotificationSystemSettings() = openAppNotificationSystemSettings()
                override fun onOpenBatterySettings() = openBatteryOptimizationSettings()
                override fun onOpenUpgradePlans() = handleUpgrade()
                override fun onScanQr() {
                    closeAllSubpages()
                    launchQrScan()
                }
                override fun onOpenTerminal() {
                    closeAllSubpages()
                    openTerminalWithAuth()
                }
                override fun onThemeChanged(mode: String) {
                    val dark = when (mode) {
                        "Dark" -> true
                        "Light" -> false
                        else -> (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                    }
                    val bg = if (dark) Color.parseColor("#131314") else Color.WHITE
                    AppPrefs.saveTheme(this@MainActivity, dark, bg)
                    applyWebTheme(dark, bg)
                }
            }
        )
        pushSubpage(detail)
    }

    private fun openAppNotificationSystemSettings() {
        try {
            val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                }
            } else {
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = Uri.fromParts("package", packageName, null)
                }
            }
            startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open system notification settings", e)
            requestNotificationPermission()
        }
    }

    private fun clearCacheAndReconnect() {
        WebViewHolder.get()?.clearCache(true)
        BridgeClient.clearContextCache()
        WebViewHolder.reloadOrLoad(KeepAliveService.START_URL)
        Toast.makeText(this, R.string.connection_cache_cleared, Toast.LENGTH_SHORT).show()
    }

    private fun updateFirstNameFromProfile(json: String) {
        if (json.isBlank()) return
        try {
            val obj = JSONObject(json)
            val rawName = obj.optString("name", "").trim()
            val next = rawName.substringBefore(' ').trim()
            if (next != firstName) {
                firstName = next
                syncUserToJs()
            }
        } catch (_: Exception) {
        }
    }

    private fun openDeepLinkCard(url: String) {
        closeAllSubpages()
        fromSettings = false
        returnTabOnCardClose = ShellTab.CONVERSATIONS
        currentMode = ShellMode.CONVERSATION_CARD
        val isOfficial = isAntigravityHost(url)
        val hasSpecificConversation = isOfficial &&
            Regex("/c/[a-zA-Z0-9_-]{6,}|[?&]p=c(?:/|%2f)[a-zA-Z0-9_-]{6,}", RegexOption.IGNORE_CASE)
                .containsMatchIn(url)
        val targetMode = when {
            !isOfficial -> "plain"
            hasSpecificConversation -> "conversation"
            else -> "newchat"
        }
        firstCardMode = if (targetMode == "conversation") "conversation" else "newchat"
        activeWebCacheKey = firstCardMode
        pendingTargetConversationId = ""
        baseLayer.visibility = View.VISIBLE
        conversationsView.visibility = View.VISIBLE
        profileView.visibility = View.GONE
        webCardHost.animate().cancel()
        webCardHost.translationX = 0f
        webCardHost.alpha = 1f
        webCardHost.swipeEnabled = true
        navBar.visibility = View.GONE
        if (isOfficial) {
            cardBackButton.visibility = View.GONE
            if (::chatTopBar.isInitialized) {
                chatTopBar.visibility = View.VISIBLE
                chatTopBar.bringToFront()
            }
            // Keep opaque blank-white veil up permanently until the connected Antigravity UI is ready.
            showWebTransitionVeil(null, 0L)
        } else {
            cardBackButton.visibility = View.VISIBLE
            if (::chatTopBar.isInitialized) chatTopBar.visibility = View.GONE
            hideWebTransitionVeil(0L)
        }
        webCardHost.visibility = View.VISIBLE
        updateWebInsets()
        WebViewHolder.loadUrl(url)
        evaluateShellMode(targetMode)
    }

    private fun handleBackPressed() {
        if (oauthOverlay != null) {
            closeOAuthPopup(refreshMain = false)
            return
        }
        if (snapshotOverlay != null) {
            dismissSnapshot()
            return
        }
        if (currentMode == ShellMode.SETTINGS && webCardHost.visibility == View.VISIBLE) {
            animateCloseWebCard()
            return
        }
        if (subpageStack.isNotEmpty()) {
            popSubpage()
            return
        }
        if (currentMode == ShellMode.CONVERSATION_CARD || currentMode == ShellMode.SETTINGS) {
            handleCardBack()
            return
        }
        if (currentMode == ShellMode.AUTOMATIONS || currentMode == ShellMode.PLUGINS) {
            val wv = WebViewHolder.get()
            if (wv != null && wv.canGoBack()) {
                wv.goBack()
            } else {
                showConversationsScreen()
            }
            return
        }
        moveTaskToBack(true)
    }

    private fun cancelSettingsFallbackCheck() {
        pendingSettingsCard = false
        settingsSheetConfirmedVisible = false
        settingsFallbackRunnable?.let { uiHandler.removeCallbacks(it) }
        settingsFallbackRunnable = null
    }

    private fun handleAddAccount() {
        val wv = WebViewHolder.get()
        if (wv == null) {
            Toast.makeText(this, R.string.toast_account_add_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val js = "(function(){try{return !!(window.__agShellTryAddAccount && window.__agShellTryAddAccount());}catch(e){return false;}})();"
        wv.evaluateJavascript(js) { res ->
            if (!res.equals("true", ignoreCase = true)) {
                openNewChatCard()
                WebViewHolder.loadUrl("https://accounts.google.com/AddSession?hl=en&continue=https%3A%2F%2Fantigravity.google.com%2F")
            }
        }
    }

    private fun confirmSignOut() {
        ShellDialog.showConfirm(
            context = this,
            palette = ShellPalette.of(currentDark),
            title = getString(R.string.profile_sign_out_title),
            message = getString(R.string.profile_sign_out_msg),
            positiveLabel = getString(R.string.profile_sign_out_ok),
            negativeLabel = getString(R.string.action_cancel),
            isDestructive = true
        ) {
            try {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
            } catch (_: Exception) {
            }
            ShellCache.clear(this)
            conversationsView.setConversations(emptyList())
            profileView.applyProfileJson("{\"signedOut\":true}")
            navBar.setAvatarBitmap(null)
            WebViewHolder.get()?.clearCache(true)
            WebViewHolder.loadUrl(KeepAliveService.START_URL)
            openNewChatCard()
        }
    }

    private fun openSignInFlow() {
        openDeepLinkCard("https://accounts.google.com/ServiceLogin?hl=en&continue=https%3A%2F%2Fantigravity.google.com%2F")
    }

    private fun handleUpgrade() {
        try {
            val intent = Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://one.google.com/about/google-ai-plans/")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            startActivity(intent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to open Google AI plans", e)
            Toast.makeText(this, R.string.toast_upgrade_unavailable, Toast.LENGTH_SHORT).show()
        }
    }

    private fun routeMatchesCacheKey(key: String): Boolean = when {
        key == "automations" -> lastShellRoute.contains("sidecars", true) || lastShellRoute.contains("automations", true)
        key == "plugins" -> lastShellRoute.contains("customizations", true) || lastShellRoute.contains("plugins", true)
        key == "settings" -> lastShellRoute.contains("settings", true)
        key.startsWith("chat:") -> {
            val shortId = key.removePrefix("chat:").substringAfterLast('~')
            shortId.isNotBlank() && (lastShellRoute.contains(shortId, true) || WebViewHolder.currentUrl().contains(shortId, true))
        }
        else -> false
    }

    private fun captureCurrentWebPageSnapshot() {
        // The main WebView is headless and must never be rasterized into a native bitmap.
    }

    private fun showWebTransitionVeil(cacheKey: String? = null, maxDurationMs: Long = 0L) {
        if (!::webTransitionVeil.isInitialized) return
        veilHideRunnable?.let { uiHandler.removeCallbacks(it) }
        veilHideRunnable = null
        webTransitionVeil.animate().cancel()
        // Place the opaque blank backdrop UNDERNEATH the native card content (index 0). The
        // headless engine lives in its own zero-alpha host at root index 0, so it can never
        // render over or through this veil.
        webTransitionVeil.setBackgroundColor(if (currentDark) 0xFF131314.toInt() else Color.WHITE)
        webTransitionSnapshot.setImageDrawable(null)
        webTransitionSnapshot.visibility = View.GONE
        webTransitionVeil.alpha = 1f
        webTransitionVeil.visibility = View.VISIBLE
        if (webTransitionVeil.parent === webContainer && webContainer.indexOfChild(webTransitionVeil) != 0) {
            webContainer.removeView(webTransitionVeil)
            webContainer.addView(webTransitionVeil, 0)
        }
        if (::chatTopBar.isInitialized && chatTopBar.visibility == View.VISIBLE) chatTopBar.bringToFront()
        if (::cardBackButton.isInitialized && cardBackButton.visibility == View.VISIBLE) cardBackButton.bringToFront()
        if (maxDurationMs > 0L) {
            val r = Runnable { hideWebTransitionVeil(0L) }
            veilHideRunnable = r
            uiHandler.postDelayed(r, maxDurationMs)
        }
    }

    private fun hideWebTransitionVeil(delayMs: Long = 60L) {
        if (!::webTransitionVeil.isInitialized) return
        veilHideRunnable?.let { uiHandler.removeCallbacks(it) }
        veilHideRunnable = null
        if (webTransitionVeil.visibility != View.VISIBLE) {
            return
        }
        val fade = Runnable {
            if (!::webTransitionVeil.isInitialized) return@Runnable
            if (webTransitionVeil.visibility != View.VISIBLE) return@Runnable
            webTransitionVeil.post {
                if (!::webTransitionVeil.isInitialized || webTransitionVeil.visibility != View.VISIBLE) return@post
                webTransitionVeil.animate().cancel()
                webTransitionVeil.animate()
                    .alpha(0f)
                    .setDuration(120L)
                    .withEndAction {
                        webTransitionVeil.visibility = View.GONE
                        webTransitionVeil.alpha = 1f
                        webTransitionSnapshot.setImageDrawable(null)
                        webTransitionSnapshot.visibility = View.GONE
                    }
                    .start()
            }
        }
        if (delayMs > 0L) uiHandler.postDelayed(fade, delayMs) else fade.run()
    }

    private fun handleShellState(json: String) {
        if (json.isBlank()) return
        try {
            val obj = JSONObject(json)
            val route = obj.optString("route", "")
            val url = obj.optString("url", "")
            val cid = obj.optString("conversationId", "")
            if (cid.isNotBlank()) lastShellConversationId = cid
            if (route.isNotBlank()) lastShellRoute = route
            val isSettings = obj.optBoolean("isSettings", false)
            val settingsInjected = obj.optBoolean("settingsInjected", false)
            val isPlugins = obj.optBoolean("isPlugins", false)
            val isAutomations = obj.optBoolean("isAutomations", false)
            val isConnecting = obj.optBoolean("isConnecting", false)
            val isSignedOut = obj.optBoolean("isSignedOut", false)
            val welcomeVisible = obj.optBoolean("welcomeVisible", false)
            val hasConvView = obj.optBoolean("hasConversationView", false)
            val hasComposer = obj.optBoolean("hasComposer", false)
            if (isSignedOut && !isConnecting) {
                hideWebTransitionVeil(120L)
                return
            }
            if (isConnecting && currentMode != ShellMode.SETTINGS) {
                // Never reveal the WebView while Antigravity is showing "Connecting to instance...".
                if (::webTransitionVeil.isInitialized && webTransitionVeil.visibility != View.VISIBLE) {
                    showWebTransitionVeil(null, 0L)
                }
                return
            }
            val modelName = obj.optString("modelName", "").trim()
            if (modelName.isNotBlank() && ::chatModelText.isInitialized) {
                chatModelText.text = formatModelPillLabel(modelName)
            }
            if (isSettings || settingsInjected) {
                cancelSettingsFallbackCheck()
                if (currentMode == ShellMode.SETTINGS) {
                    settingsSheetConfirmedVisible = true
                    hideWebTransitionVeil(140L)
                }
            } else if (currentMode == ShellMode.SETTINGS && settingsSheetConfirmedVisible && !pendingSettingsCard && subpageStack.isEmpty()) {
                // Only auto-return to Profile if the Settings sheet had actually appeared and was later dismissed.
                settingsSheetConfirmedVisible = false
                handleCardClosedBySwipe()
            }
            if (currentMode == ShellMode.PLUGINS && isPlugins) hideWebTransitionVeil(160L)
            if (currentMode == ShellMode.AUTOMATIONS && isAutomations) hideWebTransitionVeil(160L)
            if (currentMode == ShellMode.CONVERSATION_CARD && firstCardMode == "conversation" && hasConvView) {
                val target = pendingTargetConversationId
                val targetLooksLikeUuid = target.length >= 32 && target.contains('-')
                val matched = !targetLooksLikeUuid ||
                    cid.equals(target, ignoreCase = true) ||
                    cid.endsWith(target, ignoreCase = true) ||
                    route.contains(target, ignoreCase = true) ||
                    url.contains(target, ignoreCase = true)
                if (matched) {
                    pendingTargetConversationId = ""
                    pendingOpenConversationUrl = null
                    hideWebTransitionVeil(120L)
                }
            }
            if (currentMode == ShellMode.CONVERSATION_CARD && firstCardMode == "newchat") {
                if (!hasConvView && !isPlugins && !isAutomations && !isSettings && hasComposer && welcomeVisible) {
                    hideWebTransitionVeil(180L)
                } else if (hasConvView) {
                    firstCardMode = "conversation"
                    evaluateShellMode("conversation")
                    hideWebTransitionVeil(140L)
                }
            }
            if (hasComposer && OutboxStore.count(this) > 0) {
                maybeFlushOutbox(cid)
            }
        } catch (_: Exception) {
        }
    }

    private var outboxInFlightId: String? = null
    private var lastOutboxDispatchAt: Long = 0L
    private var lastShellConversationId: String = ""

    private fun isNetworkConnected(): Boolean {
        return try {
            val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                ?: return true
            val net = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } catch (_: Exception) {
            true
        }
    }

    private fun openOfflineConversationSnapshot(item: ConversationsView.ConversationItem) {
        val snap = ChatSnapshotStore.loadForConversation(this, item.id)
            ?: ChatSnapshotStore.load(this)?.takeIf {
                val tail = item.id.substringAfterLast('~')
                it.conversationId.equals(item.id, ignoreCase = true) ||
                    (tail.isNotEmpty() && it.conversationId.endsWith(tail, ignoreCase = true))
            }
        if (snap != null) {
            dismissSnapshot()
            val view = SnapshotOverlayView(
                context = this,
                snapshot = snap,
                dark = currentDark,
                onSkip = { dismissSnapshot() },
                offlineMode = true,
                onQueueMessage = { showQueueOfflineMessageDialog(item.id, item.title) }
            )
            snapshotOverlay = view
            overlayContainer.addView(
                view,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )
            overlayContainer.visibility = View.VISIBLE
            return
        }
        ShellDialog.showConfirm(
            context = this,
            palette = ShellPalette.of(currentDark),
            title = "Offline",
            message = "This conversation hasn't been cached on this device yet. You can queue a message and it will send automatically when your PC is back online.",
            positiveLabel = "Queue message",
            negativeLabel = "Close"
        ) {
            showQueueOfflineMessageDialog(item.id, item.title)
        }
    }

    private fun showQueueOfflineMessageDialog(conversationId: String, title: String) {
        ShellDialog.showInput(
            context = this,
            palette = ShellPalette.of(currentDark),
            title = "Queue offline message",
            hint = "Will auto-send when your PC is online...",
            minLines = 3,
            positiveLabel = "Queue"
        ) { raw ->
            val msg = OutboxStore.enqueue(this, conversationId, title, raw)
            if (msg != null) {
                Toast.makeText(this, "Queued (${OutboxStore.count(this)}) · auto-sends when PC is online", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun maybeFlushOutbox(currentCid: String) {
        val now = System.currentTimeMillis()
        if (outboxInFlightId != null || now - lastOutboxDispatchAt < 2500L) return
        val first = OutboxStore.list(this).firstOrNull() ?: return
        lastOutboxDispatchAt = now
        val targetTail = first.conversationId.substringAfterLast('~')
        val curTail = currentCid.substringAfterLast('~')
        if (targetTail.isNotEmpty() && !curTail.equals(targetTail, ignoreCase = true)) {
            WebViewHolder.postToAppFrame(
                JSONObject()
                    .put("cmd", "openConversation")
                    .put("id", first.conversationId)
                    .put("title", first.title)
            )
            return
        }
        outboxInFlightId = first.id
        val sent = WebViewHolder.postToAppFrame(
            JSONObject()
                .put("cmd", "sendQueuedMessage")
                .put("id", first.id)
                .put("conversationId", first.conversationId)
                .put("text", first.text)
        )
        if (!sent) {
            outboxInFlightId = null
        } else {
            uiHandler.postDelayed({
                if (outboxInFlightId == first.id) outboxInFlightId = null
            }, 6000L)
        }
    }

    private fun pushSubpage(view: ShellSubPageView) {
        val previous = subpageStack.lastOrNull()
        view.palette = ShellPalette.of(currentDark)
        view.onBack = { popSubpage() }
        if (!subpageStack.contains(view)) {
            subpageStack.addLast(view)
        }
        if (view.parent == null) {
            subpageHost.addView(
                view,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } else {
            view.bringToFront()
        }
        view.animate().cancel()
        view.visibility = View.VISIBLE
        subpageHost.visibility = View.VISIBLE
        navBar.visibility = View.GONE
        cardBackButton.visibility = View.GONE
        val slideWidth = (subpageHost.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        view.translationX = slideWidth
        view.animate()
            .translationX(0f)
            .setDuration(190L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .withEndAction {
                if (previous != null && previous !== view && subpageStack.lastOrNull() === view) {
                    previous.visibility = View.GONE
                }
            }
            .start()
    }

    private fun popSubpage() {
        val top = subpageStack.removeLastOrNull() ?: return
        val next = subpageStack.lastOrNull()
        if (next != null) {
            next.visibility = View.VISIBLE
        } else {
            val inCard = currentMode == ShellMode.CONVERSATION_CARD || currentMode == ShellMode.SETTINGS
            navBar.visibility = if (inCard) View.GONE else View.VISIBLE
            cardBackButton.visibility = if (inCard) View.VISIBLE else View.GONE
        }
        val slideWidth = (subpageHost.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).toFloat()
        top.animate().cancel()
        top.animate()
            .translationX(slideWidth)
            .setDuration(165L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.4f))
            .withEndAction {
                top.translationX = 0f
                (top.parent as? ViewGroup)?.removeView(top)
                if (subpageStack.isEmpty()) {
                    subpageHost.visibility = View.GONE
                }
            }
            .start()
    }

    private fun closeAllSubpages() {
        while (subpageStack.isNotEmpty()) {
            val top = subpageStack.removeLastOrNull() ?: break
            (top.parent as? ViewGroup)?.removeView(top)
        }
        subpageHost.removeAllViews()
        subpageHost.visibility = View.GONE
    }

    private fun openConnectionSubpage() {
        val view = connectionView ?: ConnectionSettingsView(this).also { cv ->
            cv.onClearCache = {
                ShellDialog.showConfirm(
                    context = this,
                    palette = ShellPalette.of(currentDark),
                    title = getString(R.string.connection_clear_cache_confirm_title),
                    message = getString(R.string.connection_clear_cache_confirm_msg),
                    positiveLabel = getString(R.string.connection_clear_cache_ok),
                    negativeLabel = getString(R.string.action_cancel),
                    isDestructive = true
                ) {
                    clearCacheAndReconnect()
                }
            }
            cv.onBridgeSettings = { openBridgeSettingsDialog() }
            cv.onRotatePairingQr = { promptRotatePairingQr() }
            cv.onDiagnostics = { showDiagnosticsDialog() }
            cv.onPcStatus = { showPcStatusDialog() }
            cv.onToggleLightweight = { next -> applyLightweightMode(next) }
            cv.onKeepAlivePermissions = {
                when {
                    !isIgnoringBatteryOptimizations() -> openBatteryOptimizationSettings()
                    !isNotificationPermissionGranted() -> requestNotificationPermission()
                    else -> Toast.makeText(this, R.string.toast_battery_opt_disabled, Toast.LENGTH_SHORT).show()
                }
            }
            connectionView = cv
        }
        pushSubpage(view)
        refreshConnectionState()
    }

    private fun openNotificationsSubpage() {
        val view = notificationView ?: NotificationSettingsView(this).also { nv ->
            nv.onRequestNotificationPermission = {
                if (!isNotificationPermissionGranted() &&
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
                ) {
                    requestNotificationPermission()
                } else {
                    openAppNotificationSystemSettings()
                }
            }
            notificationView = nv
        }
        pushSubpage(view)
        refreshNotificationState()
    }

    private fun refreshConnectionState() {
        connectionView?.refreshState(
            lightweight = AppPrefs.isLightweight(this),
            batteryOptimizationIgnored = isIgnoringBatteryOptimizations(),
            notificationsAllowed = isNotificationPermissionGranted()
        )
    }

    private fun refreshNotificationState() {
        notificationView?.refreshState(
            notificationsAllowed = isNotificationPermissionGranted(),
            batteryIgnored = isIgnoringBatteryOptimizations()
        )
        notificationView?.refreshQuietHours()
    }

    private fun isNotificationPermissionGranted(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    private fun applyLightweightMode(useLightweight: Boolean) {
        val prefs = AppPrefs.get(this)
        prefs.edit().putBoolean(AppPrefs.KEY_LIGHTWEIGHT, useLightweight).apply()
        if (useLightweight) {
            try {
                startService(
                    Intent(this, KeepAliveService::class.java)
                        .setAction(KeepAliveService.ACTION_STOP)
                )
            } catch (e: Exception) {
                Log.w(TAG, "ACTION_STOP failed, calling stopService: ${e.javaClass.simpleName}")
                try {
                    stopService(Intent(this, KeepAliveService::class.java))
                } catch (e2: Exception) {
                    Log.w(TAG, "stopService failed: ${e2.javaClass.simpleName}")
                }
            }
            Toast.makeText(this, R.string.toast_lightweight_on, Toast.LENGTH_LONG).show()
        } else {
            if (WebViewHolder.get() == null) {
                attachMainWebView()
                WebViewHolder.loadInitialIfNeeded(WebViewHolder.lastOfficialUrl)
            }
            KeepAliveService.cancelWarmHold(this)
            WebViewHolder.setRendererImportant()
            startKeepAliveService()
            Toast.makeText(this, R.string.toast_lightweight_off, Toast.LENGTH_SHORT).show()
        }
        refreshConnectionState()
        updatePermissionGuide()
    }

    private fun currentUserAgent(): String =
        if (isDesktopUa) WebViewHolder.DESKTOP_UA else WebViewHolder.MOBILE_UA

    private fun applyUserAgent(webView: WebView) {
        webView.settings.userAgentString = currentUserAgent()
    }

    // ---- PC bridge / FCM settings dialog ------------------------------------

    private fun promptRotatePairingQr() {
        if (!BridgeClient.isConfigured(this)) {
            Toast.makeText(this, "PC Bridge is not paired yet", Toast.LENGTH_SHORT).show()
            return
        }
        val palette = ShellPalette.of(currentDark)
        ShellDialog.showList(
            context = this,
            palette = palette,
            title = "Refresh pairing QR",
            items = arrayOf(
                "Refresh QR code only (invalidates old QR)",
                "Refresh QR & revoke leaked key"
            )
        ) { idx ->
            val rotateToken = (idx == 1)
            Toast.makeText(this, "Updating pairing QR on PC…", Toast.LENGTH_SHORT).show()
            Thread {
                try {
                    val res = BridgeClient.rotatePairingQr(applicationContext, rotateToken = rotateToken)
                    val code = res.optString("pair_code", "").trim()
                    val rotated = res.optBoolean("token_rotated", false)
                    runOnUiThread {
                        val msg = buildString {
                            append("Previous QR code has been invalidated.")
                            if (rotated) append("\nOld bridge key revoked and rotated automatically.")
                            if (code.isNotEmpty()) append("\n\nNew one-time code (60s): $code")
                        }
                        ShellDialog.showConfirm(
                            context = this,
                            palette = ShellPalette.of(currentDark),
                            title = "Pairing QR updated",
                            message = msg,
                            positiveLabel = "OK",
                            negativeLabel = null,
                            onConfirm = {}
                        )
                    }
                } catch (e: Exception) {
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "Failed to refresh QR: ${e.message ?: e.javaClass.simpleName}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }.start()
        }
    }

    private fun openBridgeSettingsDialog() {
        val pad = dp(20)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, dp(4))
        }
        val urlInput = EditText(this).apply {
            hint = getString(R.string.bridge_url_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine(true)
            setText(AppPrefs.bridgeUrl(this@MainActivity))
        }
        val tokenInput = EditText(this).apply {
            hint = getString(R.string.bridge_token_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setSingleLine(true)
            setText(AppPrefs.bridgeToken(this@MainActivity))
        }
        val allowPrivateSwitch = Switch(this).apply {
            text = getString(R.string.bridge_allow_private_http)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            isChecked = AppPrefs.isAllowPrivateHttp(this@MainActivity)
            setPadding(0, dp(8), 0, dp(2))
        }
        val fcmLabel = TextView(this).apply {
            text = getString(R.string.bridge_fcm_token_label)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, dp(12), 0, dp(4))
        }
        val notConfiguredText = getString(R.string.bridge_fcm_not_configured)
        val savedToken = FcmConfig.getSavedToken(this)
        val tokenView = TextView(this).apply {
            text = savedToken.ifEmpty { notConfiguredText }
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            background = roundedDrawable(0x14000000, dp(6).toFloat())
        }
        val copyButton = makeGuideButton(R.string.bridge_copy_token) {
            val value = tokenView.text?.toString().orEmpty().trim()
            if (value.isEmpty() || value == notConfiguredText) {
                Toast.makeText(this, R.string.bridge_fcm_not_configured, Toast.LENGTH_SHORT).show()
            } else {
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                clipboard?.setPrimaryClip(ClipData.newPlainText("FCM Token", value))
                Toast.makeText(this, R.string.bridge_copied, Toast.LENGTH_SHORT).show()
            }
        }
        val pairButton = makeGuideButton(R.string.bridge_pair_scan) { startPairQrScan() }
        val diagnoseButton = makeGuideButton(R.string.menu_diagnostics) { showDiagnosticsDialog() }
        val syncButton = makeGuideButton(R.string.bridge_sync_fcm) {
            FcmConfig.requestToken(this@MainActivity) { token ->
                if (token.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, R.string.bridge_fcm_not_configured, Toast.LENGTH_SHORT).show()
                } else {
                    FcmConfig.syncTokenIfBridgeConfigured(this@MainActivity, token)
                    Toast.makeText(this@MainActivity, R.string.toast_fcm_syncing, Toast.LENGTH_SHORT).show()
                }
            }
        }
        layout.addView(urlInput)
        layout.addView(tokenInput, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(8) })
        layout.addView(allowPrivateSwitch)
        layout.addView(fcmLabel)
        layout.addView(tokenView)
        fun addAction(button: TextView) {
            layout.addView(button, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = dp(8)
                marginStart = 0
            })
        }
        addAction(copyButton)
        addAction(pairButton)
        addAction(diagnoseButton)
        addAction(syncButton)
        val scroll = ScrollView(this).apply { addView(layout) }

        FcmConfig.requestToken(this) { token ->
            if (!token.isNullOrBlank()) {
                tokenView.text = token
            }
        }

        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.bridge_dialog_title)
            .setView(scroll)
            .setPositiveButton(R.string.bridge_save, null)
            .setNegativeButton(R.string.bridge_cancel, null)
            .create()
        dialog.setOnShowListener {
            ShellDialog.styleAlertDialog(dialog, ShellPalette.of(currentDark))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val rawUrl = urlInput.text?.toString().orEmpty().trim()
                val allowPrivate = allowPrivateSwitch.isChecked
                val normalizedUrl = if (rawUrl.isEmpty()) {
                    ""
                } else {
                    try {
                        BridgeClient.normalizeBaseUrl(rawUrl, allowPrivate)
                    } catch (e: BridgeException) {
                        val hint = if (e.code == "insecure_url") {
                            getString(R.string.bridge_invalid_url)
                        } else {
                            e.message?.takeIf { it.isNotBlank() } ?: getString(R.string.bridge_invalid_url)
                        }
                        Toast.makeText(this, hint, Toast.LENGTH_LONG).show()
                        return@setOnClickListener
                    } catch (e: Exception) {
                        Toast.makeText(this, R.string.bridge_invalid_url, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                }
                val token = tokenInput.text?.toString().orEmpty().trim()
                AppPrefs.get(this).edit()
                    .putString(AppPrefs.KEY_BRIDGE_URL, normalizedUrl)
                    .putBoolean(AppPrefs.KEY_ALLOW_PRIVATE_HTTP, allowPrivate)
                    .apply()
                AppPrefs.saveBridgeToken(this, token)
                BridgeClient.clearContextCache()
                Toast.makeText(this, R.string.bridge_saved, Toast.LENGTH_SHORT).show()
                if (BridgeClient.isConfigured(this)) {
                    FcmConfig.requestToken(this) { fcm ->
                        if (!fcm.isNullOrBlank()) FcmConfig.syncTokenIfBridgeConfigured(this, fcm)
                    }
                }
                dialog.dismiss()
            }
        }
        dialog.show()
    }

    // ---- Permission onboarding ----------------------------------------------

    private fun setupPermissionGuide() {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding(dp(10), dp(6), dp(10), dp(6))
            background = roundedDrawable(0xDD222222.toInt(), dp(12).toFloat())
            elevation = dp(4).toFloat()
        }
        val hint = TextView(this).apply {
            text = getString(R.string.guide_hint)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, 0, dp(6), 0)
        }
        val notifyBtn = makeGuideButton(R.string.guide_enable_notification) {
            requestNotificationPermission()
        }
        val batteryBtn = makeGuideButton(R.string.guide_disable_battery_opt) {
            openBatteryOptimizationSettings()
        }
        val dismissBtn = makeGuideButton(R.string.guide_dismiss, 0xFF444444.toInt()) {
            guideDismissed = true
            guideBar?.visibility = View.GONE
        }

        bar.addView(hint)
        bar.addView(notifyBtn)
        bar.addView(batteryBtn)
        bar.addView(dismissBtn)

        val lp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.CENTER_HORIZONTAL
        ).apply {
            topMargin = dp(8)
            leftMargin = dp(8)
            rightMargin = dp(8)
        }
        chromeLayer.addView(bar, lp)
        guideBar = bar
        guideNotifyButton = notifyBtn
        guideBatteryButton = batteryBtn
    }

    private fun makeGuideButton(
        labelRes: Int,
        color: Int = 0xFF1A73E8.toInt(),
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = getString(labelRes)
        setTextColor(Color.WHITE)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(4))
        minHeight = dp(36)
        background = roundedDrawable(color, dp(8).toFloat())
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(4) }
        setOnClickListener { onClick() }
    }

    private fun updatePermissionGuide() {
        val bar = guideBar ?: return
        val needNotification = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        val needBattery = !isIgnoringBatteryOptimizations()
        if (guideDismissed || (!needNotification && !needBattery)) {
            bar.visibility = View.GONE
            return
        }
        guideNotifyButton?.visibility = if (needNotification) View.VISIBLE else View.GONE
        guideBatteryButton?.visibility = if (needBattery) View.VISIBLE else View.GONE
        bar.visibility = View.VISIBLE
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            updatePermissionGuide()
        }
    }

    private fun isIgnoringBatteryOptimizations(): Boolean {
        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return false
        return pm.isIgnoringBatteryOptimizations(packageName)
    }

    private fun openBatteryOptimizationSettings() {
        if (isIgnoringBatteryOptimizations()) {
            Toast.makeText(this, R.string.toast_battery_opt_disabled, Toast.LENGTH_SHORT).show()
            return
        }
        val direct = Intent(
            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
            Uri.parse("package:$packageName")
        )
        try {
            startActivity(direct)
        } catch (e: Exception) {
            Log.w(TAG, "Direct battery optimization request unavailable, falling back", e)
            try {
                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            } catch (e2: Exception) {
                Log.e(TAG, "Battery optimization settings unavailable", e2)
                Toast.makeText(this, R.string.toast_battery_settings_unavailable, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // ---- PC status / quiet hours -------------------------------------------

    private fun showPcStatusDialog() {
        val statusView = TextView(this).apply {
            text = getString(R.string.pc_status_loading)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(dp(20), dp(12), dp(20), dp(12))
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
        }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.pc_status_title)
            .setView(ScrollView(this).apply { addView(statusView) })
            .setPositiveButton(R.string.action_refresh, null)
            .setNegativeButton(R.string.action_close, null)
            .create()
        dialog.setOnShowListener {
            ShellDialog.styleAlertDialog(dialog, ShellPalette.of(currentDark))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setOnClickListener {
                statusView.text = getString(R.string.pc_status_loading)
                Thread({
                    val text = fetchPcStatusDetailed()
                    runOnUiThread { if (dialog.isShowing) statusView.text = text }
                }, "pc-status-dialog-refresh").start()
            }
        }
        var dismissed = false
        var generation = 0
        fun load() {
            val gen = ++generation
            statusView.text = getString(R.string.pc_status_loading)
            Thread({
                val text = fetchPcStatusDetailed()
                runOnUiThread {
                    if (!dismissed && gen == generation && dialog.isShowing) {
                        statusView.text = text
                    }
                }
            }, "pc-status-dialog").start()
        }
        dialog.setOnShowListener {
            ShellDialog.styleAlertDialog(dialog, ShellPalette.of(currentDark))
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { load() }
        }
        dialog.setOnDismissListener { dismissed = true }
        dialog.show()
        load()
    }

    private fun fetchPcStatusDetailed(): String {
        if (!BridgeClient.isConfigured(this)) {
            return "Bridge is not configured. Enter the URL and token in Settings > Connection > PC bridge & push settings."
        }
        return try {
            formatPcStatusDetailed(BridgeClient.fetchPcStatus(this))
        } catch (e: BridgeException) {
            "Failed (${e.code}): ${e.message.orEmpty()}"
        } catch (e: Exception) {
            "Failed: ${e.message ?: e.javaClass.simpleName}"
        }
    }

    private fun formatPcStatusDetailed(data: JSONObject): String {
        val bridge = data.optJSONObject("bridge")
        val presence = data.optJSONObject("presence")
        val keepalive = data.optJSONObject("keepalive")
        val ag = data.optJSONObject("antigravity")
        val sb = StringBuilder()
        sb.append("● Bridge: online")
        if (bridge != null) {
            sb.append(" (uptime ").append(formatDurationSeconds(bridge.optLong("uptime_sec", 0L)))
                .append(", terminals ").append(bridge.optInt("active_terminals", 0))
                .append(", SSE ").append(bridge.optInt("active_streams", 0)).append(")")
        }
        sb.append("\n")
        val usingPc = presence?.optBoolean("using_pc", false) ?: false
        val locked = presence?.optBoolean("locked", false) ?: false
        sb.append("● PC: ").append(if (usingPc) "active" else "idle/away")
        if (presence != null) {
            sb.append(" (idle ").append(formatDurationSeconds(presence.optLong("idle_sec", 0L)))
                .append(if (locked) ", locked" else "").append(")")
        }
        sb.append("\n")
        val kaRunning = keepalive?.optBoolean("running", false) ?: false
        sb.append("● Keep-alive: ").append(if (kaRunning) "running" else "stopped")
        if (keepalive != null) {
            sb.append(" (mode ").append(keepalive.optString("mode", "-"))
            val age = keepalive.optLong("age_sec", -1L)
            if (age >= 0L) sb.append(", heartbeat ").append(age).append("s ago")
            sb.append(")")
        }
        sb.append("\n")
        val proc = ag?.optBoolean("process_running", false) ?: false
        sb.append("● Host process: ").append(if (proc) "running" else "not detected")
        if (ag != null) sb.append(" (").append(ag.optInt("process_count", 0)).append(")")
        return sb.toString()
    }

    private fun formatDurationSeconds(seconds: Long): String {
        val safe = maxOf(0L, seconds)
        return when {
            safe < 60L -> "${safe}s"
            safe < 3600L -> "${safe / 60}m"
            else -> "${safe / 3600}h${(safe % 3600) / 60}m"
        }
    }

    private fun tokenSuffix(token: String): String =
        if (token.length <= 6) token else token.substring(token.length - 6)

    private fun showDiagnosticsDialog() {
        val pad = dp(20)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, dp(8), pad, dp(10))
        }
        val statusView = TextView(this).apply {
            text = "Running diagnostics…"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
        }
        val buttonRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(10), 0, 0)
        }
        var runCheck: () -> Unit = {}
        val syncButton = makeGuideButton(R.string.bridge_sync_fcm) {
            FcmConfig.requestToken(this@MainActivity) { token ->
                if (token.isNullOrBlank()) {
                    Toast.makeText(this@MainActivity, R.string.bridge_fcm_not_configured, Toast.LENGTH_SHORT).show()
                } else {
                    FcmConfig.syncTokenIfBridgeConfigured(this@MainActivity, token)
                    Toast.makeText(this@MainActivity, R.string.toast_fcm_sync_started, Toast.LENGTH_SHORT).show()
                    uiHandler.postDelayed({ runCheck() }, 1500L)
                }
            }
        }
        val refreshButton = makeGuideButton(R.string.menu_diagnostics) { runCheck() }
        buttonRow.addView(refreshButton)
        buttonRow.addView(syncButton)
        layout.addView(statusView)
        layout.addView(buttonRow)
        val scroll = ScrollView(this).apply { addView(layout) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(R.string.menu_diagnostics)
            .setView(scroll)
            .setNegativeButton(R.string.action_close, null)
            .create()
        dialog.setOnShowListener {
            ShellDialog.styleAlertDialog(dialog, ShellPalette.of(currentDark))
        }
        var generation = 0
        var dismissed = false
        runCheck = {
            val gen = ++generation
            statusView.text = "Running diagnostics…\n"
            val app = applicationContext
            fun publish(text: String) {
                runOnUiThread {
                    if (!dismissed && gen == generation && dialog.isShowing) {
                        statusView.text = text
                    }
                }
            }
            Thread({
                val sb = StringBuilder()
                val url = AppPrefs.bridgeUrl(app)
                val token = AppPrefs.bridgeToken(app)
                val allowPrivate = AppPrefs.isAllowPrivateHttp(app)
                var normalized: String? = null
                when {
                    url.isBlank() -> sb.append("1. Configuration\n   Bridge URL is missing\n\n")
                    token.isBlank() -> sb.append("1. Configuration\n   Bridge token is missing\n\n")
                    else -> {
                        try {
                            normalized = BridgeClient.normalizeBaseUrl(url, allowPrivate)
                            sb.append("1. Configuration\n   Valid; private LAN HTTP=")
                                .append(if (allowPrivate) "allowed" else "disabled")
                                .append("; token stored encrypted (length ").append(token.length).append(")\n\n")
                        } catch (e: BridgeException) {
                            sb.append("1. Configuration\n   Invalid (").append(e.code).append("): ")
                                .append(e.message.orEmpty()).append("\n\n")
                        } catch (e: Exception) {
                            sb.append("1. Configuration\n   Invalid: ").append(e.message ?: e.javaClass.simpleName).append("\n\n")
                        }
                    }
                }
                publish(sb.toString())
                var health: JSONObject? = null
                if (normalized != null) {
                    val started = SystemClock.elapsedRealtime()
                    try {
                        health = BridgeClient.checkHealth(app)
                        val elapsed = SystemClock.elapsedRealtime() - started
                        sb.append("2. PC bridge connection\n   Online, /health took ${elapsed}ms\n\n")
                    } catch (e: BridgeException) {
                        val hint = when (e.code) {
                            "unauthorized" -> "Invalid or expired token (HTTP 401/403)"
                            "offline" -> "Unreachable (PC offline, firewall, or wrong URL)"
                            "insecure_url" -> "Public HTTP rejected; use HTTPS or enable private LAN HTTP"
                            "not_configured" -> "Bridge is not fully configured"
                            else -> "${e.code}: ${e.message.orEmpty()}"
                        }
                        sb.append("2. PC bridge connection\n   Failed: ").append(hint).append("\n\n")
                    } catch (e: Exception) {
                        sb.append("2. PC bridge connection\n   Failed: ").append(e.message ?: e.javaClass.simpleName).append("\n\n")
                    }
                } else {
                    sb.append("2. PC bridge connection\n   Skipped: incomplete configuration\n\n")
                }
                publish(sb.toString())
                if (health != null) {
                    val proto = health.optInt("protocol_version", 0)
                    val sse = health.optBoolean("sse_supported", false)
                    val terminals = health.optInt("active_terminals", 0)
                    val streams = health.optInt("active_sse_streams", 0)
                    val pair = health.optBoolean("pair_supported", false)
                    val version = health.optString("version", health.optString("server_version", "-"))
                    sb.append("3. Protocol & capabilities\n   protocol_version=").append(proto)
                        .append(", version=").append(version)
                        .append(", SSE=").append(if (sse) "supported" else "unsupported")
                        .append(", active_terminals=").append(terminals)
                        .append(", active_sse_streams=").append(streams)
                        .append(", QR pairing=").append(if (pair) "supported" else "unsupported")
                        .append("\n\n")
                } else {
                    sb.append("3. Protocol & capabilities\n   Unknown: /health failed\n\n")
                }
                publish(sb.toString())
                val fcmConfigured = FcmConfig.initIfConfigured(app)
                val localToken = FcmConfig.getSavedToken(app)
                val localSuffix = tokenSuffix(localToken)
                val pcSuffix = health?.optString("fcm_token_suffix", "").orEmpty()
                val synced = AppPrefs.get(app).getString(AppPrefs.KEY_FCM_SYNCED_TOKEN, "").orEmpty()
                val sameSuffix = localSuffix.isNotEmpty() && pcSuffix.isNotEmpty() && localSuffix == pcSuffix
                sb.append("4. FCM push status\n   Firebase config=")
                    .append(if (fcmConfigured) "loaded" else "missing fcm-config.json")
                    .append("\n   Local token suffix=").append(localSuffix.ifEmpty { "none" })
                    .append("\n   PC token suffix=").append(pcSuffix.ifEmpty { if (health == null) "unknown" else "unregistered" })
                    .append("\n   Match=").append(
                        when {
                            sameSuffix -> "matched"
                            localSuffix.isEmpty() || pcSuffix.isEmpty() -> "incomplete"
                            else -> "mismatch — tap Sync FCM token now"
                        }
                    )
                    .append("\n   Last sync=").append(if (synced.isEmpty()) "never" else "recorded")
                publish(sb.toString())
            }, "bridge-diag").start()
        }
        dialog.setOnDismissListener { dismissed = true }
        dialog.show()
        runCheck()
    }

    // ---- Small UI helpers ---------------------------------------------------

    private fun chatTopBarGradient(isDark: Boolean): GradientDrawable {
        // Noticeably translucent at top (~68%), holds steady to ~1/3, then long smooth fade to 0%.
        val colors = if (isDark) {
            intArrayOf(0xAD131314.toInt(), 0x99131314.toInt(), 0x44131314, 0x00131314)
        } else {
            intArrayOf(0xADFFFFFF.toInt(), 0x99FFFFFF.toInt(), 0x44FFFFFF, 0x00FFFFFF)
        }
        return GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, colors)
    }

    private fun formatModelPillLabel(raw: String): CharSequence {
        val cleaned = raw.trim()
            .replace(Regex("^gemini\\s+", RegexOption.IGNORE_CASE), "")
            .trim()
        val levelRegex = Regex("^(.*?)\\s+(Minimal|Low|Medium|High|XHigh|Max|Off)$", RegexOption.IGNORE_CASE)
        val match = levelRegex.matchEntire(cleaned)
        if (match == null) {
            return cleaned.ifBlank { raw }
        }
        val core = match.groupValues[1].trim()
        val level = match.groupValues[2].trim()
        val palette = ShellPalette.of(currentDark)
        val sb = SpannableStringBuilder()
        sb.append(core)
        val start = sb.length
        sb.append(" ").append(level)
        sb.setSpan(
            ForegroundColorSpan(palette.textSecondary),
            start,
            sb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.setSpan(
            android.text.style.TypefaceSpan("sans-serif"),
            start,
            sb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        sb.setSpan(
            android.text.style.StyleSpan(Typeface.NORMAL),
            start,
            sb.length,
            Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sb
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun roundedDrawable(color: Int, cornerRadiusPx: Float): GradientDrawable =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = cornerRadiusPx
        }
}
