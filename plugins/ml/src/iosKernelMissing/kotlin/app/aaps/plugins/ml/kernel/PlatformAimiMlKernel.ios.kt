// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/**
 * This iOS build was made without the Rust kernel (no cargo, or no iOS Rust target, on the build
 * machine; see plugins/ml/build.gradle.kts). Every call fails; the host keeps its baseline.
 */
internal actual fun platformAimiMlKernel(): AimiMlKernel =
    UnavailableAimiMlKernel("this iOS build has no AIMI ML kernel (built without Rust)")
