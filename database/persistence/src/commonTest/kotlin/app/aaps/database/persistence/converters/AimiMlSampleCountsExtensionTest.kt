// Plugin ML AIMI - MTRDIAB
package app.aaps.database.persistence.converters

import app.aaps.core.interfaces.aps.ml.MlContextCounts
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCounts
import app.aaps.database.daos.AimiMlContextCounts
import app.aaps.database.daos.AimiMlSampleCounts
import app.aaps.database.entities.AimiMlSample
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The counters that MlSampleStoreImpl hands to the status screen. */
class AimiMlSampleCountsExtensionTest {

    @Test
    fun every_counter_reaches_the_interface() {
        val row = AimiMlSampleCounts(
            samples = 300, usableSamples = 200, usableDosedSamples = 40, usableDosedOutsideMealSamples = 12,
            collectionDays = 3, firstSampleMs = 1_000L, lastSampleMs = 9_000L
        )

        assertEquals(
            MlSampleCounts(
                samples = 300, usableSamples = 200, usableDosedSamples = 40, usableDosedOutsideMealSamples = 12,
                collectionDays = 3, firstSampleMs = 1_000L, lastSampleMs = 9_000L
            ),
            row.fromDb()
        )
    }

    @Test
    fun no_sample_gives_null_times() {
        val counts = AimiMlSampleCounts(0, 0, 0, 0, 0, null, null).fromDb()

        assertEquals(0, counts.samples)
        assertNull(counts.firstSampleMs)
        assertNull(counts.lastSampleMs)
    }

    @Test
    fun every_stored_context_name_is_mapped() {
        val rows = AimiMlSample.ContextCode.entries.mapIndexed { i, code -> AimiMlContextCounts(code.name, i + 10, i + 5, i) }

        val mapped = rows.fromDb()

        assertEquals(MlSample.ContextCode.entries, mapped.map { it.context })
        assertEquals(MlContextCounts(MlSample.ContextCode.POST_HYPO, 10, 5, 0), mapped.first())
    }

    @Test
    fun an_unknown_context_name_is_left_out() {
        val rows = listOf(AimiMlContextCounts("SOMETHING_ELSE", 4, 4, 4), AimiMlContextCounts("NIGHT", 2, 1, 0))

        assertEquals(listOf(MlContextCounts(MlSample.ContextCode.NIGHT, 2, 1, 0)), rows.fromDb())
    }
}
