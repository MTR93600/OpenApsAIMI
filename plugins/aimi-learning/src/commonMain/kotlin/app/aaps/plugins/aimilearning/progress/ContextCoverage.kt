// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.progress

import app.aaps.plugins.aimilearning.enrich.SampleContext

/** How well one context is covered by the usable samples (spec 1 section 6.3). */
enum class CoverageLevel {

    /** Enough data. */
    COVERED,

    /** Some data, not enough yet. */
    POOR,

    /** Not enough data. */
    ABSENT
}

/**
 * Spec 1 section 6.3, thresholds of declaration. [usableSamples] is `corpusRows` and
 * [usableLabelNonZero] is `corpusLabelNonZero`. POST_HYPO has lower thresholds because it is rare
 * and critical for safety. The level gives the context factor of the live cap
 * ([app.aaps.plugins.aimilearning.cap.AdjustmentCap.contextFactor]): full for COVERED, half for
 * POOR, and 0 for ABSENT, where the plugin does not change the dose.
 */
object ContextCoverage {

    const val COVERED_ROWS = 500
    const val COVERED_LABEL_NON_ZERO = 100
    const val POOR_ROWS = 100
    const val POOR_LABEL_NON_ZERO = 20

    const val POST_HYPO_COVERED_ROWS = 200
    const val POST_HYPO_COVERED_LABEL_NON_ZERO = 40
    const val POST_HYPO_POOR_ROWS = 50
    const val POST_HYPO_POOR_LABEL_NON_ZERO = 10

    fun level(context: SampleContext, usableSamples: Int, usableLabelNonZero: Int): CoverageLevel {
        val postHypo = context == SampleContext.POST_HYPO
        val coveredRows = if (postHypo) POST_HYPO_COVERED_ROWS else COVERED_ROWS
        val coveredLabel = if (postHypo) POST_HYPO_COVERED_LABEL_NON_ZERO else COVERED_LABEL_NON_ZERO
        val poorRows = if (postHypo) POST_HYPO_POOR_ROWS else POOR_ROWS
        val poorLabel = if (postHypo) POST_HYPO_POOR_LABEL_NON_ZERO else POOR_LABEL_NON_ZERO
        return when {
            usableSamples >= coveredRows && usableLabelNonZero >= coveredLabel -> CoverageLevel.COVERED
            usableSamples >= poorRows && usableLabelNonZero >= poorLabel       -> CoverageLevel.POOR
            else                                                               -> CoverageLevel.ABSENT
        }
    }
}
