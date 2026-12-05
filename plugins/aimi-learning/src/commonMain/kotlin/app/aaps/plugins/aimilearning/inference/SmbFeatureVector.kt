// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

import app.aaps.plugins.aimilearning.schema.FeatureDescriptor
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.TrainedBgRange

/**
 * The values of one tick, before they become the `aimi-smb-core-v1` vector of the RESIDUAL head
 * ([SmbFeatureSchemaV1], features F01 to F20). One field per feature, in schema order.
 * null means unknown, never 0. A value that is not finite is read as null.
 *
 * Where each value comes from (stored sample `MlSample` / live request `MlSmbRequest`):
 *
 * | Id | Field | `MlSample` | `MlSmbRequest` (live call) |
 * |---|---|---|---|
 * | 1 | [bgMgdl] | `bgMgdl` | `bgMgdl` |
 * | 2 | [deltaMgdl5m] | `deltaMgdl5m` | `deltaMgdl5m` |
 * | 3 | [shortAvgDeltaMgdl5m] | `shortAvgDeltaMgdl5m` | `shortAvgDeltaMgdl5m` |
 * | 4 | [longAvgDeltaMgdl5m] | `longAvgDeltaMgdl5m` | `longAvgDeltaMgdl5m` |
 * | 5 | [iobU] | `iobU` | `iobU` |
 * | 6 | [cobG] | `cobG` | `cobG` |
 * | 7 | [targetBgMgdl] | `targetBgMgdl` | `targetBgMgdl` |
 * | 8 | [sensUsedMgdlPerU] | `sensUsedMgdlPerU` | `sensUsedMgdlPerU` |
 * | 9 | [sensitivityRatio] | `sensitivityRatio` | `sensitivityRatio` |
 * | 10 to 13 | TDD per hour | `tdd7dPerHour`, `tdd2dPerHour`, `tddDailyPerHour`, `tdd24hPerHour` | not in the request: computed by the plugin from the treatments |
 * | 14 | [hourOfDay] | `hourOfDay` | local hour of `timestamp` |
 * | 15 | [isWeekend] | `isWeekend` (1 = true) | local day of `timestamp` |
 * | 16 | [lastCarbAgeMin] | `lastCarbAgeMin` | not in the request: computed by the plugin from the treatments |
 * | 17 | [profileIsfMgdlPerU] | `profileIsfMgdlPerU` | `profileIsfMgdlPerU` |
 * | 18 | [profileIcGPerU] | `profileIcGPerU` | `profileIcGPerU` |
 * | 19 | [profileBasalUPerH] | `profileBasalUPerH` | `profileBasalUPerH` |
 * | 20 | [insulinEndHours] | `insulinEndHours` | `insulinEndHours` |
 */
data class SmbTickValues(
    val bgMgdl: Double?,
    val deltaMgdl5m: Double?,
    val shortAvgDeltaMgdl5m: Double?,
    val longAvgDeltaMgdl5m: Double?,
    val iobU: Double?,
    val cobG: Double?,
    val targetBgMgdl: Double?,
    /** ISF really used for the dose of this tick. It is also the ISF of the RESIDUAL label. */
    val sensUsedMgdlPerU: Double?,
    val sensitivityRatio: Double?,
    val tdd7dPerHour: Double?,
    val tdd2dPerHour: Double?,
    val tddDailyPerHour: Double?,
    val tdd24hPerHour: Double?,
    val hourOfDay: Int?,
    val isWeekend: Boolean?,
    /** Minutes since the last carbs, null when none in the last 6 hours (the neutral value says the same). */
    val lastCarbAgeMin: Int?,
    val profileIsfMgdlPerU: Double?,
    val profileIcGPerU: Double?,
    val profileBasalUPerH: Double?,
    val insulinEndHours: Double?,
)

/** Why a RESIDUAL model gives no adjustment on this tick. In every case the host keeps its baseline alone. */
enum class SmbFallBackReason {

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

/** The result of [SmbFeatureVector.prepare]. */
sealed interface SmbInput {

    /**
     * Call the model with [features]: exactly [SmbFeatureSchemaV1.FEATURE_COUNT] raw values
     * (not normalised), in schema order (index = feature id - 1).
     */
    data class UseModel(val features: List<Double>) : SmbInput

    /** Do not call the model: no adjustment, the host keeps its baseline. [featureId] is the feature at fault. */
    data class BaselineOnly(val reason: SmbFallBackReason, val featureId: Int) : SmbInput
}

/** One problem of a feature in [SmbRow]: [featureId] is the feature at fault. */
internal data class SmbFault(val reason: SmbFallBackReason, val featureId: Int)

/**
 * The 20 raw values of one tick (schema order, not normalised) and every fault found while
 * building them, in schema order. See [SmbFeatureVector.row].
 */
internal data class SmbRow(val features: List<Double>, val faults: List<SmbFault>)

/**
 * Builds the `aimi-smb-core-v1` input of a RESIDUAL model for one tick. Pure, no I/O, never
 * throws. Same rules as [AimiUamFeatureVector], without the steps block and the meal signal,
 * which this schema does not have.
 *
 * Rules, in this order:
 *
 * 1. One value per feature, in schema order:
 *    - a missing optional feature (`sensitivityRatio`, `lastCarbAgeMin`) takes its neutral value;
 *    - a missing required feature stops the call ([SmbFallBackReason.REQUIRED_FEATURE_MISSING]);
 *    - a value outside the feature domain is **not clamped**: the call stops
 *      ([SmbFallBackReason.OUT_OF_DOMAIN]). The training excludes such rows (spec 2 step 4).
 * 2. Call only, not the training row: BG outside [TrainedBgRange] stops the call
 *    ([SmbFallBackReason.BG_OUTSIDE_TRAINED_RANGE]). The `bg` domain (39 to 401) is wider.
 */
object SmbFeatureVector {

    /** Id of the `bg` feature. */
    const val BG_ID = 1

    /** Rules 1 and 2: the input of the live call. */
    fun prepare(values: SmbTickValues): SmbInput {
        val row = row(values)
        val fault = row.faults.firstOrNull()
        if (fault != null) return SmbInput.BaselineOnly(fault.reason, fault.featureId)
        // No fault: BG is a real, finite value here (a missing BG is a REQUIRED_FEATURE_MISSING fault).
        if (!TrainedBgRange.contains(row.features[BG_ID - 1])) {
            return SmbInput.BaselineOnly(SmbFallBackReason.BG_OUTSIDE_TRAINED_RANGE, BG_ID)
        }
        return SmbInput.UseModel(row.features)
    }

    /**
     * The 20 raw values of rule 1 and every fault found, in schema order. This is the one place
     * that turns a tick into the `aimi-smb-core-v1` row: the call ([prepare]) and the training
     * corpus (`ResidualCorpusBuilder`) both use it, so the model is trained on exactly what it is
     * called with.
     *
     * Unlike [prepare], it never stops at a fault:
     * - a missing required feature gets its neutral value and a
     *   [SmbFallBackReason.REQUIRED_FEATURE_MISSING] fault;
     * - a value outside its domain is kept as it is (never clamped) with a
     *   [SmbFallBackReason.OUT_OF_DOMAIN] fault.
     */
    internal fun row(values: SmbTickValues): SmbRow {
        val out = ArrayList<Double>(SmbFeatureSchemaV1.FEATURE_COUNT)
        val faults = ArrayList<SmbFault>()
        for (feature in SmbFeatureSchemaV1.features.sortedBy { it.position }) {
            val value = rawValue(values, feature)?.takeIf { it.isFinite() }
            if (value == null) {
                if (feature.required) faults += SmbFault(SmbFallBackReason.REQUIRED_FEATURE_MISSING, feature.id)
                out += feature.neutral
                continue
            }
            if (value < feature.min || value > feature.max) {
                faults += SmbFault(SmbFallBackReason.OUT_OF_DOMAIN, feature.id)
            }
            out += value
        }
        return SmbRow(out, faults)
    }

    /** The raw value of one feature, by id. Ids are frozen by [SmbFeatureSchemaV1]. */
    private fun rawValue(v: SmbTickValues, feature: FeatureDescriptor): Double? = when (feature.id) {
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
        else -> null
    }
}
