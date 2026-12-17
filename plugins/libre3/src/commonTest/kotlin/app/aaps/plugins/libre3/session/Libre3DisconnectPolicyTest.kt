package app.aaps.plugins.libre3.session

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Ending a session must never reach the sensor's command channel. A sensor that is told to stop
 * cannot be started again, so no reason at all may unlock that write.
 */
class Libre3DisconnectPolicyTest {

    @Test
    fun `no reason ever allows a command to be written to the sensor`() {
        for (reason in Libre3DisconnectPolicy.Reason.entries) {
            assertFalse(Libre3DisconnectPolicy.mayWriteSensorCommand(reason))
        }
    }

    @Test
    fun everyReasonMayDropTheLinkWhichIsTheOnlyAllowedAction() {
        for (reason in Libre3DisconnectPolicy.Reason.entries) {
            assertTrue(Libre3DisconnectPolicy.mayDropLink(reason))
        }
    }
}
