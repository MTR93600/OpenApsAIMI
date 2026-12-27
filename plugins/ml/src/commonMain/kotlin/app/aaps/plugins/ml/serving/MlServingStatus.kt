// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.serving

import app.aaps.plugins.ml.compose.MlModelHost

/**
 * The real state of the serving path of one host, for the status screen. Read off the main thread
 * and never on the tick (see `MlSmbAdjusterImpl.readServingStatus`). Nothing here is made up: each
 * field comes from the object that owns it.
 *
 * - [host]: AIMI (RESIDUAL models of `aimi-uam-v1`, `MlResidualModelHolder` and `MlAimiPath`) or
 *   OpenAPS SMB (RESIDUAL models of `aimi-smb-core-v1`, `MlResidualModelHolder` and `MlResidualPath`).
 * - [kernelAvailable]: `kernelAvailable()` of the holder of [host].
 * - [pluginOn], [switchOn]: the plugin, and the switch of [host] as the user set it
 *   (`aimi_ml_aimi_inference` or `aimi_ml_smb_adjustment`). The model is asked only when both are on.
 * - [registry]: `readForStatus` of the holder of [host].
 * - [outcomeCounts], [lastOutcome]: `outcomeCounts()` and `lastOutcome()` of the path of [host]. In
 *   memory only, so they start again from zero when the app restarts.
 * - [lastAnswer], [lastTickMs]: `lastAnswer()` and `lastTickMs()` of the path of [host]. Evidence of
 *   which model really gave the value and on which run, so the screen can say a model is in
 *   production instead of working it out from settings. Equal timestamps mean the model answered the
 *   most recent run. In memory only, like the counts, so both are null again after a restart until
 *   the first loop run.
 * - [folder]: [MlModelFolder.location], the same folder for both hosts.
 */
class MlServingStatus(
    val host: MlModelHost,
    val kernelAvailable: Boolean,
    val pluginOn: Boolean,
    val switchOn: Boolean,
    val registry: RegistryStatus,
    val outcomeCounts: Map<String, Long>,
    val lastOutcome: String?,
    val lastAnswer: MlLastAnswer? = null,
    val lastTickMs: Long? = null,
    val folder: MlModelLocation,
)
