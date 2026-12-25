package app.aaps.plugins.aps.openAPSAIMI.basal

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The prediction-contradiction brake of [DynamicBasalController].
 *
 * The defect it answers, read from a real device log on 2026-12-25. On one tick the engine wrote
 * its own numbers as `eventualBG 88, targetBG 96` - it expected to end **under** target - and the
 * controller still asked for 5.13 times the profile basal, which the ceiling turned into 4.00 U/h.
 * [DynamicBasalController.calculateDynamicRate] reads only glucose and speed, so the prediction the
 * same tick had already computed never reached the part that sets the dose.
 *
 * The brake is a **consistency** rule, not a forecast rule. It does not ask whether the prediction
 * is right. It says: while your own prediction ends under target, do not give more basal than the
 * profile asks for. That matters, because the prediction curves of this system have no demonstrated
 * skill, so a rule that trusted them would be worth little.
 *
 * Measured over 18 h of real ticks (91 that commanded a rate): the rule arms on 14 % of them and
 * removes 0.95 U of the 20.26 U commanded. The two ticks that drove the low are both caught. The narrower gate `eventual < target AND compositeMin < hypoThreshold` catches only one
 * of the two, and the wider gate `compositeMin < hypoThreshold` alone arms on 49 % of ticks and so
 * does not separate anything.
 */
class DynamicBasalPredictionBrakeTest {

    private fun cap(multiplier: Double, eventualBg: Double?, targetBg: Double = 100.0) =
        DynamicBasalController.predictionContradictionCap(
            multiplier = multiplier,
            eventualBgMgdl = eventualBg,
            targetBgMgdl = targetBg,
        )

    @Test
    fun theTickThatDroveTheMorningLowIsCaught() {
        // 07:04 local: eventualBG 88 against a target of 96, multiplier 5.13.
        val r = cap(multiplier = 5.13, eventualBg = 88.0, targetBg = 96.0)
        assertTrue(r.wouldFire)
        assertEquals(1.0, r.multiplier)
    }

    @Test
    fun anAmplifierIsLeftAloneWhenThePredictionAgreesWithIt() {
        // The prediction ends above target: asking for more basal is not a contradiction.
        val r = cap(multiplier = 5.13, eventualBg = 180.0)
        assertFalse(r.wouldFire)
        assertEquals(5.13, r.multiplier)
    }

    @Test
    fun aSmallMultiplierIsLeftAloneEvenWhenThePredictionEndsLow() {
        // Below the limit there is no amplification worth removing, and cutting here would take
        // basal away from ticks that already give very little.
        val r = cap(multiplier = 1.8, eventualBg = 60.0)
        assertFalse(r.wouldFire)
        assertEquals(1.8, r.multiplier)
    }

    @Test
    fun theBrakeNeverRaisesTheMultiplier() {
        // A braking tick asks for less than the profile basal. The rule must not lift it back to 1.0.
        val r = cap(multiplier = 0.0, eventualBg = 60.0)
        assertFalse(r.wouldFire)
        assertEquals(0.0, r.multiplier)
    }

    @Test
    fun aMissingOrBrokenPredictionLeavesTheMultiplierUntouched() {
        assertEquals(5.0, cap(multiplier = 5.0, eventualBg = null).multiplier)
        assertFalse(cap(multiplier = 5.0, eventualBg = null).wouldFire)
        assertEquals(5.0, cap(multiplier = 5.0, eventualBg = Double.NaN).multiplier)
        assertEquals(5.0, cap(multiplier = 5.0, eventualBg = Double.POSITIVE_INFINITY).multiplier)
    }

    @Test
    fun theLimitSitsJustAboveTwoSoABenchCanSweepIt() {
        assertFalse(cap(multiplier = DynamicBasalController.CONTRADICTION_MIN_MULTIPLIER, eventualBg = 80.0).wouldFire)
        assertTrue(cap(multiplier = DynamicBasalController.CONTRADICTION_MIN_MULTIPLIER + 0.01, eventualBg = 80.0).wouldFire)
    }
}
