package app.aaps.plugins.dexcomg6.radio

/**
 * How long to wait before the next G6 connection.
 *
 * The transmitter advertises for a short time about every five minutes, then sleeps.
 * A failure inside that window is retried quickly, a few times. After that, and after a
 * reading, the driver waits for the next window instead of scanning the whole five minutes.
 */
object G6ReconnectPolicy {

    const val FIRST_RETRY_MS: Long = 3_000L

    const val MAX_FAST_DELAY_MS: Long = 30_000L

    /** Fast retries used while the transmitter may still be advertising. */
    const val MAX_FAST_ATTEMPTS: Int = 3

    const val READING_PERIOD_MS: Long = 5L * 60L * 1000L

    /** Wake this long before the next expected advertisement. */
    const val WAKE_EARLY_MS: Long = 20_000L

    /**
     * Quiet wait. Used when a fast retry would not help, for example when bonding is deferred
     * until the app is open.
     */
    const val QUIET_GAP_MS: Long = READING_PERIOD_MS - WAKE_EARLY_MS

    fun delayAfterFailure(attempt: Int, retrySoon: Boolean): Long {
        if (!retrySoon || attempt > MAX_FAST_ATTEMPTS) return QUIET_GAP_MS
        val delay = FIRST_RETRY_MS * attempt.coerceAtLeast(1)
        return delay.coerceAtMost(MAX_FAST_DELAY_MS)
    }

    fun gapAfterReading(startedAtMs: Long, nowMs: Long): Long {
        val next = startedAtMs + READING_PERIOD_MS - WAKE_EARLY_MS
        return (next - nowMs).coerceAtLeast(FIRST_RETRY_MS)
    }
}
