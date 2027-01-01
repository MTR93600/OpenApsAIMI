package app.aaps.plugins.source.libre3.gatt

import app.aaps.core.interfaces.pump.ble.BleLink
import app.aaps.core.interfaces.pump.ble.BleResult
import app.aaps.core.interfaces.pump.ble.CharacteristicId
import app.aaps.core.interfaces.pump.ble.CharacteristicProperty
import app.aaps.core.interfaces.pump.ble.LinkState
import app.aaps.core.interfaces.pump.ble.Subscription
import app.aaps.core.interfaces.pump.ble.WriteType
import app.aaps.plugins.source.libre3.Libre3Log
import app.aaps.plugins.source.libre3.Libre3LogMarkers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * [Libre3LinkIo] over a [BleLink] of the shared `BleCentral`.
 *
 * A router in [scope] reads the link's data once and puts each piece in the inbox of its channel, as it came: the
 * command channel answers with one piece whose first byte is the answer, the certificate and challenge channels send
 * pieces with a counter, and the data channels send pieces whose length is part of the meaning. One rule for all three
 * would break two of them. The inboxes close when the link ends, so no wait runs on after it.
 *
 * Use one per link, in a scope that ends with the link.
 */
class Libre3BleLinkIo(
    private val link: BleLink,
    scope: CoroutineScope,
    private val operationTimeout: Duration = OPERATION_TIMEOUT,
) : Libre3LinkIo {

    /** Each characteristic of the sensor by its text, from what the link found. */
    private val ids: Map<String, CharacteristicId> =
        link.services.characteristics.keys.associateBy { it.characteristic.value.uppercase() }

    private val inboxes: Map<String, Channel<ByteArray>> =
        Libre3BluetoothUuids.HANDSHAKE_CHANNELS.associateWith { Channel(Channel.UNLIMITED) }
    private val dataPlane = Channel<Pair<String, ByteArray>>(Channel.UNLIMITED)

    init {
        scope.launch {
            try {
                link.incoming.collect { piece ->
                    val text = piece.characteristic.characteristic.value.uppercase()
                    when {
                        text in DATA_PLANE      -> dataPlane.trySend(text to piece.data)
                        inboxes[text] != null   -> inboxes.getValue(text).trySend(piece.data)
                        else                    -> Libre3Log.w("${Libre3LogMarkers.SESSION}: ${piece.data.size}b on a channel nobody reads")
                    }
                }
            } finally {
                inboxes.values.forEach { it.close() }
                dataPlane.close()
            }
        }
    }

    override val isUp: Boolean get() = link.state.value == LinkState.Up

    override suspend fun setNotify(characteristic: String, enabled: Boolean): Boolean {
        val id = idOf(characteristic) ?: return false
        val result = if (enabled) link.subscribe(id, subscriptionOf(id), operationTimeout) else link.unsubscribe(id, operationTimeout)
        if (result is BleResult.Failed) Libre3Log.w("${Libre3LogMarkers.SESSION}: channel $characteristic on=$enabled failed, ${result.failure}")
        return result is BleResult.Ok
    }

    override suspend fun write(characteristic: String, payload: ByteArray): Boolean {
        // One piece at a time, each confirmed by the sensor before the next one.
        for (piece in Libre3BleFraming.fragmentForWrite(payload)) if (!writeRaw(characteristic, piece)) return false
        return true
    }

    override suspend fun writeRaw(characteristic: String, payload: ByteArray): Boolean {
        val id = idOf(characteristic) ?: return false
        val result = link.write(id, payload, WriteType.WITH_RESPONSE, operationTimeout)
        if (result is BleResult.Failed) Libre3Log.w("${Libre3LogMarkers.SESSION}: write of ${payload.size}b on $characteristic failed, ${result.failure}")
        return result is BleResult.Ok
    }

    override suspend fun awaitNotifyRaw(characteristic: String, timeoutMs: Long): ByteArray? {
        val inbox = inboxes[characteristic] ?: return null
        return withTimeoutOrNull(timeoutMs.milliseconds) { inbox.receiveCatching().getOrNull() }
    }

    override suspend fun awaitNotify(characteristic: String, exactly: Int, timeoutMs: Long): ByteArray? {
        // A new holder per message: a message cut short by a lost link must leave nothing for the next one.
        val assembler = Libre3BleFraming.NotifyReassembler()
        val started = TimeSource.Monotonic.markNow()
        while (true) {
            val remaining = timeoutMs - started.elapsedNow().inWholeMilliseconds
            if (remaining <= 0L) return null
            val piece = awaitNotifyRaw(characteristic, remaining) ?: return null
            try {
                assembler.feed(piece)
            } catch (e: Libre3FramingException) {
                // A piece was lost, so anything built from here would be wrong. This ends the session attempt.
                Libre3Log.w("${Libre3LogMarkers.SESSION}: ${e.message}")
                return null
            }
            if (assembler.availableBytes >= exactly) return assembler.take(exactly)
        }
    }

    override suspend fun awaitDataPlaneNotify(timeoutMs: Long): Pair<String, ByteArray>? =
        withTimeoutOrNull(timeoutMs.milliseconds) { dataPlane.receiveCatching().getOrNull() }

    private fun idOf(characteristic: String): CharacteristicId? =
        ids[characteristic.uppercase()] ?: null.also { Libre3Log.w("${Libre3LogMarkers.SESSION}: the sensor has no channel $characteristic") }

    /**
     * Indications only when the channel offers nothing else. A channel that offers both is asked for notifications, as
     * the driver always did: `Subscription.AUTO` would ask for indications there.
     */
    private fun subscriptionOf(id: CharacteristicId): Subscription {
        val properties = link.services.characteristics[id].orEmpty()
        val indicateOnly = CharacteristicProperty.INDICATE in properties && CharacteristicProperty.NOTIFY !in properties
        return if (indicateOnly) Subscription.INDICATE else Subscription.NOTIFY
    }

    companion object {

        /** One write or subscription. The driver always gave the sensor this long. */
        val OPERATION_TIMEOUT: Duration = 15_000.milliseconds

        private val DATA_PLANE: Set<String> = Libre3BluetoothUuids.DATA_PLANE_CHANNELS.toSet()
    }
}
