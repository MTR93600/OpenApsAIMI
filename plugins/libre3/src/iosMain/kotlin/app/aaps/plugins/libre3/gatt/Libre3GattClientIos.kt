package app.aaps.plugins.libre3.gatt

import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.concurrent.withLock
import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.plugins.libre3.Libre3Log
import app.aaps.plugins.libre3.Libre3LogMarkers
import app.aaps.plugins.libre3.Libre3LogMask
import app.aaps.plugins.libre3.identity.Libre3IosPeripheralIdStore
import app.aaps.plugins.libre3.identity.Libre3PeripheralIdStore
import app.aaps.plugins.libre3.libre3Sleep
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * [Libre3GattClient] on CoreBluetooth, through [BleCentral].
 *
 * The order is the Android one, because it is the sensor's order and not the platform's: find the
 * peripheral, connect, discover, then let the session turn channels on and write. Pieces are kept
 * whole. [Libre3BleFraming] cuts a write and puts a counted notify back together. A command answer
 * is not put together, because its first byte is the answer.
 *
 * What CoreBluetooth cannot do, and what this does instead of pretending:
 * - **The Bluetooth address.** The session passes the address the NFC step stored. iOS will not
 *   connect by it. The first connect scans with the filter [Libre3BluetoothUuids.SERVICE] and
 *   accepts the advertiser whose local name is that address as twelve hex digits with no
 *   separators. An advertiser with no name is left alone. The peripheral id is stored after
 *   authentication. Only a wrong answer from the sensor forgets an id already stored. The
 *   next connect uses `retrievePeripheralsWithIdentifiers` and does not scan. That request stays
 *   open, with no timeout, until the link is up, so iOS can wake the app. Discovery after the
 *   link is up still gives up after [CONNECT_TIMEOUT_MS]. A peripheral that is already connected
 *   is discovered at once, because iOS may not call didConnect. When Bluetooth returns to
 *   PoweredOn the pending request is asked for again. A connect that had to scan still gives up
 *   after [CONNECT_TIMEOUT_MS]. An id the other slot holds is never stored under this address.
 * - **Connection interval.** There is no equivalent of `requestConnectionPriority`, so
 *   [setLowPower] records that the request was dropped rather than reporting a change nobody made.
 * - **Notify off.** [BleCentral.enableNotify] only turns a channel on. [setNotify] with `false`
 *   therefore does not call the central. The session turns a data channel off and straight back
 *   on, and the second call is the one that subscribes.
 *
 * ⚠️ ASYNC IMPACT: [connect], [setNotify] and every write block the calling thread until the
 * central answers. The central answers on its own serial queue, so none of these may be called
 * from that queue or from the main thread. The driver's executor is the thread that calls them.
 */
class Libre3GattClientIos internal constructor(
    private val central: BleCentral,
    private val peripheralIds: Libre3PeripheralIdStore,
    private val sleep: (Long) -> Boolean,
    private val nowMs: () -> Long,
    private val onConnectAttempt: (() -> Unit)?,
    private val scanTimeoutMs: Long,
    private val connectTimeoutMs: Long,
    private val operationTimeoutMs: Long,
) : Libre3GattClient {

    /**
     * The client [app.aaps.plugins.libre3.Libre3IosPlatform] builds.
     *
     * [onConnectAttempt] puts this client back on the shared radio. A cycle ends with [disconnect],
     * which marks the client retired, and the next [connect] has to register it again.
     */
    constructor(
        central: BleCentral,
        onConnectAttempt: (() -> Unit)? = null,
    ) : this(
        central = central,
        peripheralIds = Libre3IosPeripheralIdStore(),
        sleep = ::libre3Sleep,
        nowMs = { Clock.System.now().toEpochMilliseconds() },
        onConnectAttempt = onConnectAttempt,
        scanTimeoutMs = SCAN_TIMEOUT_MS,
        connectTimeoutMs = CONNECT_TIMEOUT_MS,
        operationTimeoutMs = OPERATION_TIMEOUT_MS,
    )

    private val opLock = AapsLock()
    private val stateLock = AapsLock()

    @Volatile
    private var linkId: String? = null

    @Volatile
    private var connected = false

    @Volatile
    private var retired = false

    @Volatile
    private var linkDown = false

    @Volatile
    private var cancelled = false

    @Volatile
    private var scanning = false

    /** When the last link was cancelled, so a pending connect can wait out the advertising tail. */
    @Volatile
    private var lastCloseMs = 0L

    @Volatile
    private var targetMac: String = ""

    /** The address of the link that is up, remembered until authentication says whether to keep it. */
    @Volatile
    private var matchedMac: String? = null

    /** The peripheral of [matchedMac]. Not written to the store until authentication succeeds. */
    @Volatile
    private var matchedPeripheralId: String? = null

    @Volatile
    private var scanGate: CompletableDeferred<String>? = null

    @Volatile
    private var connectGate: CompletableDeferred<Boolean>? = null

    /** Completed when the central reports PoweredOn, so a pending connect can start. */
    @Volatile
    private var radioReadyGate: CompletableDeferred<Unit>? = null

    /**
     * The peripheral a pending connect is waiting on. Set only for a known peripheral, and read
     * on the central's queue when Bluetooth turns back on.
     */
    @Volatile
    private var pendingConnectId: String? = null

    /** True after [central] has accepted the pending connect, so a PoweredOn event may ask again. */
    @Volatile
    private var connectArmed: Boolean = false

    /** Bumped by [disconnectInternal]. A re-arm that captured the old value does not connect. */
    @Volatile
    private var connectAttempt: Int = 0

    /** True once this attempt has seen the link come up. A later PoweredOn must not connect again. */
    @Volatile
    private var linkUp: Boolean = false

    /** Wakes [awaitPendingReady] when the link comes up or the attempt ends. */
    @Volatile
    private var attemptWake: CompletableDeferred<Unit>? = null

    @Volatile
    private var pendingOp: CompletableDeferred<Int>? = null

    private var abandonedAnswers = 0
    private val servicesLeft = ArrayDeque<String>()
    private val properties = mutableMapOf<String, Set<BleCharProperty>>()

    private val inboxes = mutableMapOf<String, Channel<ByteArray>>()
    private val dataPlane = Channel<Pair<String, ByteArray>>(capacity = Channel.UNLIMITED)

    /** True after [disconnect]. A client that is connecting or connected is not retired. */
    fun isRetired(): Boolean = retired

    override fun connect(deviceAddress: String) {
        cancelled = false
        retired = false
        onConnectAttempt?.invoke()
        disconnectInternal(poisonQueues = false, retire = false)
        drainQueues()
        linkDown = false
        stateLock.withLock { abandonedAnswers = 0 }
        val address = deviceAddress.trim()
        if (address.isEmpty()) {
            Libre3Log.e("${Libre3LogMarkers.ERROR}: stored address is empty")
            return
        }
        if (isPeripheralUuid(address)) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: pending connect by peripheral id " +
                    "${Libre3LogMask.mac(address)}, no scan, retrievePeripherals",
            )
            connectPeripheral(address, pending = true)
            return
        }
        val mac = address.uppercase()
        val stored = peripheralIds.load(mac)
        if (stored != null && peripheralIds.isBoundToOther(mac, stored)) {
            if (!radioReady()) return
            Libre3Log.w(
                "${Libre3LogMarkers.SCAN}: stored peripheral id ${Libre3LogMask.mac(stored)} " +
                    "for ${Libre3LogMask.mac(mac)} is held by the other sensor slot. " +
                    "Forgetting it and scanning.",
            )
            peripheralIds.forget(mac)
        } else if (stored != null) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: pending connect, no scan, retrievePeripherals id=" +
                    "${Libre3LogMask.mac(stored)} for ${Libre3LogMask.mac(mac)}",
            )
            when (connectPeripheral(stored, pending = true)) {
                ConnectEnd.READY   -> {
                    matchedMac = mac
                    matchedPeripheralId = stored
                    return
                }
                ConnectEnd.FAILED  -> return
                ConnectEnd.REFUSED -> {
                    if (connectAlreadyConnected(mac, stored)) return
                    if (cancelled) return
                    Libre3Log.w(
                        "${Libre3LogMarkers.SCAN}: stored peripheral id ${Libre3LogMask.mac(stored)} " +
                            "was not known to retrievePeripherals. Scanning for the service instead.",
                    )
                    peripheralIds.forget(mac)
                }
            }
        } else if (!radioReady()) {
            return
        }
        if (cancelled) return
        if (!radioReady()) return
        val found = scanForPeripheral(mac) ?: return
        if (cancelled) return
        if (connectPeripheral(found, pending = false) != ConnectEnd.READY) return
        matchedMac = mac
        matchedPeripheralId = found
    }

    override fun onAuthenticationFinished(succeeded: Boolean, refused: Boolean) {
        val mac = matchedMac
        val id = matchedPeripheralId
        if (mac.isNullOrBlank() || id.isNullOrBlank()) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: authentication finished succeeded=$succeeded " +
                    "with no peripheral to remember",
            )
            return
        }
        if (!succeeded) {
            if (!refused) {
                Libre3Log.i(
                    "${Libre3LogMarkers.SESSION}: authentication failed without a refusal, " +
                        "keeping peripheral id ${Libre3LogMask.mac(id)}",
                )
                return
            }
            peripheralIds.forget(mac)
            matchedPeripheralId = null
            Libre3Log.w(
                "${Libre3LogMarkers.SESSION}: the sensor refused this phone, forgot peripheral id " +
                    "${Libre3LogMask.mac(id)} for ${Libre3LogMask.mac(mac)}",
            )
            return
        }
        if (peripheralIds.isBoundToOther(mac, id)) {
            Libre3Log.w(
                "${Libre3LogMarkers.SESSION}: not storing peripheral id ${Libre3LogMask.mac(id)} " +
                    "for ${Libre3LogMask.mac(mac)}. The other sensor slot already holds it.",
            )
            return
        }
        val written = peripheralIds.saveAndWait(mac, id)
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: stored peripheral id ${Libre3LogMask.mac(id)} " +
                "for ${Libre3LogMask.mac(mac)} after authentication, written=$written",
        )
    }

    override fun disconnect() {
        cancelled = true
        scanGate?.let { if (!it.isCompleted) it.complete("") }
        if (scanning) central.stopScan()
        disconnectInternal(poisonQueues = true, retire = true)
    }

    override fun isConnected(): Boolean = connected && linkId != null

    override fun setLowPower(enabled: Boolean) {
        Libre3Log.w(
            "${Libre3LogMarkers.SESSION}: link low power=$enabled ignored - iOS cannot ask for a " +
                "connection interval, so the radio lease only holds our scans back",
        )
    }

    override fun setNotify(characteristic: String, enabled: Boolean): Boolean {
        val id = linkId
        if (id == null || !connected) return false
        if (!enabled) {
            // The shared central can only turn a channel on. The session's "off then on" still
            // needs this call to succeed so the following "on" runs.
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: notify off for $characteristic has no CoreBluetooth " +
                    "call. The next notify on still subscribes.",
            )
            return true
        }
        val props = stateLock.withLock { properties[characteristic.uppercase()] }
        if (props == null) {
            Libre3Log.w("${Libre3LogMarkers.SESSION}: the sensor has no channel $characteristic")
            return false
        }
        val indicate = BleCharProperty.Indicate in props && BleCharProperty.Notify !in props
        val subscribed = runOp {
            central.enableNotify(id, characteristic, indicate)
        }
        if (subscribed) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: notify $characteristic as " +
                    if (indicate) "indicate" else "notify",
            )
        }
        return subscribed
    }

    override fun write(characteristic: String, payload: ByteArray) {
        for (piece in Libre3BleFraming.fragmentForWrite(payload)) writeOnce(characteristic, piece)
    }

    override fun writeRaw(characteristic: String, payload: ByteArray) {
        writeOnce(characteristic, payload)
    }

    override fun awaitNotifyRaw(characteristic: String, timeoutMs: Long): ByteArray? =
        nextPiece(characteristic, timeoutMs)

    override fun awaitNotify(characteristic: String, exactly: Int, timeoutMs: Long): ByteArray? {
        val assembler = Libre3BleFraming.NotifyReassembler()
        val deadline = nowMs() + timeoutMs
        while (true) {
            val remaining = deadline - nowMs()
            if (remaining <= 0L) return null
            val piece = nextPiece(characteristic, remaining) ?: return null
            if (piece.isEmpty()) return null
            try {
                assembler.feed(piece)
            } catch (e: Libre3FramingException) {
                Libre3Log.w("${Libre3LogMarkers.SESSION}: ${e.message}")
                return null
            }
            if (assembler.availableBytes >= exactly) return assembler.take(exactly)
        }
    }

    override fun awaitDataPlaneNotify(timeoutMs: Long): Pair<String, ByteArray>? {
        if (linkDown) return null
        return poll(dataPlane, timeoutMs)
    }

    /**
     * Feed central events here.
     *
     * The radio is the owner that wires `central.events`. Tests call this directly. Everything
     * below runs on the central's serial queue and must stay short.
     */
    fun onEvent(event: BleCentralEvent) {
        when (event) {
            is BleCentralEvent.Link              -> onLink(event)
            is BleCentralEvent.Services          -> onServices(event)
            is BleCentralEvent.Characteristics   -> onCharacteristics(event)
            is BleCentralEvent.DescriptorWritten -> onDescriptorWritten(event)
            is BleCentralEvent.Written           -> onWritten(event)
            is BleCentralEvent.Value             -> onValue(event)
            is BleCentralEvent.ScanResult        -> onScan(event)
            is BleCentralEvent.ScanFailed        -> onScanFailed(event)
            is BleCentralEvent.Restored          -> onRestored(event)
            is BleCentralEvent.OperationFailed   ->
                Libre3Log.e("${Libre3LogMarkers.ERROR}: central ${event.operation} failed: ${event.message}")

            is BleCentralEvent.AdapterState      -> onAdapter(event)
        }
    }

    private fun radioReady(): Boolean {
        val state = central.adapterState()
        if (state == BleAdapterState.PoweredOn) return true
        Libre3Log.e("${Libre3LogMarkers.ERROR}: Bluetooth not ready, state=$state")
        return false
    }

    private fun connectPeripheral(peripheralId: String, pending: Boolean): ConnectEnd {
        if (cancelled) return ConnectEnd.FAILED
        val gate = CompletableDeferred<Boolean>()
        connectGate = gate
        linkId = peripheralId
        connected = false
        linkDown = false
        linkUp = false
        connectArmed = false
        stateLock.withLock {
            servicesLeft.clear()
            properties.clear()
        }
        if (pending) {
            pendingConnectId = peripheralId
            if (!awaitRadioOn()) {
                pendingConnectId = null
                connectArmed = false
                return ConnectEnd.FAILED
            }
            if (cancelled) return ConnectEnd.FAILED
        }
        // After the radio wait, so a long wait does not keep a delay that has already passed.
        val delay = if (pending) pendingStartDelaySeconds() else 0
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: connect pending=$pending startDelay=${delay}s " +
                "id=${Libre3LogMask.mac(peripheralId)}",
        )
        // Armed before the call returns. A PoweredOn event can arrive from inside central.connect.
        if (pending) connectArmed = true
        if (!central.connect(peripheralId, delay)) {
            linkId = null
            connectGate = null
            pendingConnectId = null
            connectArmed = false
            return ConnectEnd.REFUSED
        }
        // Already up: didConnect may never arrive (restored link, or a cancel that has not finished).
        if (central.isPeripheralConnected(peripheralId)) beginDiscovery(peripheralId)
        val ready = if (pending) {
            awaitPendingReady()
        } else {
            val timeout = connectTimeoutMs + delay * 1000L
            runBlocking { withTimeoutOrNull(timeout) { gate.await() } } == true
        }
        pendingConnectId = null
        connectArmed = false
        if (!ready) {
            if (!cancelled) {
                Libre3Log.w(
                    if (pending && linkUp) {
                        "${Libre3LogMarkers.SESSION}: discovery timed out after the link came up"
                    } else if (pending) {
                        "${Libre3LogMarkers.SESSION}: pending connect ended before the link was up"
                    } else {
                        "${Libre3LogMarkers.SESSION}: connect/discover timed out or failed"
                    },
                )
                disconnectInternal(poisonQueues = true, retire = false)
            }
            return ConnectEnd.FAILED
        }
        drainQueues()
        return ConnectEnd.READY
    }

    /**
     * No timeout until the link is up. Discovery after that is bounded by [connectTimeoutMs].
     */
    private fun awaitPendingReady(): Boolean = runBlocking {
        while (!linkUp && !cancelled) {
            val gate = connectGate
            if (gate == null || gate.isCompleted) break
            val wake = CompletableDeferred<Unit>()
            attemptWake = wake
            if (linkUp || cancelled || connectGate?.isCompleted == true) {
                attemptWake = null
                break
            }
            wake.await()
            attemptWake = null
        }
        if (cancelled) return@runBlocking false
        val gate = connectGate ?: return@runBlocking false
        if (!linkUp) return@runBlocking if (gate.isCompleted) gate.await() else false
        if (gate.isCompleted) return@runBlocking gate.await()
        withTimeoutOrNull(connectTimeoutMs) { gate.await() } == true
    }

    /** One discovery per attempt. didConnect and "already connected" can both ask. */
    private fun beginDiscovery(id: String) {
        val start = stateLock.withLock {
            if (linkUp) {
                false
            } else {
                linkUp = true
                true
            }
        }
        wakeAttempt()
        if (!start) return
        Libre3Log.i("${Libre3LogMarkers.SESSION}: link up, discovering channels")
        central.discoverServices(id)
    }

    private fun wakeAttempt() {
        attemptWake?.let { if (!it.isCompleted) it.complete(Unit) }
    }

    /** Until PoweredOn, or until [disconnect]. One wait: only those two complete the gate. */
    private fun awaitRadioOn(): Boolean {
        if (central.adapterState() == BleAdapterState.PoweredOn) return true
        Libre3Log.i("${Libre3LogMarkers.SESSION}: Bluetooth is off. Waiting before the pending connection.")
        val gate = CompletableDeferred<Unit>()
        radioReadyGate = gate
        if (central.adapterState() == BleAdapterState.PoweredOn || cancelled) {
            radioReadyGate = null
            return !cancelled && central.adapterState() == BleAdapterState.PoweredOn
        }
        runBlocking { gate.await() }
        radioReadyGate = null
        return !cancelled && central.adapterState() == BleAdapterState.PoweredOn
    }

    /** Stored id was not retrieved. Use a peripheral already on the glucose service, or return false to scan. */
    private fun connectAlreadyConnected(mac: String, storedId: String): Boolean {
        val connectedIds = central.connectedPeripherals(listOf(Libre3BluetoothUuids.SERVICE))
        val alternate = Libre3KnownPeripheral.pickConnected(storedId, mac, connectedIds) { id ->
            central.cachedName(id)
        }
        if (alternate == null) return false
        if (peripheralIds.isBoundToOther(mac, alternate)) {
            Libre3Log.w(
                "${Libre3LogMarkers.SCAN}: connected peripheral ${Libre3LogMask.mac(alternate)} " +
                    "is held by the other sensor slot. Not using it.",
            )
            return false
        }
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: stored id was not retrieved. " +
                "Using connected peripheral ${Libre3LogMask.mac(alternate)} " +
                "for ${Libre3LogMask.mac(mac)}, no scan.",
        )
        return when (connectPeripheral(alternate, pending = true)) {
            ConnectEnd.READY   -> {
                matchedMac = mac
                matchedPeripheralId = alternate
                true
            }
            ConnectEnd.FAILED  -> true
            ConnectEnd.REFUSED -> false
        }
    }

    /** Looks for the advertiser of [Libre3BluetoothUuids.SERVICE] whose local name is [mac]. */
    private fun scanForPeripheral(mac: String): String? {
        if (cancelled) return null
        val gate = CompletableDeferred<String>()
        scanGate = gate
        scanning = true
        targetMac = mac
        Libre3Log.i(
            "${Libre3LogMarkers.SCAN}: looking for ${Libre3LogMask.mac(mac)} by name " +
                "on service ${Libre3BluetoothUuids.SERVICE}",
        )
        try {
            central.startScan(listOf(Libre3BluetoothUuids.SERVICE))
            val found = runBlocking { withTimeoutOrNull(scanTimeoutMs) { gate.await() } }
            if (found.isNullOrEmpty() || cancelled) {
                Libre3Log.w("${Libre3LogMarkers.SCAN}: sensor was not seen")
                return null
            }
            Libre3Log.i(
                "${Libre3LogMarkers.SCAN}: sensor seen ${Libre3LogMask.mac(found)}, connecting that peripheral",
            )
            if (!sleep(SCAN_HANDOFF_MS) || cancelled) return null
            return found
        } finally {
            scanning = false
            scanGate = null
            central.stopScan()
        }
    }

    private fun onScan(event: BleCentralEvent.ScanResult) {
        val gate = scanGate ?: return
        if (gate.isCompleted) return
        if (!Libre3AdvertisementMatch.offersGlucoseService(event.serviceUuids)) {
            Libre3Log.i(
                "${Libre3LogMarkers.SCAN}: ignoring ${Libre3LogMask.mac(event.id)} - " +
                    "it did not advertise ${Libre3BluetoothUuids.SERVICE}",
            )
            return
        }
        val mac = targetMac
        if (!Libre3AdvertisementMatch.nameIsStoredAddress(event.name, mac)) {
            Libre3Log.i(
                "${Libre3LogMarkers.SCAN}: ignoring ${Libre3LogMask.mac(event.id)}, " +
                    "name ${Libre3LogMask.mac(event.name)} is not ${Libre3LogMask.mac(mac)}",
            )
            return
        }
        if (peripheralIds.isBoundToOther(mac, event.id)) {
            Libre3Log.w(
                "${Libre3LogMarkers.SCAN}: ignoring ${Libre3LogMask.mac(event.id)} - " +
                    "that peripheral id is held by the other sensor slot",
            )
            return
        }
        Libre3Log.i(
            "${Libre3LogMarkers.SCAN}: advertised name matches stored address " +
                "${Libre3LogMask.mac(mac)} for peripheral ${Libre3LogMask.mac(event.id)}",
        )
        gate.complete(event.id)
    }

    private fun onScanFailed(event: BleCentralEvent.ScanFailed) {
        Libre3Log.w("${Libre3LogMarkers.SCAN}: the search failed, ${event.message}")
        scanGate?.let { if (!it.isCompleted) it.complete("") }
    }

    private fun onLink(event: BleCentralEvent.Link) {
        if (event.id != linkId) return
        if (event.connected && event.status == 0) {
            beginDiscovery(event.id)
            return
        }
        connected = false
        linkUp = false
        linkDown = true
        Libre3Log.i("${Libre3LogMarkers.SESSION}: link down, status=${event.status}")
        finishConnect(false)
        // Wake a write that is still waiting. [completePending] would drop this, because the link
        // is already down, and the write would then sit until its own timeout.
        pendingOp?.complete(event.status.takeIf { it != 0 } ?: GATT_FAILURE)
        poisonQueues()
    }

    private fun onServices(event: BleCentralEvent.Services) {
        if (event.id != linkId) return
        if (event.status != 0) {
            Libre3Log.w("${Libre3LogMarkers.SESSION}: channels discovered, ok=false status=${event.status}")
            finishConnect(false)
            return
        }
        val count = stateLock.withLock {
            servicesLeft.clear()
            event.services.forEach { servicesLeft.add(it.uuid) }
            servicesLeft.size
        }
        Libre3Log.i("${Libre3LogMarkers.SESSION}: channels discovered, services=$count")
        discoverNext(event.id)
    }

    private fun discoverNext(id: String) {
        val next = stateLock.withLock {
            if (servicesLeft.isEmpty()) null else servicesLeft.removeFirst()
        }
        if (next == null) {
            connected = true
            Libre3Log.i("${Libre3LogMarkers.SESSION}: channels ready")
            finishConnect(true)
            return
        }
        central.discoverCharacteristics(id, next)
    }

    private fun onCharacteristics(event: BleCentralEvent.Characteristics) {
        if (event.id != linkId) return
        if (event.status != 0) {
            Libre3Log.w("${Libre3LogMarkers.SESSION}: characteristics status=${event.status}")
            finishConnect(false)
            return
        }
        stateLock.withLock {
            event.characteristics.forEach { characteristic ->
                properties[characteristic.uuid.uppercase()] = characteristic.properties
            }
        }
        discoverNext(event.id)
    }

    private fun onDescriptorWritten(event: BleCentralEvent.DescriptorWritten) {
        if (event.id != linkId) return
        completePending(event.status)
    }

    private fun onWritten(event: BleCentralEvent.Written) {
        if (event.id != linkId) return
        completePending(event.status)
    }

    private fun onValue(event: BleCentralEvent.Value) {
        if (event.id != linkId) return
        val uuid = canonical(event.characteristicUuid)
        val copy = event.data.copyOf()
        if (uuid in DATA_PLANE) {
            dataPlane.trySend(uuid to copy)
            return
        }
        inbox(uuid).trySend(copy)
    }

    /** Keeps the peripheral. Drops frames already queued so an old frame is not read as current glucose. */
    private fun onRestored(event: BleCentralEvent.Restored) {
        val id = linkId
        if (id != null && id in event.ids) {
            Libre3Log.i(
                "${Libre3LogMarkers.SESSION}: iOS handed back this client's link " +
                    "${Libre3LogMask.mac(id)}. Keeping it and dropping queued frames.",
            )
            drainQueues()
            return
        }
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: iOS relaunch handed back ${event.ids.size} " +
                "peripheral(s). Keeping them for the next connect.",
        )
    }

    /** Asks again for the pending connection. iOS drops it when Bluetooth turns off. */
    private fun onAdapter(event: BleCentralEvent.AdapterState) {
        if (event.state != BleAdapterState.PoweredOn) return
        radioReadyGate?.let { if (!it.isCompleted) it.complete(Unit) }
        val id = pendingConnectId ?: return
        val attempt = connectAttempt
        if (!rearmStillDue(attempt, id)) return
        val delay = pendingStartDelaySeconds()
        // disconnectInternal may have run while the delay was computed.
        if (!rearmStillDue(attempt, id)) return
        Libre3Log.i(
            "${Libre3LogMarkers.SESSION}: Bluetooth is on. Asking again for the pending connection " +
                "id=${Libre3LogMask.mac(id)} startDelay=${delay}s",
        )
        if (!rearmStillDue(attempt, id)) return
        val accepted = central.connect(id, delay)
        if (!rearmStillDue(attempt, id)) return
        if (!accepted) {
            Libre3Log.w("${Libre3LogMarkers.SESSION}: the pending connection could not be asked for again")
            finishConnect(false)
            return
        }
        if (central.isPeripheralConnected(id)) beginDiscovery(id)
    }

    private fun rearmStillDue(attempt: Int, id: String): Boolean {
        if (attempt != connectAttempt || cancelled || pendingConnectId != id) return false
        if (!connectArmed || linkUp || connected) return false
        val gate = connectGate
        return gate != null && !gate.isCompleted
    }

    private fun writeOnce(characteristic: String, bytes: ByteArray) {
        val id = linkId
        if (id == null || !connected || linkDown) return
        val wrote = runOp { central.write(id, characteristic, bytes, withResponse = true) }
        if (!wrote) Libre3Log.w("${Libre3LogMarkers.SESSION}: write failed on $characteristic")
    }

    private fun runOp(start: () -> Boolean): Boolean {
        if (linkDown) return false
        return opLock.withLock {
            val op = CompletableDeferred<Int>()
            pendingOp = op
            if (!start()) {
                pendingOp = null
                false
            } else {
                val status = runBlocking { withTimeoutOrNull(operationTimeoutMs) { op.await() } }
                pendingOp = null
                if (status == null) {
                    stateLock.withLock {
                        if (abandonedAnswers < MAX_OWED_ANSWERS) abandonedAnswers++
                    }
                    false
                } else {
                    status == 0
                }
            }
        }
    }

    private fun completePending(status: Int) {
        val swallow = stateLock.withLock {
            if (abandonedAnswers > 0) {
                abandonedAnswers--
                true
            } else {
                false
            }
        }
        if (swallow || linkDown) return
        pendingOp?.complete(status)
    }

    private fun finishConnect(ok: Boolean) {
        connectGate?.complete(ok)
        wakeAttempt()
    }

    private fun disconnectInternal(poisonQueues: Boolean, retire: Boolean) {
        connectAttempt++
        matchedMac = null
        matchedPeripheralId = null
        connected = false
        linkUp = false
        connectArmed = false
        pendingConnectId = null
        stateLock.withLock { servicesLeft.clear() }
        pendingOp?.complete(GATT_FAILURE)
        connectGate?.let { if (!it.isCompleted) it.complete(false) }
        radioReadyGate?.let { if (!it.isCompleted) it.complete(Unit) }
        wakeAttempt()
        linkDown = true
        if (poisonQueues) poisonQueues()
        val id = linkId
        linkId = null
        if (id != null) {
            central.cancel(id)
            lastCloseMs = nowMs()
        }
        if (retire) retired = true
    }

    /** What is left of the advertising tail after the last link closed, in whole seconds. */
    private fun pendingStartDelaySeconds(): Int {
        if (lastCloseMs <= 0L) return 0
        val remainingMs = ADVERTISING_TAIL_MS - (nowMs() - lastCloseMs)
        if (remainingMs <= 0L) return 0
        return ((remainingMs + 999L) / 1000L).toInt()
    }

    private fun nextPiece(characteristic: String, timeoutMs: Long): ByteArray? {
        if (linkDown) return null
        return poll(inbox(characteristic), timeoutMs)
    }

    private fun inbox(uuid: String): Channel<ByteArray> = stateLock.withLock {
        inboxes.getOrPut(uuid.uppercase()) { Channel(capacity = Channel.UNLIMITED) }
    }

    private fun poisonQueues() {
        stateLock.withLock {
            inboxes.values.forEach { it.trySend(LINK_LOST) }
        }
        dataPlane.trySend(LINK_LOST_EVENT)
    }

    private fun drainQueues() {
        stateLock.withLock {
            inboxes.values.forEach { drain(it) }
        }
        drain(dataPlane)
    }

    private fun <T> drain(queue: Channel<T>) {
        var taken = queue.tryReceive()
        while (taken.isSuccess) taken = queue.tryReceive()
    }

    private fun <T> poll(queue: Channel<T>, timeoutMs: Long): T? =
        runBlocking { withTimeoutOrNull(timeoutMs.coerceAtLeast(1L)) { queue.receive() } }

    private enum class ConnectEnd { READY, REFUSED, FAILED }

    internal companion object {

        const val CONNECT_TIMEOUT_MS = 30_000L
        const val SCAN_TIMEOUT_MS = 20_000L
        const val SCAN_HANDOFF_MS = 400L
        const val OPERATION_TIMEOUT_MS = 15_000L

        /**
         * How long a pending connect waits after a link closed, before iOS is asked to start it.
         *
         * Copied from the ONE+ iOS client, which waits out the sensor's advertising tail. It is not
         * proven on a Libre 3. The hardware spike is what should shorten or drop it.
         */
        const val ADVERTISING_TAIL_MS = 30_000L

        private const val MAX_OWED_ANSWERS = 2
        private const val GATT_FAILURE = 257

        private val LINK_LOST = ByteArray(0)
        private val LINK_LOST_EVENT = Libre3BluetoothUuids.GLUCOSE_DATA to LINK_LOST

        private val DATA_PLANE = Libre3BluetoothUuids.DATA_PLANE_CHANNELS.toSet()
        private val KNOWN = (Libre3BluetoothUuids.DATA_PLANE_CHANNELS + Libre3BluetoothUuids.HANDSHAKE_CHANNELS)
            .associateBy { it.uppercase() }

        private val UUID_PATTERN = Regex(
            "(?i)[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}",
        )

        private fun isPeripheralUuid(value: String): Boolean = UUID_PATTERN.matches(value.trim())

        private fun canonical(uuid: String): String = KNOWN[uuid.uppercase()] ?: uuid.uppercase()
    }
}
