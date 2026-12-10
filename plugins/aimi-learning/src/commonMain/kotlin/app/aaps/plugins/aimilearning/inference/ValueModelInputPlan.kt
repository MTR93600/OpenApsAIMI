// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

/**
 * What a VALUE model file says about its inputs (spec 7 section 4.1, "Règle à l'entraînement",
 * point 4). The training writes two fields in the reserved bytes of `TRAINING_META`:
 *
 * - the block mask (one byte). Exactly one of these two bits is set:
 *   - bit 0 ([STEPS_MASKED_BIT]): the `STEPS` block (features 21 to 27 of `aimi-uam-v1`) was
 *     masked, because fewer than 30 % of the training rows had steps;
 *   - bit 1 ([STEPS_KEPT_GATE_PASSED_BIT]): the `STEPS` block was kept and the monotonic gate of
 *     spec 7 section 7.1 passed (more steps never give more than 0.01 U more dose).
 * - the share of training rows with `stepsAvailable = 0`, in per mille (u16). The training side
 *   computes it with FLOOR: `floor(1000 * missingRows / allRows)`. So 4.99 % is written as 49 and
 *   falls back to the UAM model in [ValueModelCallRule]. A masked block always writes 0.
 *
 * The call rule ([ValueModelCallRule]) and the feature vector ([AimiUamFeatureVector]) read this
 * plan. Steps count as "present" only when all six windows are known (0 or more): night rows with
 * six measured zeros are "present", never "missing". A partial answer is "missing".
 */
data class ValueModelInputPlan(
    /** True when the training masked the `STEPS` block: features 21 to 27 are always neutral. */
    val stepsBlockMasked: Boolean,
    /** Share of training rows with no source of steps, in per mille, 0 to [PERMILLE_MAX]. */
    val trainingMissingPermille: Int,
) {

    init {
        require(trainingMissingPermille in 0..PERMILLE_MAX) {
            "trainingMissingPermille must be in 0..$PERMILLE_MAX, was $trainingMissingPermille"
        }
    }

    companion object {

        /** Bit 0 of the block mask: the `STEPS` block was masked (spec 7 section 4.1). */
        const val STEPS_MASKED_BIT = 1

        /** Bit 1 of the block mask: the `STEPS` block was kept and the monotonic gate (section 7.1) passed. */
        const val STEPS_KEPT_GATE_PASSED_BIT = 2

        /** Every block bit this version knows. The `BASE` block is always kept and has no bit. */
        const val KNOWN_BLOCK_BITS = STEPS_MASKED_BIT or STEPS_KEPT_GATE_PASSED_BIT

        /** 1000 per mille = every row. */
        const val PERMILLE_MAX = 1000

        /**
         * Reads the two raw fields of the model file. Returns null when they are not valid:
         * - a block bit this version does not know;
         * - not exactly one of [STEPS_MASKED_BIT] and [STEPS_KEPT_GATE_PASSED_BIT] (so 0 and 3 are
         *   refused: a kept block without a passed monotonic gate is never used);
         * - a per mille value out of 0..[PERMILLE_MAX];
         * - a masked block with a per mille value other than 0.
         *
         * A null plan means the model must not be used (the host keeps the UAM model value). Never throws.
         */
        fun fromModelFile(blockMask: Int, missingPermille: Int): ValueModelInputPlan? {
            if (blockMask and KNOWN_BLOCK_BITS.inv() != 0) return null
            val masked = blockMask and STEPS_MASKED_BIT != 0
            val keptGatePassed = blockMask and STEPS_KEPT_GATE_PASSED_BIT != 0
            if (masked == keptGatePassed) return null
            if (missingPermille !in 0..PERMILLE_MAX) return null
            if (masked && missingPermille != 0) return null
            return ValueModelInputPlan(
                stepsBlockMasked = masked,
                trainingMissingPermille = missingPermille,
            )
        }
    }
}
