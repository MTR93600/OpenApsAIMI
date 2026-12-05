package app.aaps.pump.omnipod.o5ctl.driver

import app.aaps.pump.omnipod.o5ctl.pod.command.aid.O5AidSetupChannel
import app.aaps.pump.omnipod.o5ctl.pod.util.buildO5ExpirationAlerts
import app.aaps.pump.omnipod.o5ctl.util.NoLogger
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

/**
 * [O5ActivationSteps], the O5 parts `dashctl` `DashActivation` calls: the AID setup goes to the channel
 * with the time of the phone clock, and the alerts are [buildO5ExpirationAlerts]. The order of the whole
 * activation is tested in `dashctl` (`DashActivationO5Test`). Runs on the JVM and on the iOS simulator.
 */
class O5ActivationStepsTest {

    @Test
    fun `the AID setup sends the 8 commands with the time of the phone clock`() {
        val sent = mutableListOf<String>()
        val channel = O5AidSetupChannel { payload, prefix ->
            sent += prefix
            if (sent.size == 1) assertContentEquals("SE255.2=1764633600".encodeToByteArray(), payload)
            ByteArray(0)
        }
        O5ActivationSteps(channel, { 1_764_633_600_000L }, NoLogger).sendAidSetup()
        assertEquals(listOf("ES255.2=", "3.2=", "3.1=", "3.9=", "3.7=", "ES2.1=", "ES2.1=", "ES2.1="), sent)
    }

    @Test
    fun `the expiration alerts are the O5 ones`() {
        val steps = O5ActivationSteps({ _, _ -> ByteArray(0) }, { 0L }, NoLogger)
        val expected = buildO5ExpirationAlerts(100 * HOUR_MS, HOUR_MS, 4, 8, NoLogger).map { it.encoded.toList() }
        assertEquals(expected, steps.expirationAlerts(100 * HOUR_MS, HOUR_MS, 4, 8).map { it.encoded.toList() })
    }

    private companion object {

        const val HOUR_MS = 3_600_000L
    }
}
