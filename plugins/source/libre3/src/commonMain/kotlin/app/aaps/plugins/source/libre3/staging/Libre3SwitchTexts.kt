package app.aaps.plugins.source.libre3.staging

import app.aaps.core.data.ui.ConfirmationLine
import app.aaps.core.data.ui.ConfirmationRole
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.source.CgmSecondSensor.SwitchOffer
import app.aaps.core.interfaces.source.PromotionRejectReason
import app.aaps.core.interfaces.source.PromotionResult
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.source.libre3.Libre3Strings

/** The texts of the switch to the second sensor: what the user confirms, and what happened. */
internal object Libre3SwitchTexts {

    fun confirmation(offer: SwitchOffer, rh: TextResolver): List<ConfirmationLine> = listOf(
        ConfirmationLine(if (offer == SwitchOffer.EARLY) ConfirmationRole.WARNING else ConfirmationRole.PRIMARY, rh.gs(title(offer))),
        ConfirmationLine(ConfirmationRole.NORMAL, rh.gs(message(offer)))
    )

    private fun title(offer: SwitchOffer): TextRef = when (offer) {
        SwitchOffer.NORMAL     -> Libre3Strings.libre3_switch_title
        SwitchOffer.EARLY      -> Libre3Strings.libre3_switch_early_title
        SwitchOffer.SENSOR_OUT -> Libre3Strings.libre3_switch_sensor_out_title
    }

    private fun message(offer: SwitchOffer): TextRef = when (offer) {
        SwitchOffer.NORMAL     -> Libre3Strings.libre3_switch_text
        SwitchOffer.EARLY      -> Libre3Strings.libre3_switch_early_text
        SwitchOffer.SENSOR_OUT -> Libre3Strings.libre3_switch_sensor_out_text
    }

    fun result(result: PromotionResult): TextRef = when (result) {
        PromotionResult.Ok                  -> Libre3Strings.libre3_switch_ok
        is PromotionResult.OkFollowUpFailed -> Libre3Strings.libre3_switch_follow_up_failed
        is PromotionResult.Rejected         -> when (result.reason) {
            PromotionRejectReason.STAGING_ABSENT            -> Libre3Strings.libre3_switch_refused_absent
            PromotionRejectReason.STAGING_NOT_SETTLED       -> Libre3Strings.libre3_switch_refused_not_ready
            PromotionRejectReason.STAGING_NO_VALID_GLUCOSE  -> Libre3Strings.libre3_switch_refused_not_ready
            PromotionRejectReason.STAGING_NO_RECENT_GLUCOSE -> Libre3Strings.libre3_switch_refused_no_recent
            PromotionRejectReason.STAGING_SENSOR_FAILED     -> Libre3Strings.libre3_switch_refused_failed
        }
    }
}
