// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

import app.aaps.plugins.aimilearning.enrich.SampleFilters
import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.TrainedBgRange
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * The `aimi-uam-v1` input of a VALUE model (spec 7 section 4 and 4.1). Sleeping gives 0 measured
 * steps with `stepsAvailable` = 1: a normal case, never "missing".
 */
class AimiUamFeatureVectorTest {

    private val keptRare = ValueModelInputPlan(stepsBlockMasked = false, trainingMissingPermille = 0)
    private val keptOften = ValueModelInputPlan(stepsBlockMasked = false, trainingMissingPermille = 500)
    private val masked = ValueModelInputPlan(stepsBlockMasked = true, trainingMissingPermille = 900)

    /** Every value inside its domain and different from its neutral value, so each position can be checked. */
    private val tick = AimiUamTickValues(
        bgMgdl = 150.0,
        deltaMgdl5m = 3.0,
        shortAvgDeltaMgdl5m = 2.5,
        longAvgDeltaMgdl5m = 1.5,
        iobU = 2.2,
        cobG = 15.0,
        targetBgMgdl = 105.0,
        sensUsedMgdlPerU = 45.0,
        sensitivityRatio = 1.1,
        tdd7dPerHour = 1.8,
        tdd2dPerHour = 1.9,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.1,
        hourOfDay = 3,
        isWeekend = true,
        lastCarbAgeMin = 90,
        profileIsfMgdlPerU = 48.0,
        profileIcGPerU = 9.0,
        profileBasalUPerH = 0.9,
        insulinEndHours = 6.0,
        steps5m = 10,
        steps10m = 20,
        steps15m = 30,
        steps30m = 40,
        steps60m = 50,
        steps180m = 60,
        stepsAvailable = true,
        mealSignalAgeMin = 30,
    )

    /** The vector of [tick], by feature id 1 to 28. */
    private val tickVector = listOf(
        150.0, 3.0, 2.5, 1.5, 2.2, 15.0, 105.0, 45.0, 1.1, 1.8,
        1.9, 2.0, 2.1, 3.0, 1.0, 90.0, 48.0, 9.0, 0.9, 6.0,
        10.0, 20.0, 30.0, 40.0, 50.0, 60.0, 1.0, 30.0,
    )

    private val neutral: List<Double> = AimiUamFeatureSchemaV1.features.sortedBy { it.id }.map { it.neutral }

    private fun noSteps(t: AimiUamTickValues) = t.copy(
        steps5m = null, steps10m = null, steps15m = null, steps30m = null, steps60m = null, steps180m = null,
        stepsAvailable = false,
    )

    private fun features(input: AimiUamInput): List<Double> = assertIs<AimiUamInput.UseModel>(input).features

    private fun assertFallBack(input: AimiUamInput, reason: ValueFallBackReason, featureId: Int?) {
        val fallBack = assertIs<AimiUamInput.FallBackToUamModel>(input)
        assertEquals(reason, fallBack.reason)
        assertEquals(featureId, fallBack.featureId)
    }

    /** The values of ids 21 to 27 (index 20 to 26). */
    private fun stepsBlock(v: List<Double>) = v.subList(20, 27)

    // --- Order and neutral values -------------------------------------------------------------

    @Test
    fun vector_is_in_schema_order_for_every_id() {
        val v = features(AimiUamFeatureVector.prepare(tick, keptRare))
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, v.size)
        assertEquals(tickVector, v)
        // The test tick must really differ from neutral at every position, or the order check is weak.
        tickVector.indices.forEach { i -> assertNotEquals(neutral[i], tickVector[i], "position $i") }
    }

    @Test
    fun neutral_values_match_the_schema_for_every_id() {
        // Required features at their neutral value, optional features missing, steps missing.
        val f = AimiUamFeatureSchemaV1.features.sortedBy { it.id }.map { it.neutral }
        val t = AimiUamTickValues(
            bgMgdl = f[0], deltaMgdl5m = f[1], shortAvgDeltaMgdl5m = f[2], longAvgDeltaMgdl5m = f[3],
            iobU = f[4], cobG = f[5], targetBgMgdl = f[6], sensUsedMgdlPerU = f[7],
            sensitivityRatio = null,
            tdd7dPerHour = f[9], tdd2dPerHour = f[10], tddDailyPerHour = f[11], tdd24hPerHour = f[12],
            hourOfDay = f[13].toInt(), isWeekend = f[14] == 1.0,
            lastCarbAgeMin = null,
            profileIsfMgdlPerU = f[16], profileIcGPerU = f[17], profileBasalUPerH = f[18], insulinEndHours = f[19],
            steps5m = null, steps10m = null, steps15m = null, steps30m = null, steps60m = null, steps180m = null,
            stepsAvailable = false,
            mealSignalAgeMin = null,
        )
        assertEquals(neutral, features(AimiUamFeatureVector.prepare(t, keptOften)))
        assertEquals(neutral, features(AimiUamFeatureVector.prepare(t, masked)))
    }

    @Test
    fun missing_optional_features_take_their_neutral_value() {
        val t = tick.copy(sensitivityRatio = null, lastCarbAgeMin = null, mealSignalAgeMin = null)
        val v = features(AimiUamFeatureVector.prepare(t, keptRare))
        assertEquals(1.0, v[8]) // id 9 sensitivityRatio
        assertEquals(360.0, v[15]) // id 16 lastCarbAgeMin: no carbs in 6 h
        assertEquals(120.0, v[27]) // id 28 mealSignalAgeMin
    }

    @Test
    fun a_value_that_is_not_finite_is_missing() {
        val optional = features(AimiUamFeatureVector.prepare(tick.copy(sensitivityRatio = Double.NaN), keptRare))
        assertEquals(1.0, optional[8])
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(iobU = Double.POSITIVE_INFINITY), keptRare), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 5)
    }

    @Test
    fun a_missing_required_feature_stops_the_call_and_is_never_made_neutral() {
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = null), keptRare), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 1)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(iobU = null), keptRare), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 5)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(tdd24hPerHour = null), masked), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 13)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(isWeekend = null), masked), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 15)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(insulinEndHours = null), masked), ValueFallBackReason.REQUIRED_FEATURE_MISSING, 20)
    }

    @Test
    fun a_value_outside_the_domain_is_not_clamped_and_stops_the_call() {
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 450.0), keptRare), ValueFallBackReason.OUT_OF_DOMAIN, 1)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(iobU = 61.0), keptRare), ValueFallBackReason.OUT_OF_DOMAIN, 5)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(hourOfDay = 24), keptRare), ValueFallBackReason.OUT_OF_DOMAIN, 14)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(steps5m = 2_001), keptRare), ValueFallBackReason.OUT_OF_DOMAIN, 21)
    }

    @Test
    fun domain_bounds_are_inside() {
        val v = features(AimiUamFeatureVector.prepare(tick.copy(iobU = 60.0, steps5m = 2_000), keptRare))
        assertEquals(60.0, v[4])
        assertEquals(2_000.0, v[20])
    }

    // --- BG range of the training (filter F8) --------------------------------------------------

    @Test
    fun bg_39_and_401_fall_back_although_inside_the_domain() {
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 39.0), keptRare), ValueFallBackReason.BG_OUTSIDE_TRAINED_RANGE, 1)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 401.0), keptRare), ValueFallBackReason.BG_OUTSIDE_TRAINED_RANGE, 1)
        assertFallBack(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 39.0), masked), ValueFallBackReason.BG_OUTSIDE_TRAINED_RANGE, 1)
    }

    @Test
    fun bg_40_and_400_use_the_model() {
        assertEquals(40.0, features(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 40.0), keptRare))[0])
        assertEquals(400.0, features(AimiUamFeatureVector.prepare(tick.copy(bgMgdl = 400.0), keptRare))[0])
    }

    @Test
    fun call_bg_range_is_the_training_f8_range() {
        assertEquals(40.0, TrainedBgRange.MIN_MGDL)
        assertEquals(400.0, TrainedBgRange.MAX_MGDL)
        for (bg in listOf(39.0, 39.99, 40.0, 150.0, 400.0, 400.01, 401.0)) {
            val call = AimiUamFeatureVector.prepare(tick.copy(bgMgdl = bg), keptRare)
            assertEquals(SampleFilters.isBgOutOfRange(bg), call is AimiUamInput.FallBackToUamModel, "bg $bg")
        }
    }

    @Test
    fun the_training_row_keeps_bg_outside_the_trained_range() {
        // The BG rule is for the call only: the row itself has no fault, F8 removes it from the corpus.
        val row = AimiUamFeatureVector.row(tick.copy(bgMgdl = 39.0), stepsBlockMasked = false)
        assertEquals(39.0, row.features[0])
        assertTrue(row.faults.isEmpty())
    }

    // --- Steps: night, missing, masked --------------------------------------------------------

    @Test
    fun night_with_zero_measured_steps_uses_the_model_and_keeps_zero() {
        val night = tick.copy(steps5m = 0, steps10m = 0, steps15m = 0, steps30m = 0, steps60m = 0, steps180m = 0, stepsAvailable = true)
        assertTrue(AimiUamFeatureVector.stepsAvailable(night))
        // The training had 0 per mille of missing steps: a night tick must still use the model.
        assertEquals(0, keptRare.trainingMissingPermille)
        val v = features(AimiUamFeatureVector.prepare(night, keptRare))
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 1.0), stepsBlock(v))
    }

    @Test
    fun missing_steps_fall_back_to_uam_model_under_fifty_per_mille() {
        val missing = noSteps(tick)
        for (permille in listOf(0, 49)) {
            val plan = ValueModelInputPlan(stepsBlockMasked = false, trainingMissingPermille = permille)
            assertFallBack(AimiUamFeatureVector.prepare(missing, plan), ValueFallBackReason.STEPS_MISSING_RARE_IN_TRAINING, null)
        }
    }

    @Test
    fun missing_steps_use_the_model_from_fifty_per_mille_with_neutral_steps() {
        val missing = noSteps(tick)
        for (permille in listOf(50, 1000)) {
            val plan = ValueModelInputPlan(stepsBlockMasked = false, trainingMissingPermille = permille)
            val v = features(AimiUamFeatureVector.prepare(missing, plan))
            assertEquals(neutral.subList(20, 27), stepsBlock(v))
            assertEquals(0.0, v[26])
            assertEquals(tickVector.subList(0, 20), v.subList(0, 20))
        }
    }

    @Test
    fun steps_values_are_ignored_when_the_tick_says_no_source() {
        val t = tick.copy(stepsAvailable = false)
        assertFallBack(AimiUamFeatureVector.prepare(t, keptRare), ValueFallBackReason.STEPS_MISSING_RARE_IN_TRAINING, null)
        val v = features(AimiUamFeatureVector.prepare(t, keptOften))
        assertEquals(neutral.subList(20, 27), stepsBlock(v))
    }

    @Test
    fun a_partial_steps_answer_counts_as_missing_and_is_never_read_as_zero() {
        val partial = tick.copy(steps180m = null)
        assertFalse(AimiUamFeatureVector.stepsAvailable(partial))
        assertFallBack(AimiUamFeatureVector.prepare(partial, keptRare), ValueFallBackReason.STEPS_MISSING_RARE_IN_TRAINING, null)
        val v = features(AimiUamFeatureVector.prepare(partial, keptOften))
        assertEquals(neutral.subList(20, 27), stepsBlock(v))

        val negative = tick.copy(steps5m = -1)
        assertFalse(AimiUamFeatureVector.stepsAvailable(negative))
        assertEquals(neutral.subList(20, 27), stepsBlock(features(AimiUamFeatureVector.prepare(negative, keptOften))))
    }

    @Test
    fun masked_block_ignores_the_steps_of_the_tick() {
        val v = features(AimiUamFeatureVector.prepare(tick, masked))
        assertEquals(neutral.subList(20, 27), stepsBlock(v))
        assertEquals(0.0, v[26])
        assertEquals(tickVector.subList(0, 20), v.subList(0, 20))
        assertEquals(tickVector[27], v[27])
    }

    @Test
    fun masked_block_ignores_steps_outside_the_domain_and_missing_steps() {
        val wild = tick.copy(steps5m = 50_000, steps180m = -3)
        assertEquals(neutral.subList(20, 27), stepsBlock(features(AimiUamFeatureVector.prepare(wild, masked))))
        val rareMasked = ValueModelInputPlan(stepsBlockMasked = true, trainingMissingPermille = 0)
        assertEquals(neutral.subList(20, 27), stepsBlock(features(AimiUamFeatureVector.prepare(noSteps(tick), rareMasked))))
    }

    // --- Meal signal age ----------------------------------------------------------------------

    @Test
    fun meal_signal_age_follows_the_capture_mapping() {
        fun age(min: Int?) = features(AimiUamFeatureVector.prepare(tick.copy(mealSignalAgeMin = min), keptRare))[27]
        assertEquals(0.0, age(0))
        assertEquals(119.0, age(119))
        assertEquals(120.0, age(120))
        assertEquals(120.0, age(150))
        assertEquals(120.0, age(null))
        assertEquals(120.0, age(-5))
    }
}
