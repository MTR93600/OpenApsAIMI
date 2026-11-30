package app.aaps.plugins.source.anytime

import kotlin.math.min

class AnytimeConnectRetryPolicy(
    private val baseDelayMs: Long = 2_000L,
    private val maxDelayMs: Long = 30_000L,
    private val maxAttemptsPerSession: Int = 8,
) {
    private var attemptCount: Int = 0

    fun reset() {
        attemptCount = 0
    }

    fun currentAttempt(): Int = attemptCount

    fun canRetry(): Boolean = attemptCount < maxAttemptsPerSession

    fun nextDelayMs(): Long {
        attemptCount++
        val shift = (attemptCount - 1).coerceAtLeast(0).coerceAtMost(6)
        val raw = baseDelayMs * (1L shl shift)
        return min(raw, maxDelayMs)
    }
}