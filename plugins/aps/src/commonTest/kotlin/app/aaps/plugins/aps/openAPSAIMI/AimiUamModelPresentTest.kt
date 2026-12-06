package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.interfaces.resources.TextResolver
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The `uamModelPresent` input of the tick, as the shell makes it with [AimiUamHandler.modelPresentForTick]. */
class AimiUamModelPresentTest {

    private class Predictor(private val present: () -> Boolean) : AimiUamHandler.AimiUamPredictor {

        override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float = 0f
        override fun isModelPresent(): Boolean = present()
    }

    @AfterTest
    fun takeThePredictorAway() {
        AimiUamHandler.installPredictor(null)
    }

    @Test
    fun noPredictorIsNoModel() {
        AimiUamHandler.installPredictor(null)

        assertFalse(AimiUamHandler.modelPresentForTick { throw AssertionError("no look-up can fail here") })
    }

    @Test
    fun theAnswerOfThePredictorIsGivenOn() {
        AimiUamHandler.installPredictor(Predictor { true })
        assertTrue(AimiUamHandler.modelPresentForTick { throw AssertionError("the look-up did not fail") })

        AimiUamHandler.installPredictor(Predictor { false })
        assertFalse(AimiUamHandler.modelPresentForTick { throw AssertionError("the look-up did not fail") })
    }

    @Test
    fun aFailedLookUpIsReportedAndCountsNoMissingModel() {
        AimiUamHandler.installPredictor(Predictor { throw IllegalStateException("storage down") })
        val failures = mutableListOf<String>()

        val present = AimiUamHandler.modelPresentForTick { failures += it.message.orEmpty() }

        // As when the tick made the look-up itself: a failed look-up counts no missing model. But it is told.
        assertTrue(present)
        assertEquals(listOf("storage down"), failures)
    }
}
