package com.antigravity.remoteapp

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * Persistent FIFO outbox for messages composed on the phone while offline or while the PC is off.
 * Messages are stored in filesDir/ag_outbox.json and automatically dispatched once Antigravity
 * reconnects and the composer is ready (strict idempotency: removed only on confirmed send).
 */
object OutboxStore {

    data class OutboxMessage(
        val id: String,
        val conversationId: String,
        val title: String,
        val text: String,
        val createdAt: Long
    )

    private const val TAG = "OutboxStore"
    private const val FILE_NAME = "ag_outbox.json"
    private const val MAX_ITEMS = 50
    private val lock = Any()

    private fun storeFile(context: Context): File =
        File(context.applicationContext.filesDir, FILE_NAME)

    fun list(context: Context): List<OutboxMessage> {
        return synchronized(lock) { readLocked(context) }
    }

    fun count(context: Context): Int = list(context).size

    fun enqueue(context: Context, conversationId: String, title: String, text: String): OutboxMessage? {
        val clean = text.trim()
        if (clean.isEmpty()) return null
        val item = OutboxMessage(
            id = UUID.randomUUID().toString(),
            conversationId = conversationId.trim(),
            title = title.trim().ifEmpty { "Queued message" }.take(120),
            text = clean.take(8000),
            createdAt = System.currentTimeMillis()
        )
        synchronized(lock) {
            val items = readLocked(context).toMutableList()
            items.add(item)
            while (items.size > MAX_ITEMS) items.removeAt(0)
            writeLocked(context, items)
        }
        return item
    }

    fun remove(context: Context, id: String) {
        synchronized(lock) {
            val items = readLocked(context).filterNot { it.id == id }
            writeLocked(context, items)
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            writeLocked(context, emptyList())
        }
    }

    private fun readLocked(context: Context): List<OutboxMessage> {
        val file = storeFile(context)
        if (!file.exists()) return emptyList()
        return try {
            val raw = String(AtomicFile(file).readFully(), Charsets.UTF_8)
            val arr = JSONArray(raw)
            val out = ArrayList<OutboxMessage>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id", "").trim()
                val text = obj.optString("text", "").trim()
                if (id.isEmpty() || text.isEmpty()) continue
                out.add(
                    OutboxMessage(
                        id = id,
                        conversationId = obj.optString("conversationId", "").trim(),
                        title = obj.optString("title", "").trim(),
                        text = text,
                        createdAt = obj.optLong("createdAt", 0L)
                    )
                )
            }
            out
        } catch (e: Exception) {
            Log.w(TAG, "Outbox read failed: ${e.javaClass.simpleName}")
            emptyList()
        }
    }

    private fun writeLocked(context: Context, items: List<OutboxMessage>) {
        val arr = JSONArray()
        for (m in items) {
            arr.put(JSONObject().apply {
                put("id", m.id)
                put("conversationId", m.conversationId)
                put("title", m.title)
                put("text", m.text)
                put("createdAt", m.createdAt)
            })
        }
        val file = storeFile(context)
        val atomic = AtomicFile(file)
        val stream = atomic.startWrite()
        try {
            stream.write(arr.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(stream)
        } catch (e: Exception) {
            atomic.failWrite(stream)
            Log.w(TAG, "Outbox write failed: ${e.javaClass.simpleName}")
        }
    }
}
