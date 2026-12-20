package app.aaps.plugins.aps.openAPSAIMI.uam

import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.AimiUamHandler
import app.aaps.plugins.aps.openAPSAIMI.DegenerateState
import app.aaps.plugins.aps.openAPSAIMI.AimiUamInference
import app.aaps.plugins.aps.openAPSAIMI.UamInputSchemaValidator
import app.aaps.plugins.aps.openAPSAIMI.aimiFmt2
import kotlin.concurrent.Volatile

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
internal object UamPurePredictor : AimiUamHandler.StatefulUamPredictor {

    override fun predict(features: FloatArray, reason: StringBuilder?, rh: TextResolver): Float {
        val (inputs, replaced) = AimiUamInference.sanitizeWithCount(features)
        if (replaced > 0) reason?.appendLine(rh.gs(ApsStrings.sanitize_info, replaced))

        if (inputs.size != UamPureModel.INPUTS) {
            reason?.appendLine(UamInputSchemaValidator.mismatchReason(UamPureModel.INPUTS, inputs.size))
            lastState = DegenerateState.NO_INPUT
            return 0f
        }
        val raw = UamPureModel.predict(inputs)
        val dose = AimiUamInference.doseFromRaw(raw)
        lastState = AimiUamInference.stateOfRaw(raw)
        if (AimiUamInference.isPlausibleAnswer(raw)) reason?.appendLine(rh.gs(ApsStrings.uam_executed, aimiFmt2(dose)))
        else reason?.appendLine(rh.gs(ApsStrings.uam_invalid, raw))
        return dose
    }

    /**
     * Why the last [predict] answer may mean nothing.
     *
     * [predict] must keep returning a bare `Float`: it is the shape of
     * [AimiUamHandler.AimiUamPredictor] and every caller reads it. So the reason travels beside it.
     * A `0` from this predictor means one of four things - the inputs had the wrong size, the
     * arithmetic left the range, the answer was above 30 U and not believed, or the model really
     * asked for nothing - and only the last is a decision. A caller that reads the `0` alone takes
     * "no opinion" for "no insulin needed".
     *
     * This object is a singleton and one tick runs one prediction, so the value belongs to the tick
     * that just called [predict]. It changes no dose; it exists so a caller **can** ask.
     */
    @Volatile
    override var lastState: DegenerateState = DegenerateState.USABLE
        private set
}
