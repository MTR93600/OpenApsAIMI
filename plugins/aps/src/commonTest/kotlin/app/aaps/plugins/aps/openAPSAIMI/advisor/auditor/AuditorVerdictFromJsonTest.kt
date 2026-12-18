package app.aaps.plugins.aps.openAPSAIMI.advisor.auditor

import app.aaps.plugins.aps.openAPSAIMI.model.VerdictType
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/**
 * Reading the auditor's answer.
 *
 * The one test that matters here is the last one. A word this version does not know used to be
 * read as `CONFIRM`, which means "go ahead with the dose", while the model may well have meant
 * `SOFTEN`, which means "make it smaller". A near miss therefore turned caution into a green
 * light, without a line in the log. It now fails to read, the caller turns that into a parse
 * error, and no verdict is applied.
 */
class AuditorVerdictFromJsonTest {

    private fun answer(verdict: String) = """
        {
          "verdict": "$verdict",
          "confidence": 0.8,
          "degradedMode": false,
          "riskFlags": [],
          "evidence": ["bg is flat"],
          "boundedAdjustments": {
            "smbFactorClamp": 0.9,
            "intervalAddMin": 0,
            "preferTbr": false,
            "tbrFactorClamp": 1.0
          }
        }
    """.trimIndent()

    private fun parse(verdict: String) =
        AuditorVerdict.fromJSON(Json.parseToJsonElement(answer(verdict)).jsonObject)

    @Test
    fun theThreeWordsThisVersionKnowsAreRead() {
        assertEquals(VerdictType.Confirm, parse("CONFIRM").verdict)
        assertEquals(VerdictType.Soften, parse("SOFTEN").verdict)
        assertEquals(VerdictType.ShiftToTbr, parse("SHIFT_TO_TBR").verdict)
    }

    @Test
    fun theWordIsReadWhateverItsCase() {
        assertEquals(VerdictType.Soften, parse("soften").verdict)
        assertEquals(VerdictType.ShiftToTbr, parse("Shift_To_Tbr").verdict)
    }

    @Test
    fun theRestOfTheAnswerIsCarriedThrough() {
        val read = parse("SOFTEN")

        assertEquals(0.8, read.confidence)
        assertEquals(false, read.degradedMode)
        assertEquals(listOf("bg is flat"), read.evidence)
        assertEquals(0.9, read.boundedAdjustments.smbFactorClamp)
        assertEquals(1.0, read.boundedAdjustments.tbrFactorClamp)
    }

    @Test
    fun aWordThisVersionDoesNotKnowIsRefusedRatherThanReadAsAConfirmation() {
        // These are the near misses a smaller model produces: the judgement is right and the word
        // is wrong. Read as CONFIRM, each of them would have delivered the dose the model was
        // asking to reduce.
        listOf("REDUCE", "CAUTION", "soften_dose", "SHIFT", "", "null").forEach { word ->
            assertFailsWith<IllegalStateException>("'$word' was accepted") { parse(word) }
        }
    }
}
