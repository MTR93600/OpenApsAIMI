// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

import app.aaps.core.data.math.DoseMath
import app.aaps.plugins.ml.kernel.cinterop.aimi_num_acos
import app.aaps.plugins.ml.kernel.cinterop.aimi_num_exp
import app.aaps.plugins.ml.kernel.cinterop.aimi_num_ln
import app.aaps.plugins.ml.kernel.cinterop.aimi_num_pow
import kotlinx.cinterop.ExperimentalForeignApi

/**
 * The dose maths from the Rust library (`aimi_num_*` of `aimi_ml.h`). The Rust functions are pure, so
 * there is nothing to check around the call.
 */
@OptIn(ExperimentalForeignApi::class)
internal object RustDoseMath : DoseMath.Kernel {

    override fun exp(x: Double): Double = aimi_num_exp(x)
    override fun ln(x: Double): Double = aimi_num_ln(x)
    override fun pow(base: Double, exponent: Double): Double = aimi_num_pow(base, exponent)
    override fun acos(x: Double): Double = aimi_num_acos(x)
}

/** iOS with the Rust library linked: the dose maths calls it, so iOS gives the same bits as Android. */
internal actual fun installPlatformDoseMath() = DoseMath.install(RustDoseMath)
