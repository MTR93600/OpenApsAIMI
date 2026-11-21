// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.schema

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Freezes the `aimi-uam-v1` schema (spec 7 section 4). The order, ids, names and units are written
 * in model files and in the training corpus: if this test fails, the change needs a new schema
 * version and a new spec, not an update of the expected values.
 */
class AimiUamFeatureSchemaV1Test {

    private val features = AimiUamFeatureSchemaV1.features

    @Test
    fun schema_has_exactly_twenty_eight_features() {
        assertEquals(28, AimiUamFeatureSchemaV1.FEATURE_COUNT)
        assertEquals(AimiUamFeatureSchemaV1.FEATURE_COUNT, features.size)
        assertEquals("aimi-uam-v1", AimiUamFeatureSchemaV1.SCHEMA_ID)
    }

    @Test
    fun the_first_twenty_features_are_the_smb_core_schema() {
        assertEquals(SmbFeatureSchemaV1.features, features.take(SmbFeatureSchemaV1.FEATURE_COUNT))
    }

    @Test
    fun added_names_and_order_are_frozen() {
        val expected = listOf(
            "steps5m", "steps10m", "steps15m", "steps30m", "steps60m", "steps180m",
            "stepsAvailable", "mealSignalAgeMin",
        )
        assertEquals(expected, features.drop(SmbFeatureSchemaV1.FEATURE_COUNT).map { it.name })
    }

    @Test
    fun ids_are_one_to_twenty_eight_and_positions_match_the_index() {
        features.forEachIndexed { index, f ->
            assertEquals(index + 1, f.id, "id of ${f.name}")
            assertEquals(index, f.position, "position of ${f.name}")
        }
    }

    @Test
    fun added_units_are_frozen() {
        val expected = List(6) { FeatureUnit.STEPS } + listOf(FeatureUnit.NONE, FeatureUnit.MINUTES)
        assertEquals(expected, features.drop(SmbFeatureSchemaV1.FEATURE_COUNT).map { it.unit })
        assertEquals(13, FeatureUnit.STEPS.code)
    }

    @Test
    fun added_domains_and_neutral_values_are_frozen() {
        val added = features.drop(SmbFeatureSchemaV1.FEATURE_COUNT)
        assertEquals(listOf(2_000.0, 4_000.0, 6_000.0, 12_000.0, 20_000.0, 40_000.0, 1.0, 120.0), added.map { it.max })
        assertTrue(added.all { it.min == 0.0 })
        assertEquals(listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 120.0), added.map { it.neutral })
    }

    /** Missing steps are not "0 steps": only the availability flag is required. */
    @Test
    fun of_the_added_features_only_steps_available_is_required() {
        assertEquals(
            listOf("stepsAvailable"),
            features.drop(SmbFeatureSchemaV1.FEATURE_COUNT).filter { it.required }.map { it.name },
        )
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
