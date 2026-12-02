package app.aaps.pump.omnipod.dashctl.comm.session

import app.aaps.pump.omnipod.dashctl.comm.exceptions.CouldNotParseResponseException
import app.aaps.pump.omnipod.dashctl.pod.response.AlarmStatusResponse
import app.aaps.pump.omnipod.dashctl.pod.response.DefaultStatusResponse
import app.aaps.pump.omnipod.dashctl.pod.response.NakResponse
import app.aaps.pump.omnipod.dashctl.pod.response.PodInfoActivationTimeResponse
import app.aaps.pump.omnipod.dashctl.pod.response.PodInfoTriggeredAlertsResponse
import app.aaps.pump.omnipod.dashctl.pod.response.Response
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType
import app.aaps.pump.omnipod.dashctl.pod.response.SetUniqueIdResponse
import app.aaps.pump.omnipod.dashctl.pod.response.VersionResponse
import app.aaps.pump.omnipod.dashctl.pod.util.byValue

/**
 * Port of the Android `app.aaps.pump.omnipod.common.bledriver.comm.session.ResponseUtil`, on the
 * `dashctl` pod responses (ported from the Android ones with their tests). Same choices as
 * Android, page for page.
 *
 * Pages 1 ([PodInfoTriggeredAlertsResponse]) and 5 ([PodInfoActivationTimeResponse]) are read as in
 * milos/o5 (Omnipod 5 reads them). The pulse log pages 3, 80 and 81, also read on milos/o5, still
 * throw here: they are a Dash change that O5 does not need (open question Q5 of the O5 port plan).
 * Pages 6 and 70 throw as before (milos/o5 removed them from `ResponseType`, so there they read as
 * unknown and throw `CouldNotParseResponseException`).
 */
object ResponseUtil {

    @Throws(CouldNotParseResponseException::class, UnsupportedOperationException::class)
    fun parseResponse(payload: ByteArray): Response {
        return when (byValue(payload[0], ResponseType.UNKNOWN)) {
            ResponseType.ACTIVATION_RESPONSE        -> parseActivationResponse(payload)
            ResponseType.DEFAULT_STATUS_RESPONSE    -> DefaultStatusResponse(payload)
            ResponseType.ADDITIONAL_STATUS_RESPONSE -> parseAdditionalStatusResponse(payload)
            ResponseType.NAK_RESPONSE               -> NakResponse(payload)
            ResponseType.UNKNOWN                    -> throw CouldNotParseResponseException("Unrecognized message type: ${payload[0]}")
        }
    }

    @Throws(CouldNotParseResponseException::class)
    private fun parseActivationResponse(payload: ByteArray): Response {
        return when (byValue(payload[1], ResponseType.ActivationResponseType.UNKNOWN)) {
            ResponseType.ActivationResponseType.GET_VERSION_RESPONSE   -> VersionResponse(payload)
            ResponseType.ActivationResponseType.SET_UNIQUE_ID_RESPONSE -> SetUniqueIdResponse(payload)
            ResponseType.ActivationResponseType.UNKNOWN                -> throw CouldNotParseResponseException("Unrecognized activation response type: ${payload[1]}")
        }
    }

    @Throws(CouldNotParseResponseException::class, UnsupportedOperationException::class)
    private fun parseAdditionalStatusResponse(payload: ByteArray): Response {
        return when (byValue(payload[2], ResponseType.StatusResponseType.UNKNOWN)) {
            ResponseType.StatusResponseType.DEFAULT_STATUS_RESPONSE -> DefaultStatusResponse(payload) // Unreachable; this response type is only used for requesting a default status response
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_1  -> PodInfoTriggeredAlertsResponse(payload)
            ResponseType.StatusResponseType.ALARM_STATUS            -> AlarmStatusResponse(payload)
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_3  -> throw UnsupportedOperationException("Status response page 3 is not (yet) implemented")
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_5  -> PodInfoActivationTimeResponse(payload)
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_6  -> throw UnsupportedOperationException("Status response page 6 is not (yet) implemented")
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_70 -> throw UnsupportedOperationException("Status response page 70 is not (yet) implemented")
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_80 -> throw UnsupportedOperationException("Status response page 80 is not (yet) implemented")
            ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_81 -> throw UnsupportedOperationException("Status response page 81 is not (yet) implemented")
            ResponseType.StatusResponseType.UNKNOWN                 -> throw CouldNotParseResponseException("Unrecognized additional status response type: ${payload[2]}")
        }
    }
}
