// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.schema

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Freezes the V1 schema. The order, ids, names and units are written in model files and in
 * the training corpus: if this test fails, the change needs schema version 2 and a new spec,
 * not an update of the expected values.
 */
class SmbFeatureSchemaV1Test {

    private val features = SmbFeatureSchemaV1.features

    @Test
    fun schema_has_exactly_twenty_features() {
        assertEquals(20, SmbFeatureSchemaV1.FEATURE_COUNT)
        assertEquals(SmbFeatureSchemaV1.FEATURE_COUNT, features.size)
    }

    @Test
    fun order_and_names_are_frozen() {
        val expected = listOf(
            "bg", "delta", "shortAvgDelta", "longAvgDelta", "iob", "cob", "targetBg", "sensUsed",
            "sensitivityRatio", "tdd7dPerHour", "tdd2dPerHour", "tddDailyPerHour", "tdd24hPerHour",
            "hourOfDay", "isWeekend", "lastCarbAgeMin", "profileIsf", "profileIc", "profileBasal",
            "insulinEndHours",
        )
        assertEquals(expected, features.map { it.name })
    }

    @Test
    fun ids_are_one_to_twenty_and_positions_match_the_index() {
        features.forEachIndexed { index, f ->
            assertEquals(index + 1, f.id, "id of ${f.name}")
            assertEquals(index, f.position, "position of ${f.name}")
        }
    }

    @Test
    fun units_are_frozen() {
        val expected = listOf(
            FeatureUnit.MGDL, FeatureUnit.MGDL_PER_5MIN, FeatureUnit.MGDL_PER_5MIN, FeatureUnit.MGDL_PER_5MIN,
            FeatureUnit.UNITS, FeatureUnit.GRAMS, FeatureUnit.MGDL, FeatureUnit.MGDL_PER_UNIT,
            FeatureUnit.RATIO, FeatureUnit.UNITS_PER_HOUR, FeatureUnit.UNITS_PER_HOUR, FeatureUnit.UNITS_PER_HOUR,
            FeatureUnit.UNITS_PER_HOUR, FeatureUnit.NONE, FeatureUnit.NONE, FeatureUnit.MINUTES,
            FeatureUnit.MGDL_PER_UNIT, FeatureUnit.GRAMS_PER_UNIT, FeatureUnit.UNITS_PER_HOUR, FeatureUnit.HOURS,
        )
        assertEquals(expected, features.map { it.unit })
    }

    @Test
    fun unit_codes_are_frozen() {
        val expected = mapOf(
            FeatureUnit.NONE to 0, FeatureUnit.MGDL to 1, FeatureUnit.MGDL_PER_5MIN to 2, FeatureUnit.UNITS to 3,
            FeatureUnit.UNITS_PER_HOUR to 4, FeatureUnit.PROBABILITY to 5, FeatureUnit.RATIO to 6,
            FeatureUnit.MINUTES to 7, FeatureUnit.CYCLIC to 8, FeatureUnit.GRAMS to 9, FeatureUnit.HOURS to 10,
            FeatureUnit.MGDL_PER_UNIT to 11, FeatureUnit.GRAMS_PER_UNIT to 12,
            // Added by spec 7 section 4.
            FeatureUnit.STEPS to 13,
        )
        assertEquals(expected, FeatureUnit.entries.associateWith { it.code })
    }

    @Test
    fun names_are_short_unique_ascii() {
        assertEquals(features.size, features.map { it.name }.toSet().size)
        features.forEach { f ->
            assertTrue(f.name.length <= SmbFeatureSchemaV1.MAX_NAME_LENGTH, "name too long: ${f.name}")
            assertTrue(f.name.all { it.code in 0x21..0x7E }, "name not printable ASCII: ${f.name}")
        }
    }

    @Test
    fun only_sensitivity_ratio_and_last_carb_age_are_optional() {
        assertEquals(
            setOf("sensitivityRatio", "lastCarbAgeMin"),
            features.filter { !it.required }.map { it.name }.toSet(),
        )
    }

    @Test
    fun neutral_values_are_finite_and_inside_the_domain() {
        features.forEach { f ->
            assertTrue(f.min < f.max, "empty domain for ${f.name}")
            assertTrue(f.neutral.isFinite(), "neutral not finite for ${f.name}")
            assertTrue(f.neutral in f.min..f.max, "neutral outside domain for ${f.name}")
        }
    }

    @Test
    fun every_feature_is_in_the_core_group() {
        assertTrue(features.all { it.group == FeatureGroup.CORE_V1 })
    }
}
