package app.aaps.plugins.source.libre3.crypto

import app.aaps.plugins.source.libre3.crypto.firstpair.builder5bcf98P256Outputs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The five curve calls, on whatever platform is running the test.
 *
 * The known answers are the same bytes Android's `java.security` provider returns: a Wycheproof
 * ECDH secret, the RFC 5903 shared X, and DER signatures that `SHA256withECDSA` accepts. A fresh
 * key pair has to agree with itself, and the first pairing multiply has to match the published
 * window. Signature checks that cannot be read answer false. A point that is too short to read
 * still throws, which is what the Android copy does.
 */
class Libre3EcTest {

    @Test
    fun generatedKeyPairHasTheAndroidShapeAndAgreesWithTheGenerator() {
        val pair = libre3P256GenerateKeyPair()

        assertEquals(32, pair.privateScalarBE.size)
        assertEquals(65, pair.publicKey65.size)
        assertEquals(0x04.toByte(), pair.publicKey65[0])
        assertTrue(pair.privateScalarBE.any { it != 0.toByte() })
        libre3P256ValidateKeyMaterial(pair.privateScalarBE, pair.publicKey65)

        // ECDH with the generator is the X of this key's own point.
        val secret = libre3P256SharedSecret(pair.privateScalarBE, GENERATOR_65)
        assertEquals(pair.publicKey65.copyOfRange(1, 33).toLowerHex(), secret.toLowerHex())
    }

    @Test
    fun twoGeneratedKeysReachTheSameSharedSecret() {
        val phone = libre3P256GenerateKeyPair()
        val sensor = libre3P256GenerateKeyPair()
        assertFalse(phone.publicKey65.contentEquals(sensor.publicKey65))

        val fromPhone = libre3P256SharedSecret(phone.privateScalarBE, sensor.publicKey65)
        val fromSensor = libre3P256SharedSecret(sensor.privateScalarBE, phone.publicKey65)

        assertEquals(32, fromPhone.size)
        assertEquals(fromPhone.toLowerHex(), fromSensor.toLowerHex())
    }

    @Test
    fun scalarOneTimesTheGeneratorIsTheGeneratorX() {
        val secret = libre3P256SharedSecret(scalar(1), GENERATOR_65)
        assertEquals(
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296",
            secret.toLowerHex(),
        )
    }

    /** Wycheproof `ecdh_secp256r1_test.json` tcId 1. */
    @Test
    fun sharedSecretMatchesWycheproof() {
        val secret = libre3P256SharedSecret(bytes(ECDH_PRIVATE), bytes(ECDH_PUBLIC))
        assertEquals(ECDH_SHARED, secret.toLowerHex())
    }

    /** RFC 5903 section 8.1: initiator scalar times the responder point. The secret is that X. */
    @Test
    fun sharedSecretMatchesRfc5903() {
        val secret = libre3P256SharedSecret(bytes(RFC_INITIATOR), bytes(RFC_RESPONDER_65))
        assertEquals("d6840f6b42f6edafd13116e0e12565202fef8e9ece7dce03812464d04b9442de", secret.toLowerHex())
    }

    @Test
    fun aKnownGoodScalarAndPointAreAccepted() {
        libre3P256ValidateKeyMaterial(scalar(1), GENERATOR_65)
        libre3P256ValidateKeyMaterial(bytes(ORDER_MINUS_ONE), GENERATOR_65)
        libre3P256ValidateKeyMaterial(bytes(ECDH_PRIVATE), bytes(ECDH_PUBLIC))
    }

    /**
     * Wycheproof `ecdsa_secp256r1_sha256_p1363_test.json` tcId 1, wrapped the way
     * `Libre3SensorCert` wraps a 64 byte `r || s`. The raw 64 bytes are not a tagged signature,
     * so they do not verify.
     */
    @Test
    fun derSignatureVerifiesAndTheRawFormDoesNot() {
        val raw = bytes(ECDSA_RAW)
        val der = derSignature(raw)

        assertEquals(ECDSA_DER, der.toLowerHex())
        assertEquals(raw.toLowerHex(), rawFromDer(der).toLowerHex())
        assertEquals(der.toLowerHex(), derSignature(rawFromDer(der)).toLowerHex())
        assertTrue(libre3VerifyEcdsaSha256(bytes(ECDSA_PUBLIC), bytes(ECDSA_MESSAGE), der))
        assertFalse(libre3VerifyEcdsaSha256(bytes(ECDSA_PUBLIC), bytes(ECDSA_MESSAGE), raw))
    }

    /**
     * Bytes that are not a tagged signature answer false.
     *
     * This is a guard, not a nicety. The iOS provider reads the signature with a Swift `try!`, so
     * bytes it cannot parse end the process instead of raising something catchable: the raw form
     * above killed the simulator on this call. The shape is therefore checked before the provider
     * ever sees it, and these are the shapes that check has to refuse.
     */
    @Test
    fun bytesThatAreNotATaggedSignatureAnswerFalse() {
        val key = bytes(ECDSA_PUBLIC)
        val message = bytes(ECDSA_MESSAGE)
        val der = bytes(ECDSA_DER)

        assertFalse(libre3VerifyEcdsaSha256(key, message, ByteArray(0)))
        assertFalse(libre3VerifyEcdsaSha256(key, message, der.copyOfRange(0, der.size - 1)))
        assertFalse(libre3VerifyEcdsaSha256(key, message, der + 0x00))
        assertFalse(libre3VerifyEcdsaSha256(key, message, byteArrayOf(0x31) + der.copyOfRange(1, der.size)))
    }

    /** A Java signature whose `r` has the top bit set, so the tagged integer carries a leading zero. */
    @Test
    fun derSignatureWithALeadingZeroVerifies() {
        val der = bytes(ECDSA_HIGH_DER)
        val raw = rawFromDer(der)

        assertEquals(64, raw.size)
        assertEquals(der.toLowerHex(), derSignature(raw).toLowerHex())
        assertTrue(libre3VerifyEcdsaSha256(bytes(ECDSA_HIGH_PUBLIC), bytes(ECDSA_MESSAGE), der))
        assertFalse(libre3VerifyEcdsaSha256(bytes(ECDSA_HIGH_PUBLIC), bytes(ECDSA_MESSAGE), raw))
    }

    /** A Java signature whose `r` is shorter than 32 bytes once the leading zeros are gone. */
    @Test
    fun derSignatureWithAShortIntegerVerifies() {
        val der = bytes(ECDSA_SHORT_DER)
        val raw = rawFromDer(der)

        assertEquals(64, raw.size)
        assertEquals(der.toLowerHex(), derSignature(raw).toLowerHex())
        assertTrue(libre3VerifyEcdsaSha256(bytes(ECDSA_SHORT_PUBLIC), bytes(ECDSA_MESSAGE), der))
    }

    @Test
    fun aChangedSignatureOrTheWrongKeyDoesNotVerify() {
        val der = bytes(ECDSA_DER)
        val broken = der.copyOf()
        broken[broken.size - 1] = (broken[broken.size - 1].toInt() xor 0x01).toByte()
        val otherPayload = byteArrayOf(0x00)

        assertFalse(libre3VerifyEcdsaSha256(bytes(ECDSA_PUBLIC), bytes(ECDSA_MESSAGE), broken))
        assertFalse(libre3VerifyEcdsaSha256(bytes(ECDSA_PUBLIC), otherPayload, der))
        assertFalse(libre3VerifyEcdsaSha256(GENERATOR_65, bytes(ECDSA_MESSAGE), der))
        assertFalse(libre3VerifyEcdsaSha256(bytes(ECDSA_PUBLIC), bytes(ECDSA_MESSAGE), ByteArray(0)))

        val offCurve = GENERATOR_65.copyOf()
        offCurve[offCurve.size - 1] = (offCurve[offCurve.size - 1].toInt() xor 0x01).toByte()
        assertFalse(libre3VerifyEcdsaSha256(offCurve, bytes(ECDSA_MESSAGE), der))
    }

    @Test
    fun aPointThatIsTooShortToReadIsRefusedTheSameWay() {
        assertFailsWith<IndexOutOfBoundsException> {
            libre3VerifyEcdsaSha256(ByteArray(10), bytes(ECDSA_MESSAGE), bytes(ECDSA_DER))
        }
        assertFailsWith<IndexOutOfBoundsException> {
            libre3P256ValidateKeyMaterial(scalar(1), ByteArray(64))
        }
    }

    @Test
    fun scalarMultiplyMatchesThePublishedFirstPairingWindow() {
        val product = libre3P256ScalarMultiply(bytes(FIRST_PAIR_SCALAR), bytes(GENERATOR_XY))

        assertEquals(
            "a1e69a746868223565f55b036dcb352ac7ad64457d8304d2a015b5ee90942023" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000",
            product.x70.toLowerHex(),
        )
        assertEquals(
            "3ac85ab9f4754fade9fb79588ec4d48ef3af4d916151ad0477d595de947261ea" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000",
            product.y70.toLowerHex(),
        )
        val throughTheScheme = builder5bcf98P256Outputs(bytes(FIRST_PAIR_SCALAR), bytes(GENERATOR_XY))
        assertEquals(product.x70.toLowerHex(), throughTheScheme.xOutput70.toLowerHex())
        assertEquals(product.y70.toLowerHex(), throughTheScheme.yOutput70.toLowerHex())
    }

    @Test
    fun scalarMultiplyRefusesAZeroScalarAndAPointOffTheCurve() {
        val zero = assertFailsWith<Libre3CryptoException> {
            libre3P256ScalarMultiply(ByteArray(70), bytes(GENERATOR_XY))
        }
        assertEquals("the scalar of the first pairing window is zero", zero.message)

        val offCurve = bytes(GENERATOR_XY).also { it[63] = (it[63].toInt() xor 0x01).toByte() }
        val refused = assertFailsWith<Libre3CryptoException> {
            libre3P256ScalarMultiply(bytes(FIRST_PAIR_SCALAR), offCurve)
        }
        assertEquals("the sensor point is not on the P-256 curve", refused.message)
    }

    /**
     * The captured first-pairing draw. On a build that carries the tables this is the whole
     * ephemeral step, including the check of the key material. A test bundle that has no tables
     * has to stop there, rather than invent a key.
     */
    @Test
    fun firstPairingEphemeralMatchesTheCapturedTraceWhenTheTablesShip() {
        val entropy = bytes(FIRST_PAIR_ENTROPY)
        if (!Libre3FirstPairEphemeral.isAvailable) {
            val error = assertFailsWith<Libre3CryptoException> {
                Libre3FirstPairEphemeral.make(FixedRandom(entropy))
            }
            assertTrue(error.message!!.contains("tables"), error.message)
            return
        }

        val material = Libre3FirstPairEphemeral.make(FixedRandom(entropy))

        assertEquals(1, material.attempts)
        assertEquals(entropy.toLowerHex(), material.entropy11A.toLowerHex())
        assertEquals(70, material.scalarWindow.size)
        assertTrue(material.keyPair.isFirstPairMaterial)
        assertEquals(FIRST_PAIR_PUBLIC, material.keyPair.publicKey65.toLowerHex())
        assertEquals(72, material.keyPair.publicKeyPadded72.size)
        val peer = libre3P256GenerateKeyPair()
        assertFailsWith<Libre3CryptoException> { material.keyPair.sharedSecret(peer.publicKey65) }
    }

    /** The tagged form `Libre3SensorCert` builds from a plain 64 byte `r || s`. */
    private fun derSignature(rawSignature: ByteArray): ByteArray {
        val r = derInteger(rawSignature.copyOfRange(0, 32))
        val s = derInteger(rawSignature.copyOfRange(32, 64))
        val body = r + s
        return byteArrayOf(0x30, body.size.toByte()) + body
    }

    private fun derInteger(value: ByteArray): ByteArray {
        var start = 0
        while (start < value.size - 1 && value[start] == 0.toByte()) start += 1
        val trimmed = value.copyOfRange(start, value.size)
        val body = if (trimmed[0].toInt() and 0x80 != 0) byteArrayOf(0) + trimmed else trimmed
        return byteArrayOf(0x02, body.size.toByte()) + body
    }

    /** The plain 64 byte `r || s` inside a tagged signature. */
    private fun rawFromDer(der: ByteArray): ByteArray {
        var index = 2
        fun readInteger(): ByteArray {
            index += 1
            val length = der[index].toInt() and 0xFF
            index += 1
            val value = der.copyOfRange(index, index + length)
            index += length
            val trimmed = if (value.size > 32) value.copyOfRange(value.size - 32, value.size) else value
            return ByteArray(32 - trimmed.size) + trimmed
        }
        return readInteger() + readInteger()
    }

    private fun scalar(value: Int): ByteArray = ByteArray(32).also { it[31] = value.toByte() }

    private fun bytes(text: String): ByteArray = ByteArray(text.length / 2) {
        text.substring(it * 2, it * 2 + 2).toInt(16).toByte()
    }

    private fun ByteArray.toLowerHex(): String = joinToString("") {
        val value = it.toInt() and 0xFF
        "0123456789abcdef"[value shr 4].toString() + "0123456789abcdef"[value and 0x0F]
    }

    /** A source of bytes that always hands back the same draw. */
    private class FixedRandom(private val fixed: ByteArray) : Libre3RandomSource {

        override fun nextBytes(out: ByteArray) {
            fixed.copyInto(out)
        }
    }

    private companion object {

        const val GENERATOR_XY =
            "6b17d1f2e12c4247f8bce6e563a440f277037d812deb33a0f4a13945d898c296" +
                "4fe342e2fe1a7f9b8ee7eb4a7c0f9e162bce33576b315ececbb6406837bf51f5"
        val GENERATOR_65: ByteArray = byteArrayOf(0x04) + hexConstant(GENERATOR_XY)

        const val ORDER_MINUS_ONE = "FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632550"

        const val ECDH_PRIVATE = "0612465c89a023ab17855b0a6bcebfd3febb53aef84138647b5352e02c10c346"
        const val ECDH_PUBLIC =
            "0462d5bd3372af75fe85a040715d0f502428e07046868b0bfdfa61d731afe44f26" +
                "ac333a93a9e70a81cd5a95b5bf8d13990eb741c8c38872b4a07d275a014e30cf"
        const val ECDH_SHARED = "53020d908b0219328b658b525f26780e3ae12bcd952bb25a93bc0895e1714285"

        const val RFC_INITIATOR = "C88F01F510D9AC3F70A292DAA2316DE544E9AAB8AFE84049C62A9C57862D1433"
        const val RFC_RESPONDER_65 =
            "04D12DFB5289C8D4F81208B70270398C342296970A0BCCB74C736FC7554494BF63" +
                "56FBF3CA366CC23E8157854C13C58D6AAC23F046ADA30F8353E74F33039872AB"

        const val ECDSA_PUBLIC =
            "042927b10512bae3eddcfe467828128bad2903269919f7086069c8c4df6c732838" +
                "c7787964eaac00e5921fb1498a60f4606766b3d9685001558d1a974e7341513e"
        const val ECDSA_MESSAGE = "313233343030"
        const val ECDSA_RAW =
            "2ba3a8be6b94d5ec80a6d9d1190a436effe50d85a1eee859b8cc6af9bd5c2e18" +
                "4cd60b855d442f5b3c7b11eb6c4e0ae7525fe710fab9aa7c77a67f79e6fadd76"
        const val ECDSA_DER =
            "304402202ba3a8be6b94d5ec80a6d9d1190a436effe50d85a1eee859b8cc6af9bd5c2e18" +
                "02204cd60b855d442f5b3c7b11eb6c4e0ae7525fe710fab9aa7c77a67f79e6fadd76"

        const val ECDSA_HIGH_PUBLIC =
            "0441242c05daab85306ba7b3ca72e3133a6192758c01fa530995f7a29abc469f8e" +
                "0254ce379d51996e55f0bb997c5a684adc4687be9edb84fdd4c0e399baa5befe"
        const val ECDSA_HIGH_DER =
            "3045022100a016f7a90579186d6a67e3fdb5c483b371c2239bfc82006e4aa7351640b7a535" +
                "02202c1e876119b0b1a0051816b635e03cbea5e4b6e72bae0963a2e6d67ef8a78502"

        const val ECDSA_SHORT_PUBLIC =
            "0441d2ad4782102c7eb3433b1222575e239f901d73cc3e2572e53a4bce80f8f7a6" +
                "4307ecfe8431799c76347e5d2d2d0457a17ef7d426483f002fbdc26ded029394"
        const val ECDSA_SHORT_DER =
            "3043021f1046b6e1db3492d2c721615f247ad8b97fb6d2a9f00e2503bbd9b3314b3461" +
                "022038c6c73fd5f06317484595aab6794a183116675048d147cf64c55758a5295600"

        const val FIRST_PAIR_SCALAR =
            "3b588dd68f20da5f883993332cabcda6576645712cdd039d0a8195f4b1c0b52e" +
                "0000000000000000000000000000000000000000000000000000000000000000000000000000"
        const val FIRST_PAIR_PUBLIC =
            "04b60e0f455a1f2ebc3a1246d9311a66722f80fbc0cbdc23d18ae5e50693eed2" +
                "b1ea74d24eddcc8dd1957cf621a1f5514fcd7b40ec37f18f8c8060db6f8076b121"
        const val FIRST_PAIR_ENTROPY =
            "8987c91f1595e8a060e4cba652368ae8797e9113cfd412bebd0ea1a03783ae59" +
                "ee70d2c947578803b06b275c96632d148b81658bb87a3eabb5755273c40c397" +
                "f7255f3c1d742df608383fbbfff5a9b9fbc11a1ab525382024c85687cf79c2" +
                "a391ca7cc309ff82fe098c2d86e49f8b26364153f0bcb8945c887f5a2a7b5" +
                "4d568daa373a86c85c283fbb6285f35dca2d30263c34ce182c1fc63e6022a" +
                "3c7e6eaebe3a473d3c754bb8f3982172431af66388948aaf5c709f6699b76" +
                "08dcd161811dda99c61b302f46684433e61ef2afa4dd9f8b0f2472f612019" +
                "7cdfc0b940ad5f93ac01fc7497fb355c753df9c65fc68721690c35a09550fb" +
                "3c326e38bcbe37ebb309a680c383967627f58a108e1e94ecd16c5d2bc2f57" +
                "6dabdc7b"

        private fun hexConstant(text: String): ByteArray = ByteArray(text.length / 2) {
            text.substring(it * 2, it * 2 + 2).toInt(16).toByte()
        }
    }
}
