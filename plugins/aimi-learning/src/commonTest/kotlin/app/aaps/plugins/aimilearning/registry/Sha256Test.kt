// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** FIPS 180-4 test vectors. */
class Sha256Test {

    @Test
    fun empty_input() {
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Sha256.hex(ByteArray(0)))
    }

    @Test
    fun abc() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Sha256.hex("abc".encodeToByteArray()))
    }

    @Test
    fun two_block_message() {
        val msg = "abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"
        assertEquals("248d6a61d20638b8e5c026930c3e6039a33ce45964ff2167f6ecedd419db06c1", Sha256.hex(msg.encodeToByteArray()))
    }

    @Test
    fun one_million_a() {
        val data = ByteArray(1_000_000) { 'a'.code.toByte() }
        assertEquals("cdc76e5c9914fb9281a1c7e284d73e67f1809a48a497200e046d39ccc7112cd0", Sha256.hex(data))
    }

    @Test
    fun lengths_around_the_block_edge() {
        // 55, 56 and 64 bytes need one or two padding blocks; known digests of zero bytes.
        assertEquals("02779466cdec163811d078815c633f21901413081449002f24aa3e80f0b88ef7", Sha256.hex(ByteArray(55)))
        assertEquals("d4817aa5497628e7c77e6b606107042bbba3130888c5f47a375e6179be789fbb", Sha256.hex(ByteArray(56)))
        assertEquals("f5a5fd42d16a20302798ef6ed309979b43003d2320d9f0e8ea9831a92759fb4b", Sha256.hex(ByteArray(64)))
    }

    @Test
    fun fingerprint_form() {
        val fp = Sha256.fingerprint("abc".encodeToByteArray())
        assertEquals("sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", fp)
        assertTrue(Sha256.isFingerprint(fp))
        assertFalse(Sha256.isFingerprint(fp.uppercase()))
        assertFalse(Sha256.isFingerprint(fp.dropLast(1)))
        assertFalse(Sha256.isFingerprint("md5:" + fp.removePrefix("sha256:")))
    }
}
