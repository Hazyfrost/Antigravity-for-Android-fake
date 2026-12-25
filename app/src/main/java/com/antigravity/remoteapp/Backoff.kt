package com.antigravity.remoteapp

import kotlin.random.Random

/**
 * Capped exponential backoff with "half jitter": attempt n waits a random delay in
 * [e/2, e], where e = min(cap, base * 2^n). Never gives up; callers decide when to stop
 * (e.g. while offline they wait for the network callback instead of retrying).
 */
class Backoff(
    private val baseMs: Long = 1_000L,
    private val capMs: Long = 60_000L,
    private val random: Random = Random.Default
) {
    var attempt: Int = 0
        private set

    fun nextDelayMs(): Long {
        val exp = minOf(capMs, baseMs shl minOf(attempt, 16))
        attempt++
        val low = (exp / 2).coerceAtLeast(1L)
        return random.nextLong(low, exp + 1)
    }

    fun reset() {
        attempt = 0
    }
}
