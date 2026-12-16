package app.aaps.plugins.libre3

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral

/**
 * A scripted [BleCentral].
 *
 * Every call records what was asked and then runs the matching hook, so a test can answer the way
 * CoreBluetooth would: before the caller starts waiting. That is what lets the blocking client be
 * tested without a second thread.
 */
class FakeLibre3Central : BleCentral {

    var adapter: BleAdapterState = BleAdapterState.PoweredOn
    var connectAccepted: Boolean = true
    var writeAccepted: Boolean = true
    var notifyAccepted: Boolean = true

    /** Ids [connect] refuses, as if `retrievePeripherals` did not know them. */
    val refused = mutableSetOf<String>()

    /**
     * Ids [connectedPeripherals] returns for a service. Once returned, [connect] accepts the id
     * even if it is in [refused]: the system peripheral is now in the map.
     */
    val connectedByService = mutableMapOf<String, List<String>>()

    /** GAP name [cachedName] returns. A missing entry is no name. */
    val names = mutableMapOf<String, String?>()

    /** Ids [isPeripheralConnected] reports. CoreBluetooth already has the link up. */
    val alreadyConnected = mutableSetOf<String>()

    private val knownConnected = mutableSetOf<String>()

    var scanning: Boolean = false
        private set

    var scanStarts: Int = 0
        private set

    /** The service filter of the last scan. Empty when the scan had no filter. */
    var lastScanFilter: List<String> = emptyList()

    var connectedPeripheralQueries: Int = 0
        private set

    /** Every id [connect] was asked for, including ones [refused] turned away. */
    val connectAttempts = mutableListOf<String>()

    val connects = mutableListOf<String>()
    val startDelays = mutableListOf<Int>()
    val cancels = mutableListOf<String>()
    val releases = mutableListOf<String>()
    val writes = mutableListOf<Write>()
    val notifies = mutableListOf<Subscribe>()
    val discoveredServices = mutableListOf<String>()
    val discoveredCharacteristics = mutableListOf<String>()

    var onStartScan: (() -> Unit)? = null
    var onConnect: ((String) -> Unit)? = null
    var onDiscoverServices: ((String) -> Unit)? = null
    var onDiscoverCharacteristics: ((String, String) -> Unit)? = null
    var onWrite: ((Write) -> Unit)? = null
    var onEnableNotify: ((Subscribe) -> Unit)? = null

    data class Write(
        val id: String,
        val characteristicUuid: String,
        val data: ByteArray,
        val withResponse: Boolean,
    )

    data class Subscribe(val id: String, val characteristicUuid: String, val indicate: Boolean)

    override fun adapterState(): BleAdapterState = adapter

    override fun startScan() {
        lastScanFilter = emptyList()
        scanStarts++
        scanning = true
        onStartScan?.invoke()
    }

    override fun startScan(serviceUuids: List<String>) {
        startScan()
        lastScanFilter = serviceUuids
    }

    override fun stopScan() {
        scanning = false
    }

    override fun connect(id: String, startDelaySeconds: Int): Boolean {
        startDelays += startDelaySeconds
        return connect(id)
    }

    override fun connect(id: String): Boolean {
        connectAttempts += id
        if (!connectAccepted || (id in refused && id !in knownConnected)) return false
        connects += id
        onConnect?.invoke(id)
        return true
    }

    override fun isPeripheralConnected(id: String): Boolean = id in alreadyConnected

    override fun connectedPeripherals(serviceUuids: List<String>): List<String> {
        connectedPeripheralQueries++
        val ids = serviceUuids.flatMap { connectedByService[it].orEmpty() }.distinct()
        knownConnected += ids
        return ids
    }

    override fun cancel(id: String) {
        cancels += id
    }

    override fun release(id: String) {
        releases += id
    }

    override fun discoverServices(id: String) {
        discoveredServices += id
        onDiscoverServices?.invoke(id)
    }

    override fun discoverCharacteristics(id: String, serviceUuid: String) {
        discoveredCharacteristics += serviceUuid
        onDiscoverCharacteristics?.invoke(id, serviceUuid)
    }

    override fun write(id: String, characteristicUuid: String, data: ByteArray, withResponse: Boolean): Boolean {
        if (!writeAccepted) return false
        val write = Write(id, characteristicUuid, data, withResponse)
        writes += write
        onWrite?.invoke(write)
        return true
    }

    override fun enableNotify(id: String, characteristicUuid: String, indicate: Boolean): Boolean {
        if (!notifyAccepted) return false
        val subscribe = Subscribe(id, characteristicUuid, indicate)
        notifies += subscribe
        onEnableNotify?.invoke(subscribe)
        return true
    }

    override fun cachedName(id: String): String? = names[id]
}
