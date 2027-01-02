package app.aaps.plugins.source.libre3.emulator

import app.aaps.plugins.source.libre3.crypto.Libre3AesCcm
import app.aaps.plugins.source.libre3.crypto.Libre3EphemeralKeyPair
import app.aaps.plugins.source.libre3.crypto.Libre3RandomSource
import app.aaps.plugins.source.libre3.session.Libre3FirstPairCrypto
import app.aaps.plugins.source.libre3.session.Libre3FirstPairStart
import app.aaps.plugins.source.libre3.session.Libre3HandshakeException
import app.aaps.plugins.source.libre3.session.Libre3PairingBlockFactory
import app.aaps.plugins.source.libre3.session.Libre3PairingTrace

/**
 * The first pairing with the emulated sensor. Nobody can answer the real scheme from the side of the sensor, so the
 * emulated sensor and the driver agree on a key by a plain P-256 key exchange, with made-up certificates of the right
 * sizes. It replaces [app.aaps.plugins.source.libre3.session.Libre3RealFirstPairCrypto] only when the emulator runs, as
 * the emulated Libre 2 replaces its decoding. The driver runs the same order of commands, the same last steps and the
 * same data plane as with a real sensor.
 *
 * UNVERIFIED (E2): nothing of this is copied from a real sensor; it is a stand-in for the part that cannot be emulated.
 */
class EmulatedLibre3FirstPair : Libre3FirstPairCrypto {

    override val isAvailable: Boolean = true

    override fun prepare(random: Libre3RandomSource): Libre3FirstPairStart {
        val keys = Libre3EphemeralKeyPair.randomForReconnect()
        return object : Libre3FirstPairStart {
            override val phoneCert: ByteArray = PHONE_CERT.copyOf()
            override val phoneEphemeralPublicKey72: ByteArray = keys.publicKeyPadded72

            override fun pairingKey(sensorCert: ByteArray, sensorEphemeralPublicKey65: ByteArray, trace: Libre3PairingTrace): ByteArray {
                if (!sensorCert.contentEquals(SENSOR_CERT)) throw Libre3HandshakeException("this is not the emulated sensor", refused = true)
                trace.mark("pairing key of the emulated sensor")
                return keyOf(keys.sharedSecret(sensorEphemeralPublicKey65))
            }
        }
    }

    companion object {

        /** A made-up phone certificate, 162 bytes. It is no real certificate. */
        val PHONE_CERT: ByteArray = ByteArray(162) { (0xE3 xor it).toByte() }

        /** A made-up sensor certificate, 140 bytes. It is no real certificate. */
        val SENSOR_CERT: ByteArray = ByteArray(140) { (0x3E xor it).toByte() }

        /** The pairing key from the shared secret of the key exchange, on both sides. */
        fun keyOf(sharedSecret: ByteArray): ByteArray = sharedSecret.copyOfRange(0, 16)

        /** The block maker of the pairing messages, on both sides: ordinary AES, because the tables are not in every test. */
        val PAIRING_BLOCKS = Libre3PairingBlockFactory { key -> Libre3AesCcm.standardAes(key) }
    }
}
