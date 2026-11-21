// Plugin ML AIMI - MTRDIAB
package app.aaps.database.persistence.converters

import app.aaps.core.interfaces.aps.ml.MlHeadMode
import app.aaps.core.interfaces.aps.ml.MlMealSignal
import app.aaps.core.interfaces.aps.ml.MlPredCurve
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.database.entities.AimiMlSample
import kotlin.test.Test
import kotlin.test.assertEquals

/** The converter maps enums by name, so both sides must keep the same value names. */
class AimiMlSampleExtensionTest {

    @Test
    fun enum_names_are_the_same_on_both_sides() {
        assertEquals(MlSample.Provenance.entries.map { it.name }, AimiMlSample.Provenance.entries.map { it.name })
        assertEquals(MlSample.Phase.entries.map { it.name }, AimiMlSample.Phase.entries.map { it.name })
        assertEquals(MlSample.DecisionOrigin.entries.map { it.name }, AimiMlSample.DecisionOrigin.entries.map { it.name })
        assertEquals(MlSample.LabelKind.entries.map { it.name }, AimiMlSample.LabelKind.entries.map { it.name })
        assertEquals(MlSample.ContextCode.entries.map { it.name }, AimiMlSample.ContextCode.entries.map { it.name })
        assertEquals(MlPredCurve.entries.map { it.name }, AimiMlSample.PredCurve.entries.map { it.name })
        assertEquals(MlHeadMode.entries.map { it.name }, AimiMlSample.HeadMode.entries.map { it.name })
        assertEquals(MlMealSignal.entries.map { it.name }, AimiMlSample.MealSignal.entries.map { it.name })
    }

    @Test
    fun spec_7_fields_reach_the_entity() {
        val sample = MlSample(
            timestamp = 1_000L, utcOffset = 0L, hostId = "AIMI",
            provenance = MlSample.Provenance.NATIVE, phase = MlSample.Phase.BASELINE,
            decisionOrigin = MlSample.DecisionOrigin.BASELINE, createdAtMs = 2_000L, bgMgdl = 140.0,
            hourOfDay = 3, isWeekend = 0, baselineFormulaVersion = 3, labelKind = MlSample.LabelKind.PRE_CAP,
            headMode = MlHeadMode.VALUE, pluginValueU = 0.7,
            steps5m = 0, steps10m = 10, steps15m = 20, steps30m = 30, steps60m = 60, steps180m = 180,
            stepsAvailable = 1, mealSignalKind = MlMealSignal.MEAL_MODE, mealSignalTag = "lunch", mealSignalAgeMin = 25,
        )

        val entity = sample.toDb()

        assertEquals(AimiMlSample.HeadMode.VALUE, entity.headMode)
        assertEquals(0.7, entity.pluginValueU)
        assertEquals(listOf(0, 10, 20, 30, 60, 180), listOf(entity.steps5m, entity.steps10m, entity.steps15m, entity.steps30m, entity.steps60m, entity.steps180m))
        assertEquals(1, entity.stepsAvailable)
        assertEquals(AimiMlSample.MealSignal.MEAL_MODE, entity.mealSignalKind)
        assertEquals("lunch", entity.mealSignalTag)
        assertEquals(25, entity.mealSignalAgeMin)
    }

    @Test
    fun a_sample_without_spec_7_data_stays_unknown() {
        val entity = MlSample(
            timestamp = 1_000L, utcOffset = 0L, hostId = "OPENAPS_SMB",
            provenance = MlSample.Provenance.NATIVE, phase = MlSample.Phase.BASELINE,
            decisionOrigin = MlSample.DecisionOrigin.BASELINE, createdAtMs = 2_000L, bgMgdl = 140.0,
            hourOfDay = 3, isWeekend = 0, baselineFormulaVersion = 1, labelKind = MlSample.LabelKind.PRE_CAP,
        ).toDb()

        assertEquals(AimiMlSample.HeadMode.RESIDUAL, entity.headMode)
        assertEquals(0, entity.stepsAvailable)
        assertEquals(null, entity.steps5m)
        assertEquals(null, entity.mealSignalKind)
        assertEquals(null, entity.mealSignalAgeMin)
        assertEquals(null, entity.pluginValueU)
    }

    @Test
    fun every_field_reaches_the_entity() {
        val sample = MlSample(
            timestamp = 1_000L, utcOffset = 3_600_000L, apsResultId = 7L, hostId = "AIMI",
            provenance = MlSample.Provenance.NATIVE, phase = MlSample.Phase.SHADOW,
            decisionOrigin = MlSample.DecisionOrigin.SHADOW_BASELINE, contextCode = MlSample.ContextCode.NIGHT,
            createdAtMs = 2_000L, resolvedAtMs = 3_000L, bgMgdl = 140.0, sensUsedMgdlPerU = 45.0,
            hourOfDay = 3, isWeekend = 1, insulinEndHours = 5.0, predBg30Mgdl = 150.0,
            predCurve = MlPredCurve.UAM, baselineSmbU = 0.4, baselineFormulaVersion = 2,
            labelKind = MlSample.LabelKind.PRE_CAP, outcomeBg30Mgdl = 160.0, exclusionFlags = 0x400,
        )

        val entity = sample.toDb()

        assertEquals("AIMI", entity.algorithm)
        assertEquals(3_600_000L, entity.utcOffset)
        assertEquals(AimiMlSample.Phase.SHADOW, entity.phase)
        assertEquals(AimiMlSample.ContextCode.NIGHT, entity.contextCode)
        assertEquals(AimiMlSample.PredCurve.UAM, entity.predCurve)
        assertEquals(45.0, entity.sensUsedMgdlPerU)
        assertEquals(5.0, entity.insulinEndHours)
        assertEquals(150.0, entity.predBg30Mgdl)
        assertEquals(2, entity.baselineFormulaVersion)
        assertEquals(AimiMlSample.LabelKind.PRE_CAP, entity.labelKind)
        assertEquals(0x400, entity.exclusionFlags)
        assertEquals(0L, entity.id)
    }
}
