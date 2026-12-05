package app.aaps.pump.omnipod.o5ctl.comm

import app.aaps.pump.omnipod.dashctl.comm.session.PodSessionRules
import app.aaps.pump.omnipod.dashctl.pod.definition.AlertConfiguration
import app.aaps.pump.omnipod.dashctl.session.DashAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashExpirationAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashLowReservoirAlertSettings
import app.aaps.pump.omnipod.dashctl.session.DashPodState
import app.aaps.pump.omnipod.dashctl.session.DashPodStateManager
import app.aaps.pump.omnipod.dashctl.session.DashPodStateStore
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupChannel
import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupCommands
import app.aaps.pump.omnipod.o5ctl.pod.util.buildO5ExpirationAlerts
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * What [O5PodLink] tells the `dashctl` pump besides the pairing (step 7 of the O5 port): the bolus
 * format and the activation steps of milos/o5 `O5PumpPlugin` and `O5PodActivation`.
 */
class O5PodLinkPumpRulesTest {

    private class MemoryStore : DashPodStateStore {
        var saved: DashPodState? = null
        override fun load(): DashPodState? = saved
        override fun save(state: DashPodState) {
            saved = state
        }

        override fun clear() {
            saved = null
        }
    }

    private val nowMs = 1_764_633_600_999L
    private val podLink = O5PodLink(NoLogger, DashPodStateManager(MemoryStore()), platformP256Crypto(), now = { nowMs })

    @Test
    fun everyBolusUsesTheO5FormatWithAPulseEveryTwoSeconds() {
        assertTrue(podLink.usesO5BolusFormat)
        assertEquals(16.toByte(), PodSessionRules.O5_BOLUS_DELAY_BETWEEN_PULSES_EIGHTH_SECONDS)
    }

    @Test
    fun theActivationStepsSendTheAidSetupBatchOnTheGivenSessionWithThePhoneClock() {
        val sent = mutableListOf<Pair<ByteArray, String>>()
        val steps = assertNotNull(podLink.activationSteps { payload, prefix -> sent += payload to prefix; ByteArray(0) })

        steps.sendAidSetup()

        val expected = mutableListOf<Pair<ByteArray, String>>()
        O5AidSetupCommands.send(O5AidSetupChannel { payload, prefix -> expected += payload to prefix; ByteArray(0) }, nowMs)
        assertEquals(expected.size, sent.size)
        expected.zip(sent).forEach { (want, got) ->
            assertContentEquals(want.first, got.first)
            assertEquals(want.second, got.second)
        }
    }

    @Test
    fun aFailedAidSetupCommandStopsTheBatch() {
        var calls = 0
        val steps = assertNotNull(podLink.activationSteps { _, _ -> calls++; throw IllegalStateException("answer lost") })

        assertFailsWith<IllegalStateException> { steps.sendAidSetup() }
        assertEquals(1, calls)
    }

    @Test
    fun theExpirationAlertsAreTheO5Ones() {
        val steps = assertNotNull(podLink.activationSteps { _, _ -> ByteArray(0) })
        val expiry = nowMs + 80 * 3_600_000L

        val alerts = steps.expirationAlerts(expiry, nowMs, reminderHours = 4L, alarmHours = 2L)

        assertTrue(alerts.isNotEmpty())
    }

    private fun settings(reminder: Boolean, alarm: Boolean, low: Boolean) = DashAlertSettings(
        expiration = DashExpirationAlertSettings(reminderEnabled = reminder, reminderHours = 9, alarmEnabled = alarm, alarmHours = 7),
        lowReservoir = DashLowReservoirAlertSettings(enabled = low, units = 10),
    )

    private fun List<AlertConfiguration>.bytes(): List<String> = map { it.encoded.toHexString() }

    @Test
    fun theAlertUpdateIsTheO5ExpirationAlertsThenTheLowReservoirAlert() {
        val expiry = nowMs + 50 * 3_600_000L + 123_456L

        val alerts = assertNotNull(podLink.alertConfigurations(settings(reminder = true, alarm = true, low = true), expiry, nowMs))

        // milos/o5 O5PumpPlugin.updateAlertConfiguration: buildO5ExpirationAlerts + LOW_RESERVOIR.
        // The type is the high nibble of the first byte: EXPIRATION 7, EXPIRATION_IMMINENT 2,
        // USER_SET_EXPIRATION 3, LOW_RESERVOIR 4.
        assertEquals(listOf(7, 2, 3, 4), alerts.map { (it.encoded[0].toInt() shr 4) and 0x0f })
        assertEquals(buildO5ExpirationAlerts(expiry, nowMs, 9L, 7L, NoLogger).bytes(), alerts.dropLast(1).bytes())
        // LOW_RESERVOIR, enabled, volume trigger, no duration, 100 (10 U x 10), repetition XXX, four bips.
        assertEquals("4c0000640102", alerts.last().encoded.toHexString())
    }

    @Test
    fun aTurnedOffReminderAndAlarmArePassedAsNoHoursAsUpstream() {
        val expiry = nowMs + 50 * 3_600_000L

        val alerts = assertNotNull(podLink.alertConfigurations(settings(reminder = false, alarm = false, low = false), expiry, nowMs))

        assertEquals(buildO5ExpirationAlerts(expiry, nowMs, null, null, NoLogger).bytes(), alerts.dropLast(1).bytes())
        // Bit 3 of the first byte is "enabled": every alert is sent turned off.
        assertTrue(alerts.none { (it.encoded[0].toInt() and 0x08) != 0 }, "every alert is sent turned off")
        assertEquals("440000640102", alerts.last().encoded.toHexString())
    }
}
