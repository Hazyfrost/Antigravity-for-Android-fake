package com.antigravity.remoteapp

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Process-wide Google avatar loader + one-way upgrade cache.
 *
 * - Low tier loads first; high tier is requested on demand (hover/press/profile open).
 * - Once a higher-tier bitmap is cached for a user, every later request for any lower tier
 *   reuses it immediately and never regresses to a network low-res fetch.
 * - Only 2xx responses are decoded (off main thread) and delivered on main. 429/timeout/offline
 *   failures stay silent so the UI keeps the low layer without broken-image or error UI.
 * - Same URL+tier in-flight requests are coalesced and failed requests have a short cooldown.
 * - No Referer/Cookie headers are sent (native equivalent of referrerPolicy="no-referrer").
 */
internal object GoogleAvatarRepository {
    data class Result(
        val baseKey: String,
        val bitmap: Bitmap,
        val tier: Int,
        val fromCache: Boolean,
        val elapsedMs: Long
    )

    private data class CacheEntry(val bitmap: Bitmap, val tier: Int)
    private class InFlight(
        val flightKey: String,
        val tier: Int,
        val callbacks: MutableList<(Result) -> Unit>
    )

    private const val MAX_CACHE_BYTES = 24 * 1024 * 1024
    private const val MAX_DOWNLOAD_BYTES = 8 * 1024 * 1024
    private const val FINAL_TIER = 10_000
    private const val FAILURE_COOLDOWN_MS = 15_000L
    private const val CONNECT_TIMEOUT_MS = 5000
    private const val READ_TIMEOUT_MS = 8000
    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/131.0.0.0 Mobile Safari/537.36"

    private val lock = Any()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cache = object : LruCache<String, CacheEntry>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: CacheEntry): Int = value.bitmap.byteCount.coerceAtLeast(1)
    }
    private val inFlight = HashMap<String, InFlight>()
    private val cooldownUntil = HashMap<String, Long>()
    private val executor = Executors.newFixedThreadPool(3) { runnable ->
        Thread(runnable, "google-avatar").apply { isDaemon = true }
    }

    fun request(rawUrl: String, requestedTier: Int, onResult: (Result) -> Unit) {
        val raw = rawUrl.trim()
        if (requestedTier <= 0 || !GoogleAvatarUrl.isHttpUrl(raw)) return
        val isGoogle = GoogleAvatarUrl.isGoogleAvatar(raw)
        val key = GoogleAvatarUrl.baseKey(raw)
        if (key.isEmpty()) return
        val tier = if (isGoogle) requestedTier else FINAL_TIER
        val url = if (isGoogle) GoogleAvatarUrl.forTier(raw, requestedTier) else raw
        if (url.isEmpty()) return

        val now = SystemClock.elapsedRealtime()
        val startNanos = System.nanoTime()
        var immediate: Result? = null
        synchronized(lock) {
            val cached = cache.get(key)
            if (cached != null && cached.tier >= tier) {
                immediate = Result(key, cached.bitmap, cached.tier, fromCache = true, elapsedMs = 0L)
            } else {
                val flightKey = flightKey(key, tier)
                val existing = inFlight[flightKey]
                if (existing != null) {
                    existing.callbacks.add(onResult)
                    return
                }
                if (now < (cooldownUntil[flightKey] ?: 0L)) {
                    return
                }
                val flight = InFlight(flightKey, tier, mutableListOf(onResult))
                inFlight[flightKey] = flight
                executor.execute { fetch(key, tier, url, flight, startNanos) }
            }
        }
        immediate?.let(onResult)
    }

    fun preload(rawUrl: String, tier: Int) {
        request(rawUrl, tier) { }
    }

    private fun flightKey(baseKey: String, tier: Int): String = "$baseKey|$tier"

    private fun fetch(baseKey: String, tier: Int, url: String, flight: InFlight, startNanos: Long) {
        var conn: HttpURLConnection? = null
        var delivered = false
        try {
            conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
            }
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IOException("Unexpected HTTP $code")
            }
            val bytes = conn.inputStream.use { readBytesLimited(it, MAX_DOWNLOAD_BYTES) }
            val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IOException("Decode failed")

            val (result, waiters) = synchronized(lock) {
                val existing = cache.get(baseKey)
                val entry = if (existing != null && existing.tier > tier) {
                    existing
                } else {
                    CacheEntry(decoded, tier).also { cache.put(baseKey, it) }
                }
                if (inFlight[flight.flightKey] === flight) inFlight.remove(flight.flightKey)
                cooldownUntil.remove(flight.flightKey)
                val elapsed = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(0L)
                val res = Result(baseKey, entry.bitmap, entry.tier, fromCache = false, elapsedMs = elapsed)
                res to flight.callbacks.toList()
            }
            delivered = true
            mainHandler.post { waiters.forEach { it(result) } }
        } catch (_: Throwable) {
            // Silent failure: keep whatever the caller already shows (low bitmap / initial).
        } finally {
            conn?.disconnect()
            if (!delivered) {
                synchronized(lock) {
                    if (inFlight[flight.flightKey] === flight) inFlight.remove(flight.flightKey)
                    cooldownUntil[flight.flightKey] = SystemClock.elapsedRealtime() + FAILURE_COOLDOWN_MS
                }
            }
        }
    }

    @Throws(IOException::class)
    private fun readBytesLimited(input: InputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = input.read(buf)
            if (n < 0) break
            total += n
            if (total > maxBytes) throw IOException("Image too large")
            out.write(buf, 0, n)
        }
        return out.toByteArray()
    }
}
