package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.core.objects.crypto.platformCryptoPrimitives
import app.aaps.pump.omnipod.dashctl.comm.Id
import app.aaps.pump.omnipod.dashctl.comm.Ids
import app.aaps.pump.omnipod.dashctl.comm.message.MessageChannel
import app.aaps.pump.omnipod.dashctl.comm.message.MessagePacket
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendErrorSending
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendResult
import app.aaps.pump.omnipod.dashctl.comm.message.MessageSendSuccess
import app.aaps.pump.omnipod.dashctl.comm.message.MessageType
import app.aaps.pump.omnipod.dashctl.comm.message.StringLengthPrefixEncoding
import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex

/**
 * The pod side of the Omnipod 5 pairing, scripted, behind a [MessageChannel]. It replaces the
 * Mockito `MessageIO` of the upstream `O5LTKExchangerTest`.
 *
 * It checks every message the controller sends and writes what is wrong into [problems]:
 * - SP1 is the pod id, SP2 the fixed GetPodStatus body with its classic CRC;
 * - SPS0 is `00 01 09` with its CRC-16/XMODEM;
 * - SPS2.1 decrypts (AES-CCM, 8-byte tag, the WRITE nonce) to the intermediate CA;
 * - SPS2 decrypts to the TLS certificate and a 64-byte signature that verifies, with the
 *   controller's registered public key, over the 171-byte channel-binding transcript.
 * It derives conf and LTK on its own from the ECDH secret ([podConf], [podLtk]) and answers like a
 * pod: SPS0, SPS1 (its public key and nonce), SPS2.1 (its certificate), SPS2 (its certificate and
 * a signature over the pod transcript), P0.
 *
 * The knobs make it misbehave for the failure tests: [failSendAtSequence], [replyLimit],
 * [sps0Reply], [sps1Reply], [corruptSps2Tag], [p0Reply].
 */
class FakeO5PairingPod(
    private val p256: P256Crypto,
    private val aesCcm: AesCcmCipher,
    private val podId: Id,
    private val controllerPublicKey: ByteArray,
    private val expectedIntermediateCa: ByteArray,
    private val expectedTlsCertificate: ByteArray,
    val podPrivate: ByteArray = p256.generatePrivateKey(),
    val podNonce0: ByteArray = ByteArray(16) { (it + 1).toByte() },
    podCertificatePadding: Int = 0
) : MessageChannel {

    val podPublic: ByteArray = p256.publicFromPrivate(podPrivate)
    /**
     * The pod "certificate": a SEQUENCE around the SubjectPublicKeyInfo of [podPublic]. With
     * `podCertificatePadding` above 0 it also holds an OCTET STRING of that many zero bytes, so the
     * pod answers can be made as long as a real certificate (often 400 to 700 bytes).
     */
    val podCertificate: ByteArray =
        if (podCertificatePadding > 0) TestDer.seq(TestDer.spki(podPublic), TestDer.tlv(0x04, ByteArray(podCertificatePadding)))
        else TestDer.seq(TestDer.spki(podPublic))

    val problems = mutableListOf<String>()

    var failSendAtSequence: Int? = null
    var replyLimit = Int.MAX_VALUE
    var sps0Reply: ByteArray? = null
    var sps1Reply: ByteArray? = null
    var corruptSps2Tag = false
    var p0Reply: ByteArray = byteArrayOf(0xa5.toByte())

    var pdmPublic: ByteArray? = null
        private set
    var podConf: ByteArray? = null
        private set
    var podLtk: ByteArray? = null
        private set

    /** The pod's signature in its SPS2 answer, and the transcript it signed. */
    var podSignature: ByteArray? = null
        private set
    var podTranscript: ByteArray? = null
        private set

    private var pdmNonce = ByteArray(16)
    private var podNonce = podNonce0.copyOf()
    private val replies = ArrayDeque<MessagePacket>()
    private var repliesGiven = 0

    override fun sendMessage(msg: MessagePacket): MessageSendResult {
        val sequence = msg.sequenceNumber.toInt()
        if (failSendAtSequence == sequence) return MessageSendErrorSending("fake pod refuses message $sequence")
        if (msg.type != MessageType.PAIRING) problems += "message $sequence is ${msg.type}, not PAIRING"
        if (msg.destination != Ids.notActivated()) problems += "message $sequence is not sent to the not-activated address"
        when (sequence) {
            1    -> onSp1Sp2(msg.payload)
            2    -> onSps0(msg.payload)
            3    -> onSps1(msg.payload)
            4    -> onSps21(msg.payload)
            5    -> onSps2(msg.payload)
            6    -> onSp0Gp0(msg.payload)
            else -> problems += "unexpected message $sequence"
        }
        return MessageSendSuccess
    }

    override fun receiveMessage(readRTS: Boolean): MessagePacket? {
        if (repliesGiven >= replyLimit) return null
        val reply = replies.removeFirstOrNull() ?: return null
        repliesGiven++
        return reply
    }

    private fun onSp1Sp2(payload: ByteArray) {
        val (sp1, sp2) = readKeys(arrayOf("SP1=", ",SP2="), payload)
        if (!sp1.contentEquals(podId.address)) problems += "SP1 ${sp1.toO5Hex()} is not the pod id"
        val withoutCrc = podId.address + byteArrayOf(0x00, 0x03, 0x0e, 0x01, 0x00)
        val crc = O5LTKExchanger.classicCrc16(withoutCrc)
        val expected = withoutCrc + byteArrayOf((crc ushr 8).toByte(), crc.toByte())
        if (!sp2.contentEquals(expected)) problems += "SP2 ${sp2.toO5Hex()} is not ${expected.toO5Hex()}"
    }

    private fun onSps0(payload: ByteArray) {
        val sps0 = readKeys(arrayOf("SPS0="), payload)[0]
        if (!sps0.contentEquals(byteArrayOf(0x00, 0x01, 0x09, 0xa2.toByte(), 0x18))) problems += "SPS0 ${sps0.toO5Hex()}"
        reply("SPS0=", sps0Reply ?: byteArrayOf(0x00, 0x00, 0x09, 0x91.toByte(), 0x29), 2)
    }

    private fun onSps1(payload: ByteArray) {
        val sps1 = readKeys(arrayOf("SPS1="), payload)[0]
        if (sps1.size != 80) {
            problems += "SPS1 has ${sps1.size} bytes"
            return
        }
        val pdmPub = sps1.copyOfRange(0, 64)
        pdmPublic = pdmPub
        pdmNonce = sps1.copyOfRange(64, 80)
        val shared = p256.computeSharedSecret(podPrivate, pdmPub)
        val derived = platformCryptoPrimitives().sha256Bytes(kdfInput(pdmPub, podPublic, shared))
        podConf = derived.copyOfRange(0, 16)
        podLtk = derived.copyOfRange(16, 32)
        reply("SPS1=", sps1Reply ?: (podPublic + podNonce0), 3)
    }

    private fun onSps21(payload: ByteArray) {
        val sps21 = readKeys(arrayOf("SPS2.1="), payload)[0]
        val conf = podConf
        if (conf == null) {
            problems += "SPS2.1 before SPS1"
            return
        }
        val plain = aesCcm.decrypt(conf, nonce(0x01, pdmNonce, podNonce), ByteArray(0), sps21, 8)
        if (!plain.contentEquals(expectedIntermediateCa)) problems += "SPS2.1 is not the intermediate CA"
        pdmNonce = O5KeyExchange.addToCounter(pdmNonce, 1)
        reply("SPS2.1=", aesCcm.encrypt(conf, nonce(0x02, podNonce, pdmNonce), ByteArray(0), podCertificate, 8), 4)
        podNonce = O5KeyExchange.addToCounter(podNonce, 1)
    }

    private fun onSps2(payload: ByteArray) {
        val sps2 = readKeys(arrayOf("SPS2="), payload)[0]
        val conf = podConf
        val pdmPub = pdmPublic
        if (conf == null || pdmPub == null) {
            problems += "SPS2 before SPS1"
            return
        }
        val plain = aesCcm.decrypt(conf, nonce(0x01, pdmNonce, podNonce), ByteArray(0), sps2, 8)
        val tls = plain.copyOfRange(0, plain.size - 64)
        val signature = plain.copyOfRange(plain.size - 64, plain.size)
        if (!tls.contentEquals(expectedTlsCertificate)) problems += "SPS2 is not the TLS certificate"
        val transcript = byteArrayOf(0x01) + O5KeyExchange.FIRMWARE_ID + ByteArray(4) + pdmPub + podPublic + pdmNonce + podNonce
        if (!p256.verifyRaw(controllerPublicKey, transcript, signature)) problems += "SPS2 signature does not verify"
        pdmNonce = O5KeyExchange.addToCounter(pdmNonce, 1)

        val podSide = byteArrayOf(0x02) + ByteArray(4) + O5KeyExchange.FIRMWARE_ID + podPublic + pdmPub + podNonce + pdmNonce
        val podSig = p256.signRaw(podPrivate, podSide)
        podTranscript = podSide
        podSignature = podSig
        val encrypted = aesCcm.encrypt(conf, nonce(0x02, podNonce, pdmNonce), ByteArray(0), podCertificate + podSig, 8)
        if (corruptSps2Tag) encrypted[encrypted.size - 1] = (encrypted[encrypted.size - 1].toInt() xor 0x01).toByte()
        reply("SPS2=", encrypted, 5)
        podNonce = O5KeyExchange.addToCounter(podNonce, 1)
    }

    private fun onSp0Gp0(payload: ByteArray) {
        if (!payload.decodeToString().startsWith("SP0,GP0")) problems += "SP0GP0 ${payload.toO5Hex()}"
        reply("P0=", p0Reply, 6)
    }

    private fun reply(key: String, payload: ByteArray, sequence: Int) {
        replies.addLast(
            MessagePacket(
                type = MessageType.PAIRING,
                source = podId,
                destination = podId,
                payload = StringLengthPrefixEncoding.formatKeys(arrayOf(key), arrayOf(payload)),
                sequenceNumber = sequence.toByte()
            )
        )
    }

    /**
     * Reads the controller's key/value payload with its own code, not with the parser under test,
     * so a shared bug cannot cancel out: each key, then a 2-byte big endian length, then the value.
     * The payload must end right after the last value.
     */
    private fun readKeys(keys: Array<String>, payload: ByteArray): Array<ByteArray> {
        var at = 0
        val values = keys.map { key ->
            val keyBytes = key.encodeToByteArray()
            check(payload.copyOfRange(at, at + keyBytes.size).contentEquals(keyBytes)) { "key $key not found" }
            at += keyBytes.size
            val length = ((payload[at].toInt() and 0xff) * 256) + (payload[at + 1].toInt() and 0xff)
            at += 2
            payload.copyOfRange(at, at + length).also { at += length }
        }
        check(at == payload.size) { "${payload.size - at} bytes left after the last key" }
        return values.toTypedArray()
    }

    private fun nonce(direction: Byte, first: ByteArray, second: ByteArray): ByteArray =
        byteArrayOf(direction) + first.copyOfRange(0, 6) + second.copyOfRange(0, 6)

    companion object {

        /** The O5 key derivation input, written out on its own from the protocol description. */
        fun kdfInput(pdmPublic: ByteArray, podPublic: ByteArray, sharedSecret: ByteArray): ByteArray {
            fun length(value: Int): ByteArray = ByteArray(8) { i -> if (i == 7) value.toByte() else 0 }
            return length(6) + O5KeyExchange.FIRMWARE_ID +
                length(4) + ByteArray(4) +
                length(pdmPublic.size) + pdmPublic +
                length(podPublic.size) + podPublic +
                length(sharedSecret.size) + sharedSecret
        }
    }
}
