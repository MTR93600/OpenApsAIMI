package app.aaps.pump.medtrum.comm.packets

import app.aaps.core.data.model.TE
import app.aaps.pump.medtrum.MedtrumTestBase
import app.aaps.pump.medtrum.comm.enums.AlarmSetting
import app.aaps.pump.medtrum.comm.enums.BasalType
import app.aaps.pump.medtrum.extension.toInt
import app.aaps.pump.medtrum.util.MedtrumTimeUtil
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.anyOrNull
import org.mockito.kotlin.eq
import org.mockito.kotlin.never
import org.mockito.kotlin.verify

class ActivatePacketTest : MedtrumTestBase() {

    val medtrumTimeUtil = MedtrumTimeUtil { dateUtil.now() }

    /** Test packet specific behavior */

    @Test fun getRequestGivenPacketWhenValuesSetThenReturnCorrectByteArray() {
        // Inputs
        medtrumPump.desiredPatchExpiration = true
        medtrumPump.desiredAlarmSetting = AlarmSetting.BEEP_ONLY
        medtrumPump.desiredDailyMaxInsulin = 40
        medtrumPump.desiredDailyMaxInsulin = 180

        val basalProfile = byteArrayOf(3, 16, 14, 0, 0, 1, 2, 12, 12, 12)

        // Call
        val packet = ActivatePacket(medtrumPump, basalProfile = basalProfile)
        val result = packet.getRequest()

        // Expected values
        val expectedByteArray = byteArrayOf(18, 0, 12, 1, 6, 0, 0, 30, 32, 3, 16, 14, 0, 0, 1, 3, 16, 14, 0, 0, 1, 2, 12, 12, 12)
        assertThat(result.contentToString()).isEqualTo(expectedByteArray.contentToString())
    }

    // The TDD of today, in steps of 0.05 patch units, at bytes 12-13. The case these pin: with U200 the
    // TDD was sent in U, the patch counted twice the insulin of today and stopped at once.

    private fun tddSentToThePatch(tddToday: Double, concentration: Double): Int {
        val request = ActivatePacket(
            medtrumPump,
            byteArrayOf(3, 16, 14, 0, 0, 1, 2, 12, 12, 12),
            tddToday = tddToday,
            concentration = concentration
        ).getRequest()
        return request.copyOfRange(12, 14).toInt()
    }

    @Test fun withU100TheTddOfTodayIsSentAsItIs() {
        assertThat(tddSentToThePatch(tddToday = 50.0, concentration = 1.0)).isEqualTo(1000)
    }

    @Test fun withU200TheTddOfTodayIsSentInPatchUnits() {
        assertThat(tddSentToThePatch(tddToday = 50.0, concentration = 2.0)).isEqualTo(500)
    }

    @Test fun withU50TheTddOfTodayIsSentInPatchUnits() {
        // Sent in U, the count of the patch was too low and the daily maximum let more insulin through
        assertThat(tddSentToThePatch(tddToday = 50.0, concentration = 0.5)).isEqualTo(2000)
    }

    /**
     * The field holds two bytes. A larger number kept the low byte of each place, so 65536 steps
     * went out as 0 and told the patch that no insulin had been given today. It now says the most
     * the field can hold.
     */
    @Test fun aTddThatIsTooLargeForTheFieldIsHeldAtTheLargestItCanSay() {
        // 3276.8 U is 65536 steps: one over the field. It came out as 0.
        assertThat(tddSentToThePatch(tddToday = 3276.8, concentration = 1.0)).isEqualTo(ActivatePacket.MAX_TWO_BYTE_STEPS)
        // Just inside is untouched.
        assertThat(tddSentToThePatch(tddToday = 3276.75, concentration = 1.0)).isEqualTo(65_535)
    }

    /** A dose cannot be below zero, and a negative one would come out as a very large number. */
    @Test fun aTddBelowZeroIsSentAsZero() {
        assertThat(tddSentToThePatch(tddToday = -5.0, concentration = 1.0)).isEqualTo(0)
    }

    @Test fun theTddOfTodayIsRoundedToTheNearestStep() {
        // 12.35 / 0.05 is 246.99999999999997 in floating point
        assertThat(tddSentToThePatch(tddToday = 12.35, concentration = 1.0)).isEqualTo(247)
    }

    @Test fun withNoTddOfTodayZeroIsSent() {
        // The caller gives 0.0 when the database has no TDD of today
        assertThat(tddSentToThePatch(tddToday = 0.0, concentration = 2.0)).isEqualTo(0)
    }

    @Test fun handleResponseGivenPacketWhenValuesSetThenReturnCorrectValues() {
        // Inputs
        medtrumPump.desiredPatchExpiration = true
        medtrumPump.desiredAlarmSetting = AlarmSetting.BEEP_ONLY
        medtrumPump.desiredDailyMaxInsulin = 40
        medtrumPump.desiredDailyMaxInsulin = 180

        val basalProfile = byteArrayOf(3, 16, 14, 0, 0, 1, 2, 12, 12, 12)
        val response = byteArrayOf(26, 18, 19, 1, 0, 0, 41, 0, 0, 0, -104, 91, 28, 17, 1, 30, 0, 1, 0, 41, 0, -104, 91, 28, 17)

        // Call
        val packet = ActivatePacket(medtrumPump, basalProfile = basalProfile)
        val result = packet.handleResponse(response)

        // Expected values
        val expectedPatchId = 41L
        val expectedTime = 1675605528000L
        val expectedBasalType = BasalType.STANDARD
        val expectedBasalRate = 1.5
        val expectedBasalSequence = 1
        val expectedBasalPatchId = 41L
        val expectedBasalStart = 1675605528000L

        assertThat(result).isTrue()
        assertThat(medtrumPump.patchId).isEqualTo(expectedPatchId)
        assertThat(medtrumPump.lastTimeReceivedFromPump).isEqualTo(expectedTime)
        assertThat(medtrumPump.lastBasalType).isEqualTo(expectedBasalType)
        assertThat(medtrumPump.lastBasalRate).isWithin(0.01).of(expectedBasalRate)
        assertThat(medtrumPump.lastBasalSequence).isEqualTo(expectedBasalSequence)
        assertThat(medtrumPump.lastBasalPatchId).isEqualTo(expectedBasalPatchId)
        assertThat(medtrumPump.lastBasalStartTime).isEqualTo(expectedBasalStart)
        assertThat(medtrumPump.actualBasalProfile).isEqualTo(basalProfile)
    }

    // The answer of the patch with patch id 41 and the patch time 1675605528000
    private val activateAnswer = byteArrayOf(26, 18, 19, 1, 0, 0, 41, 0, 0, 0, -104, 91, 28, 17, 1, 30, 0, 1, 0, 41, 0, -104, 91, 28, 17)

    @Test fun theNewPatchIsRegisteredWithTheTimeOfThePatch() = runTest {
        // The phone handles the answer some seconds after the start of the patch. With the phone time the site
        // change did not have the start time that the patch gives later.
        ActivatePacket(medtrumPump, byteArrayOf()).handleResponse(activateAnswer)

        assertThat(medtrumPump.patchStartTime).isEqualTo(1675605528000L)
        verify(pumpSync).insertTherapyEventIfNewWithTimestamp(eq(1675605528000L), eq(TE.Type.CANNULA_CHANGE), anyOrNull(), anyOrNull(), any(), any())
        verify(pumpSync).insertTherapyEventIfNewWithTimestamp(eq(1675605528000L), eq(TE.Type.INSULIN_CHANGE), anyOrNull(), anyOrNull(), any(), any())
    }

    @Test fun aPatchAlreadyRegisteredByANotificationIsNotRegisteredAgain() = runTest {
        // A notification came before the answer was complete and registered the patch with its start time.
        // A second registration stored the site change and the insulin change twice.
        medtrumPump.patchId = 41L
        medtrumPump.currentSequenceNumber = 3

        val result = ActivatePacket(medtrumPump, byteArrayOf()).handleResponse(activateAnswer)

        assertThat(result).isTrue()
        verify(pumpSync, never()).insertTherapyEventIfNewWithTimestamp(any(), any(), anyOrNull(), anyOrNull(), any(), any())
        assertThat(medtrumPump.currentSequenceNumber).isEqualTo(3)
    }

    @Test fun handleResponseGivenResponseWhenMessageTooShortThenResultFalse() {
        // Inputs
        val response = byteArrayOf(26, 18, 19, 1, 0, 0, 41, 0, 0, 0, -104, 91, 28, 17, 1, 30, 0, 1, 0, 41, 0, -104, 91, 28)

        // Call
        val packet = ActivatePacket(medtrumPump, byteArrayOf())
        val result = packet.handleResponse(response)

        // Expected values
        assertThat(result).isFalse()
    }
}
