// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.schema

/**
 * Unit codes of a feature, as stored in the FEATURE_SCHEMA section of a model artifact
 * (spec 3, B.2). The codes are written in model files: never change or reuse a code.
 */
enum class FeatureUnit(val code: Int) {
    NONE(0),
    MGDL(1),
    MGDL_PER_5MIN(2),
    UNITS(3),
    UNITS_PER_HOUR(4),
    PROBABILITY(5),
    RATIO(6),
    MINUTES(7),
    CYCLIC(8),
    GRAMS(9),

    // Codes 10 to 12 were added in L0: spec 3 B.2 had no code for these units of the V1 schema.
    HOURS(10),
    MGDL_PER_UNIT(11),
    GRAMS_PER_UNIT(12),

    // Code 13 was added by spec 7 section 4 for the steps of the AIMI value head: AimiUamFeatureSchemaV1.
    STEPS(13),
}

/** Feature groups (spec 3, B.2). Version 1 of the schema only uses [CORE_V1]. */
enum class FeatureGroup(val code: Int) {
    CORE_V1(0),
}

/**
 * One feature of the schema.
 *
 * - [id] is stable and never reused (spec 3, B.2). [position] is the index in the input vector.
 * - [name] is ASCII, at most 24 characters (it is written in the model file).
 * - [required]: when a required feature is missing, the plugin gives no adjustment for the tick
 *   (baseline only). The [neutral] value is then never used to make up the missing value.
 *   Only an optional feature is replaced by its [neutral] value.
 * - [min]..[max] is the plausible domain. A training row outside the domain is excluded,
 *   never clamped (spec 2, step 4).
 */
data class FeatureDescriptor(
    val id: Int,
    val position: Int,
    val name: String,
    val unit: FeatureUnit,
    val group: FeatureGroup,
    val required: Boolean,
    val min: Double,
    val max: Double,
    val neutral: Double,
)

/**
 * The V1 feature schema of the SMB head: exactly 20 features, in this order (spec 1, section 1,
 * F01 to F20; spec 6). The order is a contract with the training and with every model file:
 * any change needs schema version 2 and a new spec.
 *
 * Source of each feature: F01 to F09, F14, F15 and F17 to F20 come from the host request
 * (`MlSmbRequest`, spec 6 section 3.2) or, for imported history, from the apsResults JSON
 * (spec 1, section 3.3). F10 to F13 (TDD) and F16 are computed by the plugin from the
 * treatments, the same way for every host (spec 1, section 3.5).
 */
object SmbFeatureSchemaV1 {

    const val SCHEMA_ID = "aimi-smb-core-v1"
    const val SCHEMA_VERSION = 1
    const val FEATURE_COUNT = 20

    /** Longest allowed feature name, in ASCII characters (spec 3, B.2). */
    const val MAX_NAME_LENGTH = 24

    val features: List<FeatureDescriptor> = listOf(
        core(1, "bg", FeatureUnit.MGDL, min = 39.0, max = 401.0, neutral = 120.0),
        core(2, "delta", FeatureUnit.MGDL_PER_5MIN, min = -60.0, max = 60.0, neutral = 0.0),
        core(3, "shortAvgDelta", FeatureUnit.MGDL_PER_5MIN, min = -60.0, max = 60.0, neutral = 0.0),
        core(4, "longAvgDelta", FeatureUnit.MGDL_PER_5MIN, min = -60.0, max = 60.0, neutral = 0.0),
        core(5, "iob", FeatureUnit.UNITS, min = -15.0, max = 60.0, neutral = 0.0),
        core(6, "cob", FeatureUnit.GRAMS, min = 0.0, max = 500.0, neutral = 0.0),
        core(7, "targetBg", FeatureUnit.MGDL, min = 60.0, max = 300.0, neutral = 100.0),
        core(8, "sensUsed", FeatureUnit.MGDL_PER_UNIT, min = 2.0, max = 1000.0, neutral = 50.0),
        core(9, "sensitivityRatio", FeatureUnit.RATIO, min = 0.1, max = 5.0, neutral = 1.0, required = false),
        core(10, "tdd7dPerHour", FeatureUnit.UNITS_PER_HOUR, min = 0.0, max = 20.0, neutral = 1.7),
        core(11, "tdd2dPerHour", FeatureUnit.UNITS_PER_HOUR, min = 0.0, max = 20.0, neutral = 1.7),
        core(12, "tddDailyPerHour", FeatureUnit.UNITS_PER_HOUR, min = 0.0, max = 20.0, neutral = 1.7),
        core(13, "tdd24hPerHour", FeatureUnit.UNITS_PER_HOUR, min = 0.0, max = 20.0, neutral = 1.7),
        core(14, "hourOfDay", FeatureUnit.NONE, min = 0.0, max = 23.0, neutral = 12.0),
        core(15, "isWeekend", FeatureUnit.NONE, min = 0.0, max = 1.0, neutral = 0.0),
        // Missing means "no carbs in the last 6 hours": the neutral value says exactly that.
        core(16, "lastCarbAgeMin", FeatureUnit.MINUTES, min = 0.0, max = 360.0, neutral = 360.0, required = false),
        core(17, "profileIsf", FeatureUnit.MGDL_PER_UNIT, min = 2.0, max = 1000.0, neutral = 50.0),
        core(18, "profileIc", FeatureUnit.GRAMS_PER_UNIT, min = 1.0, max = 150.0, neutral = 10.0),
        core(19, "profileBasal", FeatureUnit.UNITS_PER_HOUR, min = 0.0, max = 10.0, neutral = 1.0),
        core(20, "insulinEndHours", FeatureUnit.HOURS, min = 2.0, max = 12.0, neutral = 5.0),
    )

    private fun core(
        id: Int,
        name: String,
        unit: FeatureUnit,
        min: Double,
        max: Double,
        neutral: Double,
        required: Boolean = true,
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
