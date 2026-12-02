package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.JvmSecureRandomBytes
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.dashctl.crypto.SpongyCastleAesCcm
import java.math.BigInteger
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import javax.crypto.KeyAgreement

/**
 * [P256Crypto] on java.security, for android and jvm. This is the upstream Android code, kept as it
 * is.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/P256KeyGenerator.kt`, the java.security
 * part of `pod/util/P256Codec.kt`, and `signRaw` / `verifyDer` of `comm/pair/O5CertificateStore.kt`.
 *
 * [publicFromPrivate] is upstream's own affine point multiply: java.security cannot compute a
 * public key from a private key, and cryptography-kotlin can do it on the JVM only with BouncyCastle,
 * which Android does not have. It is not constant time (as upstream). It does not use
 * `BigInteger.TWO`, which Android has only from API 33 (upstream found this on Android 12).
 */
class JvmP256Crypto : P256Crypto {

    override fun generatePrivateKey(): ByteArray {
        val keyPairGenerator = KeyPairGenerator.getInstance("EC")
        keyPairGenerator.initialize(ECGenParameterSpec(CURVE_NAME))
        val keyPair = keyPairGenerator.generateKeyPair()
        val privateKey = keyPair.private as ECPrivateKey
        return privateKey.s.toFixedLengthBytes(P256Codec.SCALAR_LENGTH_BYTES)
    }

    /** Returns the raw 64-byte (X || Y, no 0x04 prefix) public key. */
    override fun publicFromPrivate(privateKey: ByteArray): ByteArray {
        require(privateKey.size == P256Codec.SCALAR_LENGTH_BYTES) {
            "P-256 private key scalar must be ${P256Codec.SCALAR_LENGTH_BYTES} bytes, got ${privateKey.size}"
        }
        val params = ecParameterSpec()
        val s = BigInteger(1, privateKey)
        val publicPoint = multiplyPoint(params.generator, s, params)
        return encodePoint(publicPoint)
    }

    override fun computeSharedSecret(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val ecPrivateKey = decodePrivateKey(privateKey)
        val ecPublicKey = decodePublicKey(publicKey)

        val keyAgreement = KeyAgreement.getInstance("ECDH")
        keyAgreement.init(ecPrivateKey)
        keyAgreement.doPhase(ecPublicKey, true)
        return keyAgreement.generateSecret()
    }

    override fun signRaw(privateKey: ByteArray, data: ByteArray): ByteArray {
        val signature = Signature.getInstance(SIGNATURE_ALGORITHM)
        signature.initSign(decodePrivateKey(privateKey))
        signature.update(data)
        return P256Codec.derSignatureToRaw(signature.sign())
    }

    override fun verifyRaw(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        try {
            val der = P256Codec.rawSignatureToDer(signature)
            val verifier = Signature.getInstance(SIGNATURE_ALGORITHM)
            verifier.initVerify(decodePublicKey(publicKey))
            verifier.update(data)
            verifier.verify(der)
        } catch (_: Exception) {
            false
        }

    private val pointAtInfinity = ECPoint(BigInteger.valueOf(-1), BigInteger.valueOf(-1))

    private fun isInfinity(point: ECPoint) = point == pointAtInfinity

    private fun multiplyPoint(point: ECPoint, scalar: BigInteger, params: ECParameterSpec): ECPoint {
        val p = (params.curve.field as ECFieldFp).p
        val a = params.curve.a

        var result = pointAtInfinity
        var addend = point
        var k = scalar

        while (k.signum() > 0) {
            if (k.testBit(0)) {
                result = addPoints(result, addend, p, a)
            }
            addend = addPoints(addend, addend, p, a)
            k = k.shiftRight(1)
        }
        return result
    }

    private fun addPoints(p1: ECPoint, p2: ECPoint, p: BigInteger, a: BigInteger): ECPoint {
        if (isInfinity(p1)) return p2
        if (isInfinity(p2)) return p1

        val lambda: BigInteger
        if (p1.affineX == p2.affineX) {
            if ((p1.affineY.add(p2.affineY)).mod(p) == BigInteger.ZERO) {
                return pointAtInfinity
            }
            val numerator = p1.affineX.pow(2).multiply(BigInteger.valueOf(3)).add(a).mod(p)
            // Not BigInteger.TWO: Android has it only from API 33, and on Android 12 the pairing failed with NoSuchFieldError.
            val denominator = p1.affineY.multiply(BigInteger.valueOf(2)).mod(p)
            lambda = numerator.multiply(denominator.modInverse(p)).mod(p)
        } else {
            val numerator = p2.affineY.subtract(p1.affineY).mod(p)
            val denominator = p2.affineX.subtract(p1.affineX).mod(p)
            lambda = numerator.multiply(denominator.modInverse(p)).mod(p)
        }

        val x3 = lambda.pow(2).subtract(p1.affineX).subtract(p2.affineX).mod(p)
        val y3 = lambda.multiply(p1.affineX.subtract(x3)).subtract(p1.affineY).mod(p)
        return ECPoint(x3, y3)
    }

    internal companion object {

        const val CURVE_NAME = "secp256r1"
        private const val SIGNATURE_ALGORITHM = "SHA256withECDSA"

        fun ecParameterSpec(): ECParameterSpec {
            val algorithmParameters = AlgorithmParameters.getInstance("EC")
            algorithmParameters.init(ECGenParameterSpec(CURVE_NAME))
            return algorithmParameters.getParameterSpec(ECParameterSpec::class.java)
        }

        fun decodePrivateKey(rawScalar: ByteArray): ECPrivateKey {
            require(rawScalar.size == P256Codec.SCALAR_LENGTH_BYTES) {
                "P-256 private key scalar must be ${P256Codec.SCALAR_LENGTH_BYTES} bytes, got ${rawScalar.size}"
            }
            val params = ecParameterSpec()
            val s = BigInteger(1, rawScalar)
            val keyFactory = KeyFactory.getInstance("EC")
            return keyFactory.generatePrivate(ECPrivateKeySpec(s, params)) as ECPrivateKey
        }

        /** Decodes a raw 64-byte (X || Y, no prefix) public key. */
        fun decodePublicKey(rawPoint: ByteArray): ECPublicKey {
            require(rawPoint.size == P256Codec.RAW_POINT_LENGTH_BYTES) {
                "P-256 public key must be ${P256Codec.RAW_POINT_LENGTH_BYTES} raw bytes (X || Y, no prefix), got ${rawPoint.size}"
            }
            val x = BigInteger(1, rawPoint.copyOfRange(0, P256Codec.SCALAR_LENGTH_BYTES))
            val y = BigInteger(1, rawPoint.copyOfRange(P256Codec.SCALAR_LENGTH_BYTES, P256Codec.RAW_POINT_LENGTH_BYTES))
            val params = ecParameterSpec()
            val keyFactory = KeyFactory.getInstance("EC")
            return keyFactory.generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
        }

        /** Encodes a point as raw 64 bytes (X || Y, no 0x04 prefix). */
        fun encodePoint(point: ECPoint): ByteArray {
            val x = point.affineX.toFixedLengthBytes(P256Codec.SCALAR_LENGTH_BYTES)
            val y = point.affineY.toFixedLengthBytes(P256Codec.SCALAR_LENGTH_BYTES)
            return x + y
        }

        /** Upstream `toFixedLengthBytes`, on the shared byte rules of [P256Codec]. */
        fun BigInteger.toFixedLengthBytes(length: Int): ByteArray = P256Codec.toFixedLength(toByteArray(), length)
    }
}

actual fun platformP256Crypto(): P256Crypto = JvmP256Crypto()

internal actual fun platformAesCcmCipher(): AesCcmCipher = SpongyCastleAesCcm()

internal actual fun platformSecureRandomBytes(): SecureRandomBytes = JvmSecureRandomBytes()
