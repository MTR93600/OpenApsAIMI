package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.AimiClockSource
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineGateSettings
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The physiology multipliers are a pure function ([PhysioMultiplierRules.decide]). These tests pin
 * each branch with numbers worked out by hand, and compare the function with the arithmetic of
 * the old `getMultipliers` ([LegacyPhysioMultipliers]) on a grid of inputs, bit for bit.
 */
class PhysioMultiplierRulesTest {

    private val now = 1_700_000_000_000L

    /** The default values of the six gate preferences. */
    private val defaultGate = CosineGateSettings(
        enabled = true,
        minDataQuality = 0.3,
        alpha = 2.0,
        minSensitivity = 0.7,
        maxSensitivity = 1.3,
        maxPeakShiftMinutes = 15,
    )
    private val gateOff = defaultGate.copy(enabled = false)

    /** A valid snapshot of a person at rest. */
    private val rest = HealthContextSnapshot(hrNow = 64, rhrResting = 58, timestamp = now, confidence = 0.8, source = "test", isValid = true)

    private val neutralContext = PhysioContextMTR(timestamp = 0L, validUntil = 0L)

    private fun context(state: PhysioStateMTR, confidence: Double = 0.7): PhysioContextMTR =
        PhysioContextMTR(state = state, confidence = confidence, timestamp = now, validUntil = now + 1L)

    private fun decide(
        bg: Double = 140.0,
        delta: Double? = 1.0,
        recentHypo: Boolean = false,
        snapshot: HealthContextSnapshot = rest,
        context: PhysioContextMTR = neutralContext,
        gate: CosineGateSettings = gateOff,
    ): PhysioMultiplierDecision = PhysioMultiplierRules.decide(
        currentBG = bg,
        currentDelta = delta,
        iob = 0.0,
        cob = 0.0,
        recentHypo = recentHypo,
        snapshot = snapshot,
        context = context,
        gate = gate,
        nowMs = now,
    )

    @Test
    fun aPersonAtRestWithANeutralContextGetsNeutralMultipliers() {
        val decision = decide()

        assertTrue(decision.multipliers.isNeutral())
        assertNull(decision.trace.vetoReason)
        assertEquals(now, decision.trace.timestamp)
        assertEquals("Semantic+Tactical+CGate", decision.trace.source)
    }

    @Test
    fun glucoseUnderEightyStopsEverythingFirst() {
        // Also with a snapshot that would brake and a recent hypoglycemia: the glucose check is first.
        val decision = decide(bg = 79.9, recentHypo = true, snapshot = rest.copy(stepsLast15m = 2_000))

        assertEquals(PhysioMultipliersMTR.NEUTRAL, decision.multipliers)
        assertEquals("bg_below_min_threshold", decision.trace.vetoReason)
        assertEquals("UNKNOWN", decision.trace.physioState)
        assertTrue(decision.logLines.first().warning)
        assertTrue(PhysioMultiplierRules.bgTooLow(79.9))
        assertFalse(PhysioMultiplierRules.bgTooLow(80.0))
    }

    @Test
    fun glucoseOfExactlyEightyIsNotTooLow() {
        assertNull(decide(bg = 80.0).trace.vetoReason)
    }

    @Test
    fun aRecentHypoglycemiaStopsTheMultipliers() {
        val decision = decide(recentHypo = true, snapshot = rest.copy(stepsLast15m = 2_000), context = context(PhysioStateMTR.STRESS_DETECTED))

        assertEquals(PhysioMultipliersMTR.NEUTRAL, decision.multipliers)
        assertEquals("recent_hypoglycemia", decision.trace.vetoReason)
        assertEquals("UNKNOWN", decision.trace.physioState)
        assertEquals(0.0, decision.trace.physioConfidence)
    }

    @Test
    fun aSnapshotThatIsNotValidGivesNeutralAndKeepsTheContextInTheTrace() {
        val decision = decide(snapshot = rest.copy(stepsLast15m = 2_000, isValid = false), context = context(PhysioStateMTR.STRESS_DETECTED, confidence = 0.9))

        assertEquals(PhysioMultipliersMTR.NEUTRAL, decision.multipliers)
        assertEquals("invalid_snapshot", decision.trace.vetoReason)
        assertEquals("STRESS_DETECTED", decision.trace.physioState)
        assertEquals(0.9, decision.trace.physioConfidence)
    }

    @Test
    fun theInputWithNoHealthDataGivesNeutral() {
        val noData = AimiPhysioInput.noData()
        val decision = decide(snapshot = noData.snapshot, context = noData.context, gate = defaultGate)

        assertEquals(PhysioMultipliersMTR.NEUTRAL, decision.multipliers)
        assertEquals("invalid_snapshot", decision.trace.vetoReason)
    }

    @Test
    fun aSnapshotConfidenceUnderOneHalfGivesNeutral() {
        val decision = decide(snapshot = rest.copy(stepsLast15m = 2_000, confidence = 0.49))

        assertEquals(PhysioMultipliersMTR.NEUTRAL, decision.multipliers)
        assertEquals("snapshot_confidence_below_threshold", decision.trace.vetoReason)
        // This branch writes the confidence of the snapshot, not of the context.
        assertEquals(0.49, decision.trace.physioConfidence)
        assertNull(decide(snapshot = rest.copy(confidence = 0.5)).trace.vetoReason)
    }

    @Test
    fun aWalkBrakesToTheCaps() {
        // 501 to 1000 steps in 15 minutes: brake 0.85. Basal 0.85, SMB 0.85 held at its cap 0.90,
        // ISF 1 / 0.85 = 1.176 held at its cap 1.15.
        val multipliers = decide(snapshot = rest.copy(stepsLast15m = 501)).multipliers

        assertEquals(0.85, multipliers.basalFactor)
        assertEquals(0.90, multipliers.smbFactor)
        assertEquals(1.15, multipliers.isfFactor)
        assertEquals(0.90, multipliers.reactivityFactor)
        assertEquals("ActBrake:0.85 + CAPPED", multipliers.appliedCaps)
        assertTrue(decide(snapshot = rest.copy(stepsLast15m = 500)).multipliers.isNeutral())
    }

    @Test
    fun sportBrakesHarderButTheCapsHoldTheSameValues() {
        // More than 1000 steps: brake 0.70. Every factor ends on its cap.
        val decision = decide(snapshot = rest.copy(stepsLast15m = 1_001))

        assertEquals(0.85, decision.multipliers.basalFactor)
        assertEquals(0.90, decision.multipliers.smbFactor)
        assertEquals(1.15, decision.multipliers.isfFactor)
        assertEquals("ActBrake:0.70 + CAPPED", decision.multipliers.appliedCaps)
        assertEquals(0.85, decision.trace.basalFactor)
        assertTrue(decision.logLines.any { it.warning && it.text.contains("Safety caps applied") })
    }

    @Test
    fun aSleepDebtOverNinetyMinutesBrakesALittle() {
        val multipliers = decide(snapshot = rest.copy(sleepDebtMinutes = 91)).multipliers

        assertEquals(0.95, multipliers.basalFactor)
        assertEquals(0.95, multipliers.smbFactor)
        assertEquals((1.0 / 0.95).toRawBits(), multipliers.isfFactor.toRawBits())
        assertEquals("SleepDebt:0.95", multipliers.appliedCaps)
        assertTrue(decide(snapshot = rest.copy(sleepDebtMinutes = 90)).multipliers.isNeutral())
    }

    @Test
    fun theContextStateBrakes() {
        val recovery = decide(context = context(PhysioStateMTR.RECOVERY_NEEDED)).multipliers
        val stress = decide(context = context(PhysioStateMTR.STRESS_DETECTED)).multipliers
        val infection = decide(context = context(PhysioStateMTR.INFECTION_RISK)).multipliers

        assertEquals(0.9, recovery.basalFactor)
        assertEquals(0.9, recovery.smbFactor)
        assertEquals((1.0 / 0.9).toRawBits(), recovery.isfFactor.toRawBits())
        assertEquals(0.7, recovery.confidence)
        assertEquals(0.85, stress.basalFactor)
        assertEquals(0.90, stress.smbFactor)
        assertEquals(1.15, stress.isfFactor)
        assertEquals(stress.copy(appliedCaps = ""), infection.copy(appliedCaps = ""))
        assertTrue(decide(context = context(PhysioStateMTR.OPTIMAL)).multipliers.isNeutral())
    }

    @Test
    fun theStrongestBrakeWinsAndBrakesAreNotMultiplied() {
        // Stress 0.8, walk 0.85 and sleep debt 0.95 together are 0.8, not their product.
        val decision = decide(
            snapshot = rest.copy(stepsLast15m = 600, sleepDebtMinutes = 120),
            context = context(PhysioStateMTR.STRESS_DETECTED),
        )

        assertEquals(0.85, decision.multipliers.basalFactor)
        assertEquals("RiskAv:0.80, ActBrake:0.85, SleepDebt:0.95 + CAPPED", decision.multipliers.appliedCaps)
    }

    @Test
    fun theCosineGateOnlyMovesIsf() {
        // A fall while walking fast is the activity kernel: the gate raises the ISF factor.
        val walking = rest.copy(stepsLast15m = 400, hrNow = 110)
        val off = decide(delta = -6.0, snapshot = walking, gate = gateOff).multipliers
        val on = decide(delta = -6.0, snapshot = walking, gate = defaultGate).multipliers

        assertTrue(off.isNeutral())
        assertTrue(on.isfFactor > 1.0)
        assertTrue(on.isfFactor <= 1.15)
        assertEquals(1.0, on.basalFactor)
        assertEquals(1.0, on.smbFactor)
        assertTrue(on.detailedReason.startsWith("🌀 CGate: "))
    }

    @Test
    fun aGateWithALowDataQualityDoesNothing() {
        val walking = rest.copy(stepsLast15m = 400, hrNow = 110)
        val strict = decide(delta = -6.0, snapshot = walking, gate = defaultGate.copy(minDataQuality = 0.9)).multipliers

        assertEquals(1.0, strict.isfFactor)
        assertTrue(strict.detailedReason.contains("Low Quality"))
    }

    @Test
    fun theCapsKeepThePeakShiftAndTheRelevanceOfTheGate() {
        // Stress with a rise is the stress kernel, which shifts the peak and carries a relevance.
        // The hard caps used to REBUILD the result with a constructor that named 8 of the 12 fields,
        // so both of these fell back to their default here. `applyHardCaps` now uses `copy`, so a
        // field it does not cap survives. This is a defect in the function itself - naming a subset
        // of a data class's fields - and not the cause of any measured outage: the belief leaf that
        // reads the relevance is gated by the trajectory guard's own key, which the 2026-12-21
        // export shows directly.
        val decision = decide(delta = 4.0, context = context(PhysioStateMTR.STRESS_DETECTED), gate = defaultGate)

        assertTrue(
            decision.multipliers.peakShiftMinutes != 0 || decision.multipliers.trajectoryRelevanceScore > 0.0,
            "the gate ran, so at least one of its two outputs must survive the caps",
        )
        assertTrue(decision.multipliers.trajectoryRelevanceScore > 0.0)
    }

    @Test
    fun theFunctionReadsNoClock() {
        // The first use of these classes in a process reads the clock once, for their constants.
        HealthContextSnapshot.EMPTY
        PhysioContextMTR.NEUTRAL
        var clockReads = 0
        AimiClockSource.overrideSource = {
            clockReads++
            now
        }
        try {
            decide(bg = 70.0)
            decide(recentHypo = true)
            decide(snapshot = rest.copy(isValid = false))
            decide(snapshot = rest.copy(stepsLast15m = 1_200), context = context(PhysioStateMTR.STRESS_DETECTED), gate = defaultGate)

            assertEquals(0, clockReads)
        } finally {
            AimiClockSource.overrideSource = null
        }
    }

    @Test
    fun theSameInputsGiveTheSameResult() {
        val snapshot = rest.copy(stepsLast15m = 700, sleepDebtMinutes = 100, hrNow = 118)
        val first = decide(delta = -3.0, snapshot = snapshot, context = context(PhysioStateMTR.RECOVERY_NEEDED), gate = defaultGate)
        val second = decide(delta = -3.0, snapshot = snapshot, context = context(PhysioStateMTR.RECOVERY_NEEDED), gate = defaultGate)

        assertEquals(first, second)
    }

    @Test
    fun onEveryInputOfTheGridTheResultIsTheOneOfTheOldFunction() {
        val glucose = listOf(60.0, 79.9, 80.0, 112.0, 250.0)
        val deltas = listOf(null, -12.0, -3.0, 0.0, 2.5, 11.0)
        val snapshots = listOf(
            AimiPhysioInput.noData().snapshot,
            rest.copy(isValid = false, stepsLast15m = 1_500),
            rest.copy(confidence = 0.4, stepsLast15m = 1_500),
            rest.copy(confidence = 0.5),
            rest,
            rest.copy(stepsLast15m = 500),
            rest.copy(stepsLast15m = 501, hrNow = 105),
            rest.copy(stepsLast15m = 1_000, hrNow = 120),
            rest.copy(stepsLast15m = 1_001, hrNow = 135),
            rest.copy(stepsLast15m = 2_400, hrNow = 151),
            rest.copy(sleepDebtMinutes = 45),
            rest.copy(sleepDebtMinutes = 90),
            rest.copy(sleepDebtMinutes = 91, hrvDepression = 0.6),
            rest.copy(hrNow = 104, stepsLast15m = 100),
            rest.copy(hcSleepSessionActive = true),
            rest.copy(asleepLiveConfidence = 0.9, confidence = 1.0),
            rest.copy(stepsLast15m = 800, sleepDebtMinutes = 200, hrvRmssd = 18.0, confidence = 0.55),
        )
        val contexts = listOf(
            neutralContext,
            context(PhysioStateMTR.OPTIMAL, confidence = 0.95),
            context(PhysioStateMTR.RECOVERY_NEEDED).copy(poorSleepDetected = true, sleepDeviationZ = -2.0),
            context(PhysioStateMTR.STRESS_DETECTED).copy(hrvDepressed = true, rhrElevated = true),
            context(PhysioStateMTR.INFECTION_RISK, confidence = 0.8).copy(
                poorSleepDetected = true,
                hrvDepressed = true,
                rhrElevated = true,
                activityReduced = true,
                features = PhysioFeaturesMTR(sleepQualityScore = 0.31, timestamp = now, dataQuality = 0.77, hasValidData = true),
            ),
        )
        val gates = listOf(
            defaultGate,
            gateOff,
            defaultGate.copy(minDataQuality = 0.9),
            defaultGate.copy(alpha = 6.0, minSensitivity = 0.95, maxSensitivity = 1.05, maxPeakShiftMinutes = 3),
        )
        var compared = 0
        var notNeutral = 0
        for (bg in glucose) for (delta in deltas) for (snapshot in snapshots) for (context in contexts) for (gate in gates) for (recentHypo in listOf(false, true)) {
            val label = "bg=$bg delta=$delta hypo=$recentHypo steps=${snapshot.stepsLast15m} debt=${snapshot.sleepDebtMinutes} " +
                "conf=${snapshot.confidence} valid=${snapshot.isValid} state=${context.state} gate=$gate"
            val old = LegacyPhysioMultipliers.getMultipliers(bg, delta, 0.4, 12.0, recentHypo, snapshot, context, gate, now)
            val new = PhysioMultiplierRules.decide(bg, delta, 0.4, 12.0, recentHypo, snapshot, context, gate, now)

            // The oracle is the function as it was, and it is kept as history. Production now
            // differs from it on purpose on exactly two fields: `applyHardCaps` rebuilt the result
            // with a constructor and dropped `peakShiftMinutes` and `trajectoryRelevanceScore`
            // there. Parity still holds on everything else.
            assertEquals(
                old.multipliers.copy(peakShiftMinutes = 0, trajectoryRelevanceScore = 0.0),
                new.multipliers.copy(peakShiftMinutes = 0, trajectoryRelevanceScore = 0.0),
                label,
            )
            assertEquals(0, old.multipliers.peakShiftMinutes, label)
            assertEquals(0.0, old.multipliers.trajectoryRelevanceScore, label)
            assertEquals(old.multipliers.isfFactor.toRawBits(), new.multipliers.isfFactor.toRawBits(), label)
            assertEquals(old.multipliers.basalFactor.toRawBits(), new.multipliers.basalFactor.toRawBits(), label)
            assertEquals(old.multipliers.smbFactor.toRawBits(), new.multipliers.smbFactor.toRawBits(), label)
            assertEquals(old.multipliers.reactivityFactor.toRawBits(), new.multipliers.reactivityFactor.toRawBits(), label)
            assertEquals(old.trace, new.trace, label)
            compared++
            if (!new.multipliers.isNeutral()) notNeutral++
        }
        assertEquals(5 * 6 * 17 * 5 * 4 * 2, compared)
        // The grid must not be a grid of neutral results only.
        assertTrue(notNeutral > 1_000, "only $notNeutral results of the grid are not neutral")
    }
}
