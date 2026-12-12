// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.training.TrainRunConstants
import app.aaps.plugins.ml.MlRegimeEventSource

/**
 * What differs between the two hosts in a training run of [MlTrainingWorker]. Everything else (the
 * rules, the kernel run, the registry write) is the same.
 *
 * @property hostId the host whose samples are read and whose registry gets the model
 * @property headMode the head mode the new model must have (checked on the model the kernel made)
 * @property baselineFormulaVersion `baselineFormulaVersion` of the run configuration
 * @property logName start of every log line of the worker
 * @property readCorpus reads the samples of [hostId] in a window and builds the encoded corpus
 */
class MlTrainingHost internal constructor(
    val hostId: String,
    val headMode: HeadMode,
    val baselineFormulaVersion: Int,
    internal val logName: String,
    internal val readCorpus: suspend (samples: MlSampleStore, regimeEvents: MlRegimeEventSource, fromMs: Long, toMs: Long) -> EncodedCorpus,
) {

    companion object {

        /**
         * AIMI: RESIDUAL models of `aimi-uam-v1` (spec 7 D7-18), trained on the AIMI RESIDUAL corpus.
         * The baseline version stays the one the AIMI rows are written with (the UAM model output), so
         * the rows written before D7-18 stay in the same regime. The corpus also gives the training
         * reference, stored with the model.
         */
        val AIMI = MlTrainingHost(
            hostId = HostModelKind.HOST_AIMI,
            headMode = HeadMode.RESIDUAL,
            baselineFormulaVersion = TrainRunConstants.AIMI_VALUE_BASELINE_VERSION,
            logName = "AIMI_ML training",
            readCorpus = { samples, regimeEvents, fromMs, toMs -> readAimiResidualCorpus(samples, regimeEvents, HostModelKind.HOST_AIMI, fromMs, toMs) },
        )

        /**
         * OpenAPS SMB: RESIDUAL models of `aimi-smb-core-v1`, trained on the RESIDUAL corpus. The
         * corpus also gives the training reference, stored with the model.
         */
        val OPENAPS_SMB = MlTrainingHost(
            hostId = HostModelKind.HOST_OPENAPS_SMB,
            headMode = HeadMode.RESIDUAL,
            baselineFormulaVersion = TrainRunConstants.SMB_RESIDUAL_BASELINE_VERSION,
            logName = "AIMI_ML SMB training",
            readCorpus = { samples, regimeEvents, fromMs, toMs -> readResidualCorpus(samples, regimeEvents, HostModelKind.HOST_OPENAPS_SMB, fromMs, toMs) },
        )
    }
}
