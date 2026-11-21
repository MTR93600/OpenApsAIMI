// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.plugins.aimilearning.corpus.CorpusMarker
import app.aaps.plugins.aimilearning.corpus.value.SampleDecisionOrigin
import app.aaps.plugins.aimilearning.corpus.value.SamplePhase
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusExclusion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The stored sample to VALUE corpus mapping, on SYNTHETIC values only. */
class MlValueCorpusMappingTest {

    private fun stored(
        hostId: String? = "AIMI",
        schemaVersion: Int = 1,
        phase: MlSample.Phase = MlSample.Phase.BASELINE,
        decisionOrigin: MlSample.DecisionOrigin = MlSample.DecisionOrigin.BASELINE,
        activeModelId: String? = null,
    ) = MlSample(
        timestamp = 1_700_000_000_000L,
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

    @Test
    fun hostSchemaPhaseOriginAndModelAreMapped() {
        val sample = stored(
            hostId = "OPENAPS_SMB", schemaVersion = 2, phase = MlSample.Phase.SHADOW,
            decisionOrigin = MlSample.DecisionOrigin.MANUAL, activeModelId = "model-1",
        ).toValueCorpusSample(rowId = 5L, regimeId = 3)
        assertEquals("OPENAPS_SMB", sample.hostId)
        assertEquals(2, sample.featureSchemaVersion)
        assertEquals(SamplePhase.SHADOW, sample.phase)
        assertEquals(SampleDecisionOrigin.MANUAL, sample.decisionOrigin)
        assertEquals("model-1", sample.activeModelId)
        assertEquals(3, sample.regimeId)
        assertNull(stored().toValueCorpusSample(rowId = 1L, regimeId = 0).activeModelId)
    }

    @Test
    fun everyDecisionOriginAndPhaseKeepsItsName() {
        for (origin in MlSample.DecisionOrigin.entries) assertEquals(origin.name, origin.toSampleDecisionOrigin().name)
        for (phase in MlSample.Phase.entries) assertEquals(phase.name, phase.toSamplePhase().name)
    }

    @Test
    fun eachTriggerOfTheStoredSampleMarksTheRowMlInfluenced() {
        fun markers(s: MlSample) = ValueCorpusBuilder.build(listOf(s.toValueCorpusSample(rowId = 1L, regimeId = 0))).rows.single().markers
        assertEquals(0, markers(stored()))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(decisionOrigin = MlSample.DecisionOrigin.ML)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(decisionOrigin = MlSample.DecisionOrigin.UNKNOWN)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(phase = MlSample.Phase.ACTIVE)))
        assertEquals(CorpusMarker.ML_INFLUENCED, markers(stored(activeModelId = "model-1")))
    }

    @Test
    fun storedRowOfAnotherHostOrSchemaIsExcluded() {
        val corpus = ValueCorpusBuilder.build(
            listOf(stored(hostId = "OPENAPS_SMB"), stored(hostId = null), stored(schemaVersion = 2)).map { it.toValueCorpusSample(rowId = 1L, regimeId = 0) },
        )
        assertTrue(corpus.rows.isEmpty())
        assertEquals(mapOf(ValueCorpusExclusion.NOT_AIMI_HOST to 2, ValueCorpusExclusion.NOT_FEATURE_SCHEMA_V1 to 1), corpus.excluded)
        assertFalse(ValueCorpusBuilder.isMlInfluenced(stored().toValueCorpusSample(rowId = 1L, regimeId = 0)))
    }
}
