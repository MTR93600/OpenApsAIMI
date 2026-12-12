// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.activate
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.bytesOf
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec 7 D7-14: after a safety action on the active model, the registry turns on the previous valid model. */
class AutoRollbackTest {

    private fun fp(id: String) = Sha256.fingerprint(bytesOf(id))
    private fun size(id: String) = bytesOf(id).size.toLong()
    private fun bytesFor(id: String) = ObservedArtifact(id, fp(id), size(id))

    /** m1 active from day 14, m2 active from day 44 (m1 retired by supersede). */
    private fun twoModels(): ModelRegistry = activate(activate(aimi(), "m1", T0), "m2", T0 + 30 * DAY)

    /** m1, m2, m3 turned on in this order; m3 is active. */
    private fun threeModels(): ModelRegistry = activate(twoModels(), "m3", T0 + 60 * DAY)

    private fun assertRoundTrip(r: ModelRegistry) {
        assertTrue(r.problems().isEmpty(), r.problems().toString())
        assertEquals(r, ModelRegistryJson.decode(ModelRegistryJson.encode(r)))
    }

    @Test
    fun live_hypo_veto_on_m2_brings_back_m1_retired_by_supersede() {
        val r = twoModels()
        assertEquals("m1", RegistryMachine.autoRollbackTarget(r)!!.modelId)
        val now = T0 + 50 * DAY
        val out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, now, "live hypo veto", bytesFor("m1")))
        assertEquals(AutoRollback.RESTORED, out.autoRollback)
        val m1 = out.registry.active!!
        assertEquals("m1", m1.modelId)
        assertEquals(DecisionBy.AUTO, m1.decisionBy)
        assertEquals(DecisionCode.ROLLBACK_AUTO, m1.decisionCode)
        assertEquals(now, m1.activatedAtMs)
        assertNull(m1.retiredAtMs)
        assertEquals(T0 + 14 * DAY, m1.firstUserActivationMs)
        val m2 = out.registry.byId("m2")!!
        assertEquals(ModelState.RETIRED, m2.state)
        assertEquals(DecisionBy.VETO, m2.decisionBy)
        assertEquals(now, m2.safetyStoppedAtMs)
        assertTrue(out.filesToDelete.isEmpty())
        assertRoundTrip(out.registry)
    }

    @Test
    fun the_restored_model_is_served_on_the_next_tick() {
        val out = applied(RegistryMachine.deactivate(twoModels(), DecisionBy.VETO, T0 + 50 * DAY, null, bytesFor("m1")))
        val tick = TickModelSelector.choose(out.registry, HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, mapOf("m1" to fp("m1")))
        assertEquals(TickAnswer.ACTIVE, tick.answer)
        assertEquals("m1", tick.answering!!.modelId)
    }

    @Test
    fun veto_with_no_candidate_leaves_no_active_model() {
        val r = activate(aimi(), "m1", T0)
        assertNull(RegistryMachine.autoRollbackTarget(r))
        val out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 20 * DAY, null, bytesFor("m1")))
        assertEquals(AutoRollback.NO_CANDIDATE, out.autoRollback)
        assertNull(out.registry.active)
        assertEquals(T0 + 20 * DAY, out.registry.byId("m1")!!.safetyStoppedAtMs)
        assertRoundTrip(out.registry)
    }

    @Test
    fun hash_mismatch_on_the_candidate_leaves_no_active_model() {
        val now = T0 + 50 * DAY
        val tampered = ObservedArtifact("m1", fp("tampered"), size("m1"))
        val out = applied(RegistryMachine.deactivate(twoModels(), DecisionBy.VETO, now, null, tampered))
        assertEquals(AutoRollback.CANDIDATE_QUARANTINED, out.autoRollback)
        assertNull(out.registry.active)
        val m1 = out.registry.byId("m1")!!
        assertEquals(ModelState.QUARANTINED, m1.state)
        assertEquals(DecisionCode.QUARANTINE_HASH, m1.decisionCode)
        assertFalse(m1.inRing)
        assertEquals(now, m1.safetyStoppedAtMs)
        assertNull(RegistryMachine.rollbackTarget(out.registry))
        assertNull(RegistryMachine.autoRollbackTarget(out.registry))
        assertRoundTrip(out.registry)
    }

    @Test
    fun size_mismatch_on_the_candidate_leaves_no_active_model() {
        val wrongSize = ObservedArtifact("m1", fp("m1"), size("m1") + 1)
        val out = applied(RegistryMachine.deactivate(twoModels(), DecisionBy.VETO, T0 + 50 * DAY, null, wrongSize))
        assertEquals(AutoRollback.CANDIDATE_QUARANTINED, out.autoRollback)
        assertNull(out.registry.active)
    }

    @Test
    fun no_bytes_for_the_candidate_stops_the_model_and_leaves_no_active_model() {
        val r = twoModels()
        for (observed in listOf(null, bytesFor("m2"))) {
            val out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 50 * DAY, null, observed))
            assertEquals(AutoRollback.NOT_VERIFIED, out.autoRollback)
            assertNull(out.registry.active)
            assertEquals(ModelState.RETIRED, out.registry.byId("m2")!!.state)
            // The user can still go back to m1 by hand.
            assertEquals("m1", RegistryMachine.rollbackTarget(out.registry)!!.modelId)
        }
    }

    @Test
    fun chain_of_vetoes_goes_back_one_model_at_a_time_then_to_none() {
        var r = threeModels()
        // m3 veto: m2 is back.
        var out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 80 * DAY, null, bytesFor("m2")))
        assertEquals(AutoRollback.RESTORED, out.autoRollback)
        assertEquals("m2", out.registry.active!!.modelId)
        r = out.registry
        assertRoundTrip(r)
        // m2 veto: m1 is back, never m3.
        assertEquals("m1", RegistryMachine.autoRollbackTarget(r)!!.modelId)
        out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 81 * DAY, null, bytesFor("m1")))
        assertEquals(AutoRollback.RESTORED, out.autoRollback)
        assertEquals("m1", out.registry.active!!.modelId)
        assertEquals(DecisionCode.ROLLBACK_AUTO, out.registry.active!!.decisionCode)
        r = out.registry
        assertRoundTrip(r)
        // m1 veto: nothing is left; m2 and m3 never come back.
        assertNull(RegistryMachine.autoRollbackTarget(r))
        out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 82 * DAY, null, bytesFor("m3")))
        assertEquals(AutoRollback.NO_CANDIDATE, out.autoRollback)
        assertNull(out.registry.active)
        assertNull(RegistryMachine.rollbackTarget(out.registry))
        assertTrue(out.registry.models.all { it.safetyStoppedAtMs != null })
        assertRoundTrip(out.registry)
    }

    @Test
    fun the_stopped_model_never_comes_back_even_with_its_own_bytes() {
        val out = applied(RegistryMachine.deactivate(twoModels(), DecisionBy.AUTO, T0 + 50 * DAY, null, bytesFor("m2")))
        assertEquals(AutoRollback.NOT_VERIFIED, out.autoRollback)
        assertNull(out.registry.active)
        assertFalse(RegistryMachine.isRollbackCandidate(out.registry.byId("m2")!!))
    }

    @Test
    fun non_finite_output_quarantines_the_active_model_and_brings_back_the_previous_one() {
        val now = T0 + 50 * DAY
        val out = applied(RegistryMachine.quarantine(twoModels(), "m2", DecisionCode.QUARANTINE_NONFINITE_PROD, now, "NaN", bytesFor("m1")))
        assertEquals(AutoRollback.RESTORED, out.autoRollback)
        assertEquals("m1", out.registry.active!!.modelId)
        val m2 = out.registry.byId("m2")!!
        assertEquals(ModelState.QUARANTINED, m2.state)
        assertEquals(DecisionCode.QUARANTINE_NONFINITE_PROD, m2.decisionCode)
        assertEquals(now, m2.safetyStoppedAtMs)
        assertRoundTrip(out.registry)
    }

    @Test
    fun fingerprint_mismatch_on_the_active_model_brings_back_the_previous_one() {
        val out = applied(RegistryMachine.verifyArtifact(twoModels(), "m2", fp("tampered"), size("m2"), T0 + 50 * DAY, bytesFor("m1")))
        assertEquals(AutoRollback.RESTORED, out.autoRollback)
        assertEquals("m1", out.registry.active!!.modelId)
        assertEquals(DecisionCode.QUARANTINE_HASH, out.registry.byId("m2")!!.decisionCode)
    }

    @Test
    fun matching_bytes_on_the_active_model_change_nothing() {
        val r = twoModels()
        val out = applied(RegistryMachine.verifyArtifact(r, "m2", fp("m2"), size("m2"), T0 + 50 * DAY, bytesFor("m1")))
        assertEquals(r, out.registry)
        assertNull(out.autoRollback)
    }

    @Test
    fun user_deactivation_never_turns_a_model_on() {
        val out = applied(RegistryMachine.deactivate(twoModels(), DecisionBy.USER, T0 + 50 * DAY, null, bytesFor("m1")))
        assertNull(out.autoRollback)
        assertNull(out.registry.active)
        assertNull(out.registry.byId("m2")!!.safetyStoppedAtMs)
    }

    @Test
    fun a_model_the_user_turned_off_never_comes_back_by_itself() {
        // m1 turned on, then turned off by the user at day 20; m2 turned on later and stopped by a veto.
        val off = applied(RegistryMachine.deactivate(activate(aimi(), "m1", T0), DecisionBy.USER, T0 + 20 * DAY)).registry
        val r = activate(off, "m2", T0 + 30 * DAY)
        assertEquals(DecisionCode.BASELINE_ONLY_MANUAL, r.byId("m1")!!.decisionCode)
        assertNull(RegistryMachine.autoRollbackTarget(r))
        // Only the user can turn it on again.
        assertEquals("m1", RegistryMachine.rollbackTarget(r)!!.modelId)
        val out = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 50 * DAY, "live hypo veto", bytesFor("m1")))
        assertEquals(AutoRollback.NO_CANDIDATE, out.autoRollback)
        assertNull(out.registry.active)
        assertEquals(ModelState.RETIRED, out.registry.byId("m1")!!.state)
        assertRoundTrip(out.registry)
    }

    @Test
    fun quarantine_of_a_challenger_does_not_touch_the_active_model() {
        val r = add(twoModels(), "m3", T0 + 50 * DAY)
        val out = applied(RegistryMachine.quarantine(r, "m3", DecisionCode.QUARANTINE_HASH, T0 + 51 * DAY, null, bytesFor("m1")))
        assertNull(out.autoRollback)
        assertEquals("m2", out.registry.active!!.modelId)
    }

    @Test
    fun model_never_turned_on_by_the_user_is_not_an_automatic_target() {
        // A registry written before the field existed: m1 has no first user activation.
        val r = twoModels()
        val old = r.copy(models = r.models.map { it.copy(firstUserActivationMs = null) })
        assertTrue(old.problems().isEmpty())
        assertEquals("m1", RegistryMachine.rollbackTarget(old)!!.modelId)
        assertNull(RegistryMachine.autoRollbackTarget(old))
        val out = applied(RegistryMachine.deactivate(old, DecisionBy.VETO, T0 + 50 * DAY, null, bytesFor("m1")))
        assertEquals(AutoRollback.NO_CANDIDATE, out.autoRollback)
        assertNull(out.registry.active)
        // A user rollback marks it as turned on by the user.
        val back = applied(RegistryMachine.rollbackByUser(out.registry, fp("m1"), size("m1"), T0 + 51 * DAY)).registry
        assertEquals(T0 + 51 * DAY, back.active!!.firstUserActivationMs)
    }

    @Test
    fun hand_made_auto_active_entry_never_turned_on_by_the_user_is_refused() {
        val auto = ModelEntryBuilder.validActive("a").copy(
            decisionBy = DecisionBy.AUTO,
            decisionCode = DecisionCode.ROLLBACK_AUTO,
            firstUserActivationMs = 10,
        )
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(auto)).problems().isEmpty())
        for (bad in listOf(
            auto.copy(firstUserActivationMs = null),
            auto.copy(safetyStoppedAtMs = 15),
            auto.copy(decisionCode = DecisionCode.ACTIVATED_MANUAL),
            auto.copy(decisionCode = DecisionCode.ROLLBACK_MANUAL),
            auto.copy(decisionBy = DecisionBy.VETO),
            auto.copy(decisionBy = DecisionBy.USER),
            ModelEntryBuilder.validActive("a").copy(safetyStoppedAtMs = 15),
        )) {
            val r = ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(bad))
            assertTrue(r.problems().isNotEmpty(), bad.toString())
            assertNull(ModelRegistryJson.decode(ModelRegistryJson.encode(r)), bad.toString())
        }
    }
}
