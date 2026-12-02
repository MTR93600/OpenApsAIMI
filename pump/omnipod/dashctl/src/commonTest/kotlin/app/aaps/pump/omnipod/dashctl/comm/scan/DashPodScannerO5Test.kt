package app.aaps.pump.omnipod.dashctl.comm.scan

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.pump.omnipod.dashctl.comm.PodProfile
import app.aaps.pump.omnipod.dashctl.comm.io.SilentPodLogger
import app.aaps.pump.omnipod.dashctl.pod.definition.BluetoothServiceUuids
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/**
 * [DashPodScanner.scanForNewPod] with [PodProfile.OMNIPOD_5]: the scan of milos/o5
 * `PodTypeAwarePodScanner.scanForPod(OMNIPOD_5)` (filter on the unpaired O5 advertisement, 5 s, only
 * pairable O5 advertisements, exactly one).
 */
class DashPodScannerO5Test {

    private val central = ScanCentral()
    private val sleeps = mutableListOf<Long>()
    private val scanner = DashPodScanner(central, SilentPodLogger, sleep = { ms ->
        sleeps += ms
        central.seen.forEach(scannerEvent)
    })

    private val scannerEvent: (BleCentralEvent) -> Unit get() = scanner::onEvent

    @Test
    fun theO5ScanFiltersOnTheUnpairedO5AdvertisementForFiveSeconds() {
        central.seen += o5("POD-A", BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID)

        val result = assertIs<DashScanResult.FoundO5>(scanner.scanForNewPod(PodProfile.OMNIPOD_5))

        assertEquals("POD-A", result.id)
        assertEquals(0xFFFFFFFEL, result.advertisement.pdmId)
        assertEquals(listOf(listOf(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID)), central.filters)
        assertEquals(listOf(DashPodScanner.SCAN_DURATION_MS), sleeps)
        assertEquals(1, central.stops)
    }

    @Test
    fun aPairedO5PodIsNotAPodToPair() {
        central.seen += o5("POD-A", BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0x00112233L))

        assertIs<DashScanResult.NotFound>(scanner.scanForNewPod(PodProfile.OMNIPOD_5))
    }

    @Test
    fun aDashPodIsNotAnO5PodToPair() {
        central.seen += BleCentralEvent.ScanResult(
            name = null,
            id = "DASH",
            advertisementBytes = null,
            serviceUuids = listOf("4024", "0000", "000a", "ffff", "fffe", "0812", "3456", "7809", "abcd").map { "0000$it-0000-1000-8000-00805f9b34fb" }
        )

        assertIs<DashScanResult.NotFound>(scanner.scanForNewPod(PodProfile.OMNIPOD_5))
    }

    @Test
    fun twoPodsToPairAreTooMany() {
        central.seen += o5("POD-A", BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID)
        central.seen += o5("POD-B", BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID.lowercase())

        assertEquals(listOf("POD-A", "POD-B"), assertIs<DashScanResult.TooMany>(scanner.scanForNewPod(PodProfile.OMNIPOD_5)).ids)
    }

    @Test
    fun theLastAdvertisementOfAPeripheralCounts() {
        central.seen += o5("POD-A", BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID)
        central.seen += o5("POD-A", BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0x00112233L))

        assertIs<DashScanResult.NotFound>(scanner.scanForNewPod(PodProfile.OMNIPOD_5))
    }

    @Test
    fun noScanWhileBluetoothIsOff() {
        central.adapter = BleAdapterState.PoweredOff

        assertIs<DashScanResult.Failed>(scanner.scanForNewPod(PodProfile.OMNIPOD_5))
        assertEquals(emptyList(), central.filters)
    }

    /** Dash keeps its scan: the Dash filter and the Dash rules. */
    @Test
    fun theDashProfileScansAsBefore() {
        central.seen += o5("POD-A", BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID)

        assertIs<DashScanResult.NotFound>(scanner.scanForNewPod(PodProfile.DASH))
        assertEquals(listOf(listOf(DashPodAdvertisement.SCAN_FOR_SERVICE_UUID)), central.filters)
    }

    private fun o5(id: String, uuid: String) =
        BleCentralEvent.ScanResult(name = null, id = id, advertisementBytes = null, serviceUuids = listOf(uuid))

    private class ScanCentral : BleCentral {

        var adapter = BleAdapterState.PoweredOn
        val seen = mutableListOf<BleCentralEvent>()
        val filters = mutableListOf<List<String>>()
        var stops = 0

        override fun adapterState(): BleAdapterState = adapter
        override fun startScan() {
            filters += emptyList<String>()
        }

        override fun startScan(serviceUuids: List<String>) {
            filters += serviceUuids
        }

        override fun stopScan() {
            stops++
        }

        override fun connect(id: String): Boolean = true
        override fun cancel(id: String) {}
        override fun release(id: String) {}
        override fun discoverServices(id: String) {}
        override fun discoverCharacteristics(id: String, serviceUuid: String) {}
        override fun write(id: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean): Boolean = true
        override fun enableNotify(id: String, characteristicUuid: String, indicate: Boolean): Boolean = true
        override fun cachedName(id: String): String? = null
    }
}
