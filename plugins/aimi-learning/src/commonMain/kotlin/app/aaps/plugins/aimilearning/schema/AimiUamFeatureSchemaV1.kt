// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.schema

/**
 * The feature schema of the VALUE head of the AIMI host (spec 7 section 4): the model that gives
 * the full SMB in place of `modelUAM.tflite`. Exactly 28 features, in this order:
 *
 * - ids 1 to 20 are the features of [SmbFeatureSchemaV1], unchanged (same ids, names, units,
 *   domains and neutral values);
 * - ids 21 to 26 are the steps over the last 5, 10, 15, 30, 60 and 180 minutes;
 * - id 27 says whether a source of steps (watch or phone) gave a value;
 * - id 28 is the age of the last meal signal (spec 7 section 5), 120 when there was none in the
 *   last 120 minutes.
 *
 * Missing steps are never "0 steps": with no source, features 21 to 26 take their neutral value
 * and `stepsAvailable` is 0, so the network can learn that a 0 with no source does not mean
 * "at rest". A real measured 0 has `stepsAvailable` = 1.
 *
 * The order is a contract with the training and with every model file: any change needs a new
 * schema version and a new spec.
 */
object AimiUamFeatureSchemaV1 {

    const val SCHEMA_ID = "aimi-uam-v1"
    const val SCHEMA_VERSION = 1
    const val FEATURE_COUNT = 28

    /** A meal signal covers the 120 minutes after it (spec 7 section 5). Also the neutral value of id 28. */
    const val MEAL_SIGNAL_WINDOW_MIN = 120

    val features: List<FeatureDescriptor> = SmbFeatureSchemaV1.features + listOf(
        added(21, "steps5m", FeatureUnit.STEPS, min = 0.0, max = 2_000.0, neutral = 0.0, required = false),
        added(22, "steps10m", FeatureUnit.STEPS, min = 0.0, max = 4_000.0, neutral = 0.0, required = false),
        added(23, "steps15m", FeatureUnit.STEPS, min = 0.0, max = 6_000.0, neutral = 0.0, required = false),
        added(24, "steps30m", FeatureUnit.STEPS, min = 0.0, max = 12_000.0, neutral = 0.0, required = false),
        added(25, "steps60m", FeatureUnit.STEPS, min = 0.0, max = 20_000.0, neutral = 0.0, required = false),
        added(26, "steps180m", FeatureUnit.STEPS, min = 0.0, max = 40_000.0, neutral = 0.0, required = false),
        added(27, "stepsAvailable", FeatureUnit.NONE, min = 0.0, max = 1.0, neutral = 0.0, required = true),
        added(
            28, "mealSignalAgeMin", FeatureUnit.MINUTES,
            min = 0.0, max = MEAL_SIGNAL_WINDOW_MIN.toDouble(), neutral = MEAL_SIGNAL_WINDOW_MIN.toDouble(), required = false,
        ),
    )

    private fun added(
        id: Int,
        name: String,
        unit: FeatureUnit,
        min: Double,
        max: Double,
        neutral: Double,
        required: Boolean,
    ) = FeatureDescriptor(
        id = id,
        position = id - 1,
        name = name,
        unit = unit,
        group = FeatureGroup.CORE_V1,
        required = required,
        min = min,
        max = max,
        neutral = neutral,
    )
}
