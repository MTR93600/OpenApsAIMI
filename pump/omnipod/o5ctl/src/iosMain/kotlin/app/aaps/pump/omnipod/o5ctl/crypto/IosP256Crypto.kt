package app.aaps.pump.omnipod.o5ctl.crypto

import app.aaps.pump.omnipod.dashctl.crypto.AesCcmCipher
import app.aaps.pump.omnipod.dashctl.crypto.SecureRandomBytes
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosAesCcmCipher
import app.aaps.pump.omnipod.dashctl.ios.crypto.IosSecureRandomBytes
import dev.whyoleg.cryptography.CryptographyProvider
import dev.whyoleg.cryptography.algorithms.EC
import dev.whyoleg.cryptography.algorithms.ECDH
import dev.whyoleg.cryptography.algorithms.ECDSA
import dev.whyoleg.cryptography.algorithms.SHA256

/**
 * [P256Crypto] on iOS: the default provider of cryptography-kotlin 0.6.0
 * (`CryptographyProvider.Default` with provider-optimal), the same library `:core:objects` uses for
 * P-256 on iOS. On Apple that provider can be CryptoKit, Security (SecKey) or OpenSSL 3; no test
 * checks which one serves ECDH and ECDSA here. The common vector tests check the bytes. OmnipodKit
 * (loopandlearn) does the same in Swift with CryptoKit `P256.KeyAgreement` and `P256.Signing`.
 *
 * cryptography-kotlin's RAW public key is the 65-byte 0x04 || X || Y form. The O5 protocol uses
 * 64 bytes (X || Y), so this class converts with [P256Codec]. Its signatures are r || s (64 bytes),
 * the format upstream gets from `derSignatureToRaw`. The common vector tests check both.
 */
class IosP256Crypto : P256Crypto {

    private val provider = CryptographyProvider.Default

    override fun generatePrivateKey(): ByteArray =
        provider.get(ECDH).keyPairGenerator(EC.Curve.P256).generateKeyBlocking()
            .privateKey.encodeToByteArrayBlocking(EC.PrivateKey.Format.RAW)

    override fun publicFromPrivate(privateKey: ByteArray): ByteArray {
        require(privateKey.size == P256Codec.SCALAR_LENGTH_BYTES) {
            "P-256 private key scalar must be ${P256Codec.SCALAR_LENGTH_BYTES} bytes, got ${privateKey.size}"
        }
        val uncompressed = ecdhPrivate(privateKey).getPublicKeyBlocking()
            .encodeToByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed)
        return P256Codec.rawFromUncompressed(uncompressed)
    }

    override fun computeSharedSecret(privateKey: ByteArray, publicKey: ByteArray): ByteArray {
        val peer = provider.get(ECDH).publicKeyDecoder(EC.Curve.P256)
            .decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed, P256Codec.uncompressedFromRaw(publicKey))
        return ecdhPrivate(privateKey).sharedSecretGenerator().generateSharedSecretToByteArrayBlocking(peer)
    }

    override fun signRaw(privateKey: ByteArray, data: ByteArray): ByteArray {
        require(privateKey.size == P256Codec.SCALAR_LENGTH_BYTES) {
            "P-256 private key scalar must be ${P256Codec.SCALAR_LENGTH_BYTES} bytes, got ${privateKey.size}"
        }
        val key = provider.get(ECDSA).privateKeyDecoder(EC.Curve.P256)
            .decodeFromByteArrayBlocking(EC.PrivateKey.Format.RAW, privateKey)
        return key.signatureGenerator(SHA256, ECDSA.SignatureFormat.RAW).generateSignatureBlocking(data)
    }

    override fun verifyRaw(publicKey: ByteArray, data: ByteArray, signature: ByteArray): Boolean =
        try {
            if (signature.size != P256Codec.RAW_SIGNATURE_LENGTH_BYTES) {
                false
            } else {
                provider.get(ECDSA).publicKeyDecoder(EC.Curve.P256)
                    .decodeFromByteArrayBlocking(EC.PublicKey.Format.RAW.Uncompressed, P256Codec.uncompressedFromRaw(publicKey))
                    .signatureVerifier(SHA256, ECDSA.SignatureFormat.RAW)
                    .tryVerifySignatureBlocking(data, signature)
            }
        } catch (_: Exception) {
            false
        }

    private fun ecdhPrivate(privateKey: ByteArray) =
        provider.get(ECDH).privateKeyDecoder(EC.Curve.P256)
            .decodeFromByteArrayBlocking(EC.PrivateKey.Format.RAW, privateKey)
}

actual fun platformP256Crypto(): P256Crypto = IosP256Crypto()

internal actual fun platformAesCcmCipher(): AesCcmCipher = IosAesCcmCipher()

internal actual fun platformSecureRandomBytes(): SecureRandomBytes = IosSecureRandomBytes()
