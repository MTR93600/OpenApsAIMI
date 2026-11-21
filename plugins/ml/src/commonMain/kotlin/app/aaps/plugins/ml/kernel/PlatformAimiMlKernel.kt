// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * The kernel of this platform: JNI on Android, cinterop on iOS, [UnavailableAimiMlKernel] on the
 * desktop or when the native library is missing. Never throws.
 *
 * Internal on purpose, and not called from main code yet: `:plugins:ml` is exported into the iOS
 * framework, and a public entry point would keep the native calls in it. Then the app link would
 * need `libaimi_kernel.a` before the Xcode project names it. The wiring into the dose path is the
 * next lot.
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
