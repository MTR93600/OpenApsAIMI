// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * The kernel of this platform: JNI on Android, cinterop on iOS, [UnavailableAimiMlKernel] on the
 * desktop or when the native library is missing. Never throws.
 *
 * The dose path uses it (the AIMI VALUE path of `MlSmbAdjusterImpl`). On iOS the app framework is
 * static, so it does not carry `libaimi_kernel.a`: the Xcode project links the archive itself
 * (OTHER_LDFLAGS), and `:ios:shell` makes gradle build it before the framework link. A build made
 * without Rust compiles the "not available" kernel and links a placeholder archive instead.
 */
internal expect fun platformAimiMlKernel(): AimiMlKernel

/** Checks the ABI version of a loaded library and builds the kernel. */
internal fun kernelOf(native: AimiMlNative): AimiMlKernel {
    val version = native.abiVersion()
    if (version != KernelAbi.VERSION) {
        return UnavailableAimiMlKernel("native kernel ABI $version, expected ${KernelAbi.VERSION}", KernelFailure.ABI_MISMATCH)
    }
    return NativeAimiMlKernel(native)
}

/**
 * Makes the dose maths ([app.aaps.core.data.math.DoseMath]) call the Rust library where the platform
 * maths is not the reference. That is iOS with the kernel linked. Everywhere else it does nothing: on
 * Android and on the desktop `kotlin.math` already gives the reference result.
 */
internal expect fun installPlatformDoseMath()
