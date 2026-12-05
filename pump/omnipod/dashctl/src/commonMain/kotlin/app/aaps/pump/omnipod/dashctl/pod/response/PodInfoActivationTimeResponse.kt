package app.aaps.pump.omnipod.dashctl.pod.response

import app.aaps.pump.omnipod.dashctl.pod.definition.AlarmType
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType.StatusResponseType
import app.aaps.pump.omnipod.dashctl.pod.util.byValue

/**
 * Status page 5: the activation date and time of the pod, and the fault code and fault time (the same
 * fault values an [AlarmStatusResponse] carries, here also without an alarm status read). [year] is
 * the 2-digit value the pod sends (26 for 2026); the caller makes a full date of it.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../PodInfoActivationTimeResponse.kt` (itself from
 * OmnipodKit `PodInfoActivationTime.swift`), same offsets: they index the whole answer, with the
 * message type and length first. `ByteBuffer.wrap(...).short` is written by hand, same value.
 */
class PodInfoActivationTimeResponse(
    encoded: ByteArray
) : AdditionalStatusResponseBase(StatusResponseType.STATUS_RESPONSE_PAGE_5, encoded) {

    val messageType: Byte = encoded[0]
    val messageLength: Short = (encoded[1].toInt() and 0xff).toShort()
    val additionalStatusResponseType: Byte = encoded[2]
    val faultEventCode: AlarmType = byValue(encoded[3], AlarmType.UNKNOWN)
    val faultTime: Short = (((encoded[4].toInt() and 0xff) shl 8) or (encoded[5].toInt() and 0xff)).toShort()
    val month: Int = encoded[14].toInt() and 0xff
    val day: Int = encoded[15].toInt() and 0xff
    val year: Int = encoded[16].toInt() and 0xff
    val hour: Int = encoded[17].toInt() and 0xff
    val minute: Int = encoded[18].toInt() and 0xff

    override fun toString(): String =
        "PodInfoActivationTimeResponse(messageType=$messageType, messageLength=$messageLength, " +
            "additionalStatusResponseType=$additionalStatusResponseType, faultEventCode=$faultEventCode, " +
            "faultTime=$faultTime, month=$month, day=$day, year=$year, hour=$hour, minute=$minute)"
}
