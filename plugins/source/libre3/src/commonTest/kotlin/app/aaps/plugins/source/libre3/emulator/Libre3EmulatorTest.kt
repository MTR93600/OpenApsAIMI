package app.aaps.plugins.source.libre3.emulator

import app.aaps.plugins.source.libre3.ble.Libre3LinkListener
import app.aaps.plugins.source.libre3.ble.Libre3LinkState
import app.aaps.plugins.source.libre3.ble.Libre3SensorLink
import app.aaps.plugins.source.libre3.crypto.Libre3RandomSource
import app.aaps.plugins.source.libre3.identity.Libre3SensorStore
import app.aaps.plugins.source.libre3.identity.MemorySensorPrefs
import app.aaps.plugins.source.libre3.nfc.Libre3NfcConsent
import app.aaps.plugins.source.libre3.nfc.Libre3NfcOutcome
import app.aaps.plugins.source.libre3.nfc.Libre3NfcSession
import app.aaps.plugins.source.libre3.nfc.Libre3NfcUids
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.reconnect.Libre3ScanBudget
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The real NFC session, `Libre3SensorLink` and `Libre3BleSession` against the emulated Libre 3, in virtual time: the
 * first pairing, the readings after the warm-up, and the short reconnect after a lost link.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Libre3EmulatorTest {

    private class Listener : Libre3LinkListener {

        val readings = mutableListOf<Libre3GlucoseReading>()
        val statuses = mutableListOf<Libre3PatchStatus>()
        val stopped = mutableListOf<String>()

        override fun onGlucose(reading: Libre3GlucoseReading) {
            readings += reading
        }

        override fun onPatchStatus(status: Libre3PatchStatus) {
            statuses += status
        }

        override fun onStopped(reason: String) {
            stopped += reason
        }
    }

    private class Rig(val test: TestScope) {

        val now: () -> Long = { START + test.testScheduler.currentTime }
        val emulator = Libre3Emulator(scope = test.backgroundScope, clock = now, random = Random(1))
        val store = Libre3SensorStore(MemorySensorPrefs())
        val listener = Listener()
        val link = Libre3SensorLink(
            emulator.central, store, emulator.pairingBlocks, listener,
            timer = { delay(it) },
            random = Libre3RandomSource.secure(),
            firstPair = emulator.firstPair,
            now = now,
            timeSource = test.testScheduler.timeSource,
            dispatcher = StandardTestDispatcher(test.testScheduler)
        )

        /** The user holds the phone to the sensor and agrees. */
        suspend fun scan(): Libre3NfcOutcome.Stored {
            val tag = emulator.tag()
            val outcome = Libre3NfcSession(store, nowMs = now).scan(tag, Libre3NfcConsent(tag.id, activate = true))
            return assertIs<Libre3NfcOutcome.Stored>(outcome)
        }
    }

    private fun run(body: suspend TestScope.(Rig) -> Unit) = runTest {
        Libre3ScanBudget.reset()
        val rig = Rig(this)
        try {
            body(rig)
        } finally {
            rig.link.close()
        }
    }

    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun aNewSensorIsStartedByTheScanWithTheSerialAndTheWarmUp() = run { rig ->
        val result = rig.scan().result

        assertEquals(Libre3NfcUids.CMD_ACTIVATE, result.commandUsed)
        assertEquals(rig.emulator.serial, result.identity.serialNumber)
        assertEquals(Libre3Emulator.WARMUP_MINUTES, result.identity.warmupMinutes)
        assertEquals(Libre3Emulator.WEAR_MINUTES, result.identity.wearDurationMinutes)
        assertTrue(result.readyForBle)
        // A new sensor answers with no start time, so the phone time of the scan is the start.
        assertEquals(START, result.identity.activatedAtMs)
    }

    @Test
    fun theFirstPairingStoresAKeyAndReadingsComeAfterTheWarmUp() = run { rig ->
        rig.scan()
        assertNull(rig.store.loadSessionKeys().phase5RawKey)

        rig.link.connect()
        pass(30 * MINUTE)
        assertEquals(Libre3LinkState.STREAMING, rig.link.state.value)
        assertNotNull(rig.store.loadSessionKeys().phase5RawKey)
        // Only health messages in the warm-up.
        assertTrue(rig.listener.statuses.isNotEmpty())
        assertEquals(emptyList(), rig.listener.readings)

        rig.emulator.setGlucose(142)
        pass(40 * MINUTE)
        val readings = rig.listener.readings
        assertTrue(readings.size >= 5, "readings: ${readings.size}")
        assertTrue(readings.all { it.glucoseMgdl == 142 && it.actionable && it.dataQualityGood })
        assertTrue(readings.first().lifeCount >= Libre3Emulator.WARMUP_MINUTES)
        // One reading each minute, in order, none twice.
        assertEquals(readings.map { it.lifeCount }, readings.map { it.lifeCount }.distinct().sorted())
        assertEquals(emptyList(), rig.listener.stopped)
    }

    @Test
    fun aLostLinkComesBackWithTheShortReconnect() = run { rig ->
        rig.scan()
        rig.link.connect()
        pass(70 * MINUTE)
        val key = assertNotNull(rig.store.loadSessionKeys().phase5RawKey)
        val before = rig.listener.readings.size

        rig.emulator.setOutOfRange(true)
        pass(10 * MINUTE)
        rig.emulator.setOutOfRange(false)
        pass(10 * MINUTE)

        assertEquals(Libre3LinkState.STREAMING, rig.link.state.value)
        assertTrue(rig.listener.readings.size > before + 2, "readings: $before then ${rig.listener.readings.size}")
        // The same key: no new first pairing.
        assertTrue(key.contentEquals(rig.store.loadSessionKeys().phase5RawKey))
        assertEquals(emptyList(), rig.listener.stopped)
    }

    /** A new scan of the same sensor by this phone gives a new PIN; the key stays, and the short reconnect uses the PIN. */
    @Test
    fun aNewScanOfTheSameSensorKeepsTheKeyAndTheReadings() = run { rig ->
        rig.scan()
        rig.link.connect()
        pass(70 * MINUTE)
        val key = assertNotNull(rig.store.loadSessionKeys().phase5RawKey)
        val pin = assertNotNull(rig.store.loadIdentity()).blePin

        val result = rig.scan().result
        assertEquals(Libre3NfcUids.CMD_SWITCH_RECEIVER, result.commandUsed)
        assertTrue(!pin.contentEquals(result.identity.blePin))
        // A running sensor gives its own start time.
        assertEquals(START / 1000 * 1000 - 1000, result.identity.activatedAtMs)
        val before = rig.listener.readings.size
        rig.link.connect()
        pass(10 * MINUTE)

        assertTrue(key.contentEquals(rig.store.loadSessionKeys().phase5RawKey))
        assertTrue(rig.listener.readings.size > before + 2, "readings: $before then ${rig.listener.readings.size}")
        assertEquals(emptyList(), rig.listener.stopped)
    }

    /** A new sensor has its own key: the old one is dropped by the scan, and the new sensor is paired from the start. */
    @Test
    fun aNewSensorIsPairedFromTheStart() = run { rig ->
        rig.scan()
        rig.link.connect()
        pass(70 * MINUTE)
        val oldKey = assertNotNull(rig.store.loadSessionKeys().phase5RawKey)

        rig.emulator.newSensor()
        val result = rig.scan().result
        assertEquals(Libre3NfcUids.CMD_ACTIVATE, result.commandUsed)
        assertNull(rig.store.loadSessionKeys().phase5RawKey)
        rig.listener.readings.clear()
        rig.link.connect()
        pass(70 * MINUTE)

        val newKey = assertNotNull(rig.store.loadSessionKeys().phase5RawKey)
        assertTrue(!oldKey.contentEquals(newKey))
        val readings = rig.listener.readings
        assertTrue(readings.isNotEmpty())
        assertTrue(readings.all { it.lifeCount in Libre3Emulator.WARMUP_MINUTES..70 }, "minutes: ${readings.map { it.lifeCount }}")
        assertEquals(emptyList(), rig.listener.stopped)
    }

    /** Another phone took the sensor: this phone's key is refused, it tries again, then asks for a new NFC scan. */
    @Test
    fun aSensorTakenByAnotherPhoneRefusesThisPhoneAndAScanIsAskedFor() = run { rig ->
        rig.scan()
        rig.link.connect()
        pass(70 * MINUTE)

        val otherPhone = Libre3SensorStore(MemorySensorPrefs())
        val tag = rig.emulator.tag()
        assertIs<Libre3NfcOutcome.Stored>(Libre3NfcSession(otherPhone, nowMs = rig.now).scan(tag, Libre3NfcConsent(tag.id, activate = true)))
        rig.emulator.setOutOfRange(true)
        pass(2 * MINUTE)
        rig.emulator.setOutOfRange(false)
        pass(60 * MINUTE)

        assertEquals(1, rig.listener.stopped.size)
        assertEquals(Libre3LinkState.IDLE, rig.link.state.value)
    }

    private companion object {

        const val MINUTE = 60_000L
        const val START = 1_800_000_000_000L
    }
}
