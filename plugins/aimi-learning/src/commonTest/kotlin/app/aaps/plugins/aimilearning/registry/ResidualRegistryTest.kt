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
    fun a_value_challenger_with_a_reference_or_a_reference_that_is_not_finite_is_refused() {
        val value = RegistryFixtures.valueChallenger("v1").copy(trainingReference = reference)
        assertEquals(RefusalReason.BAD_INPUT, refused(RegistryMachine.addChallenger(RegistryFixtures.aimi(), value, T0)).reason)
        val broken = RegistryFixtures.residualChallenger("s1").copy(trainingReference = ResidualTrainingReference(Double.NaN, 0.0))
        assertEquals(RefusalReason.BAD_INPUT, refused(RegistryMachine.addChallenger(RegistryFixtures.smb(), broken, T0)).reason)
    }

    @Test
    fun residual_evidence_is_stored_and_never_makes_the_model_ready() {
        val r = smbWithChallenger()
        val evidence = residualEvidence(T0)
        val stored = applied(RegistryMachine.recordResidualShadowEvidence(r, "s1", evidence, T0 + 15 * DAY)).registry
        val entry = assertNotNull(stored.byId("s1"))
        assertEquals(ModelState.SHADOW, entry.state)
        assertEquals(evidence, entry.residualEvidence)
        assertNull(entry.shadowEvidence)
        // The evidence passes the residual rule, and still the registry refuses to promote.
        assertTrue(ResidualPromotionRule.blocks(evidence, null, T0 + 15 * DAY).isEmpty())
        assertEquals(RefusalReason.PROMOTION_RULE_NOT_BUILT, refused(RegistryMachine.promoteToReady(stored, "s1", T0 + 15 * DAY)).reason)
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
    fun residual_evidence_is_refused_on_a_value_host_or_with_a_wrong_start_or_an_older_end() {
        val aimi = RegistryFixtures.add(RegistryFixtures.aimi(), "v1", T0)
        assertEquals(RefusalReason.WRONG_KIND, refused(RegistryMachine.recordResidualShadowEvidence(aimi, "v1", residualEvidence(T0), T0 + 15 * DAY)).reason)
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
