// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.ml.residual.ResidualFixtures.DAY
import app.aaps.plugins.ml.residual.ResidualFixtures.HOST
import app.aaps.plugins.ml.residual.ResidualFixtures.MINUTE
import app.aaps.plugins.ml.residual.ResidualFixtures.T0
import app.aaps.plugins.ml.training.firstNativeMs
import app.aaps.plugins.ml.training.isImportedTwin
import app.aaps.plugins.ml.training.isPending
import app.aaps.plugins.ml.training.readResidualCorpus
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A tick stored twice (live row and imported row) counts once in the RESIDUAL corpus. Synthetic data only. */
class ResidualCorpusDedupeTest {

    private fun native(rowId: Long, at: Long, labelMgdl: Double = 5.0) = MlSampleRow(rowId, ResidualFixtures.smbSample(at, labelMgdl))

    private fun imported(rowId: Long, at: Long, labelMgdl: Double = 5.0) =
        MlSampleRow(rowId, ResidualFixtures.smbSample(at, labelMgdl).copy(provenance = MlSample.Provenance.RECONSTRUCTED_BDD))

    @Test
    fun imported_rows_at_or_after_the_first_native_row_are_left_out() = runTest {
        val firstNative = T0 - 50 * MINUTE
        // Labels in mg/dL, divided by ISF 50: imported before the live start 0.4 U, every other row 0.1 U.
        val rows = listOf(
            imported(1, T0 - 60 * MINUTE, labelMgdl = 20.0),
            imported(2, T0 - 55 * MINUTE, labelMgdl = 20.0),
            // The import ran after the live capture started: rows 3 and 5 are the same ticks as rows 10 and 11.
            imported(3, firstNative),
            imported(4, T0 - 47 * MINUTE),
            imported(5, T0 - 45 * MINUTE),
            native(10, firstNative),
            native(11, T0 - 45 * MINUTE),
            native(12, T0 - 40 * MINUTE),
        )
        val corpus = readResidualCorpus(PagingSamples(rows), NoRegimeEvents(), HOST, T0 - DAY, T0, pageRows = 2)

        // 2 imported rows before the first live row + 3 live rows.
        assertEquals(5, corpus.labelledRows)
        val reference = assertNotNull(corpus.residualReference)
        // Labels 0.4 0.4 0.1 0.1 0.1: an imported twin left in would add another 0.1 and change the mean.
        assertEquals(1.1 / 5.0, reference.meanLabelU, 1e-9)
    }

    @Test
    fun a_pending_row_is_left_out_even_with_an_outcome_and_no_exclusion() = runTest {
        // The pending row looks complete (outcome set, flags 0): only resolvedAtMs says it is not.
        val pending = MlSampleRow(3, ResidualFixtures.smbSample(T0 - 40 * MINUTE, 5.0).copy(resolvedAtMs = null))
        val rows = listOf(native(1, T0 - 50 * MINUTE), native(2, T0 - 45 * MINUTE), pending)
        val corpus = readResidualCorpus(PagingSamples(rows), NoRegimeEvents(), HOST, T0 - DAY, T0, pageRows = 2)

        assertEquals(2, corpus.labelledRows)
        assertTrue(pending.isPending())
        assertFalse(rows[0].isPending())
    }

    @Test
    fun a_pending_native_row_starts_the_cut_of_imported_twins() = runTest {
        // The first live tick is still pending: from it on, the phone records live.
        val pending = MlSampleRow(10, ResidualFixtures.smbSample(T0 - 50 * MINUTE, 5.0).copy(resolvedAtMs = null))
        val rows = listOf(imported(1, T0 - 55 * MINUTE), imported(2, T0 - 50 * MINUTE), pending, native(11, T0 - 45 * MINUTE))
        val corpus = readResidualCorpus(PagingSamples(rows), NoRegimeEvents(), HOST, T0 - DAY, T0, pageRows = 2)

        // Imported row 1 and native row 11. Imported row 2 is the twin of the pending row.
        assertEquals(2, corpus.labelledRows)
    }

    @Test
    fun without_a_native_row_every_imported_row_is_kept() = runTest {
        val rows = List(4) { imported(it + 1L, T0 - (60 - it * 5) * MINUTE) }
        val corpus = readResidualCorpus(PagingSamples(rows), NoRegimeEvents(), HOST, T0 - DAY, T0, pageRows = 3)
        assertEquals(4, corpus.labelledRows)
    }

    @Test
    fun a_native_row_of_the_other_host_does_not_start_the_cut() {
        val regimeRows = listOf(
            MlSampleRegimeRow(1, T0 - 30 * MINUTE, "AIMI", 1, MlSample.Provenance.NATIVE),
            MlSampleRegimeRow(2, T0 - 20 * MINUTE, HOST, 1, MlSample.Provenance.RECONSTRUCTED_BDD),
            MlSampleRegimeRow(3, T0 - 10 * MINUTE, HOST, 1, MlSample.Provenance.NATIVE),
        )
        assertEquals(T0 - 10 * MINUTE, firstNativeMs(regimeRows, HOST))
        assertNull(firstNativeMs(regimeRows.take(2), HOST))
    }

    @Test
    fun only_imported_rows_from_the_first_native_time_are_twins() {
        val start = T0 - 10 * MINUTE
        assertTrue(imported(1, start).isImportedTwin(start))
        assertTrue(imported(2, start + MINUTE).isImportedTwin(start))
        assertFalse(imported(3, start - MINUTE).isImportedTwin(start))
        assertFalse(native(4, start + MINUTE).isImportedTwin(start))
        assertFalse(imported(5, start).isImportedTwin(null))
    }
}
