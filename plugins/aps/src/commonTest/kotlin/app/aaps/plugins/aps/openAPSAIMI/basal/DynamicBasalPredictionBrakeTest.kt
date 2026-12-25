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
 * Measured over 18 h of real ticks (91 that commanded a rate), on the field the code reads, which is
 * `AimiRiskEnvelope.eventualTerminalMgdl` and NOT `rT.eventualBG`: the rule arms on 22 % of them and
 * removes 1.86 U of the 20.26 U commanded. The two ticks that drove the low are both caught.
 *
 * A first measurement said 14 % and 0.95 U. It used `rT.eventualBG`, which agrees with the envelope
 * on 86 % of ticks and sits up to 70 mg/dL above it on the rest. Measure the field the code reads.
 *
 * The narrower gate `eventual < target AND compositeMin < hypoThreshold` catches only one of the two,
 * and the wider gate `compositeMin < hypoThreshold` alone arms on 49 % of ticks and so separates
 * nothing. See [DynamicBasalController.CONTRADICTION_TARGET_MARGIN_MGDL] for the margin.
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

    /**
     * The margin is pinned between two bounds, not fitted. Both are written down here, because the
     * window is narrow and a later change to the constant has to respect them or say why not.
     */
    @Test
    fun theMarginKeepsTheRealSaveAndDropsTheThinOne() {
        // Observed on a device: eventual 98 against a target of 100. Two mg/dL, on a value that went
        // 96 -> 168 -> 124 -> 96 within twenty minutes. The margin must refuse this.
        assertFalse(cap(multiplier = 2.23, eventualBg = 98.0, targetBg = 100.0).wouldFire)
        // The tick this rule was written for: eventual 88 against a target of 96, eight mg/dL. The
        // margin must still catch it, which is what bounds it below 8.
        assertTrue(cap(multiplier = 5.13, eventualBg = 88.0, targetBg = 96.0).wouldFire)
    }

    @Test
    fun theMarginCanBeSweptByABench() {
        // Same tick, two margins: inside the window it fires, above it does not.
        val tight = DynamicBasalController.predictionContradictionCap(
            multiplier = 5.13, eventualBgMgdl = 88.0, targetBgMgdl = 96.0, targetMarginMgdl = 3.0,
        )
        val wide = DynamicBasalController.predictionContradictionCap(
            multiplier = 5.13, eventualBgMgdl = 88.0, targetBgMgdl = 96.0, targetMarginMgdl = 10.0,
        )
        assertTrue(tight.wouldFire)
        assertFalse(wide.wouldFire)
        assertTrue(DynamicBasalController.CONTRADICTION_TARGET_MARGIN_MGDL in 3.0..7.0)
    }

    @Test
    fun theLimitSitsJustAboveTwoSoABenchCanSweepIt() {
        assertFalse(cap(multiplier = DynamicBasalController.CONTRADICTION_MIN_MULTIPLIER, eventualBg = 80.0).wouldFire)
        assertTrue(cap(multiplier = DynamicBasalController.CONTRADICTION_MIN_MULTIPLIER + 0.01, eventualBg = 80.0).wouldFire)
    }
}
