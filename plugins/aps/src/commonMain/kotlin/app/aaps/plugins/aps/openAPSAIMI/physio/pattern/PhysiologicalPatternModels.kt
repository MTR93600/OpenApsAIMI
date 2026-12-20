package app.aaps.plugins.aps.openAPSAIMI.physio.pattern

import app.aaps.plugins.aps.openAPSAIMI.physio.MealAbsorptionPhase
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysiologicalPhase
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysiologicalPhaseClassifier
import app.aaps.plugins.aps.openAPSAIMI.recursive.BeliefLeafId

/**
 * Soft catalog caps are proposals for Harmonia arbitration; the others bind via min().
 * See `docs/AIMI_HARMONIA_SMB_ARBITRATION.md`.
 *
 * ## Why [PROTECTIVE] is separate from [HARD]
 *
 * `RecursiveBeliefResolver` re-applies the binding cap four times, each one placed after something
 * that could have raised the dose, with comments such as *"HARD catalog caps re-bind after wave
 * floors so first/second-wave boosts cannot mute them"*. That mechanism was written for guards that
 * answer a measured state which makes insulin dangerous **now**: exercise, IOB surveillance,
 * post-hypo rebound.
 *
 * [HARD] is also the default of `PatternDefinition.capKind`, so slow beliefs about the patient -
 * night growth, dawn cortisol, sleep debt - inherited the same authority without anyone choosing
 * it. One flag carried two meanings and nothing could tell them apart.
 *
 * Measured on one phone over 2026-11-11 to 2026-12-20: a wave floor raised the dose on 1741 ticks
 * and a binding cap took it back on the same tick on **1401 of them (80.5 %)**, with
 * `NGR_NIGHT_GROWTH` as the re-binder 480 times.
 *
 * **This split changes no dose.** [bindsMin] is true for both, so every min() path behaves exactly
 * as before. It only writes down which of the two meanings each pattern carries, so a later change
 * can treat them differently - and so the export says which kind held the ceiling.
 */
enum class PatternCapKind {

    /** A proposal for Harmonia. Never binds a min(). */
    SOFT,

    /** A standing belief about the patient: endocrine, recovery, context, meal shape. Binds. */
    HARD,

    /** A guard answering a measured state that makes insulin dangerous now. Binds. */
    PROTECTIVE,
    ;

    /** True when this cap takes part in the binding min(). Only [SOFT] stays out. */
    val bindsMin: Boolean get() = this != SOFT
}

/**
 * Aggregated meal/protective SMB cap with explicit soft vs hard semantics.
 */
data class PatternCapProposal(
    val proposedCapU: Double,
    val kind: PatternCapKind,
    val sourceId: PhysiologicalPatternId? = null,
)

data class PhysiologicalPatternReading(
    val id: PhysiologicalPatternId,
    val confidence: Double,
    val reason: String,
)

/**
 * The SMB ceiling the active patterns really apply, and which pattern set it.
 *
 * @param units the lowest HARD cap, in units.
 * @param patternId the pattern that holds it, or null when it came from the snapshot's own cap.
 */
data class HardBindingCap(
    val units: Double,
    val patternId: PhysiologicalPatternId?,
)

/**
 * Aggregated pattern view for one loop tick — feeds RBT ctx, HTR caps, and JSONL export.
 */
data class PhysiologicalPatternSnapshot(
    val active: List<PhysiologicalPatternReading>,
    val dominant: PhysiologicalPatternId?,
    val dominantConfidence: Double,
    val suppressMealInterpretation: Boolean,
    val suppressHyperRelease: Boolean,
    val suppressWaveletBoost: Boolean,
    val smbCapU: Double?,
    val smbCapKind: PatternCapKind? = null,
    /**
     * High-BG SMB ceiling this snapshot's caps were resolved against, in units.
     *
     * The catalogue holds **fractions** of that ceiling, not absolute doses, so [hardBindingCapU]
     * needs it to re-resolve a definition it did not store. See `PhysiologicalPatternDefinition
     * .smbCapFraction`.
     */
    val maxSmbHbU: Double = LEGACY_REFERENCE_MAX_SMB_HB_U,
    val mealPatternCap: PatternCapProposal? = null,
    val reasonSummary: String,
) {
    fun capsHtrRelease(): Boolean = suppressHyperRelease

    /**
     * Binding cap for min() paths.
     * Soft meal proposals never bind here, but any active HARD protective pattern still does —
     * including when a meal soft proposal is the primary [smbCapU] (exercise, stacking, post-hypo…).
     * Null [smbCapKind] on a bare [smbCapU] is treated as binding (legacy).
     */
    fun hardBindingCapU(): Double? = hardBindingCap()?.units

    /**
     * The binding cap **and the pattern that set it**.
     *
     * The dominant pattern is not always the one that binds: a slow endocrine pattern can hold a
     * tight HARD cap while a fast meal pattern is dominant with a wide SOFT one. On 2026-12-20 at
     * 22:04 the log said `cap=0.75U/SOFT` (the dominant `MEAL_UNDECLARED_FAST`) while the ceiling
     * really applied was 0.7025 U from `NGR_NIGHT_GROWTH`, so the printed number was not the number
     * used and the run of equal doses had no visible cause.
     *
     * @return the lowest HARD cap over the active readings, with its pattern, or null when no
     *   active pattern holds one. [patternId] is null when the cap came from the snapshot's own
     *   [smbCapU] rather than from a catalogue definition.
     */
    fun hardBindingCap(): HardBindingCap? {
        var hard: HardBindingCap? = null
        for (reading in active) {
            if (reading.confidence < 0.35) continue
            val def = PhysiologicalPatternCatalog.definitionOf(reading.id)
            if (!def.capKind.bindsMin) continue
            val cap = def.capU(maxSmbHbU) ?: continue
            if (hard == null || cap < hard.units) hard = HardBindingCap(cap, reading.id)
        }
        if (smbCapKind == null || smbCapKind.bindsMin) {
            smbCapU?.let { cap ->
                if (hard == null || cap < hard.units) hard = HardBindingCap(cap, null)
            }
        }
        return hard
    }

    /** Soft proposal exposed to Harmonia; never a silent hard mute. */
    fun softProposedCapU(): Double? =
        smbCapU?.takeIf { smbCapKind == PatternCapKind.SOFT }
            ?: mealPatternCap?.proposedCapU?.takeIf { mealPatternCap.kind == PatternCapKind.SOFT }

    fun credibilityScaleFor(leafId: BeliefLeafId): Double {
        var scale = 1.0
        for (reading in active) {
            if (reading.confidence < 0.35) continue
            val def = PhysiologicalPatternCatalog.definitionOf(reading.id)
            scale = minOf(scale, def.leafCredibilityScale(leafId, reading.confidence))
        }
        return scale.coerceIn(0.05, 1.0)
    }

    fun weightScaleFor(leafId: BeliefLeafId): Double {
        var scale = 1.0
        for (reading in active) {
            if (reading.confidence < 0.35) continue
            val def = PhysiologicalPatternCatalog.definitionOf(reading.id)
            scale = minOf(scale, def.leafWeightScale(leafId, reading.confidence))
        }
        return scale.coerceIn(0.05, 1.0)
    }

    companion object {
        val EMPTY = PhysiologicalPatternSnapshot(
            active = emptyList(),
            dominant = null,
            dominantConfidence = 0.0,
            suppressMealInterpretation = false,
            suppressHyperRelease = false,
            suppressWaveletBoost = false,
            smbCapU = null,
            smbCapKind = null,
            mealPatternCap = null,
            reasonSummary = "none",
        )
    }
}

/** High-BG ceiling the catalogue fractions were calibrated against. Conversion reference only. */
const val LEGACY_REFERENCE_MAX_SMB_HB_U: Double = 1.6

data class PhysiologicalPatternInput(
    /**
     * The user's high-BG SMB ceiling, in units. Catalogue caps are fractions of it.
     *
     * Defaulted to the conversion reference so a caller that forgets it keeps the previous numbers
     * instead of silently producing a cap of zero.
     */
    val maxSmbHbU: Double = LEGACY_REFERENCE_MAX_SMB_HB_U,
    val bgMgdl: Double,
    val targetBgMgdl: Double,
    val highBgBandMgdl: Double,
    val deltaMgdlPer5: Double,
    val shortAvgDeltaMgdlPer5: Double,
    val combinedDeltaMgdlPer5: Double,
    val mealCobG: Double,
    val hourOfDay: Int,
    val stepsLast15m: Int,
    val heartRateBpm: Int,
    val restingHeartRateBpm: Int,
    val iobU: Double,
    val maxIobU: Double,
    val bestTerminalMgdl: Double,
    val floorTerminalMgdl: Double,
    val phaseOutput: PhysiologicalPhaseClassifier.Output?,
    val physioContext: PhysioContextMTR?,
    val sleepDebtMinutes: Int,
    val sleepEfficiency: Double,
    val mealAbsorptionPhase: MealAbsorptionPhase,
    val mealDeliveryPriority: Boolean,
    val stackingSurveillance: Boolean,
    val endogenousCounterRegulatory: Boolean,
    val postHypoOrdinal: Int?,
    val exerciseLockout: Boolean,
    val sportTime: Boolean,
    val sleepTime: Boolean,
    val contextIllness: Boolean,
    val contextStress: Boolean,
    val contextActivity: Boolean,
    val compressionImpossibleRise: Boolean,
    val dwellAboveHighBgMinutes: Int,
    val trajectoryRelevanceScore: Double,
    val nowMs: Long,
)

data class PatternDefinition(
    val id: PhysiologicalPatternId,
    val category: PhysiologicalPatternCategory,
    val dominantScaleMinutes: Int,
    val suppressMealInterpretation: Boolean = false,
    val suppressHyperRelease: Boolean = false,
    val suppressWaveletBoost: Boolean = false,
    /**
     * SMB ceiling this pattern proposes, as a **fraction of the high-BG ceiling** `maxSMBHB`.
     *
     * Was an absolute number of units. That made the whole catalogue a table calibrated for one
     * patient: the same 1.20 U applied at 60 kg and at 100 kg, and a user with `maxSMBHB = 4.0` got a
     * straitjacket while one at 0.8 never saw the cap bind at all. Read as fractions of the user's own
     * ceiling, the same table is a coherent severity ladder from 19 % to 94 %.
     *
     * The values were converted from the previous units against
     * [LEGACY_REFERENCE_MAX_SMB_HB_U], rounded **down** so no cap became more permissive. The largest
     * resulting difference is under 0.002 U, well below pump resolution.
     */
    val smbCapFraction: Double? = null,
    val capKind: PatternCapKind = PatternCapKind.HARD,
    private val mealLeafCredScale: Double = 1.0,
    private val hyperLeafCredScale: Double = 1.0,
    private val waveletCredScale: Double = 1.0,
    private val uamLeafCredScale: Double = 1.0,
) {
    /**
     * This pattern's SMB cap in units, for a user whose high-BG ceiling is [maxSmbHbU].
     *
     * Null when the pattern proposes no cap. Never above the ceiling, because every fraction in the
     * catalogue is at most 1.0 — a pattern may reduce the user's ceiling, never raise it.
     */
    fun capU(maxSmbHbU: Double): Double? {
        val fraction = smbCapFraction ?: return null
        if (!maxSmbHbU.isFinite() || maxSmbHbU <= 0.0) return null
        return (fraction.coerceIn(0.0, 1.0) * maxSmbHbU)
    }

    fun leafCredibilityScale(leafId: BeliefLeafId, confidence: Double): Double {
        val blend = 1.0 - (1.0 - confidence.coerceIn(0.0, 1.0)) * 0.5
        return when (leafId) {
            BeliefLeafId.MEAL_PHASE,
            BeliefLeafId.MEAL_AGGR,
            BeliefLeafId.MEAL_MEMORY,
            BeliefLeafId.MEAL_ADVISOR,
            BeliefLeafId.SCEN_MEAL_CTX,
            BeliefLeafId.SCEN_ADVISOR_COB,
            BeliefLeafId.PKPD_UAM,
            BeliefLeafId.UAM_CONF,
            -> minOf(1.0, mealLeafCredScale + (1.0 - mealLeafCredScale) * (1.0 - blend))

            BeliefLeafId.PKPD_BEST,
            BeliefLeafId.HTR_RELEASE,
            BeliefLeafId.HTR_TIER,
            BeliefLeafId.MPC_IMPLIED,
            BeliefLeafId.SCEN_TRAJ_RISE,
            -> minOf(1.0, hyperLeafCredScale + (1.0 - hyperLeafCredScale) * (1.0 - blend))

            BeliefLeafId.BG_DERIV,
            BeliefLeafId.TRAJ_GEOM,
            BeliefLeafId.MPC_HORIZON,
            -> minOf(1.0, waveletCredScale + (1.0 - waveletCredScale) * (1.0 - blend))

            else -> 1.0
        }
    }

    fun leafWeightScale(leafId: BeliefLeafId, confidence: Double): Double =
        leafCredibilityScale(leafId, confidence)
}

fun PhysiologicalPhase.toPatternId(): PhysiologicalPatternId? = when (this) {
    PhysiologicalPhase.DAWN_CORTISOL -> PhysiologicalPatternId.DAWN_CORTISOL
    PhysiologicalPhase.MALE_CIRCADIAN_HORMONAL -> PhysiologicalPatternId.MALE_CIRCADIAN_HORMONAL
    PhysiologicalPhase.FEMALE_CYCLE_HORMONAL -> PhysiologicalPatternId.FEMALE_CYCLE_HORMONAL
    PhysiologicalPhase.ENDOGENOUS_COUNTER_REGULATORY -> PhysiologicalPatternId.ENDOGENOUS_COUNTER_REGULATORY
    PhysiologicalPhase.STRESS_CORTISOL -> PhysiologicalPatternId.STRESS_CORTISOL_ACUTE
    PhysiologicalPhase.MEAL_DECLARED -> PhysiologicalPatternId.MEAL_DECLARED
    PhysiologicalPhase.MEAL_UNDECLARED -> PhysiologicalPatternId.MEAL_UNDECLARED_FAST
    PhysiologicalPhase.HYPER_INSTALLED -> PhysiologicalPatternId.HYPER_INSTALLED
    PhysiologicalPhase.OFF -> null
}
