package com.antigravity.remoteapp

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Local cache for staged startup preloading and file previews.
 *
 *  - Bundled Automations/Plugins UI snapshots copied into cache/preload/tabs (clearable).
 *  - Fetched / downloaded file previews under cache/preload/files (clearable temp cache).
 *  - Conversation text cache under filesDir/conversation_text_cache: persistent, full text
 *    snapshots updated continuously (snapshot/send/revert/exit). It is NEVER auto-deleted by
 *    time cleanup, LRU pruning, "Clear cached files" or download cleanup. The only deletion
 *    path is the explicit "Delete all text messages" action in Data & Storage.
 *  - Up to two recent conversations are preloaded from the conversation list as text-only
 *    previews (no file payloads/cards).
 */
object PreloadCacheStore {
    private const val MAX_TAB_BYTES = 140 * 1024
    private const val MAX_PREVIEW_MESSAGES = 4
    private const val MAX_FILE_META_CHARS = 2_600_000
    private const val MAX_IMAGE_CACHE_BYTES = 12 * 1024 * 1024
    private const val MAX_TEXT_CACHE_FILE_BYTES = 32L * 1024 * 1024
    private const val MAX_PRELOAD_CONVERSATIONS = 8
    private const val UUID_PATTERN = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
    private val uuidRegex = Regex(UUID_PATTERN)

    private val lock = Any()
    private val tabMem = HashMap<String, String>()
    private val convMem = LinkedHashMap<String, String>()
    private var warmed = false

    private fun cacheRoot(context: Context): File =
        File(context.applicationContext.cacheDir, "preload").apply { mkdirs() }

    private fun tabsDir(context: Context): File =
        File(cacheRoot(context), "tabs").apply { mkdirs() }

    private fun filesCacheDir(context: Context): File =
        File(cacheRoot(context), "files").apply { mkdirs() }

    /** Persistent, app-private text message cache. Never inside cacheDir / auto-pruned dirs. */
    fun textCacheDir(context: Context): File =
        File(context.applicationContext.filesDir, "conversation_text_cache").apply { mkdirs() }

    private fun legacyConvDir(context: Context): File =
        File(cacheRoot(context), "conversations")

    private fun safeKey(raw: String): String =
        raw.trim().replace(Regex("[^a-zA-Z0-9_-]"), "_").take(96).ifEmpty { "default" }

    private fun hashKey(raw: String): String = try {
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
        digest.joinToString("") { "%02x".format(it) }.take(32)
    } catch (_: Exception) {
        Integer.toHexString(raw.hashCode())
    }

    /** Canonical conversation key: the embedded UUID when present, otherwise a stable hash key. */
    fun normalizeConversationKey(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val found = uuidRegex.find(trimmed)?.value
        if (found != null) return found.lowercase()
        val tail = trimmed.substringAfterLast('~').trim().ifEmpty { trimmed }
        return tail.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(80)
    }

    private fun convCacheFile(context: Context, id: String): File {
        val key = normalizeConversationKey(id)
        val fileKey = if (key.isEmpty()) "default" else key
        return File(textCacheDir(context), "$fileKey.json")
    }

    private fun readAsset(context: Context, path: String): String? = try {
        context.applicationContext.assets.open(path).bufferedReader(Charsets.UTF_8).use { it.readText() }
    } catch (_: Exception) {
        null
    }

    private fun writeAtomic(file: File, text: String) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(text.toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    private fun readTextSafe(file: File): String? = try {
        if (file.isFile && file.length() in 2..MAX_TEXT_CACHE_FILE_BYTES) file.readText(Charsets.UTF_8) else null
    } catch (_: Exception) {
        null
    }

    /** Starts on app open: tab UI caches first, then two recent text-only conversation previews. */
    fun warmUp(context: Context) {
        val app = context.applicationContext
        var tabsAlready = false
        synchronized(lock) {
            tabsAlready = warmed
            warmed = true
        }
        try {
            if (!tabsAlready) {
                for (tab in listOf("automations", "plugins")) {
                    val bundled = readAsset(app, "preload/${tab}_ui.json") ?: continue
                    val file = File(tabsDir(app), "${tab}_ui.json")
                    if (!file.isFile || file.length() < 20L) writeAtomic(file, bundled)
                    val disk = if (file.isFile && file.length() in 20..MAX_TAB_BYTES.toLong()) {
                        runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
                    } else null
                    synchronized(lock) { tabMem[tab] = disk ?: bundled }
                }
            }
            preloadRecentConversations(app)
        } catch (_: Exception) {
            // Cache warm-up is best-effort and must never block startup.
        }
    }

    /** Re-runnable: keeps the eight most recent conversations ready as text-only previews. */
    fun preloadRecentConversations(context: Context) {
        val app = context.applicationContext
        val items = ArrayList<Pair<String, JSONObject>>()
        try {
            val raw = ShellCache.conversationsJson(app)
            if (raw.isBlank()) return
            val arr: JSONArray = if (raw.trim().startsWith("[")) JSONArray(raw) else JSONObject(raw).optJSONArray("items") ?: JSONArray()
            val seen = HashSet<String>()
            for (i in 0 until arr.length()) {
                if (items.size >= MAX_PRELOAD_CONVERSATIONS) break
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optString("id", o.optString("conversationId", "")).trim()
                val url = o.optString("url", "").trim()
                val keySource = id.ifEmpty { url }
                if (keySource.isEmpty()) continue
                val norm = normalizeConversationKey(keySource)
                if (norm.isEmpty() || !seen.add(norm)) continue
                items.add(keySource to o)
            }
        } catch (_: Exception) {
            return
        }
        for ((id, meta) in items) {
            try {
                val cachedFile = convCacheFile(app, id)
                var overlay = readTextSafe(cachedFile)
                if (overlay.isNullOrBlank()) {
                    // Migrate any legacy cache under cacheDir/preload/conversations if present.
                    val legacy = File(legacyConvDir(app), "${safeKey(id)}.json")
                    val legacyRaw = readTextSafe(legacy)
                    if (!legacyRaw.isNullOrBlank() && legacyRaw.contains(id, ignoreCase = true)) {
                        overlay = legacyRaw
                        runCatching { writeAtomic(cachedFile, legacyRaw) }
                    }
                }
                if (overlay.isNullOrBlank()) {
                    val snap = ChatSnapshotStore.loadForConversation(app, id)
                        ?: ChatSnapshotStore.load(app)?.takeIf {
                            it.conversationId.isNotEmpty() && (
                                id.endsWith(it.conversationId, true) || it.conversationId.endsWith(id, true)
                                )
                        }
                    if (snap != null) {
                        overlay = overlayJsonFromSnapshot(snap, MAX_PREVIEW_MESSAGES, meta, textOnly = true)
                        runCatching { writeAtomic(cachedFile, overlay!!) }
                    }
                }
                if (!overlay.isNullOrBlank()) {
                    val key = normalizeConversationKey(id)
                    synchronized(lock) { convMem[key] = overlay!! }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun overlayJsonFromSnapshot(
        snap: ChatSnapshot,
        limit: Int,
        meta: JSONObject? = null,
        textOnly: Boolean = true
    ): String {
        val out = JSONObject()
            .put("mode", "conversation")
            .put("hasConversationView", true)
            .put("conversationId", snap.conversationId)
            .put("url", snap.url)
            .put("cached", true)
            .put("working", false)
        val arr = JSONArray()
        val tail = if (snap.messages.size > limit) snap.messages.takeLast(limit) else snap.messages
        for (m in tail) {
            if (m.role == "user") {
                arr.put(JSONObject().put("role", "user").put("text", m.text))
            } else if (textOnly) {
                val blocks = JSONArray()
                val paragraphs = m.text.replace("\r\n", "\n").split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
                for (p in paragraphs.take(8)) {
                    blocks.put(
                        JSONObject().put("k", "p").put(
                            "runs",
                            JSONArray().put(JSONObject().put("t", p.trim()))
                        )
                    )
                }
                if (blocks.length() == 0) {
                    blocks.put(
                        JSONObject().put("k", "p").put(
                            "runs",
                            JSONArray().put(JSONObject().put("t", m.text))
                        )
                    )
                }
                // Preloaded previews intentionally contain text only: no files/cards/tool payloads.
                arr.put(JSONObject().put("role", "assistant").put("blocks", blocks))
            } else {
                arr.put(JSONObject().put("role", "assistant").put("text", m.text))
            }
        }
        out.put("messages", arr)
        if (meta != null) {
            val placeholder = meta.optString("placeholder", "").trim()
            if (placeholder.isNotEmpty()) out.put("placeholder", placeholder)
        }
        return out.toString()
    }

    /**
     * Continuously persists a live conversation snapshot as local text cache (memory + disk).
     * Called on every snapshot, send, revert and exit. Text is never truncated or auto-deleted.
     */
    fun saveConversationSnapshot(context: Context, rawJson: String?) {
        if (rawJson.isNullOrBlank()) return
        val app = context.applicationContext
        try {
            val obj = JSONObject(rawJson)
            val mode = obj.optString("mode", "")
            if (mode != "conversation" && mode != "newchat") return
            val messages = obj.optJSONArray("messages") ?: return
            if (messages.length() == 0) return
            var cid = obj.optString("conversationId", "").trim()
            if (cid.isEmpty()) cid = uuidRegex.find(obj.optString("url", ""))?.value.orEmpty()
            if (cid.isEmpty()) return
            val normKey = normalizeConversationKey(cid)
            if (normKey.isEmpty()) return
            val out = JSONObject(rawJson)
            // Merge onto the cached transcript so a partial/virtualized page view never
            // shrinks the stored history (text is never auto-deleted).
            mergeCachedMessages(app, normKey, messages)?.let { out.put("messages", it) }
            out.put("mode", "conversation")
            out.put("hasConversationView", true)
            out.put("conversationId", cid)
            out.put("cached", true)
            out.put("working", false)
            out.put("savedAt", System.currentTimeMillis())
            // Persist all conversation text messages unchanged; text cache is never truncated.
            val serialized = out.toString()
            if (serialized.length > MAX_TEXT_CACHE_FILE_BYTES) return
            synchronized(lock) {
                convMem.remove(normKey)
                convMem[normKey] = serialized
                val savedMessages = out.optJSONArray("messages")
                if (savedMessages != null) {
                    mergeMemo[normKey] = MergeMemo(
                        serialized,
                        savedMessages,
                        (0 until savedMessages.length()).map { messageKey(savedMessages.optJSONObject(it)) }
                    )
                }
            }
            runCatching { writeAtomic(convCacheFile(app, normKey), serialized) }
        } catch (_: Exception) {
        }
    }

    /** Parsed form of the last string written per conversation (avoids re-parsing per snapshot). */
    private class MergeMemo(val source: String, val messages: JSONArray, val keys: List<String>)
    private val mergeMemo = HashMap<String, MergeMemo>()

    private fun messageKey(m: JSONObject?): String {
        if (m == null) return ""
        val text = m.optString("text", "").ifBlank { m.optJSONArray("blocks")?.toString().orEmpty() }
        return TranscriptMerge.key(m.optString("role", ""), text)
    }

    /** Returns merged messages (cached prefix + incoming), or null when no cache exists. */
    private fun mergeCachedMessages(app: Context, normKey: String, incoming: JSONArray): JSONArray? {
        val cachedRaw = synchronized(lock) { convMem[normKey] } ?: readTextSafe(convCacheFile(app, normKey)) ?: return null
        val memo = synchronized(lock) { mergeMemo[normKey] }
        val cached: JSONArray
        val cachedKeys: List<String>
        if (memo != null && memo.source === cachedRaw) {
            cached = memo.messages
            cachedKeys = memo.keys
        } else {
            cached = try {
                JSONObject(cachedRaw).optJSONArray("messages")
            } catch (_: Exception) {
                null
            } ?: return null
            cachedKeys = (0 until cached.length()).map { messageKey(cached.optJSONObject(it)) }
        }
        if (cached.length() == 0) return null
        val incomingKeys = (0 until incoming.length()).map { messageKey(incoming.optJSONObject(it)) }
        val plan = TranscriptMerge.plan(cachedKeys, incomingKeys)
        val out = JSONArray()
        for (i in 0 until plan.keepExisting) out.put(cached.opt(i))
        if (plan.appendIncoming) for (i in 0 until incoming.length()) out.put(incoming.opt(i))
        return out
    }

    /** Persists text returned from a remote transcript path as an overlay snapshot too. */
    fun saveTextOnlyOverlay(context: Context, conversationId: String, url: String, messages: List<ChatSnapshot.Message>) {
        if (messages.isEmpty() || conversationId.isBlank()) return
        try {
            val snap = ChatSnapshot(url, conversationId, "", System.currentTimeMillis(), messages)
            val overlay = overlayJsonFromSnapshot(snap, messages.size.coerceAtLeast(1), null, textOnly = false)
            saveConversationSnapshot(context, overlay)
        } catch (_: Exception) {
        }
    }

    /** Returns immediate cached overlay snapshot (full if available, otherwise text-only preview). */
    fun preloadedOverlayJson(context: Context, conversationId: String): String? {
        val app = context.applicationContext
        val id = conversationId.trim()
        if (id.isEmpty()) return null
        val normKey = normalizeConversationKey(id)
        var raw: String?
        synchronized(lock) {
            raw = convMem[normKey]
            if (raw.isNullOrBlank()) {
                val match = convMem.entries.firstOrNull { (k, _) ->
                    k.equals(normKey, true) || k == normKey
                }
                if (match != null) raw = match.value
            }
        }
        if (raw.isNullOrBlank()) {
            raw = readTextSafe(convCacheFile(app, normKey))
            if (!raw.isNullOrBlank()) synchronized(lock) { convMem[normKey] = raw!! }
        }
        if (raw.isNullOrBlank()) {
            // Fall back to any persistent cache file that mentions this conversation id/url.
            // Match by file name only: reading every cache file (up to 32 MB each) on the UI
            // thread caused multi-second stalls when opening an uncached conversation.
            val shortId = id.substringAfterLast('~').lowercase()
            val files = textCacheDir(app).listFiles()
            if (files != null && shortId.length >= 6) {
                for (f in files) {
                    if (!f.isFile || !f.name.endsWith(".json")) continue
                    val name = f.name.lowercase()
                    if (!name.contains(normKey.lowercase()) && !name.contains(shortId)) continue
                    val candidate = readTextSafe(f) ?: continue
                    raw = candidate
                    synchronized(lock) { convMem[normKey] = candidate }
                    break
                }
            }
        }
        if (raw.isNullOrBlank()) {
            val snap = ChatSnapshotStore.loadForConversation(app, id) ?: return null
            raw = overlayJsonFromSnapshot(snap, MAX_PREVIEW_MESSAGES, null, textOnly = true)
            synchronized(lock) { convMem[normKey] = raw!! }
        }
        return raw
    }

    fun bundledTabJson(context: Context, tab: String): String {
        val key = if (tab == "plugins") "plugins" else "automations"
        return readAsset(context, "preload/${key}_ui.json") ?: "{}"
    }

    fun tabCacheJson(context: Context, tab: String): String {
        val key = if (tab == "plugins") "plugins" else "automations"
        val app = context.applicationContext
        synchronized(lock) { tabMem[key]?.let { if (it.isNotBlank()) return it } }
        val file = File(tabsDir(app), "${key}_ui.json")
        val disk = if (file.isFile && file.length() in 2..MAX_TAB_BYTES.toLong()) {
            runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        } else null
        if (!disk.isNullOrBlank()) {
            synchronized(lock) { tabMem[key] = disk!! }
            return disk
        }
        val bundled = bundledTabJson(app, key)
        runCatching { writeAtomic(file, bundled) }
        synchronized(lock) { tabMem[key] = bundled }
        return bundled
    }

    fun saveTabCache(context: Context, tab: String, json: String) {
        val key = if (tab == "plugins") "plugins" else "automations"
        val app = context.applicationContext
        val raw = json.trim()
        if (raw.isEmpty() || raw.length > MAX_TAB_BYTES) return
        val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return
        parsed.put("tab", key).put("bundled", false).put("updatedAt", System.currentTimeMillis())
        val out = parsed.toString().take(MAX_TAB_BYTES)
        synchronized(lock) { tabMem[key] = out }
        runCatching { writeAtomic(File(tabsDir(app), "${key}_ui.json"), out) }
    }

    // ---- File preview cache (temporary, clearable) -------------------------------

    private fun fileMetaFile(context: Context, uri: String): File =
        File(filesCacheDir(context), "${hashKey(uri.trim())}.json")

    private fun fileBinaryFile(context: Context, uri: String): File =
        File(filesCacheDir(context), "${hashKey(uri.trim())}.bin")

    fun saveFilePreviewCache(
        context: Context,
        uri: String,
        name: String,
        added: Int,
        removed: Int,
        text: String
    ) {
        if (uri.isBlank() || text.isBlank()) return
        val app = context.applicationContext
        val obj = JSONObject()
            .put("uri", uri.trim())
            .put("name", name.trim())
            .put("added", added)
            .put("removed", removed)
            .put("kind", "text")
            .put("mime", "text/plain")
            .put("size", text.toByteArray(Charsets.UTF_8).size)
            .put("text", text)
            .put("cachedAt", System.currentTimeMillis())
        val raw = obj.toString()
        if (raw.length > MAX_FILE_META_CHARS) return
        runCatching {
            writeAtomic(fileMetaFile(app, uri), raw)
            fileBinaryFile(app, uri).delete()
        }
    }

    /** Saves an image (or binary) preview plus metadata in the clearable file cache. */
    fun saveFilePreviewBytes(
        context: Context,
        uri: String,
        name: String,
        added: Int,
        removed: Int,
        mime: String,
        bytes: ByteArray
    ) {
        if (uri.isBlank() || bytes.isEmpty() || bytes.size > MAX_IMAGE_CACHE_BYTES) return
        val app = context.applicationContext
        runCatching {
            fileBinaryFile(app, uri).writeBytes(bytes)
            val obj = JSONObject()
                .put("uri", uri.trim())
                .put("name", name.trim())
                .put("added", added)
                .put("removed", removed)
                .put("kind", "image")
                .put("mime", mime)
                .put("size", bytes.size)
                .put("text", "")
                .put("cachedAt", System.currentTimeMillis())
            writeAtomic(fileMetaFile(app, uri), obj.toString())
        }
    }

    fun loadFilePreviewCache(context: Context, uri: String): JSONObject? {
        if (uri.isBlank()) return null
        val file = fileMetaFile(context.applicationContext, uri)
        if (!file.isFile || file.length() <= 2L || file.length() > MAX_FILE_META_CHARS.toLong()) return null
        return runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull()
    }

    fun loadFilePreviewBitmap(context: Context, uri: String): Bitmap? {
        if (uri.isBlank()) return null
        val app = context.applicationContext
        val file = fileBinaryFile(app, uri)
        if (!file.isFile || file.length() <= 0L || file.length() > MAX_IMAGE_CACHE_BYTES.toLong()) return null
        return decodeBitmapSampled(file.absolutePath)
    }

    fun decodeBitmapSampled(path: String, maxDim: Int = 2048): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeFile(path, opts)
        } catch (_: Throwable) {
            null
        }
    }

    fun decodeBitmapBytes(bytes: ByteArray, maxDim: Int = 2048): Bitmap? {
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (maxOf(bounds.outWidth / sample, bounds.outHeight / sample) > maxDim) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        } catch (_: Throwable) {
            null
        }
    }

    // ---- Memory / explicit deletion ----------------------------------------------

    /** Clears only temporary tab memory; persistent conversation text memory stays intact. */
    fun clearMemory() {
        synchronized(lock) {
            tabMem.clear()
            warmed = false
        }
    }

    /** Explicit manual action only: deletes every local text message cache file + memory. */
    fun deleteAllTextCache(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            convMem.clear()
            mergeMemo.clear()
        }
        try {
            textCacheDir(app).listFiles()?.forEach { runCatching { it.deleteRecursively() } }
            legacyConvDir(app).listFiles()?.forEach { runCatching { it.deleteRecursively() } }
        } catch (_: Exception) {
        }
    }
}
