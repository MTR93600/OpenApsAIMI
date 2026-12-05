// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.activate
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.goodEvidence
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `model_registry.json`: spec 4 section 2.1 and 2.2. */
class ModelRegistryJsonTest {

    private fun fullRegistry(): ModelRegistry {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        r = add(r, "m3", T0 + 50 * DAY)
        r = applied(RegistryMachine.recordShadowEvidence(r, "m3", goodEvidence(T0 + 50 * DAY, days = 3), T0 + 53 * DAY)).registry
        return r
    }

    @Test
    fun registry_round_trips() {
        val r = fullRegistry()
        val text = ModelRegistryJson.encode(r)
        assertEquals(r, ModelRegistryJson.decode(text))
    }

    @Test
    fun empty_registry_round_trips() {
        val r = aimi()
        assertEquals(r, ModelRegistryJson.decode(ModelRegistryJson.encode(r)))
    }

    @Test
    fun json_has_the_format_version_and_host() {
        val text = ModelRegistryJson.encode(fullRegistry())
        assertTrue(text.contains("\"registryFormatVersion\": 1"))
        assertTrue(text.contains("\"hostId\": \"AIMI\""))
        assertTrue(text.contains("\"headMode\": \"VALUE\""))
        assertTrue(text.contains("\"author\": \"MTRDIAB\""))
    }

    @Test
    fun broken_text_gives_null() {
        assertNull(ModelRegistryJson.decode(null))
        assertNull(ModelRegistryJson.decode(""))
        assertNull(ModelRegistryJson.decode("{"))
        assertNull(ModelRegistryJson.decode("[]"))
    }

    @Test
    fun other_format_version_gives_null() {
        val text = ModelRegistryJson.encode(aimi()).replace("\"registryFormatVersion\": 1", "\"registryFormatVersion\": 2")
        assertNull(ModelRegistryJson.decode(text))
    }

    @Test
    fun unknown_state_or_code_gives_null() {
        val text = ModelRegistryJson.encode(fullRegistry())
        assertNull(ModelRegistryJson.decode(text.replace("\"SHADOW\"", "\"CANDIDATE\"")))
        assertNull(ModelRegistryJson.decode(text.replace("\"SHADOW_STARTED\"", "\"SOMETHING_NEW\"")))
    }

    @Test
    fun missing_required_field_gives_null() {
        val text = ModelRegistryJson.encode(fullRegistry())
        assertNull(ModelRegistryJson.decode(text.replace("\"artifactSha256\"", "\"other\"")))
        assertNull(ModelRegistryJson.decode(text.replace("\"inRing\"", "\"other\"")))
    }

    @Test
    fun wrong_type_gives_null() {
        val text = ModelRegistryJson.encode(aimi().let { add(it, "m1", T0) })
        assertNull(ModelRegistryJson.decode(text.replace("\"blockMask\": 2", "\"blockMask\": \"2\"")))
    }

    @Test
    fun registry_that_breaks_a_rule_gives_null() {
        // A VALUE model with no mask bit: not valid for the round-5 contract.
        val text = ModelRegistryJson.encode(add(aimi(), "m1", T0))
        assertNotNull(ModelRegistryJson.decode(text))
        assertNull(ModelRegistryJson.decode(text.replace("\"blockMask\": 2", "\"blockMask\": 0")))
        // The registry says OPENAPS_SMB, a host that does not take VALUE models.
        assertNull(ModelRegistryJson.decode(text.replaceFirst("\"hostId\": \"AIMI\",\n    \"headMode\"", "\"hostId\": \"OPENAPS_SMB\",\n    \"headMode\"")))
    }

    @Test
    fun unknown_extra_fields_are_ignored() {
        val text = ModelRegistryJson.encode(aimi()).replace("\"models\"", "\"comment\": \"x\",\n    \"models\"")
        assertEquals(aimi(), ModelRegistryJson.decode(text))
    }
}
