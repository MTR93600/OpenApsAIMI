// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.residual

import app.aaps.plugins.ml.serving.RegistryStatus
import app.aaps.plugins.ml.training.MlTrainingRecord

/**
 * The real training state of the OpenAPS SMB model, for the status screen (see
 * `MlSmbAdjusterImpl.readSmbTrainingStatus`). Nothing here is made up.
 *
 * - [kernelAvailable]: [MlResidualModelHolder.kernelAvailable].
 * - [pluginOn]: the plugin switch.
 * - [registry]: [MlResidualModelHolder.readForStatus].
 * - [record]: the stored start and outcome of the last OpenAPS SMB training run.
 */
class MlSmbTrainingStatus(
    val kernelAvailable: Boolean,
    val pluginOn: Boolean,
    val registry: RegistryStatus,
    val record: MlTrainingRecord,
)
