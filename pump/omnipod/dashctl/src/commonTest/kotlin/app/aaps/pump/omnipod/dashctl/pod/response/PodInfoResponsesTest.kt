package app.aaps.pump.omnipod.dashctl.pod.response

import app.aaps.pump.omnipod.dashctl.comm.session.ResponseUtil
import app.aaps.pump.omnipod.dashctl.pod.definition.AlarmType
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs

/**
 * Status pages 1 and 5, with the byte vectors of milos/o5 `InMemoryO5PodStateManagerTest`. Runs on the
 * JVM and on the iOS simulator.
 */
class PodInfoResponsesTest {

    private val activationTime = byteArrayOf(
        0x02, 0x11, 0x05,
        0x14,
        0x00, 0x7D,
        0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00,
        0x07,
        0x0F,
        0x1A,
        0x09,
        0x1E
    )

    private val triggeredAlerts = byteArrayOf(
        0x02, 0x13, 0x01,
        0x00, 0x00,
        0x00, 0x00,
        0x00, 0x0A,
        0x00, 0x00,
        0x00, 0x00,
        0x00, 0x78,
        0x00, 0x00,
        0x00, 0x00,
        0x01, 0x2C
    )

    @Test
    fun `page 5 reads the fault and the activation date`() {
        val response = assertIs<PodInfoActivationTimeResponse>(ResponseUtil.parseResponse(activationTime))
        assertEquals(AlarmType.ALARM_OCCLUDED, response.faultEventCode)
        assertEquals(125.toShort(), response.faultTime)
        assertEquals(listOf(7, 15, 26, 9, 30), listOf(response.month, response.day, response.year, response.hour, response.minute))
        assertEquals(ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_5, response.statusResponseType)
    }

    @Test
    fun `page 1 reads one value per alert slot in index order`() {
        val response = assertIs<PodInfoTriggeredAlertsResponse>(ResponseUtil.parseResponse(triggeredAlerts))
        assertEquals(
            mapOf(
                AlertType.AUTO_OFF to 0.toShort(),
                AlertType.MULTI_COMMAND to 10.toShort(),
                AlertType.EXPIRATION_IMMINENT to 0.toShort(),
                AlertType.USER_SET_EXPIRATION to 0.toShort(),
                AlertType.LOW_RESERVOIR to 120.toShort(),
                AlertType.SUSPEND_IN_PROGRESS to 0.toShort(),
                AlertType.SUSPEND_ENDED to 0.toShort(),
                AlertType.EXPIRATION to 300.toShort(),
            ),
            response.alertActivations
        )
        assertEquals(ResponseType.StatusResponseType.STATUS_RESPONSE_PAGE_1, response.statusResponseType)
    }

    @Test
    fun `a slot value with the high bit set reads as a negative short as ByteBuffer does`() {
        val bytes = triggeredAlerts.copyOf().also {
            it[19] = 0x80.toByte()
            it[20] = 0x01
        }
        val response = assertIs<PodInfoTriggeredAlertsResponse>(ResponseUtil.parseResponse(bytes))
        assertEquals((-32767).toShort(), response.alertActivations[AlertType.EXPIRATION])
    }

    @Test
    fun `the pulse log pages still throw as before`() {
        for (page in listOf(0x03, 0x50, 0x51, 0x06, 0x46)) {
            assertFailsWith<UnsupportedOperationException>("page $page") {
                ResponseUtil.parseResponse(byteArrayOf(0x02, 0x10, page.toByte()) + ByteArray(20))
            }
        }
    }
}
