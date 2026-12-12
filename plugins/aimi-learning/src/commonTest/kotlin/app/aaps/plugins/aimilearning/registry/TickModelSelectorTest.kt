// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.activate
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.bytesOf
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.goodEvidence
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.residualChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.smb
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Which model answers a tick: none, shadow or active. */
class TickModelSelectorTest {

    private val aimiHost = HostModelKind.HOST_AIMI

    private fun loaded(vararg ids: String) = ids.associateWith { Sha256.fingerprint(bytesOf(it)) }

    @Test
    fun no_registry_gives_none() {
        val t = TickModelSelector.choose(null, aimiHost, HeadMode.RESIDUAL, emptyMap())
        assertEquals(TickAnswer.NONE, t.answer)
        assertEquals(NoModelReason.NO_REGISTRY, t.noModelReason)
    }

    @Test
    fun empty_registry_gives_none() {
        assertEquals(NoModelReason.NO_MODEL, TickModelSelector.choose(aimi(), aimiHost, HeadMode.RESIDUAL, emptyMap()).noModelReason)
    }

    @Test
    fun shadow_model_answers_in_shadow() {
        val r = add(aimi(), "m1", T0)
        val t = TickModelSelector.choose(r, aimiHost, HeadMode.RESIDUAL, loaded("m1"))
        assertEquals(TickAnswer.SHADOW, t.answer)
        assertEquals("m1", t.answering?.modelId)
        assertNull(t.shadowOnly)
    }

    @Test
    fun ready_model_still_answers_in_shadow() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        assertEquals(TickAnswer.SHADOW, TickModelSelector.choose(r, aimiHost, HeadMode.RESIDUAL, loaded("m1")).answer)
    }

    @Test
    fun active_model_answers_and_the_challenger_runs_in_shadow() {
        var r = activate(aimi(), "m1", T0)
        r = add(r, "m2", T0 + 20 * DAY)
        val t = TickModelSelector.choose(r, aimiHost, HeadMode.RESIDUAL, loaded("m1", "m2"))
        assertEquals(TickAnswer.ACTIVE, t.answer)
        assertEquals("m1", t.answering?.modelId)
        assertEquals("m2", t.shadowOnly?.modelId)
    }

    @Test
    fun active_model_with_wrong_bytes_falls_to_the_challenger_in_shadow() {
        var r = activate(aimi(), "m1", T0)
        r = add(r, "m2", T0 + 20 * DAY)
        val bad = loaded("m2") + ("m1" to Sha256.fingerprint("tampered".encodeToByteArray()))
        val t = TickModelSelector.choose(r, aimiHost, HeadMode.RESIDUAL, bad)
        assertEquals(TickAnswer.SHADOW, t.answer)
        assertEquals("m2", t.answering?.modelId)
    }

    @Test
    fun model_not_loaded_is_never_served() {
        val r = activate(aimi(), "m1", T0)
        val t = TickModelSelector.choose(r, aimiHost, HeadMode.RESIDUAL, emptyMap())
        assertEquals(TickAnswer.NONE, t.answer)
        assertEquals(NoModelReason.NOT_VERIFIED, t.noModelReason)
    }

    @Test
    fun aimi_registry_never_serves_another_host_or_a_value_request() {
        val r = activate(aimi(), "m1", T0)
        assertEquals(NoModelReason.HOST_MISMATCH, TickModelSelector.choose(r, HostModelKind.HOST_OPENAPS_SMB, HeadMode.RESIDUAL, loaded("m1")).noModelReason)
        assertEquals(NoModelReason.HEAD_MODE_MISMATCH, TickModelSelector.choose(r, aimiHost, HeadMode.VALUE, loaded("m1")).noModelReason)
    }

    @Test
    fun residual_registry_never_serves_a_value_request() {
        val r = applied(RegistryMachine.addChallenger(smb(), residualChallenger("s1"), T0)).registry
        val smbHost = HostModelKind.HOST_OPENAPS_SMB
        assertEquals(TickAnswer.SHADOW, TickModelSelector.choose(r, smbHost, HeadMode.RESIDUAL, loaded("s1")).answer)
        assertEquals(NoModelReason.HEAD_MODE_MISMATCH, TickModelSelector.choose(r, smbHost, HeadMode.VALUE, loaded("s1")).noModelReason)
    }

    @Test
    fun quarantined_or_deactivated_model_gives_none() {
        val r = activate(aimi(), "m1", T0)
        val q = applied(RegistryMachine.quarantine(r, "m1", DecisionCode.QUARANTINE_NONFINITE_PROD, T0 + 20 * DAY)).registry
        assertEquals(TickAnswer.NONE, TickModelSelector.choose(q, aimiHost, HeadMode.RESIDUAL, loaded("m1")).answer)
        val off = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 20 * DAY)).registry
        assertEquals(TickAnswer.NONE, TickModelSelector.choose(off, aimiHost, HeadMode.RESIDUAL, loaded("m1")).answer)
    }
}
