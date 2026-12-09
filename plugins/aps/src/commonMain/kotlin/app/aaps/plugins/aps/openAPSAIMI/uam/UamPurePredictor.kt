package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.UamInputSchemaValidator
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2

/**
 * The shipped UAM model as a predictor of the tick, built on [UamPureModel].
 *
 * It does the steps of the phone predictors (`AimiModelHandler` on Android, `IosUamPredictor` on
 * iOS) around the model call, with the same shared functions: a non-finite input becomes 0
 * ([AimiUamInference.sanitizeWithCount]), a wrong number of inputs gives 0, and the raw output
 * becomes the dose with [AimiUamInference.doseFromRaw].
 *
 * The text lines are the ones the phone predictors write about the call itself: the count of
 * replaced inputs, and the dose or the unusable output. It writes no line about a model file (status
 * of the file, "loaded", cache hit): there is no file and no cache here.
 *
 * No phone installs this predictor yet: the phones still run TensorFlow Lite. The replay rig passes
 * it to the tick, so a scenario runs the model a phone runs.
 */
internal object UamPurePredictor : AimiUamHandler.AimiUamPredictor {

    override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float {
        val (inputs, replaced) = AimiUamInference.sanitizeWithCount(features)
        if (replaced > 0) reason?.appendLine(rh.gs(ApsStrings.sanitize_info, replaced))

        if (inputs.size != UamPureModel.INPUTS) {
            reason?.appendLine(UamInputSchemaValidator.mismatchReason(UamPureModel.INPUTS, inputs.size))
            return 0f
        }
        val raw = UamPureModel.predict(inputs)
        val dose = AimiUamInference.doseFromRaw(raw)
        if (AimiUamInference.isUsable(raw)) reason?.appendLine(rh.gs(ApsStrings.uam_executed, aimiFmt2(dose)))
        else reason?.appendLine(rh.gs(ApsStrings.uam_invalid, raw))
        return dose
    }
}
