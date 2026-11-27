// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.core.data.math.DoseMath
import app.aaps.core.data.math.acos
import app.aaps.core.data.math.exp
import app.aaps.core.data.math.ln
import app.aaps.core.data.math.pow
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.acos as platformAcos
import kotlin.math.exp as platformExp

/**
 * The dose maths on iOS comes from the Rust library, not from the maths library of iOS.
 *
 * The inputs below are ones where the two libraries give a different last bit (measured with
 * `RustMathReferenceTest` of `:plugins:aps`). The expected values are the Rust ones, which are also the
 * JVM ones.
 */
class RustDoseMathTest {

    private fun assertBits(expected: Double, actual: Double) =
        assertEquals(expected.toRawBits(), actual.toRawBits(), "expected $expected but was $actual")

    @Test
    fun theRustFunctionsGiveTheReferenceBits() {
        assertBits(2.7182818284590455, RustDoseMath.exp(1.0))
        assertBits(4.539992976248485E-5, RustDoseMath.exp(-10.0))
        assertBits(0.8600914561755004, RustDoseMath.ln(2.3633768292282475))
        assertBits(1.0471975511965979, RustDoseMath.acos(0.5))
        assertBits(9.999999999999999E-6, RustDoseMath.pow(10.0, -5.0))
    }

    @Test
    fun powFollowsTheJavaRule() {
        assertTrue(RustDoseMath.pow(1.0, Double.NaN).isNaN())
        assertTrue(RustDoseMath.pow(-1.0, Double.POSITIVE_INFINITY).isNaN())
        assertBits(100.0, RustDoseMath.pow(10.0, 2.0))
    }

    @Test
    fun theseInputsReallyDifferOnTheIosMathsLibrary() {
        // If this fails, iOS changed its maths library and the inputs above no longer prove anything.
        assertTrue(platformExp(1.0).toRawBits() != RustDoseMath.exp(1.0).toRawBits())
        assertTrue(platformAcos(0.5).toRawBits() != RustDoseMath.acos(0.5).toRawBits())
    }

    @Test
    fun afterTheInstallTheDoseMathsCallsRust() {
        installPlatformDoseMath()

        assertTrue(DoseMath.isInstalled)
        assertBits(2.7182818284590455, exp(1.0))
        assertBits(0.8600914561755004, ln(2.3633768292282475))
        assertBits(1.0471975511965979, acos(0.5))
        assertBits(9.999999999999999E-6, 10.0.pow(-5.0))
        assertBits(9.999999999999999E-6, 10.0.pow(-5))
        // The Float forms compute as a Double and narrow, as the JVM does.
        assertEquals(2.7182818284590455.toFloat().toRawBits(), exp(1.0f).toRawBits())
    }
}
