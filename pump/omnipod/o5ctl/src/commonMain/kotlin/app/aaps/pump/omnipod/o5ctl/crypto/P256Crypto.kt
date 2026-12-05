package app.aaps.pump.omnipod.o5ctl.crypto

/**
 * NIST P-256 (secp256r1) for Omnipod 5 pairing and command signing: key generation, ECDH key
 * agreement and ECDSA with SHA-256.
 *
 * All keys are raw bytes, in the format upstream uses (see [P256Codec]):
 * - private key: the 32-byte big-endian scalar;
 * - public key: 64 bytes, X || Y, without the 0x04 prefix;
 * - signature: 64 bytes, r || s.
 *
 * Ported from milos/o5 `pump/omnipod/omnipod5/.../pod/util/P256KeyGenerator.kt` (key generation and
 * ECDH) and the signing part of `O5CertificateStore.kt`. Upstream is one Android class on
 * java.security. Here it is a seam: `JvmP256Crypto` (android and jvm) keeps the upstream
 * java.security code, `IosP256Crypto` uses the default cryptography-kotlin provider. The common tests
 * run the same vectors on both, so both give the same bytes.
 */
interface P256Crypto {

    /** A new random private key, 32 bytes. */
    fun generatePrivateKey(): ByteArray

    /** The 64-byte public key (X || Y) of a 32-byte [privateKey]. */
    fun publicFromPrivate(privateKey: ByteArray): ByteArray

    /**
     * The raw ECDH shared secret (the X coordinate of the agreed point, 32 bytes, not hashed) of our
     * 32-byte [privateKey] and their 64-byte [publicKey]. Any hashing is the job of the caller, as
     * upstream.
     */
    fun computeSharedSecret(privateKey: ByteArray, publicKey: ByteArray): ByteArray

    /** ECDSA with SHA-256 of [data] with the 32-byte [privateKey]. Returns r || s, 64 bytes. */
    fun signRaw(privateKey: ByteArray, data: ByteArray): ByteArray

    /**
     * Checks a 64-byte r || s [signature] of [data] against the 64-byte [publicKey].
     * Returns false, and never throws, for a wrong signature and for any bad input (wrong size,
     * a point that is not on the curve, r or s out of range).
     */
    fun verifyRaw(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean
}

/** The [P256Crypto] of this platform. */
expect fun platformP256Crypto(): P256Crypto
