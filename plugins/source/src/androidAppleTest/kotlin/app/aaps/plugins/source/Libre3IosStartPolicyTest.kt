package app.aaps.plugins.source

import app.aaps.plugins.libre3.nfc.Libre3NfcFailure
import kotlin.test.Test
import kotlin.test.assertEquals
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

    @Test
    fun aStoredScanWhileThePluginIsOnResetsIngestAndReconnects() {
        var resets = 0
        var reconnects = 0
        val stored = Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 0)
        Libre3IosScanFollowUp.onStoredSensor(
            pluginStarted = true,
            outcome = stored,
            resetIngest = { resets += 1 },
            reconnect = { reconnects += 1 },
        )
        assertEquals(1, resets)
        assertEquals(1, reconnects)
    }

    @Test
    fun aStoredScanWhileThePluginIsOffStartsANewEpochAndDoesNotConnect() {
        var resets = 0
        var reconnects = 0
        Libre3IosScanFollowUp.onStoredSensor(
            pluginStarted = false,
            outcome = Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 0),
            resetIngest = { resets += 1 },
            reconnect = { reconnects += 1 },
        )
        assertEquals(1, resets)
        assertEquals(0, reconnects)

        Libre3IosScanFollowUp.onStoredSensor(
            pluginStarted = false,
            outcome = Libre3NfcScanOutcome.Failed(Libre3NfcFailure.LINK_LOST),
            resetIngest = { resets += 1 },
            reconnect = { reconnects += 1 },
        )
        assertEquals(1, resets)
        assertEquals(0, reconnects)
    }
}
