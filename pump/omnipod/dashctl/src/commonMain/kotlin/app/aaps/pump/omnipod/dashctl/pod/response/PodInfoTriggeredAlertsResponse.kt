package app.aaps.pump.omnipod.dashctl.pod.response

import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import app.aaps.pump.omnipod.dashctl.pod.response.ResponseType.StatusResponseType

/**
 * Status page 1: for each [AlertType] slot, the pod time (minutes since activation) when that alert
 * went off and was not acknowledged, or 0 when it never went off. One 16-bit value per slot, in the
 * order of [AlertType.index], after an unknown 16-bit word.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../PodInfoTriggeredAlertsResponse.kt` (itself from
 * OmnipodKit `PodInfoTriggeredAlerts.swift`), same offsets: they index the whole answer, with the
 * message type and length first. `ByteBuffer.wrap(...).short` is written by hand, same value.
 */
class PodInfoTriggeredAlertsResponse(
    encoded: ByteArray
) : AdditionalStatusResponseBase(StatusResponseType.STATUS_RESPONSE_PAGE_1, encoded) {

    val messageType: Byte = encoded[0]
    val messageLength: Short = (encoded[1].toInt() and 0xff).toShort()
    val additionalStatusResponseType: Byte = encoded[2]
    val unknownWord: Short = shortAt(encoded, 3)
    val alertActivations: Map<AlertType, Short> = AlertType.entries
        .filter { it != AlertType.UNKNOWN }
        .sortedBy { it.index }
        .mapIndexed { i, slot -> slot to shortAt(encoded, 5 + 2 * i) }
        .toMap()

    override fun toString(): String =
        "PodInfoTriggeredAlertsResponse(messageType=$messageType, messageLength=$messageLength, " +
            "additionalStatusResponseType=$additionalStatusResponseType, unknownWord=$unknownWord, " +
            "alertActivations=$alertActivations)"

    private companion object {

        fun shortAt(bytes: ByteArray, offset: Int): Short =
            (((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)).toShort()
    }
}
