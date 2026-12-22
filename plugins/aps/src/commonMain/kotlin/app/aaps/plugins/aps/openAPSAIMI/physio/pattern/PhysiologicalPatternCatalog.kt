package app.aaps.plugins.aps.openAPSAIMI.physio.pattern

/**
 * Static metadata and policy hints for each [PhysiologicalPatternId].
 *
 * ## Reading `capKind`
 *
 * [PatternCapKind.SOFT] is a proposal. The other two both bind, and the difference between them is
 * what the cap means, not what it does today:
 *
 *  - [PatternCapKind.PROTECTIVE] - a guard answering a measured state that makes insulin dangerous
 *    now: exercise, IOB surveillance, post-hypo rebound, a compression artefact. `RecursiveBelief
 *    Resolver` re-binds the cap after every lift for these.
 *  - [PatternCapKind.HARD] - a standing belief about the patient: endocrine, recovery, context, and
 *    the meal shapes that are not proposals. It is also the default, which is how beliefs came to
 *    hold a guard's authority without anyone choosing it.
 *
 * Keep a new pattern's kind honest. A slow belief marked PROTECTIVE will survive every meal lift,
 * which is a real dosing decision and not a label.
 */
object PhysiologicalPatternCatalog {

    private val definitions: Map<PhysiologicalPatternId, PatternDefinition> = listOf(
        hormonalDef(
            PhysiologicalPatternId.DAWN_CORTISOL,
            smbCapFraction = 0.343,
        ),
        hormonalDef(
            PhysiologicalPatternId.MALE_CIRCADIAN_HORMONAL,
            smbCapFraction = 0.343,
        ),
        hormonalDef(
            PhysiologicalPatternId.FEMALE_CYCLE_HORMONAL,
            smbCapFraction = 0.343,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.ENDOGENOUS_COUNTER_REGULATORY,
            category = PhysiologicalPatternCategory.ENDOCRINE,
            dominantScaleMinutes = 180,
            suppressMealInterpretation = true,
            suppressHyperRelease = true,
            suppressWaveletBoost = true,
            smbCapFraction = 0.187,
            mealLeafCredScale = 0.10,
            hyperLeafCredScale = 0.25,
            waveletCredScale = 0.15,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.NGR_NIGHT_GROWTH,
            category = PhysiologicalPatternCategory.ENDOCRINE,
            dominantScaleMinutes = 480,
            suppressHyperRelease = true,
            smbCapFraction = 0.281,
            hyperLeafCredScale = 0.55,
        ),
        // Meal patterns carry their own (generous) SMB cap so cap coverage stays continuous when a
        // meal classification displaces a capped pattern mid-rise (e.g. SEDENTARY_DAY flapping) —
        // otherwise patternCapU goes null and the HTR min-cap branch can be skipped entirely.
        PatternDefinition(
            id = PhysiologicalPatternId.MEAL_DECLARED,
            category = PhysiologicalPatternCategory.MEAL,
            dominantScaleMinutes = 60,
            smbCapFraction = 0.937,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.MEAL_UNDECLARED_FAST,
            category = PhysiologicalPatternCategory.MEAL,
            dominantScaleMinutes = 60,
            smbCapFraction = 0.75,
            // Soft proposal: Harmonia may lift within maxSMBHB / hard envelope on confirmed rise.
            capKind = PatternCapKind.SOFT,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.MEAL_FIRST_WAVE,
            category = PhysiologicalPatternCategory.MEAL,
            dominantScaleMinutes = 15,
            smbCapFraction = 0.75,
            capKind = PatternCapKind.SOFT,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.MEAL_SECOND_WAVE,
            category = PhysiologicalPatternCategory.MEAL,
            dominantScaleMinutes = 60,
            smbCapFraction = 0.625,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.LATE_FAT_PROTEIN,
            category = PhysiologicalPatternCategory.MEAL,
            dominantScaleMinutes = 180,
            smbCapFraction = 0.531,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.STRESS_CORTISOL_ACUTE,
            category = PhysiologicalPatternCategory.STRESS_RECOVERY,
            dominantScaleMinutes = 60,
            suppressMealInterpretation = true,
            smbCapFraction = 0.468,
            mealLeafCredScale = 0.35,
            hyperLeafCredScale = 0.65,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.PSYCHOSOCIAL_STRESS,
            category = PhysiologicalPatternCategory.STRESS_RECOVERY,
            dominantScaleMinutes = 480,
            suppressMealInterpretation = true,
            suppressHyperRelease = true,
            smbCapFraction = 0.437,
            mealLeafCredScale = 0.30,
            hyperLeafCredScale = 0.50,
        ),
        recoveryDef(PhysiologicalPatternId.SLEEP_DEBT),
        recoveryDef(PhysiologicalPatternId.HRV_DEPRESSED),
        recoveryDef(PhysiologicalPatternId.RECOVERY_NEEDED),
        PatternDefinition(
            id = PhysiologicalPatternId.POOR_SLEEP_MORNING_RISE,
            category = PhysiologicalPatternCategory.STRESS_RECOVERY,
            dominantScaleMinutes = 480,
            suppressMealInterpretation = true,
            suppressHyperRelease = true,
            suppressWaveletBoost = true,
            smbCapFraction = 0.312,
            mealLeafCredScale = 0.12,
            hyperLeafCredScale = 0.35,
            waveletCredScale = 0.15,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.INFECTION_RISK,
            category = PhysiologicalPatternCategory.STRESS_RECOVERY,
            dominantScaleMinutes = 480,
            suppressHyperRelease = true,
            smbCapFraction = 0.375,
            hyperLeafCredScale = 0.45,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.EXERCISE_ACUTE,
            category = PhysiologicalPatternCategory.ACTIVITY,
            dominantScaleMinutes = 15,
            suppressHyperRelease = true,
            smbCapFraction = 0.25,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.POST_EXERCISE_SENSITIVITY,
            category = PhysiologicalPatternCategory.ACTIVITY,
            dominantScaleMinutes = 180,
            suppressHyperRelease = true,
            smbCapFraction = 0.343,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.SEDENTARY_DAY,
            category = PhysiologicalPatternCategory.ACTIVITY,
            dominantScaleMinutes = 480,
            smbCapFraction = 0.562,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.EXERCISE_LOCKOUT,
            category = PhysiologicalPatternCategory.ACTIVITY,
            dominantScaleMinutes = 480,
            suppressHyperRelease = true,
            smbCapFraction = 0.218,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.IOB_STACKING_SURVEILLANCE,
            category = PhysiologicalPatternCategory.INSULIN_TRAJECTORY,
            dominantScaleMinutes = 60,
            suppressHyperRelease = true,
            smbCapFraction = 0.312,
            hyperLeafCredScale = 0.40,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.POST_HYPO_REBOUND,
            category = PhysiologicalPatternCategory.INSULIN_TRAJECTORY,
            dominantScaleMinutes = 15,
            suppressMealInterpretation = true,
            suppressHyperRelease = true,
            suppressWaveletBoost = true,
            smbCapFraction = 0.343,
            mealLeafCredScale = 0.15,
            hyperLeafCredScale = 0.35,
            waveletCredScale = 0.20,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.HYPER_INSTALLED,
            category = PhysiologicalPatternCategory.INSULIN_TRAJECTORY,
            dominantScaleMinutes = 180,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.COMPRESSION_ARTIFACT,
            category = PhysiologicalPatternCategory.INSULIN_TRAJECTORY,
            dominantScaleMinutes = 15,
            suppressHyperRelease = true,
            mealLeafCredScale = 0.20,
            capKind = PatternCapKind.PROTECTIVE,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.CONTEXT_ILLNESS,
            category = PhysiologicalPatternCategory.CONTEXT,
            dominantScaleMinutes = 480,
            suppressHyperRelease = true,
            smbCapFraction = 0.406,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.CONTEXT_STRESS_INTENT,
            category = PhysiologicalPatternCategory.CONTEXT,
            dominantScaleMinutes = 480,
            suppressMealInterpretation = true,
            smbCapFraction = 0.437,
        ),
        PatternDefinition(
            id = PhysiologicalPatternId.CONTEXT_ACTIVITY_INTENT,
            category = PhysiologicalPatternCategory.ACTIVITY,
            dominantScaleMinutes = 480,
            suppressHyperRelease = true,
            smbCapFraction = 0.281,
            capKind = PatternCapKind.PROTECTIVE,
        ),
    ).associateBy { it.id }

    val all: List<PatternDefinition> = definitions.values.toList()

    fun definitionOf(id: PhysiologicalPatternId): PatternDefinition =
        definitions[id] ?: error("Missing pattern definition for $id")

    fun categoryOf(id: PhysiologicalPatternId): PhysiologicalPatternCategory =
        definitionOf(id).category

    private fun hormonalDef(id: PhysiologicalPatternId, smbCapFraction: Double) = PatternDefinition(
        id = id,
        category = PhysiologicalPatternCategory.ENDOCRINE,
        dominantScaleMinutes = 480,
        suppressMealInterpretation = true,
        suppressHyperRelease = true,
        suppressWaveletBoost = true,
        smbCapFraction = smbCapFraction,
        mealLeafCredScale = 0.15,
        hyperLeafCredScale = 0.40,
        waveletCredScale = 0.20,
    )

    /**
     * Sleep debt, depressed HRV and "recovery needed": watch, do not block the meal.
     *
     * These three held `smbCapFraction = 0.406`, which is 0.65 U against
     * [LEGACY_REFERENCE_MAX_SMB_HB_U]. That 0.65 U came in on 2026-06-06 inside a commit whose
     * message says what was added and never why any value was chosen. It was one rung of a
     * hand-made ladder of 21 caps from 0.30 U to 0.90 U in steps of 0.05 U, and the same 0.65 U was
     * given to `CONTEXT_ILLNESS` as well, so it was a general "suppress a bit" number, not a
     * statement about sleep. No document in the repository explains it.
     *
     * It also points the wrong way. Too little sleep raises cortisol and insulin resistance, so
     * glucose runs higher and needs **more** insulin, not 40 % less. Watching is the useful part of
     * these patterns; capping the dose while glucose climbs is not.
     *
     * Measured over 331 replayed ticks from 2026-12-19 to 2026-12-22, this cap held a hard ceiling
     * of 1.02 U through every daytime meal. The digestive wave floor was applied and taken back
     * again on 24 of 28 daytime wave ticks, 6.36 U in all, while no night tick was ever touched.
     * Removing the cap moves 3.27 U over those three days, 5 % of the SMB total, on 16 ticks, all
     * with glucose between 110 and 233 mg/dL and rising. No tick dosed more below 110 mg/dL.
     *
     * `suppressMealInterpretation` went with it, for the same reason and with its own measurement:
     * removing it moves 3.20 U over the same three days on 16 ticks. Twelve of them are at 119 to
     * 220 mg/dL, and four of those went from exactly 0.000 U to 0.43 - 0.93 U at 202 to 220 mg/dL:
     * the rule was not damping a meal correction there, it was stopping it. Below 110 mg/dL it
     * changed two ticks by 0.003 U and 0.020 U. One tick at 111 mg/dL went from 0.000 U to 0.315 U;
     * the replay does not give the slope of that tick, so that one is stated, not explained.
     *
     * What stays, and why: `suppressHyperRelease`, `suppressWaveletBoost` and the three credibility
     * scales. They are no better grounded - same commit, same silence - but over the same 331 ticks
     * each of them changed **nothing at all**. They are not dead code: they have 20 to 74 readers
     * and are fully wired; their conditions simply never bound in this window. Removing a live rule
     * whose effect cannot be seen is flying blind, so they stay until a window exercises them.
     *
     * The replay gives doses, not outcomes: it cannot say the glucose would have been better.
     */
    private fun recoveryDef(id: PhysiologicalPatternId) = PatternDefinition(
        id = id,
        category = PhysiologicalPatternCategory.STRESS_RECOVERY,
        dominantScaleMinutes = 480,
        suppressHyperRelease = true,
        suppressWaveletBoost = true,
        mealLeafCredScale = 0.20,
        hyperLeafCredScale = 0.45,
        waveletCredScale = 0.25,
    )
}
