package app.aaps.plugins.source.libre3

import app.aaps.core.data.model.GV
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.toSampleOrNull

/**
 * What of a Libre 3 reading reaches the database, and so the loop (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section B).
 *
 * A reading is stored only when `toSampleOrNull` accepts it: a number the sensor measures (40 to 500 mg/dL, never a
 * "low" or "high" cut to 39 or 501), good quality, a good sensor state, past the warm-up and before the end of life, a
 * known start, and not more than 2 minutes in the future. Its time is the sensor's time (start + life counter).
 */
internal object Libre3Readings {

    /**
     * The value to store, or null when the reading is not one.
     *
     * @param wearMinutes the life of the sensor to use now, see `Libre3SensorStore.extendWearIfStillAlive`
     * @param lastLifeCount the highest life counter already stored, or -1. A reading that is not newer is stored once
     *   only (B4), also after an app restart.
     */
    fun glucoseValueOf(reading: Libre3GlucoseReading, identity: Libre3SensorIdentity, wearMinutes: Int, nowMs: Long, lastLifeCount: Int): GV? {
        if (lastLifeCount >= 0 && reading.lifeCount <= lastLifeCount) return null
        val sample = reading.toSampleOrNull(
            activatedAtMs = identity.activatedAtMs,
            wearMinutes = wearMinutes.takeIf { it > 0 },
            nowMs = nowMs,
            warmupMinutes = identity.warmupMinutes,
        ) ?: return null
        return GV(
            timestamp = sample.timestampMs,
            raw = null,
            value = sample.mgdl,
            trendArrow = TrendArrow.fromString(sample.trendArrowRaw),
            noise = null,
            sourceSensor = SourceSensor.LIBRE_3
        )
    }

    /** The insertion time to record as the sensor change (B5): the start of the sensor, or null when it is 0 or in the future. */
    fun sensorInsertionTime(identity: Libre3SensorIdentity, nowMs: Long): Long? =
        identity.activatedAtMs.takeIf { it in 1..nowMs }
}
