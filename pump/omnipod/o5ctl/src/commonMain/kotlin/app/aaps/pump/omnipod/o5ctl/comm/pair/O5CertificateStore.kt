package app.aaps.pump.omnipod.o5ctl.comm.pair

import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.pump.omnipod.dashctl.comm.exceptions.PairingException
import app.aaps.pump.omnipod.dashctl.comm.pair.CommandSigner
import app.aaps.pump.omnipod.o5ctl.crypto.P256Codec
import app.aaps.pump.omnipod.o5ctl.crypto.P256Crypto
import app.aaps.pump.omnipod.o5ctl.crypto.platformP256Crypto
import app.aaps.pump.omnipod.o5ctl.util.JavaBase64
import app.aaps.pump.omnipod.o5ctl.util.hex08Upper
import app.aaps.pump.omnipod.o5ctl.util.toO5Hex

/**
 * The PKI material for Omnipod 5 pairing and pod command signing. Key and certificate data come
 * from [O5RegistrationData].
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../comm/pair/O5CertificateStore.kt` (itself from
 * OmnipodKit's O5CertificateStore.swift, loopandlearn/OmnipodKit). Certificate fields (public key,
 * serial number) are read by the same hand-written byte search as upstream. Differences required by
 * common code:
 * - P-256 goes through [P256Crypto] instead of java.security (`P256KeyGenerator`, `Signature`);
 * - the DER signature helpers are in [P256Codec], written without `BigInteger`, same bytes;
 * - [verifySignature] reads a DER signature with [P256Codec.canonicalDerSignatureToRawOrNull]
 *   instead of letting java.security read it. A signature that is not canonical DER is treated as
 *   "not DER" and tried as raw 64 bytes, as upstream does when java.security refuses it;
 * - `String.format` in the logs is replaced by helpers that give the same text.
 *
 * @throws PairingException if no registration data is available for the controller id, or if the
 *   stored public key does not match the one computed from the private key (corrupted or tampered
 *   registration data).
 */
class O5CertificateStore(
    private val aapsLogger: AAPSLogger,
    private val p256: P256Crypto,
    controllerId: Long
) : CommandSigner {

    val registration: O5RegistrationData =
        O5RegistrationData.get(controllerId)
            ?: throw PairingException("No O5 registration data found for controller id 0x${hex08Upper(controllerId)}")

    val controllerId: Long get() = registration.controllerId
    val controllerIdData: ByteArray get() = registration.controllerIdData

    private val signingPrivateKeyRaw: ByteArray = registration.privateKey

    /** The raw 64-byte (X || Y) public key of the secondary P-256 signing key. */
    val signingPublicKeyRaw: ByteArray

    init {
        require(signingPrivateKeyRaw.size == P256Codec.SCALAR_LENGTH_BYTES) {
            "Secondary key scalar must be exactly ${P256Codec.SCALAR_LENGTH_BYTES} bytes"
        }

        signingPublicKeyRaw = p256.publicFromPrivate(signingPrivateKeyRaw)

        if (!signingPublicKeyRaw.contentEquals(registration.publicKey)) {
            aapsLogger.error(
                LTag.PUMPBTCOMM,
                "O5 signing public key does NOT match expected secondary public key for controller 0x${hex08Upper(controllerId)}"
            )
            throw PairingException(
                "O5 signing public key mismatch for controller id 0x${hex08Upper(controllerId)}"
            )
        }

        val tlsCert = registration.tlsCertificate
        val intermediateCA = registration.intermediateCA
        val tlsSerial = tlsCert?.let { extractSerialNumber(it) }
        aapsLogger.debug(
            LTag.PUMPBTCOMM,
            "O5CertificateStore initialized for controller 0x${hex08Upper(controllerId)} " +
                "(source=${O5RegistrationData.source(controllerId)}): " +
                "tlsCert=${tlsCert?.size?.toString() ?: "null"} bytes, " +
                "intermediateCA=${intermediateCA?.size?.toString() ?: "null"} bytes, " +
                "tlsSerial=${tlsSerial?.toO5Hex() ?: "unavailable"}, " +
                "signingPublicKey=${signingPublicKeyRaw.size} bytes"
        )
        if (tlsCert != null && extractP256PublicKey(tlsCert) == null) {
            aapsLogger.warn(
                LTag.PUMPBTCOMM,
                "O5CertificateStore: could not extract P-256 public key from TLS certificate for controller 0x${hex08Upper(controllerId)}"
            )
        }
    }

    /** Signs [data] with the secondary key and returns the raw signature (r || s, 64 bytes). */
    override fun signRaw(data: ByteArray): ByteArray {
        val raw = p256.signRaw(signingPrivateKeyRaw, data)
        aapsLogger.debug(
            LTag.PUMPBTCOMM,
            "O5 signRaw: signed ${data.size} bytes with secondary key -> ${raw.size}-byte raw signature"
        )
        return raw
    }

    companion object {

        /**
         * Verifies an ECDSA signature against a raw 64-byte (X || Y) public key. Takes [signature]
         * in DER or in raw 64-byte (r || s) form, trying DER first, as the Swift original and
         * upstream do. Returns false, never throws, for any bad input.
         */
        fun verifySignature(
            signature: ByteArray,
            data: ByteArray,
            publicKeyRaw: ByteArray,
            p256: P256Crypto = platformP256Crypto()
        ): Boolean {
            if (publicKeyRaw.size != P256Codec.RAW_POINT_LENGTH_BYTES) return false

            P256Codec.canonicalDerSignatureToRawOrNull(signature)?.let { return p256.verifyRaw(publicKeyRaw, data, it) }

            if (signature.size == P256Codec.RAW_SIGNATURE_LENGTH_BYTES) {
                return p256.verifyRaw(publicKeyRaw, data, signature)
            }

            return false
        }

        /** Upstream name, kept for the ported tests: see [P256Codec.derSignatureToRaw]. */
        internal fun derSignatureToRaw(der: ByteArray): ByteArray = P256Codec.derSignatureToRaw(der)

        /** Upstream name, kept for the ported tests: see [P256Codec.rawSignatureToDer]. */
        internal fun rawSignatureToDer(raw: ByteArray): ByteArray = P256Codec.rawSignatureToDer(raw)

        private val p256SpkiHeader = byteArrayOf(
            0x30, 0x59.toByte(),
            0x30, 0x13,
            0x06, 0x07, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x02, 0x01,
            0x06, 0x08, 0x2a, 0x86.toByte(), 0x48, 0xce.toByte(), 0x3d, 0x03, 0x01, 0x07,
            0x03, 0x42,
            0x00,
            0x04
        )

        /** Extracts the raw P-256 public key (64 bytes, x || y) from a base64 DER certificate. */
        fun extractP256PublicKey(certDERBase64: String): ByteArray? {
            val certDER = try {
                JavaBase64.decode(certDERBase64)
            } catch (_: IllegalArgumentException) {
                return null
            }
            return extractP256PublicKey(certDER)
        }

        /**
         * Extracts the raw P-256 public key (64 bytes, x || y) from DER certificate bytes.
         * Searches for the known SubjectPublicKeyInfo DER header of P-256 keys, then takes the
         * 64-byte raw EC point (without the leading 0x04).
         */
        fun extractP256PublicKey(certDER: ByteArray): ByteArray? {
            val header = p256SpkiHeader
            val headerLen = header.size
            val keyLen = 64

            if (certDER.size < headerLen + keyLen) return null

            val lastPossibleStart = certDER.size - headerLen - keyLen
            for (i in 0..lastPossibleStart) {
                var matches = true
                for (j in 0 until headerLen) {
                    if (certDER[i + j] != header[j]) {
                        matches = false
                        break
                    }
                }
                if (matches) {
                    val keyStart = i + headerLen
                    return certDER.copyOfRange(keyStart, keyStart + keyLen)
                }
            }
            return null
        }

        /**
         * Extracts the serial number from a DER X.509 certificate.
         *
         * Handles v3 certificates (with the explicit version tag `a0 03 02 01 02`) and v1
         * certificates (no version tag: the serial comes right after the TBSCertificate SEQUENCE).
         * As upstream, a broken long-form length can throw IllegalArgumentException.
         */
        fun extractSerialNumber(certDER: ByteArray): ByteArray? {
            val v3Pattern = byteArrayOf(0xa0.toByte(), 0x03, 0x02, 0x01, 0x02, 0x02)
            val v3PatternIndex = indexOf(certDER, v3Pattern)
            if (v3PatternIndex >= 0) {
                val serialLenOffset = v3PatternIndex + v3Pattern.size
                if (serialLenOffset >= certDER.size) return null
                val serialLen = certDER[serialLenOffset].toInt() and 0xFF
                val serialStart = serialLenOffset + 1
                if (serialLen <= 0 || serialStart + serialLen > certDER.size) return null
                return certDER.copyOfRange(serialStart, serialStart + serialLen)
            }

            if (certDER.size <= 4 || certDER[0] != 0x30.toByte()) return null
            val (_, outerContentStart) = P256Codec.readDerLength(certDER, 1)
            if (outerContentStart >= certDER.size || certDER[outerContentStart] != 0x30.toByte()) return null
            val (_, tbsContentStart) = P256Codec.readDerLength(certDER, outerContentStart + 1)
            if (tbsContentStart >= certDER.size) return null

            if (certDER[tbsContentStart] != 0x02.toByte()) return null
            val lenOffset = tbsContentStart + 1
            if (lenOffset >= certDER.size) return null
            val serialLen = certDER[lenOffset].toInt() and 0xFF
            val serialStart = lenOffset + 1
            if (serialLen <= 0 || serialStart + serialLen > certDER.size) return null
            return certDER.copyOfRange(serialStart, serialStart + serialLen)
        }

        private fun indexOf(haystack: ByteArray, needle: ByteArray): Int {
            if (needle.isEmpty() || haystack.size < needle.size) return -1
            outer@ for (i in 0..haystack.size - needle.size) {
                for (j in needle.indices) {
                    if (haystack[i + j] != needle[j]) continue@outer
                }
                return i
            }
            return -1
        }
    }
}
