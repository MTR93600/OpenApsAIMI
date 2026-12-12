package app.aaps.plugins.dexcomg6.gatt

import app.aaps.core.interfaces.pump.ble.session.BleAdapterState
import app.aaps.core.interfaces.pump.ble.session.BleCentral
import app.aaps.core.interfaces.pump.ble.session.BleCentralEvent
import app.aaps.core.interfaces.pump.ble.session.BleCharProperty
import app.aaps.plugins.dexcomg6.G6Characteristic
import app.aaps.plugins.dexcomg6.G6Log
import app.aaps.plugins.dexcomg6.G6LogMarkers
import app.aaps.plugins.dexcomg6.G6Uuids
import app.aaps.plugins.dexcomg6.radio.G6GattClient
import app.aaps.plugins.dexcomg6.radio.G6Packet
import app.aaps.plugins.dexcomg6.radio.g6CharacteristicOf
import app.aaps.plugins.dexcomg6.radio.g6SameUuid
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ClosedReceiveChannelException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.time.Clock

/**
 * [G6GattClient] on CoreBluetooth, through [BleCentral].
 *
 * The order is the same as Android: connect, discover, subscribe authentication (indicate).
 * Control (indicate) and backfill (notify) follow in [openControl], after the authentication and
 * the bond (CGMBLEKit `enableNotify(shouldWaitForBond:)`). CoreBluetooth picks notify or indicate
 * from the characteristic itself. Passing `indicate` tells our central which one we asked for.
 *
 * [connectPending] is how the driver waits for the next window: `connectPeripheral` has no time
 * limit, iOS keeps it open while the app is suspended and wakes the app when the transmitter
 * comes (Trio's BluetoothManager does the same). A sleeping thread cannot do that.
 *
 * There is no bond API. [createBond] returns true so the driver still sends the bond request.
 * [awaitBondComplete] cannot know the answer: it opens a pairing window for the next encrypted
 * step and returns true. The real check is [openControl]: the control characteristic needs the
 * encrypted link, so a pairing the person cancelled makes it fail, and the driver counts that as a
 * failed pairing (and stops asking after two). [isBonded] stays false because the platform cannot
 * tell. [removeBond] stays false: the person forgets the transmitter in Settings.
 *
 * A link that iOS restored is not continued in the middle: the session starts again from the
 * authentication, and a packet that arrives before [connect] or [connectPending] is dropped.
 *
 * ⚠️ ASYNC IMPACT: [connect], [write] and [awaitPacket] block the caller. [onEvent] runs on
 * the central queue and must not call those methods.
 */
class G6GattClientIos(
    private val central: BleCentral,
    private val nowMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : G6GattClient {

    @Volatile private var linkId: String? = null
    @Volatile private var connected = false
    @Volatile private var lastStatus: Int? = null
    @Volatile private var setupDone = false
    @Volatile private var ready: CompletableDeferred<String>? = null
    @Volatile private var pendingOp: CompletableDeferred<Int>? = null
    @Volatile private var pairingUntilMs = 0L
    @Volatile private var inbound = Channel<G6Packet>(capacity = INBOUND_CAPACITY)

    private var steps: List<Step> = emptyList()
    private var stepIndex = 0
    private var controlStep: Step? = null
    private var backfillStep: Step? = null
    @Volatile private var controlOpen = false

    private data class Step(val uuid: String, val indicate: Boolean, val label: String)

    override val keepsPendingConnect: Boolean get() = true

    override fun connect(deviceAddress: String) {
        if (!open(deviceAddress, startDelaySeconds = 0, timeoutMs = CONNECT_TIMEOUT_MS)) {
            error("G6_GATT: connect timeout ${CONNECT_TIMEOUT_MS}ms")
        }
    }

    override fun connectPending(deviceAddress: String, startDelaySeconds: Int, timeoutMs: Long): Boolean =
        open(deviceAddress, startDelaySeconds, timeoutMs)

    /** Connect and subscribe to authentication. False on timeout (the request is cancelled). */
    private fun open(deviceAddress: String, startDelaySeconds: Int, timeoutMs: Long): Boolean {
        disconnectInternal(poison = false)
        if (deviceAddress.isBlank()) error("G6_GATT: device identifier is blank")
        if (central.adapterState() != BleAdapterState.PoweredOn) error("G6_GATT: Bluetooth is off")
        val latch = CompletableDeferred<String>()
        ready = latch
        setupDone = false
        controlOpen = false
        stepIndex = 0
        steps = emptyList()
        controlStep = null
        backfillStep = null
        inbound = Channel(capacity = INBOUND_CAPACITY)
        linkId = deviceAddress
        if (!central.connect(deviceAddress, startDelaySeconds)) {
            linkId = null
            ready = null
            error("G6_GATT: central refused the connection")
        }
        val outcome = runBlocking { withTimeoutOrNull(timeoutMs) { latch.await() } }
        if (outcome == null) {
            disconnectInternal(poison = true)
            G6Log.w("${G6LogMarkers.SESSION}: no connection after ${timeoutMs}ms")
            return false
        }
        if (outcome != READY_OK) {
            disconnectInternal(poison = true)
            error("G6_GATT: $outcome")
        }
        inbound = Channel(capacity = INBOUND_CAPACITY)
        G6Log.i("${G6LogMarkers.SESSION}: GATT ready")
        return true
    }

    override fun openControl() {
        if (controlOpen) return
        val id = linkId ?: error("G6_GATT: not connected")
        val control = controlStep ?: error("G6_GATT: control characteristic missing")
        subscribeBlocking(id, control)
        backfillStep?.let { subscribeBlocking(id, it) }
        controlOpen = true
        G6Log.i("${G6LogMarkers.SESSION}: control and backfill subscribed")
    }

    /**
     * One subscription after setup. The first one on control may sit on the iOS pairing dialog,
     * so it gets the pairing window that [awaitBondComplete] opened.
     */
    private fun subscribeBlocking(id: String, step: Step) {
        if (!connected) error("G6_GATT: not connected")
        val op = CompletableDeferred<Int>()
        pendingOp = op
        val timeout = takePairingTimeout(OP_TIMEOUT_MS)
        if (!central.enableNotify(id, step.uuid, step.indicate)) error("G6_GATT: ${step.label} subscribe refused")
        val status = runBlocking { withTimeoutOrNull(timeout) { op.await() } }
        if (status == null) error("G6_GATT: ${step.label} subscribe timeout")
        if (status != 0) error("G6_GATT: ${step.label} subscribe status=$status")
    }

    override fun disconnect() {
        disconnectInternal(poison = true)
    }

    override fun isConnected(): Boolean = connected && linkId != null

    override fun lastLinkDownStatus(): Int? = lastStatus

    override fun write(characteristic: G6Characteristic, bytes: ByteArray) {
        val id = linkId ?: error("G6_GATT: not connected")
        if (!connected) error("G6_GATT: not connected")
        val op = CompletableDeferred<Int>()
        pendingOp = op
        val timeout = takePairingTimeout(OP_TIMEOUT_MS)
        val accepted = central.write(id, characteristic.uuid, bytes, withResponse = true)
        if (!accepted) error("G6_GATT: write ${characteristic.name} refused")
        val status = runBlocking { withTimeoutOrNull(timeout) { op.await() } }
        if (status == null) error("G6_GATT: write ${characteristic.name} timeout")
        if (status != 0) error("G6_GATT: write ${characteristic.name} status=$status")
        G6Log.d("${G6LogMarkers.SESSION}: wrote ${characteristic.name} ${bytes.size}b")
    }

    override fun awaitPacket(timeoutMs: Long): G6Packet? {
        val channel = inbound
        return runBlocking {
            withTimeoutOrNull(timeoutMs) {
                try {
                    channel.receive()
                } catch (_: ClosedReceiveChannelException) {
                    null
                }
            }
        }
    }

    override fun isBonded(): Boolean = false

    override fun createBond(): Boolean {
        G6Log.i(
            "${G6LogMarkers.SESSION}: createBond on iOS waits for the system pairing dialog " +
                "on the next encrypted write",
        )
        return true
    }

    override fun awaitBondComplete(timeoutMs: Long): Boolean {
        pairingUntilMs = nowMs() + timeoutMs
        G6Log.i("${G6LogMarkers.SESSION}: iOS pairing window ${timeoutMs}ms")
        return true
    }

    override fun removeBond(): Boolean {
        G6Log.e(
            "${G6LogMarkers.ERROR}: removeBond is not possible on iOS. " +
                "Forget the transmitter in Settings, Bluetooth.",
        )
        return false
    }

    fun onEvent(event: BleCentralEvent) {
        when (event) {
            is BleCentralEvent.Link -> onLink(event)
            is BleCentralEvent.Services -> onServices(event)
            is BleCentralEvent.Characteristics -> onCharacteristics(event)
            is BleCentralEvent.DescriptorWritten -> onDescriptor(event)
            is BleCentralEvent.Written -> onWritten(event)
            is BleCentralEvent.Value -> onValue(event)
            is BleCentralEvent.Restored -> onRestored(event)
            is BleCentralEvent.OperationFailed ->
                G6Log.e("${G6LogMarkers.ERROR}: central ${event.operation} failed: ${event.message}")
            is BleCentralEvent.AdapterState,
            is BleCentralEvent.ScanResult,
            is BleCentralEvent.ScanFailed,
            -> Unit
        }
    }

    private fun onLink(event: BleCentralEvent.Link) {
        if (event.id != linkId) return
        if (event.connected && event.status == 0) {
            connected = true
            G6Log.i("${G6LogMarkers.SESSION}: connected, discovering services")
            central.discoverServices(event.id)
            return
        }
        lastStatus = event.status
        connected = false
        G6Log.w("${G6LogMarkers.SESSION}: disconnected status=${event.status}")
        finishReady("disconnected status=${event.status}")
        failOp()
        poison()
    }

    private fun onServices(event: BleCentralEvent.Services) {
        if (event.id != linkId) return
        if (event.status != 0) {
            finishReady("discover status=${event.status}")
            return
        }
        val service = event.services.firstOrNull { g6SameUuid(it.uuid, G6Uuids.CGM_SERVICE) }
        if (service == null) {
            finishReady("CGM service missing")
            return
        }
        if (service.characteristics.isEmpty()) {
            central.discoverCharacteristics(event.id, service.uuid)
            return
        }
        beginSubscriptions(service.characteristics.map { it.uuid to it.properties })
    }

    private fun onCharacteristics(event: BleCentralEvent.Characteristics) {
        if (event.id != linkId) return
        if (event.status != 0) {
            finishReady("characteristics status=${event.status}")
            return
        }
        beginSubscriptions(event.characteristics.map { it.uuid to it.properties })
    }

    private fun beginSubscriptions(characteristics: List<Pair<String, Set<BleCharProperty>>>) {
        val auth = characteristics.firstOrNull { g6SameUuid(it.first, G6Uuids.AUTHENTICATION) }
        val control = characteristics.firstOrNull { g6SameUuid(it.first, G6Uuids.CONTROL) }
        val backfill = characteristics.firstOrNull { g6SameUuid(it.first, G6Uuids.BACKFILL) }
        if (auth == null || control == null) {
            finishReady("auth or control characteristic missing")
            return
        }
        // Only authentication now. Control and backfill wait for openControl().
        steps = listOf(Step(auth.first, indicate = indicates(auth.second), label = "auth"))
        controlStep = Step(control.first, indicate = indicates(control.second), label = "control")
        backfillStep = backfill?.let { Step(it.first, indicate = false, label = "backfill") }
        stepIndex = 0
        subscribeCurrent()
    }

    private fun subscribeCurrent() {
        val id = linkId ?: return
        val step = steps.getOrNull(stepIndex)
        if (step == null) {
            setupDone = true
            finishReady(READY_OK)
            return
        }
        if (!central.enableNotify(id, step.uuid, step.indicate)) {
            finishReady("${step.label} subscribe refused")
        }
    }

    private fun onDescriptor(event: BleCentralEvent.DescriptorWritten) {
        if (event.id != linkId) return
        if (!setupDone) {
            if (event.status != 0) {
                finishReady("subscribe status=${event.status}")
                return
            }
            stepIndex += 1
            subscribeCurrent()
            return
        }
        if (event.status == 0) completeOp(0) else failOp()
    }

    private fun onWritten(event: BleCentralEvent.Written) {
        if (event.id != linkId) return
        if (event.status == 0) completeOp(0) else completeOp(event.status)
    }

    private fun onValue(event: BleCentralEvent.Value) {
        if (event.id != linkId) return
        val characteristic = g6CharacteristicOf(event.characteristicUuid) ?: return
        val packet = G6Packet(characteristic, event.data.copyOf())
        val result = inbound.trySend(packet)
        if (result.isFailure) G6Log.w("${G6LogMarkers.SESSION}: dropped a ${characteristic.name} packet")
    }

    private fun onRestored(event: BleCentralEvent.Restored) {
        val id = linkId ?: return
        if (id !in event.ids) return
        G6Log.e("${G6LogMarkers.ERROR}: iOS restored this link. It is dropped so old frames are not read as glucose.")
        connected = false
        linkId = null
        finishReady("restored")
        failOp()
        poison()
    }

    private fun indicates(properties: Set<BleCharProperty>): Boolean = BleCharProperty.Indicate in properties

    private fun finishReady(value: String) {
        val latch = ready
        if (latch != null && !latch.isCompleted) latch.complete(value)
    }

    private fun completeOp(status: Int) {
        val op = pendingOp
        if (op != null && !op.isCompleted) op.complete(status)
    }

    private fun failOp() {
        completeOp(-1)
    }

    private fun poison() {
        inbound.close()
    }

    private fun takePairingTimeout(base: Long): Long {
        val until = pairingUntilMs
        pairingUntilMs = 0L
        val remaining = until - nowMs()
        return if (remaining > base) remaining else base
    }

    private fun disconnectInternal(poison: Boolean) {
        val id = linkId
        connected = false
        linkId = null
        setupDone = false
        controlOpen = false
        finishReady("disconnected")
        failOp()
        if (poison) poison()
        if (id != null) {
            central.cancel(id)
            central.release(id)
        }
    }

    companion object {
        private const val READY_OK = "ok"
        private const val CONNECT_TIMEOUT_MS = 15_000L
        private const val OP_TIMEOUT_MS = 8_000L
        private const val INBOUND_CAPACITY = 32
    }
}
