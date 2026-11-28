package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineGateSettings
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate

/**
 * The arithmetic of `AIMIInsulinDecisionAdapterMTR.getMultipliers` as it was before step C2.b2
 * (commit e1e1464fc7), copied here line by line and never changed after. It is the reference
 * [PhysioMultiplierRulesTest] compares the pure function with.
 *
 * What is left out is what the old function did around the arithmetic: the refresh of the health
 * snapshot, the background read of the notes and the log lines. The health data, the context and
 * the "recent hypoglycemia" answer come in as arguments instead, read in the same order as before.
 *
 * The cosine gate is the shared one. Its own arithmetic has its own test.
 *
 * Do not "tidy" this file, and do not make it call [PhysioMultiplierRules]: it is only worth
 * something as a second, independent copy.
 */
internal object LegacyPhysioMultipliers {

    private const val ISF_MIN_FACTOR = 0.85
    private const val ISF_MAX_FACTOR = 1.15
    private const val BASAL_MIN_FACTOR = 0.85
    private const val BASAL_MAX_FACTOR = 1.15
    private const val SMB_MIN_FACTOR = 0.90
    private const val SMB_MAX_FACTOR = 1.10
    private const val REACTIVITY_MIN_FACTOR = 0.90
    private const val REACTIVITY_MAX_FACTOR = 1.10
    private const val MIN_BG_FOR_MODULATION = 80.0
    private const val MIN_CONFIDENCE_THRESHOLD = 0.5

    private val inflammationEstimator = InflammationLatentEstimatorMTR()
    private val decisionOrchestratorShadow = AIMIDecisionOrchestratorShadowMTR()

    /** The multipliers and the trace the old function made. */
    class Result(val multipliers: PhysioMultipliersMTR, val trace: PhysioDecisionTraceMTR)

    fun getMultipliers(
        currentBG: Double,
        currentDelta: Double?,
        iob: Double,
        cob: Double,
        recentHypo: Boolean,
        snapshot: HealthContextSnapshot,
        physioContext: PhysioContextMTR,
        gate: CosineGateSettings,
        nowMs: Long,
    ): Result {
        if (currentBG < MIN_BG_FOR_MODULATION) {
            return Result(
                PhysioMultipliersMTR.NEUTRAL,
                trace(nowMs, "UNKNOWN", 0.0, 0.0, null, PhysioMultipliersMTR.NEUTRAL, vetoReason = "bg_below_min_threshold"),
            )
        }

        if (recentHypo) {
            return Result(
                PhysioMultipliersMTR.NEUTRAL,
                trace(nowMs, "UNKNOWN", 0.0, 0.0, null, PhysioMultipliersMTR.NEUTRAL, vetoReason = "recent_hypoglycemia"),
            )
        }

        if (!snapshot.isValid) {
            return Result(
                PhysioMultipliersMTR.NEUTRAL,
                trace(
                    nowMs,
                    physioContext.state.name,
                    physioContext.confidence,
                    physioContext.features?.dataQuality ?: 0.0,
                    physioContext.features?.sleepQualityScore,
                    PhysioMultipliersMTR.NEUTRAL,
                    vetoReason = "invalid_snapshot",
                ),
            )
        }

        if (snapshot.confidence < MIN_CONFIDENCE_THRESHOLD) {
            return Result(
                PhysioMultipliersMTR.NEUTRAL,
                trace(
                    nowMs,
                    physioContext.state.name,
                    snapshot.confidence,
                    physioContext.features?.dataQuality ?: 0.0,
                    physioContext.features?.sleepQualityScore,
                    PhysioMultipliersMTR.NEUTRAL,
                    vetoReason = "snapshot_confidence_below_threshold",
                ),
            )
        }

        val rawMultipliers = calculateRawMultipliers(snapshot, physioContext)
        val inflammationLatent = inflammationEstimator.estimate(physioContext, snapshot)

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
            physioState = physioContext.state,
            dataQuality = snapshot.confidence
        )

        val gateOutcome = CosineTrajectoryGate.modulation(gateInput, gate)
        val trajectoryRelevanceScore = gateOutcome.relevanceScore

        val modulatedISF = rawMultipliers.isfFactor * gateOutcome.effectiveSensitivityMultiplier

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

        val cappedMultipliers = applyHardCaps(modulatedMultipliers)

        return Result(
            cappedMultipliers,
            trace(
                nowMs,
                physioContext.state.name,
                physioContext.confidence,
                physioContext.features?.dataQuality ?: 0.0,
                physioContext.features?.sleepQualityScore,
                cappedMultipliers,
                inflammationLatent,
                shadowOrchestrator,
                vetoReason = null,
            ),
        )
    }

    private fun trace(
        nowMs: Long,
        state: String,
        confidence: Double,
        dataQuality: Double,
        sleepQualityScore: Double?,
        multipliers: PhysioMultipliersMTR,
        inflammationLatent: InflammationLatentStateMTR = InflammationLatentStateMTR(),
        shadowOrchestrator: AIMIDecisionOrchestratorShadowMTR.ShadowResult = AIMIDecisionOrchestratorShadowMTR.ShadowResult(),
        vetoReason: String?,
    ): PhysioDecisionTraceMTR = PhysioDecisionTraceMTR(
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

    private fun calculateRawMultipliers(
        snapshot: HealthContextSnapshot,
        context: PhysioContextMTR,
    ): PhysioMultipliersMTR {
        val riskAversionFactor = context.toRiskAversionFactor()

        val activityBrakeFactor = when {
            snapshot.stepsLast15m > 1000 -> 0.7
            snapshot.stepsLast15m > 500 -> 0.85
            else -> 1.0
        }

        val sleepDebtFactor = if (snapshot.sleepDebtMinutes > 90) 0.95 else 1.0

        val totalAggression = minOf(riskAversionFactor, activityBrakeFactor, sleepDebtFactor)

        val newBasalFactor = 1.0 * totalAggression
        val newSmbFactor = 1.0 * totalAggression

        val newIsfFactor = if (totalAggression < 1.0) (1.0 / totalAggression) else 1.0

        val appliedCapsList = mutableListOf<String>()
        if (riskAversionFactor < 1.0) appliedCapsList.add("RiskAv:${aimiFmt2(riskAversionFactor)}")
        if (activityBrakeFactor < 1.0) appliedCapsList.add("ActBrake:${aimiFmt2(activityBrakeFactor)}")
        if (sleepDebtFactor < 1.0) appliedCapsList.add("SleepDebt:${aimiFmt2(sleepDebtFactor)}")

        return PhysioMultipliersMTR(
            isfFactor = newIsfFactor,
            basalFactor = newBasalFactor,
            smbFactor = newSmbFactor,
            reactivityFactor = totalAggression,
            confidence = context.confidence,
            appliedCaps = appliedCapsList.joinToString(", "),
            source = "Semantic+Tactical"
        )
    }

    private fun applyHardCaps(multipliers: PhysioMultipliersMTR): PhysioMultipliersMTR {
        val cappedISF = multipliers.isfFactor.coerceIn(ISF_MIN_FACTOR, ISF_MAX_FACTOR)
        val cappedBasal = multipliers.basalFactor.coerceIn(BASAL_MIN_FACTOR, BASAL_MAX_FACTOR)
        val cappedSMB = multipliers.smbFactor.coerceIn(SMB_MIN_FACTOR, SMB_MAX_FACTOR)
        val cappedReactivity = multipliers.reactivityFactor.coerceIn(REACTIVITY_MIN_FACTOR, REACTIVITY_MAX_FACTOR)

        val wasCapped = (cappedISF != multipliers.isfFactor) ||
                       (cappedBasal != multipliers.basalFactor) ||
                       (cappedSMB != multipliers.smbFactor) ||
                       (cappedReactivity != multipliers.reactivityFactor)

        return PhysioMultipliersMTR(
            isfFactor = cappedISF,
            basalFactor = cappedBasal,
            smbFactor = cappedSMB,
            reactivityFactor = cappedReactivity,
            confidence = multipliers.confidence,
            appliedCaps = if (wasCapped) "${multipliers.appliedCaps} + CAPPED" else multipliers.appliedCaps,
            source = multipliers.source,
            detailedReason = multipliers.detailedReason
        )
    }
}
