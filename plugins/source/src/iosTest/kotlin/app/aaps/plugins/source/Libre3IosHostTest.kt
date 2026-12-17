package app.aaps.plugins.source

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.source.SensorSlot
import app.aaps.plugins.libre3.Libre3Platform
import app.aaps.plugins.libre3.gatt.Libre3GattClient
import app.aaps.plugins.libre3.identity.Libre3SensorPrefs
import app.aaps.plugins.libre3.nfc.Libre3NfcFailure
import app.aaps.plugins.source.compose.Libre3ScanNotice
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The iPhone host must not open Bluetooth while it is being built, and Libre 3 must not be the
 * default BG source.
 *
 * The platform factory is replaced, so `Libre3IosPlatform` is never constructed. That class opens
 * a `CBCentralManager`.
 */
class Libre3IosHostTest {

    private var platformCalls = 0

    private val host = Libre3IosHost(aapsLogger = SilentLogger).apply {
        platformFactory = {
            platformCalls += 1
            FakePlatform
        }
        nfcHook = { Libre3IosNfc.hook }
    }

    @AfterTest
    fun clearHook() {
        Libre3IosNfc.hook = null
    }

    @Test
    fun constructingTheHostDoesNotBuildThePlatform() {
        assertFalse(host.platformBuilt)
        assertEquals(0, platformCalls)
        assertFalse(host.isDefaultBgSource)
        assertEquals(SourceStrings.libre3_ios_caution, host.platformNote)
        assertFalse(host.isPluginStarted())
    }

    @Test
    fun thePlatformIsBuiltOnceWhenThePluginAsks() {
        val first = host.ensurePlatform()
        val second = host.ensurePlatform()
        assertSame(FakePlatform, first)
        assertSame(first, second)
        assertEquals(1, platformCalls)
        assertTrue(host.platformBuilt)
    }

    @Test
    fun readingStatusDoesNotBuildThePlatform() {
        host.readStatus(nowMs = 1_700_000_000_000L)
        assertFalse(host.platformBuilt)
        assertEquals(0, platformCalls)
    }

    @Test
    fun theHostInstallsTheNfcAdapterAndDoesNotOpenBluetooth() {
        val hook = Libre3IosNfc.hook
        if (hook !is Libre3IosNfcAdapter) error("NFC adapter was not installed")
        assertFalse(host.platformBuilt)
        assertEquals(0, platformCalls)
        host.startNfcScan()
        assertTrue(host.scanNotice.value is Libre3ScanNotice.Failed)
        assertFalse(host.platformBuilt)
    }

    @Test
    fun aScanWithNoReaderSaysWhyInsteadOfDoingNothing() {
        Libre3IosNfc.hook = null

        host.startNfcScan()

        val notice = host.scanNotice.value
        assertTrue(notice is Libre3ScanNotice.Failed)
        assertEquals(SourceStrings.libre3_ios_nfc_unavailable, notice.text)
    }

    @Test
    fun aReaderThatRefusesAtTheTapSaysWhy() {
        Libre3IosNfc.hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = false)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) =
                error("a reader that says it cannot scan must not be asked to")
        }

        host.startNfcScan()

        assertTrue(host.scanNotice.value is Libre3ScanNotice.Failed)
    }

    @Test
    fun theShownSlotFollowsTheHost() {
        assertEquals(SensorSlot.PRODUCTION, host.scanSlot.value)
        host.chooseScanSlot(SensorSlot.STAGING)
        assertEquals(SensorSlot.STAGING, host.scanSlot.value)
        host.chooseScanSlot(SensorSlot.PRODUCTION)
        assertEquals(SensorSlot.PRODUCTION, host.scanSlot.value)
    }

    @Test
    fun aPluggedInHookCanScan() {
        var scans = 0
        Libre3IosNfc.hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = true)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) {
                scans += 1
                onFinished(Libre3NfcScanOutcome.Failed(Libre3NfcFailure.LINK_LOST))
            }
        }
        host.startNfcScan()
        assertEquals(1, scans)
        assertTrue(host.scanNotice.value is Libre3ScanNotice.Failed)
    }

    @Test
    fun aStoredScanStartsANewEpochEvenWhileThePluginIsOffAndReconnectsOnlyWhenOn() {
        var resets = 0
        var reconnects = 0
        host.onResetIngest = { resets += 1 }
        host.onReconnect = { reconnects += 1 }
        Libre3IosNfc.hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = true)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) {
                onFinished(Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 0))
            }
        }
        host.startNfcScan()
        assertEquals(1, resets)
        assertEquals(0, reconnects)
        host.markStarted()
        host.startNfcScan()
        assertEquals(2, resets)
        assertEquals(1, reconnects)
        assertFalse(host.platformBuilt)
    }

    @Test
    fun aPreSoakScanDoesNotResetOrReconnectTheCurrentSensor() {
        var resets = 0
        var reconnects = 0
        var staging = 0
        host.onResetIngest = { resets += 1 }
        host.onReconnect = { reconnects += 1 }
        host.onReconnectStaging = { staging += 1 }
        host.chooseScanSlot(SensorSlot.STAGING)
        host.markStarted()
        Libre3IosNfc.hook = object : Libre3NfcScanHook {
            override fun availability() = Libre3NfcAvailability(available = true)
            override fun startScan(onFinished: (Libre3NfcScanOutcome) -> Unit) {
                onFinished(Libre3NfcScanOutcome.Stored(serial = "0D00012ABC", generation = 1))
            }
        }
        host.startNfcScan()
        assertEquals(0, resets)
        assertEquals(0, reconnects)
        assertEquals(1, staging)
        assertFalse(host.platformBuilt)
    }
}

private object FakePlatform : Libre3Platform {
    override fun sensorPrefs(fileName: String): Libre3SensorPrefs = error("prefs not used")
    override fun gattClient(): Libre3GattClient = error("gatt not used")
}

/**
 * Swallows the lines the host writes. An iOS test has no Mockito, so this is written out by hand.
 * Same shape as the logger in `DexcomOnePlusIosHostTest`.
 */
private object SilentLogger : AAPSLogger {
    override fun debug(message: String) = Unit
    override fun debug(enable: Boolean, tag: LTag, message: String) = Unit
    override fun debug(tag: LTag, message: String) = Unit
    override fun debug(tag: LTag, accessor: () -> String) = Unit
    override fun debug(tag: LTag, format: String, vararg arguments: Any?) = Unit
    override fun warn(tag: LTag, message: String) = Unit
    override fun warn(tag: LTag, format: String, vararg arguments: Any?) = Unit
    override fun info(tag: LTag, message: String) = Unit
    override fun info(tag: LTag, format: String, vararg arguments: Any?) = Unit
    override fun error(tag: LTag, message: String) = Unit
    override fun error(tag: LTag, message: String, throwable: Throwable) = Unit
    override fun error(tag: LTag, format: String, vararg arguments: Any?) = Unit
    override fun error(message: String) = Unit
    override fun error(message: String, throwable: Throwable) = Unit
    override fun error(format: String, vararg arguments: Any?) = Unit
    override fun debug(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) = Unit
    override fun info(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) = Unit
    override fun warn(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) = Unit
    override fun error(className: String, methodName: String, lineNumber: Int, tag: LTag, message: String) = Unit
}
