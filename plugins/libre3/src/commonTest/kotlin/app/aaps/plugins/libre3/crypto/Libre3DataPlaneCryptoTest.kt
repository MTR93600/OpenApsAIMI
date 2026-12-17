package app.aaps.plugins.libre3.crypto

import app.aaps.plugins.libre3.libre3HexLower
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The glucose data plane: ordinary AES with the session key from the handshake. */
class Libre3DataPlaneCryptoTest {

    private val kEnc = ByteArray(16) { it.toByte() }
    private val ivEnc = ByteArray(8) { (0xA0 + it).toByte() }
    private val crypto = Libre3DataPlaneCrypto(kEnc, ivEnc)

    private fun hex(data: ByteArray): String = data.libre3HexLower()

    @Test
    fun theNonceIsTheSequenceThenTheKindThenTheStoredPart() {
        val nonce = crypto.nonce(sequence = 0x1234, kind = Libre3PacketKind.PATCH_DATA)

        assertEquals(13, nonce.size)
        assertEquals("3412" + "440000" + "a0a1a2a3a4a5a6a7", hex(nonce))
    }

    @Test
    fun `a packet comes back the way it went in`() {
        val plaintext = ByteArray(29) { (it * 3).toByte() }

        val packet = crypto.encrypt(plaintext, sequence = 7, kind = Libre3PacketKind.PATCH_DATA)
        val recovered = crypto.decrypt(packet, sequence = 7, kind = Libre3PacketKind.PATCH_DATA)

        assertEquals(plaintext.size + Libre3DataPlaneCrypto.TAG_SIZE, packet.size)
        assertEquals(hex(plaintext), hex(recovered))
    }

    @Test
    fun `the right kind is found when it is not known in advance`() {
        val plaintext = ByteArray(29) { it.toByte() }
        val packet = crypto.encrypt(plaintext, sequence = 12, kind = Libre3PacketKind.PATCH_DATA)

        val found = crypto.decryptTryingAllKinds(packet, sequence = 12)

        assertEquals(Libre3PacketKind.PATCH_DATA, found.kind)
        assertEquals(hex(plaintext), hex(found.plaintext))
    }

    @Test
    fun `a packet read with the wrong sequence number is refused`() {
        val packet = crypto.encrypt(ByteArray(29), sequence = 7, kind = Libre3PacketKind.PATCH_DATA)

        assertFailsWith<Libre3CryptoException> {
            crypto.decrypt(packet, sequence = 8, kind = Libre3PacketKind.PATCH_DATA)
        }
    }

    @Test
    fun `a packet from another session is refused`() {
        val packet = crypto.encrypt(ByteArray(29), sequence = 7, kind = Libre3PacketKind.PATCH_DATA)
        val otherSession = Libre3DataPlaneCrypto(ByteArray(16) { (it + 1).toByte() }, ivEnc)

        assertFailsWith<Libre3CryptoException> { otherSession.decryptTryingAllKinds(packet, sequence = 7) }
    }

    @Test
    fun `a packet that is shorter than its own tag is refused`() {
        assertFailsWith<Libre3CryptoException> {
            crypto.decrypt(ByteArray(3), sequence = 1, kind = Libre3PacketKind.PATCH_DATA)
        }
    }

    @Test
    fun `keys of the wrong size are refused when the session starts`() {
        assertFailsWith<IllegalArgumentException> { Libre3DataPlaneCrypto(ByteArray(15), ivEnc) }
        assertFailsWith<IllegalArgumentException> { Libre3DataPlaneCrypto(kEnc, ByteArray(7)) }
    }
}
