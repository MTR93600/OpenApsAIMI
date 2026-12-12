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
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** `model_registry.json`: spec 4 section 2.1 and 2.2. */
class ModelRegistryJsonTest {

    private fun fullRegistry(): ModelRegistry {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        r = add(r, "m3", T0 + 50 * DAY)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m3", goodEvidence(T0 + 50 * DAY, days = 3), T0 + 53 * DAY)).registry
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
        assertTrue(text.contains("\"headMode\": \"RESIDUAL\""))
        assertFalse(text.contains("shadowEvidence"))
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
        assertNull(ModelRegistryJson.decode(text.replace("\"blockMask\": 0", "\"blockMask\": \"0\"")))
    }

    @Test
    fun registry_that_breaks_a_rule_gives_null() {
        // A RESIDUAL model with a mask bit: not valid (rust SPEC_NOTES point 24).
        val text = ModelRegistryJson.encode(add(aimi(), "m1", T0))
        assertNotNull(ModelRegistryJson.decode(text))
        assertNull(ModelRegistryJson.decode(text.replace("\"blockMask\": 0", "\"blockMask\": 2")))
        // The registry says OPENAPS_SMB, a host that does not take `aimi-uam-v1` models.
        assertNull(ModelRegistryJson.decode(text.replaceFirst("\"hostId\": \"AIMI\",\n    \"headMode\"", "\"hostId\": \"OPENAPS_SMB\",\n    \"headMode\"")))
    }

    // --- obsolete AIMI registry written for VALUE models (spec 7 D7-18) ---

    /** An AIMI registry file as the VALUE head wrote it: head mode VALUE, a VALUE model with its evidence. */
    private fun valueEraFile(): String = ModelRegistryJson.encode(add(aimi(), "m1", T0))
        .replace("\"headMode\": \"RESIDUAL\"", "\"headMode\": \"VALUE\"")
        .replace("\"blockMask\": 0", "\"blockMask\": 2")
        .replace("\"stepsMissingPermille\": 0", "\"stepsMissingPermille\": 60")
        .replace("\"liveVetoEvents\"", "\"shadowEvidence\": null,\n            \"liveVetoEvents\"")

    @Test
    fun a_value_era_aimi_file_is_no_registry_but_is_obsolete() {
        val text = valueEraFile()
        assertTrue(text.contains("\"headMode\": \"VALUE\""))
        assertNull(ModelRegistryJson.decode(text))
        assertEquals(ModelRegistry.empty(HostModelKind.HOST_AIMI), ModelRegistryJson.decodeObsolete(text, HostModelKind.HOST_AIMI))
    }

    @Test
    fun only_the_head_mode_makes_a_file_obsolete() {
        // A file of the head mode the host takes now is never obsolete, valid or not.
        val current = ModelRegistryJson.encode(add(aimi(), "m1", T0))
        assertNull(ModelRegistryJson.decodeObsolete(current, HostModelKind.HOST_AIMI))
        assertNull(ModelRegistryJson.decodeObsolete(current.replace("\"blockMask\": 0", "\"blockMask\": 2"), HostModelKind.HOST_AIMI))
        // Another host, another format version, broken text: not obsolete either.
        assertNull(ModelRegistryJson.decodeObsolete(valueEraFile(), HostModelKind.HOST_OPENAPS_SMB))
        assertNull(ModelRegistryJson.decodeObsolete(valueEraFile().replace("\"registryFormatVersion\": 1", "\"registryFormatVersion\": 2"), HostModelKind.HOST_AIMI))
        assertNull(ModelRegistryJson.decodeObsolete("{", HostModelKind.HOST_AIMI))
        assertNull(ModelRegistryJson.decodeObsolete(null, HostModelKind.HOST_AIMI))
    }

    @Test
    fun a_value_era_file_is_read_as_empty_and_the_next_commit_replaces_it() {
        val store = InMemoryModelFileStore()
        val path = ModelPaths.registryFile(HostModelKind.HOST_AIMI)!!
        val old = valueEraFile().encodeToByteArray()
        store.files[path] = old
        store.files["AIMI/m1.aimi"] = RegistryFixtures.bytesOf("m1")
        val read = RegistryFiles.loadWithHash(store, HostModelKind.HOST_AIMI)!!
        assertEquals(ModelRegistry.empty(HostModelKind.HOST_AIMI), read.registry)
        assertEquals(Sha256.fingerprint(old), read.contentSha256)
        // The VALUE model file is never served: it is an orphan of the new registry.
        assertEquals(listOf("m1.aimi"), RegistryFiles.orphanFiles(store, read.registry))
        // The training can add its first RESIDUAL model: the commit replaces the old file.
        val outcome = applied(RegistryMachine.addChallenger(read.registry, RegistryFixtures.aimiChallenger("m2"), T0 + DAY))
        assertTrue(RegistryFiles.commit(store, outcome, read.contentSha256))
        val now = RegistryFiles.load(store, HostModelKind.HOST_AIMI)!!
        assertEquals(HeadMode.RESIDUAL, now.headMode)
        assertEquals(listOf("m2"), now.models.map { it.modelId })
    }

    @Test
    fun unknown_extra_fields_are_ignored() {
        val text = ModelRegistryJson.encode(aimi()).replace("\"models\"", "\"comment\": \"x\",\n    \"models\"")
        assertEquals(aimi(), ModelRegistryJson.decode(text))
    }
}
