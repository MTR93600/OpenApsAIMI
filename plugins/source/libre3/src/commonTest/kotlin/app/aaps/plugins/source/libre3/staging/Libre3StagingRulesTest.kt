package app.aaps.plugins.source.libre3.staging

import app.aaps.core.interfaces.source.CgmSecondSensor
import app.aaps.core.interfaces.source.PromotionRejectReason
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The rules of the switch to the second sensor. SAFETY-CRITICAL: they decide which sensor feeds the loop. */
class Libre3StagingRulesTest {

    private companion object {

        const val MINUTE = 60_000L
        const val NOW = 1_777_216_508_000L
    }

    private fun facts(
        present: Boolean = true,
        failed: Boolean = false,
        sensorInUseOut: Boolean = false,
        startMs: Long = NOW - 3 * 60 * MINUTE,
        validReadings: Int = 5,
        lastReadingAgoMs: Long? = MINUTE,
    ) = Libre3StagingRules.Facts(present, failed, sensorInUseOut, startMs, validReadings, lastReadingAgoMs?.let { NOW - it })

    private fun refusal(facts: Libre3StagingRules.Facts, early: Boolean = false, auto: Boolean = false) =
        Libre3StagingRules.switchRefusal(facts, NOW, allowEarly = early, byAuto = auto)

    @Test
    fun aReadySensorWithARecentReadingMaySwitch() {
        assertNull(refusal(facts()))
        assertEquals(CgmSecondSensor.SwitchOffer.NORMAL, Libre3StagingRules.switchOffer(facts(), NOW))
        assertEquals(CgmSecondSensor.Phase.READY, Libre3StagingRules.phase(facts()))
    }

    @Test
    fun theSensorIsReadyAfterFiveReadings() {
        assertEquals(CgmSecondSensor.Phase.WARMUP, Libre3StagingRules.phase(facts(validReadings = 0)))
        assertEquals(CgmSecondSensor.Phase.SETTLING, Libre3StagingRules.phase(facts(validReadings = 4)))
        assertEquals(PromotionRejectReason.STAGING_NO_VALID_GLUCOSE, refusal(facts(validReadings = 4)))
    }

    @Test
    fun anEarlySwitchNeedsOneReadingNoOlderThanTwentyMinutes() {
        assertNull(refusal(facts(validReadings = 1), early = true))
        assertEquals(CgmSecondSensor.SwitchOffer.EARLY, Libre3StagingRules.switchOffer(facts(validReadings = 1), NOW))
        assertEquals(PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE, refusal(facts(validReadings = 1, lastReadingAgoMs = 20 * MINUTE), early = true))
        assertEquals(PromotionRejectReason.STAGING_NO_VALID_GLUCOSE, refusal(facts(validReadings = 0), early = true))
    }

    /** Nobody looks at the sensor when the automatic switch asks: it needs the full count, early or not. */
    @Test
    fun theAutomaticSwitchNeedsTheFullCount() {
        assertEquals(PromotionRejectReason.STAGING_NO_VALID_GLUCOSE, refusal(facts(validReadings = 1), early = true, auto = true))
    }

    @Test
    fun aSilentSensorNeverTakesOver() {
        assertEquals(PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE, refusal(facts(lastReadingAgoMs = 30 * MINUTE)))
        assertEquals(PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE, refusal(facts(lastReadingAgoMs = null)))
        assertNull(Libre3StagingRules.switchOffer(facts(lastReadingAgoMs = 30 * MINUTE), NOW))
    }

    @Test
    fun aFailedOrMissingSensorIsRefused() {
        assertEquals(PromotionRejectReason.STAGING_SENSOR_FAILED, refusal(facts(failed = true)))
        assertEquals(PromotionRejectReason.STAGING_SENSOR_FAILED, refusal(facts(failed = true, sensorInUseOut = true)))
        assertEquals(PromotionRejectReason.STAGING_ABSENT, refusal(facts(present = false)))
        assertEquals(PromotionRejectReason.STAGING_NOT_SETTLED, refusal(facts(startMs = 0)))
    }

    /** The sensor in use gives the loop nothing: the second one takes over at once, with no reading yet. */
    @Test
    fun aSensorInUseThatIsOutLetsTheSecondOneTakeOver() {
        val out = facts(sensorInUseOut = true, validReadings = 0, lastReadingAgoMs = null)
        assertNull(refusal(out))
        assertEquals(CgmSecondSensor.SwitchOffer.SENSOR_OUT, Libre3StagingRules.switchOffer(out, NOW))
    }
}
