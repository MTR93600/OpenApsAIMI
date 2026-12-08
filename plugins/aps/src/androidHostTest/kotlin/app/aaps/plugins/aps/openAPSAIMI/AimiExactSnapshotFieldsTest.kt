package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.plugins.aps.openAPSAIMI.patient.PatientMode
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientModeOrchestrator
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStateSnapshot
import app.aaps.plugins.aps.openAPSAIMI.patient.PatientStrategyHint
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioLatentState
import app.aaps.plugins.aps.openAPSAIMI.physio.UamHypothesisState
import app.aaps.plugins.aps.openAPSAIMI.wcycle.WCycleBelief
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.lang.reflect.Modifier

/**
 * The exact snapshots of a replay must hold every field of the classes they write out.
 *
 * The writers (`AimiCausalState.exactSnapshot` and `carryOverSnapshot`) name each field by hand. A
 * field that is added to one of the classes later and not to its writer is not compared by the
 * replay, and nothing else says so. This test reads the fields of each class from the class itself
 * and compares them with the names the writer gives, so such a field fails here.
 *
 * It lives in `androidHostTest` because it needs the reflection of the JVM.
 */
class AimiExactSnapshotFieldsTest {

    /**
     * The names a writer must give for the fields of [type], each under [prefix]: a list or a map as
     * `name.size`, an object of the AIMI code field by field, any other field as its own name.
     */
    private fun expectedNames(type: Class<*>, prefix: String): Set<String> =
        type.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.isSynthetic }.flatMap { field ->
            val name = if (prefix.isEmpty()) field.name else "$prefix.${field.name}"
            when {
                List::class.java.isAssignableFrom(field.type)                   -> listOf("$name.size")
                Map::class.java.isAssignableFrom(field.type)                    -> listOf("$name.size")
                field.type.name.startsWith(AIMI_PACKAGE) && !field.type.isEnum -> expectedNames(field.type, name)
                else                                                            -> listOf(name)
            }
        }.toSet()

    /**
     * The names in [fields] that hold a value of a field: not the items of a list, and not the
     * entry that only says that an object is there.
     */
    private fun writtenNames(fields: AimiExactFields, prefix: String): Set<String> {
        val names = fields.values.keys.filter { prefix.isEmpty() || it.startsWith("$prefix.") }
        return names.filter { name -> '[' !in name && names.none { it.startsWith("$name.") } }.toSet()
    }

    @Test
    fun `the causal state snapshot holds every field of the causal state and of its objects`() {
        val state = AimiCausalState().apply {
            lastWCycleBelief = WCycleBelief.DISABLED
            lastPhysioLatentState = PhysioLatentState()
            lastUamHypothesisState = UamHypothesisState()
        }

        assertEquals(expectedNames(AimiCausalState::class.java, prefix = ""), writtenNames(state.exactSnapshot().fields, prefix = ""))
    }

    @Test
    fun `the carry-over snapshot holds every field of the patient state and of the patient mode decision`() {
        val work = AimiTickWorkingState().apply {
            lastPatientState = PatientStateSnapshot(timestampMs = 1L)
            lastPatientModeDecision = PatientModeOrchestrator.Decision(
                mode = PatientMode.FAST_MEAL,
                confidence = 0.5,
                strategyHint = PatientStrategyHint.MEAL_SUPPORT,
                mealBias = 0.0,
                protectionBias = 0.0,
                userIntentConfidence = 0.0,
                reasonCodes = emptyList(),
            )
        }
        val fields = work.carryOverSnapshot().fields

        assertEquals(expectedNames(PatientStateSnapshot::class.java, "lastPatientState"), writtenNames(fields, "lastPatientState"))
        assertEquals(expectedNames(PatientModeOrchestrator.Decision::class.java, "lastPatientModeDecision"), writtenNames(fields, "lastPatientModeDecision"))
    }

    private companion object {

        const val AIMI_PACKAGE = "app.aaps.plugins.aps.openAPSAIMI."
    }
}
