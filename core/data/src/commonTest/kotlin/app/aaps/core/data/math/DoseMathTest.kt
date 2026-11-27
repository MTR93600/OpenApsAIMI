package app.aaps.core.data.math

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.acos as platformAcos
import kotlin.math.exp as platformExp
import kotlin.math.ln as platformLn
import kotlin.math.pow as platformPow

/**
 * Nothing installs a kernel in this module, so the dose maths is `kotlin.math` here. The test checks
 * that each function passes its arguments on unchanged, and the JVM rule of the `Float` forms.
 */
class DoseMathTest {

    private fun assertBits(expected: Double, actual: Double) =
        assertEquals(expected.toRawBits(), actual.toRawBits(), "expected $expected but was $actual")

    @Test
    fun withoutAnInstallTheFunctionsAreThePlatformOnes() {
        for (x in listOf(-3.25, -0.5, 0.0, 0.15, 1.0, 4.5)) {
            assertBits(platformExp(x), exp(x))
        }
        for (x in listOf(0.001, 0.5, 1.0, 2.3, 75.0)) {
            assertBits(platformLn(x), ln(x))
        }
        for (x in listOf(-1.0, -0.3, 0.0, 0.5, 1.0)) {
            assertBits(platformAcos(x), acos(x))
        }
        assertBits(2.5.platformPow(1.7), 2.5.pow(1.7))
        assertBits(1.7.platformPow(2.5), 1.7.pow(2.5))
        assertBits(3.5.platformPow(2), 3.5.pow(2))
    }

    @Test
    fun notANumberStaysNotANumber() {
        assertTrue(exp(Double.NaN).isNaN())
        assertTrue(ln(-1.0).isNaN())
        assertTrue(acos(2.0).isNaN())
    }

    @Test
    fun theFloatFormsComputeAsDoubleAndNarrow() {
        assertEquals(platformExp(0.7f.toDouble()).toFloat().toRawBits(), exp(0.7f).toRawBits())
        assertEquals(platformLn(0.7f.toDouble()).toFloat().toRawBits(), ln(0.7f).toRawBits())
        assertEquals(2.5f.toDouble().platformPow(1.7f.toDouble()).toFloat().toRawBits(), 2.5f.pow(1.7f).toRawBits())
        assertEquals(2.5f.toDouble().platformPow(3.0).toFloat().toRawBits(), 2.5f.pow(3).toRawBits())
    }
}
