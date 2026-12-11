package app.aaps.plugins.source

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * When the iPhone host may open Bluetooth. Runs on the JVM host and on the iOS simulator.
 * No test name may contain a comma.
 */
class Libre3IosStartPolicyTest {

    @Test
    fun aStoppedPluginDoesNotConnect() {
        assertFalse(Libre3IosStartPolicy.mayConnect(pluginStarted = false, tablesBlockedReason = null, hasStoredSensor = true))
    }

    @Test
    fun missingPairingFilesDoNotConnect() {
        assertFalse(Libre3IosStartPolicy.mayConnect(pluginStarted = true, tablesBlockedReason = "phone_cert.bin", hasStoredSensor = true))
    }

    @Test
    fun noStoredSensorDoesNotConnect() {
        assertFalse(Libre3IosStartPolicy.mayConnect(pluginStarted = true, tablesBlockedReason = null, hasStoredSensor = false))
    }

    @Test
    fun aStartedPluginWithFilesAndASensorMayConnect() {
        assertTrue(Libre3IosStartPolicy.mayConnect(pluginStarted = true, tablesBlockedReason = null, hasStoredSensor = true))
    }

    @Test
    fun aLeaseThatJustEndedAsksAgainOnlyWhenTheSessionIsDown() {
        assertTrue(Libre3IosStartPolicy.reconnectAfterLease(wasLentOut = true, lentOutNow = false, sessionUp = false))
        assertFalse(Libre3IosStartPolicy.reconnectAfterLease(wasLentOut = true, lentOutNow = false, sessionUp = true))
        assertFalse(Libre3IosStartPolicy.reconnectAfterLease(wasLentOut = false, lentOutNow = false, sessionUp = false))
        assertFalse(Libre3IosStartPolicy.reconnectAfterLease(wasLentOut = true, lentOutNow = true, sessionUp = false))
    }
}
