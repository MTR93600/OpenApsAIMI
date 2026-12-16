package app.aaps.plugins.libre3

import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.core.interfaces.pump.ble.session.BleGattCharacteristic
import app.aaps.core.interfaces.pump.ble.session.BleGattService
import app.aaps.plugins.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.libre3.gatt.Libre3GattClientIos
import app.aaps.plugins.libre3.identity.MemoryPeripheralIdStore
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One central's events reach every GATT client, and a restored peripheral is kept.
 */
class Libre3IosRadioTest {

    private val mac = "AA:BB:CC:DD:EE:FF"
    private val peripheralId = "11111111-2222-3333-4444-555555555555"

    private fun client(central: FakeLibre3Central, onConnectAttempt: (() -> Unit)? = null) = Libre3GattClientIos(
        central = central,
        peripheralIds = MemoryPeripheralIdStore().also { it.saveAndWait(mac, peripheralId) },
        sleep = { true },
        nowMs = { 0L },
        onConnectAttempt = onConnectAttempt,
        scanTimeoutMs = 40L,
        connectTimeoutMs = 40L,
        operationTimeoutMs = 40L,
    )

    private fun script(central: FakeLibre3Central, radio: Libre3IosRadio) {
        central.onConnect = { id -> radio.onEvent(BleCentralEvent.Link(id, connected = true, status = 0)) }
        central.onDiscoverServices = { id ->
            radio.onEvent(
                BleCentralEvent.Services(
                    id,
                    listOf(BleGattService(Libre3BluetoothUuids.SERVICE, emptyList())),
                    status = 0,
                ),
            )
        }
        central.onDiscoverCharacteristics = { id, serviceUuid ->
            radio.onEvent(
                BleCentralEvent.Characteristics(
                    id,
                    serviceUuid,
                    listOf(
                        BleGattCharacteristic(
                            Libre3BluetoothUuids.SEC_COMMAND_RESPONSE.lowercase(),
                            setOf(BleCharProperty.Notify, BleCharProperty.Write),
                        ),
                    ),
                    status = 0,
                ),
            )
        }
    }

    @Test
    fun theRadioDeliversANotifyToTheConnectedClient() {
        val central = FakeLibre3Central()
        val radio = Libre3IosRadio(central)
        lateinit var gatt: Libre3GattClientIos
        gatt = client(central) { radio.attachGatt(gatt) }
        radio.attachGatt(gatt)
        script(central, radio)

        gatt.connect(mac)
        radio.onEvent(
            BleCentralEvent.Value(
                peripheralId,
                Libre3BluetoothUuids.SEC_COMMAND_RESPONSE.lowercase(),
                byteArrayOf(0x11),
            ),
        )

        assertTrue(gatt.isConnected())
        assertContentEquals(byteArrayOf(0x11), gatt.awaitNotifyRaw(Libre3BluetoothUuids.SEC_COMMAND_RESPONSE, 1_000L))
    }

    @Test
    fun aRestoredPeripheralIsKept() {
        val central = FakeLibre3Central()
        val radio = Libre3IosRadio(central)
        val gatt = client(central)
        radio.attachGatt(gatt)
        script(central, radio)
        gatt.connect(mac)

        radio.onEvent(BleCentralEvent.Restored(listOf(peripheralId, "OTHER")))

        assertTrue(gatt.isConnected())
        assertTrue(central.cancels.isEmpty())
        assertTrue(central.releases.isEmpty())
    }

    @Test
    fun aRestoreBeforeAnyClientReleasesNothing() {
        val central = FakeLibre3Central()
        val radio = Libre3IosRadio(central)

        radio.onEvent(BleCentralEvent.Restored(listOf(peripheralId)))

        assertTrue(central.releases.isEmpty())
        assertTrue(central.cancels.isEmpty())
    }

    @Test
    fun anEmptyRestoreReleasesNothing() {
        val central = FakeLibre3Central()
        val radio = Libre3IosRadio(central)

        radio.onEvent(BleCentralEvent.Restored(emptyList()))

        assertTrue(central.releases.isEmpty())
        assertTrue(central.cancels.isEmpty())
    }
}
