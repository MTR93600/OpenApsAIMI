// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.schema

/**
 * The BG range a model is trained on: 40 to 400 mg/dL, both ends inside.
 *
 * Two places use it, and must use the same numbers:
 * - the training rows: filter F8 (spec 1 section 4) leaves out a row outside this range;
 * - the call of a VALUE model: outside this range the host keeps its UAM model value, because the
 *   model never learned such a tick.
 *
 * It is narrower than the domain of the `bg` feature (39 to 401 mg/dL in [SmbFeatureSchemaV1]),
 * which only says which values a sensor can give.
 */
object TrainedBgRange {

    const val MIN_MGDL = 40.0
    const val MAX_MGDL = 400.0

    /** True when [bgMgdl] is finite and in `[MIN_MGDL, MAX_MGDL]`. */
    fun contains(bgMgdl: Double): Boolean = bgMgdl.isFinite() && bgMgdl >= MIN_MGDL && bgMgdl <= MAX_MGDL
}
