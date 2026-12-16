package app.aaps.plugins.libre3.gatt

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.core.interfaces.pump.ble.session.BleGattCharacteristic
import app.aaps.core.interfaces.pump.ble.session.BleGattService
import app.aaps.plugins.libre3.FakeLibre3Central
import app.aaps.plugins.libre3.crypto.Libre3AesCcm
import app.aaps.plugins.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.libre3.identity.Libre3SessionKeys
import app.aaps.plugins.libre3.identity.Libre3SessionStore
import app.aaps.plugins.libre3.identity.MemoryPeripheralIdStore
import app.aaps.plugins.libre3.session.Libre3BleSession
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import platform.Foundation.NSThread
import kotlin.concurrent.Volatile
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The iOS GATT client driven through [FakeLibre3Central].
 *
 * The fake answers every request the moment it is made, so the blocking client never waits on a
 * second thread. No test name here contains a comma: these compile for Kotlin/Native.
 */
class Libre3GattClientIosTest {

    private val mac = "AA:BB:CC:DD:EE:FF"
    private val otherMac = "11:22:33:44:55:66"
    private val advertisedName = "AABBCCDDEEFF"
    private val peripheralId = "11111111-2222-3333-4444-555555555555"
    private val otherId = "22222222-3333-4444-5555-666666666666"

    private var clock = 0L
    private val sleeps = mutableListOf<Long>()

    private fun client(
        central: FakeLibre3Central,
        store: MemoryPeripheralIdStore = MemoryPeripheralIdStore(),
        scanTimeoutMs: Long = 40L,
    ) = Libre3GattClientIos(
        central = central,
        peripheralIds = store,
        sleep = { millis ->
            sleeps += millis
            clock += millis
            true
        },
        nowMs = { clock },
        onConnectAttempt = null,
        scanTimeoutMs = scanTimeoutMs,
        connectTimeoutMs = 40L,
        operationTimeoutMs = 40L,
    )

    private fun dataCharacteristics() = Libre3BluetoothUuids.DATA_PLANE_CHANNELS.map { channel ->
        val indicateOnly = channel == Libre3BluetoothUuids.PATCH_CONTROL
        BleGattCharacteristic(channel.lowercase(), properties(indicateOnly))
    }

    private fun handshakeCharacteristics() = Libre3BluetoothUuids.HANDSHAKE_CHANNELS.map { channel ->
        val indicateOnly = channel == Libre3BluetoothUuids.SEC_COMMAND_RESPONSE
        BleGattCharacteristic(channel.lowercase(), properties(indicateOnly))
    }

    private fun properties(indicateOnly: Boolean): Set<BleCharProperty> =
        if (indicateOnly) setOf(BleCharProperty.Indicate, BleCharProperty.Write)
        else setOf(BleCharProperty.Notify, BleCharProperty.Write)

    /** Wires the fake to walk discovery the way CoreBluetooth would. */
    private fun scriptSensor(central: FakeLibre3Central, gatt: Libre3GattClientIos) {
        central.onConnect = { id -> gatt.onEvent(BleCentralEvent.Link(id, connected = true, status = 0)) }
        central.onDiscoverServices = { id ->
            gatt.onEvent(
                BleCentralEvent.Services(
                    id,
                    listOf(
                        BleGattService(Libre3BluetoothUuids.SERVICE.lowercase(), emptyList()),
                        BleGattService(Libre3BluetoothUuids.SECURITY_SERVICE.lowercase(), emptyList()),
                    ),
                    status = 0,
                ),
            )
        }
        central.onDiscoverCharacteristics = { id, serviceUuid ->
            val found = if (serviceUuid.equals(Libre3BluetoothUuids.SERVICE, ignoreCase = true)) {
                dataCharacteristics()
            } else {
                handshakeCharacteristics()
            }
            gatt.onEvent(BleCentralEvent.Characteristics(id, serviceUuid, found, status = 0))
        }
        central.onEnableNotify = { subscribe ->
            gatt.onEvent(BleCentralEvent.DescriptorWritten(subscribe.id, "cccd", status = 0))
        }
        central.onWrite = { write ->
            if (write.withResponse) {
                gatt.onEvent(BleCentralEvent.Written(write.id, write.characteristicUuid, status = 0))
            }
        }
    }

    private fun connected(store: MemoryPeripheralIdStore = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }): Pair<FakeLibre3Central, Libre3GattClientIos> {
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        gatt.connect(mac)
        return central to gatt
    }

    @Test
    fun aStoredPeripheralConnectsWithoutAScan() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val (central, gatt) = connected(store)

        assertTrue(gatt.isConnected())
        assertEquals(0, central.scanStarts)
        assertEquals(0, central.connectedPeripheralQueries)
        assertEquals(listOf(peripheralId), central.connects)
        assertEquals(listOf(0), central.startDelays)
        assertEquals(
            listOf(Libre3BluetoothUuids.SERVICE.lowercase(), Libre3BluetoothUuids.SECURITY_SERVICE.lowercase()),
            central.discoveredCharacteristics.map { it.lowercase() },
        )
    }

    @Test
    fun aConnectSoonAfterACloseAsksIosToWaitOutTheTail() {
        clock = 100_000L
        val (central, gatt) = connected()
        gatt.disconnect()
        clock += 5_000L

        gatt.connect(mac)

        assertEquals(listOf(0, 25), central.startDelays)
        assertEquals(0, central.scanStarts)
        assertTrue(gatt.isConnected())
    }

    @Test
    fun theFirstConnectScansByNameAndStoresThePeripheralAfterAuthentication() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(
                advertisement(
                    peripheralId,
                    services = listOf(Libre3BluetoothUuids.SERVICE.lowercase()),
                ),
            )
        }

        gatt.connect(mac)

        assertEquals(listOf(Libre3BluetoothUuids.SERVICE), central.lastScanFilter)
        assertEquals(listOf(SCAN_HANDOFF), sleeps)
        assertEquals(listOf(peripheralId), central.connects)
        assertNull(store.load(mac))
        assertTrue(gatt.isConnected())

        gatt.onAuthenticationFinished(true)

        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun aFirstConnectThatDoesNotBecomeReadyDoesNotStoreThePeripheral() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        central.onStartScan = {
            gatt.onEvent(advertisement(peripheralId))
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId), central.connects)
        assertNull(store.load(mac))
        assertFalse(gatt.isConnected())
    }

    @Test
    fun anAdvertiserWithoutTheGlucoseServiceIsIgnored() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(
                advertisement(
                    otherId,
                    services = listOf(Libre3BluetoothUuids.SECURITY_SERVICE),
                ),
            )
            gatt.onEvent(advertisement(peripheralId))
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId), central.connects)
    }

    @Test
    fun theSensorWhoseNameIsTheStoredAddressWins() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(advertisement(otherId, name = null))
            gatt.onEvent(advertisement(otherId, name = "112233445566"))
            gatt.onEvent(advertisement(peripheralId, name = "aabbccddeeff"))
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId), central.connects)
        assertNull(store.load(mac))
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun anAdvertiserWithNoNameIsNotAccepted() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        central.onStartScan = {
            gatt.onEvent(advertisement(peripheralId, name = null))
            gatt.onEvent(advertisement(otherId, name = "  "))
            gatt.onEvent(advertisement(otherId, name = mac))
        }

        gatt.connect(mac)

        assertEquals(1, central.scanStarts)
        assertTrue(central.connects.isEmpty())
        assertNull(store.load(mac))
        assertFalse(gatt.isConnected())
    }

    @Test
    fun theOtherSlotsPeripheralIsNotBoundEvenWhenItUsesOurName() {
        val store = MemoryPeripheralIdStore()
        assertTrue(store.saveAndWait(otherMac, otherId))
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(advertisement(otherId))
            gatt.onEvent(advertisement(peripheralId))
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId), central.connects)
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
        assertEquals(otherId, store.load(otherMac))
    }

    @Test
    fun aScanThatOnlySeesTheOtherSlotsPeripheralConnectsToNobody() {
        val store = MemoryPeripheralIdStore()
        assertTrue(store.saveAndWait(otherMac, otherId))
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        central.onStartScan = {
            gatt.onEvent(advertisement(otherId))
        }

        gatt.connect(mac)

        assertTrue(central.connects.isEmpty())
        assertNull(store.load(mac))
        assertEquals(otherId, store.load(otherMac))
    }

    @Test
    fun aStoredIdHeldByTheOtherSlotIsForgottenAndTheNamedSensorIsScanned() {
        val store = MemoryPeripheralIdStore()
        store.saved[otherMac] = otherId
        store.saved[mac] = otherId
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(advertisement(otherId))
            gatt.onEvent(advertisement(peripheralId))
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId), central.connects)
        assertNull(store.load(mac))
        assertEquals(otherId, store.load(otherMac))
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
        assertEquals(otherId, store.load(otherMac))
    }

    @Test
    fun aSensorRefusalForgetsOnlyThisSlotsPeripheral() {
        val store = MemoryPeripheralIdStore().also {
            it.saveAndWait(mac, peripheralId)
            it.saveAndWait(otherMac, otherId)
        }
        val (central, gatt) = connected(store)

        assertEquals(peripheralId, store.load(mac))
        assertEquals(0, central.scanStarts)

        gatt.onAuthenticationFinished(succeeded = false, refused = true)

        assertNull(store.load(mac))
        assertEquals(otherId, store.load(otherMac))
    }

    @Test
    fun anAuthenticationTimeoutOnReconnectKeepsTheStoredPeripheral() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        val session = Libre3BleSession(
            gatt = gatt,
            store = sensorWithKey(),
            pairingBlocks = { key -> Libre3AesCcm.standardAes(key) },
            handshakeTimeoutMs = 20L,
        )

        val result = session.open(firstPairAvailable = false)

        assertTrue(result is Libre3BleSession.Result.Failed)
        assertTrue((result as Libre3BleSession.Result.Failed).reason.contains("did not answer"))
        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun aDroppedLinkOnReconnectKeepsTheStoredPeripheral() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val (_, gatt) = connected(store)

        gatt.onEvent(BleCentralEvent.Link(peripheralId, connected = false, status = 19))
        gatt.onAuthenticationFinished(succeeded = false)

        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun aFailedAuthenticationOnTheFirstConnectStoresNothing() {
        val store = MemoryPeripheralIdStore()
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = { gatt.onEvent(advertisement(peripheralId)) }

        gatt.connect(mac)
        gatt.onAuthenticationFinished(false)

        assertTrue(gatt.isConnected())
        assertNull(store.load(mac))
    }

    @Test
    fun aSuccessfulAuthenticationKeepsTheStoredPeripheral() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val (_, gatt) = connected(store)

        gatt.onAuthenticationFinished(true)

        assertEquals(peripheralId, store.load(mac))
        assertTrue(gatt.isConnected())
    }

    @Test
    fun aKnownPeripheralStaysPendingPastTheConnectTimeout() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptDiscovery(central, gatt)
        val finished = Flag()
        inBackground {
            gatt.connect(mac)
            finished.value = true
        }
        try {
            waitUntil { central.connects.isNotEmpty() }
            NSThread.sleepForTimeInterval(0.2)

            assertEquals(listOf(peripheralId), central.connects)
            assertTrue(central.cancels.isEmpty())
            assertFalse(finished.value)
            assertEquals(peripheralId, store.load(mac))
            assertEquals(0, central.scanStarts)

            gatt.onEvent(BleCentralEvent.Link(peripheralId, connected = true, status = 0))
            waitUntil { finished.value }
            assertTrue(finished.value)
            assertTrue(gatt.isConnected())
            assertTrue(central.cancels.isEmpty())
        } finally {
            gatt.disconnect()
        }
    }

    @Test
    fun bluetoothTurningOnAsksAgainForThePendingConnection() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        scriptDiscovery(central, gatt)
        central.onConnect = { id ->
            if (central.connects.size == 1) {
                central.adapter = BleAdapterState.PoweredOff
                gatt.onEvent(BleCentralEvent.AdapterState(BleAdapterState.PoweredOff))
                central.adapter = BleAdapterState.PoweredOn
                gatt.onEvent(BleCentralEvent.AdapterState(BleAdapterState.PoweredOn))
            } else {
                gatt.onEvent(BleCentralEvent.Link(id, connected = true, status = 0))
            }
        }

        gatt.connect(mac)

        assertEquals(listOf(peripheralId, peripheralId), central.connects)
        assertTrue(gatt.isConnected())
        assertEquals(peripheralId, store.load(mac))
        assertEquals(0, central.scanStarts)
        assertTrue(central.cancels.isEmpty())
    }

    @Test
    fun aKnownPeripheralWaitsUntilBluetoothIsOn() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        central.adapter = BleAdapterState.PoweredOff
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        inBackground {
            delay(50)
            central.adapter = BleAdapterState.PoweredOn
            gatt.onEvent(BleCentralEvent.AdapterState(BleAdapterState.PoweredOn))
        }

        gatt.connect(mac)

        assertTrue(gatt.isConnected())
        assertEquals(listOf(peripheralId), central.connects)
        assertEquals(0, central.scanStarts)
        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun anAlreadyConnectedPeripheralIsDiscoveredWithoutDidConnect() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        central.alreadyConnected += peripheralId
        val gatt = client(central, store)
        scriptDiscovery(central, gatt)

        gatt.connect(mac)

        assertTrue(gatt.isConnected())
        assertEquals(listOf(peripheralId), central.discoveredServices)
        assertTrue(central.cancels.isEmpty())
        assertEquals(peripheralId, store.load(mac))
        assertEquals(0, central.scanStarts)
    }

    @Test
    fun didConnectAndAnAlreadyConnectedPeripheralDiscoverOnce() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        central.alreadyConnected += peripheralId
        val gatt = client(central, store)
        scriptDiscovery(central, gatt)
        central.onConnect = { id ->
            gatt.onEvent(BleCentralEvent.Link(id, connected = true, status = 0))
        }

        gatt.connect(mac)

        assertTrue(gatt.isConnected())
        assertEquals(listOf(peripheralId), central.discoveredServices)
    }

    @Test
    fun aConnectedPeripheralIsDiscoveredWithoutDidConnect() {
        val dead = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, dead) }
        val central = FakeLibre3Central()
        central.refused += dead
        central.connectedByService[Libre3BluetoothUuids.SERVICE] = listOf(peripheralId)
        central.names[peripheralId] = advertisedName
        central.alreadyConnected += peripheralId
        val gatt = client(central, store)
        scriptDiscovery(central, gatt)

        gatt.connect(mac)

        assertTrue(gatt.isConnected())
        assertEquals(0, central.scanStarts)
        assertEquals(listOf(peripheralId), central.discoveredServices)
        assertEquals(listOf(peripheralId), central.connects)
    }

    @Test
    fun discoveryOfAKnownPeripheralGivesUpAfterTheConnectTimeout() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        val gatt = client(central, store)
        central.onConnect = { id ->
            gatt.onEvent(BleCentralEvent.Link(id, connected = true, status = 0))
        }

        gatt.connect(mac)

        assertFalse(gatt.isConnected())
        assertEquals(listOf(peripheralId), central.cancels)
        assertEquals(peripheralId, store.load(mac))
        assertEquals(0, central.scanStarts)
    }

    @Test
    fun aStoredIdAlreadyConnectedIsUsedWithoutAScan() {
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) }
        val central = FakeLibre3Central()
        central.refused += peripheralId
        central.connectedByService[Libre3BluetoothUuids.SERVICE] = listOf(peripheralId)
        val gatt = client(central, store)
        scriptSensor(central, gatt)

        gatt.connect(mac)

        assertEquals(0, central.scanStarts)
        assertEquals(listOf(peripheralId, peripheralId), central.connectAttempts)
        assertEquals(listOf(peripheralId), central.connects)
        assertEquals(peripheralId, store.load(mac))
        assertTrue(gatt.isConnected())
    }

    @Test
    fun aConnectedPeripheralWhoseNameMatchesIsUsedWithoutAScan() {
        val dead = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, dead) }
        val central = FakeLibre3Central()
        central.refused += dead
        central.connectedByService[Libre3BluetoothUuids.SERVICE] = listOf(otherId, peripheralId)
        central.names[otherId] = "112233445566"
        central.names[peripheralId] = advertisedName
        val gatt = client(central, store)
        scriptSensor(central, gatt)

        gatt.connect(mac)

        assertEquals(0, central.scanStarts)
        assertEquals(listOf(peripheralId), central.connects)
        assertEquals(dead, store.load(mac))
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
        assertTrue(gatt.isConnected())
    }

    @Test
    fun aConnectedNeighbourDoesNotReplaceAScan() {
        val dead = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, dead) }
        val central = FakeLibre3Central()
        central.refused += dead
        central.connectedByService[Libre3BluetoothUuids.SERVICE] = listOf(otherId)
        central.names[otherId] = "112233445566"
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = { gatt.onEvent(advertisement(peripheralId)) }

        gatt.connect(mac)

        assertEquals(1, central.scanStarts)
        assertEquals(listOf(peripheralId), central.connects)
        assertFalse(central.connects.contains(otherId))
        assertNull(store.load(mac))
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun aConnectedPeripheralHeldByTheOtherSlotIsNotUsed() {
        val dead = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        val store = MemoryPeripheralIdStore().also {
            it.saveAndWait(mac, dead)
            it.saveAndWait(otherMac, otherId)
        }
        val central = FakeLibre3Central()
        central.refused += dead
        central.connectedByService[Libre3BluetoothUuids.SERVICE] = listOf(otherId)
        central.names[otherId] = advertisedName
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = { gatt.onEvent(advertisement(peripheralId)) }

        gatt.connect(mac)

        assertEquals(1, central.scanStarts)
        assertEquals(listOf(peripheralId), central.connects)
        assertEquals(otherId, store.load(otherMac))
    }

    @Test
    fun aStoredIdIosDoesNotKnowFallsBackToAScan() {
        val dead = "AAAAAAAA-BBBB-CCCC-DDDD-EEEEEEEEEEEE"
        val store = MemoryPeripheralIdStore().also { it.saveAndWait(mac, dead) }
        val central = FakeLibre3Central()
        central.refused += dead
        val gatt = client(central, store)
        scriptSensor(central, gatt)
        central.onStartScan = {
            gatt.onEvent(advertisement(peripheralId))
        }

        gatt.connect(mac)

        assertEquals(1, central.scanStarts)
        assertEquals(listOf(peripheralId), central.connects)
        assertNull(store.load(mac))
        gatt.onAuthenticationFinished(true)
        assertEquals(peripheralId, store.load(mac))
    }

    @Test
    fun bluetoothOffDoesNotScanOrConnect() {
        val central = FakeLibre3Central()
        central.adapter = BleAdapterState.PoweredOff
        val gatt = client(central)

        gatt.connect(mac)

        assertEquals(0, central.scanStarts)
        assertTrue(central.connects.isEmpty())
        assertFalse(gatt.isConnected())
    }

    @Test
    fun aBlankAddressDoesNotConnect() {
        val central = FakeLibre3Central()
        val gatt = client(central)

        gatt.connect("  ")

        assertTrue(central.connects.isEmpty())
        assertFalse(gatt.isConnected())
    }

    @Test
    fun everyDataAndHandshakeChannelCanBeTurnedOn() {
        val (central, gatt) = connected()
        val indicateOnly = setOf(
            Libre3BluetoothUuids.PATCH_CONTROL,
            Libre3BluetoothUuids.SEC_COMMAND_RESPONSE,
        )
        val channels = Libre3BluetoothUuids.DATA_PLANE_CHANNELS + Libre3BluetoothUuids.HANDSHAKE_CHANNELS

        channels.forEach { channel ->
            assertTrue(gatt.setNotify(channel, false))
            assertTrue(gatt.setNotify(channel, true))
        }

        assertEquals(channels.size, central.notifies.size)
        channels.forEachIndexed { index, channel ->
            assertEquals(channel, central.notifies[index].characteristicUuid)
            assertEquals(channel in indicateOnly, central.notifies[index].indicate)
        }
    }

    @Test
    fun aMissingChannelIsRefused() {
        val (_, gatt) = connected()

        assertFalse(gatt.setNotify("08980000-EF89-11E9-81B4-2A2AE2DBCCE4", true))
    }

    @Test
    fun aWriteIsCutIntoFramedPiecesAndARawWriteIsNot() {
        val (central, gatt) = connected()
        val payload = ByteArray(20) { index -> index.toByte() }

        gatt.write(Libre3BluetoothUuids.SEC_CERT_DATA, payload)
        gatt.writeRaw(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, byteArrayOf(0x11))

        val framed = Libre3BleFraming.fragmentForWrite(payload)
        assertEquals(framed.size + 1, central.writes.size)
        framed.forEachIndexed { index, piece ->
            assertContentEquals(piece, central.writes[index].data)
            assertTrue(central.writes[index].withResponse)
            assertEquals(Libre3BluetoothUuids.SEC_CERT_DATA, central.writes[index].characteristicUuid)
        }
        assertContentEquals(byteArrayOf(0x11), central.writes.last().data)
        assertEquals(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, central.writes.last().characteristicUuid)
    }

    @Test
    fun countedNotifiesArePutBackTogetherAndARawNotifyIsNot() {
        val (_, gatt) = connected()

        gatt.onEvent(value(Libre3BluetoothUuids.SEC_CERT_DATA, byteArrayOf(0, 1, 2)))
        gatt.onEvent(value(Libre3BluetoothUuids.SEC_CERT_DATA, byteArrayOf(1, 3, 4)))

        assertContentEquals(byteArrayOf(1, 2, 3, 4), gatt.awaitNotify(Libre3BluetoothUuids.SEC_CERT_DATA, 4, 1_000L))
    }

    @Test
    fun aLostCountedPieceEndsTheWait() {
        val (_, gatt) = connected()
        gatt.onEvent(value(Libre3BluetoothUuids.SEC_CHALLENGE_DATA, byteArrayOf(0, 1)))
        gatt.onEvent(value(Libre3BluetoothUuids.SEC_CHALLENGE_DATA, byteArrayOf(2, 9)))

        assertNull(gatt.awaitNotify(Libre3BluetoothUuids.SEC_CHALLENGE_DATA, 4, 1_000L))
    }

    @Test
    fun theCommandChannelStaysOnePiece() {
        val (_, gatt) = connected()
        gatt.onEvent(value(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, byteArrayOf(0x01, 0x02)))

        assertContentEquals(
            byteArrayOf(0x01, 0x02),
            gatt.awaitNotifyRaw(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, 1_000L),
        )
    }

    @Test
    fun dataPlanePiecesStayOutOfTheHandshakeQueues() {
        val (_, gatt) = connected()
        gatt.onEvent(value(Libre3BluetoothUuids.GLUCOSE_DATA, byteArrayOf(9)))
        gatt.onEvent(value(Libre3BluetoothUuids.PATCH_STATUS, byteArrayOf(4)))
        gatt.onEvent(value(Libre3BluetoothUuids.SEC_CERT_DATA, byteArrayOf(8)))

        val glucose = assertNotNull(gatt.awaitDataPlaneNotify(1_000L))
        val status = assertNotNull(gatt.awaitDataPlaneNotify(1_000L))
        assertEquals(Libre3BluetoothUuids.GLUCOSE_DATA, glucose.first)
        assertContentEquals(byteArrayOf(9), glucose.second)
        assertEquals(Libre3BluetoothUuids.PATCH_STATUS, status.first)
        assertContentEquals(byteArrayOf(8), gatt.awaitNotifyRaw(Libre3BluetoothUuids.SEC_CERT_DATA, 1_000L))
        assertNull(gatt.awaitNotifyRaw(Libre3BluetoothUuids.GLUCOSE_DATA, 30L))
    }

    @Test
    fun aDroppedLinkWakesADataWait() {
        val (_, gatt) = connected()

        gatt.onEvent(BleCentralEvent.Link(peripheralId, connected = false, status = 19))

        assertNull(gatt.awaitDataPlaneNotify(1_000L))
        assertFalse(gatt.isConnected())
    }

    @Test
    fun aRestoredLinkIsKeptAndQueuedFramesAreDropped() {
        val (central, gatt) = connected()

        gatt.onEvent(BleCentralEvent.Restored(listOf(otherId)))
        assertTrue(gatt.isConnected())

        gatt.onEvent(value(Libre3BluetoothUuids.GLUCOSE_DATA, byteArrayOf(1)))
        gatt.onEvent(BleCentralEvent.Restored(listOf(peripheralId)))

        assertTrue(gatt.isConnected())
        assertTrue(central.cancels.isEmpty())
        assertTrue(central.releases.isEmpty())
        assertNull(gatt.awaitDataPlaneNotify(30L))
    }

    @Test
    fun lowPowerDoesNotTouchTheCentral() {
        val (central, gatt) = connected()
        val writesBefore = central.writes.size

        gatt.setLowPower(true)

        assertEquals(writesBefore, central.writes.size)
        assertTrue(gatt.isConnected())
    }

    /** A sensor that already has a pairing key, so the session takes the short reconnect. */
    private fun sensorWithKey(): Libre3SessionStore = object : Libre3SessionStore {
        override fun loadIdentity() = Libre3SensorIdentity(
            serialNumber = "1M00A1B2C",
            bleAddress = mac,
            blePin = byteArrayOf(1, 2, 3, 4),
            receiverId = 1,
            generation = 0,
            warmupMinutes = 60,
            wearDurationMinutes = 20160,
            activatedAtMs = 0L,
        )

        override fun loadSessionKeys() = Libre3SessionKeys(ByteArray(16), null, null)

        override fun savePhase5RawKeyAndWait(phase5RawKey: ByteArray) = true

        override fun clearPhase5RawKeyAndWait() = true

        override fun saveSessionKeys(kEnc: ByteArray, ivEnc: ByteArray) = Unit
    }

    /** Discovery only. The test sends the link-up event itself. */
    private fun scriptDiscovery(central: FakeLibre3Central, gatt: Libre3GattClientIos) {
        central.onDiscoverServices = { id ->
            gatt.onEvent(
                BleCentralEvent.Services(
                    id,
                    listOf(
                        BleGattService(Libre3BluetoothUuids.SERVICE.lowercase(), emptyList()),
                        BleGattService(Libre3BluetoothUuids.SECURITY_SERVICE.lowercase(), emptyList()),
                    ),
                    status = 0,
                ),
            )
        }
        central.onDiscoverCharacteristics = { id, serviceUuid ->
            val found = if (serviceUuid.equals(Libre3BluetoothUuids.SERVICE, ignoreCase = true)) {
                dataCharacteristics()
            } else {
                handshakeCharacteristics()
            }
            gatt.onEvent(BleCentralEvent.Characteristics(id, serviceUuid, found, status = 0))
        }
    }

    @OptIn(DelicateCoroutinesApi::class)
    private fun inBackground(block: suspend () -> Unit) {
        GlobalScope.launch(Dispatchers.Default) { block() }
    }

    private class Flag {
        @Volatile
        var value: Boolean = false
    }

    private fun waitUntil(ready: () -> Boolean) {
        repeat(50) {
            if (ready()) return
            NSThread.sleepForTimeInterval(0.02)
        }
    }

    private fun value(characteristic: String, bytes: ByteArray) =
        BleCentralEvent.Value(peripheralId, characteristic.lowercase(), bytes)

    private fun advertisement(
        id: String,
        name: String? = advertisedName,
        services: List<String> = listOf(Libre3BluetoothUuids.SERVICE),
    ) = BleCentralEvent.ScanResult(
        name = name,
        id = id,
        advertisementBytes = null,
        serviceUuids = services,
    )

    private companion object {
        const val SCAN_HANDOFF = Libre3GattClientIos.SCAN_HANDOFF_MS
    }
}
