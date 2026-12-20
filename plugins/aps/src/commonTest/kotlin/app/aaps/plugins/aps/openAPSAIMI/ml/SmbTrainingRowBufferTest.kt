package app.aaps.plugins.aps.openAPSAIMI.ml

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Specification locks for the enriched `oapsaimiML2_records.csv` corpus.
 *
 * These are locks on new code, not a red-before / green-after proof. They freeze three promises:
 *  - adding columns at the end of the header does not change what the existing parser reads;
 *  - an unknown origin field stays empty and is never read as zero;
 *  - an outcome that arrives outside the acceptance window is not written into the row.
 *
 * Matching tests from `origin/dev_OAPSAIMI` @ `7f8aa0109c` + `db21308e6c` (file on tip `c5db5a0333`,
 * blob SHA `c81be0e456`). Study source set: [SmbTrainingRowBuffer] is commonMain and has no File I/O,
 * so the tests live in `commonTest` (`kotlin.test`) — same layout as [DynIsfCacheTest] /
 * [ObservedSensitivityMeterTest], not `androidHostTest`. Assertions are the same locks as the
 * Truth/JUnit reference corpus.
 */
class SmbTrainingRowBufferTest {

    /** The header as it was before the origin and outcome columns were added. */
    private val legacyHeaders: List<String> = buildList {
        add("dateStr")
        addAll(SmbRefinementFeatureSchema.csvFeatureNames)
        addAll(SmbRefinementFeatureSchema.familyAuditFeatureNames)
        addAll(SmbRefinementFeatureSchema.optionalTrainingAuditFeatureNames)
        add("predictedSMB")
        add("smbGiven")
        add("dynamicPeak")
        add("adjustedDia")
    }

    /** The header written today: the same columns, then the six new ones. */
    private val enrichedHeaders: List<String> = legacyHeaders + SmbTrainingRowBuffer.ADDED_COLUMN_NAMES

    /** One plausible row for [legacyHeaders]: numbers everywhere, empty conflict flags. */
    private val legacyCols: List<String> = legacyHeaders.map { name ->
        when (name) {
            "dateStr"                             -> "05/09/2026 12:30"
            "decisionConflictFlags"               -> ""
            "eventMemoryCorrectionFragilityScore" -> "0.10"
            "eventMemoryPostHyperExhaustionScore" -> "0.20"
            "causalLearningQuality"               -> "0.90"
            "causalProtectiveConfidence"          -> "0.30"
            "smbGiven"                            -> "0.45"
            else                                  -> "1.25"
        }
    }

    /**
     * The row as the buffer now takes it: two halves with the label's place between them.
     *
     * The label is no longer part of what the tick builds. It is stamped at the end of the tick,
     * because the dose is only final after capping.
     */
    private val labelIndex: Int = legacyHeaders.indexOf("smbGiven")
    private val legacyHead: String = legacyCols.take(labelIndex).joinToString(",")
    private val legacyTail: String = legacyCols.drop(labelIndex + 1).joinToString(",")

    @Test
    fun `the enriched CSV stays readable by the existing parser`() {
        val enrichedCols = legacyCols + listOf("0.0000", "0.3000", "AUTODRIVE_FLOOR", "GlobalAIMI", "142.0", "1.5000")

        val legacyFeatures = assertNotNull(SmbRefinementFeatureSchema.parseTrainingFeatures(legacyHeaders, legacyCols))
        val enrichedFeatures = assertNotNull(SmbRefinementFeatureSchema.parseTrainingFeatures(enrichedHeaders, enrichedCols))
        assertEquals(legacyFeatures.toList(), enrichedFeatures.toList())

        assertEquals(
            SmbRefinementFeatureSchema.shouldUseCsvRowForTraining(legacyHeaders, legacyCols, legacyFeatures),
            SmbRefinementFeatureSchema.shouldUseCsvRowForTraining(enrichedHeaders, enrichedCols, enrichedFeatures),
        )

        // The label is read by name, so it must still be the same cell in both shapes.
        assertEquals(
            legacyCols[legacyHeaders.indexOf("smbGiven")],
            enrichedCols[enrichedHeaders.indexOf("smbGiven")],
        )
    }

    @Test
    fun `an empty origin column is not read as zero`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 1_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        // No stampOrigin call: the tick never reached the export point.
        val written = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
        assertEquals(1, written.size)

        val cols = written.first().split(",")
        assertEquals(enrichedHeaders.size, cols.size)
        SmbTrainingRowBuffer.ADDED_COLUMN_NAMES.forEach { name ->
            val value = cols[enrichedHeaders.indexOf(name)]
            assertEquals("", value)
            assertNotEquals("0", value)
            assertNull(value.toDoubleOrNull())
        }
    }

    @Test
    fun `a stamped origin keeps the model output and the floor apart`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 2_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 0.0,
            smbFloorU = 0.35,
            bindingStage = "AUTODRIVE_FLOOR",
            originOwner = "GlobalAIMI",
            smbMpcRequestedU = null,
        )

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals(0.0, cols[enrichedHeaders.indexOf("smbModelU")].toDouble(), 1e-9)
        assertEquals(0.35, cols[enrichedHeaders.indexOf("smbFloorU")].toDouble(), 1e-9)
        assertEquals("AUTODRIVE_FLOOR", cols[enrichedHeaders.indexOf("smbBindingStage")])
        assertEquals("GlobalAIMI", cols[enrichedHeaders.indexOf("smbOriginOwner")])
    }

    /**
     * The origin arrives before the row on a tick that decided no dose.
     *
     * The row is queued from two places: early by the SMB executor, and only when it runs, or late
     * by the catch-up in `stageAndFlushSmbTrainingRow`, which runs **after** the point that knows
     * the origin. The stamp used to find nothing there and return in silence, and that silence fell
     * exactly on the ticks that decided no dose - where glucose is high and the model is quiet. On
     * one phone, 657 of the 1618 corpus rows above 180 mg/dL carried no origin at all.
     */
    @Test
    fun `an origin stamped before the row is applied when the row arrives`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 9_000_000L
        // The export point knows the origin first: this tick queued no row yet.
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 0.0,
            smbFloorU = 0.0,
            bindingStage = "SAFETY_PRECAUTIONS_PKPD",
            originOwner = "AutodriveV3",
            smbMpcRequestedU = 0.34,
        )
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals(0.34, cols[enrichedHeaders.indexOf("smbMpcRequestedU")].toDouble(), 1e-9)
        assertEquals("AutodriveV3", cols[enrichedHeaders.indexOf("smbOriginOwner")])
        assertEquals("SAFETY_PRECAUTIONS_PKPD", cols[enrichedHeaders.indexOf("smbBindingStage")])
    }

    /** A held origin belongs to its own tick and must never land on the next one. */
    @Test
    fun `a held origin is not applied to another tick`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 10_000_000L
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 1.0,
            smbFloorU = 0.0,
            bindingStage = "STAGE_OF_T0",
            originOwner = "OWNER_OF_T0",
            smbMpcRequestedU = 1.0,
        )
        // The row of t0 never came; the next tick queues its own.
        val t1 = t0 + 300_000L
        buffer.enqueue(timestampMs = t1, valuesHead = legacyHead, valuesTail = legacyTail)

        val cols = buffer.drainWritableRows(t1 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertNotEquals("OWNER_OF_T0", cols[enrichedHeaders.indexOf("smbOriginOwner")])
        assertTrue(cols[enrichedHeaders.indexOf("smbBindingStage")].isEmpty())
    }

    @Test
    fun `the pre-barrier request is kept apart from the post-barrier model output`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 8_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        // The solver asked for 1.5 U and the barrier allowed nothing.
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 0.0,
            smbFloorU = null,
            bindingStage = null,
            originOwner = "AutodriveV3",
            smbMpcRequestedU = 1.5,
        )

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals(1.5, cols[enrichedHeaders.indexOf("smbMpcRequestedU")].toDouble(), 1e-9)
        assertEquals(0.0, cols[enrichedHeaders.indexOf("smbModelU")].toDouble(), 1e-9)
    }

    @Test
    fun `an unknown pre-barrier request stays empty and is never read as zero`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 9_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        // A tick that did not engage Autodrive: the model output is known, the request is not.
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 0.0,
            smbFloorU = null,
            bindingStage = null,
            originOwner = "GlobalAIMI",
            smbMpcRequestedU = null,
        )

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        val cell = cols[enrichedHeaders.indexOf("smbMpcRequestedU")]
        assertEquals("", cell)
        assertNotEquals("0", cell)
        assertNull(cell.toDoubleOrNull())
        // The model output of the same row is a real zero, so the two cannot be confused.
        assertEquals(0.0, cols[enrichedHeaders.indexOf("smbModelU")].toDouble(), 1e-9)
    }

    @Test
    fun `the stamped label lands in the smbGiven column and keeps every other column in place`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 11_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        buffer.stampDeliveredUnits(tickKey = t0, deliveredUnits = 0.45)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals(enrichedHeaders.size, cols.size)
        assertEquals(0.45, cols[enrichedHeaders.indexOf("smbGiven")].toDouble(), 1e-9)
        // The neighbours on both sides must be untouched, or the label was spliced at the wrong place.
        assertEquals(legacyCols[legacyHeaders.indexOf("predictedSMB")], cols[enrichedHeaders.indexOf("predictedSMB")])
        assertEquals(legacyCols[legacyHeaders.indexOf("dynamicPeak")], cols[enrichedHeaders.indexOf("dynamicPeak")])
        assertEquals(legacyCols[legacyHeaders.indexOf("adjustedDia")], cols[enrichedHeaders.indexOf("adjustedDia")])
    }

    @Test
    fun `a tick that gave nothing is labelled zero and not left empty`() {
        // An empty cell says "the dose of this tick is unknown" and the trainer drops the row. A tick
        // that ran and chose to give nothing must say so, because "here nothing was needed" is half
        // of what the model has to learn.
        val buffer = SmbTrainingRowBuffer()
        val t0 = 14_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        buffer.stampDeliveredUnits(tickKey = t0, deliveredUnits = 0.0)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        val cell = cols[enrichedHeaders.indexOf("smbGiven")]
        assertTrue(cell.isNotEmpty())
        assertEquals(0.0, cell.toDouble(), 1e-9)
    }

    @Test
    fun `an unlabelled row is written with an empty label and never a zero`() {
        // A zero would teach the model that this tick gave nothing, which is the lie that censored
        // the old corpus. An empty cell is dropped by the trainer instead.
        val buffer = SmbTrainingRowBuffer()
        val t0 = 12_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        val cell = cols[enrichedHeaders.indexOf("smbGiven")]
        assertEquals("", cell)
        assertNotEquals("0", cell)
        assertNull(cell.toDoubleOrNull())
    }

    @Test
    fun `a tick that queued no row never labels the row of another tick`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 13_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        // A later tick delivered 3 U but staged no row of its own. That dose belongs to no row here.
        buffer.stampDeliveredUnits(tickKey = t0 + 300_000, deliveredUnits = 3.0)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals("", cols[enrichedHeaders.indexOf("smbGiven")])
    }

    @Test
    fun `the new column is added last so existing column indexes do not move`() {
        // The newest column is last, whatever it is: the rule is the position, not the name.
        assertEquals("smbRefusedBy", SmbTrainingRowBuffer.ADDED_COLUMN_NAMES.last())
        assertEquals(legacyHeaders.size, enrichedHeaders.indexOf("smbModelU"))
        assertEquals(legacyHeaders.size + 4, enrichedHeaders.indexOf("bgRealisedAfter"))
        // What the chain refused, appended after the request, so no earlier index moves.
        assertEquals(legacyHeaders.size + 5, enrichedHeaders.indexOf("smbMpcRequestedU"))
        assertEquals(legacyHeaders.size + 6, enrichedHeaders.indexOf("smbRefusedU"))
        assertEquals(legacyHeaders.size + 7, enrichedHeaders.indexOf("smbRefusedBy"))
    }

    @Test
    fun `an outcome outside the acceptance window is not written`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 3_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        // Too early, then too late: neither reading may be used as the outcome of this row.
        buffer.fillRealisedOutcomes(nowMs = t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MIN_MS - 1, observedBg = 111.0)
        buffer.fillRealisedOutcomes(nowMs = t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1, observedBg = 222.0)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")
        assertEquals("", cols[enrichedHeaders.indexOf("bgRealisedAfter")])
    }

    @Test
    fun `an outcome inside the acceptance window is written`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 4_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        buffer.fillRealisedOutcomes(nowMs = t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MS, observedBg = 142.0)
        // A later reading must not overwrite the one already accepted.
        buffer.fillRealisedOutcomes(nowMs = t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS, observedBg = 199.0)

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")
        assertEquals(142.0, cols[enrichedHeaders.indexOf("bgRealisedAfter")].toDouble(), 1e-9)
    }

    @Test
    fun `a row still inside its window is not written yet`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 5_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)

        assertTrue(buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MS).isEmpty())
        assertEquals(1, buffer.pendingCount())
    }

    @Test
    fun `each tick stamps its own row`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 6_000_000L
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        buffer.stampOrigin(
            tickKey = t0,
            smbModelU = 0.10,
            smbFloorU = null,
            bindingStage = "SMB_EXECUTOR",
            originOwner = "A",
            smbMpcRequestedU = null,
        )
        buffer.enqueue(timestampMs = t0 + 300_000, valuesHead = legacyHead, valuesTail = legacyTail)
        buffer.stampOrigin(
            tickKey = t0 + 300_000,
            smbModelU = 0.20,
            smbFloorU = null,
            bindingStage = "PKPD_GUARD",
            originOwner = "B",
            smbMpcRequestedU = null,
        )

        val rows = buffer.drainWritableRows(t0 + 300_000 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
        assertEquals(2, rows.size)
        assertEquals("A", rows[0].split(",")[enrichedHeaders.indexOf("smbOriginOwner")])
        assertEquals("B", rows[1].split(",")[enrichedHeaders.indexOf("smbOriginOwner")])
    }

    @Test
    fun `a tick that queued no row never stamps the row of another tick`() {
        val buffer = SmbTrainingRowBuffer()
        val t0 = 7_000_000L
        // The tick at t0 queues a row but leaves before the export point, so it stays unstamped.
        buffer.enqueue(timestampMs = t0, valuesHead = legacyHead, valuesTail = legacyTail)
        // The next tick queues nothing yet reaches the export point.
        buffer.stampOrigin(
            tickKey = t0 + 300_000,
            smbModelU = 9.99,
            smbFloorU = 9.99,
            bindingStage = "OTHER",
            originOwner = "OTHER_TICK",
            smbMpcRequestedU = 9.99,
        )

        val cols = buffer.drainWritableRows(t0 + SmbTrainingRowBuffer.OUTCOME_HORIZON_MAX_MS + 1)
            .single()
            .split(",")

        assertEquals("", cols[enrichedHeaders.indexOf("smbOriginOwner")])
        assertEquals("", cols[enrichedHeaders.indexOf("smbModelU")])
    }

    // -- A row with a time in the future must not hold the queue ---------------------------------

    private val minute = 60_000L
    private val t0 = 1_800_000_000_000L

    private fun bufferWith(vararg timestamps: Long) = SmbTrainingRowBuffer().apply {
        timestamps.forEachIndexed { i, ts -> enqueue(timestampMs = ts, valuesHead = "row$i", valuesTail = "tail") }
    }

    @Test
    fun `a row from the future at the head no longer holds the rows behind it`() {
        // The clock went back one hour after the first row was queued.
        val buffer = bufferWith(t0 + 60 * minute, t0, t0 + 4 * minute)

        val written = buffer.drainWritableRows(nowMs = t0 + 50 * minute)

        assertEquals(listOf("row0", "row1", "row2"), written.map { it.substringBefore(',') })
        assertEquals(0, buffer.pendingCount())
    }

    @Test
    fun `a row from the future leaves at once with an empty outcome`() {
        val buffer = bufferWith(t0 + 60 * minute)
        buffer.fillRealisedOutcomes(nowMs = t0, observedBg = 120.0)

        val written = buffer.drainWritableRows(nowMs = t0)

        assertEquals(1, written.size)
        // The outcome column is the fifth of the six added at the end, and it stays empty.
        assertEquals("", written.single().split(",").takeLast(6)[4])
    }

    @Test
    fun `rows still in their window stay and older rows behind them leave`() {
        // Out of order: a recent row first, then an old one.
        val buffer = bufferWith(t0 + 40 * minute, t0)

        val written = buffer.drainWritableRows(nowMs = t0 + 50 * minute)

        assertEquals(listOf("row1"), written.map { it.substringBefore(',') })
        assertEquals(1, buffer.pendingCount())
    }

    @Test
    fun `a row a little ahead of now is normal jitter and waits`() {
        val buffer = bufferWith(t0 + 2 * minute)

        assertTrue(buffer.drainWritableRows(nowMs = t0).isEmpty())
        assertEquals(1, buffer.pendingCount())
    }
}
