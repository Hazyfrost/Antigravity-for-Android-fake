package com.antigravity.remoteapp

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.AtomicFile
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * Stores app downloads in the phone's public Downloads/Antigravity folder so they are visible
 * and deletable from any file manager (no root required):
 *  - Android 10+ : MediaStore.Downloads (RELATIVE_PATH = Download/Antigravity/)
 *  - Android 8-9 : public Downloads/Antigravity directory (+ WRITE_EXTERNAL_STORAGE <= API 28)
 *
 * Every cleanup path only ever touches entries belonging to this app's folder.
 */
object FileDownloadManager {
    const val SUBFOLDER = "Antigravity"
    const val RELATIVE_FOLDER = "Download/Antigravity/"

    enum class CleanupRange(val key: String, val label: String) {
        LAST_HOUR("hour", "Within the last hour"),
        OLDER_DAY("day", "Older than 1 day"),
        OLDER_WEEK("week", "Older than 1 week"),
        OLDER_MONTH("month", "Older than 1 month")
    }

    data class DownloadEntry(
        val id: String,
        val uri: String,
        val displayName: String,
        val relativePath: String,
        val sizeBytes: Long,
        val mime: String,
        val downloadedAt: Long,
        val legacyPath: String = ""
    ) {
        val locationLabel: String
            get() = if (legacyPath.isNotEmpty()) legacyPath else "$relativePath$displayName"
    }

    data class CleanupPreview(val count: Int, val bytes: Long)

    data class CleanupResult(val count: Int, val bytes: Long, val failed: Int)

    private const val PREFS = "ag_download_registry"
    private const val KEY_REGISTRY = "entries"
    private const val HOUR_MS = 60L * 60L * 1000L
    private const val DAY_MS = 24L * HOUR_MS

    private val lock = Any()

    private val imageExtensions = setOf(
        "png", "jpg", "jpeg", "webp", "gif", "bmp", "heic", "heif", "avif"
    )

    fun isImageName(name: String): Boolean {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return ext in imageExtensions
    }

    fun guessMime(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "heic" -> "image/heic"
            "heif" -> "image/heif"
            "avif" -> "image/avif"
            "txt", "md", "markdown", "log" -> "text/plain"
            "json" -> "application/json"
            "kt", "kts", "java", "py", "js", "ts", "tsx", "jsx", "html", "css", "xml", "yaml", "yml", "sh", "ps1", "csv" -> "text/plain"
            else -> "application/octet-stream"
        }
    }

    private fun legacyRoot(): File =
        File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), SUBFOLDER)

    private fun registryFile(context: Context): File =
        File(context.applicationContext.filesDir, "download_registry.json")

    private fun readRegistryLocked(context: Context): MutableList<DownloadEntry> {
        val out = ArrayList<DownloadEntry>()
        val file = registryFile(context)
        if (!file.isFile) return out
        return try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val uri = o.optString("uri", "").trim()
                val name = o.optString("name", "").trim()
                if (uri.isEmpty() || name.isEmpty()) continue
                out.add(
                    DownloadEntry(
                        id = o.optString("id", uri),
                        uri = uri,
                        displayName = name,
                        relativePath = o.optString("relativePath", RELATIVE_FOLDER),
                        sizeBytes = o.optLong("size", 0L),
                        mime = o.optString("mime", guessMime(name)),
                        downloadedAt = o.optLong("downloadedAt", 0L),
                        legacyPath = o.optString("legacyPath", "")
                    )
                )
            }
            out
        } catch (_: Exception) {
            out
        }
    }

    private fun writeRegistryLocked(context: Context, entries: List<DownloadEntry>) {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(
                JSONObject()
                    .put("id", e.id)
                    .put("uri", e.uri)
                    .put("name", e.displayName)
                    .put("relativePath", e.relativePath)
                    .put("size", e.sizeBytes)
                    .put("mime", e.mime)
                    .put("downloadedAt", e.downloadedAt)
                    .put("legacyPath", e.legacyPath)
            )
        }
        val file = registryFile(context)
        file.parentFile?.mkdirs()
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(arr.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
        }
    }

    fun hasLegacyStoragePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        return ContextCompat.checkSelfPermission(
            context.applicationContext,
            Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun uniqueDisplayName(taken: Set<String>, requested: String): String {
        val cleaned = requested.trim().replace(Regex("[\\\\/:*?\"<>|\\r\\n]"), "_").ifEmpty { "file" }
        if (cleaned !in taken) return cleaned
        val dot = cleaned.lastIndexOf('.')
        val base = if (dot > 0) cleaned.substring(0, dot) else cleaned
        val ext = if (dot > 0) cleaned.substring(dot) else ""
        var n = 1
        while ("$base ($n)$ext" in taken && n < 9999) n++
        return "$base ($n)$ext"
    }

    /**
     * Writes bytes into public Downloads/Antigravity. Returns the saved entry, or null when
     * writing failed / legacy storage permission is missing.
     */
    fun saveToPublicDownloads(
        context: Context,
        fileName: String,
        mime: String,
        bytes: ByteArray
    ): DownloadEntry? {
        if (bytes.isEmpty()) return null
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveMediaStore(app, fileName, mime, bytes, now)
            } else {
                if (!hasLegacyStoragePermission(app)) return null
                saveLegacy(app, fileName, mime, bytes, now)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveMediaStore(
        app: Context,
        fileName: String,
        mime: String,
        bytes: ByteArray,
        now: Long
    ): DownloadEntry? {
        val resolver = app.contentResolver
        val collection = MediaStore.Downloads.EXTERNAL_CONTENT_URI
        val taken = existingMediaStoreNames(app)
        val display = uniqueDisplayName(taken, fileName)
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, display)
            put(MediaStore.Downloads.MIME_TYPE, mime)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + SUBFOLDER + "/")
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        val itemUri = resolver.insert(collection, values) ?: return null
        try {
            resolver.openOutputStream(itemUri)?.use { it.write(bytes) } ?: throw IOException("stream unavailable")
            val done = ContentValues().apply { put(MediaStore.Downloads.IS_PENDING, 0) }
            resolver.update(itemUri, done, null, null)
        } catch (e: Exception) {
            runCatching { resolver.delete(itemUri, null, null) }
            throw e
        }
        var actualName = display
        var actualSize = bytes.size.toLong()
        var relative = RELATIVE_FOLDER
        try {
            resolver.query(
                itemUri,
                arrayOf(
                    MediaStore.Downloads.DISPLAY_NAME,
                    MediaStore.Downloads.SIZE,
                    MediaStore.Downloads.RELATIVE_PATH
                ),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    actualName = c.getString(0)?.trim().takeUnless { it.isNullOrEmpty() } ?: display
                    actualSize = c.getLong(1).takeIf { it > 0 } ?: actualSize
                    relative = c.getString(2)?.trim().takeUnless { it.isNullOrEmpty() } ?: relative
                }
            }
        } catch (_: Exception) {
        }
        if (!relative.endsWith("/")) relative += "/"
        val entry = DownloadEntry(
            id = itemUri.toString(),
            uri = itemUri.toString(),
            displayName = actualName,
            relativePath = relative,
            sizeBytes = actualSize,
            mime = mime,
            downloadedAt = now
        )
        rememberEntry(app, entry)
        return entry
    }

    private fun saveLegacy(
        app: Context,
        fileName: String,
        mime: String,
        bytes: ByteArray,
        now: Long
    ): DownloadEntry {
        val dir = legacyRoot()
        if (!dir.exists()) dir.mkdirs()
        val taken = dir.listFiles()?.map { it.name }?.toSet().orEmpty()
        val display = uniqueDisplayName(taken, fileName)
        val file = File(dir, display)
        file.writeBytes(bytes)
        runCatching {
            MediaScannerConnection.scanFile(app, arrayOf(file.absolutePath), arrayOf(mime), null)
        }
        val entry = DownloadEntry(
            id = file.absolutePath,
            uri = Uri.fromFile(file).toString(),
            displayName = display,
            relativePath = RELATIVE_FOLDER,
            sizeBytes = bytes.size.toLong(),
            mime = mime,
            downloadedAt = now,
            legacyPath = file.absolutePath
        )
        rememberEntry(app, entry)
        return entry
    }

    private fun rememberEntry(context: Context, entry: DownloadEntry) {
        synchronized(lock) {
            val entries = readRegistryLocked(context)
            entries.removeAll { it.uri == entry.uri || it.id == entry.id }
            entries.add(entry)
            writeRegistryLocked(context, entries)
        }
    }

    private fun existingMediaStoreNames(app: Context): Set<String> {
        val out = HashSet<String>()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return out
        try {
            app.contentResolver.query(
                MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Downloads.DISPLAY_NAME),
                "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER/%"),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.let { out.add(it) }
                }
            }
        } catch (_: Exception) {
        }
        return out
    }

    private fun mediaStoreExists(app: Context, uri: Uri): Pair<Boolean, Long> {
        return try {
            app.contentResolver.query(uri, arrayOf(MediaStore.Downloads.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) true to c.getLong(0).coerceAtLeast(0L) else false to 0L
            } ?: (false to 0L)
        } catch (_: Exception) {
            false to 0L
        }
    }

    private fun isInsideLegacyRoot(path: String): Boolean {
        if (path.isBlank()) return false
        return try {
            val root = legacyRoot().canonicalPath + File.separator
            val target = File(path).canonicalPath
            target.startsWith(root)
        } catch (_: Exception) {
            false
        }
    }

    /** Lists all downloads currently present in this app's public Downloads/Antigravity folder. */
    fun listDownloads(context: Context): List<DownloadEntry> {
        val app = context.applicationContext
        val result = LinkedHashMap<String, DownloadEntry>()
        synchronized(lock) {
            val registry = readRegistryLocked(app)
            val kept = ArrayList<DownloadEntry>()
            for (e in registry) {
                val exists: Boolean
                var size = e.sizeBytes
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && e.uri.startsWith("content:")) {
                    val check = mediaStoreExists(app, Uri.parse(e.uri))
                    exists = check.first
                    if (check.second > 0) size = check.second
                } else if (e.legacyPath.isNotEmpty()) {
                    exists = isInsideLegacyRoot(e.legacyPath) && File(e.legacyPath).isFile
                } else {
                    exists = false
                }
                if (exists) {
                    val fresh = e.copy(sizeBytes = size)
                    kept.add(fresh)
                    result[fresh.uri] = fresh
                }
            }
            if (kept.size != registry.size) writeRegistryLocked(app, kept)
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                app.contentResolver.query(
                    MediaStore.Downloads.EXTERNAL_CONTENT_URI,
                    arrayOf(
                        MediaStore.Downloads._ID,
                        MediaStore.Downloads.DISPLAY_NAME,
                        MediaStore.Downloads.SIZE,
                        MediaStore.Downloads.DATE_ADDED,
                        MediaStore.Downloads.RELATIVE_PATH,
                        MediaStore.Downloads.MIME_TYPE
                    ),
                    "${MediaStore.Downloads.RELATIVE_PATH} LIKE ?",
                    arrayOf("${Environment.DIRECTORY_DOWNLOADS}/$SUBFOLDER/%"),
                    null
                )?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(0)
                        val uri = ContentUris.withAppendedId(MediaStore.Downloads.EXTERNAL_CONTENT_URI, id).toString()
                        if (result.containsKey(uri)) continue
                        val name = c.getString(1)?.trim().orEmpty()
                        if (name.isEmpty()) continue
                        val size = c.getLong(2).coerceAtLeast(0L)
                        val addedSec = c.getLong(3)
                        val downloadedAt = if (addedSec > 0L) addedSec * 1000L else System.currentTimeMillis()
                        var rel = c.getString(4)?.trim().orEmpty()
                        if (rel.isEmpty()) rel = RELATIVE_FOLDER
                        if (!rel.endsWith("/")) rel += "/"
                        val mime = c.getString(5)?.trim().takeUnless { it.isNullOrEmpty() } ?: guessMime(name)
                        result[uri] = DownloadEntry(
                            id = uri,
                            uri = uri,
                            displayName = name,
                            relativePath = rel,
                            sizeBytes = size,
                            mime = mime,
                            downloadedAt = downloadedAt
                        )
                    }
                }
            } catch (_: Exception) {
            }
        } else {
            val dir = legacyRoot()
            if (dir.isDirectory) {
                dir.listFiles()?.forEach { f ->
                    if (!f.isFile) return@forEach
                    val uri = Uri.fromFile(f).toString()
                    if (!result.containsKey(uri)) {
                        result[uri] = DownloadEntry(
                            id = f.absolutePath,
                            uri = uri,
                            displayName = f.name,
                            relativePath = RELATIVE_FOLDER,
                            sizeBytes = f.length().coerceAtLeast(0L),
                            mime = guessMime(f.name),
                            downloadedAt = f.lastModified(),
                            legacyPath = f.absolutePath
                        )
                    }
                }
            }
        }
        return result.values.sortedByDescending { it.downloadedAt }
    }

    private fun matchesRange(entry: DownloadEntry, range: CleanupRange, now: Long): Boolean {
        val ts = entry.downloadedAt
        if (ts <= 0L) return false
        return when (range) {
            CleanupRange.LAST_HOUR -> ts >= now - HOUR_MS && ts <= now + 5_000L
            CleanupRange.OLDER_DAY -> ts <= now - DAY_MS
            CleanupRange.OLDER_WEEK -> ts <= now - 7L * DAY_MS
            CleanupRange.OLDER_MONTH -> ts <= now - 30L * DAY_MS
        }
    }

    fun previewCleanup(context: Context, range: CleanupRange): CleanupPreview {
        val now = System.currentTimeMillis()
        val matches = listDownloads(context).filter { matchesRange(it, range, now) }
        return CleanupPreview(matches.size, matches.sumOf { it.sizeBytes })
    }

    fun cleanupByRange(context: Context, range: CleanupRange): CleanupResult {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        val matches = listDownloads(app).filter { matchesRange(it, range, now) }
        var removed = 0
        var freed = 0L
        var failed = 0
        val removedIds = HashSet<String>()
        for (e in matches) {
            val ok = deleteEntry(app, e)
            if (ok) {
                removed++
                freed += e.sizeBytes
                removedIds.add(e.id)
            } else {
                failed++
            }
        }
        if (removedIds.isNotEmpty()) {
            synchronized(lock) {
                val kept = readRegistryLocked(app).filterNot { it.id in removedIds || it.uri in removedIds }
                writeRegistryLocked(app, kept)
            }
        }
        return CleanupResult(removed, freed, failed)
    }

    /** Default automatic cleanup: removes app-downloaded files older than [days] days only. */
    fun autoPruneOlderThanDays(context: Context, days: Int): Long {
        if (days <= 0) return 0L
        val app = context.applicationContext
        val cutoff = System.currentTimeMillis() - days.toLong() * DAY_MS
        val matches = listDownloads(app).filter { it.downloadedAt in 1 until cutoff }
        var freed = 0L
        val removedIds = HashSet<String>()
        for (e in matches) {
            if (deleteEntry(app, e)) {
                freed += e.sizeBytes
                removedIds.add(e.id)
            }
        }
        if (removedIds.isNotEmpty()) {
            synchronized(lock) {
                val kept = readRegistryLocked(app).filterNot { it.id in removedIds || it.uri in removedIds }
                writeRegistryLocked(app, kept)
            }
        }
        return freed
    }

    private fun deleteEntry(app: Context, entry: DownloadEntry): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && entry.uri.startsWith("content:")) {
                val resolver = app.contentResolver
                val uri = Uri.parse(entry.uri)
                val deleted = try {
                    resolver.delete(uri, null, null)
                } catch (_: SecurityException) {
                    0
                }
                if (deleted > 0) return true
                // If the user already deleted it from a file manager the row is already gone.
                !mediaStoreExists(app, uri).first
            } else {
                val path = entry.legacyPath
                if (path.isBlank() || !isInsideLegacyRoot(path)) return false
                val f = File(path)
                !f.exists() || f.delete()
            }
        } catch (_: Exception) {
            false
        }
    }
}
