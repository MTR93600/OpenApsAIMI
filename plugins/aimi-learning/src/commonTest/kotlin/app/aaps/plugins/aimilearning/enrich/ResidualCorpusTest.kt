// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.enrich

import app.aaps.plugins.aimilearning.enrich.EnrichFixtures.facts
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ResidualCorpusTest {

    private fun inCorpus(f: SampleFacts = facts(), label: Double? = f.labelSmbU, flags: Int = 0) = ResidualCorpus.contains(f, label, flags)

    @Test
    fun a_complete_clean_sample_is_in_the_corpus() {
        assertTrue(inCorpus())
    }

    @Test
    fun a_label_of_zero_is_a_real_label() {
        assertTrue(inCorpus(facts(labelSmbU = 0.0)))
    }

    @Test
    fun any_exclusion_bit_keeps_the_sample_out() {
        assertFalse(inCorpus(flags = ExclusionFlags.F6_SMB_SHADOW))
        assertFalse(inCorpus(flags = ExclusionFlags.F11_LABEL_WINDOW_DISTURBED))
    }

    @Test
    fun every_required_value_must_be_known() {
        assertFalse(inCorpus(label = null))
        assertFalse(inCorpus(facts(baselineSmbU = null)))
        assertFalse(inCorpus(facts(outcomeBg30Mgdl = null)))
        assertFalse(inCorpus(facts(iobU = null)))
        assertFalse(inCorpus(facts(cobG = null)))
        assertFalse(inCorpus(facts(deltaMgdl5m = null)))
        assertFalse(inCorpus(facts(shortAvgDeltaMgdl5m = null)))
        assertFalse(inCorpus(facts(longAvgDeltaMgdl5m = null)))
        assertFalse(inCorpus(facts(predBg30Mgdl = null)))
    }

    @Test
    fun the_sensitivity_must_be_above_zero() {
        assertFalse(inCorpus(facts(sensUsedMgdlPerU = null)))
        assertFalse(inCorpus(facts(sensUsedMgdlPerU = 0.0)))
        assertFalse(inCorpus(facts(sensUsedMgdlPerU = -10.0)))
    }

    @Test
    fun the_degraded_bootstrap_mode_never_enters() {
        assertFalse(inCorpus(facts(fromTreatmentsOnly = true)))
    }

    @Test
    fun a_value_row_never_enters_the_residual_corpus() {
        // Spec 7: the baseline of a VALUE row is the UAM model output. The VALUE corpus is lot L8's job.
        assertFalse(inCorpus(facts(valueHead = true)))
    }
}
