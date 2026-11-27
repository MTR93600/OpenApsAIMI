package app.aaps.plugins.aps.openAPSAIMI.math

import app.aaps.core.interfaces.utils.Round
import kotlin.math.exp
import kotlin.math.round
import kotlin.math.sqrt
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Compares Kotlin number results with the Rust reference (crate `aimi-num`), bit by bit, on the fixed
 * inputs of [RustMathReferenceFixture].
 */
internal object RustMathReferenceCheck {

    fun sameDouble(expectedBits: Long, actual: Double): Boolean =
        if (Double.fromBits(expectedBits).isNaN()) actual.isNaN() else expectedBits == actual.toRawBits()

    fun sameFloat(expectedBits: Long, actual: Float): Boolean =
        if (Float.fromBits(expectedBits.toInt()).isNaN()) actual.isNaN() else expectedBits.toInt() == actual.toRawBits()

    /** Fails with the count of differences and the first few of them. */
    fun check(name: String, size: Int, differs: (Int) -> String?) {
        val differences = (0 until size).mapNotNull(differs)
        assertEquals(
            0, differences.size,
            "$name: ${differences.size} of $size results differ from Rust. First: ${differences.take(5).joinToString("; ")}"
        )
    }

    fun checkDouble(name: String, input: LongArray, output: LongArray, rule: (Double) -> Double) =
        check(name, input.size) { i ->
            val x = Double.fromBits(input[i])
            val actual = rule(x)
            if (sameDouble(output[i], actual)) null else "$name($x) = $actual, Rust ${Double.fromBits(output[i])}"
        }

    fun checkDouble2(name: String, input: LongArray, input2: LongArray, output: LongArray, rule: (Double, Double) -> Double) =
        check(name, input.size) { i ->
            val a = Double.fromBits(input[i])
            val b = Double.fromBits(input2[i])
            val actual = rule(a, b)
            if (sameDouble(output[i], actual)) null else "$name($a, $b) = $actual, Rust ${Double.fromBits(output[i])}"
        }
}

/**
 * The number rules that give the same bits as Rust on every platform: the rounding rules, rounding to a
 * pump step, `sqrt`, and `exp` on a `Float`.
 *
 * The AIMI dose core is being moved to Rust, and it must give the same bits on Android, iOS and the watch.
 * This test runs on the JVM and on the iOS simulator. `exp`, `ln`, `pow` and `acos` on a `Double` are not
 * here: they match Rust on the JVM only, see `RustMathReferenceJvmTest`.
 */
class RustMathReferenceTest {

    @Test
    fun sqrtMatchesRust() =
        RustMathReferenceCheck.checkDouble("sqrt", RustMathReferenceFixture.sqrtIn, RustMathReferenceFixture.sqrtOut) { sqrt(it) }

    @Test
    fun expFloatMatchesRust() =
        RustMathReferenceCheck.check("expFloat", RustMathReferenceFixture.expFloatIn.size) { i ->
            val x = Float.fromBits(RustMathReferenceFixture.expFloatIn[i].toInt())
            val actual = exp(x)
            if (RustMathReferenceCheck.sameFloat(RustMathReferenceFixture.expFloatOut[i], actual)) null
            else "exp(${x}f) = $actual, Rust ${Float.fromBits(RustMathReferenceFixture.expFloatOut[i].toInt())}"
        }

    @Test
    fun javaRoundMatchesRust() =
        RustMathReferenceCheck.check("javaRound", RustMathReferenceFixture.javaRoundIn.size) { i ->
            val x = Double.fromBits(RustMathReferenceFixture.javaRoundIn[i])
            val actual = AimiTickPolicyMath.aimiMathRoundToLong(x)
            if (actual == RustMathReferenceFixture.javaRoundOut[i]) null else "round($x) = $actual, Rust ${RustMathReferenceFixture.javaRoundOut[i]}"
        }

    @Test
    fun roundHalfEvenMatchesRust() =
        RustMathReferenceCheck.checkDouble("roundHalfEven", RustMathReferenceFixture.roundHalfEvenIn, RustMathReferenceFixture.roundHalfEvenOut) { round(it) }

    @Test
    fun roundDigitsMatchesRust() =
        RustMathReferenceCheck.check("roundDigits", RustMathReferenceFixture.roundDigitsIn.size) { i ->
            val x = Double.fromBits(RustMathReferenceFixture.roundDigitsIn[i])
            val digits = RustMathReferenceFixture.roundDigitsIn2[i].toInt()
            val actual = AimiTickPolicyMath.round(x, digits)
            if (RustMathReferenceCheck.sameDouble(RustMathReferenceFixture.roundDigitsOut[i], actual)) null
            else "round($x, $digits) = $actual, Rust ${Double.fromBits(RustMathReferenceFixture.roundDigitsOut[i])}"
        }

    @Test
    fun roundBasalMatchesRust() =
        RustMathReferenceCheck.checkDouble("roundBasal", RustMathReferenceFixture.roundBasalIn, RustMathReferenceFixture.roundBasalOut) {
            AimiTickPolicyMath.roundBasal(it)
        }

    @Test
    fun roundToStepMatchesRust() =
        RustMathReferenceCheck.checkDouble2(
            "roundTo", RustMathReferenceFixture.roundToIn, RustMathReferenceFixture.roundToIn2, RustMathReferenceFixture.roundToOut
        ) { x, step -> Round.roundTo(x, step) }

    @Test
    fun floorToStepMatchesRust() =
        RustMathReferenceCheck.checkDouble2(
            "floorTo", RustMathReferenceFixture.floorToIn, RustMathReferenceFixture.floorToIn2, RustMathReferenceFixture.floorToOut
        ) { x, step -> Round.floorTo(x, step) }

    @Test
    fun ceilToStepMatchesRust() =
        RustMathReferenceCheck.checkDouble2(
            "ceilTo", RustMathReferenceFixture.ceilToIn, RustMathReferenceFixture.ceilToIn2, RustMathReferenceFixture.ceilToOut
        ) { x, step -> Round.ceilTo(x, step) }
}
