package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.objects.crypto.platformCryptoPrimitives
import app.aaps.pump.omnipod.dashctl.comm.exceptions.MessageIOException
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex

/**
 * Runs the Omnipod 5 pairing key exchange (the "SPS1"/"SPS2" handshake): makes the controller's
 * ephemeral P-256 key pair and nonce, combines them with the pod's ephemeral public key and nonce
 * and the ECDH shared secret into a SHA-256 derived confirmation value ([conf]) and long term key
 * ([ltk]), and gives the nonce and transcript helpers the rest of the O5 pairing needs to build and
 * check SPS2 and SPS2.1.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../comm/pair/O5KeyExchange.kt` (itself from
 * OmnipodKit's O5KeyExchange.swift, loopandlearn/OmnipodKit). Differences required by common code:
 * - keys through [P256Crypto] instead of `P256KeyGenerator`, the nonce through `dashctl`
 *   [SecureRandomBytes] instead of `RandomByteGenerator`, SHA-256 through `:core:objects`
 *   `platformCryptoPrimitives` instead of `MessageDigest`;
 * - the 8-byte little-endian nonce counter and the 8-byte big-endian length fields are written by
 *   hand instead of with `java.nio.ByteBuffer`. Same bytes.
 * The order of construction is the same as upstream: nonce first, then the private key.
 */
class O5KeyExchange(
    private val aapsLogger: AAPSLogger,
    private val p256: P256Crypto,
    randomBytes: SecureRandomBytes,
    /** The certificate-derived controller ID (4 bytes, big-endian). */
    val controllerIdData: ByteArray
) {

    enum class Direction { WRITE, READ }

    var pdmNonce: ByteArray = randomBytes.nextBytes(NONCE_SIZE)
        private set
    val pdmPrivate: ByteArray = p256.generatePrivateKey()
    val pdmPublic: ByteArray = p256.publicFromPrivate(pdmPrivate)

    var podPublic: ByteArray = ByteArray(PUBLIC_KEY_SIZE)
        private set
    var podNonce: ByteArray = ByteArray(NONCE_SIZE)
        private set

    var conf: ByteArray = ByteArray(CMAC_SIZE)
        private set
    var ltk: ByteArray = ByteArray(CMAC_SIZE)
        private set

    init {
        if (pdmNonce.size != NONCE_SIZE) {
            throw PairingException("pdmNonce size ${pdmNonce.size} != expected $NONCE_SIZE")
        }
        if (pdmPublic.size != PUBLIC_KEY_SIZE) {
            throw PairingException("pdmPublic size ${pdmPublic.size} != expected $PUBLIC_KEY_SIZE")
        }
        aapsLogger.debug(LTag.PUMPBTCOMM, "O5KeyExchange init: controllerId=${controllerIdData.toO5Hex()}")
    }

    /**
     * Takes the pod's SPS1 payload (its ephemeral public key and nonce), then derives [conf] and
     * [ltk] from the ECDH shared secret.
     *
     * @throws MessageIOException if [payload] is not exactly PUBLIC_KEY_SIZE + NONCE_SIZE bytes.
     */
    fun o5UpdatePodPublicData(payload: ByteArray) {
        if (payload.size != PUBLIC_KEY_SIZE + NONCE_SIZE) {
            throw MessageIOException(
                "Invalid SPS1 payload size: ${payload.size}, expected ${PUBLIC_KEY_SIZE + NONCE_SIZE}"
            )
        }
        podPublic = payload.copyOfRange(0, PUBLIC_KEY_SIZE)
        podNonce = payload.copyOfRange(PUBLIC_KEY_SIZE, PUBLIC_KEY_SIZE + NONCE_SIZE)
        aapsLogger.debug(LTag.PUMPBTCOMM, "pdmPublic (${pdmPublic.size}): ${pdmPublic.toO5Hex()}")
        aapsLogger.debug(LTag.PUMPBTCOMM, "podPublic (${podPublic.size}): ${podPublic.toO5Hex()}")
        aapsLogger.debug(LTag.PUMPBTCOMM, "pdmNonce (${pdmNonce.size}): ${pdmNonce.toO5Hex()}")
        aapsLogger.debug(LTag.PUMPBTCOMM, "podNonce (${podNonce.size}): ${podNonce.toO5Hex()}")
        o5GenerateKeys()
    }

    private fun o5GenerateKeys() {
        val sharedSecret = p256.computeSharedSecret(pdmPrivate, podPublic)

        val data = bigEndianU64(FIRMWARE_ID.size) + FIRMWARE_ID +
            bigEndianU64(4) + byteArrayOf(0x00, 0x00, 0x00, 0x00) +
            bigEndianU64(pdmPublic.size) + pdmPublic +
            bigEndianU64(podPublic.size) + podPublic +
            bigEndianU64(sharedSecret.size) + sharedSecret

        val derivedKey = platformCryptoPrimitives().sha256Bytes(data)
        if (derivedKey.size != 32) {
            throw PairingException("SHA-256 output size ${derivedKey.size} != expected 32")
        }
        conf = derivedKey.copyOfRange(0, 16)
        ltk = derivedKey.copyOfRange(16, 32)
        aapsLogger.debug(LTag.PUMPBTCOMM, "Derived conf (${conf.size}): ${conf.toO5Hex()}, ltk ${ltk.size} bytes")
    }

    /**
     * Builds the 13-byte AES-CCM nonce for an SPS2/SPS2.1 message in the given [direction]:
     * `[directionByte] || first6(senderNonce) || first6(receiverNonce)`.
     */
    fun getSPSNonce(direction: Direction): ByteArray {
        if (pdmNonce.size < 6 || podNonce.size < 6) {
            return ByteArray(0)
        }
        val pdmSlice = pdmNonce.copyOfRange(0, 6)
        val podSlice = podNonce.copyOfRange(0, 6)

        val nonce = when (direction) {
            Direction.WRITE -> byteArrayOf(0x01) + pdmSlice + podSlice
            Direction.READ  -> byteArrayOf(0x02) + podSlice + pdmSlice
        }
        return nonce
    }

    /** Increments the controller's (write) or the pod's (read) nonce by one, see [addToCounter]. */
    fun incrementNonce(direction: Direction) {
        when (direction) {
            Direction.WRITE -> pdmNonce = addToCounter(pdmNonce, 1)
            Direction.READ  -> podNonce = addToCounter(podNonce, 1)
        }
    }

    /**
     * Builds the 171-byte channel-binding transcript for SPS2.1 signing, from the controller's
     * point of view:
     * `[0x01] || FIRMWARE_ID(6) || zeros(4) || pdmPublic(64) || podPublic(64) || pdmNonce(16) || podNonce(16)`
     */
    fun buildChannelBindingTranscript(): ByteArray {
        val transcript = byteArrayOf(0x01) +
            FIRMWARE_ID +
            byteArrayOf(0x00, 0x00, 0x00, 0x00) +
            pdmPublic +
            podPublic +
            pdmNonce +
            podNonce

        check(transcript.size == TRANSCRIPT_SIZE) {
            "Channel-binding transcript size mismatch: got ${transcript.size}, expected $TRANSCRIPT_SIZE"
        }
        return transcript
    }

    /**
     * Builds the pod's (peer) variant of the channel-binding transcript, to check the pod's own
     * SPS2 signature. Must only be called AFTER: controller sent SPS2.1 (pdmNonce +1), received pod
     * SPS2.1 (podNonce +1), sent SPS2 (pdmNonce +2 total), received pod SPS2 (podNonce +2 total),
     * that is from the `o5ValidatePodSps2` step of [O5LTKExchanger].
     *
     * At that point the pod's own nonce when it built ITS transcript was one step behind the
     * controller's current podNonce, so [podNonce] is decremented by one here to match.
     *
     * Layout: `[0x02] || zeros(4) || FIRMWARE_ID(6) || podPublic(64) || pdmPublic(64) || podNonceAdjusted(16) || pdmNonce(16)`
     */
    fun buildPodChannelBindingTranscript(): ByteArray {
        val podNonceAdjusted = addToCounter(podNonce, -1)

        val transcript = byteArrayOf(0x02) +
            byteArrayOf(0x00, 0x00, 0x00, 0x00) +
            FIRMWARE_ID +
            podPublic +
            pdmPublic +
            podNonceAdjusted +
            pdmNonce

        check(transcript.size == TRANSCRIPT_SIZE) {
            "Pod channel-binding transcript size mismatch: got ${transcript.size}, expected $TRANSCRIPT_SIZE"
        }
        return transcript
    }

    companion object {

        const val CMAC_SIZE = 16
        const val PUBLIC_KEY_SIZE = 64
        const val NONCE_SIZE = 16
        private const val TRANSCRIPT_SIZE = 171

        /** Fixed 6-byte value taken from the PDM firmware. [O5LTKExchanger] uses it too. */
        val FIRMWARE_ID: ByteArray = byteArrayOf(0x9b.toByte(), 0x0a, 0xb9.toByte(), 0x6a, 0x76, 0xf4.toByte())

        /**
         * Adds [delta] to the first 8 bytes of [nonce], read as a little-endian UInt64 counter (as
         * Swift's `load(as: UInt64.self)` on little-endian Apple hardware), wrapping on overflow
         * and underflow. Bytes 8 and up stay as they are. Returns a new array.
         */
        internal fun addToCounter(nonce: ByteArray, delta: Long): ByteArray {
            var counter = 0L
            for (i in 0 until 8) counter = counter or ((nonce[i].toLong() and 0xFF) shl (8 * i))
            val changed = counter + delta
            val result = nonce.copyOf()
            for (i in 0 until 8) result[i] = (changed ushr (8 * i)).toByte()
            return result
        }

        /** [value] as an 8-byte big-endian length field (Swift `UInt64(...).bigEndian`). */
        private fun bigEndianU64(value: Int): ByteArray {
            val v = value.toLong()
            return ByteArray(8) { i -> (v ushr (8 * (7 - i))).toByte() }
        }
    }
}
