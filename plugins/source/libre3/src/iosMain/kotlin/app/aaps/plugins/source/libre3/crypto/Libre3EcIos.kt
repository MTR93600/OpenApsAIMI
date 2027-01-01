package app.aaps.plugins.source.libre3.crypto

import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.SHA256
import kotlin.coroutines.cancellation.CancellationException

/**
 * The iOS half of the curve work.
 *
 * Key generation, the shared secret and signature checking go through cryptography-kotlin
 * 0.6.0. On Apple its default provider is CryptoKit. The calls used here are the blocking
 * ones, because the shared declarations are ordinary functions and a `runBlocking` around
 * them can stall the queue that asked for the key.
 *
 * The bytes match the Android half. A private scalar is 32 bytes, high byte first. A public
 * point is 65 bytes, `0x04` then X then Y. A shared secret is the X coordinate, 32 bytes,
 * high byte first, which is what `KeyAgreement("ECDH")` returns. A signature arrives in the
 * tagged DER form, which is what `SHA256withECDSA` checks.
 *
 * The point multiply is not a service of the phone. [Libre3P256Math] already does it in
 * shared code, and this file only forwards the call.
 */

/** 32 bytes, the size of one P-256 coordinate and of a private scalar. */
private const val COORDINATE_SIZE = 32

/** 65 bytes, an uncompressed point: `0x04` then X then Y. */
private const val PUBLIC_KEY_SIZE = 65

/** The group order n. A scalar outside `1 .. n-1` is not a private key. */
private val P256_ORDER: ByteArray = hex(
    "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551"
)

private val provider = CryptographyProvider.Default

internal actual fun libre3P256GenerateKeyPair(): Libre3P256KeyPairBytes {
    val pair = provider.get(ECDH).keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
    val scalar = fixedCoordinate(pair.privateKey.encodeToByteArrayBlocking(EC.PrivateKey.Format.RAW))
    val public65 = uncompressedPublic(pair.publicKey.encodeToByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed))
    return Libre3P256KeyPairBytes(privateScalarBE = scalar, publicKey65 = public65)
}

internal actual fun libre3P256ValidateKeyMaterial(privateScalarBE: ByteArray, publicPoint65: ByteArray) {
    val scalar = scalar32(privateScalarBE)
    if (scalar.all { it == 0.toByte() } || unsignedCompare(scalar, P256_ORDER) >= 0) {
        throw Libre3CryptoException(
            "this key material does not belong to the P-256 curve: the private scalar is outside the group order"
        )
    }
    // A short point throws IndexOutOfBoundsException here, the same way the Android copy does.
    val point = uncompressedPoint(publicPoint65)
    try {
        // Scalar 1 returns the point when it is on the curve, and refuses it when it is not.
        val one = ByteArray(70)
        one[0] = 1
        Libre3P256Math.scalarMultiply(one, point.copyOfRange(1, PUBLIC_KEY_SIZE))
    } catch (e: Libre3CryptoException) {
        throw Libre3CryptoException("this key material does not belong to the P-256 curve: ${e.message}")
    }
    try {
        val ecdh = provider.get(ECDH)
        // Only the check matters: a decoder refuses key material that is not on the curve.
        val _ = ecdh.privateKeyDecoder(EC.Curve.P256).decodeFromByteArrayBlocking(EC.PrivateKey.Format.RAW, scalar)
        val _ = ecdh.publicKeyDecoder(EC.Curve.P256)
            .decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed, point)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw Libre3CryptoException("this key material does not belong to the P-256 curve: ${e.message}")
    }
}

internal actual fun libre3P256SharedSecret(privateScalarBE: ByteArray, peerPoint65: ByteArray): ByteArray {
    val ecdh = provider.get(ECDH)
    val privateKey = ecdh.privateKeyDecoder(EC.Curve.P256)
        .decodeFromByteArrayBlocking(EC.PrivateKey.Format.RAW, scalar32(privateScalarBE))
    val peer = ecdh.publicKeyDecoder(EC.Curve.P256)
        .decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed, uncompressedPoint(peerPoint65))
    val secret = privateKey.sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(peer)
    return sharedSecretBytes(secret)
}

internal actual fun libre3VerifyEcdsaSha256(
    signerPoint65: ByteArray,
    payload: ByteArray,
    derSignature: ByteArray,
): Boolean {
    val publicKey = try {
        provider.get(ECDSA).publicKeyDecoder(EC.Curve.P256)
            .decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed, uncompressedPoint(signerPoint65))
    } catch (e: CancellationException) {
        throw e
    } catch (e: IndexOutOfBoundsException) {
        // A point that is too short to read is the same failure the Android copy lets out.
        throw e
    } catch (_: Exception) {
        // A key this phone cannot read is not a verified one.
        return false
    }
    // The shape is checked here and not left to the provider. Its CryptoKit interop reads the
    // signature with `try!`, so bytes that are not an ASN.1 object end the PROCESS
    // (`CryptoKitASN1Error.invalidASN1Object`, signal 5) instead of raising something catchable.
    // Measured on the simulator: the 64 raw bytes of `r || s` kill the app on this line, while the
    // Android copy only answers false. No caller can reach that today - Libre3SensorCert builds
    // the tagged form itself from a fixed size - but this function promises an answer, not a crash.
    if (!isEcdsaDerSignature(derSignature)) return false
    return try {
        publicKey.signatureVerifier(SHA256, ECDSA.SignatureFormat.DER)
            .tryVerifySignatureBlocking(payload, derSignature)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        // A signature this phone cannot read is not a verified one.
        false
    }
}

/**
 * True when [der] is a well formed `SEQUENCE { INTEGER r, INTEGER s }` and nothing else.
 *
 * A P-256 signature never needs more than 70 body bytes, so the length is always the short form.
 * Anything longer, shorter, or with a trailing byte is refused rather than handed to the provider.
 */
private fun isEcdsaDerSignature(der: ByteArray): Boolean {
    if (der.size < 8 || der.size > 72) return false
    if (der[0] != 0x30.toByte()) return false
    val body = der[1].toInt() and 0xFF
    if (body >= 0x80 || body != der.size - 2) return false
    var at = 2
    repeat(2) {
        if (at + 1 >= der.size) return false
        if (der[at] != 0x02.toByte()) return false
        val length = der[at + 1].toInt() and 0xFF
        if (length == 0 || length >= 0x80) return false
        at += 2 + length
        if (at > der.size) return false
    }
    return at == der.size
}

internal actual fun libre3P256ScalarMultiply(
    scalarWindowLE: ByteArray,
    sensorPointXYBE: ByteArray,
): Libre3P256Window70 = Libre3P256Math.scalarMultiply(scalarWindowLE, sensorPointXYBE)

/** A big number as a fixed width coordinate, high byte first. Same rule as the Android copy. */
private fun fixedCoordinate(value: ByteArray): ByteArray {
    val trimmed =
        if (value.size > COORDINATE_SIZE) value.copyOfRange(value.size - COORDINATE_SIZE, value.size) else value
    return ByteArray(COORDINATE_SIZE - trimmed.size) + trimmed
}

/**
 * The shared secret as 32 bytes, high byte first.
 *
 * A provider may drop a leading zero, or keep one extra zero that only marks the sign. Either
 * way the bytes that remain are the same 32 the Android `generateSecret` call returns.
 */
private fun sharedSecretBytes(secret: ByteArray): ByteArray {
    if (secret.size == COORDINATE_SIZE) return secret.copyOf()
    if (secret.size == COORDINATE_SIZE + 1 && secret[0] == 0.toByte()) return secret.copyOfRange(1, secret.size)
    if (secret.size < COORDINATE_SIZE) return ByteArray(COORDINATE_SIZE - secret.size) + secret
    throw Libre3CryptoException("the platform returned a shared secret of ${secret.size} bytes, not $COORDINATE_SIZE")
}

/** 32 bytes, high byte first, from whatever width the caller held the scalar in. */
private fun scalar32(privateScalarBE: ByteArray): ByteArray {
    if (privateScalarBE.size == COORDINATE_SIZE) return privateScalarBE.copyOf()
    var start = 0
    while (start < privateScalarBE.size && privateScalarBE[start] == 0.toByte()) start++
    val magnitude = privateScalarBE.size - start
    if (magnitude > COORDINATE_SIZE) {
        throw Libre3CryptoException(
            "this key material does not belong to the P-256 curve: the private scalar does not fit in 32 bytes"
        )
    }
    val out = ByteArray(COORDINATE_SIZE)
    if (magnitude > 0) {
        privateScalarBE.copyInto(out, COORDINATE_SIZE - magnitude, start, privateScalarBE.size)
    }
    return out
}

/**
 * `0x04` then X then Y.
 *
 * The Android copy never reads the first byte, so a different marker in front of the same
 * coordinates is still the same point. A point that is too short throws here.
 */
private fun uncompressedPoint(point65: ByteArray): ByteArray {
    val x = point65.copyOfRange(1, 1 + COORDINATE_SIZE)
    val y = point65.copyOfRange(1 + COORDINATE_SIZE, PUBLIC_KEY_SIZE)
    return byteArrayOf(0x04) + x + y
}

/** The 65 byte form, whether the provider already wrote the `0x04` or only wrote X and Y. */
private fun uncompressedPublic(encoded: ByteArray): ByteArray {
    if (encoded.size == PUBLIC_KEY_SIZE && encoded[0] == 0x04.toByte()) return encoded.copyOf()
    if (encoded.size == COORDINATE_SIZE * 2) return byteArrayOf(0x04) + encoded
    throw Libre3CryptoException("the platform did not return an uncompressed P-256 point")
}

/** High byte first. Both arrays are 32 bytes. */
private fun unsignedCompare(left: ByteArray, right: ByteArray): Int {
    for (index in left.indices) {
        val difference = (left[index].toInt() and 0xFF) - (right[index].toInt() and 0xFF)
        if (difference != 0) return difference
    }
    return 0
}

private fun hex(text: String): ByteArray = ByteArray(text.length / 2) {
    text.substring(it * 2, it * 2 + 2).toInt(16).toByte()
}
