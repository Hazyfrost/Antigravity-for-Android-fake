package com.antigravity.remoteapp

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

/**
 * Native Data & Storage subpage inside Settings (Profile-style grouped white cards):
 *  - Local storage breakdown, file browser, and safe temporary cache clear
 *  - Auto-download toggle, file type multi-select, and network condition picker
 *  - Auto-cleanup retention policy (default 7 days; manual + auto only touch app files)
 *  - Manual one-click cleanup of app-downloaded files by time range
 *    (last hour / older than 1 day / 1 week / 1 month) in public Downloads/Antigravity
 *  - Explicit manual "Delete all text messages" (the ONLY way text message cache is deleted)
 */
class DataStorageSettingsView(context: Context) : ShellSubPageView(context, "Data & Storage") {

    private val appContext = context.applicationContext

    private val usageRow = ShellRowView(context, palette, R.drawable.ic_storage, "Local storage used", "Calculating...", showChevron = false)
    private val browseFilesRow = ShellRowView(context, palette, R.drawable.ic_diagnostics, "Browse local files", "Inspect cached logs, previews, downloads, and snapshots", showChevron = true)
    private val clearCacheRow = ShellRowView(context, palette, R.drawable.ic_refresh, "Clear cached files", "Remove temporary logs and preview images (keeps text messages & downloads)", showChevron = true)

    private val autoDlRow = ShellRowView(context, palette, R.drawable.ic_nav_automation, "Auto-download files", "Download logs and previews locally for fast viewing", showChevron = false)
    private val autoDlSwitch = Switch(context)
    private val fileTypesRow = ShellRowView(context, palette, R.drawable.ic_nav_plugins, "Auto-download file types", "", showChevron = true)
    private val networkRow = ShellRowView(context, palette, R.drawable.ic_link, "Download over", "", showChevron = true)

    private val retentionRow = ShellRowView(context, palette, R.drawable.ic_schedule, "Auto-cleanup retention", "", showChevron = true)
    private val runCleanupRow = ShellRowView(context, palette, R.drawable.ic_shield_check, "Run cleanup now", "Remove expired temp cache and app downloads older than retention window", showChevron = true)

    private val clearDownloadsRow = ShellRowView(context, palette, R.drawable.ic_folder, "Clear downloaded files", "Manual one-click cleanup in public Downloads/Antigravity by time range", showChevron = true)
    private val deleteTextRow = ShellRowView(context, palette, R.drawable.ic_diagnostics, "Delete all text messages", "Manual only · clears local conversation text cache (never auto-deleted)", showChevron = true)

    private val domDumpRow = ShellRowView(context, palette, R.drawable.ic_diagnostics, context.getString(R.string.dom_dump_title), "Saves the official page's element tree to Download/Antigravity for debugging", showChevron = true)
    /** Debug: export the official page DOM (outer page + app iframe) to Downloads. */
    var onDomDumpRequested: (() -> Unit)? = null

    private val noteView = TextView(context)
    private var lastSummary: LocalStorageManager.StorageSummary? = null

    init {
        usageRow.isClickable = false
        usageRow.isFocusable = false

        autoDlSwitch.apply {
            isClickable = false
            isFocusable = false
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER_VERTICAL
            )
        }
        autoDlRow.trailingContainer.addView(autoDlSwitch)

        browseFilesRow.setOnClickListener { showLocalFilesDialog() }
        clearCacheRow.setOnClickListener { confirmClearCache() }
        autoDlRow.setOnClickListener {
            val next = !autoDlSwitch.isChecked
            autoDlSwitch.isChecked = next
            LocalStorageManager.setAutoDownloadEnabled(appContext, next)
            refreshPreferences()
        }
        fileTypesRow.setOnClickListener { pickFileTypes() }
        networkRow.setOnClickListener { pickNetworkPolicy() }
        retentionRow.setOnClickListener { pickRetentionDays() }
        runCleanupRow.setOnClickListener {
            runIo({ LocalStorageManager.pruneExpiredCache(appContext) }) { freed ->
                val msg = if (freed > 0L) "Freed ${LocalStorageManager.formatBytes(freed)}" else "No expired files to remove"
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                refreshStorageStats()
            }
        }
        clearDownloadsRow.setOnClickListener { showDownloadCleanupRangePicker() }
        deleteTextRow.setOnClickListener { confirmDeleteAllTextMessages() }

        val storageCard = addCardSection("Local storage")
        storageCard.addView(usageRow)
        addCardDivider(storageCard)
        storageCard.addView(browseFilesRow)
        addCardDivider(storageCard)
        storageCard.addView(clearCacheRow)

        val dlCard = addCardSection("Auto-download")
        dlCard.addView(autoDlRow)
        addCardDivider(dlCard)
        dlCard.addView(fileTypesRow)
        addCardDivider(dlCard)
        dlCard.addView(networkRow)

        val cleanupCard = addCardSection("Auto-cleanup")
        cleanupCard.addView(retentionRow)
        addCardDivider(cleanupCard)
        cleanupCard.addView(runCleanupRow)

        val manualCard = addCardSection("Manual cleanup")
        manualCard.addView(clearDownloadsRow)
        addCardDivider(manualCard)
        manualCard.addView(deleteTextRow)

        domDumpRow.setOnClickListener { onDomDumpRequested?.invoke() }
        val debugCard = addCardSection("Debug")
        debugCard.addView(domDumpRow)

        noteView.apply {
            text = "Only files downloaded by this app into Download/Antigravity can be cleaned up here; other apps' or personal files are never touched. " +
                "Text messages are stored persistently and are never auto-deleted by time, cache clearing, or download cleanup — " +
                "use “Delete all text messages” to remove them manually. Credentials and pairing keys are stored securely in Android Keystore."
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(context.shellDp(24), context.shellDp(16), context.shellDp(24), context.shellDp(18))
            setLineSpacing(context.shellSp(2f), 1f)
        }
        contentContainer.addView(noteView)

        refreshPreferences()
        refreshStorageStats()
        applyPalette()
    }

    fun refreshAll() {
        refreshPreferences()
        refreshStorageStats()
    }

    private fun refreshPreferences() {
        val enabled = LocalStorageManager.isAutoDownloadEnabled(appContext)
        autoDlSwitch.isChecked = enabled
        fileTypesRow.updateSummary(LocalStorageManager.typesLabel(LocalStorageManager.autoDownloadTypes(appContext)))
        networkRow.updateSummary(LocalStorageManager.networkLabel(LocalStorageManager.autoDownloadNetwork(appContext)))
        retentionRow.updateSummary(LocalStorageManager.retentionLabel(LocalStorageManager.retentionDays(appContext)))
        fileTypesRow.alpha = if (enabled) 1f else 0.5f
        networkRow.alpha = if (enabled) 1f else 0.5f
    }

    /** Runs disk work off the UI thread (file walks / MediaStore queries can take seconds). */
    private fun <T> runIo(work: () -> T, onDone: (T) -> Unit) {
        Thread({
            val result = try { work() } catch (e: Exception) { null }
            post { if (result != null && isAttachedToWindow) onDone(result) }
        }, "storage-io").apply { isDaemon = true }.start()
    }

    private fun refreshStorageStats() {
        runIo({ LocalStorageManager.scanStorage(appContext) }) { applyStorageSummary(it) }
    }

    private fun applyStorageSummary(summary: LocalStorageManager.StorageSummary) {
        lastSummary = summary
        usageRow.updateSummary(
            "${LocalStorageManager.formatBytes(summary.totalBytes)} total · " +
                "${LocalStorageManager.formatBytes(summary.cacheBytes)} cache · " +
                "${LocalStorageManager.formatBytes(summary.downloadBytes)} downloads · " +
                "${LocalStorageManager.formatBytes(summary.textCacheBytes + summary.snapshotBytes)} text messages/snapshots " +
                "(${summary.fileCount} files)"
        )
    }

    private fun showLocalFilesDialog() {
        val summary = lastSummary ?: LocalStorageManager.scanStorage(appContext)
        if (summary.files.isEmpty()) {
            ShellDialog.showConfirm(
                context = context,
                palette = palette,
                title = "Local Antigravity files",
                message = "No cached files stored yet.\n\nBundled assets (CSS/JS patches, icons, notification chimes) and Keystore credentials are stored securely in app storage.",
                positiveLabel = "OK",
                negativeLabel = null
            )
            return
        }
        val items = summary.files.take(80).map { f ->
            "[${f.category}]\n${f.displayName}  (${LocalStorageManager.formatBytes(f.sizeBytes)} · ${LocalStorageManager.formatDate(f.lastModified)})"
        }.toTypedArray()
        ShellDialog.showList(
            context = context,
            palette = palette,
            title = "Local files (${summary.fileCount})",
            items = items,
            closeLabel = "Close"
        )
    }

    private fun confirmClearCache() {
        ShellDialog.showConfirm(
            context = context,
            palette = palette,
            title = "Clear cached files?",
            message = "Temporary logs, previews, preloaded Automations/Plugins UI cache, and cached file contents will be removed. " +
                "Text messages, offline text snapshots, files downloaded to Downloads/Antigravity, bundled UI assets, your sign-in session, and credentials will be kept.",
            positiveLabel = "Clear",
            negativeLabel = "Cancel",
            isDestructive = true
        ) {
            runIo({ LocalStorageManager.clearTemporaryCache(appContext) }) { freed ->
                Toast.makeText(context, "Cleared ${LocalStorageManager.formatBytes(freed)}", Toast.LENGTH_SHORT).show()
                refreshStorageStats()
            }
        }
    }

    private fun showDownloadCleanupRangePicker() {
        val ranges = FileDownloadManager.CleanupRange.values()
        val now = System.currentTimeMillis()
        val previews = ranges.map { FileDownloadManager.previewCleanup(appContext, it) }
        val labels = ranges.mapIndexed { idx, range ->
            val p = previews[idx]
            "${range.label}  (${p.count} files · ${LocalStorageManager.formatBytes(p.bytes)})"
        }.toTypedArray()
        ShellDialog.showSingleChoice(
            context = context,
            palette = palette,
            title = "Clear downloaded files",
            options = labels,
            selectedIndex = 1
        ) { which ->
            val range = ranges.getOrNull(which) ?: return@showSingleChoice
            val preview = previews.getOrNull(which) ?: return@showSingleChoice
            if (preview.count <= 0) {
                Toast.makeText(context, "No app-downloaded files match: ${range.label}", Toast.LENGTH_SHORT).show()
                return@showSingleChoice
            }
            ShellDialog.showConfirm(
                context = context,
                palette = palette,
                title = "Delete downloaded files?",
                message = "Delete ${preview.count} app-downloaded file(s) (${LocalStorageManager.formatBytes(preview.bytes)}) matching “${range.label}” from Download/Antigravity?\n\nOnly files downloaded by Antigravity are removed. Other files on your phone are never touched.",
                positiveLabel = "Delete",
                negativeLabel = "Cancel",
                isDestructive = true
            ) {
                val result = FileDownloadManager.cleanupByRange(appContext, range)
                val tail = if (result.failed > 0) " (${result.failed} could not be removed)" else ""
                Toast.makeText(
                    context,
                    "Deleted ${result.count} file(s) · ${LocalStorageManager.formatBytes(result.bytes)}$tail",
                    Toast.LENGTH_SHORT
                ).show()
                refreshStorageStats()
            }
        }
    }

    private fun confirmDeleteAllTextMessages() {
        ShellDialog.showConfirm(
            context = context,
            palette = palette,
            title = "Delete all text messages?",
            message = "This manually clears ALL local conversation text message caches and offline text snapshots (memory and disk), including preloaded conversation previews. " +
                "Downloaded files are not affected. This cannot be undone and is the only way text message cache is deleted.",
            positiveLabel = "Delete all",
            negativeLabel = "Cancel",
            isDestructive = true
        ) {
            val freed = LocalStorageManager.deleteAllTextMessages(appContext)
            Toast.makeText(
                context,
                "Deleted all text message cache (${LocalStorageManager.formatBytes(freed)} freed)",
                Toast.LENGTH_SHORT
            ).show()
            refreshStorageStats()
        }
    }

    private fun pickFileTypes() {
        val labels = arrayOf("Preview images", "Log snippets", "Artifacts & documents")
        val keys = arrayOf(LocalStorageManager.TYPE_IMAGES, LocalStorageManager.TYPE_LOGS, LocalStorageManager.TYPE_ARTIFACTS)
        val current = LocalStorageManager.autoDownloadTypes(appContext)
        val checked = BooleanArray(keys.size) { keys[it] in current }
        ShellDialog.showMultiChoice(
            context = context,
            palette = palette,
            title = "Auto-download file types",
            options = labels,
            checked = checked,
            positiveLabel = "Save"
        ) { result ->
            val next = LinkedHashSet<String>()
            keys.forEachIndexed { idx, key -> if (result[idx]) next.add(key) }
            LocalStorageManager.setAutoDownloadTypes(appContext, next)
            refreshPreferences()
        }
    }

    private fun pickNetworkPolicy() {
        val labels = arrayOf("Wi-Fi only", "Wi-Fi and mobile data", "Never")
        val values = arrayOf(LocalStorageManager.NET_WIFI_ONLY, LocalStorageManager.NET_ANY, LocalStorageManager.NET_OFF)
        val active = values.indexOf(LocalStorageManager.autoDownloadNetwork(appContext)).coerceAtLeast(0)
        ShellDialog.showSingleChoice(
            context = context,
            palette = palette,
            title = "Download over",
            options = labels,
            selectedIndex = active
        ) { which ->
            LocalStorageManager.setAutoDownloadNetwork(appContext, values[which])
            refreshPreferences()
        }
    }

    private fun pickRetentionDays() {
        val labels = arrayOf("1 day", "3 days", "7 days (Default)", "14 days", "30 days", "Forever (Never delete)")
        val values = intArrayOf(1, 3, 7, 14, 30, 0)
        val cur = LocalStorageManager.retentionDays(appContext)
        val active = values.indexOf(cur).coerceAtLeast(2)
        ShellDialog.showSingleChoice(
            context = context,
            palette = palette,
            title = "Auto-cleanup retention",
            options = labels,
            selectedIndex = active
        ) { which ->
            LocalStorageManager.setRetentionDays(appContext, values[which])
            refreshPreferences()
        }
    }

    override fun applyPalette() {
        super.applyPalette()
        val thumb = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, 0xFF9AA0A6.toInt()))
        val track = ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(palette.accent, if (palette.dark) 0x4DFFFFFF else 0x33000000))
        autoDlSwitch.thumbTintList = thumb
        autoDlSwitch.trackTintList = track
        listOf(
            usageRow, browseFilesRow, clearCacheRow,
            autoDlRow, fileTypesRow, networkRow,
            retentionRow, runCleanupRow,
            clearDownloadsRow, deleteTextRow
        ).forEach { it.applyPalette(palette) }
        noteView.setTextColor(palette.textSecondary)
    }
}
