package app.aaps.plugins.aps.openAPSAIMI

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Locks the text the UAM predictor writes when it gets a wrong number of features.
 *
 * From `origin/dev_OAPSAIMI` @ `fe96b64f12` (`plugins/aps/src/test/.../UamInputSchemaValidatorTest.kt`).
 * The helper that read the feature count from a TensorFlow Lite tensor shape went away with the
 * TensorFlow Lite predictor, and its test with it.
 */
class UamInputSchemaValidatorTest {

    @Test
    fun `mismatch reason is explicit for runtime logs`() {
        val reason = UamInputSchemaValidator.mismatchReason(expectedCount = 18, actualCount = 15)

        assertTrue(
            "expected 18 features, got 15" in reason,
            "reason=$reason",
        )
    }
}
