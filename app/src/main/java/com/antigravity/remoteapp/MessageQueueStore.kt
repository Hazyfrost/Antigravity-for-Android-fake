package com.antigravity.remoteapp

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

enum class QueueItemState { PENDING, INTERRUPTING, SENDING }

data class QueuedMessage(
    val id: String,
    val conversationKey: String,
    val text: String,
    val createdAt: Long,
    val state: QueueItemState = QueueItemState.PENDING
) {
    fun summary(maxChars: Int = 80): String {
        if (maxChars <= 0) return ""
        val collapsed = text.replace(Regex("\\s+"), " ").trim()
        return if (collapsed.length <= maxChars) {
            collapsed
        } else {
            collapsed.take(maxChars - 1) + "…"
        }
    }
}

/**
 * Thread-safe native FIFO queue store with per-conversation persistence and a dispatch anti-burst gate.
 */
class MessageQueueStore(
    private val context: Context? = null,
    private val stateFile: File? = null
) {
    private data class DispatchGate(
        var awaitingUntil: Long = 0L,
        var sawWorkingAfterDispatch: Boolean = false
    )

    private val lock = Any()
    private val queues = LinkedHashMap<String, MutableList<QueuedMessage>>()
    private val gates = HashMap<String, DispatchGate>()
    private val lockedKeys = HashSet<String>()

    init {
        val file = resolveFile()
        if (file != null && file.exists()) {
            load()
        }
    }

    fun list(key: String): List<QueuedMessage> = synchronized(lock) {
        queues[normalizeKey(key)]?.toList().orEmpty()
    }

    fun enqueue(key: String, text: String): QueuedMessage? = synchronized(lock) {
        if (text.isBlank()) return@synchronized null
        val k = normalizeKey(key)
        val bucket = queues.getOrPut(k) { ArrayList() }
        val pendingCount = bucket.count { it.state == QueueItemState.PENDING }
        if (pendingCount >= MAX_PER_KEY) return@synchronized null
        val item = QueuedMessage(
            id = "q-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(8)}",
            conversationKey = k,
            text = text,
            createdAt = System.currentTimeMillis(),
            state = QueueItemState.PENDING
        )
        bucket.add(item)
        persistLocked()
        item
    }

    fun removeIfPending(key: String, id: String): QueuedMessage? = synchronized(lock) {
        val k = normalizeKey(key)
        val bucket = queues[k] ?: return@synchronized null
        val index = bucket.indexOfFirst { it.id == id && it.state == QueueItemState.PENDING }
        if (index < 0) return@synchronized null
        val removed = bucket.removeAt(index)
        persistLocked()
        removed
    }

    fun markInterrupting(key: String, id: String): Boolean = synchronized(lock) {
        val k = normalizeKey(key)
        val bucket = queues[k] ?: return@synchronized false
        val index = bucket.indexOfFirst { it.id == id && it.state == QueueItemState.PENDING }
        if (index < 0) return@synchronized false
        bucket[index] = bucket[index].copy(state = QueueItemState.INTERRUPTING)
        lockedKeys.add(k)
        true
    }

    fun markSending(key: String, id: String): Boolean = synchronized(lock) {
        val k = normalizeKey(key)
        val bucket = queues[k] ?: return@synchronized false
        val index = bucket.indexOfFirst {
            it.id == id && (it.state == QueueItemState.PENDING || it.state == QueueItemState.INTERRUPTING)
        }
        if (index < 0) return@synchronized false
        bucket[index] = bucket[index].copy(state = QueueItemState.SENDING)
        lockedKeys.add(k)
        true
    }

    fun completeSent(key: String, id: String) = synchronized(lock) {
        val k = normalizeKey(key)
        val bucket = queues[k]
        val removed = bucket?.removeAll { it.id == id } == true
        lockedKeys.remove(k)
        if (removed) persistLocked()
    }

    fun rollbackToHeadPending(key: String, id: String): QueuedMessage? = synchronized(lock) {
        val k = normalizeKey(key)
        val bucket = queues[k] ?: return@synchronized null
        val index = bucket.indexOfFirst { it.id == id }
        if (index < 0) return@synchronized null
        val existing = bucket.removeAt(index)
        val rolledBack = existing.copy(conversationKey = k, state = QueueItemState.PENDING)
        bucket.add(0, rolledBack)
        lockedKeys.remove(k)
        persistLocked()
        rolledBack
    }

    fun isDispatchLocked(key: String): Boolean = synchronized(lock) {
        isDispatchLockedLocked(normalizeKey(key))
    }

    fun onTurnDispatched(key: String, nowMs: Long) = synchronized(lock) {
        val k = normalizeKey(key)
        val gate = gates.getOrPut(k) { DispatchGate() }
        gate.awaitingUntil = nowMs + DISPATCH_WAIT_MS
        gate.sawWorkingAfterDispatch = false
    }

    fun onWorkingChanged(key: String, working: Boolean, nowMs: Long) = synchronized(lock) {
        val k = normalizeKey(key)
        val gate = gates[k] ?: return@synchronized
        if (working) {
            gate.sawWorkingAfterDispatch = true
        } else if (gate.awaitingUntil > 0L &&
            (gate.sawWorkingAfterDispatch || nowMs >= gate.awaitingUntil)
        ) {
            gates.remove(k)
        }
    }

    fun canAutoFlush(key: String, nowMs: Long): Boolean = synchronized(lock) {
        val k = normalizeKey(key)
        val gate = gates[k]
        if (gate != null) {
            if (gate.awaitingUntil > 0L && nowMs >= gate.awaitingUntil) {
                gates.remove(k)
            } else if (gate.awaitingUntil > 0L) {
                return@synchronized false
            }
        }
        if (isDispatchLockedLocked(k)) return@synchronized false
        queues[k].orEmpty().any { it.state == QueueItemState.PENDING }
    }

    fun load() = synchronized(lock) {
        queues.clear()
        lockedKeys.clear()
        val file = resolveFile() ?: return@synchronized
        if (!file.exists()) return@synchronized
        val raw = try {
            String(AtomicFile(file).readFully(), Charsets.UTF_8)
        } catch (e: Exception) {
            return@synchronized
        }
        val array = try {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed).optJSONArray("items") ?: return@synchronized
            }
        } catch (e: Exception) {
            return@synchronized
        }
        val now = System.currentTimeMillis()
        val perKey = HashMap<String, Int>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val state = obj.optString("state", "PENDING")
            if (!state.equals(QueueItemState.PENDING.name, ignoreCase = true)) continue
            val id = obj.optString("id", "").trim()
            val text = obj.optString("text", "")
            val createdAt = obj.optLong("createdAt", 0L)
            if (id.isEmpty() || text.isBlank()) continue
            if (now - createdAt > MAX_AGE_MS) continue
            val key = normalizeKey(
                obj.optString("conversationKey", obj.optString("key", ""))
            )
            val count = perKey[key] ?: 0
            if (count >= MAX_PER_KEY) continue
            perKey[key] = count + 1
            queues.getOrPut(key) { ArrayList() }.add(
                QueuedMessage(
                    id = id,
                    conversationKey = key,
                    text = text,
                    createdAt = createdAt,
                    state = QueueItemState.PENDING
                )
            )
        }
    }

    fun clearMemory() = synchronized(lock) {
        queues.clear()
        gates.clear()
        lockedKeys.clear()
    }

    private fun isDispatchLockedLocked(key: String): Boolean {
        if (lockedKeys.contains(key)) return true
        return queues[key].orEmpty().any {
            it.state == QueueItemState.INTERRUPTING || it.state == QueueItemState.SENDING
        }
    }

    private fun resolveFile(): File? {
        if (stateFile != null) return stateFile
        return try {
            val ctx = context ?: return null
            val dir = ctx.applicationContext?.filesDir ?: ctx.filesDir
            File(dir, FILE_NAME)
        } catch (e: Exception) {
            null
        }
    }

    private fun persistLocked() {
        val file = resolveFile() ?: return
        try {
            file.parentFile?.mkdirs()
            val arr = JSONArray()
            for ((_, bucket) in queues) {
                for (item in bucket) {
                    if (item.state != QueueItemState.PENDING) continue
                    arr.put(JSONObject().apply {
                        put("id", item.id)
                        put("key", item.conversationKey)
                        put("conversationKey", item.conversationKey)
                        put("text", item.text)
                        put("createdAt", item.createdAt)
                        put("state", QueueItemState.PENDING.name)
                    })
                }
            }
            val atomic = AtomicFile(file)
            var stream: FileOutputStream? = null
            try {
                stream = atomic.startWrite()
                stream.write(arr.toString().toByteArray(Charsets.UTF_8))
                atomic.finishWrite(stream)
            } catch (e: Exception) {
                stream?.let { atomic.failWrite(it) }
            }
        } catch (e: Exception) {
            // Best-effort persistence: never crash on IO.
        }
    }

    private fun normalizeKey(key: String): String {
        val trimmed = key.trim()
        return if (trimmed.isEmpty()) NEW_CONVERSATION_KEY else trimmed
    }

    private companion object {
        const val FILE_NAME = "queued_messages.json"
        const val NEW_CONVERSATION_KEY = "__new__"
        const val MAX_PER_KEY = 20
        const val DISPATCH_WAIT_MS = 5000L
        const val MAX_AGE_MS = 24L * 60L * 60L * 1000L
    }
}
