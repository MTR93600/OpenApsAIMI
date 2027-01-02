package app.aaps.plugins.source.libre3.emulator

import app.aaps.core.interfaces.pump.ble.Advertisement
import app.aaps.core.interfaces.pump.ble.BleResult
import app.aaps.core.interfaces.pump.ble.BleUuid
import app.aaps.core.interfaces.pump.ble.CharacteristicId
import app.aaps.core.interfaces.pump.ble.CharacteristicProperty
import app.aaps.core.interfaces.pump.ble.DeviceId
import app.aaps.core.interfaces.pump.ble.EmulatedPeripheral
import app.aaps.core.interfaces.pump.ble.GattServices
import app.aaps.core.interfaces.pump.ble.PeripheralLink
import app.aaps.core.interfaces.pump.ble.WriteType
import app.aaps.plugins.source.libre3.crypto.Libre3AesCcm
import app.aaps.plugins.source.libre3.crypto.Libre3CryptoException
import app.aaps.plugins.source.libre3.crypto.Libre3DataPlaneCrypto
import app.aaps.plugins.source.libre3.crypto.Libre3EphemeralKeyPair
import app.aaps.plugins.source.libre3.crypto.Libre3PacketKind
import app.aaps.plugins.source.libre3.crypto.Libre3Phase5Challenge
import app.aaps.plugins.source.libre3.crypto.Libre3Phase6Response
import app.aaps.plugins.source.libre3.gatt.Libre3BleFraming
import app.aaps.plugins.source.libre3.gatt.Libre3BluetoothUuids
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseFrameAssembler
import app.aaps.plugins.source.libre3.session.Libre3SessionAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.concurrent.Volatile
import kotlin.time.Duration.Companion.milliseconds

/**
 * The radio of one emulated Libre 3 sensor: what the phone's Bluetooth finds, connects to and writes to. The sensor
 * itself is in [Libre3Emulator]. The real `Libre3SensorLink` and `Libre3BleSession` talk to it over an emulated central.
 *
 * It answers the pairing commands in their order (first pairing or short reconnect), and after the seven data channels
 * are armed it sends each minute's reading and a health message each 5 minutes, encrypted with the keys of the session.
 */
internal class EmulatedLibre3Peripheral(
    private val emulator: Libre3Emulator,
    private val sensor: Libre3Emulator.Sensor,
    private val scope: CoroutineScope,
) : EmulatedPeripheral {

    override val device: DeviceId = DeviceId(sensor.address)

    override val services: GattServices = GattServices(
        (Libre3BluetoothUuids.HANDSHAKE_CHANNELS.map { id(Libre3BluetoothUuids.SECURITY_SERVICE, it) } +
            Libre3BluetoothUuids.DATA_PLANE_CHANNELS.map { id(Libre3BluetoothUuids.SERVICE, it) })
            .associateWith { setOf(CharacteristicProperty.WRITE, CharacteristicProperty.NOTIFY) }
    )

    /** What the sensor knows about one link. A new link starts from nothing, as a real sensor does. */
    private inner class Session(val link: PeripheralLink) {

        /** The pieces written on each channel since its last command, by the text of the channel. */
        val written = mutableMapOf<String, MutableList<ByteArray>>()
        var firstPairStarted = false
        var sensorKeys: Libre3EphemeralKeyPair? = null
        var firstPairKey: ByteArray? = null
        var challengeKey: ByteArray? = null
        var sensorR1: ByteArray? = null
        var nonce: ByteArray? = null
        var crypto: Libre3DataPlaneCrypto? = null
        var packetNumber = 0
        val armed = mutableSetOf<String>()
        var sender: Job? = null

        /** What the phone wrote on [channel], put together, and cleared. */
        fun take(channel: String): ByteArray = Libre3BleFraming.reassembleWrite(written.remove(channel).orEmpty())
    }

    @Volatile private var session: Session? = null

    /** The driver finds the sensor by its address; iOS by the local name, which is the address with no separators. */
    override fun advertisement(): Advertisement? =
        if (!emulator.reachable(sensor)) null
        else Advertisement(device, name = sensor.address.replace(":", ""), rssi = -60, serviceUuids = emptyList(), manufacturerData = emptyMap(), serviceData = emptyMap())

    override suspend fun onConnect(link: PeripheralLink): Boolean {
        if (!emulator.reachable(sensor)) return false
        session = Session(link)
        return true
    }

    override fun onDisconnect(link: PeripheralLink) {
        val s = session?.takeIf { it.link === link } ?: return
        s.sender?.cancel()
        session = null
    }

    override suspend fun onSubscribe(link: PeripheralLink, characteristic: CharacteristicId): BleResult<Unit> {
        val s = session?.takeIf { it.link === link } ?: return BleResult.Ok(Unit)
        val text = textOf(characteristic)
        if (text in Libre3BluetoothUuids.DATA_PLANE_CHANNELS) {
            s.armed += text
            // The sensor looks at all seven before it starts sending, as a real one does.
            if (s.crypto != null && s.armed.containsAll(Libre3BluetoothUuids.DATA_PLANE_CHANNELS) && s.sender == null)
                s.sender = scope.launch { sendData(s) }
        }
        return BleResult.Ok(Unit)
    }

    override suspend fun onUnsubscribe(link: PeripheralLink, characteristic: CharacteristicId): BleResult<Unit> {
        session?.takeIf { it.link === link }?.armed?.remove(textOf(characteristic))
        return BleResult.Ok(Unit)
    }

    override suspend fun onWrite(link: PeripheralLink, characteristic: CharacteristicId, data: ByteArray, type: WriteType): BleResult<Unit> {
        val s = session?.takeIf { it.link === link } ?: return BleResult.Ok(Unit)
        val text = textOf(characteristic)
        if (text == Libre3BluetoothUuids.SEC_COMMAND_RESPONSE) {
            if (data.size == 1) command(s, data[0])
        } else {
            s.written.getOrPut(text) { mutableListOf() } += data.copyOf()
        }
        return BleResult.Ok(Unit)
    }

    /** One pairing command of the phone. The answers go out a moment after the write is confirmed. */
    private fun command(s: Session, command: Byte) {
        when (command) {
            Libre3SessionAuth.START_AUTHENTICATION       -> {
                s.firstPairStarted = true
                s.firstPairKey = null
            }

            Libre3SessionAuth.LOAD_CERTIFICATE           -> s.written.remove(Libre3BluetoothUuids.SEC_CERT_DATA)

            Libre3SessionAuth.SEND_CERTIFICATE_LOAD_DONE -> {
                val accepted = s.firstPairStarted && s.take(Libre3BluetoothUuids.SEC_CERT_DATA).contentEquals(EmulatedLibre3FirstPair.PHONE_CERT)
                answer(s) { sendCommand(s, if (accepted) Libre3SessionAuth.CERTIFICATE_ACCEPTED else REFUSED) }
            }

            Libre3SessionAuth.GET_CERTIFICATE            -> answer(s) {
                sendCommand(s, Libre3SessionAuth.CERTIFICATE_READY)
                sendPieces(s, Libre3BluetoothUuids.SEC_CERT_DATA, EmulatedLibre3FirstPair.SENSOR_CERT)
            }

            Libre3SessionAuth.VALIDATE_CERTIFICATE       -> s.written.remove(Libre3BluetoothUuids.SEC_CERT_DATA)

            Libre3SessionAuth.SEND_EPHEMERAL_DONE        -> {
                val phonePoint = s.take(Libre3BluetoothUuids.SEC_CERT_DATA)
                val keys = Libre3EphemeralKeyPair.randomForReconnect()
                val key = try {
                    if (!s.firstPairStarted || phonePoint.size != Libre3SessionAuth.PADDED_PUBLIC_KEY_SIZE) null
                    else EmulatedLibre3FirstPair.keyOf(keys.sharedSecret(phonePoint.copyOfRange(0, Libre3SessionAuth.PUBLIC_KEY_SIZE)))
                } catch (_: Libre3CryptoException) {
                    null
                }
                s.sensorKeys = keys
                s.firstPairKey = key
                answer(s) {
                    if (key == null) return@answer sendCommand(s, REFUSED)
                    sendCommand(s, Libre3SessionAuth.EPHEMERAL_READY)
                    sendPieces(s, Libre3BluetoothUuids.SEC_CERT_DATA, keys.publicKey65)
                }
            }

            Libre3SessionAuth.START_AUTHORIZATION        -> {
                // A first pairing of this link uses its new key, a short reconnect the key the sensor kept.
                val key = s.firstPairKey ?: emulator.pairingKeyOf(sensor)
                val sensorR1 = emulator.randomBytes(16)
                val nonce = emulator.randomBytes(Libre3Phase5Challenge.NONCE_SIZE)
                s.challengeKey = key
                s.sensorR1 = sensorR1
                s.nonce = nonce
                s.written.remove(Libre3BluetoothUuids.SEC_CHALLENGE_DATA)
                answer(s) {
                    // A sensor that knows no key of this phone refuses the last step.
                    if (key == null) return@answer sendCommand(s, REFUSED)
                    sendCommand(s, Libre3SessionAuth.CHALLENGE_LOAD_DONE)
                    sendPieces(s, Libre3BluetoothUuids.SEC_CHALLENGE_DATA, sensorR1 + nonce)
                }
            }

            Libre3SessionAuth.SEND_CHALLENGE_LOAD_DONE   -> {
                val phase6 = phase6(s, s.take(Libre3BluetoothUuids.SEC_CHALLENGE_DATA))
                answer(s) {
                    if (phase6 == null) return@answer sendCommand(s, REFUSED)
                    sendCommand(s, Libre3SessionAuth.CHALLENGE_LOAD_DONE)
                    sendPieces(s, Libre3BluetoothUuids.SEC_CHALLENGE_DATA, phase6)
                }
            }

            else                                         -> answer(s) { sendCommand(s, REFUSED) }
        }
    }

    /**
     * Checks Phase 5 (the echo of R1 and the PIN of the last scan) and makes Phase 6 with new keys of the session, or null
     * when the sensor refuses the answer. After a first pairing the sensor keeps the new key from here on.
     */
    private fun phase6(s: Session, wire: ByteArray): ByteArray? {
        val key = s.challengeKey ?: return null
        val sensorR1 = s.sensorR1 ?: return null
        val nonce = s.nonce ?: return null
        val block = EmulatedLibre3FirstPair.PAIRING_BLOCKS.blockFor(key)
        val plaintext = try {
            val phase5 = Libre3Phase5Challenge.decode(wire)
            Libre3AesCcm.decrypt(nonce = nonce, ciphertext = phase5.ciphertext, tag = phase5.tag, aes = block)
        } catch (_: Libre3CryptoException) {
            return null
        }
        if (!plaintext.copyOfRange(0, 16).contentEquals(sensorR1)) return null
        if (!plaintext.copyOfRange(32, 36).contentEquals(emulator.pinOf(sensor))) return null
        emulator.sessionUp(sensor, s.firstPairKey)
        val phoneR2 = plaintext.copyOfRange(16, 32)
        val kEnc = emulator.randomBytes(Libre3DataPlaneCrypto.KEY_SIZE)
        val ivEnc = emulator.randomBytes(Libre3DataPlaneCrypto.IV_SIZE)
        val nonce6 = emulator.randomBytes(Libre3Phase5Challenge.NONCE_SIZE)
        val sealed = Libre3AesCcm.encrypt(nonce = nonce6, plaintext = phoneR2 + sensorR1 + kEnc + ivEnc, tagLength = Libre3Phase6Response.TAG_SIZE, aes = block)
        s.crypto = Libre3DataPlaneCrypto(kEnc, ivEnc)
        s.packetNumber = 0
        return sealed.ciphertext + sealed.tag + nonce6
    }

    /**
     * Each minute's reading after the warm-up, and a health message each 5 minutes, for as long as the link holds. A
     * sensor that has ended sends its health message each minute and no reading; one with a problem sends it each minute too.
     */
    private suspend fun sendData(s: Session) {
        var lastMinute = -1
        while (s.link.isUp) {
            delay(POLL)
            if (!emulator.reachable(sensor) || emulator.linkDropped()) return s.link.drop(STATUS_LINK_TIMEOUT)
            val minute = emulator.minuteOf(sensor)
            if (minute <= lastMinute && !emulator.takeSendNow()) continue
            val first = lastMinute < 0
            lastMinute = minute
            if (first || minute % STATUS_EVERY_MINUTES == 0 || emulator.saysEachMinute(sensor, minute))
                sendFrame(s, Libre3BluetoothUuids.PATCH_STATUS, emulator.statusFor(sensor, minute))
            when (val send = emulator.readingFor(sensor, minute)) {
                Libre3Emulator.Send.Nothing,
                Libre3Emulator.Send.Lost       -> Unit

                Libre3Emulator.Send.Break      -> return s.link.drop(STATUS_LINK_TIMEOUT)

                is Libre3Emulator.Send.Reading -> {
                    val frame = frameOf(s, send.plaintext)
                    val split = Libre3GlucoseFrameAssembler.PREFIX_SIZE
                    val glucose = id(Libre3BluetoothUuids.SERVICE, Libre3BluetoothUuids.GLUCOSE_DATA)
                    s.link.send(glucose, frame.copyOfRange(0, split))
                    s.link.send(glucose, frame.copyOfRange(split, frame.size))
                }
            }
        }
    }

    private fun sendFrame(s: Session, channel: String, plaintext: ByteArray) {
        s.link.send(id(Libre3BluetoothUuids.SERVICE, channel), frameOf(s, plaintext))
    }

    /** The encrypted bytes, then the packet number in two bytes: `seq` and `type`. */
    private fun frameOf(s: Session, plaintext: ByteArray): ByteArray {
        val crypto = s.crypto ?: error("no session keys")
        val number = ++s.packetNumber and 0xFFFF
        return crypto.encrypt(plaintext, number, PACKET_KIND) + byteArrayOf((number and 0xFF).toByte(), (number shr 8).toByte())
    }

    private fun answer(s: Session, block: () -> Unit) {
        scope.launch {
            delay(ANSWER_DELAY)
            if (s.link.isUp) block()
        }
    }

    private fun sendCommand(s: Session, value: Byte) {
        s.link.send(id(Libre3BluetoothUuids.SECURITY_SERVICE, Libre3BluetoothUuids.SEC_COMMAND_RESPONSE), byteArrayOf(value))
    }

    /** A message in pieces of up to 19 bytes, each with a counting byte in front. */
    private fun sendPieces(s: Session, channel: String, message: ByteArray) {
        val characteristic = id(Libre3BluetoothUuids.SECURITY_SERVICE, channel)
        message.toList().chunked(Libre3BleFraming.NOTIFY_CHUNK_SIZE).forEachIndexed { index, piece ->
            s.link.send(characteristic, byteArrayOf(index.toByte()) + piece.toByteArray())
        }
    }

    private fun textOf(characteristic: CharacteristicId): String = characteristic.characteristic.value.uppercase()

    private companion object {

        val POLL = 1_000.milliseconds
        val ANSWER_DELAY = 20.milliseconds

        /** What the sensor answers to a pairing step it refuses. Any byte other than the expected one is a refusal. */
        const val REFUSED: Byte = 0x7F

        /** GATT_CONN_TIMEOUT: what Android gives when a device goes out of range. */
        const val STATUS_LINK_TIMEOUT = 8

        const val STATUS_EVERY_MINUTES = 5

        /** UNVERIFIED: which kind a real sensor puts in the nonce. The driver tries each one. */
        val PACKET_KIND = Libre3PacketKind.PATCH_DATA

        fun id(service: String, characteristic: String) = CharacteristicId(BleUuid.of(service), BleUuid.of(characteristic))
    }
}
