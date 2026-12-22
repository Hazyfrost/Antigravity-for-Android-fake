package com.antigravity.remoteapp

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.AbsListView
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import org.json.JSONObject
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Short-lived authorization gate for TerminalActivity. MainActivity grants access only after
 * a successful biometric / device-credential prompt. A process restart clears the gate so
 * restoring TerminalActivity from Recents cannot bypass authentication.
 */
object TerminalGate {
    @Volatile
    private var authorizedAt = 0L

    fun grant() {
        authorizedAt = SystemClock.elapsedRealtime()
    }

    fun isAuthorized(): Boolean {
        val at = authorizedAt
        return at != 0L && SystemClock.elapsedRealtime() - at <= 60_000L
    }

    fun revoke() {
        authorizedAt = 0L
    }
}

/**
 * Native remote-terminal screen backed by the self-hosted PC bridge (`pc/bridge_server.py`).
 *
 * - Serial input queue (no silent drops) with bounded backlog.
 * - SSE streaming (`GET /terminal/stream`) with automatic fallback to polling on old bridges
 *   or repeated failures (offset preserved so no output is lost).
 * - ListView + ANSI line buffer (bounded 2000 lines) + smart auto-scroll + shortcut bar.
 * - Multi-session switcher, new/close session.
 */
class TerminalActivity : AppCompatActivity() {

    private lateinit var root: FrameLayout
    private lateinit var content: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var sessionButton: TextView
    private lateinit var listView: ListView
    private lateinit var backToBottomButton: TextView
    private lateinit var inputView: EditText
    private lateinit var sendButton: TextView
    private lateinit var qrConnectCard: LinearLayout

    private val camPermLauncher: ActivityResultLauncher<String> =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) launchTerminalQrScanner()
            else Toast.makeText(this, R.string.qr_scan_camera_denied, Toast.LENGTH_SHORT).show()
        }

    private val qrScanLauncher: ActivityResultLauncher<android.content.Intent> =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (result.resultCode != RESULT_OK) return@registerForActivityResult
            val raw = result.data?.getStringExtra(QrScannerActivity.EXTRA_QR_RESULT)?.trim()
                ?: return@registerForActivityResult
            handleTerminalQrScan(raw)
        }
    private lateinit var newButton: TextView
    private lateinit var closeButton: TextView
    private lateinit var terminalAdapter: TerminalLineAdapter

    private val ansiBuffer = AnsiTerminalBuffer(MAX_LINES, MAX_LINE_CHARS)

    private val ioExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "terminal-io").apply { isDaemon = true }
    }
    private val inputExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "terminal-input").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())

    private val pendingInputs = AtomicInteger(0)
    private val pollInFlight = AtomicBoolean(false)

    private var sessionId: String? = null
    private var nextOffset: Long = 0L
    private var lastRunning = true
    private var configured = false
    private var started = false
    private var destroyed = false
    private var consecutiveErrors = 0

    // SSE state
    private var useSse = true
    private var sseFailures = 0
    private var sseGeneration = 0
    private var sseClose: Closeable? = null
    private var reconnectRunnable: Runnable? = null

    // Whether the PC bridge echoes stdin itself; false => favor local echo so commands are visible.
    private var ptyEcho: Boolean? = null
    private var lastOutputTail = ""

    private var nightTheme = false
    private var bgColor = 0xFF0D1117.toInt()
    private var panelColor = 0xFF161B22.toInt()
    private var textColor = 0xFFE6EDF3.toInt()
    private var mutedColor = 0xFF8B949E.toInt()
    private var secondaryBg = 0xFF30363D.toInt()
    private val accent = 0xFF1A73E8.toInt()
    private val consoleColor = 0xFFF7FAFF.toInt()
    private val consoleFg = 0xFF17212E.toInt()
    private val consoleBorder = 0xFFCFE0FA.toInt()
    private val stopRed = 0xFFD93025.toInt()

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (destroyed || !started || sessionId == null || !configured || useSse) return
            pollOnce()
            val delay = if (consecutiveErrors > 0) 1500L else 350L
            mainHandler.postDelayed(this, delay)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!TerminalGate.isAuthorized()) {
            Toast.makeText(this, R.string.terminal_auth_required, Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        TerminalGate.revoke()

        WindowCompat.setDecorFitsSystemWindows(window, false)
        nightTheme = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        bgColor = if (nightTheme) 0xFF131822.toInt() else 0xFFEBF3FF.toInt()
        panelColor = if (nightTheme) 0xFF1C2434.toInt() else 0xFFFFFFFF.toInt()
        textColor = if (nightTheme) 0xFFE6EDF7.toInt() else 0xFF17212E.toInt()
        mutedColor = if (nightTheme) 0xFF8DA2BF.toInt() else 0xFF52647C.toInt()
        secondaryBg = if (nightTheme) 0xFF28354A.toInt() else 0xFFDCEAFF.toInt()

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = !nightTheme
            isAppearanceLightNavigationBars = !nightTheme
        }

        root = FrameLayout(this).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setBackgroundColor(bgColor)
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
        root.addView(content)
        setContentView(root)

        ViewCompat.setOnApplyWindowInsetsListener(content) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, ime.bottom))
            insets
        }
        ViewCompat.requestApplyInsets(content)

        buildUi()
        configured = BridgeClient.isConfigured(this)
        updateQrCardVisibility()
        if (!configured) {
            statusText.text = "Searching for PC Bridge on Wi-Fi…"
            statusText.setTextColor(mutedColor)
            BridgeAutoDiscovery.discoverAndPairIfNeeded(this, force = true) { res ->
                if (destroyed) return@discoverAndPairIfNeeded
                if (res.connected) {
                    configured = BridgeClient.isConfigured(this)
                    updateQrCardVisibility()
                    if (configured) {
                        attachExistingOrCreate()
                        return@discoverAndPairIfNeeded
                    }
                }
                statusText.text = "Not connected · scan QR to pair"
                statusText.setTextColor(stopRed)
            }
        } else {
            attachExistingOrCreate()
        }
        setInputEnabled(true)
    }

    override fun onStart() {
        super.onStart()
        started = true
        configured = BridgeClient.isConfigured(this)
        if (configured) {
            if (sessionId != null) startStreaming() else attachExistingOrCreate()
        }
    }

    override fun onStop() {
        started = false
        stopSse()
        stopPolling()
        super.onStop()
    }

    override fun onDestroy() {
        destroyed = true
        stopSse()
        stopPolling()
        ioExecutor.shutdownNow()
        inputExecutor.shutdownNow()
        super.onDestroy()
    }

    private fun buildUi() {
        // Header row
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(4))
        }
        val title = TextView(this).apply {
            text = getString(R.string.terminal_title)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = ShellFonts.bold(this@TerminalActivity)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        newButton = makeActionButton("New", accent, Color.WHITE) {
            if (BridgeClient.isConfigured(this)) createNewSession() else attachExistingOrCreate()
        }
        closeButton = makeActionButton("Close", secondaryBg, textColor) {
            closeCurrentSession()
        }
        header.addView(title)
        header.addView(newButton)
        header.addView(closeButton)
        content.addView(header)

        // Session switch button + connection status
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), dp(6))
        }
        sessionButton = TextView(this).apply {
            text = "Session —"
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ShellFonts.medium(this@TerminalActivity)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(5), dp(12), dp(5))
            minHeight = dp(34)
            background = rounded(secondaryBg, dp(12).toFloat())
            isClickable = true
            isFocusable = true
            maxLines = 1
            setOnClickListener {
                configured = BridgeClient.isConfigured(this@TerminalActivity)
                if (!configured) {
                    Toast.makeText(this@TerminalActivity, "Please pair PC Bridge in Settings -> Connection", Toast.LENGTH_SHORT).show()
                } else if (sessionId == null) {
                    attachExistingOrCreate()
                } else {
                    showSessionSwitcher()
                }
            }
        }
        statusText = TextView(this).apply {
            text = ""
            setTextColor(mutedColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ShellFonts.regular(this@TerminalActivity)
            setPadding(dp(8), 0, 0, 0)
            maxLines = 2
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val stopButton = TextView(this).apply {
            text = "Stop"
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = ShellFonts.bold(this@TerminalActivity)
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(5), dp(14), dp(5))
            minHeight = dp(34)
            background = rounded(stopRed, dp(12).toFloat())
            isClickable = true
            isFocusable = true
            setOnClickListener {
                enqueueInput("\u0003")
                Toast.makeText(this@TerminalActivity, "Sent Stop (Ctrl+C)", Toast.LENGTH_SHORT).show()
            }
        }
        statusRow.addView(sessionButton)
        statusRow.addView(statusText)
        statusRow.addView(stopButton)
        content.addView(statusRow)

        // Console container with floating "back to bottom" button
        val consoleContainer = FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply {
                setMargins(dp(12), dp(2), dp(12), dp(8))
            }
            background = rounded(
                if (nightTheme) 0xFF1B2332.toInt() else consoleColor,
                dp(18).toFloat(),
                if (nightTheme) 0xFF2B374D.toInt() else consoleBorder
            )
            clipToOutline = true
            isClickable = true
            setOnClickListener { focusTerminalInput() }
        }
        terminalAdapter = TerminalLineAdapter()
        listView = ListView(this).apply {
            adapter = terminalAdapter
            divider = null
            selector = ColorDrawable(Color.TRANSPARENT)
            cacheColorHint = Color.TRANSPARENT
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            clipToPadding = false
            isTextFilterEnabled = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            setOnItemClickListener { _, _, _, _ -> focusTerminalInput() }
            setOnScrollListener(object : AbsListView.OnScrollListener {
                override fun onScrollStateChanged(view: AbsListView, scrollState: Int) {}
                override fun onScroll(
                    view: AbsListView,
                    firstVisibleItem: Int,
                    visibleItemCount: Int,
                    totalItemCount: Int
                ) {
                    if (!::backToBottomButton.isInitialized) return
                    val atBottom = firstVisibleItem + visibleItemCount >= totalItemCount - 1
                    backToBottomButton.visibility =
                        if (!atBottom && totalItemCount > visibleItemCount) View.VISIBLE else View.GONE
                }
            })
        }
        consoleContainer.addView(listView)

        backToBottomButton = TextView(this).apply {
            text = getString(R.string.menu_scroll_bottom)
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = rounded(accent, dp(16).toFloat())
            elevation = dp(4).toFloat()
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.END or Gravity.BOTTOM
            ).apply {
                setMargins(dp(8), dp(8), dp(12), dp(12))
            }
            setOnClickListener {
                scrollToBottom()
                visibility = View.GONE
            }
        }
        consoleContainer.addView(backToBottomButton)

        // Centered QR Connect prompt shown whenever PC Bridge is not yet paired.
        qrConnectCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(24), dp(24), dp(24))
            visibility = View.GONE
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
                Gravity.CENTER
            )
            val msg = TextView(this@TerminalActivity).apply {
                text = "Terminal not connected"
                setTextColor(textColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = ShellFonts.bold(this@TerminalActivity)
                gravity = Gravity.CENTER
            }
            val sub = TextView(this@TerminalActivity).apply {
                text = "Scan the PC Bridge QR code on your computer to pair for the first time."
                setTextColor(mutedColor)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = ShellFonts.regular(this@TerminalActivity)
                gravity = Gravity.CENTER
                setPadding(0, dp(6), 0, dp(18))
            }
            val scanBtn = TextView(this@TerminalActivity).apply {
                text = "Scan QR to connect"
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = ShellFonts.medium(this@TerminalActivity)
                gravity = Gravity.CENTER
                setPadding(dp(24), dp(12), dp(24), dp(12))
                background = rounded(accent, dp(22).toFloat())
                isClickable = true
                isFocusable = true
                setOnClickListener { startTerminalQrFlow() }
            }
            addView(msg)
            addView(sub)
            addView(scanBtn)
        }
        consoleContainer.addView(qrConnectCard)
        content.addView(consoleContainer)

        // Compact shortcut + History + quick-commands strip (only Tab, ESC, History + common commands).
        val shortcutScroll = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isHorizontalScrollBarEnabled = false
            setPadding(dp(10), 0, dp(10), dp(4))
        }
        val shortcutRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        shortcutRow.addView(makeActionButton("Tab", secondaryBg, textColor, minWidthDp = 48) { enqueueInput("\t") })
        shortcutRow.addView(makeActionButton("ESC", secondaryBg, textColor, minWidthDp = 48) { enqueueInput("\u001b") })
        shortcutRow.addView(makeActionButton("History", accent, Color.WHITE, minWidthDp = 64) { showCommandHistoryDialog() })

        val quickCommands = listOf("git status", "ls", "cd ..", "pwd", "clear", "git diff")
        for (cmd in quickCommands) {
            shortcutRow.addView(makeActionButton(cmd, panelColor, textColor) {
                if (cmd == "clear") {
                    ansiBuffer.clear()
                    terminalAdapter.notifyDataSetChanged()
                    backToBottomButton.visibility = View.GONE
                    enqueueInput("clear\r\n", displayCmd = "clear")
                } else {
                    recordCommandHistory(cmd)
                    if (shouldLocalEcho()) appendLocalEcho(cmd + "\n")
                    enqueueInput(cmd + "\r\n", displayCmd = cmd)
                }
            })
        }
        shortcutScroll.addView(shortcutRow)
        content.addView(shortcutScroll)

        // Direct seamless input bar (phone keyboard Enter submits; long-press drag moves cursor).
        val inputRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(2), dp(12), dp(10))
        }
        inputView = EditText(this).apply {
            hint = "Tap terminal or type command… (hold & drag to move cursor)"
            setHintTextColor(mutedColor)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = ShellFonts.regular(this@TerminalActivity)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_ACTION_SEND
            maxLines = 2
            isSingleLine = true
            background = rounded(panelColor, dp(22).toFloat(), if (nightTheme) 0xFF2B374D.toInt() else consoleBorder)
            setPadding(dp(16), dp(11), dp(16), dp(11))
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnEditorActionListener { _, actionId, event ->
                if (actionId == EditorInfo.IME_ACTION_SEND ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    (event != null && event.keyCode == android.view.KeyEvent.KEYCODE_ENTER &&
                        event.action == android.view.KeyEvent.ACTION_DOWN)
                ) {
                    sendFromInput()
                    true
                } else {
                    false
                }
            }
        }
        attachLongPressCursorDrag(inputView)
        sendButton = TextView(this).apply { visibility = View.GONE }
        inputRow.addView(inputView)
        content.addView(inputRow)
    }

    private fun updateQrCardVisibility() {
        if (::qrConnectCard.isInitialized) {
            qrConnectCard.visibility = if (configured) View.GONE else View.VISIBLE
        }
    }

    private fun startTerminalQrFlow() {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            launchTerminalQrScanner()
        } else {
            camPermLauncher.launch(Manifest.permission.CAMERA)
        }
    }

    private fun launchTerminalQrScanner() {
        qrScanLauncher.launch(
            QrScannerActivity.createIntent(
                context = this,
                title = "Connect Terminal",
                prompt = "Scan the PC Bridge QR code on your computer"
            )
        )
    }

    private fun handleTerminalQrScan(raw: String) {
        val pair = BridgePairParser.parse(raw)
        if (!pair.url.isNullOrBlank() && !pair.pairCode.isNullOrBlank()) {
            pairBridgeAndConnect(pair.url, pair.pairCode)
            return
        }
        val uri = try { Uri.parse(raw) } catch (_: Exception) { null }
        val qBridge = uri?.getQueryParameter("bridge")?.trim().orEmpty()
        val qPair = uri?.getQueryParameter("pair")?.trim().orEmpty()
        if (qBridge.isNotEmpty() && qPair.isNotEmpty()) {
            pairBridgeAndConnect(qBridge, qPair)
            return
        }
        Toast.makeText(this, "Please scan the PC Bridge pairing QR code", Toast.LENGTH_LONG).show()
    }

    private fun pairBridgeAndConnect(baseUrl: String, pairCode: String) {
        statusText.setTextColor(mutedColor)
        statusText.text = "Pairing PC Bridge…"
        val app = applicationContext
        val allowPrivate = AppPrefs.isAllowPrivateHttp(this)
        ioExecutor.execute {
            try {
                val res = BridgeClient.exchangePairCode(
                    baseUrl,
                    pairCode,
                    AppPrefs.deviceId(app),
                    android.os.Build.MODEL.orEmpty(),
                    allowPrivate
                )
                val token = res.optString("token", "").trim()
                if (token.isEmpty()) throw BridgeException("invalid_response", "missing token")
                val normalized = BridgeClient.normalizeBaseUrl(baseUrl, allowPrivate)
                AppPrefs.get(app).edit()
                    .putString(AppPrefs.KEY_BRIDGE_URL, normalized)
                    .putBoolean(AppPrefs.KEY_ALLOW_PRIVATE_HTTP, true)
                    .apply()
                AppPrefs.saveBridgeToken(app, token)
                FcmConfig.requestToken(app) { fcm ->
                    if (!fcm.isNullOrBlank()) {
                        FcmConfig.syncTokenIfBridgeConfigured(app, fcm)
                    }
                }
                mainHandler.post {
                    if (!destroyed) {
                        configured = true
                        updateQrCardVisibility()
                        Toast.makeText(this@TerminalActivity, "PC Bridge paired!", Toast.LENGTH_SHORT).show()
                        attachExistingOrCreate()
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    if (!destroyed) {
                        statusText.setTextColor(stopRed)
                        statusText.text = "Bridge pairing failed"
                        Toast.makeText(this@TerminalActivity, "Pairing failed: ${e.message}", Toast.LENGTH_LONG).show()
                    }
                }
            }
        }
    }

    private fun focusTerminalInput() {
        inputView.isEnabled = true
        inputView.requestFocus()
        val imm = getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
        imm?.showSoftInput(inputView, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
    }

    private fun attachLongPressCursorDrag(edit: EditText) {
        var draggingCursor = false
        var downX = 0f
        var startSel = 0
        var holdRunnable: Runnable? = null
        edit.setOnTouchListener { _, ev ->
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    draggingCursor = false
                    downX = ev.x
                    startSel = edit.selectionStart.coerceAtLeast(0)
                    val r = Runnable {
                        draggingCursor = true
                        startSel = edit.selectionStart.coerceAtLeast(0)
                        edit.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                    holdRunnable = r
                    edit.postDelayed(r, 260L)
                    false
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (draggingCursor) {
                        val dx = ev.x - downX
                        val charStep = dp(10).coerceAtLeast(8).toFloat()
                        val deltaChars = (dx / charStep).toInt()
                        val target = (startSel + deltaChars).coerceIn(0, edit.text?.length ?: 0)
                        edit.setSelection(target)
                        true
                    } else {
                        if (kotlin.math.abs(ev.x - downX) > dp(12)) {
                            holdRunnable?.let { edit.removeCallbacks(it) }
                            holdRunnable = null
                        }
                        false
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    holdRunnable?.let { edit.removeCallbacks(it) }
                    holdRunnable = null
                    val wasDrag = draggingCursor
                    draggingCursor = false
                    wasDrag
                }
                else -> false
            }
        }
    }

    private fun loadCommandHistory(): MutableList<String> {
        val raw = AppPrefs.get(this).getString("terminal_cmd_history_v1", "").orEmpty()
        if (raw.isBlank()) return ArrayList()
        return try {
            val arr = org.json.JSONArray(raw)
            val list = ArrayList<String>(arr.length())
            for (i in 0 until arr.length()) {
                val s = arr.optString(i, "").trim()
                if (s.isNotEmpty()) list.add(s)
            }
            list
        } catch (_: Exception) {
            ArrayList()
        }
    }

    private fun recordCommandHistory(cmd: String) {
        val clean = cmd.trim()
        if (clean.isEmpty()) return
        val list = loadCommandHistory()
        list.removeAll { it == clean }
        list.add(0, clean)
        while (list.size > 40) list.removeAt(list.lastIndex)
        val arr = org.json.JSONArray()
        list.forEach { arr.put(it) }
        AppPrefs.get(this).edit().putString("terminal_cmd_history_v1", arr.toString()).apply()
    }

    private fun showCommandHistoryDialog() {
        val list = loadCommandHistory()
        val palette = ShellPalette.of(nightTheme)
        if (list.isEmpty()) {
            ShellDialog.showConfirm(
                context = this,
                palette = palette,
                title = "Command history",
                message = "No commands run yet. Commands you run will appear here for quick reuse.",
                positiveLabel = "OK",
                negativeLabel = null
            )
            return
        }
        ShellDialog.showList(
            context = this,
            palette = palette,
            title = "Command history",
            items = list.toTypedArray()
        ) { idx ->
            val picked = list[idx]
            inputView.setText(picked)
            inputView.setSelection(picked.length)
            focusTerminalInput()
        }
    }

    private inner class TerminalLineAdapter : BaseAdapter() {
        override fun getCount(): Int = ansiBuffer.lineCount()
        override fun getItem(position: Int): Any = ansiBuffer.getLine(position)
        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val tv = convertView as? TextView ?: TextView(this@TerminalActivity).apply {
                setTextColor(if (nightTheme) 0xFFE6EDF7.toInt() else consoleFg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = ShellFonts.regular(this@TerminalActivity)
                setLineSpacing(dp(2).toFloat(), 1.15f)
                setPadding(dp(2), dp(2), dp(2), dp(2))
                setTextIsSelectable(false)
            }
            tv.text = ansiBuffer.getLine(position)
            return tv
        }
    }

    private fun makeActionButton(
        label: String,
        background: Int,
        foreground: Int,
        minWidthDp: Int = 0,
        onClick: () -> Unit
    ): TextView = TextView(this).apply {
        text = label
        setTextColor(foreground)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = ShellFonts.medium(this@TerminalActivity)
        gravity = Gravity.CENTER
        setPadding(dp(12), dp(6), dp(12), dp(6))
        minHeight = dp(40)
        if (minWidthDp > 0) minWidth = dp(minWidthDp)
        this.background = rounded(background, dp(14).toFloat())
        isClickable = true
        isFocusable = true
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply {
            marginStart = dp(4)
            marginEnd = dp(4)
        }
        setOnClickListener { onClick() }
    }

    private fun setInputEnabled(enabled: Boolean) {
        inputView.isEnabled = true
        sendButton.isEnabled = enabled
    }

    private fun appendOutput(chunk: String) {
        if (chunk.isEmpty()) return
        lastOutputTail = (lastOutputTail + chunk).takeLast(80)
        val atBottom = !listView.canScrollVertically(1)
        val changed = ansiBuffer.append(chunk)
        if (!changed) return
        terminalAdapter.notifyDataSetChanged()
        if (atBottom) {
            scrollToBottom()
        } else {
            backToBottomButton.visibility = View.VISIBLE
        }
    }

    private fun appendLocalEcho(text: String) {
        if (text.isEmpty()) return
        val atBottom = !listView.canScrollVertically(1)
        if (ansiBuffer.append(text)) {
            terminalAdapter.notifyDataSetChanged()
            if (atBottom) scrollToBottom() else backToBottomButton.visibility = View.VISIBLE
        }
    }

    private fun appendSystemLine(text: String) {
        if (text.isEmpty()) return
        ansiBuffer.append(text + "\r\n")
        terminalAdapter.notifyDataSetChanged()
        scrollToBottom()
    }

    private fun scrollToBottom() {
        val count = terminalAdapter.count
        if (count > 0) {
            listView.post { listView.setSelection(count - 1) }
        }
    }

    private fun shouldLocalEcho(): Boolean {
        if (AppPrefs.isTerminalLocalEcho(this)) return true
        if (ptyEcho == false) {
            val tail = lastOutputTail.lowercase()
            if (tail.contains("password") || tail.contains("密码")) return false
            return true
        }
        return false
    }

    // ---- Session lifecycle --------------------------------------------------

    private fun attachExistingOrCreate() {
        statusText.setTextColor(mutedColor)
        statusText.text = "Connecting to PC terminal…"
        val app = applicationContext
        ioExecutor.execute {
            try {
                val list = BridgeClient.terminalList(app)
                val sessions = list.optJSONArray("sessions")
                if (sessions != null && sessions.length() > 0) {
                    val last = sessions.optJSONObject(sessions.length() - 1)
                    val existingId = last?.optString("session_id", "").orEmpty()
                    if (last != null && existingId.isNotEmpty()) {
                        val echoValue = if (last.has("pty_echo")) last.optBoolean("pty_echo", false) else null
                        mainHandler.post {
                            if (!destroyed) {
                                ptyEcho = echoValue
                                attachSession(existingId)
                            }
                        }
                        return@execute
                    }
                }
                val created = BridgeClient.terminalNew(app)
                val id = created.optString("session_id", "").trim()
                if (id.isEmpty()) throw BridgeException("invalid", "missing session id")
                val echoValue = if (created.has("pty_echo")) created.optBoolean("pty_echo", false) else null
                mainHandler.post {
                    if (!destroyed) {
                        ptyEcho = echoValue
                        attachSession(id)
                    }
                }
            } catch (e: BridgeException) {
                mainHandler.post { if (!destroyed) showConnectError(e) }
            } catch (e: Exception) {
                Log.w(TAG, "Attach/create terminal failed: ${e.javaClass.simpleName}")
                mainHandler.post { if (!destroyed) showConnectError(BridgeException("offline", "failed")) }
            }
        }
    }

    private fun createNewSession() {
        if (!configured) return
        statusText.setTextColor(mutedColor)
        statusText.text = "Creating new session…"
        val app = applicationContext
        ioExecutor.execute {
            try {
                val created = BridgeClient.terminalNew(app)
                val id = created.optString("session_id", "").trim()
                if (id.isEmpty()) throw BridgeException("invalid", "missing session id")
                val echoValue = if (created.has("pty_echo")) created.optBoolean("pty_echo", false) else null
                mainHandler.post {
                    if (!destroyed) {
                        ptyEcho = echoValue
                        attachSession(id)
                    }
                }
            } catch (e: BridgeException) {
                mainHandler.post { if (!destroyed) showConnectError(e) }
            } catch (e: Exception) {
                mainHandler.post { if (!destroyed) showConnectError(BridgeException("offline", "failed")) }
            }
        }
    }

    private data class SessionItem(
        val id: String,
        val shell: String,
        val cwd: String,
        val running: Boolean,
        val ptyEcho: Boolean?
    )

    private fun showSessionSwitcher() {
        if (!configured) return
        val app = applicationContext
        ioExecutor.execute {
            try {
                val list = BridgeClient.terminalList(app)
                val arr = list.optJSONArray("sessions")
                val items = ArrayList<SessionItem>()
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val obj = arr.optJSONObject(i) ?: continue
                        val id = obj.optString("session_id", "").trim()
                        if (id.isEmpty()) continue
                        items.add(
                            SessionItem(
                                id = id,
                                shell = obj.optString("shell", ""),
                                cwd = obj.optString("cwd", ""),
                                running = obj.optBoolean("running", true),
                                ptyEcho = if (obj.has("pty_echo")) obj.optBoolean("pty_echo", false) else null
                            )
                        )
                    }
                }
                mainHandler.post {
                    if (destroyed) return@post
                    showSessionDialog(items)
                }
            } catch (e: BridgeException) {
                mainHandler.post { if (!destroyed) showConnectError(e) }
            } catch (e: Exception) {
                mainHandler.post {
                    if (!destroyed) showConnectError(BridgeException("offline", e.javaClass.simpleName))
                }
            }
        }
    }

    private fun showSessionDialog(items: List<SessionItem>) {
        val palette = ShellPalette.of(true)
        if (items.isEmpty()) {
            ShellDialog.showConfirm(
                context = this,
                palette = palette,
                title = "Switch terminal session",
                message = "No active terminal sessions.",
                positiveLabel = "New session",
                negativeLabel = "Cancel"
            ) {
                createNewSession()
            }
        } else {
            val labels = items.map { item ->
                val cwdShort = shortCwd(item.cwd)
                val shell = item.shell.ifBlank { "?" }
                val status = if (item.running) "" else " · ended"
                "${item.id.take(8)} · $shell · $cwdShort$status${if (item.id == sessionId) " · current" else ""}"
            }.toTypedArray()
            val dlg = ShellDialog.showList(
                context = this,
                palette = palette,
                title = "Switch terminal session",
                items = labels
            ) { which ->
                val item = items[which]
                ptyEcho = item.ptyEcho
                attachSession(item.id)
            }
            dlg.show()
        }
    }

    private fun shortCwd(cwd: String): String {
        val normalized = cwd.replace('\\', '/')
        val last = normalized.split('/').filter { it.isNotEmpty() }.lastOrNull() ?: normalized
        return if (last.length > 28) "…" + last.takeLast(27) else last.ifBlank { "~" }
    }

    private fun attachSession(id: String) {
        stopSse()
        stopPolling()
        sessionId = id
        nextOffset = 0L
        consecutiveErrors = 0
        sseFailures = 0
        lastRunning = true
        lastOutputTail = ""
        pollInFlight.set(false)
        ansiBuffer.clear()
        terminalAdapter.notifyDataSetChanged()
        backToBottomButton.visibility = View.GONE
        setInputEnabled(true)
        statusText.setTextColor(mutedColor)
        statusText.text = getString(R.string.terminal_connected) + " · " + id.take(8)
        sessionButton.text = "Session " + id.take(8)
        if (started) startStreaming()
    }

    private fun closeCurrentSession() {
        val id = sessionId
        stopSse()
        stopPolling()
        if (id == null) {
            finish()
            return
        }
        sessionId = null
        val app = applicationContext
        ioExecutor.execute {
            try {
                BridgeClient.terminalClose(app, id)
            } catch (e: Exception) {
                Log.d(TAG, "Close terminal failed: ${e.javaClass.simpleName}")
            }
            mainHandler.post { if (!destroyed) finish() }
        }
    }

    private fun showConnectError(e: BridgeException) {
        val message = when (e.code) {
            "not_configured" -> getString(R.string.terminal_not_configured)
            "unauthorized" -> "Invalid or expired bridge token. Update it in Settings > Connection."
            "invalid_url", "insecure_url" -> getString(R.string.bridge_invalid_url)
            "invalid" -> getString(R.string.terminal_not_configured)
            else -> getString(R.string.terminal_offline)
        }
        statusText.setTextColor(0xFFFF6B6B.toInt())
        statusText.text = message
        if (sessionId == null) {
            appendSystemLine(message)
            setInputEnabled(false)
        }
    }

    // ---- SSE streaming ------------------------------------------------------

    private fun stopSse() {
        sseGeneration++
        reconnectRunnable?.let { mainHandler.removeCallbacks(it) }
        reconnectRunnable = null
        val close = sseClose
        sseClose = null
        if (close != null) {
            try { close.close() } catch (e: Exception) { /* noop */ }
        }
    }

    private fun startStreaming() {
        val id = sessionId ?: return
        if (!configured || !started || destroyed) return
        stopPolling()
        stopSse()
        if (!useSse) {
            startPolling()
            return
        }
        val gen = sseGeneration
        val since = nextOffset
        val app = applicationContext
        ioExecutor.execute {
            try {
                val close = BridgeClient.openTerminalStream(
                    app,
                    id,
                    since,
                    onEvent = { type, data ->
                        mainHandler.post {
                            if (destroyed || !started || sessionId != id || sseGeneration != gen) return@post
                            handleSseEvent(type, data)
                        }
                    },
                    onError = { e ->
                        mainHandler.post {
                            if (destroyed || !started || sessionId != id || sseGeneration != gen) return@post
                            handleSseError(e)
                        }
                    }
                )
                mainHandler.post {
                    if (destroyed || !started || sessionId != id || sseGeneration != gen) {
                        try { close.close() } catch (e: Exception) { /* noop */ }
                    } else {
                        sseClose = close
                    }
                }
            } catch (e: BridgeException) {
                mainHandler.post {
                    if (!destroyed && started && sessionId == id && sseGeneration == gen) {
                        handleSseError(e)
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    if (!destroyed && started && sessionId == id && sseGeneration == gen) {
                        handleSseError(BridgeException("offline", e.javaClass.simpleName))
                    }
                }
            }
        }
    }

    private fun handleSseEvent(type: String, data: JSONObject) {
        when (type) {
            "chunk" -> {
                sseFailures = 0
                consecutiveErrors = 0
                val output = data.optString("output", "")
                if (output.isNotEmpty()) appendOutput(output)
                val next = data.optLong("next", nextOffset)
                if (next >= nextOffset) nextOffset = next
                lastRunning = data.optBoolean("running", true)
                updateConnectedStatus(lastRunning)
            }
            "exit" -> {
                sseFailures = 0
                consecutiveErrors = 0
                val next = data.optLong("next", nextOffset)
                if (next >= nextOffset) nextOffset = next
                lastRunning = false
                updateConnectedStatus(false)
                stopSse()
            }
            "ping" -> {
                sseFailures = 0
                consecutiveErrors = 0
                updateConnectedStatus(lastRunning)
            }
        }
    }

    private fun handleSseError(e: BridgeException) {
        stopSse()
        if (e.code == "unsupported") {
            useSse = false
            sseFailures = 0
            Log.i(TAG, "SSE unsupported by PC bridge -> fallback to polling")
            startPolling()
            return
        }
        sseFailures++
        consecutiveErrors++
        statusText.setTextColor(if (e.code == "unauthorized") 0xFFFF6B6B.toInt() else 0xFFFFB020.toInt())
        statusText.text = when (e.code) {
            "unauthorized" -> "Invalid bridge token. Update it in Settings > Connection. (reconnecting…)"
            "not_configured", "insecure_url" -> getString(R.string.bridge_invalid_url)
            else -> getString(R.string.terminal_offline) + " (reconnecting…)"
        }
        if (sseFailures >= MAX_SSE_FAILURES) {
            useSse = false
            sseFailures = 0
            Log.i(TAG, "SSE failed $MAX_SSE_FAILURES times -> fallback to polling")
            startPolling()
            return
        }
        val id = sessionId ?: return
        val delay = when {
            e.code == "busy" -> 2000L
            sseFailures <= 1 -> 1000L
            sseFailures == 2 -> 2000L
            else -> 4000L
        }
        val runnable = Runnable {
            reconnectRunnable = null
            if (!destroyed && started && sessionId == id && useSse) startStreaming()
        }
        reconnectRunnable = runnable
        mainHandler.postDelayed(runnable, delay.coerceAtMost(10_000L))
    }

    private fun updateConnectedStatus(running: Boolean) {
        val id = sessionId ?: return
        statusText.setTextColor(mutedColor)
        statusText.text = getString(R.string.terminal_connected) + " · " + id.take(8) +
            (if (running) "" else " · ended")
    }

    // ---- Polling fallback ---------------------------------------------------

    private fun startPolling() {
        mainHandler.removeCallbacks(pollRunnable)
        if (!useSse) mainHandler.post(pollRunnable)
    }

    private fun stopPolling() {
        mainHandler.removeCallbacks(pollRunnable)
    }

    private fun pollOnce() {
        val id = sessionId ?: return
        if (!pollInFlight.compareAndSet(false, true)) return
        val since = nextOffset
        val app = applicationContext
        ioExecutor.execute {
            try {
                val obj = BridgeClient.terminalOutput(app, id, since)
                mainHandler.post {
                    pollInFlight.set(false)
                    if (destroyed || sessionId != id) return@post
                    val wasError = consecutiveErrors > 0
                    consecutiveErrors = 0
                    val chunk = obj.optString("output", "")
                    if (chunk.isNotEmpty()) appendOutput(chunk)
                    val next = obj.optLong("next", since)
                    if (next >= since) nextOffset = next
                    val running = obj.optBoolean("running", true)
                    lastRunning = running
                    if (wasError || running) updateConnectedStatus(running)
                }
            } catch (e: BridgeException) {
                mainHandler.post {
                    pollInFlight.set(false)
                    if (destroyed || sessionId != id) return@post
                    consecutiveErrors++
                    statusText.setTextColor(if (e.code == "unauthorized") 0xFFFF6B6B.toInt() else 0xFFFFB020.toInt())
                    statusText.text = when (e.code) {
                        "unauthorized" -> "Invalid bridge token. Update it in Settings > Connection. (reconnecting…)"
                        "not_configured" -> getString(R.string.terminal_not_configured)
                        else -> getString(R.string.terminal_offline) + " (reconnecting…)"
                    }
                }
            } catch (e: Exception) {
                mainHandler.post {
                    pollInFlight.set(false)
                    if (destroyed || sessionId != id) return@post
                    consecutiveErrors++
                    statusText.setTextColor(0xFFFFB020.toInt())
                    statusText.text = getString(R.string.terminal_offline) + " (reconnecting…)"
                }
            }
        }
    }

    // ---- Input queue --------------------------------------------------------

    private fun sendFromInput() {
        val text = inputView.text?.toString().orEmpty()
        if (text.isEmpty()) return
        if (!BridgeClient.isConfigured(this)) {
            Toast.makeText(this, "PC Bridge not paired yet (Settings -> Connection)", Toast.LENGTH_SHORT).show()
            return
        }
        if (sessionId == null) {
            attachExistingOrCreate()
            Toast.makeText(this, "Connecting to PC terminal…", Toast.LENGTH_SHORT).show()
            return
        }
        recordCommandHistory(text)
        inputView.setText("")
        if (shouldLocalEcho()) appendLocalEcho(text + "\n")
        enqueueInput(text + "\r\n", displayCmd = text)
    }

    private fun enqueueInput(rawData: String, displayCmd: String? = null) {
        val id = sessionId ?: return
        if (!configured) return
        if (pendingInputs.get() >= MAX_PENDING_INPUTS) {
            statusText.setTextColor(0xFFFFB020.toInt())
            statusText.text = "Send queue is full. Please try again shortly."
            return
        }
        pendingInputs.incrementAndGet()
        val app = applicationContext
        try {
            inputExecutor.execute {
                try {
                    BridgeClient.terminalInput(app, id, rawData)
                    mainHandler.post { pendingInputs.decrementAndGet() }
                } catch (e: BridgeException) {
                    mainHandler.post {
                        pendingInputs.decrementAndGet()
                        if (!destroyed) handleInputFailure(id, e, displayCmd)
                    }
                } catch (e: Exception) {
                    mainHandler.post {
                        pendingInputs.decrementAndGet()
                        if (!destroyed) {
                            handleInputFailure(id, BridgeException("offline", e.javaClass.simpleName), displayCmd)
                        }
                    }
                }
            }
        } catch (e: RejectedExecutionException) {
            pendingInputs.decrementAndGet()
            if (!destroyed) handleInputFailure(id, BridgeException("busy", "executor rejected"), displayCmd)
        }
    }

    private fun handleInputFailure(targetId: String, e: BridgeException, displayCmd: String?) {
        showConnectError(e)
        if (!displayCmd.isNullOrEmpty() && sessionId == targetId && inputView.text.isNullOrEmpty()) {
            inputView.setText(displayCmd)
            inputView.setSelection(displayCmd.length)
        }
    }

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun rounded(fill: Int, radiusPx: Float, strokeColor: Int? = null): GradientDrawable =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radiusPx
            if (strokeColor != null) {
                setStroke(dp(1), strokeColor)
            }
        }

    private companion object {
        const val TAG = "TerminalActivity"
        const val MAX_LINES = 2000
        const val MAX_LINE_CHARS = 4096
        const val MAX_PENDING_INPUTS = 32
        const val MAX_SSE_FAILURES = 3
    }
}
