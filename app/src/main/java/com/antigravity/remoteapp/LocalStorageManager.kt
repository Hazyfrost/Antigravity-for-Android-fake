package com.antigravity.remoteapp

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Manages Antigravity's on-device storage:
 *  - Auto-download preferences (enabled, file types, network policy)
 *  - Auto-cleanup retention policy (default 7 days; 0 = permanent / never delete)
 *  - Real-time local inventory, size breakdown, safe temporary-cache pruning and
 *    app-downloaded file cleanup.
 *
 * Text message caches (persistent filesDir/conversation_text_cache + offline snapshots) are
 * NEVER auto-deleted by prune/clear operations; only deleteAllTextMessages() removes them.
 */
object LocalStorageManager {

    const val KEY_AUTO_DL_ENABLED = "storage_auto_dl_enabled"
    const val KEY_AUTO_DL_TYPES = "storage_auto_dl_types"
    const val KEY_AUTO_DL_NETWORK = "storage_auto_dl_network"
    const val KEY_RETENTION_DAYS = "storage_retention_days"

    const val NET_WIFI_ONLY = "wifi_only"
    const val NET_ANY = "any"
    const val NET_OFF = "off"

    const val TYPE_IMAGES = "images"
    const val TYPE_LOGS = "logs"
    const val TYPE_ARTIFACTS = "artifacts"

    val ALL_TYPES = listOf(TYPE_IMAGES, TYPE_LOGS, TYPE_ARTIFACTS)
    val DEFAULT_TYPES = setOf(TYPE_IMAGES, TYPE_LOGS)

    data class StoredFileEntry(
        val category: String,
        val displayName: String,
        val sizeBytes: Long,
        val lastModified: Long
    )

    data class StorageSummary(
        val totalBytes: Long,
        val cacheBytes: Long,
        val snapshotBytes: Long,
        val downloadBytes: Long,
        val textCacheBytes: Long,
        val fileCount: Int,
        val files: List<StoredFileEntry>
    )

    fun isAutoDownloadEnabled(context: Context): Boolean =
        AppPrefs.get(context).getBoolean(KEY_AUTO_DL_ENABLED, true)

    fun setAutoDownloadEnabled(context: Context, enabled: Boolean) {
        AppPrefs.get(context).edit().putBoolean(KEY_AUTO_DL_ENABLED, enabled).apply()
    }

    fun autoDownloadTypes(context: Context): Set<String> {
        val saved = AppPrefs.get(context).getStringSet(KEY_AUTO_DL_TYPES, null)
        return saved?.toSet() ?: DEFAULT_TYPES
    }

    fun setAutoDownloadTypes(context: Context, types: Set<String>) {
        AppPrefs.get(context).edit().putStringSet(KEY_AUTO_DL_TYPES, types.toSet()).apply()
    }

    fun autoDownloadNetwork(context: Context): String =
        AppPrefs.get(context).getString(KEY_AUTO_DL_NETWORK, NET_WIFI_ONLY) ?: NET_WIFI_ONLY

    fun setAutoDownloadNetwork(context: Context, policy: String) {
        AppPrefs.get(context).edit().putString(KEY_AUTO_DL_NETWORK, policy).apply()
    }

    /** Returns retention days; 0 means permanent (never auto-delete). Default is 7 days. */
    fun retentionDays(context: Context): Int =
        AppPrefs.get(context).getInt(KEY_RETENTION_DAYS, 7)

    fun setRetentionDays(context: Context, days: Int) {
        AppPrefs.get(context).edit().putInt(KEY_RETENTION_DAYS, days.coerceAtLeast(0)).apply()
    }

    fun snapshotsDir(context: Context): File =
        File(context.applicationContext.filesDir, "snapshots").apply { mkdirs() }

    fun scanStorage(context: Context): StorageSummary {
        val app = context.applicationContext
        val entries = ArrayList<StoredFileEntry>()
        var cacheBytes = 0L
        var snapshotBytes = 0L
        var downloadBytes = 0L
        var textCacheBytes = 0L

        fun collectDir(dir: File?, category: String, onBytes: (Long) -> Unit, skip: (File) -> Boolean = { false }) {
            if (dir == null || !dir.exists()) return
            dir.walkTopDown().forEach { f ->
                if (f.isFile && !skip(f)) {
                    val len = f.length().coerceAtLeast(0L)
                    onBytes(len)
                    val rel = try {
                        f.relativeTo(dir).path
                    } catch (_: Exception) {
                        f.name
                    }
                    entries.add(StoredFileEntry(category, rel, len, f.lastModified()))
                }
            }
        }

        // Temporary cache (does NOT contain persistent text messages).
        collectDir(app.cacheDir, "Cache & Previews", { cacheBytes += it })
        // Persistent text message cache (manual delete only).
        collectDir(PreloadCacheStore.textCacheDir(app), "Text message cache", { textCacheBytes += it })
        // Offline text snapshots (manual delete only).
        collectDir(snapshotsDir(app), "Offline Snapshots", { snapshotBytes += it })
        val legacySnap = File(app.filesDir, "chat_snapshot.json")
        if (legacySnap.isFile) {
            val len = legacySnap.length().coerceAtLeast(0L)
            snapshotBytes += len
            entries.add(StoredFileEntry("Offline Snapshots", legacySnap.name, len, legacySnap.lastModified()))
        }
        // App-downloaded files in public Downloads/Antigravity.
        try {
            for (d in FileDownloadManager.listDownloads(app)) {
                downloadBytes += d.sizeBytes
                entries.add(
                    StoredFileEntry(
                        "Downloaded files",
                        d.locationLabel,
                        d.sizeBytes,
                        d.downloadedAt
                    )
                )
            }
        } catch (_: Exception) {
        }

        val sorted = entries.sortedByDescending { it.sizeBytes }
        return StorageSummary(
            totalBytes = cacheBytes + snapshotBytes + downloadBytes + textCacheBytes,
            cacheBytes = cacheBytes,
            snapshotBytes = snapshotBytes,
            downloadBytes = downloadBytes,
            textCacheBytes = textCacheBytes,
            fileCount = sorted.size,
            files = sorted
        )
    }

    /**
     * Automatic cleanup: deletes expired temporary cache files in cacheDir older than
     * retentionDays AND app-downloaded files under Downloads/Antigravity older than
     * retentionDays (default 7 days). Never touches text message cache or offline snapshots.
     */
    /**
     * Chromium/WebView keeps its live HTTP cache, code cache and GPU cache under cacheDir
     * (cacheDir/WebView, org.chromium.*). Deleting those under a running WebView corrupts its
     * cache index, so app-level cleanup never walks into them.
     */
    private fun isWebViewOwned(root: java.io.File, f: java.io.File): Boolean {
        val rel = f.absolutePath.removePrefix(root.absolutePath).trimStart('/', '\\')
        val top = rel.substringBefore('/').substringBefore('\\')
        return top.equals("WebView", ignoreCase = true) ||
            top.startsWith("org.chromium", ignoreCase = true) ||
            top.equals("Default", ignoreCase = true)
    }

    fun pruneExpiredCache(context: Context): Long {
        val days = retentionDays(context)
        if (days <= 0) return 0L
        val cutoff = System.currentTimeMillis() - days * 24L * 60L * 60L * 1000L
        val app = context.applicationContext
        var freed = 0L
        val cacheDir = app.cacheDir
        cacheDir?.walkTopDown()?.onEnter { d -> d == cacheDir || !isWebViewOwned(cacheDir, d) }?.forEach { f ->
            if (f.isFile && f.lastModified() in 1 until cutoff) {
                val len = f.length().coerceAtLeast(0L)
                if (f.delete()) freed += len
            }
        }
        // Only files downloaded by this app into its own public Downloads/Antigravity folder.
        freed += FileDownloadManager.autoPruneOlderThanDays(app, days)
        return freed
    }

    /**
     * Clears temporary cache files in cacheDir. Keeps auth credentials, persistent text message
     * cache, offline text snapshots, and public Downloads/Antigravity downloads untouched.
     */
    fun clearTemporaryCache(context: Context): Long {
        val app = context.applicationContext
        var freed = 0L
        val root = app.cacheDir
        root?.walkBottomUp()?.onEnter { d -> d == root || !isWebViewOwned(root, d) }?.forEach { f ->
            if (f != root && !isWebViewOwned(root, f)) {
                val len = if (f.isFile) f.length().coerceAtLeast(0L) else 0L
                if (f.delete()) freed += len
            }
        }
        PreloadCacheStore.clearMemory()
        return freed
    }

    /**
     * Explicit manual action from Data & Storage ONLY: deletes every local text message cache
     * (memory + persistent disk) and offline text snapshots. Returns freed bytes.
     */
    fun deleteAllTextMessages(context: Context): Long {
        val app = context.applicationContext
        var freed = 0L
        fun sizeOf(dir: File) {
            try {
                dir.walkTopDown().forEach { if (it.isFile) freed += it.length().coerceAtLeast(0L) }
            } catch (_: Exception) {
            }
        }
        sizeOf(PreloadCacheStore.textCacheDir(app))
        sizeOf(snapshotsDir(app))
        val legacySnap = File(app.filesDir, "chat_snapshot.json")
        if (legacySnap.isFile) freed += legacySnap.length().coerceAtLeast(0L)
        PreloadCacheStore.deleteAllTextCache(app)
        ChatSnapshotStore.clearAll(app)
        return freed
    }

    fun formatBytes(bytes: Long): String {
        val b = bytes.coerceAtLeast(0L)
        return when {
            b < 1024L -> "$b B"
            b < 1024L * 1024L -> String.format(Locale.US, "%.1f KB", b / 1024.0)
            b < 1024L * 1024L * 1024L -> String.format(Locale.US, "%.2f MB", b / (1024.0 * 1024.0))
            else -> String.format(Locale.US, "%.2f GB", b / (1024.0 * 1024.0 * 1024.0))
        }
    }

    fun formatDate(ts: Long): String {
        if (ts <= 0L) return ""
        return SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(ts))
    }

    fun retentionLabel(days: Int): String = when (days) {
        0 -> "Forever (Never delete)"
        1 -> "1 day"
        7 -> "7 days (Default)"
        else -> "$days days"
    }

    fun networkLabel(policy: String): String = when (policy) {
        NET_ANY -> "Wi-Fi and mobile data"
        NET_OFF -> "Never"
        else -> "Wi-Fi only"
    }

    fun typesLabel(types: Set<String>): String {
        if (types.isEmpty()) return "None"
        val names = ArrayList<String>()
        if (TYPE_IMAGES in types) names.add("Images")
        if (TYPE_LOGS in types) names.add("Logs")
        if (TYPE_ARTIFACTS in types) names.add("Artifacts")
        return names.joinToString(", ")
    }
}
