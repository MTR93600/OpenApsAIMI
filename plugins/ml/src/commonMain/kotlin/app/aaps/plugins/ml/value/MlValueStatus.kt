// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

/**
 * The real state of the AIMI VALUE path, for the status screen. Read off the main thread and never
 * on the tick (see `MlSmbAdjusterImpl.readValueStatus`). Nothing here is made up: each field comes
 * from the object that owns it.
 *
 * - [kernelAvailable]: [MlValueModelHolder.kernelAvailable].
 * - [pluginOn], [switchOn]: the plugin, and the switch `aimi_ml_aimi_inference` as the user set it.
 *   The model is asked only when both are on.
 * - [registry]: [MlValueModelHolder.readForStatus].
 * - [outcomeCounts], [lastOutcome]: [MlValuePath.outcomeCounts] and [MlValuePath.lastOutcome]. In
 *   memory only, so they start again from zero when the app restarts.
 * - [folder]: [MlModelFolder.location].
 */
class MlValueStatus(
    val kernelAvailable: Boolean,
    val pluginOn: Boolean,
    val switchOn: Boolean,
    val registry: RegistryStatus,
    val outcomeCounts: Map<String, Long>,
    val lastOutcome: String?,
    val folder: MlModelLocation,
)
