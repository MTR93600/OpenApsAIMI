// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.plugins.ml.value.MlModelLocation
import app.aaps.plugins.ml.value.RegistryStatus

/**
 * The real state of the OpenAPS SMB serving path, for the status screen (see
 * `MlSmbAdjusterImpl.readSmbStatus`). Read off the main thread and never on the tick. Nothing here
 * is made up.
 *
 * - [kernelAvailable]: [MlResidualModelHolder.kernelAvailable].
 * - [pluginOn], [switchOn]: the plugin, and the switch `aimi_ml_smb_adjustment` as the user set it.
 *   The model is asked only when both are on.
 * - [registry]: [MlResidualModelHolder.readForStatus].
 * - [outcomeCounts], [lastOutcome]: [MlResidualPath.outcomeCounts] and [MlResidualPath.lastOutcome].
 *   In memory only, so they start again from zero when the app restarts.
 * - [folder]: `MlModelFolder.location`, the same folder as the AIMI models.
 */
class MlSmbStatus(
    val kernelAvailable: Boolean,
    val pluginOn: Boolean,
    val switchOn: Boolean,
    val registry: RegistryStatus,
    val outcomeCounts: Map<String, Long>,
    val lastOutcome: String?,
    val folder: MlModelLocation,
)
