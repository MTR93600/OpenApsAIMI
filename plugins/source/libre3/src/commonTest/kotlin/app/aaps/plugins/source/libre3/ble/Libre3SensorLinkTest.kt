package app.aaps.plugins.source.libre3.ble

import app.aaps.core.interfaces.pump.ble.AdapterState
import app.aaps.core.interfaces.pump.ble.Advertisement
import app.aaps.core.interfaces.pump.ble.BleResult
import app.aaps.core.interfaces.pump.ble.BleUuid
import app.aaps.core.interfaces.pump.ble.CharacteristicId
import app.aaps.core.interfaces.pump.ble.CharacteristicProperty
import app.aaps.core.interfaces.pump.ble.DeviceId
import app.aaps.core.interfaces.pump.ble.EmulatedBleCentral
import app.aaps.core.interfaces.pump.ble.EmulatedPeripheral
import app.aaps.core.interfaces.pump.ble.GattServices
import app.aaps.core.interfaces.pump.ble.PeripheralLink
import app.aaps.core.interfaces.pump.ble.WriteType
import app.aaps.plugins.source.libre3.crypto.Libre3AesCcm
import app.aaps.plugins.source.libre3.crypto.Libre3RandomSource
import app.aaps.plugins.source.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.identity.Libre3SessionKeys
import app.aaps.plugins.source.libre3.identity.Libre3SessionStore
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3PatchStatus
import app.aaps.plugins.source.libre3.reconnect.Libre3ScanBudget
import app.aaps.plugins.source.libre3.session.Libre3SessionAuth
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The rules of [Libre3SensorLink] in virtual time (`_docs/CGM_DRIVER_ACCEPTANCE.md`, T3 and D4), over the emulated
 * Bluetooth. The sensor of these tests connects or not, and answers nothing: a full session with readings is run
 * against the emulated Libre 3.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class Libre3SensorLinkTest {

    /** A sensor that takes the link and says nothing. */
    private class SilentSensor(address: String, private val clock: () -> Long) : EmulatedPeripheral {

        override val device = DeviceId(address)
        override val services = GattServices(
            (Libre3BluetoothUuids.HANDSHAKE_CHANNELS.map { idOf(Libre3BluetoothUuids.SECURITY_SERVICE, it) } +
                Libre3BluetoothUuids.DATA_PLANE_CHANNELS.map { idOf(Libre3BluetoothUuids.SERVICE, it) })
                .associateWith { setOf(CharacteristicProperty.WRITE, CharacteristicProperty.NOTIFY) }
        )

        var near = true
        var advertising = true

        /** The time of each connect. */
        val connects = mutableListOf<Long>()

        /** The ups and downs of the links, in their order. */
        val events = mutableListOf<String>()

        /** Each command byte the phone wrote. */
        val commands = mutableListOf<Byte>()

        override fun advertisement(): Advertisement? =
            if (advertising) Advertisement(device, name = null, rssi = -60, serviceUuids = emptyList(), manufacturerData = emptyMap(), serviceData = emptyMap())
            else null

        override suspend fun onConnect(link: PeripheralLink): Boolean {
            connects += clock()
            if (!near) return false
            events += "up"
            return true
        }

        override suspend fun onWrite(link: PeripheralLink, characteristic: CharacteristicId, data: ByteArray, type: WriteType): BleResult<Unit> {
            if (characteristic.characteristic == BleUuid.of(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE)) commands += data[0]
            return BleResult.Ok(Unit)
        }

        override fun onDisconnect(link: PeripheralLink) {
            events += "down"
        }

        private companion object {

            fun idOf(service: String, characteristic: String) = CharacteristicId(BleUuid.of(service), BleUuid.of(characteristic))
        }
    }

    private class MemoryStore(var identity: Libre3SensorIdentity?) : Libre3SessionStore {

        override fun loadIdentity(): Libre3SensorIdentity? = identity
        override fun loadSessionKeys() = Libre3SessionKeys(phase5RawKey = ByteArray(16) { 3 }, kEnc = null, ivEnc = null)
        override fun savePhase5RawKeyAndWait(phase5RawKey: ByteArray): Boolean = true
        override fun clearPhase5RawKeyAndWait(): Boolean = true
        override fun saveSessionKeys(kEnc: ByteArray, ivEnc: ByteArray) {}
    }

    private class TestListener : Libre3LinkListener {

        val stopped = mutableListOf<String>()
        var calls = 0

        override fun onGlucose(reading: Libre3GlucoseReading) {
            calls++
        }

        override fun onPatchStatus(status: Libre3PatchStatus) {
            calls++
        }

        override fun onStopped(reason: String) {
            calls++
            stopped += reason
        }
    }

    private class Rig(test: TestScope, identity: Libre3SensorIdentity?) {

        val central = EmulatedBleCentral(scope = test.backgroundScope)
        val sensor = SilentSensor(ADDRESS) { test.testScheduler.currentTime }.also { central.add(it) }
        val listener = TestListener()
        val link = Libre3SensorLink(
            central, MemoryStore(identity), pairingBlocks = { key -> Libre3AesCcm.standardAes(key) }, listener,
            timer = { delay(it) },
            random = Libre3RandomSource { it.fill(7) },
            firstPairAvailable = { false },
            now = { START + test.testScheduler.currentTime },
            timeSource = test.testScheduler.timeSource,
            dispatcher = StandardTestDispatcher(test.testScheduler)
        )
    }

    private fun run(identity: Libre3SensorIdentity? = IDENTITY, body: suspend TestScope.(Rig) -> Unit) = runTest {
        Libre3ScanBudget.reset()
        val rig = Rig(this, identity)
        try {
            body(rig)
        } finally {
            rig.link.close()
        }
    }

    /** Lets [ms] pass, with what happens at its end. */
    private fun TestScope.pass(ms: Long) {
        advanceTimeBy(ms)
        runCurrent()
    }

    @Test
    fun noStoredSensorStopsWithoutAConnect() = run(identity = null) { rig ->
        rig.link.connect()
        pass(MINUTE)
        assertEquals(listOf("no sensor has been scanned yet"), rig.listener.stopped)
        assertEquals(0, rig.sensor.connects.size)
        assertEquals(Libre3LinkState.IDLE, rig.link.state.value)
    }

    /** A sensor out of range never answered, so the stored key is not the suspect: the link never gives it up (D4). */
    @Test
    fun aSensorOutOfRangeIsTriedAgainAndNeverGivenUp() = run { rig ->
        rig.sensor.near = false
        rig.link.connect()
        pass(30 * MINUTE)
        assertTrue(rig.sensor.connects.size >= 20, "connects: ${rig.sensor.connects.size}")
        assertEquals(emptyList(), rig.listener.stopped)
        // Never without a pause: the quick waits grow, then the slow pace holds.
        val gaps = rig.sensor.connects.zipWithNext { a, b -> b - a }
        assertTrue(gaps.all { it >= Libre3SensorLink.SCAN_HANDOFF_MS + 30_000L }, "gaps: $gaps")
    }

    /** A sensor that takes the link and never answers the pairing: six tries, each link closed, then a new NFC scan. */
    @Test
    fun aSilentSensorIsTriedSixTimesThenAScanIsAskedFor() = run { rig ->
        rig.link.connect()
        pass(30 * MINUTE)
        assertEquals(1, rig.listener.stopped.size)
        assertEquals(6, rig.sensor.connects.size)
        assertEquals(List(6) { listOf("up", "down") }.flatten(), rig.sensor.events)
        // A sensor with a stored key is never sent the first pairing command.
        assertEquals(List(6) { Libre3SessionAuth.START_AUTHORIZATION }, rig.sensor.commands)
        assertEquals(Libre3LinkState.IDLE, rig.link.state.value)
    }

    @Test
    fun bluetoothOffWaitsAndTheSensorIsConnectedWhenItIsOn() = run { rig ->
        rig.central.setAdapterState(AdapterState.OFF)
        rig.link.connect()
        pass(10 * MINUTE)
        assertEquals(0, rig.sensor.connects.size)
        assertEquals(Libre3LinkState.WAITING, rig.link.state.value)

        rig.central.setAdapterState(AdapterState.ON)
        pass(Libre3SensorLink.SCAN_HANDOFF_MS + 1_000L)
        assertEquals(1, rig.sensor.connects.size)
    }

    @Test
    fun closeEndsTheLinkAndTheLoop() = run { rig ->
        rig.link.connect()
        pass(Libre3SensorLink.SCAN_HANDOFF_MS + 1_000L)
        assertEquals(listOf("up"), rig.sensor.events)

        rig.link.close()
        runCurrent()
        assertEquals(listOf("up", "down"), rig.sensor.events)
        pass(30 * MINUTE)
        assertEquals(1, rig.sensor.connects.size)
        assertEquals(0, rig.listener.calls)
        assertEquals(Libre3LinkState.IDLE, rig.link.state.value)
    }

    /** A sensor that is not seen on the air is connected by its stored address when the search ends. */
    @Test
    fun aSensorThatIsNotSeenIsConnectedByItsAddress() = run { rig ->
        rig.sensor.advertising = false
        rig.link.connect()
        pass(Libre3SensorLink.SCAN_TIMEOUT_MS - 1_000L)
        assertEquals(0, rig.sensor.connects.size)
        pass(2_000L)
        assertEquals(listOf(Libre3SensorLink.SCAN_TIMEOUT_MS), rig.sensor.connects)
    }

    private companion object {

        const val ADDRESS = "AA:BB:CC:DD:EE:FF"
        const val START = 1_800_000_000_000L
        const val MINUTE = 60_000L

        /** A sensor past its warm-up, with its pairing data from the NFC scan. */
        val IDENTITY = Libre3SensorIdentity(
            serialNumber = "TESTSENSOR1",
            bleAddress = ADDRESS,
            blePin = byteArrayOf(1, 2, 3, 4),
            receiverId = 42,
            generation = 1,
            warmupMinutes = 60,
            wearDurationMinutes = 14 * 24 * 60,
            activatedAtMs = START - 24 * 60 * MINUTE,
        )
    }
}
