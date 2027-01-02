package app.aaps.plugins.source.libre3.session

import app.aaps.plugins.source.libre3.crypto.Libre3CryptoException
import app.aaps.plugins.source.libre3.crypto.Libre3FirstPairEphemeral
import app.aaps.plugins.source.libre3.crypto.Libre3FirstPairMaterial
import app.aaps.plugins.source.libre3.crypto.Libre3FirstPairPhase5Source
import app.aaps.plugins.source.libre3.crypto.Libre3PhoneCert
import app.aaps.plugins.source.libre3.crypto.Libre3RandomSource
import app.aaps.plugins.source.libre3.crypto.Libre3SensorCert

/**
 * The crypto of the first pairing of a sensor: what this phone sends, and the pairing key it builds from what the sensor
 * answers. A port of the session, as the decoding is one of the Libre 2 driver: the real one is
 * [Libre3RealFirstPairCrypto]; the emulated sensor brings one of its own, because nobody can answer the real scheme
 * from the side of the sensor. The order of the commands, the last steps and everything after them stay the session's.
 */
interface Libre3FirstPairCrypto {

    /** True when this build can pair a sensor it has never seen. */
    val isAvailable: Boolean

    /**
     * Makes what a first pairing needs, before any link is opened.
     *
     * @throws Libre3CryptoException when this build cannot: the certificate does not ship, the scheme cannot run, or no
     *   draw of entropy was accepted. None of these is the sensor's doing.
     */
    fun prepare(random: Libre3RandomSource): Libre3FirstPairStart
}

/** One first pairing, between [Libre3FirstPairCrypto.prepare] and its pairing key. */
interface Libre3FirstPairStart {

    /** The certificate of this phone, 162 bytes. */
    val phoneCert: ByteArray

    /** The public point of this pairing, padded to 72 bytes. */
    val phoneEphemeralPublicKey72: ByteArray

    /**
     * The pairing key from the sensor's answers.
     *
     * @throws Libre3HandshakeException (refused) when the certificate of the sensor is not signed by a key this phone
     *   knows: going on would build a key from a point nobody vouched for
     * @throws Libre3CryptoException when the key cannot be built
     */
    fun pairingKey(sensorCert: ByteArray, sensorEphemeralPublicKey65: ByteArray, trace: Libre3PairingTrace): ByteArray
}

/**
 * The first pairing of a real sensor: the scheme of the sensor maker, ported from LibreCRKit, with the fixed tables and
 * the phone certificate that ship with the app.
 *
 * @param sensorCertSigningKeys the keys a sensor certificate must be signed by: the sensor maker's own, unless a test
 *   says otherwise. LibreCRKit `PairingFlow` takes the same list for the same reason.
 */
class Libre3RealFirstPairCrypto(
    private val sensorCertSigningKeys: List<ByteArray> = Libre3SensorCert.KNOWN_SIGNING_KEYS
) : Libre3FirstPairCrypto {

    override val isAvailable: Boolean get() = Libre3FirstPairEphemeral.isAvailable

    override fun prepare(random: Libre3RandomSource): Libre3FirstPairStart {
        val phoneCert = Libre3PhoneCert.bundled()
            ?: throw Libre3CryptoException("the phone certificate does not ship with this build")
        return Start(
            phoneCert = phoneCert.raw,
            ephemeral = Libre3FirstPairEphemeral.make(random),
            staticScalarWindowOverride = phoneCert.phase5StaticScalarWindowOverride,
        )
    }

    private inner class Start(
        override val phoneCert: ByteArray,
        private val ephemeral: Libre3FirstPairMaterial,
        /** The static scalar that belongs to this certificate, or null when it brings none. */
        private val staticScalarWindowOverride: ByteArray?,
    ) : Libre3FirstPairStart {

        override val phoneEphemeralPublicKey72: ByteArray get() = ephemeral.keyPair.publicKeyPadded72

        override fun pairingKey(sensorCert: ByteArray, sensorEphemeralPublicKey65: ByteArray, trace: Libre3PairingTrace): ByteArray {
            val cert = Libre3SensorCert.parse(sensorCert)
            // The reference refuses a certificate whose signature does not check out, and so does this. Going on would
            // build a key from a point nobody vouched for, and the pairing would fail several steps later for a reason no
            // log could explain.
            if (!cert.isSignedByKnownKey(sensorCertSigningKeys)) {
                throw Libre3HandshakeException("the certificate of this sensor is not signed by a key we know", refused = true)
            }
            trace.bytes("sensor static point", cert.staticPublicKey)
            val phase5 = Libre3FirstPairPhase5Source.derive(
                material = ephemeral,
                sensorEphemeralPublicKey65 = sensorEphemeralPublicKey65,
                sensorStaticPublicKey65 = cert.staticPublicKey,
                staticScalarWindowOverride = staticScalarWindowOverride,
            )
            trace.mark(
                if (staticScalarWindowOverride != null) "pairing key derived, static scalar from the certificate"
                else "pairing key derived, static scalar from the entry source"
            )
            trace.secret("key derivation source", phase5.source66)
            trace.secret("pairing key", phase5.rawKey)
            return phase5.rawKey
        }
    }
}
