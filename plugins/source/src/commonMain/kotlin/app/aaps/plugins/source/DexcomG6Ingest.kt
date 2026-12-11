package app.aaps.plugins.source

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.plugins.dexcomg6.G6CgmDriver
import app.aaps.plugins.dexcomg6.G6GlucosePoint
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import kotlin.math.abs

/**
 * Maps a G6 glucose point onto a [GV] and drops the ones the loop must not see twice.
 *
 * The stored source is [SourceSensor.DEXCOM_G6_NATIVE]. That is the native G6 entry AIMI already
 * uses for lag compensation. A new entry would skip that compensation.
 *
 * The wall clock is the phone's clock minus how much older the point is than the transmitter
 * clock in the same snapshot. A point with no transmitter clock is dropped. Guessing "now" would
 * store a backfill reading at the wrong time.
 *
 * Dedup follows the ONE+ rule: the same transmitter time is one reading, and two wall times
 * closer than four minutes are one reading.
 */
object DexcomG6Ingest {

    const val DEDUP_WINDOW_MS: Long = 4L * 60L * 1000L

    /** A reading this far ahead of the phone clock is refused. */
    const val MAX_FUTURE_SECONDS: Long = 120L

    /** A reading older than the driver's backfill span, plus a short margin, is refused. */
    const val MAX_AGE_SECONDS: Long = G6CgmDriver.BACKFILL_SPAN_SECONDS + 120L

    const val SEED_WINDOW_MS: Long = MAX_AGE_SECONDS * 1000L

    private const val CAP: Int = 64

    private val lock = AapsLock()
    private val recentWall = ArrayDeque<Long>()
    private val recentDex = LinkedHashSet<Long>()

    /** Recent stored timestamps, so a restart does not insert the same hour again. */
    fun seed(recentWallMs: List<Long>) {
        lock.withLock {
            recentWall.clear()
            recentDex.clear()
            recentWallMs.takeLast(CAP).forEach { recentWall.addLast(it) }
        }
    }

    internal fun clearForTests() = seed(emptyList())

    /**
     * The arrow stored with the reading. The steps match the ONE+ ingest, so a G6 and a G7 with
     * the same rate get the same arrow.
     */
    fun trendArrow(rateMgDlPerMinute: Double?): TrendArrow = when {
        rateMgDlPerMinute == null -> TrendArrow.NONE
        rateMgDlPerMinute >= 3.0 -> TrendArrow.DOUBLE_UP
        rateMgDlPerMinute >= 2.0 -> TrendArrow.SINGLE_UP
        rateMgDlPerMinute >= 1.0 -> TrendArrow.FORTY_FIVE_UP
        rateMgDlPerMinute > -1.0 -> TrendArrow.FLAT
        rateMgDlPerMinute > -2.0 -> TrendArrow.FORTY_FIVE_DOWN
        rateMgDlPerMinute > -3.0 -> TrendArrow.SINGLE_DOWN
        else -> TrendArrow.DOUBLE_DOWN
    }

    /**
     * Phone time of a transmitter timestamp, or null when the age is not usable.
     */
    fun wallClockMs(pointDexSeconds: Long, transmitterDexSeconds: Long?, nowMs: Long): Long? {
        val transmitter = transmitterDexSeconds ?: return null
        val ageSeconds = transmitter - pointDexSeconds
        if (ageSeconds < -MAX_FUTURE_SECONDS || ageSeconds > MAX_AGE_SECONDS) return null
        return nowMs - ageSeconds * 1000L
    }

    /**
     * One reading for the database, or null when it must not be stored.
     * Warm-up and a value the parser already withheld (`mgDl == null`) are dropped.
     * A display-only flag with a real value is kept: that flag does not mean the number is false.
     */
    fun take(point: G6GlucosePoint, snapshot: G6StatusSnapshot, nowMs: Long): GV? {
        val mgdl = point.mgDl ?: return null
        if (snapshot.inWarmup) return null
        val wall = wallClockMs(point.timestampDexSeconds, snapshot.transmitterTimeDexSeconds, nowMs) ?: return null
        return lock.withLock {
            if (point.timestampDexSeconds in recentDex) return null
            for (prev in recentWall) {
                if (abs(prev - wall) < DEDUP_WINDOW_MS) return null
            }
            recentDex.add(point.timestampDexSeconds)
            recentWall.addLast(wall)
            while (recentDex.size > CAP) {
                val first = recentDex.first()
                recentDex.remove(first)
            }
            while (recentWall.size > CAP) recentWall.removeFirst()
            GV(
                timestamp = wall,
                value = mgdl.toDouble(),
                raw = null,
                noise = null,
                trendArrow = trendArrow(point.rateMgDlPerMinute),
                sourceSensor = SourceSensor.DEXCOM_G6_NATIVE,
            )
        }
    }
}
