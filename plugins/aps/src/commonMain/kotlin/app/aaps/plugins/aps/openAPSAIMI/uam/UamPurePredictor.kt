package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.UamInputSchemaValidator
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2

/**
 * The shipped UAM model as the predictor of the tick, built on [UamPureModel]. It is the one UAM
 * predictor of the app: Android, iOS, the desktop and the replay rig all pass it to the tick.
 *
 * The steps around the model call: a non-finite input becomes 0
 * ([AimiUamInference.sanitizeWithCount]), a wrong number of inputs gives 0, and the raw output
 * becomes the dose with [AimiUamInference.doseFromRaw].
 *
 * A raw output that is not believed gives the dose 0 and the "not usable" line. That is a raw output
 * that is not finite, or one above [AimiUamInference.UAM_MAX_PLAUSIBLE_ANSWER_U] (30 U): the two
 * cases take the same path, see [AimiUamInference.isPlausibleAnswer].
 *
 * It writes two kinds of text lines: the count of replaced inputs, and the dose or the unusable
 * output. There is no model file and no cache, so there is no line about them.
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
        if (AimiUamInference.isPlausibleAnswer(raw)) reason?.appendLine(rh.gs(ApsStrings.uam_executed, aimiFmt2(dose)))
        else reason?.appendLine(rh.gs(ApsStrings.uam_invalid, raw))
        return dose
    }
}
