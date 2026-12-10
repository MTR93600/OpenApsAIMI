// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.FeatureDescriptor
import app.aaps.plugins.aimilearning.schema.TrainedBgRange

/**
 * The values of one AIMI tick, before they become the `aimi-uam-v1` vector (spec 7 section 4).
 * One field per feature. null means unknown, never 0. A value that is not finite is read as null.
 *
 * Most fields come from the host request (`MlSmbRequest`). The TDD features (10 to 13) and
 * [lastCarbAgeMin] (16) are computed by the plugin from the treatments; [hourOfDay] and
 * [isWeekend] from the tick time.
 */
data class AimiUamTickValues(
    val bgMgdl: Double?,
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    val iobU: Double?,
    val cobG: Double?,
    val targetBgMgdl: Double?,
    val sensUsedMgdlPerU: Double?,
    val sensitivityRatio: Double?,
    val tdd7dPerHour: Double?,
    val tdd2dPerHour: Double?,
    val tddDailyPerHour: Double?,
    val tdd24hPerHour: Double?,
    val hourOfDay: Int?,
    val isWeekend: Boolean?,
    /** Minutes since the last carbs, null when none in the last 6 hours. */
    val lastCarbAgeMin: Int?,
    val profileIsfMgdlPerU: Double?,
    val profileIcGPerU: Double?,
    val profileBasalUPerH: Double?,
    val insulinEndHours: Double?,
    /** Steps over the last 5, 10, 15, 30, 60 and 180 minutes. A measured 0 (night) is 0, not null. */
    val steps5m: Int?,
    val steps10m: Int?,
    val steps15m: Int?,
    val steps30m: Int?,
    val steps60m: Int?,
    val steps180m: Int?,
    /** True only when a source of steps (watch or phone) really gave the values above. */
    val stepsAvailable: Boolean,
    /**
     * Same meaning as in the request (spec 7 section 5): 0 to 119 is the age of the last meal
     * signal, 120 or more means "no signal in the window", null or negative means unknown.
     */
    val mealSignalAgeMin: Int?,
)

/** Why the model is not called on this tick. In every case the host keeps the UAM model value. */
enum class ValueFallBackReason {

    /** The `STEPS` block is kept, the tick has no steps, and the training almost never had this case. */
    STEPS_MISSING_RARE_IN_TRAINING,

    /** A required feature has no value. Its neutral value is never used to make it up. */
    REQUIRED_FEATURE_MISSING,

    /** A value is outside the feature domain: the training never saw such a row (spec 2 step 4). */
    OUT_OF_DOMAIN,

    /**
     * BG is inside its feature domain but outside [TrainedBgRange] (40 to 400 mg/dL). Filter F8
     * leaves such rows out of the training, so the model never learned them.
     */
    BG_OUTSIDE_TRAINED_RANGE,
}

/** The result of [AimiUamFeatureVector.prepare]. */
sealed interface AimiUamInput {

    /**
     * Call the model with [features]: exactly [AimiUamFeatureSchemaV1.FEATURE_COUNT] raw values
     * (not normalised), in schema order (index = feature id - 1).
     */
    data class UseModel(val features: List<Double>) : AimiUamInput

    /** Do not call the model. [featureId] is the feature at fault, or null when no single feature is. */
    data class FallBackToUamModel(val reason: ValueFallBackReason, val featureId: Int?) : AimiUamInput
}

/** One problem of a feature in [AimiUamRow]: [featureId] is the feature at fault. */
internal data class AimiUamFault(val reason: ValueFallBackReason, val featureId: Int)

/**
 * The 28 raw values of one tick (schema order, not normalised) and every fault found while
 * building them, in schema order. See [AimiUamFeatureVector.row].
 */
internal data class AimiUamRow(val features: List<Double>, val faults: List<AimiUamFault>)

/**
 * Builds the `aimi-uam-v1` input of a VALUE model for one tick (spec 7 section 4 and 4.1). Pure,
 * no I/O, never throws. This is the only entry point the Kotlin to Rust binding should call.
 *
 * Rules, in this order:
 *
 * 1. Steps availability of the tick: true only when the tick says `stepsAvailable` and all six
 *    windows have a value of 0 or more. A window with no value is never read as 0 steps, so a
 *    partial answer counts as "missing" for the whole block. A real 0 (night) stays 0.
 * 2. Call rule ([ValueModelCallRule.decide]) on that availability.
 * 3. One value per feature, in schema order:
 *    - `STEPS` block masked: features 21 to 27 take their neutral value (so `stepsAvailable` = 0),
 *      whatever the tick says;
 *    - block kept and steps missing: features 21 to 26 take their neutral value and
 *      `stepsAvailable` = 0;
 *    - meal signal age: 120 or more becomes 120 ("no signal"), null or negative is unknown. This
 *      is the same mapping as the sample capture, so the model sees what the corpus stored;
 *    - a missing optional feature takes its neutral value; a missing required feature stops the
 *      call ([ValueFallBackReason.REQUIRED_FEATURE_MISSING]);
 *    - a value outside the feature domain is **not clamped**: the call stops
 *      ([ValueFallBackReason.OUT_OF_DOMAIN]). The training excludes such rows (spec 2 step 4), so
 *      the model never learned them, and the UAM model value is the safe answer.
 * 4. Call only, not the training row: BG outside [TrainedBgRange] (40 to 400 mg/dL, the range
 *    filter F8 keeps for the training) stops the call
 *    ([ValueFallBackReason.BG_OUTSIDE_TRAINED_RANGE]). The `bg` domain (39 to 401) is wider, so
 *    rule 3 alone would call the model on a tick it never learned.
 */
object AimiUamFeatureVector {

    /** Ids of the `STEPS` block (spec 7 section 4.1): the six windows and `stepsAvailable`. */
    val STEPS_BLOCK_IDS: IntRange = 21..27

    /** Id of the `stepsAvailable` feature. */
    const val STEPS_AVAILABLE_ID = 27

    /** Id of the `bg` feature. */
    const val BG_ID = 1

    fun prepare(values: AimiUamTickValues, plan: ValueModelInputPlan): AimiUamInput {
        val stepsAvailable = stepsAvailable(values)
        if (ValueModelCallRule.decide(plan, stepsAvailable) == ValueModelCallDecision.FALL_BACK_TO_UAM_MODEL) {
            return AimiUamInput.FallBackToUamModel(ValueFallBackReason.STEPS_MISSING_RARE_IN_TRAINING, featureId = null)
        }
        return build(values, stepsBlockMasked = plan.stepsBlockMasked)
    }

    /** Rule 1: steps are available only when the tick says so and every window has a value >= 0. */
    fun stepsAvailable(values: AimiUamTickValues): Boolean =
        values.stepsAvailable && values.stepWindows().all { it != null && it >= 0 }

    /** Rules 3 and 4, without the call rule. Kept internal so the binding cannot skip [ValueModelCallRule]. */
    internal fun build(values: AimiUamTickValues, stepsBlockMasked: Boolean): AimiUamInput {
        val row = row(values, stepsBlockMasked)
        val fault = row.faults.firstOrNull()
        if (fault != null) return AimiUamInput.FallBackToUamModel(fault.reason, fault.featureId)
        // No fault: BG is a real, finite value here (a missing BG is a REQUIRED_FEATURE_MISSING fault).
        if (!TrainedBgRange.contains(row.features[BG_ID - 1])) {
            return AimiUamInput.FallBackToUamModel(ValueFallBackReason.BG_OUTSIDE_TRAINED_RANGE, BG_ID)
        }
        return AimiUamInput.UseModel(row.features)
    }

    /**
     * The 28 raw values of rule 3 and every fault found, in schema order. This is the one place
     * that turns a tick into the `aimi-uam-v1` row: the call ([build]) and the training corpus
     * (`ValueCorpusBuilder`) both use it, so the model is trained on exactly what it is called with.
     *
     * Unlike [build], it never stops at a fault:
     * - a missing required feature gets its neutral value and a
     *   [ValueFallBackReason.REQUIRED_FEATURE_MISSING] fault;
     * - a value outside its domain is kept as it is (never clamped) with a
     *   [ValueFallBackReason.OUT_OF_DOMAIN] fault.
     */
    internal fun row(values: AimiUamTickValues, stepsBlockMasked: Boolean): AimiUamRow {
        val useSteps = !stepsBlockMasked && stepsAvailable(values)
        val out = ArrayList<Double>(AimiUamFeatureSchemaV1.FEATURE_COUNT)
        val faults = ArrayList<AimiUamFault>()
        for (feature in AimiUamFeatureSchemaV1.features.sortedBy { it.position }) {
            val raw = if (feature.id in STEPS_BLOCK_IDS && !useSteps) null else rawValue(values, feature)
            val value = raw?.takeIf { it.isFinite() }
            if (value == null) {
                // stepsAvailable is the only required feature that may be neutral: neutral 0 is its real
                // value when no steps are used.
                if (feature.required && feature.id != STEPS_AVAILABLE_ID) {
                    faults += AimiUamFault(ValueFallBackReason.REQUIRED_FEATURE_MISSING, feature.id)
                }
                out += feature.neutral
                continue
            }
            if (value < feature.min || value > feature.max) {
                faults += AimiUamFault(ValueFallBackReason.OUT_OF_DOMAIN, feature.id)
            }
            out += value
        }
        return AimiUamRow(out, faults)
    }

    private fun AimiUamTickValues.stepWindows(): List<Int?> =
        listOf(steps5m, steps10m, steps15m, steps30m, steps60m, steps180m)

    private fun mealAge(ageMin: Int?): Double? = when {
        ageMin == null || ageMin < 0 -> null
        ageMin >= AimiUamFeatureSchemaV1.MEAL_SIGNAL_WINDOW_MIN -> AimiUamFeatureSchemaV1.MEAL_SIGNAL_WINDOW_MIN.toDouble()
        else -> ageMin.toDouble()
    }

    /** The raw value of one feature, by id. Ids are frozen by [AimiUamFeatureSchemaV1]. */
    private fun rawValue(v: AimiUamTickValues, feature: FeatureDescriptor): Double? = when (feature.id) {
        1 -> v.bgMgdl
        2 -> v.deltaMgdl5m
        3 -> v.shortAvgDeltaMgdl5m
        4 -> v.longAvgDeltaMgdl5m
        5 -> v.iobU
        6 -> v.cobG
        7 -> v.targetBgMgdl
        8 -> v.sensUsedMgdlPerU
        9 -> v.sensitivityRatio
        10 -> v.tdd7dPerHour
        11 -> v.tdd2dPerHour
        12 -> v.tddDailyPerHour
        13 -> v.tdd24hPerHour
        14 -> v.hourOfDay?.toDouble()
        15 -> v.isWeekend?.let { if (it) 1.0 else 0.0 }
        16 -> v.lastCarbAgeMin?.toDouble()
        17 -> v.profileIsfMgdlPerU
        18 -> v.profileIcGPerU
        19 -> v.profileBasalUPerH
        20 -> v.insulinEndHours
        21 -> v.steps5m?.toDouble()
        22 -> v.steps10m?.toDouble()
        23 -> v.steps15m?.toDouble()
        24 -> v.steps30m?.toDouble()
        25 -> v.steps60m?.toDouble()
        26 -> v.steps180m?.toDouble()
        27 -> 1.0 // only read when the steps are used
        28 -> mealAge(v.mealSignalAgeMin)
        else -> null
    }
}
