package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt3
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineGateSettings
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate
import kotlin.math.abs

/**
 * One line the multiplier rules want in the log.
 *
 * @property warning true for a warning, false for an information line.
 * @property text the line.
 */
data class PhysioLogLine(val warning: Boolean, val text: String)

/**
 * What [PhysioMultiplierRules.decide] gives back.
 *
 * @property multipliers the physiology multipliers, neutral when a safety check stopped them.
 * @property trace the decision trace of this call. It holds no loop decision yet.
 * @property logLines the lines for the log, in order. The rules write no log themselves.
 */
data class PhysioMultiplierDecision(
    val multipliers: PhysioMultipliersMTR,
    val trace: PhysioDecisionTraceMTR,
    val logLines: List<PhysioLogLine>,
)

/**
 * The arithmetic of the physiology multipliers, as a pure function: the same inputs always give
 * the same result. It reads no clock, no preference, no database and no health data, and it keeps
 * no state.
 *
 * It is the arithmetic of `AIMIInsulinDecisionAdapterMTR.getMultipliers` and nothing else. The
 * adapter refreshes the health data and then calls [decide]; the AIMI tick calls [decide] on the
 * physiology input it was given ([AimiPhysioInput]).
 *
 * THE SAFETY GATE between physiological analysis and insulin delivery:
 * 1. deterministic rules turn the snapshot and the context into multipliers;
 * 2. hard safety caps (ISF 0.85 to 1.15, basal 0.85 to 1.15, SMB 0.90 to 1.10);
 * 3. no modulation after a recent hypoglycemia, under a glucose of 80 mg/dL, with a snapshot
 *    that is not valid, or with a snapshot confidence under 0.5.
 *
 * If any safety check fails the result is neutral (every factor 1.0).
 */
object PhysioMultiplierRules {

    private const val TAG = "InsulinDecisionAdapter"

    // HARD SAFETY CAPS (non-negotiable)
    private const val ISF_MIN_FACTOR = 0.85 // Max 15% increase in sensitivity
    private const val ISF_MAX_FACTOR = 1.15 // Max 15% decrease in sensitivity
    private const val BASAL_MIN_FACTOR = 0.85 // Max 15% reduction
    private const val BASAL_MAX_FACTOR = 1.15 // Max 15% increase
    private const val SMB_MIN_FACTOR = 0.90 // Max 10% reduction
    private const val SMB_MAX_FACTOR = 1.10 // Max 10% increase
    private const val REACTIVITY_MIN_FACTOR = 0.90
    private const val REACTIVITY_MAX_FACTOR = 1.10

    // Safety thresholds
    private const val MIN_BG_FOR_MODULATION = 80.0 // mg/dL
    private const val MIN_CONFIDENCE_THRESHOLD = 0.5

    private val inflammationEstimator = InflammationLatentEstimatorMTR()
    private val decisionOrchestratorShadow = AIMIDecisionOrchestratorShadowMTR()

    /**
     * True when [currentBG] is too low for any modulation. [decide] makes this check first. A
     * caller that has to fetch the other inputs can ask it before, and skip the fetch.
     */
    fun bgTooLow(currentBG: Double): Boolean = currentBG < MIN_BG_FOR_MODULATION

    /**
     * The physiology multipliers for one glucose reading.
     *
     * The checks run in this order, and the first that fails gives the neutral result:
     * glucose too low, recent hypoglycemia, snapshot not valid, snapshot confidence too low.
     * The first two do not read [snapshot] or [context].
     *
     * @param currentBG current glucose, mg/dL.
     * @param currentDelta glucose change over 5 minutes, mg/dL, or null when not known.
     * @param iob insulin on board, in units. Only the cosine gate gets it.
     * @param cob carbs on board, in grams. Only the cosine gate gets it.
     * @param recentHypo true when a hypoglycemia of the last two hours is known.
     * @param snapshot the health snapshot.
     * @param context the effective physiology context.
     * @param gate the preferences of the cosine gate.
     * @param nowMs the time written into the trace, in milliseconds.
     */
    fun decide(
        currentBG: Double,
        currentDelta: Double?,
        iob: Double,
        cob: Double,
        recentHypo: Boolean,
        snapshot: HealthContextSnapshot,
        context: PhysioContextMTR,
        gate: CosineGateSettings,
        nowMs: Long,
    ): PhysioMultiplierDecision {
        val logLines = mutableListOf<PhysioLogLine>()

        // Safety Check 1: BG too low
        if (bgTooLow(currentBG)) {
            logLines += PhysioLogLine(true, "[$TAG] ⚠️ BG too low (${currentBG.toInt()} mg/dL) - skipping physio modulation")
            return decision(
                nowMs = nowMs,
                logLines = logLines,
                state = "UNKNOWN",
                confidence = 0.0,
                dataQuality = 0.0,
                sleepQualityScore = null,
                multipliers = PhysioMultipliersMTR.NEUTRAL,
                vetoReason = "bg_below_min_threshold",
            )
        }

        // Safety Check 2: Recent hypoglycemia
        if (recentHypo) {
            logLines += PhysioLogLine(true, "[$TAG] ⚠️ Recent hypoglycemia detected - skipping modulation")
            return decision(
                nowMs = nowMs,
                logLines = logLines,
                state = "UNKNOWN",
                confidence = 0.0,
                dataQuality = 0.0,
                sleepQualityScore = null,
                multipliers = PhysioMultipliersMTR.NEUTRAL,
                vetoReason = "recent_hypoglycemia",
            )
        }

        if (!snapshot.isValid) {
            return decision(
                nowMs = nowMs,
                logLines = logLines,
                state = context.state.name,
                confidence = context.confidence,
                dataQuality = context.features?.dataQuality ?: 0.0,
                sleepQualityScore = context.features?.sleepQualityScore,
                multipliers = PhysioMultipliersMTR.NEUTRAL,
                vetoReason = "invalid_snapshot",
            )
        }

        // Safety Check 3: Confidence too low
        if (snapshot.confidence < MIN_CONFIDENCE_THRESHOLD) {
            // Silently ignore low confidence
            return decision(
                nowMs = nowMs,
                logLines = logLines,
                state = context.state.name,
                confidence = snapshot.confidence,
                dataQuality = context.features?.dataQuality ?: 0.0,
                sleepQualityScore = context.features?.sleepQualityScore,
                multipliers = PhysioMultipliersMTR.NEUTRAL,
                vetoReason = "snapshot_confidence_below_threshold",
            )
        }

        // 1. Calculate raw multipliers (Semantic + Tactical)
        val rawMultipliers = calculateRawMultipliers(snapshot, context)
        val inflammationLatent = inflammationEstimator.estimate(context, snapshot)

        // 2. 🌀 Physiological Relevance Filter (based on Cosine Similarity)
        // This gate determines if the current physiological state is "relevant" enough
        // to justify trajectory-based modulation.
        val gateInput = GateInput(
            bgCurrent = currentBG,
            bgDelta = currentDelta ?: 0.0,
            iob = iob,
            cob = cob,
            stepCount15m = snapshot.stepsLast15m,
            hrCurrent = snapshot.hrNow,
            hrvCurrent = snapshot.hrvRmssd,
            sleepState = snapshot.asleepLiveConfidence >= SleepLiveDetector.ASLEEP_THRESHOLD ||
                snapshot.hcSleepSessionActive,
            physioState = context.state,
            dataQuality = snapshot.confidence,
            // Set here so that the default of the type, which reads the clock, is not used.
            timestamp = nowMs,
        )

        val gateOutcome = CosineTrajectoryGate.modulation(gateInput, gate)
        val trajectoryRelevanceScore = gateOutcome.relevanceScore

        // Apply Modulation to Raw Multipliers
        // ISF: We multiply by effectiveSensitivityMultiplier.
        val modulatedISF = rawMultipliers.isfFactor * gateOutcome.effectiveSensitivityMultiplier

        // Basal/SMB: not modulated with the Cosine Gate (it is ISF focused).

        // TAP-G RFC G.2: Cosine gate peak shift lives only in [PhysioMultipliersMTR.peakShiftMinutes] and is fed
        // into `TapPeakGovernor` as physioPeakShiftMinutes — it is not re-applied as a second independent peak offset.
        val modulatedMultipliers = rawMultipliers.copy(
            isfFactor = modulatedISF,
            peakShiftMinutes = gateOutcome.peakTimeShiftMinutes,
            trajectoryRelevanceScore = trajectoryRelevanceScore,
            appliedCaps = if (gateOutcome.dominantKernel != KernelType.REST)
                            "${rawMultipliers.appliedCaps} + CGate:${gateOutcome.dominantKernel}"
                          else rawMultipliers.appliedCaps,
            source = "Semantic+Tactical+CGate",
            detailedReason = "🌀 CGate: ${gateOutcome.debug}"
        )
        val shadowOrchestrator = decisionOrchestratorShadow.compute(
            rawMultipliers = rawMultipliers,
            cgateIsfMultiplier = gateOutcome.effectiveSensitivityMultiplier,
            inflammation = inflammationLatent,
        )

        // 3. Apply HARD CAPS (Final Safety Net)
        val cappedMultipliers = applyHardCaps(modulatedMultipliers, logLines)

        if (!cappedMultipliers.isNeutral()) {
            // Log core physio
            val coreLog = "🏥 PHYSIO ctx: State=${context.state} (${(context.confidence*100).toInt()}%) | " +
                         "steps15=${snapshot.stepsLast15m}, hr=${snapshot.hrNow} " +
                         "-> ${cappedMultipliers.appliedCaps} -> ISF x${cappedMultipliers.isfFactor.format(2)}, SMB x${cappedMultipliers.smbFactor.format(2)}"
            logLines += PhysioLogLine(false, coreLog)

            // Log Relevance details if active
            if (gateOutcome.dominantKernel != KernelType.REST || abs(gateOutcome.effectiveSensitivityMultiplier - 1.0) > 0.05) {
                logLines += PhysioLogLine(false, "🌀 CGate: ${gateOutcome.debug}")
            }
        }
        return decision(
            nowMs = nowMs,
            logLines = logLines,
            state = context.state.name,
            confidence = context.confidence,
            dataQuality = context.features?.dataQuality ?: 0.0,
            sleepQualityScore = context.features?.sleepQualityScore,
            multipliers = cappedMultipliers,
            inflammationLatent = inflammationLatent,
            shadowOrchestrator = shadowOrchestrator,
            vetoReason = null,
        )
    }

    /** Makes the result of [decide]: the trace of the call and its last log line. */
    private fun decision(
        nowMs: Long,
        logLines: MutableList<PhysioLogLine>,
        state: String,
        confidence: Double,
        dataQuality: Double,
        sleepQualityScore: Double?,
        multipliers: PhysioMultipliersMTR,
        inflammationLatent: InflammationLatentStateMTR = InflammationLatentStateMTR(),
        shadowOrchestrator: AIMIDecisionOrchestratorShadowMTR.ShadowResult = AIMIDecisionOrchestratorShadowMTR.ShadowResult(),
        vetoReason: String?,
    ): PhysioMultiplierDecision {
        val trace = PhysioDecisionTraceMTR(
            timestamp = nowMs,
            physioState = state,
            physioConfidence = confidence,
            physioDataQuality = dataQuality,
            sleepQualityScore = sleepQualityScore,
            isfFactor = multipliers.isfFactor,
            basalFactor = multipliers.basalFactor,
            smbFactor = multipliers.smbFactor,
            reactivityFactor = multipliers.reactivityFactor,
            inflammationLatentIndex = inflammationLatent.index,
            inflammationConfidence = inflammationLatent.confidence,
            inflammationTimescale = inflammationLatent.timescale.name,
            inflammationDrivers = inflammationLatent.drivers,
            shadowOrchestratorEnabled = shadowOrchestrator.enabled,
            shadowBudgetedIsfFactor = shadowOrchestrator.budgetedIsfFactor,
            shadowBudgetedBasalFactor = shadowOrchestrator.budgetedBasalFactor,
            shadowBudgetedSmbFactor = shadowOrchestrator.budgetedSmbFactor,
            shadowOverlapPenalty = shadowOrchestrator.overlapPenalty,
            shadowContributions = shadowOrchestrator.contributions,
            shadowNotes = shadowOrchestrator.notes,
            vetoReason = vetoReason,
            finalLoopDecisionType = null,
            smbActionType = null,
            basalActionType = null,
            decisionConflictFlags = emptyList(),
            source = multipliers.source
        )
        logLines += PhysioLogLine(
            false,
            "PHYSIO_DECISION state=$state conf=${confidence.format(2)} " +
                "quality=${dataQuality.format(2)} isf=${multipliers.isfFactor.format(3)} " +
                "basal=${multipliers.basalFactor.format(3)} smb=${multipliers.smbFactor.format(3)} " +
                "sleepQ=${sleepQualityScore?.format(3) ?: "na"} " +
                "inflam=${inflammationLatent.index.format(3)}(${inflammationLatent.timescale.name}) " +
                "shadowSmb=${shadowOrchestrator.budgetedSmbFactor.format(3)} " +
                "react=${multipliers.reactivityFactor.format(3)} " +
                "veto=${vetoReason ?: "none"} source=${multipliers.source}"
        )
        return PhysioMultiplierDecision(multipliers, trace, logLines)
    }

    // ═══════════════════════════════════════════════════════════════════════
    // MULTIPLIER CALCULATION (Deterministic Logic)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Calculates raw multipliers based on Physiological Snapshot
     * Uses explicit conservative modulators: Brake, Penalty, Debt.
     * These are BEFORE safety caps.
     */
    private fun calculateRawMultipliers(
        snapshot: HealthContextSnapshot,
        context: PhysioContextMTR,
    ): PhysioMultipliersMTR {

        // 1. Calculate Factors

        // A. Semantic Risk Aversion (The "Brain")
        // "In times of uncertainty or stress, play it safe."
        val riskAversionFactor = context.toRiskAversionFactor()

        // B. Tactical Activity Brake (The "Reflex")
        // Activity requires immediate braking regardless of stress state
        val activityBrakeFactor = when {
            snapshot.stepsLast15m > 1000 -> 0.7 // Heavy braking (Sport)
            snapshot.stepsLast15m > 500 -> 0.85 // Moderate braking (Walk)
            else -> 1.0
        }

        // C. Sleep Debt (Auxiliary)
        // If deep sleep debt, slightly reduce aggression
        val sleepDebtFactor = if (snapshot.sleepDebtMinutes > 90) 0.95 else 1.0

        // 2. Combine Factors (Safety First Strategy)
        // We take the STRONGEST brake (Minimum factor)
        // Example: Stress(0.8) vs Sport(0.7) -> Result 0.7
        val totalAggression = minOf(riskAversionFactor, activityBrakeFactor, sleepDebtFactor)

        // 3. Map to Components

        // Basal & SMB: Direct scaling (Lower aggression = Lower delivery)
        val newBasalFactor = 1.0 * totalAggression
        val newSmbFactor = 1.0 * totalAggression

        // ISF: Inverse scaling (Lower aggression = Higher ISF value/Weaker sensitivity)
        // Logic: specific resistance (Stress) might want lower ISF (stronger),
        // BUT our Risk Aversion strategy says "play it safe".
        // So we WEAKEN the ISF (increase the value) to avoid over-correction.
        val newIsfFactor = if (totalAggression < 1.0) (1.0 / totalAggression) else 1.0

        val appliedCapsList = mutableListOf<String>()
        if (riskAversionFactor < 1.0) appliedCapsList.add("RiskAv:${riskAversionFactor.format(2)}")
        if (activityBrakeFactor < 1.0) appliedCapsList.add("ActBrake:${activityBrakeFactor.format(2)}")
        if (sleepDebtFactor < 1.0) appliedCapsList.add("SleepDebt:${sleepDebtFactor.format(2)}")

        return PhysioMultipliersMTR(
            isfFactor = newIsfFactor,
            basalFactor = newBasalFactor,
            smbFactor = newSmbFactor,
            reactivityFactor = totalAggression,
            confidence = context.confidence, // Use Semantic confidence
            appliedCaps = appliedCapsList.joinToString(", "),
            source = "Semantic+Tactical"
        )
    }

    // ═══════════════════════════════════════════════════════════════════════
    // SAFETY CAPS (HARD ENFORCEMENT)
    // ═══════════════════════════════════════════════════════════════════════

    /**
     * Applies HARD SAFETY CAPS to all multipliers
     * CRITICAL: This is the final safety gate
     */
    private fun applyHardCaps(multipliers: PhysioMultipliersMTR, logLines: MutableList<PhysioLogLine>): PhysioMultipliersMTR {

        val cappedISF = multipliers.isfFactor.coerceIn(ISF_MIN_FACTOR, ISF_MAX_FACTOR)
        val cappedBasal = multipliers.basalFactor.coerceIn(BASAL_MIN_FACTOR, BASAL_MAX_FACTOR)
        val cappedSMB = multipliers.smbFactor.coerceIn(SMB_MIN_FACTOR, SMB_MAX_FACTOR)
        val cappedReactivity = multipliers.reactivityFactor.coerceIn(REACTIVITY_MIN_FACTOR, REACTIVITY_MAX_FACTOR)

        // Check if any capping occurred
        val wasCapped = (cappedISF != multipliers.isfFactor) ||
                       (cappedBasal != multipliers.basalFactor) ||
                       (cappedSMB != multipliers.smbFactor) ||
                       (cappedReactivity != multipliers.reactivityFactor)

        if (wasCapped) {
            logLines += PhysioLogLine(
                true,
                "[$TAG] ⚠️ Safety caps applied | " +
                "ISF: ${multipliers.isfFactor.format(3)}→${cappedISF.format(3)}, " +
                "Basal: ${multipliers.basalFactor.format(3)}→${cappedBasal.format(3)}, " +
                "SMB: ${multipliers.smbFactor.format(3)}→${cappedSMB.format(3)}"
            )
        }

        // `copy`, NOT a constructor. This used to rebuild the object and name 8 of its 12 fields, so
        // every field it did not name - `peakShiftMinutes`, `trajectoryRelevanceScore`,
        // `physiologicalPhase`, `phaseConfidence` - fell back to its default here, capped or not.
        //
        // This is a latent trap, not a measured outage: a field added to `PhysioMultipliersMTR`
        // tomorrow would be silently dropped by a function whose job is only to clamp four numbers.
        // An earlier note here claimed it was why the belief leaf reading the relevance was zero.
        // That was wrong, and the 2026-12-21 export says so: with the trajectory guard off the leaf
        // is 0.00 on 151 of 151 ticks, and with it on the same build - without this `copy` - the leaf
        // carries 0.42, 0.48, 0.63, 0.74 and so on. The guard's own key gates that value, not this
        // function. Keep the `copy` because naming a subset of a data class's fields is a defect in
        // itself; do not credit it with a behaviour change it does not make.
        return multipliers.copy(
            isfFactor = cappedISF,
            basalFactor = cappedBasal,
            smbFactor = cappedSMB,
            reactivityFactor = cappedReactivity,
            appliedCaps = if (wasCapped) "${multipliers.appliedCaps} + CAPPED" else multipliers.appliedCaps,
        )
    }

    // Uses the project's locale-stable formatters (String.format is JVM-only).
    private fun Double.format(decimals: Int): String = when (decimals) {
        3 -> aimiFmt3(this)
        else -> aimiFmt2(this)
    }
}
