// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.aimi

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.ml.MlStrings

/** The words of an automatic stop of the direct trial (spec 7 D7-19), for the notification and the screen. */
object AimiTrialTexts {

    /** The reason of a stop stored as [code] and [detail] ([MlAimiTrial.detailOf]), or null when it cannot be read. */
    fun reason(code: String, detail: String): TextRef? {
        val parts = detail.split(';')
        return when (code) {
            AimiTrialRules.CODE_LOW   -> MlStrings.ml_trial_stop_low.withArgs(parts.getOrNull(0) ?: return null)
            AimiTrialRules.CODE_BELOW -> if (parts.size == 2) MlStrings.ml_trial_stop_below.withArgs(parts[0], parts[1]) else null
            AimiTrialRules.CODE_RANGE -> if (parts.size == 2) MlStrings.ml_trial_stop_range.withArgs(parts[0], parts[1]) else null
            else                      -> null
        }
    }

    /** The reason of [stop]. */
    fun reason(stop: AimiTrialRules.Stop): TextRef = reason(stop.code, MlAimiTrial.detailOf(stop)) ?: TextRef.Literal(stop.code)
}
