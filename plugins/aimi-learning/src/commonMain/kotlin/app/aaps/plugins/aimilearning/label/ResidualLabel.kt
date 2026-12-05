// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.label

/**
 * The training label of the RESIDUAL head (spec 6 section 4.3):
 *
 * `y = (real BG at +30 min - predicted BG at +30 min) / ISF used`, in U.
 *
 * Read it as: "how much insulin the host prediction missed in this context". When the BG came out
 * higher than the host predicted, `y > 0`: the host needed more insulin than it thought. The label
 * does not depend on the baseline (the baseline is only used for the cap and the hypo veto).
 *
 * This is the only implementation of the formula: the Rust training reads the label from the
 * corpus and does not compute it again. Pure, no I/O.
 *
 * The value is never bounded here. The rule "`|y| > 1.0 U` leaves the row out" (spec 6 section 4.3,
 * counter `label_outlier_excluded`) is applied by the Rust training only
 * ([app.aaps.plugins.aimilearning.training.TrainRunConstants.LABEL_OUTLIER_MILLI_UNITS]), so it is not done twice and is counted in the journal.
 */
object ResidualLabel {

    /**
     * Returns the label in U, or null when the row has no label: when any input is missing or not
     * finite, when [sensUsedMgdlPerU] is 0 or less, or when the result is not finite. A row without
     * a label does not enter the corpus.
     */
    fun compute(outcomeBg30Mgdl: Double?, predBg30Mgdl: Double?, sensUsedMgdlPerU: Double?): Double? {
        if (outcomeBg30Mgdl == null || predBg30Mgdl == null || sensUsedMgdlPerU == null) return null
        if (!outcomeBg30Mgdl.isFinite() || !predBg30Mgdl.isFinite() || !sensUsedMgdlPerU.isFinite()) return null
        if (sensUsedMgdlPerU <= 0.0) return null
        val y = (outcomeBg30Mgdl - predBg30Mgdl) / sensUsedMgdlPerU
        return if (y.isFinite()) y else null
    }
}
