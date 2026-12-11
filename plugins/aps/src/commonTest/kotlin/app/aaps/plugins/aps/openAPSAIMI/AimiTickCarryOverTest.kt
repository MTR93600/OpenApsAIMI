package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.plugins.aps.openAPSAIMI.activity.EffortActivityBelief
import app.aaps.plugins.aps.openAPSAIMI.math.AimiTickPolicyMath
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientMode
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientModeOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStateSnapshot
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStrategyHint
import app.aaps.plugins.aps.openAPSAIMI.physio.UamHypothesisState
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleBelief
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Parity with dev_OAPSAIMI for the state a tick reads before it writes it.
 *
 * Runs on the JVM and on the iOS simulator: both phones must dose the same.
 */
class AimiTickCarryOverTest {

    private fun previousTick() = AimiTickWorkingState().apply {
        pkpdThrottleIntervalAdd = 5
        pkpdPreferTbrBoost = 1.15
        activityProtectionMode = true
        hourOfDay = 9
        cob = 40f
        basalaimi = 0.85f
        mealTime = true
        snackTime = true
        lastEventualBgSnapshot = 180.0
    }

    @Test
    fun `the PKPD interval add and TBR boost of the last tick are kept`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        assertEquals(5, next.pkpdThrottleIntervalAdd)
        assertEquals(1.15, next.pkpdPreferTbrBoost)
    }

    @Test
    fun `the UAM model has no default and a read before it is set throws`() {
        // The error of a read of an unset `lateinit` value is `UninitializedPropertyAccessException`. The JVM
        // compiler takes that name here, the Kotlin/Native compiler does not (tried on 2026-12-11,
        // `compileTestKotlinIosSimulatorArm64`): "Cannot access 'class UninitializedPropertyAccessException :
        // RuntimeException': it is internal in file." So the test names its parent, which every target takes.
        val error = assertFailsWith<RuntimeException> { AimiTickWorkingState().uamPredictor }

        assertTrue("uamPredictor" in error.message.orEmpty(), "the error does not name the value: ${error.message}")
    }

    @Test
    fun `the UAM model of the last tick is not kept so each tick must set its own`() {
        val previous = previousTick().apply { uamPredictor = AimiUamHandler.AimiUamPredictor { _, _, _ -> 0.3f } }
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previous, hourNow = 14)

        assertFailsWith<RuntimeException> { next.uamPredictor }
    }

    @Test
    fun `activity protection of the last tick reaches the scenario projection`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        assertTrue(next.activityProtectionMode)
    }

    @Test
    fun `the hour is the real hour from the start of the tick and not zero`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        // 14 h is day: the G6 BYODA check must not read the default 0 as night.
        assertEquals(14, next.hourOfDay)
    }

    @Test
    fun `the basal of the last tick reaches Harmonia instead of the 1 U per hour fallback`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        assertEquals(0.85f, next.basalaimi)
    }

    @Test
    fun `meal and snack modes of the last tick reach the early PKPD meal context`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        assertTrue(next.mealTime)
        assertTrue(next.snackTime)
    }

    @Test
    fun `a stale eventual BG is not carried over`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        assertEquals(0.0, next.lastEventualBgSnapshot)
    }

    @Test
    fun `carbs on board are not carried over`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previousTick(), hourNow = 14)

        // dev_OAPSAIMI never reset cob, which kept a stale value: a bug, not something to copy.
        assertEquals(0f, next.cob)
    }

    @Test
    fun `a first tick starts from the neutral values`() {
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(AimiTickWorkingState(), hourNow = 3)

        assertEquals(0, next.pkpdThrottleIntervalAdd)
        assertEquals(1.0, next.pkpdPreferTbrBoost)
        assertFalse(next.activityProtectionMode)
        assertEquals(0.0f, next.basalaimi)
        assertFalse(next.mealTime)
        assertEquals(3, next.hourOfDay)
    }

    // ---------------------------------------------------------------------------------------------
    // The serializable snapshots a replay compares: the carry-over and the causal state.
    // ---------------------------------------------------------------------------------------------

    private fun previousTickWithPatientState() = previousTick().apply {
        lastPatientState = PatientStateSnapshot(timestampMs = 1_700_000_000_000L, mealProb = 0.1 + 0.2, patternDominant = null)
        lastPatientModeDecision = PatientModeOrchestrator.Decision(
            mode = PatientMode.FAST_MEAL,
            confidence = 0.7,
            strategyHint = PatientStrategyHint.MEAL_SUPPORT,
            mealBias = 0.3,
            protectionBias = Double.NaN,
            userIntentConfidence = -0.0,
            reasonCodes = listOf("meal", "rise"),
        )
    }

    private fun causalState() = AimiCausalState().apply {
        lateFatRiseFlag = true
        hypoClearCandidateSince = 1_700_000_000_000L
        lastWCycleBelief = WCycleBelief.DISABLED
        riseFloorSpentU = 0.1 + 0.2
        lastEffortMemory = EffortActivityBelief.Memory(lastEffortMs = 5L, peakStepsPerMin = 92.5, effortMinutes = 12.0)
        lastUamHypothesisState = UamHypothesisState(mealProb = 1.0 / 3.0)
        lastAutodriveState = AutodriveState.ENGAGED
        pendingLegacyPrebolusUnit = 0.35f
        prebolusLatch.missAlertedAt["BF_P2"] = 1_700_000_300_000L
    }

    private fun roundTrip(json: JsonObject): JsonObject = Json.parseToJsonElement(json.toString()).jsonObject

    @Test
    fun `the carry-over snapshot holds the copied fields and not the hour`() {
        val names = previousTick().carryOverSnapshot().fields.values.keys

        assertEquals(
            setOf(
                "pkpdThrottleIntervalAdd", "pkpdPreferTbrBoost", "activityProtectionMode", "basalaimi",
                "lastPatientState", "lastPatientModeDecision", "mealTime", "snackTime",
            ),
            names,
        )
    }

    @Test
    fun `the carry-over snapshot of a tick and of the tick that took it over are the same`() {
        val previous = previousTickWithPatientState()
        val next = AimiTickWorkingState()
        next.takeCarryOverFrom(previous, hourNow = 14)

        assertNull(previous.carryOverSnapshot().firstDifference(next.carryOverSnapshot()))
    }

    @Test
    fun `the carry-over snapshot is the same after a JSON round trip`() {
        val snapshot = previousTickWithPatientState().carryOverSnapshot()

        val back = AimiCarryOverSnapshot.fromJson(roundTrip(snapshot.toJson()))

        assertEquals(snapshot, back)
        assertNull(snapshot.firstDifference(back))
        assertEquals(snapshot.fields.values.keys.toList(), back.fields.values.keys.toList())
    }

    @Test
    fun `firstDifference names the changed carry-over field`() {
        val base = previousTickWithPatientState().carryOverSnapshot()

        val otherBoost = previousTickWithPatientState().apply { pkpdPreferTbrBoost = 1.16 }
        assertEquals("pkpdPreferTbrBoost", base.firstDifference(otherBoost.carryOverSnapshot()))

        val otherMealProb = previousTickWithPatientState().apply {
            lastPatientState = lastPatientState?.copy(mealProb = 0.3)
        }
        // 0.1 + 0.2 is not 0.3: the snapshot keeps the bits, so the last digit counts.
        assertEquals("lastPatientState.mealProb", base.firstDifference(otherMealProb.carryOverSnapshot()))

        val noDecision = previousTickWithPatientState().apply { lastPatientModeDecision = null }
        assertEquals("lastPatientModeDecision", base.firstDifference(noDecision.carryOverSnapshot()))
        assertEquals("lastPatientModeDecision", noDecision.carryOverSnapshot().firstDifference(base))

        val oneMoreReason = previousTickWithPatientState().apply {
            lastPatientModeDecision = lastPatientModeDecision?.copy(reasonCodes = listOf("meal", "rise", "late"))
        }
        assertEquals("lastPatientModeDecision.reasonCodes.size", base.firstDifference(oneMoreReason.carryOverSnapshot()))
    }

    @Test
    fun `the causal state snapshot has all 28 fields of the causal state`() {
        val topLevelNames = AimiCausalState().exactSnapshot().fields.values.keys.map { it.substringBefore('.') }.distinct()

        assertEquals(
            listOf(
                "lateFatRiseFlag", "highBgOverrideUsed", "lastHypoBlockAt", "hypoClearCandidateSince",
                "lastHypoBelow70At", "lastBgRiseFastNightMs", "hyperDwellAboveHighBgSinceMs", "lastWCycleBelief",
                "riseFloorSpentU", "lastRiseFloorContributionMs", "lastEffortMemory", "lastPhysioLatentState",
                "lastUamHypothesisState", "slowCarbBudgetWindowMs", "slowCarbBudgetDeliveredU", "lastPostHypoOrdinal",
                "lastAutodriveState", "zeroBasalAccumulatedMinutes", "adaptiveMult", "prebolusLatch", "lastSmbMillis",
                "lastLegacyPrebolusMillis", "pendingLegacyPrebolusUnit", "pendingLegacyPrebolusExpiry",
                "mealAdvisorTrigger", "lastEstimatedCarbTimeMs", "lastEstimatedCarbsG", "reportMealModesActive",
            ),
            topLevelNames,
        )
    }

    @Test
    fun `the causal state snapshot is the same after a JSON round trip and for a copy of the state`() {
        val state = causalState()
        val snapshot = state.exactSnapshot()

        val back = AimiCausalStateSnapshot.fromJson(roundTrip(snapshot.toJson()))

        assertEquals(snapshot, back)
        assertNull(snapshot.firstDifference(back))
        assertNull(snapshot.firstDifference(state.snapshot().exactSnapshot()))
    }

    @Test
    fun `firstDifference names the changed causal state field`() {
        val base = causalState().exactSnapshot()

        // One step of the last bit of a Double is seen.
        val otherSpent = causalState().apply { riseFloorSpentU = 0.3 }
        assertEquals("riseFloorSpentU", base.firstDifference(otherSpent.exactSnapshot()))

        val otherPrebolus = causalState().apply { pendingLegacyPrebolusUnit = 0.36f }
        assertEquals("pendingLegacyPrebolusUnit", base.firstDifference(otherPrebolus.exactSnapshot()))

        // The latch is a part of the state: a stamp it holds only in memory is seen.
        val otherLatch = causalState().apply { prebolusLatch.firedAt["LUNCH_P1"] = 1_700_000_000_000L }
        assertEquals("prebolusLatch.firedAt.size", base.firstDifference(otherLatch.exactSnapshot()))
        // A copy of the state has its own latch: a change of the copy does not reach the state.
        val copied = otherLatch.snapshot().apply { prebolusLatch.firedAt.clear() }
        assertEquals(1, otherLatch.prebolusLatch.firedAt.size)
        assertNull(base.firstDifference(copied.exactSnapshot()))

        val otherAutodrive = causalState().apply { lastAutodriveState = AutodriveState.WATCHING }
        assertEquals("lastAutodriveState", base.firstDifference(otherAutodrive.exactSnapshot()))

        val noCycleBelief = causalState().apply { lastWCycleBelief = null }
        assertEquals("lastWCycleBelief", base.firstDifference(noCycleBelief.exactSnapshot()))

        val otherCycleDay = causalState().apply { lastWCycleBelief = WCycleBelief.DISABLED.copy(dayInCycle = 3) }
        assertEquals("lastWCycleBelief.dayInCycle", base.firstDifference(otherCycleDay.exactSnapshot()))

        val otherEffort = causalState().apply { lastEffortMemory = lastEffortMemory.copy(effortMinutes = 13.0) }
        assertEquals("lastEffortMemory.effortMinutes", base.firstDifference(otherEffort.exactSnapshot()))

        val otherUam = causalState().apply { lastUamHypothesisState = UamHypothesisState(mealProb = 0.3333) }
        assertEquals("lastUamHypothesisState.mealProb", base.firstDifference(otherUam.exactSnapshot()))
    }

    @Test
    fun `a NaN and a negative zero keep their bits in a snapshot`() {
        val nan = AimiCausalState().apply { adaptiveMult = Double.NaN }.exactSnapshot()
        val negativeZero = AimiCausalState().apply { adaptiveMult = -0.0 }.exactSnapshot()
        val zero = AimiCausalState().apply { adaptiveMult = 0.0 }.exactSnapshot()

        assertNull(nan.firstDifference(AimiCausalStateSnapshot.fromJson(roundTrip(nan.toJson()))))
        assertEquals("adaptiveMult", negativeZero.firstDifference(zero))
        assertEquals("f64:8000000000000000", negativeZero.fields.values["adaptiveMult"])
        assertEquals("f64:3ff0000000000000", AimiCausalState().exactSnapshot().fields.values["adaptiveMult"])
    }

    @Test
    fun `an SMB inside the loop interval is held and one after it is not`() {
        val now = 1_700_000_000_000L
        val twoMinutesAgo = now - 2 * 60_000L
        assertTrue(AimiTickPolicyMath.smbHeldByLoopInterval(0.3, twoMinutesAgo, intervalMinutes = 3, now = now))
        assertFalse(AimiTickPolicyMath.smbHeldByLoopInterval(0.3, twoMinutesAgo, intervalMinutes = 2, now = now))
        // The loop's 6 s tolerance: 3 min minus 5 s is already allowed.
        assertFalse(AimiTickPolicyMath.smbHeldByLoopInterval(0.3, now - 3 * 60_000L + 5_000L, intervalMinutes = 3, now = now))
        assertFalse(AimiTickPolicyMath.smbHeldByLoopInterval(0.0, twoMinutesAgo, intervalMinutes = 3, now = now))
        assertFalse(AimiTickPolicyMath.smbHeldByLoopInterval(0.3, lastBolusTime = 0L, intervalMinutes = 3, now = now))
    }

    @Test
    fun `an FCL note alone is a meal context`() {
        assertTrue(AimiTickPolicyMath.isMealContextActive(manualMealMode = false, fclNote = true, mealCobG = 0.0))
    }

    @Test
    fun `meal context from a meal mode or more than 5 g of carbs and not otherwise`() {
        assertTrue(AimiTickPolicyMath.isMealContextActive(manualMealMode = true, fclNote = false, mealCobG = 0.0))
        assertTrue(AimiTickPolicyMath.isMealContextActive(manualMealMode = false, fclNote = false, mealCobG = 5.1))
        assertFalse(AimiTickPolicyMath.isMealContextActive(manualMealMode = false, fclNote = false, mealCobG = 5.0))
    }
}
