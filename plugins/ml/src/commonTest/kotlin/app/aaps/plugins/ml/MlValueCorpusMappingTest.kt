// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.corpus.value.SamplePhase
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusExclusion
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusSample
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeProfile
import app.aaps.plugins.aimilearning.regime.ScheduleBlock
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stored sample to VALUE corpus mapping, on SYNTHETIC values only. */
class MlValueCorpusMappingTest {

    private fun stored(
        timestamp: Long = 1_700_000_000_000L,
        hostId: String? = "AIMI",
        schemaVersion: Int = 1,
        phase: MlSample.Phase = MlSample.Phase.BASELINE,
        decisionOrigin: MlSample.DecisionOrigin = MlSample.DecisionOrigin.BASELINE,
        activeModelId: String? = null,
    ) = MlSample(
        timestamp = timestamp,
        utcOffset = 0L,
        hostId = hostId,
        schemaVersion = schemaVersion,
        provenance = MlSample.Provenance.NATIVE,
        phase = phase,
        decisionOrigin = decisionOrigin,
        createdAtMs = 1_700_000_000_000L,
        bgMgdl = 150.0,
        deltaMgdl5m = 3.0,
        shortAvgDeltaMgdl5m = 2.5,
        longAvgDeltaMgdl5m = 1.5,
        iobU = 2.2,
        cobG = 15.0,
        targetBgMgdl = 105.0,
        sensUsedMgdlPerU = 44.0,
        tdd7dPerHour = 1.8,
        tdd2dPerHour = 1.9,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.1,
        hourOfDay = 14,
        isWeekend = 0,
        profileIsfMgdlPerU = 48.0,
        profileIcGPerU = 9.0,
        profileBasalUPerH = 0.9,
        insulinEndHours = 6.0,
        predBg30Mgdl = 150.0,
        baselineSmbU = 0.75,
        baselineFormulaVersion = 1,
        activeModelId = activeModelId,
        maxSmbU = 2.0,
        labelKind = MlSample.LabelKind.DECIDED,
        deliveredSmbU = 0.5,
        outcomeBg30Mgdl = 172.0,
        headMode = MlHeadMode.VALUE,
    )

    /** A permanent profile with a flat [basal], put in force at [at]. */
    private fun profileApplied(at: Long, basal: Double): RegimeEvent {
        val day = 24 * 60 * 60_000L
        val profile = RegimeProfile(
            isfBlocks = listOf(ScheduleBlock(durationMs = day, value = 50.0)),
            icBlocks = listOf(ScheduleBlock(durationMs = day, value = 10.0)),
            basalBlocks = listOf(ScheduleBlock(durationMs = day, value = basal)),
        )
        return RegimeEvent.ProfileApplied(timestampMs = at, profile = profile)
    }

    /** One stored sample alone, in regime 0. */
    private fun MlSample.alone(rowId: Long = 1L): ValueCorpusSample = MlSampleRow(rowId, this).toValueCorpusSample(regimeId = 0)

    private fun MlSampleRow.regimeRow() = MlSampleRegimeRow(
        rowId = rowId,
        timestamp = sample.timestamp,
        hostId = sample.hostId,
        baselineFormulaVersion = sample.baselineFormulaVersion,
        provenance = sample.provenance,
    )

    @Test
    fun hostSchemaPhaseOriginAndModelAreMapped() {
        val sample = stored(
            hostId = "OPENAPS_SMB", schemaVersion = 2, phase = MlSample.Phase.SHADOW,
            decisionOrigin = MlSample.DecisionOrigin.MANUAL, activeModelId = "model-1",
        ).alone(rowId = 5L)
        assertEquals(5L, sample.rowId)
        assertEquals("OPENAPS_SMB", sample.hostId)
        assertEquals(2, sample.featureSchemaVersion)
        assertEquals(SamplePhase.SHADOW, sample.phase)
        assertEquals(SampleDecisionOrigin.MANUAL, sample.decisionOrigin)
        assertEquals("model-1", sample.activeModelId)
        assertEquals(0, sample.regimeId)
        assertNull(stored().alone().activeModelId)
    }

    @Test
    fun regimeIdsComeFromTheTimelineAndAreFoundByRowId() {
        val start = 1_700_000_000_000L
        val fiveMin = 5 * 60_000L
        // Row ids not in time order: the ids still follow time.
        val rows = listOf(30L to 0, 10L to 1, 40L to 2, 20L to 3).map { (id, i) -> MlSampleRow(rowId = id, sample = stored(timestamp = start + i * fiveMin)) }
        val regimes = hostRegimeIds(rows.map { it.regimeRow() }, listOf(profileApplied(start - fiveMin, basal = 1.0), profileApplied(start + fiveMin + 1L, basal = 1.5)), "AIMI")
        assertEquals(4, regimes.size)
        assertEquals(listOf(0, 0, 1, 1), rows.map { regimes.regimeOf(it.rowId) })
        assertNull(regimes.regimeOf(99L))
    }

    @Test
    fun withoutEventEveryRowKeepsTheSameRegimeButARowOfAnotherHostStartsANewOne() {
        val start = 1_700_000_000_000L
        val fiveMin = 5 * 60_000L
        val rows = listOf(
            MlSampleRow(1L, stored(timestamp = start)),
            MlSampleRow(2L, stored(timestamp = start + fiveMin, hostId = "OPENAPS_SMB")),
            MlSampleRow(3L, stored(timestamp = start + 2 * fiveMin)),
        )
        val regimes = hostRegimeIds(rows.map { it.regimeRow() }, emptyList(), "AIMI")
        // Only the rows of the host are kept, but the row of the other host still started a regime.
        assertEquals(2, regimes.size)
        assertEquals(0, regimes.regimeOf(1L))
        assertNull(regimes.regimeOf(2L))
        assertEquals(2, regimes.regimeOf(3L))
    }

    @Test
    fun everyDecisionOriginAndPhaseKeepsItsName() {
        for (origin in MlSample.DecisionOrigin.entries) assertEquals(origin.name, origin.toSampleDecisionOrigin().name)
        for (phase in MlSample.Phase.entries) assertEquals(phase.name, phase.toSamplePhase().name)
    }

    @Test
    fun eachTriggerOfTheStoredSampleMarksTheRowMlInfluenced() {
        fun markers(s: MlSample) = ValueCorpusBuilder.build(listOf(s.alone())).rows.single().markers
        assertEquals(0, markers(stored()))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(decisionOrigin = MlSample.DecisionOrigin.ML)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(decisionOrigin = MlSample.DecisionOrigin.UNKNOWN)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(phase = MlSample.Phase.ACTIVE)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(activeModelId = "model-1")))
    }

    @Test
    fun storedRowOfAnotherHostOrSchemaIsExcluded() {
        val corpus = ValueCorpusBuilder.build(
            listOf(stored(hostId = "OPENAPS_SMB"), stored(hostId = null), stored(schemaVersion = 2)).map { it.alone() },
        )
        assertTrue(corpus.rows.isEmpty())
        assertEquals(mapOf(ValueCorpusExclusion.NOT_AIMI_HOST to 2, ValueCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1), corpus.excluded)
        assertFalse(ValueCorpusBuilder.isMlInfluenced(stored().alone()))
    }
}
