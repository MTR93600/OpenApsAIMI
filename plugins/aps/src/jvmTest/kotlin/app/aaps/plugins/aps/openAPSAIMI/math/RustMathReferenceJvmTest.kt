package app.aaps.plugins.aps.openAPSAIMI.math

import kotlin.math.acos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow
import kotlin.test.Test

/**
 * `exp`, `ln`, `pow` and `acos` on a `Double`: on the JVM they give the same bits as the Rust reference
 * (crate `aimi-num`).
 *
 * This test is JVM only because Kotlin/Native does not match. Measured on the iOS simulator on 2026-11-27
 * with the same inputs: `exp` 13 of 117 results differ, `ln` 5 of 110, `acos` 19 of 106, `pow` 8 of 127.
 * The differences are in the last bit (Apple's maths library is not the one Java and Rust use), plus two
 * rule differences in `pow`: `1.0.pow(NaN)` is NaN on the JVM and 1.0 on Native, and `10.0.pow(-5.0)` is
 * `9.999999999999999E-6` on the JVM and `1.0E-5` on Native.
 *
 * So the AIMI dose path gives different last bits on iOS and on Android today. The dose path on iOS has
 * to call the Rust functions for these four; see `docs/aimi-ml-plugin/plan-coeur-rust-et-montre.md`.
 *
 * The JVM here is the build machine's. Android runs another runtime, so the same check still has to be
 * made on an Android device.
 */
class RustMathReferenceJvmTest {

    @Test
    fun expMatchesRust() =
        RustMathReferenceCheck.checkDouble("exp", RustMathReferenceFixture.expIn, RustMathReferenceFixture.expOut) { exp(it) }

    @Test
    fun lnMatchesRust() =
        RustMathReferenceCheck.checkDouble("ln", RustMathReferenceFixture.lnIn, RustMathReferenceFixture.lnOut) { ln(it) }

    @Test
    fun acosMatchesRust() =
        RustMathReferenceCheck.checkDouble("acos", RustMathReferenceFixture.acosIn, RustMathReferenceFixture.acosOut) { acos(it) }

    @Test
    fun powMatchesRust() =
        RustMathReferenceCheck.checkDouble2(
            "pow", RustMathReferenceFixture.powIn, RustMathReferenceFixture.powIn2, RustMathReferenceFixture.powOut
        ) { base, exponent -> base.pow(exponent) }
}
