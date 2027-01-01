package app.aaps.plugins.source.libre3.staging

import app.aaps.plugins.source.libre3.parse.Libre3GlucoseParser

/**
 * When the second sensor may take over the loop by itself, without the user pressing the switch button. The rule of
 * the Dexcom G7 driver (`StagingAutoPromotion`), with the numbers of a Libre 3, which sends a reading each minute.
 *
 * It only says "yes" or "not yet". The switch itself is the one the button calls, with all of its own checks
 * ([Libre3StagingRules.switchRefusal], asked as the automatic switch). This adds checks on top of them, it never removes
 * one. When the sensor in use has failed or ended, the driver switches at once and does not ask this.
 */
internal object Libre3AutoSwitch {

    private const val MINUTE_MS = 60_000L
    private const val HOUR_MS = 60 * MINUTE_MS

    /** Readings older than this do not count as recent. */
    const val RECENT_WINDOW_MS = 30 * MINUTE_MS

    /** How many readings the last [RECENT_WINDOW_MS] must hold: a third of the minutes, for a sensor that sends each minute. */
    const val MIN_RECENT_READINGS = 10

    /** The newest reading must be at most this old. */
    const val MAX_LAST_READING_AGE_MS = 15 * MINUTE_MS

    /** After a refused try, wait at least this long before the next one, so a reading each minute does not try each minute. */
    const val RETRY_INTERVAL_MS = 30 * MINUTE_MS

    enum class Decision { DISABLED, NO_START, TOO_EARLY, TOO_FEW_RECENT, STALE, AT_LIMIT, SWITCH }

    /**
     * @param delayHours hours after the NFC scan of the second sensor before it may be switched to
     * @param startMs the start of the second sensor (epoch ms), 0 or less when not known
     * @param readings its readings as (time ms, mg/dL), any order
     */
    fun decide(enabled: Boolean, delayHours: Int, startMs: Long, readings: List<Pair<Long, Double>>, nowMs: Long): Decision {
        if (!enabled) return Decision.DISABLED
        if (startMs <= 0L) return Decision.NO_START
        if (nowMs - startMs < delayHours * HOUR_MS) return Decision.TOO_EARLY
        val recent = readings.filter { (time, _) -> time in (nowMs - RECENT_WINDOW_MS)..nowMs }
        if (recent.size < MIN_RECENT_READINGS) return Decision.TOO_FEW_RECENT
        if (nowMs - recent.maxOf { it.first } > MAX_LAST_READING_AGE_MS) return Decision.STALE
        // A value at the limit of what the sensor measures is a sensor that is not right yet.
        if (recent.any { (_, mgdl) -> mgdl <= Libre3GlucoseParser.MIN_MGDL || mgdl >= Libre3GlucoseParser.MAX_MGDL }) return Decision.AT_LIMIT
        return Decision.SWITCH
    }
}
