package com.antigravity.remoteapp

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class ChatSnapshot(
    val url: String,
    val conversationId: String,
    val title: String,
    val updatedAt: Long,
    val messages: List<Message>
) {
    data class Message(val role: String, val text: String)
}

/**
 * Private offline text snapshot store. Text messages are NEVER auto-deleted (no time expiry
 * and no LRU eviction); only an explicit manual clear from Data & Storage removes them.
 */
object ChatSnapshotStore {
    private const val TAG = "ChatSnapshotStore"
    private const val DIR_NAME = "snapshots"
    private const val FILE_NAME = "last_session.json"
    private const val MAX_FILE_BYTES = 16 * 1024 * 1024
    private const val MAX_MESSAGES = 5000
    private val lock = Any()

    private fun snapshotsRoot(context: Context): File =
        File(context.applicationContext.filesDir, DIR_NAME)

    private fun snapshotFile(context: Context): File =
        File(snapshotsRoot(context), FILE_NAME)

    private fun sanitizeConvKey(conversationId: String): String {
        val key = PreloadCacheStore.normalizeConversationKey(conversationId)
        return key.ifEmpty {
            conversationId.trim().substringAfterLast('~').replace(Regex("[^a-zA-Z0-9_-]"), "_").take(80)
        }
    }

    private fun perConvFile(context: Context, conversationId: String): File? {
        val key = sanitizeConvKey(conversationId)
        if (key.isEmpty()) return null
        return File(snapshotsRoot(context), "conv_$key.json")
    }

    fun saveJson(context: Context, json: String?): Boolean {
        if (json.isNullOrBlank() || json.length > MAX_FILE_BYTES * 2) return false
        val incoming = parsePayload(json) ?: return false
        if (!QrPayloadParser.isOfficialUrl(incoming.url)) return false
        // Never let a partial snapshot (e.g. a 30-message remote preview) overwrite a longer
        // cached history: merge the incoming tail onto the cached transcript.
        val parsed = mergeWithCached(context, incoming)
        val out = JSONObject().apply {
            put("url", parsed.url)
            put("conversationId", parsed.conversationId)
            put("title", parsed.title.take(200))
            put("updatedAt", parsed.updatedAt)
            val arr = JSONArray()
            for (m in parsed.messages) {
                arr.put(JSONObject().apply {
                    put("role", if (m.role == "user") "user" else "assistant")
                    put("text", m.text)
                })
            }
            put("messages", arr)
        }
        val bytes = out.toString().toByteArray(Charsets.UTF_8)
        if (bytes.size > MAX_FILE_BYTES) return false
        return try {
            synchronized(lock) {
                val dir = snapshotsRoot(context)
                dir.mkdirs()
                writeAtomic(snapshotFile(context), bytes)
                val convFile = perConvFile(context, parsed.conversationId)
                if (convFile != null) writeAtomic(convFile, bytes)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "save failed: ${e.javaClass.simpleName}")
            false
        }
    }

    private fun mergeWithCached(context: Context, incoming: ChatSnapshot): ChatSnapshot {
        val cached = try {
            loadForConversation(context, incoming.conversationId)
        } catch (_: Exception) {
            null
        } ?: return incoming
        val plan = TranscriptMerge.plan(
            cached.messages.map { TranscriptMerge.key(it.role, it.text) },
            incoming.messages.map { TranscriptMerge.key(it.role, it.text) }
        )
        val merged = cached.messages.take(plan.keepExisting) +
            if (plan.appendIncoming) incoming.messages else emptyList()
        return incoming.copy(messages = merged.takeLast(MAX_MESSAGES))
    }

    private fun writeAtomic(file: File, bytes: ByteArray) {
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(bytes)
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            throw e
        }
    }

    fun loadForConversation(context: Context, conversationId: String): ChatSnapshot? {
        val convFile = perConvFile(context, conversationId) ?: return null
        return try {
            val bytes = synchronized(lock) {
                if (!convFile.exists() || convFile.length() > MAX_FILE_BYTES) return null
                AtomicFile(convFile).readFully()
            }
            parsePayload(String(bytes, Charsets.UTF_8))
        } catch (e: Exception) {
            Log.w(TAG, "loadForConversation failed: ${e.javaClass.simpleName}")
            null
        }
    }

    fun saveAsync(context: Context, json: String?) {
        val app = context.applicationContext
        Thread({ saveJson(app, json) }, "snapshot-save").apply { isDaemon = true }.start()
    }

    fun load(context: Context): ChatSnapshot? {
        return try {
            synchronized(lock) {
                val file = snapshotFile(context)
                if (!file.isFile || file.length() > MAX_FILE_BYTES) return null
                parsePayload(file.readText(Charsets.UTF_8))?.takeIf {
                    it.messages.isNotEmpty() && QrPayloadParser.isOfficialUrl(it.url)
                }
            }
        } catch (e: Exception) {
            Log.d(TAG, "load skipped: ${e.javaClass.simpleName}")
            null
        }
    }

    fun clear(context: Context) {
        try {
            synchronized(lock) { snapshotFile(context).delete() }
        } catch (e: Exception) {
            Log.d(TAG, "clear failed: ${e.javaClass.simpleName}")
        }
    }

    /** Explicit manual clear only: removes every offline text snapshot (never called automatically). */
    fun clearAll(context: Context) {
        try {
            synchronized(lock) {
                val dir = snapshotsRoot(context)
                dir.listFiles()?.forEach { f -> if (f.isFile) f.delete() }
                val legacy = File(context.applicationContext.filesDir, "chat_snapshot.json")
                if (legacy.isFile) legacy.delete()
            }
        } catch (e: Exception) {
            Log.d(TAG, "clearAll failed: ${e.javaClass.simpleName}")
        }
    }

    private fun parsePayload(json: String): ChatSnapshot? {
        return try {
            val obj = JSONObject(json)
            val url = obj.optString("url", "").trim()
            val cid = obj.optString("conversationId", "").trim().take(64)
            val title = obj.optString("title", "").trim()
            val updated = obj.optLong("updatedAt", System.currentTimeMillis())
            val arr = obj.optJSONArray("messages") ?: return null
            val messages = ArrayList<ChatSnapshot.Message>()
            val start = maxOf(0, arr.length() - MAX_MESSAGES)
            for (i in start until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val text = item.optString("text", "").trim()
                if (text.isEmpty()) continue
                val role = if (item.optString("role", "").lowercase() == "user") "user" else "assistant"
                messages.add(ChatSnapshot.Message(role, text))
            }
            if (messages.isEmpty()) return null
            ChatSnapshot(url, cid, title, updated, messages)
        } catch (e: Exception) {
            null
        }
    }
}
