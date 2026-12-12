package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import kotlin.math.abs

/**
 * Pure rule for the `SENSOR_CHANGE` therapy event of the G6 source: the sensor start to write,
 * or null.
 *
 * The start is the transmitter's own session start, moved onto the phone clock with the
 * transmitter time of the same link. It is written once per session: a start within
 * [SAME_SESSION_MS] of the one already written is the same session (the phone-time estimate
 * moves by a few seconds from link to link). A start in the future, or older than the sensor
 * life plus a margin, is refused; such a value says the clock was not usable.
 */
object DexcomG6SensorChange {

    /** Two estimates of one start closer than this are the same session. */
    const val SAME_SESSION_MS: Long = 10L * 60L * 1000L

    /** Extra days past the sensor life that a start may still be. */
    const val MARGIN_DAYS: Long = 2L

    private const val DAY_MS: Long = 24L * 60L * 60L * 1000L

    /**
     * @param loggedAtMs the start already written, 0 when none.
     * @return the phone time of the start to write, or null.
     */
    fun startToLog(snapshot: G6StatusSnapshot?, nowMs: Long, loggedAtMs: Long): Long? {
        if (snapshot == null || !snapshot.hasSensorSession) return null
        val start = snapshot.sessionStartDexSeconds ?: return null
        val now = snapshot.transmitterTimeDexSeconds ?: return null
        val ageSeconds = now - start
        if (ageSeconds < 0L) return null
        val startMs = nowMs - ageSeconds * 1000L
        if (nowMs - startMs > (snapshot.effectiveSensorLifeDays + MARGIN_DAYS) * DAY_MS) return null
        if (loggedAtMs > 0L && abs(startMs - loggedAtMs) < SAME_SESSION_MS) return null
        return startMs
    }
}
