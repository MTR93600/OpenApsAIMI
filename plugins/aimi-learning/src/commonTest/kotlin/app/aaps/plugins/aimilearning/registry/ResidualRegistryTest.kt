// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.CorpusPresence
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.corpus.CorpusRow
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.DAY
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.T0
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.applied
import app.aaps.plugins.aimilearning.registry.RegistryFixtures.refused
import app.aaps.plugins.aimilearning.training.TrainingRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The RESIDUAL parts of the registry: the training reference, the residual shadow evidence, their
 * JSON form and the hold of a RESIDUAL challenger. Synthetic values only.
 */
class ResidualRegistryTest {

    private val reference = ResidualTrainingReference(medianLabelU = 0.01, meanLabelU = 0.02)

    private fun residualEvidence(from: Long, days: Int = 14, vetoEvents: Int = 0, modelMae: Double = 0.10) = ResidualShadowEvidence(
        fromMs = from,
        toMs = from + days * DAY,
        predictions = 4_000,
        modelMaeU = modelMae,
        constantMaeU = 0.20,
        modelRmseU = 0.12,
        constantRmseU = 0.25,
        hypo = HypoVetoSummary(hypoSetTicks = 10, vetoEvents = vetoEvents, maxExcessU = if (vetoEvents > 0) 0.05 else 0.01, worstTickMs = from + DAY),
        recordedAtMs = from + days * DAY,
    )

    private fun smbWithChallenger(id: String = "s1"): ModelRegistry =
        applied(RegistryMachine.addChallenger(RegistryFixtures.smb(), RegistryFixtures.residualChallenger(id).copy(trainingReference = reference), T0)).registry

    private fun row(label: Double, presence: Int = CorpusPresence.LABEL or CorpusPresence.BASELINE or CorpusPresence.REQUIRED_FEATURES, markers: Int = 0) =
        CorpusRow(
            timestampMs = T0,
            rowId = 1,
            features = List(20) { 0.0 },
            label = label,
            baseline = 0.2,
            presence = presence,
            regimeId = 0,
            markers = markers,
            baselineFormulaVersion = 1,
            provenance = CorpusProvenance.NATIVE,
        )

    // ---- reference --------------------------------------------------------------------------

    @Test
    fun reference_median_of_an_odd_count_is_the_middle_value() {
        val r = assertNotNull(ResidualTrainingReference.fromLabels(doubleArrayOf(0.3, -0.1, 0.0)))
        assertEquals(0.0, r.medianLabelU)
        assertEquals(0.2 / 3.0, r.meanLabelU, 1e-12)
    }

    @Test
    fun reference_median_of_an_even_count_is_the_mean_of_the_two_middle_values() {
        val r = assertNotNull(ResidualTrainingReference.fromLabels(doubleArrayOf(0.4, 0.1, -0.2, 0.3)))
        assertEquals(0.2, r.medianLabelU, 1e-12)
        assertEquals(0.15, r.meanLabelU, 1e-12)
    }

    @Test
    fun reference_reads_only_the_first_count_values_and_skips_values_that_are_not_finite() {
        val r = assertNotNull(ResidualTrainingReference.fromLabels(doubleArrayOf(0.1, Double.NaN, 0.3, 9.0), count = 3))
        assertEquals(0.2, r.medianLabelU, 1e-12)
        assertEquals(0.2, r.meanLabelU, 1e-12)
    }

    @Test
    fun reference_of_no_label_is_null() {
        assertNull(ResidualTrainingReference.fromLabels(DoubleArray(0)))
        assertNull(ResidualTrainingReference.fromLabels(doubleArrayOf(Double.NaN)))
    }

    @Test
    fun reference_counts_only_complete_unmarked_rows_without_an_outlier_label() {
        assertTrue(ResidualTrainingReference.countsRow(row(0.5)))
        assertTrue(ResidualTrainingReference.countsRow(row(-1.0)))
        assertFalse(ResidualTrainingReference.countsRow(row(1.01)))
        assertFalse(ResidualTrainingReference.countsRow(row(0.1, markers = CorpusMarker.SHADOW)))
        assertFalse(ResidualTrainingReference.countsRow(row(0.1, markers = CorpusMarker.ML_INFLUENCED)))
        assertFalse(ResidualTrainingReference.countsRow(row(0.1, presence = CorpusPresence.LABEL or CorpusPresence.BASELINE)))
    }

    // ---- registry machine -------------------------------------------------------------------

    @Test
    fun a_residual_challenger_keeps_its_training_reference() {
        assertEquals(reference, smbWithChallenger().byId("s1")?.trainingReference)
    }

    @Test
    fun an_aimi_challenger_takes_a_reference_and_a_reference_that_is_not_finite_is_refused() {
        // Spec 7 D7-18: an AIMI model is a RESIDUAL model and stores its training reference too.
        val aimi = RegistryFixtures.aimiChallenger("v1").copy(trainingReference = reference)
        assertEquals(reference, applied(RegistryMachine.addChallenger(RegistryFixtures.aimi(), aimi, T0)).registry.byId("v1")!!.trainingReference)
        val broken = RegistryFixtures.residualChallenger("s1").copy(trainingReference = ResidualTrainingReference(Double.NaN, 0.0))
        assertEquals(RefusalReason.BAD_INPUT, refused(RegistryMachine.addChallenger(RegistryFixtures.smb(), broken, T0)).reason)
    }

    @Test
    fun residual_evidence_is_stored_without_changing_the_state() {
        val r = smbWithChallenger()
        val evidence = residualEvidence(T0)
        val stored = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", evidence, T0 + 15 * DAY)).registry
        val entry = assertNotNull(stored.byId("s1"))
        assertEquals(ModelState.SHADOW, entry.state)
        assertEquals(evidence, entry.residualEvidence)
    }

    // ---- promotion and activation -----------------------------------------------------------

    private fun readyRegistry(): ModelRegistry {
        val stored = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", residualEvidence(T0), T0 + 15 * DAY)).registry
        return applied(RegistryMachine.promoteToReady(stored, "s1", T0 + 15 * DAY)).registry
    }

    @Test
    fun residual_evidence_that_passes_the_rule_makes_the_model_ready() {
        val entry = assertNotNull(readyRegistry().byId("s1"))
        assertEquals(ModelState.READY, entry.state)
        assertEquals(DecisionCode.PROMOTED, entry.decisionCode)
        assertEquals(DecisionBy.AUTO, entry.decisionBy)
        assertEquals(T0 + 15 * DAY, entry.readyAtMs)
    }

    @Test
    fun a_residual_model_without_residual_evidence_is_not_promoted() {
        val out = refused(RegistryMachine.promoteToReady(smbWithChallenger(), "s1", T0 + 15 * DAY))
        assertEquals(RefusalReason.PROMOTION_BLOCKED, out.reason)
        assertEquals(listOf(PromotionBlock.SHADOW_TOO_SHORT), out.promotionBlocks)
    }

    @Test
    fun a_residual_model_one_day_short_or_with_too_few_predictions_is_not_promoted() {
        val short = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", residualEvidence(T0, days = 13), T0 + 15 * DAY)).registry
        assertEquals(listOf(PromotionBlock.SHADOW_TOO_SHORT), refused(RegistryMachine.promoteToReady(short, "s1", T0 + 15 * DAY)).promotionBlocks)
        val few = residualEvidence(T0).copy(predictions = 3_999)
        val fewStored = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", few, T0 + 15 * DAY)).registry
        assertEquals(listOf(PromotionBlock.TOO_FEW_PREDICTIONS), refused(RegistryMachine.promoteToReady(fewStored, "s1", T0 + 15 * DAY)).promotionBlocks)
    }

    @Test
    fun a_residual_model_at_the_mae_ratio_limit_is_promoted_and_just_above_it_is_not() {
        // 0.19 / 0.20 = 0.95 passes; 0.191 / 0.20 = 0.955 does not.
        val atLimit = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", residualEvidence(T0, modelMae = 0.19), T0 + 15 * DAY)).registry
        applied(RegistryMachine.promoteToReady(atLimit, "s1", T0 + 15 * DAY))
        val above = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", residualEvidence(T0, modelMae = 0.191), T0 + 15 * DAY)).registry
        assertEquals(listOf(PromotionBlock.MAE_RATIO_TOO_HIGH), refused(RegistryMachine.promoteToReady(above, "s1", T0 + 15 * DAY)).promotionBlocks)
    }

    @Test
    fun a_residual_model_with_a_bad_rmse_ratio_is_not_promoted() {
        val bad = residualEvidence(T0).copy(modelRmseU = 0.25)
        val stored = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", bad, T0 + 15 * DAY)).registry
        assertEquals(listOf(PromotionBlock.RMSE_RATIO_TOO_HIGH), refused(RegistryMachine.promoteToReady(stored, "s1", T0 + 15 * DAY)).promotionBlocks)
    }

    @Test
    fun a_ready_residual_model_whose_new_evidence_fails_goes_back_to_shadow() {
        val worse = residualEvidence(T0, days = 15, modelMae = 0.20)
        val back = applied(RegistryMachine.recordResidualShadowEvidence(readyRegistry(), "s1", worse, T0 + 16 * DAY)).registry
        val entry = assertNotNull(back.byId("s1"))
        assertEquals(ModelState.SHADOW, entry.state)
        assertNull(entry.readyAtMs)
        assertEquals(T0, entry.shadowStartedAtMs)
    }

    @Test
    fun a_ready_residual_model_whose_new_evidence_still_passes_stays_ready() {
        val still = applied(RegistryMachine.recordResidualShadowEvidence(readyRegistry(), "s1", residualEvidence(T0, days = 15), T0 + 16 * DAY)).registry
        assertEquals(ModelState.READY, still.byId("s1")?.state)
    }

    @Test
    fun a_ready_residual_model_is_turned_on_only_by_the_user_with_matching_bytes() {
        val r = readyRegistry()
        val bytes = RegistryFixtures.bytesOf("s1")
        assertEquals(
            RefusalReason.INTEGRITY_MISMATCH,
            refused(RegistryMachine.activateByUser(r, "s1", Sha256.fingerprint("other".encodeToByteArray()), bytes.size.toLong(), T0 + 16 * DAY)).reason,
        )
        val on = applied(RegistryMachine.activateByUser(r, "s1", Sha256.fingerprint(bytes), bytes.size.toLong(), T0 + 16 * DAY)).registry
        val entry = assertNotNull(on.active)
        assertEquals("s1", entry.modelId)
        assertEquals(DecisionBy.USER, entry.decisionBy)
    }

    @Test
    fun a_ready_residual_model_whose_stored_evidence_no_longer_passes_is_not_turned_on() {
        val r = readyRegistry()
        val worse = residualEvidence(T0, modelMae = 0.20)
        val stale = r.copy(models = r.models.map { if (it.modelId == "s1") it.copy(residualEvidence = worse) else it })
        val bytes = RegistryFixtures.bytesOf("s1")
        val out = refused(RegistryMachine.activateByUser(stale, "s1", Sha256.fingerprint(bytes), bytes.size.toLong(), T0 + 16 * DAY))
        assertEquals(RefusalReason.PROMOTION_BLOCKED, out.reason)
        assertEquals(listOf(PromotionBlock.MAE_RATIO_TOO_HIGH), out.promotionBlocks)
    }

    @Test
    fun a_ready_residual_challenger_keeps_its_place_for_the_ready_grace() {
        val r = readyRegistry()
        assertTrue(TrainingRules.challengerKeepsItsPlace(r, T0 + 15 * DAY + TrainingRules.READY_GRACE_MS - 1))
        assertFalse(TrainingRules.challengerKeepsItsPlace(r, T0 + 15 * DAY + TrainingRules.READY_GRACE_MS))
    }

    @Test
    fun a_veto_event_in_the_residual_evidence_rejects_the_model_and_deletes_its_file() {
        val r = smbWithChallenger()
        val outcome = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, vetoEvents = 1), T0 + 15 * DAY))
        val entry = assertNotNull(outcome.registry.byId("s1"))
        assertEquals(ModelState.REJECTED, entry.state)
        assertEquals(DecisionCode.HYPO_VETO_LIVE, entry.decisionCode)
        assertEquals(1, entry.liveVetoEvents)
        assertEquals(listOf("s1.aimi"), outcome.filesToDelete)
    }

    @Test
    fun in_the_direct_trial_a_veto_event_is_counted_and_the_model_is_kept() {
        val r = smbWithChallenger()
        val outcome = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, vetoEvents = 2), T0 + 15 * DAY, keepUnderVeto = true))
        val entry = assertNotNull(outcome.registry.byId("s1"))
        assertNotEquals(ModelState.REJECTED, entry.state)
        assertEquals(2, entry.liveVetoEvents)
        assertTrue(outcome.filesToDelete.isEmpty())
    }

    @Test
    fun a_shadow_model_kept_under_veto_leaves_a_valid_registry_but_is_never_promoted() {
        // On 2026-12-15 a SHADOW model kept under veto made the whole registry unreadable.
        val r = smbWithChallenger()
        val kept = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, vetoEvents = 1), T0 + 15 * DAY, keepUnderVeto = true)).registry
        assertTrue(kept.problems().isEmpty(), kept.problems().joinToString())
        assertEquals(ModelState.SHADOW, assertNotNull(kept.byId("s1")).state)
        // Still usable: new evidence is accepted, but the normal promotion is refused.
        applied(RegistryMachine.recordResidualShadowEvidence(kept, "s1", residualEvidence(T0, days = 16, vetoEvents = 1), T0 + 16 * DAY, keepUnderVeto = true))
        assertEquals(RefusalReason.WRONG_STATE, refused(RegistryMachine.promoteToReady(kept, "s1", T0 + 16 * DAY)).reason)
    }

    @Test
    fun a_ready_model_with_a_veto_count_is_still_an_invalid_registry() {
        val ready = readyRegistry()
        val id = ready.models.first { it.state == ModelState.READY }.modelId
        val bad = ready.copy(models = ready.models.map { if (it.modelId == id) it.copy(liveVetoEvents = 1) else it })
        assertTrue(bad.problems().any { "live hypo veto" in it })
    }

    @Test
    fun residual_evidence_is_refused_with_a_wrong_start_or_an_older_end() {
        val r = smbWithChallenger()
        assertEquals(RefusalReason.BAD_EVIDENCE, refused(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0 + 1), T0 + 15 * DAY)).reason)
        val stored = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, days = 10), T0 + 15 * DAY)).registry
        assertEquals(RefusalReason.BAD_EVIDENCE, refused(RegistryMachine.recordResidualShadowEvidence(stored, "s1", residualEvidence(T0, days = 9), T0 + 15 * DAY)).reason)
    }

    // ---- JSON -------------------------------------------------------------------------------

    @Test
    fun reference_and_residual_evidence_survive_the_json_round_trip() {
        val r = applied(RegistryMachine.recordResidualShadowEvidence(smbWithChallenger(), "s1", residualEvidence(T0), T0 + 15 * DAY)).registry
        val back = assertNotNull(ModelRegistryJson.decode(ModelRegistryJson.encode(r)))
        assertEquals(r, back)
    }

    @Test
    fun a_registry_file_without_the_residual_fields_is_still_read() {
        val r = RegistryFixtures.add(RegistryFixtures.aimi(), "v1", T0)
        val text = ModelRegistryJson.encode(r)
        assertFalse(text.contains("trainingReference"))
        assertFalse(text.contains("residualEvidence"))
        assertEquals(r, ModelRegistryJson.decode(text))
    }

    @Test
    fun a_residual_field_of_the_wrong_type_makes_the_file_not_readable() {
        val text = ModelRegistryJson.encode(smbWithChallenger())
        val broken = text.replace("\"trainingReference\": {", "\"trainingReference\": 3, \"unused\": {")
        assertTrue(broken != text)
        assertNull(ModelRegistryJson.decode(broken))
    }

    // ---- training hold ----------------------------------------------------------------------

    @Test
    fun a_residual_challenger_makes_room_when_its_evidence_is_not_better_than_the_constants() {
        val r = smbWithChallenger()
        val now = T0 + 15 * DAY
        val notBetter = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, modelMae = 0.20), now)).registry
        assertFalse(TrainingRules.challengerKeepsItsPlace(notBetter, now))
        val tooShort = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", residualEvidence(T0, days = 10), now)).registry
        assertTrue(TrainingRules.challengerKeepsItsPlace(tooShort, now))
    }
}
