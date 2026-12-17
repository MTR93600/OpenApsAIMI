package app.aaps.plugins.source

import app.aaps.core.interfaces.source.SensorSlot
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
    fun aStoredScanWhileThePluginIsOffResetsIngestAndDoesNotConnect() {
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
    }

    @Test
    fun aFailedScanDoesNotResetOrConnect() {
        var calls = 0
        Libre3IosScanFollowUp.onStoredSensor(
            pluginStarted = true,
            outcome = Libre3NfcScanOutcome.Failed(Libre3NfcFailure.LINK_LOST),
            resetIngest = { calls += 1 },
            reconnect = { calls += 1 },
        )
        assertEquals(0, calls)
    }

    @Test
    fun aPreSoakScanDoesNotResetTheCurrentSensor() {
        var staging = 0
        val stored = Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 0)
        Libre3IosScanFollowUp.onStoredStaging(
            pluginStarted = true,
            outcome = stored,
            sameAsProduction = false,
            reconnectStaging = { staging += 1 },
        )
        assertEquals(1, staging)
        staging = 0
        Libre3IosScanFollowUp.onStoredStaging(
            pluginStarted = false,
            outcome = stored,
            sameAsProduction = false,
            reconnectStaging = { staging += 1 },
        )
        Libre3IosScanFollowUp.onStoredStaging(
            pluginStarted = true,
            outcome = stored,
            sameAsProduction = true,
            reconnectStaging = { staging += 1 },
        )
        Libre3IosScanFollowUp.onStoredStaging(
            pluginStarted = true,
            outcome = Libre3NfcScanOutcome.Failed(Libre3NfcFailure.SAME_SENSOR_OTHER_SLOT),
            sameAsProduction = false,
            reconnectStaging = { staging += 1 },
        )
        assertEquals(0, staging)
    }

    @Test
    fun aStoppedPluginShowsSavedAndAPreSoakOfTheCurrentSensorIsRefused() {
        val saved = libre3ScanAside(
            slot = SensorSlot.PRODUCTION,
            pluginStarted = false,
            stored = true,
            sameAsProduction = false,
        )
        assertEquals(Libre3ScanAside.SENSOR_SAVED, saved)
        val stopped = libre3ScanAside(
            slot = SensorSlot.STAGING,
            pluginStarted = false,
            stored = true,
            sameAsProduction = true,
        )
        assertEquals(Libre3ScanAside.PLUGIN_STOPPED, stopped)
        val same = libre3ScanAside(
            slot = SensorSlot.STAGING,
            pluginStarted = true,
            stored = true,
            sameAsProduction = true,
        )
        assertEquals(Libre3ScanAside.STAGING_IS_PRODUCTION, same)
        assertEquals(
            null,
            libre3ScanAside(SensorSlot.PRODUCTION, pluginStarted = true, stored = true, sameAsProduction = false),
        )
    }

    @Test
    fun theSameSensorMatchesSerialOrAddress() {
        assertTrue(libre3SameSensor("ABC", "aa:bb", "abc", "00:11"))
        assertTrue(libre3SameSensor("ABC", "AA:BB", "zzz", "aa:bb"))
        assertFalse(libre3SameSensor("ABC", "AA:BB", "zzz", "00:11"))
        assertFalse(libre3HeldByOtherSlot("abc", null))
    }

    @Test
    fun theOtherSlotBlocksTheSameSerial() {
        assertTrue(libre3HeldByOtherSlot("0D00012ABC", "0d00012abc"))
        assertFalse(libre3HeldByOtherSlot("0D00012ABC", "0D00012DEF"))
        assertFalse(libre3HeldByOtherSlot("0D00012ABC", null))
        assertFalse(libre3HeldByOtherSlot("0D00012ABC", "  "))
        assertFalse(libre3HeldByOtherSlot("  ", "0D00012ABC"))
    }
}
