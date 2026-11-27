package app.aaps.core.data.math

import kotlin.concurrent.Volatile
import kotlin.math.acos as platformAcos
import kotlin.math.exp as platformExp
import kotlin.math.ln as platformLn
import kotlin.math.pow as platformPow

/**
 * `exp`, `ln`, `pow` and `acos` for the code that computes a dose.
 *
 * The same dose code runs on Android and on iOS, and it has to give the same number on both. For these
 * four functions `kotlin.math` does not: on the JVM it gives the Java result, on Kotlin/Native it calls
 * the maths library of the operating system, and that one differs in the last bit (and in two rules of
 * `pow`). The reference is the Rust crate `aimi-num`, which matches Java.
 *
 * So dose code imports the functions of this file in place of the `kotlin.math` ones:
 * `import app.aaps.core.data.math.exp`. On the JVM they call `kotlin.math`. On iOS the module that links
 * the Rust library installs it with [install]; until then they call `kotlin.math` there too.
 *
 * The other `kotlin.math` functions are exact on every platform and need no replacement.
 */
object DoseMath {

    /** The four functions, from one maths library. */
    interface Kernel {

        fun exp(x: Double): Double
        fun ln(x: Double): Double
        fun pow(base: Double, exponent: Double): Double
        fun acos(x: Double): Double
    }

    /** `kotlin.math`: the reference on the JVM, not on Kotlin/Native. */
    private object PlatformKernel : Kernel {

        override fun exp(x: Double): Double = platformExp(x)
        override fun ln(x: Double): Double = platformLn(x)
        override fun pow(base: Double, exponent: Double): Double = base.platformPow(exponent)
        override fun acos(x: Double): Double = platformAcos(x)
    }

    @Volatile
    internal var kernel: Kernel = PlatformKernel
        private set

    /** True once [install] was called. On the JVM it stays false, and `kotlin.math` is the reference. */
    val isInstalled: Boolean get() = kernel !== PlatformKernel

    /** Makes the four functions call [kernel]. Called once at start, before the first loop run. */
    fun install(kernel: Kernel) {
        this.kernel = kernel
    }
}

/** `kotlin.math.exp`, from the reference maths library. See [DoseMath]. */
fun exp(x: Double): Double = DoseMath.kernel.exp(x)

/** `kotlin.math.ln`, from the reference maths library. See [DoseMath]. */
fun ln(x: Double): Double = DoseMath.kernel.ln(x)

/** `kotlin.math.acos`, from the reference maths library. See [DoseMath]. */
fun acos(x: Double): Double = DoseMath.kernel.acos(x)

/** `kotlin.math.pow`, from the reference maths library. See [DoseMath]. */
fun Double.pow(exponent: Double): Double = DoseMath.kernel.pow(this, exponent)

/** `kotlin.math.pow` with a whole exponent. */
fun Double.pow(exponent: Int): Double = DoseMath.kernel.pow(this, exponent.toDouble())

/**
 * `kotlin.math.exp` on a `Float`, with the JVM rule: computed as a `Double`, then narrowed. Kotlin/Native
 * calls the C `expf` for this, which is another function.
 */
fun exp(x: Float): Float = DoseMath.kernel.exp(x.toDouble()).toFloat()

/** `kotlin.math.ln` on a `Float`, with the JVM rule: computed as a `Double`, then narrowed. */
fun ln(x: Float): Float = DoseMath.kernel.ln(x.toDouble()).toFloat()

/** `kotlin.math.pow` on a `Float`, with the JVM rule: computed as a `Double`, then narrowed. */
fun Float.pow(exponent: Float): Float = DoseMath.kernel.pow(toDouble(), exponent.toDouble()).toFloat()

/** `kotlin.math.pow` on a `Float` with a whole exponent, with the JVM rule. */
fun Float.pow(exponent: Int): Float = DoseMath.kernel.pow(toDouble(), exponent.toDouble()).toFloat()
