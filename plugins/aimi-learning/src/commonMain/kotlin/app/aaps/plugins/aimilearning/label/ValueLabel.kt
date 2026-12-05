// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.label

/**
 * The training label of the VALUE head (spec 7, decision D7-3):
 *
 * `y = delivered SMB + (real BG at +30 min - predicted BG at +30 min) / ISF used`,
 * then bounded to `[0, maxSMB of the tick]`.
 *
 * Read it as: "the SMB that would have been right". When the BG came out higher than the host
 * predicted, more insulin was needed; when it came out lower, less.
 *
 * This is the only implementation of the formula: the Rust training reads the label from the
 * corpus and does not compute it again (spec 7 section 7). Pure, no I/O.
 */
object ValueLabel {

    /**
     * Returns the label in U, or null when the row has no label (spec 7 section 7): when any input
     * is missing or not finite, when [sensUsedMgdlPerU] is 0 or less, when [deliveredSmbU] is
     * negative, or when [maxSmbU] is negative. A row without a label does not enter the corpus.
     */
    fun compute(
        deliveredSmbU: Double?,
        outcomeBg30Mgdl: Double?,
        predBg30Mgdl: Double?,
        sensUsedMgdlPerU: Double?,
        maxSmbU: Double?,
    ): Double? {
        if (deliveredSmbU == null || outcomeBg30Mgdl == null || predBg30Mgdl == null || sensUsedMgdlPerU == null || maxSmbU == null) return null
        if (!deliveredSmbU.isFinite() || !outcomeBg30Mgdl.isFinite() || !predBg30Mgdl.isFinite()) return null
        if (!sensUsedMgdlPerU.isFinite() || !maxSmbU.isFinite()) return null
        if (sensUsedMgdlPerU <= 0.0 || deliveredSmbU < 0.0 || maxSmbU < 0.0) return null
        val raw = deliveredSmbU + (outcomeBg30Mgdl - predBg30Mgdl) / sensUsedMgdlPerU
        if (!raw.isFinite()) return null
        return raw.coerceIn(0.0, maxSmbU)
    }
}
