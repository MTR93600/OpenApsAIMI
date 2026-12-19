// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.activate
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.add
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimi
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.aimiChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.bytesOf
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.goodEvidence
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.refused
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.residualChallenger
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.smb
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Spec 4 section 2.3 to 2.5 with spec 6 section 5.4 and spec 7 section 2.2 and 3. */
class RegistryMachineTest {

    private fun fp(id: String) = Sha256.fingerprint(bytesOf(id))
    private fun size(id: String) = bytesOf(id).size.toLong()

    // --- add challenger ---

    @Test
    fun new_challenger_enters_shadow_with_its_kind() {
        val out = applied(RegistryMachine.addChallenger(aimi(), aimiChallenger("m1"), T0))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.SHADOW, m.state)
        assertEquals(ModelRole.CHALLENGER, m.role)
        assertEquals(DecisionCode.SHADOW_STARTED, m.decisionCode)
        assertEquals(T0, m.shadowStartedAtMs)
        assertEquals("m1.aimi", m.artifactFileName)
        assertEquals(HeadMode.RESIDUAL, m.headMode)
        assertEquals(0, m.blockMask)
        assertEquals("MTRDIAB", m.author)
        assertFalse(m.inRing)
        assertTrue(out.filesToDelete.isEmpty())
    }

    @Test
    fun new_challenger_replaces_the_old_challenger_and_deletes_its_file() {
        val r = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + DAY))
        val old = out.registry.byId("m1")!!
        assertEquals(ModelState.REJECTED, old.state)
        assertEquals(DecisionCode.SUPERSEDED, old.decisionCode)
        assertEquals(T0 + DAY, old.artifactDeletedAtMs)
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
        assertEquals("m2", out.registry.challenger?.modelId)
    }

    /**
     * Spec 7 D7-19: the model of a direct trial is the challenger. A training run replaces it in the
     * registry, because there is one challenger at a time, but it must never delete its file: the
     * user is judging that model.
     */
    @Test
    fun a_protected_challenger_is_superseded_but_its_file_is_kept() {
        val r = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + DAY, setOf("m1")))
        val old = out.registry.byId("m1")!!
        assertEquals(ModelState.REJECTED, old.state)
        assertEquals(DecisionCode.SUPERSEDED, old.decisionCode)
        assertNull(old.artifactDeletedAtMs)
        assertTrue(out.filesToDelete.isEmpty())
        assertEquals("m2", out.registry.challenger?.modelId)
        assertTrue(out.registry.problems().isEmpty())
    }

    /** A protected id that is not the challenger changes nothing. */
    @Test
    fun protecting_another_model_does_not_save_the_challenger() {
        val r = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + DAY, setOf("m9")))
        assertEquals(T0 + DAY, out.registry.byId("m1")!!.artifactDeletedAtMs)
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
    }

    @Test
    fun new_challenger_replaces_a_ready_challenger() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + 15 * DAY))
        assertEquals(ModelState.REJECTED, out.registry.byId("m1")!!.state)
        assertEquals(ModelState.SHADOW, out.registry.byId("m2")!!.state)
    }

    @Test
    fun challenger_parent_is_the_active_model() {
        val r = activate(aimi(), "m1", T0)
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + 20 * DAY))
        assertEquals("m1", out.registry.byId("m2")!!.parentModelId)
        assertEquals(ModelState.ACTIVE, out.registry.byId("m1")!!.state)
    }

    @Test
    fun duplicate_model_id_is_refused() {
        val r = add(aimi(), "m1", T0)
        val out = refused(RegistryMachine.addChallenger(r, aimiChallenger("m1", run = "other"), T0))
        assertEquals(RefusalReason.DUPLICATE, out.reason)
    }

    @Test
    fun duplicate_training_run_and_dataset_is_refused() {
        val r = add(aimi(), "m1", T0)
        val out = refused(RegistryMachine.addChallenger(r, aimiChallenger("m2", run = "run-m1"), T0))
        assertEquals(RefusalReason.DUPLICATE, out.reason)
    }

    @Test
    fun same_dataset_with_another_training_run_is_refused() {
        val r = add(aimi(), "m1", T0)
        val sameData = aimiChallenger("m2", run = "another-run").copy(datasetFingerprint = r.byId("m1")!!.datasetFingerprint)
        assertEquals(RefusalReason.DUPLICATE, refused(RegistryMachine.addChallenger(r, sameData, T0 + DAY)).reason)
        // Also when the first model was rejected: records are never removed.
        val gone = applied(RegistryMachine.rejectChallenger(r, "m1", DecisionCode.REPLAY_PARITY_FAIL, DecisionBy.AUTO, T0)).registry
        assertEquals(RefusalReason.DUPLICATE, refused(RegistryMachine.addChallenger(gone, sameData, T0 + DAY)).reason)
    }

    @Test
    fun aimi_model_is_refused_by_the_smb_host() {
        val out = refused(RegistryMachine.addChallenger(smb(), aimiChallenger("m1"), T0))
        assertEquals(RefusalReason.WRONG_KIND, out.reason)
    }

    @Test
    fun smb_model_is_refused_by_the_aimi_host() {
        val out = refused(RegistryMachine.addChallenger(aimi(), residualChallenger("m1"), T0))
        assertEquals(RefusalReason.WRONG_KIND, out.reason)
    }

    @Test
    fun residual_model_is_taken_by_the_residual_host() {
        val out = applied(RegistryMachine.addChallenger(smb(), residualChallenger("m1"), T0))
        assertEquals(ModelState.SHADOW, out.registry.byId("m1")!!.state)
    }

    @Test
    fun a_value_model_is_refused_by_every_host() {
        // Spec 7 D7-18: no host takes VALUE models any more.
        val value = aimiChallenger("m1", headMode = HeadMode.VALUE, blockMask = 2, permille = 60)
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.addChallenger(aimi(), value, T0)).reason)
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.addChallenger(smb(), value, T0)).reason)
    }

    @Test
    fun aimi_model_with_the_smb_schema_is_refused() {
        val out = refused(RegistryMachine.addChallenger(aimi(), aimiChallenger("m1", schemaId = SmbFeatureSchemaV1.SCHEMA_ID), T0))
        assertEquals(RefusalReason.WRONG_KIND, out.reason)
    }

    @Test
    fun aimi_model_with_a_mask_or_a_missing_rate_is_refused() {
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.addChallenger(aimi(), aimiChallenger("m1", blockMask = 2), T0)).reason)
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.addChallenger(aimi(), aimiChallenger("m1", permille = 10), T0)).reason)
    }

    @Test
    fun residual_model_with_a_mask_is_refused() {
        val bad = residualChallenger("m1").copy(blockMask = 1)
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.addChallenger(smb(), bad, T0)).reason)
    }

    @Test
    fun bad_model_id_or_fingerprint_or_size_is_refused() {
        val good = aimiChallenger("m1")
        for (bad in listOf(
            good.copy(modelId = "../evil"),
            good.copy(modelId = ""),
            good.copy(modelId = "a.b"),
            good.copy(artifactSha256 = "sha256:XYZ"),
            good.copy(artifactSha256 = fp("m1").uppercase()),
            good.copy(artifactSizeBytes = 0),
        )) {
            assertEquals(RefusalReason.BAD_INPUT, refused(RegistryMachine.addChallenger(aimi(), bad, T0)).reason, bad.toString())
        }
    }

    // --- shadow evidence ---

    @Test
    fun evidence_is_stored_on_the_challenger() {
        val r = add(aimi(), "m1", T0)
        val ev = goodEvidence(T0, days = 3)
        val out = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", ev, T0 + 3 * DAY))
        assertEquals(ev, out.registry.byId("m1")!!.residualEvidence)
        assertEquals(ModelState.SHADOW, out.registry.byId("m1")!!.state)
    }

    @Test
    fun evidence_with_a_veto_event_rejects_the_challenger() {
        val r = add(aimi(), "m1", T0)
        val ev = goodEvidence(T0, days = 2).copy(hypo = HypoVetoSummary(3, 1, 0.05, T0 + DAY))
        val out = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", ev, T0 + 2 * DAY))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.REJECTED, m.state)
        assertEquals(DecisionCode.HYPO_VETO_LIVE, m.decisionCode)
        assertEquals(DecisionBy.VETO, m.decisionBy)
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
    }

    @Test
    fun evidence_with_a_veto_event_rejects_a_ready_challenger() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        val ev = goodEvidence(T0, days = 15).copy(hypo = HypoVetoSummary(13, 1, 0.03, T0 + 15 * DAY))
        val out = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", ev, T0 + 15 * DAY))
        assertEquals(ModelState.REJECTED, out.registry.byId("m1")!!.state)
    }

    @Test
    fun bad_evidence_is_refused() {
        val r = add(aimi(), "m1", T0)
        val now = T0 + 14 * DAY
        val good = goodEvidence(T0)
        for (bad in listOf(
            good.copy(fromMs = T0 - 1),
            good.copy(toMs = T0 - 1, fromMs = T0),
            good.copy(toMs = now + 1),
            good.copy(predictions = -1),
            good.copy(modelMaeU = Double.NaN),
            good.copy(constantMaeU = -0.1),
            good.copy(hypo = HypoVetoSummary(1, 2, null, null)),
        )) {
            assertEquals(RefusalReason.BAD_EVIDENCE, refused(RegistryMachine.recordResidualShadowEvidence(r, "m1", bad, now)).reason, bad.toString())
        }
    }

    @Test
    fun sliding_window_evidence_is_refused() {
        // The shadow started at T0. Evidence for "the last 14 days" at day 16 starts at day 2.
        val r = add(aimi(), "m1", T0)
        val now = T0 + 16 * DAY
        val window = goodEvidence(T0 + 2 * DAY)
        val out = refused(RegistryMachine.recordResidualShadowEvidence(r, "m1", window, now))
        assertEquals(RefusalReason.BAD_EVIDENCE, out.reason)
        assertNull(r.byId("m1")!!.residualEvidence)
        // The same numbers over the whole shadow are taken.
        applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", window.copy(fromMs = T0), now))
    }

    @Test
    fun evidence_older_than_the_stored_evidence_is_refused() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0, days = 5), T0 + 5 * DAY)).registry
        val older = goodEvidence(T0, days = 3)
        assertEquals(RefusalReason.BAD_EVIDENCE, refused(RegistryMachine.recordResidualShadowEvidence(r, "m1", older, T0 + 6 * DAY)).reason)
    }

    @Test
    fun live_veto_count_is_kept_on_the_rejected_entry() {
        val r = add(aimi(), "m1", T0)
        val ev = goodEvidence(T0, days = 2).copy(hypo = HypoVetoSummary(4, 2, 0.05, T0 + DAY))
        val m = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", ev, T0 + 2 * DAY)).registry.byId("m1")!!
        assertEquals(2, m.liveVetoEvents)
        assertEquals(ModelState.REJECTED, m.state)
    }

    @Test
    fun served_entry_with_a_live_veto_breaks_the_rules() {
        // Spec 7 D7-19: a SHADOW model may carry a counted veto (kept for the direct trial)...
        val shadow = ModelEntryBuilder.entry("s", ModelState.SHADOW).copy(liveVetoEvents = 1)
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(shadow)).problems().isEmpty())
        // ...but a READY one may not: the normal path never serves a vetoed model.
        val ready = ModelEntryBuilder.entry("s", ModelState.READY).copy(liveVetoEvents = 1)
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(ready)).problems().isNotEmpty())
        val negative = ModelEntryBuilder.entry("s", ModelState.SHADOW).copy(liveVetoEvents = -1)
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(negative)).problems().isNotEmpty())
        val rejected = ModelEntryBuilder.entry("s", ModelState.REJECTED).copy(liveVetoEvents = 1)
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(rejected)).problems().isEmpty())
    }

    @Test
    fun ready_model_goes_back_to_shadow_when_new_evidence_fails() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        val worse = goodEvidence(T0, days = 15).copy(modelMaeU = 0.30)
        val m = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", worse, T0 + 15 * DAY)).registry.byId("m1")!!
        assertEquals(ModelState.SHADOW, m.state)
        assertNull(m.readyAtMs)
        assertEquals(T0, m.shadowStartedAtMs)
        assertEquals(DecisionBy.AUTO, m.decisionBy)
        assertEquals(worse, m.residualEvidence)
    }

    @Test
    fun ready_model_stays_ready_when_new_evidence_passes() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        val m = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0, days = 15), T0 + 15 * DAY)).registry.byId("m1")!!
        assertEquals(ModelState.READY, m.state)
        assertEquals(T0 + 14 * DAY, m.readyAtMs)
    }

    @Test
    fun evidence_for_a_model_that_is_not_a_challenger_is_refused() {
        val r = activate(aimi(), "m1", T0)
        val out = refused(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY))
        assertEquals(RefusalReason.WRONG_STATE, out.reason)
        assertEquals(RefusalReason.UNKNOWN_MODEL, refused(RegistryMachine.recordResidualShadowEvidence(r, "nope", goodEvidence(T0), T0)).reason)
    }

    // --- promote to ready ---

    @Test
    fun promotion_makes_the_model_ready_not_active() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        val out = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.READY, m.state)
        assertEquals(ModelRole.CHALLENGER, m.role)
        assertEquals(DecisionCode.PROMOTED, m.decisionCode)
        assertEquals(T0 + 14 * DAY, m.readyAtMs)
        assertNull(m.activatedAtMs)
        assertNull(out.registry.active)
    }

    @Test
    fun promotion_without_evidence_is_blocked() {
        val r = add(aimi(), "m1", T0)
        val out = refused(RegistryMachine.promoteToReady(r, "m1", T0 + 20 * DAY))
        assertEquals(RefusalReason.PROMOTION_BLOCKED, out.reason)
    }

    @Test
    fun promotion_with_weak_evidence_is_blocked_with_its_reasons() {
        var r = add(aimi(), "m1", T0)
        val weak = goodEvidence(T0, days = 13).copy(predictions = 3_999, modelMaeU = 0.25)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", weak, T0 + 13 * DAY)).registry
        val out = refused(RegistryMachine.promoteToReady(r, "m1", T0 + 13 * DAY))
        assertEquals(RefusalReason.PROMOTION_BLOCKED, out.reason)
        assertEquals(
            listOf(PromotionBlock.SHADOW_TOO_SHORT, PromotionBlock.TOO_FEW_PREDICTIONS, PromotionBlock.MAE_RATIO_TOO_HIGH),
            out.promotionBlocks,
        )
    }

    @Test
    fun promotion_too_soon_after_an_activation_is_blocked() {
        // m1 is active from day 14. m2 shadows from day 14 to day 28.
        var r = activate(aimi(), "m1", T0)
        r = add(r, "m2", T0 + 14 * DAY)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m2", goodEvidence(T0 + 14 * DAY), T0 + 28 * DAY)).registry
        // Allowed at day 28: the last activation was 14 days ago.
        applied(RegistryMachine.promoteToReady(r, "m2", T0 + 28 * DAY))
        // The user turns m1 off at day 25 and on again at day 26: the last activation is now 2 days ago.
        r = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 25 * DAY)).registry
        r = applied(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 26 * DAY)).registry
        val out = refused(RegistryMachine.promoteToReady(r, "m2", T0 + 28 * DAY))
        assertEquals(listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION), out.promotionBlocks)
    }

    @Test
    fun both_hosts_promote_on_the_same_residual_rule() {
        var r = applied(RegistryMachine.addChallenger(smb(), residualChallenger("m1"), T0)).registry
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        assertEquals(ModelState.READY, applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry.byId("m1")!!.state)
    }

    @Test
    fun only_a_shadow_model_can_be_promoted() {
        val r = activate(aimi(), "m1", T0)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.promoteToReady(r, "m1", T0 + 30 * DAY)).reason)
    }

    // --- activate by user ---

    @Test
    fun user_activates_a_ready_model() {
        val r = activate(aimi(), "m1", T0)
        val m = r.active!!
        assertEquals("m1", m.modelId)
        assertEquals(ModelRole.CHAMPION, m.role)
        assertEquals(DecisionCode.ACTIVATED_MANUAL, m.decisionCode)
        assertEquals(DecisionBy.USER, m.decisionBy)
        assertTrue(m.inRing)
        assertNull(r.challenger)
    }

    @Test
    fun a_shadow_model_cannot_be_activated() {
        val r = add(aimi(), "m1", T0)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.activateByUser(r, "m1", fp("m1"), size("m1"), T0)).reason)
    }

    @Test
    fun activation_with_wrong_bytes_is_refused() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m1", goodEvidence(T0), T0 + 14 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m1", T0 + 14 * DAY)).registry
        assertEquals(RefusalReason.INTEGRITY_MISMATCH, refused(RegistryMachine.activateByUser(r, "m1", fp("other"), size("m1"), T0 + 14 * DAY)).reason)
        assertEquals(RefusalReason.INTEGRITY_MISMATCH, refused(RegistryMachine.activateByUser(r, "m1", fp("m1"), size("m1") + 1, T0 + 14 * DAY)).reason)
    }

    @Test
    fun activation_is_refused_when_the_promotion_rule_no_longer_passes() {
        // m1 active from day 14. m2 shadows from day 14 and is ready at day 28.
        var r = activate(aimi(), "m1", T0)
        r = add(r, "m2", T0 + 14 * DAY)
        r = applied(RegistryMachine.recordResidualShadowEvidence(r, "m2", goodEvidence(T0 + 14 * DAY), T0 + 28 * DAY)).registry
        r = applied(RegistryMachine.promoteToReady(r, "m2", T0 + 28 * DAY)).registry
        // The user turns m1 off and on again at day 29 and 30: the last activation is now day 30.
        r = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 29 * DAY)).registry
        r = applied(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 30 * DAY)).registry
        val out = refused(RegistryMachine.activateByUser(r, "m2", fp("m2"), size("m2"), T0 + 31 * DAY))
        assertEquals(RefusalReason.PROMOTION_BLOCKED, out.reason)
        assertEquals(listOf(PromotionBlock.TOO_SOON_AFTER_LAST_ACTIVATION), out.promotionBlocks)
        // 7 days after the last activation it is allowed.
        val ok = applied(RegistryMachine.activateByUser(r, "m2", fp("m2"), size("m2"), T0 + 37 * DAY))
        assertEquals("m2", ok.registry.active!!.modelId)
    }

    @Test
    fun new_activation_retires_the_old_active_model() {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        assertEquals("m2", r.active!!.modelId)
        val old = r.byId("m1")!!
        assertEquals(ModelState.RETIRED, old.state)
        assertEquals(DecisionCode.SUPERSEDED, old.decisionCode)
        assertTrue(old.inRing)
        assertEquals(1, r.models.count { it.state == ModelState.ACTIVE })
    }

    // --- ring ---

    @Test
    fun fourth_model_in_the_ring_evicts_the_oldest_retired_one() {
        var r = aimi()
        for ((i, id) in listOf("m1", "m2", "m3").withIndex()) r = activate(r, id, T0 + i * 30 * DAY)
        assertEquals(3, r.ring.size)
        var reg = add(r, "m4", T0 + 90 * DAY)
        val end = T0 + 104 * DAY
        reg = applied(RegistryMachine.recordResidualShadowEvidence(reg, "m4", goodEvidence(T0 + 90 * DAY), end)).registry
        reg = applied(RegistryMachine.promoteToReady(reg, "m4", end)).registry
        val out = applied(RegistryMachine.activateByUser(reg, "m4", fp("m4"), size("m4"), end))
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
        val m1 = out.registry.byId("m1")!!
        assertFalse(m1.inRing)
        assertEquals(ModelState.RETIRED, m1.state)
        assertEquals(DecisionCode.RING_EVICTED, m1.decisionCode)
        assertEquals(end, m1.artifactDeletedAtMs)
        assertEquals(setOf("m2", "m3", "m4"), out.registry.ring.map { it.modelId }.toSet())
        assertEquals(4, out.registry.models.size)
    }

    @Test
    fun active_model_is_never_evicted() {
        val active = ModelEntryBuilder.entry("a", ModelState.ACTIVE, activatedAtMs = 1, inRing = true)
        val retired = (2..4).map { ModelEntryBuilder.entry("r$it", ModelState.RETIRED, activatedAtMs = it.toLong() + 10, inRing = true) }
        val r = ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(active) + retired)
        val out = RegistryMachine.evictOutsideRing(r, T0)
        assertEquals(listOf("r2.aimi"), out.filesToDelete)
        assertTrue(out.registry.byId("a")!!.inRing)
        assertEquals(3, out.registry.ring.size)
    }

    // --- deactivate ---

    @Test
    fun user_deactivates_the_active_model() {
        val r = activate(aimi(), "m1", T0)
        val out = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 20 * DAY))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.RETIRED, m.state)
        assertEquals(DecisionCode.BASELINE_ONLY_MANUAL, m.decisionCode)
        assertTrue(m.inRing)
        assertNull(out.registry.active)
    }

    @Test
    fun automatic_deactivation_uses_the_audit_code() {
        val r = activate(aimi(), "m1", T0)
        val m = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 20 * DAY)).registry.byId("m1")!!
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, m.decisionCode)
        assertEquals(DecisionBy.VETO, m.decisionBy)
    }

    @Test
    fun deactivate_with_no_active_model_is_refused() {
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.deactivate(aimi(), DecisionBy.USER, T0)).reason)
    }

    // --- rollback ---

    @Test
    fun rollback_restores_the_latest_retired_model() {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        val now = T0 + 50 * DAY
        val out = applied(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), now))
        assertEquals("m1", out.registry.active!!.modelId)
        assertEquals(DecisionCode.ROLLBACK_MANUAL, out.registry.active!!.decisionCode)
        assertEquals(ModelState.RETIRED, out.registry.byId("m2")!!.state)
        assertEquals(1, out.registry.models.count { it.state == ModelState.ACTIVE })
    }

    @Test
    fun rollback_after_deactivation_turns_the_same_model_on_again() {
        var r = activate(aimi(), "m1", T0)
        r = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 20 * DAY)).registry
        val out = applied(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 21 * DAY))
        assertEquals("m1", out.registry.active!!.modelId)
    }

    @Test
    fun rollback_with_no_retired_model_is_refused() {
        val r = activate(aimi(), "m1", T0)
        assertEquals(RefusalReason.NO_ROLLBACK_TARGET, refused(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 20 * DAY)).reason)
    }

    @Test
    fun rollback_with_wrong_bytes_is_refused() {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        assertEquals(RefusalReason.INTEGRITY_MISMATCH, refused(RegistryMachine.rollbackByUser(r, fp("m2"), size("m1"), T0 + 50 * DAY)).reason)
    }

    @Test
    fun model_retired_by_a_veto_is_never_the_rollback_target() {
        var r = activate(aimi(), "m1", T0)
        r = activate(r, "m2", T0 + 30 * DAY)
        r = applied(RegistryMachine.deactivate(r, DecisionBy.VETO, T0 + 50 * DAY)).registry
        assertEquals("m1", RegistryMachine.rollbackTarget(r)!!.modelId)
        val out = applied(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 51 * DAY))
        assertEquals("m1", out.registry.active!!.modelId)
        // m2 stays retired: it is still never a target.
        assertEquals(DecisionCode.BASELINE_ONLY_AUDIT, out.registry.byId("m2")!!.decisionCode)
    }

    @Test
    fun model_retired_by_an_automatic_action_cannot_be_turned_on_again() {
        var r = activate(aimi(), "m1", T0)
        r = applied(RegistryMachine.deactivate(r, DecisionBy.AUTO, T0 + 20 * DAY)).registry
        assertNull(RegistryMachine.rollbackTarget(r))
        assertEquals(RefusalReason.NO_ROLLBACK_TARGET, refused(RegistryMachine.rollbackByUser(r, fp("m1"), size("m1"), T0 + 21 * DAY)).reason)
    }

    @Test
    fun evicted_model_is_not_a_rollback_target() {
        var r = aimi()
        for ((i, id) in listOf("m1", "m2", "m3", "m4").withIndex()) r = activate(r, id, T0 + i * 30 * DAY)
        assertEquals("m3", RegistryMachine.rollbackTarget(r)!!.modelId)
        r = applied(RegistryMachine.deactivate(r, DecisionBy.USER, T0 + 200 * DAY)).registry
        assertEquals("m4", RegistryMachine.rollbackTarget(r)!!.modelId)
        assertTrue(r.models.none { it.modelId == "m1" && it.inRing })
    }

    // --- reject, quarantine, purge ---

    @Test
    fun challenger_can_be_rejected_and_its_file_deleted() {
        val r = add(aimi(), "m1", T0)
        val out = applied(RegistryMachine.rejectChallenger(r, "m1", DecisionCode.REPLAY_PARITY_FAIL, DecisionBy.AUTO, T0 + DAY))
        assertEquals(ModelState.REJECTED, out.registry.byId("m1")!!.state)
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
    }

    @Test
    fun rejected_model_cannot_move_again() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.rejectChallenger(r, "m1", DecisionCode.REPLAY_PARITY_FAIL, DecisionBy.AUTO, T0)).registry
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.promoteToReady(r, "m1", T0 + 30 * DAY)).reason)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.activateByUser(r, "m1", fp("m1"), size("m1"), T0)).reason)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.quarantine(r, "m1", DecisionCode.QUARANTINE_HASH, T0)).reason)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.rejectChallenger(r, "m1", DecisionCode.GATE_RANGE, DecisionBy.AUTO, T0)).reason)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.purgeQuarantined(r, "m1", T0)).reason)
    }

    @Test
    fun quarantined_active_model_leaves_no_active_model_and_the_ring() {
        val r = activate(aimi(), "m1", T0)
        val out = applied(RegistryMachine.quarantine(r, "m1", DecisionCode.QUARANTINE_NONFINITE_PROD, T0 + 20 * DAY))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.QUARANTINED, m.state)
        assertFalse(m.inRing)
        assertNull(out.registry.active)
        assertTrue(out.filesToDelete.isEmpty())
    }

    @Test
    fun verify_artifact_quarantines_on_mismatch_and_keeps_on_match() {
        val r = add(aimi(), "m1", T0)
        val ok = applied(RegistryMachine.verifyArtifact(r, "m1", fp("m1"), size("m1"), T0))
        assertEquals(ModelState.SHADOW, ok.registry.byId("m1")!!.state)
        val bad = applied(RegistryMachine.verifyArtifact(r, "m1", fp("tampered"), size("m1"), T0))
        assertEquals(ModelState.QUARANTINED, bad.registry.byId("m1")!!.state)
        assertEquals(DecisionCode.QUARANTINE_HASH, bad.registry.byId("m1")!!.decisionCode)
    }

    @Test
    fun quarantined_model_is_purged_only_by_the_user_to_rejected() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.quarantine(r, "m1", DecisionCode.QUARANTINE_HASH, T0)).registry
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.promoteToReady(r, "m1", T0 + 30 * DAY)).reason)
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.activateByUser(r, "m1", fp("m1"), size("m1"), T0)).reason)
        val out = applied(RegistryMachine.purgeQuarantined(r, "m1", T0 + DAY))
        val m = out.registry.byId("m1")!!
        assertEquals(ModelState.REJECTED, m.state)
        assertEquals(DecisionCode.PURGED_MANUAL, m.decisionCode)
        assertEquals(DecisionBy.USER, m.decisionBy)
        assertEquals(listOf("m1.aimi"), out.filesToDelete)
    }

    @Test
    fun quarantined_challenger_does_not_block_a_new_challenger() {
        var r = add(aimi(), "m1", T0)
        r = applied(RegistryMachine.quarantine(r, "m1", DecisionCode.QUARANTINE_HASH, T0)).registry
        val out = applied(RegistryMachine.addChallenger(r, aimiChallenger("m2"), T0 + DAY))
        assertEquals("m2", out.registry.challenger?.modelId)
        assertEquals(ModelState.QUARANTINED, out.registry.byId("m1")!!.state)
    }

    // --- broken registry ---

    @Test
    fun broken_registry_refuses_every_transition() {
        val a = ModelEntryBuilder.entry("a", ModelState.ACTIVE, activatedAtMs = 1, inRing = true)
        val b = ModelEntryBuilder.entry("b", ModelState.ACTIVE, activatedAtMs = 2, inRing = true)
        val r = ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(a, b))
        assertTrue(r.problems().isNotEmpty())
        assertEquals(RefusalReason.REGISTRY_NOT_VALID, refused(RegistryMachine.addChallenger(r, aimiChallenger("m1"), T0)).reason)
        assertEquals(RefusalReason.REGISTRY_NOT_VALID, refused(RegistryMachine.deactivate(r, DecisionBy.USER, T0)).reason)
    }

    @Test
    fun hand_made_active_entry_breaks_the_rules() {
        val good = ModelEntryBuilder.validActive("a")
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(good)).problems().isEmpty())
        for (bad in listOf(
            good.copy(decisionBy = DecisionBy.AUTO),
            good.copy(decisionBy = DecisionBy.VETO),
            good.copy(decisionCode = DecisionCode.PROMOTED),
            good.copy(decisionCode = DecisionCode.CREATED),
            good.copy(readyAtMs = null),
            good.copy(residualEvidence = null),
        )) {
            val r = ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(bad))
            assertTrue(r.problems().isNotEmpty(), bad.toString())
            // Written to a file and read back, it gives no registry: no model is served.
            assertNull(ModelRegistryJson.decode(ModelRegistryJson.encode(r)), bad.toString())
        }
    }

    @Test
    fun retired_entry_in_the_ring_must_have_been_ready_and_active() {
        val retired = ModelEntryBuilder.validActive("r").copy(state = ModelState.RETIRED, decisionCode = DecisionCode.SUPERSEDED, retiredAtMs = 30)
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(retired)).problems().isEmpty())
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(retired.copy(readyAtMs = null))).problems().isNotEmpty())
        assertTrue(ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.RESIDUAL, listOf(retired.copy(activatedAtMs = null))).problems().isNotEmpty())
    }

    @Test
    fun unknown_host_has_no_registry() {
        assertNull(ModelRegistry.empty("AUTOISF"))
        assertNotNull(ModelRegistry.empty(HostModelKind.HOST_AIMI))
    }
}

/** Builds raw entries to test the rules directly. */
internal object ModelEntryBuilder {

    fun entry(id: String, state: ModelState, activatedAtMs: Long? = null, inRing: Boolean = false): ModelEntry {
        val bytes = RegistryFixtures.bytesOf(id)
        return ModelEntry(
            modelId = id,
            hostId = HostModelKind.HOST_AIMI,
            headMode = HeadMode.RESIDUAL,
            schemaId = "aimi-uam-v1",
            modelVersion = 1,
            formatVersion = 1,
            trainingRunId = "run-$id",
            datasetFingerprint = Sha256.fingerprint("corpus-$id".encodeToByteArray()),
            artifactFileName = "$id.aimi",
            artifactSha256 = Sha256.fingerprint(bytes),
            artifactSizeBytes = bytes.size.toLong(),
            blockMask = 0,
            stepsMissingPermille = 0,
            parentModelId = null,
            state = state,
            decisionCode = DecisionCode.CREATED,
            decisionBy = DecisionBy.AUTO,
            decisionDetail = null,
            createdAtMs = 0,
            shadowStartedAtMs = 0,
            readyAtMs = null,
            activatedAtMs = activatedAtMs,
            retiredAtMs = activatedAtMs,
            artifactDeletedAtMs = null,
            inRing = inRing,
            residualEvidence = null,
            liveVetoEvents = 0,
        )
    }

    /** An ACTIVE entry as [RegistryMachine.activateByUser] makes it: valid for [RegistryRules]. */
    fun validActive(id: String): ModelEntry = entry(id, ModelState.ACTIVE, activatedAtMs = 20, inRing = true).copy(
        decisionCode = DecisionCode.ACTIVATED_MANUAL,
        decisionBy = DecisionBy.USER,
        readyAtMs = 10,
        retiredAtMs = null,
        residualEvidence = RegistryFixtures.goodEvidence(0),
    )
}
