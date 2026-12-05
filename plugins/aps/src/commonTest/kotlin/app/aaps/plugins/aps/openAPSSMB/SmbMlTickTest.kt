package app.aaps.plugins.aps.openAPSSMB

import app.aaps.core.interfaces.aps.Predictions
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSmbAdjuster
import app.aaps.core.interfaces.aps.ml.MlSmbAdjustment
import app.aaps.core.interfaces.aps.ml.MlSmbRequest
import app.aaps.core.interfaces.aps.ml.MlSmbValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The rules of the OpenAPS SMB host of the AIMI ML plugin (spec 6, rules A1, A2, A7, section 4.2) and
 * the max IOB headroom of [SmbMlTick.refineSmb].
 * The run level rules (one call per run, baseline, final SMB) are tested through DetermineBasalSMB in
 * `DetermineBasalSMBTest`.
 */
class SmbMlTickTest {

    @Test
    fun hostIdentityFollowsRulesA1AndA2() {
        assertEquals("OPENAPS_SMB", SmbMlTick.HOST_ID)
        assertTrue(SmbMlTick.HOST_ID.length <= 16)
        assertTrue(SmbMlTick.HOST_ID.all { it.code in 0x20..0x7E })
        assertEquals(1, SmbMlTick.HOST_BASELINE_VERSION)
    }

    // --- which curve gave eventualBG ---------------------------------------------------------------

    @Test
    fun iobWinsWhenNoOtherCurveTakesPart() {
        assertEquals(MlPredCurve.IOB, SmbMlTick.selectPredCurve(130.0, cobEnd = null, uamEnd = null))
    }

    @Test
    fun iobWinsWhenItIsTheHighest() {
        assertEquals(MlPredCurve.IOB, SmbMlTick.selectPredCurve(180.0, cobEnd = 150, uamEnd = 170))
    }

    @Test
    fun cobWinsWhenItsEndIsTheHighest() {
        assertEquals(MlPredCurve.COB, SmbMlTick.selectPredCurve(130.0, cobEnd = 200, uamEnd = 180))
        assertEquals(MlPredCurve.COB, SmbMlTick.selectPredCurve(130.0, cobEnd = 200, uamEnd = null))
    }

    @Test
    fun uamWinsWhenItsEndIsTheHighest() {
        assertEquals(MlPredCurve.UAM, SmbMlTick.selectPredCurve(130.0, cobEnd = 200, uamEnd = 210))
        assertEquals(MlPredCurve.UAM, SmbMlTick.selectPredCurve(130.0, cobEnd = null, uamEnd = 210))
    }

    @Test
    fun aTieKeepsTheOrderIobThenCobThenUam() {
        assertEquals(MlPredCurve.IOB, SmbMlTick.selectPredCurve(200.0, cobEnd = 200, uamEnd = 200))
        assertEquals(MlPredCurve.IOB, SmbMlTick.selectPredCurve(200.0, cobEnd = null, uamEnd = 200))
        assertEquals(MlPredCurve.COB, SmbMlTick.selectPredCurve(150.0, cobEnd = 200, uamEnd = 200))
    }

    // --- the +30 min point ---------------------------------------------------------------------------

    private val curve = listOf(100, 101, 102, 103, 104, 105, 106, 107)

    @Test
    fun predBg30IsTheSeventhPointOfTheChosenCurve() {
        val predictions = Predictions(IOB = curve, COB = curve.map { it + 50 }, UAM = curve.map { it + 100 })

        assertEquals(106.0, SmbMlTick.predBg30(predictions, MlPredCurve.IOB))
        assertEquals(156.0, SmbMlTick.predBg30(predictions, MlPredCurve.COB))
        assertEquals(206.0, SmbMlTick.predBg30(predictions, MlPredCurve.UAM))
    }

    @Test
    fun predBg30IsNullForACurveShorterThanSevenPoints() {
        assertNull(SmbMlTick.predBg30(Predictions(IOB = curve.take(6)), MlPredCurve.IOB))
        assertNotNull(SmbMlTick.predBg30(Predictions(IOB = curve.take(7)), MlPredCurve.IOB))
        assertNull(SmbMlTick.predBg30(Predictions(IOB = curve), MlPredCurve.COB))
        assertNull(SmbMlTick.predBg30(null, MlPredCurve.IOB))
    }

    // --- rule A7 -------------------------------------------------------------------------------------

    private fun answer(adjustmentU: Double, capU: Double) = MlSmbAdjustment(adjustmentU = adjustmentU, capU = capU, modelId = "test")

    /** A baseline large enough that the 50 % bound does not matter. */
    private val bigBaselineU = 1.0

    @Test
    fun anAdjustmentWithinItsCapIsUsed() {
        assertNull(SmbMlTick.rejectReason(answer(0.05, 0.05), bigBaselineU))
        assertNull(SmbMlTick.rejectReason(answer(-0.05, 0.05), bigBaselineU))
        assertNull(SmbMlTick.rejectReason(answer(0.0, 0.0), bigBaselineU))
        assertNull(SmbMlTick.rejectReason(answer(0.15, 0.15), bigBaselineU))
    }

    @Test
    fun aCapAbove015IsIgnoredEvenAsTheRiseExtension() {
        // This host does not accept the 0.50 U extension for a fast rise.
        assertNotNull(SmbMlTick.rejectReason(answer(0.30, 0.30), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.50, 0.50), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.10, 0.16), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.10, 0.51), bigBaselineU))
    }

    @Test
    fun anAdjustmentAboveItsCapIsIgnored() {
        assertNotNull(SmbMlTick.rejectReason(answer(0.06, 0.05), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(-0.06, 0.05), bigBaselineU))
    }

    @Test
    fun anAdjustmentAboveHalfTheBaselineIsIgnored() {
        assertNull(SmbMlTick.rejectReason(answer(0.05, 0.15), 0.10))
        assertNull(SmbMlTick.rejectReason(answer(-0.05, 0.15), 0.10))
        assertNotNull(SmbMlTick.rejectReason(answer(0.06, 0.15), 0.10))
        assertNotNull(SmbMlTick.rejectReason(answer(-0.06, 0.15), 0.10))
    }

    @Test
    fun aLargeAnswerOnANearZeroBaselineIsIgnored() {
        assertNotNull(SmbMlTick.rejectReason(answer(0.50, 0.50), 0.01))
        assertNotNull(SmbMlTick.rejectReason(answer(0.15, 0.15), 0.025))
        assertNotNull(SmbMlTick.rejectReason(answer(0.01, 0.15), 0.01))
    }

    @Test
    fun aBrokenAnswerIsIgnored() {
        assertNotNull(SmbMlTick.rejectReason(answer(Double.NaN, 0.05), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.01, Double.POSITIVE_INFINITY), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.0, -0.01), bigBaselineU))
        assertNotNull(SmbMlTick.rejectReason(answer(0.0, 0.05), Double.NaN))
    }

    // --- refineSmb: A7 and the max IOB headroom --------------------------------------------------------

    /** Answers [answer] to each `adjust`. */
    private class FixedAdjuster(private val answer: MlSmbAdjustment?) : MlSmbAdjuster {

        val requests = mutableListOf<MlSmbRequest>()

        override fun adjust(request: MlSmbRequest): MlSmbAdjustment? {
            requests.add(request)
            return answer
        }

        override fun predictValue(request: MlSmbRequest): MlSmbValue? = null

        override fun reportFinal(hostId: String, timestamp: Long, finalSmbU: Double?) = Unit
    }

    private fun rt() = RT(runningDynamicIsf = false, timestamp = 1_000L, consoleError = mutableListOf())

    private fun refine(answer: MlSmbAdjustment?, baselineU: Double, iobHeadroomU: Double, rT: RT = rt()): Double =
        SmbMlTick(FixedAdjuster(answer), insulinEndHours = 5.0).refineSmb(baselineU, iobHeadroomU, rT)

    @Test
    fun theDocumentedMaxIobCaseGivesNoSmbAboveTheHeadroom() {
        // iob 2.95 and max_iob 3.0: headroom 0.05 U, oref baseline 0.025 U. The answer +0.15 U (cap 0.15)
        // would make 0.175 U and take IOB to 3.125 U. It is above 50 % of the baseline, so it is ignored.
        val rT = rt()

        val refinedU = refine(answer(0.15, 0.15), baselineU = 0.025, iobHeadroomU = 3.0 - 2.95, rT = rT)

        assertEquals(0.025, refinedU)
        assertTrue(refinedU <= 3.0 - 2.95)
        assertTrue(rT.consoleError!!.joinToString(" ").contains("ignored"))
    }

    @Test
    fun anAnswerThatPassesA7IsStillCutToTheHeadroom() {
        // 0.10 + 0.05 = 0.15 passes A7 (0.05 <= cap and <= 50 % of 0.10), but only 0.12 U fit under max_iob.
        val rT = rt()

        assertEquals(0.12, refine(answer(0.05, 0.15), baselineU = 0.10, iobHeadroomU = 0.12, rT = rT))
        assertTrue(rT.consoleError!!.joinToString(" ").contains("headroom"))
    }

    @Test
    fun theHeadroomNeverGoesBelowZero() {
        assertEquals(0.0, refine(answer(0.05, 0.15), baselineU = 0.10, iobHeadroomU = -0.2))
        assertEquals(0.0, refine(answer(0.05, 0.15), baselineU = 0.10, iobHeadroomU = Double.NaN))
    }

    @Test
    fun anAnswerWithinTheHeadroomIsNotChanged() {
        assertEquals(0.15, refine(answer(0.05, 0.15), baselineU = 0.10, iobHeadroomU = 1.0), 1e-12)
        assertEquals(0.05, refine(answer(-0.05, 0.15), baselineU = 0.10, iobHeadroomU = 1.0), 1e-12)
    }

    @Test
    fun noAnswerKeepsTheBaselineEvenAboveTheHeadroom() {
        // The no-answer path must stay exactly oref: the headroom is applied only to an adjusted SMB.
        assertEquals(0.30, refine(null, baselineU = 0.30, iobHeadroomU = 0.10))
    }

    @Test
    fun aRejectedAnswerKeepsTheBaselineAndIsLogged() {
        val rT = rt()

        assertEquals(1.0, refine(answer(0.30, 0.30), baselineU = 1.0, iobHeadroomU = 5.0, rT = rT))
        assertTrue(rT.consoleError!!.joinToString(" ").contains("above 0.15 U"))
    }

    // --- bgTimestamp ---------------------------------------------------------------------------------

    @Test
    fun withoutAGlucoseStatusBgTimestampIsTheTickTime() {
        val adjuster = FixedAdjuster(null)

        SmbMlTick(adjuster, insulinEndHours = 5.0).refineSmb(0.10, 1.0, rt())

        assertEquals(1_000L, adjuster.requests.single().bgTimestamp)
        assertEquals(1_000L, adjuster.requests.single().timestamp)
    }

    // --- meal signal and head mode (spec 7) ------------------------------------------------------------

    @Test
    fun withoutMealDataTheMealSignalIsUnknownNotNoMeal() {
        val adjuster = FixedAdjuster(null)

        SmbMlTick(adjuster, insulinEndHours = 5.0).refineSmb(0.10, 1.0, rt())

        val request = adjuster.requests.single()
        assertNull(request.mealSignal)
        assertNull(request.mealSignalAgeMin)
        assertEquals(MlHeadMode.RESIDUAL, request.headMode)
        assertFalse(request.stepsAvailable)
    }

    @Test
    fun noCarbsEntryGivesTheWindowValue() {
        assertEquals(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = 0L, tickMs = TICK))
    }

    @Test
    fun theCarbsAgeIsCutToWholeMinutes() {
        assertEquals(0, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK, tickMs = TICK))
        assertEquals(44, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK - 45 * MINUTE + 1, tickMs = TICK))
        assertEquals(119, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK - 119 * MINUTE - 59_000L, tickMs = TICK))
    }

    @Test
    fun carbsOf120MinutesOrMoreAreNoMealSignal() {
        assertEquals(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK - 120 * MINUTE, tickMs = TICK))
        assertEquals(MlSmbRequest.MEAL_SIGNAL_WINDOW_MIN, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK - 5 * 60 * MINUTE, tickMs = TICK))
    }

    @Test
    fun carbsJustAfterTheTickAreZeroMinutesOld() {
        assertEquals(0, SmbMlTick.carbsMealSignalAgeMin(lastCarbTime = TICK + 5_000L, tickMs = TICK))
    }

    private companion object {

        const val MINUTE = 60_000L
        const val TICK = 1_700_000_000_000L
    }
}
