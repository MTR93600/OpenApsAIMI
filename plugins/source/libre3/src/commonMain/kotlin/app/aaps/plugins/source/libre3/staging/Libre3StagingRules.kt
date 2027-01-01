package app.aaps.plugins.source.libre3.staging

import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.PromotionRejectReason

/**
 * The rules of the second sensor (pre-soak) of the Libre 3, as the Dexcom G7 driver has them (`DexcomG7Staging`). Pure,
 * so each rule has a test. SAFETY-CRITICAL: [switchRefusal] is the only rule for a switch, and [switchOffer] offers by
 * it, so no button promises what is refused.
 *
 * A Libre 3 counts its life from the NFC scan, so a pre-soak uses up sensor life. There is no settling time: the second
 * sensor is ready after [MIN_VALID_READINGS] readings that the driver would have stored.
 */
internal object Libre3StagingRules {

    /** Readings the second sensor must give before it is ready, and before the automatic switch may take it. */
    const val MIN_VALID_READINGS = 5

    /** Readings before the user may switch early: one, the first reading after the warm-up. */
    const val EARLY_MIN_VALID_READINGS = 1

    /** How recent the last reading must be for an early switch. A sensor that went silent must never take over. */
    const val EARLY_MAX_READING_AGE_MS = 20L * 60_000L

    /** How recent the last reading must be for any switch, by the user or automatic. */
    const val MAX_READING_AGE_MS = 30L * 60_000L

    /**
     * What the rules look at, read at one moment.
     *
     * @param present there is a second sensor.
     * @param failed the second sensor says that it has failed or ended. It cannot come back.
     * @param sensorInUseOut the sensor in use has failed or ended: it gives the loop no reading any more.
     * @param startMs the start of the second sensor, read from its store (0 = unknown).
     * @param validReadings the readings of the second sensor that the driver would have stored.
     * @param lastReadingAtMs the time of its last such reading, or null.
     */
    data class Facts(
        val present: Boolean,
        val failed: Boolean,
        val sensorInUseOut: Boolean,
        val startMs: Long,
        val validReadings: Int,
        val lastReadingAtMs: Long?,
    )

    /** The phase for the screens: no reading yet, some, or enough. */
    fun phase(facts: Facts): CgmSecondSensor.Phase = when {
        facts.validReadings <= 0                  -> CgmSecondSensor.Phase.WARMUP
        facts.validReadings < MIN_VALID_READINGS  -> CgmSecondSensor.Phase.SETTLING
        else                                      -> CgmSecondSensor.Phase.READY
    }

    /**
     * Why the second sensor must not replace the sensor in use now, or null when it may.
     *
     * @param allowEarly the user knowingly switches before the sensor is ready.
     * @param byAuto the automatic switch asks. Nobody looks at the sensor then, so it needs the full count of readings.
     */
    fun switchRefusal(facts: Facts, nowMs: Long, allowEarly: Boolean, byAuto: Boolean = false): PromotionRejectReason? {
        if (!facts.present) return PromotionRejectReason.STAGING_ABSENT
        // A sensor that says it has failed or ended must never replace the one that feeds the loop: its last reading can
        // still look fresh for a while after the failure.
        if (facts.failed) return PromotionRejectReason.STAGING_SENSOR_FAILED
        val minReadings = if (allowEarly && !byAuto) EARLY_MIN_VALID_READINGS else MIN_VALID_READINGS
        if (!facts.sensorInUseOut && facts.validReadings < minReadings) return PromotionRejectReason.STAGING_NO_VALID_GLUCOSE
        // The start comes from the store, not from the shown state: a sensor with no known start has no sample times.
        if (facts.startMs <= 0L) return PromotionRejectReason.STAGING_NOT_SETTLED
        // The sensor in use gives the loop nothing any more. The checks below protect a working sensor from a worse one,
        // so here they would only keep the loop without glucose. The readings of the second sensor go to the loop when
        // they come, as those of a new sensor started without a pre-soak do.
        if (facts.sensorInUseOut) return null
        val maxAge = if (allowEarly && !byAuto) EARLY_MAX_READING_AGE_MS else MAX_READING_AGE_MS
        if (!fresh(facts.lastReadingAtMs, nowMs, maxAge)) return PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE
        return null
    }

    /** How the user can switch now, or null when [switchRefusal] refuses it, the early way too. */
    fun switchOffer(facts: Facts, nowMs: Long): CgmSecondSensor.SwitchOffer? = when {
        switchRefusal(facts, nowMs, allowEarly = false) == null ->
            if (facts.sensorInUseOut) CgmSecondSensor.SwitchOffer.SENSOR_OUT else CgmSecondSensor.SwitchOffer.NORMAL
        switchRefusal(facts, nowMs, allowEarly = true) == null  -> CgmSecondSensor.SwitchOffer.EARLY
        else                                                    -> null
    }

    private fun fresh(atMs: Long?, nowMs: Long, maxAgeMs: Long): Boolean {
        if (atMs == null || atMs <= 0L) return false
        return nowMs - atMs in 0L until maxAgeMs
    }
}
