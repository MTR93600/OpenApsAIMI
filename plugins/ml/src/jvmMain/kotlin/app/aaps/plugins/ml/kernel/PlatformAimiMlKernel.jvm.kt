// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.kernel

/** The desktop build has no native kernel. Every call fails; no number is ever made up. */
internal actual fun platformAimiMlKernel(): AimiMlKernel =
    UnavailableAimiMlKernel("no native AIMI ML kernel on the desktop")
