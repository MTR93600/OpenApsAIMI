package app.aaps.plugins.dexcomg6

import app.aaps.core.objects.crypto.platformAesEcbBlock
import app.aaps.plugins.dexcomg6.parse.G6Messages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class G6AuthCryptoTest {

    private val aes = platformAesEcbBlock()
    private val token = "0123456789abcdef".g6Hex()

    @Test
    fun publishedAuthHashIsTheFirstEightBytesOfEcb() {
        val id = G6TransmitterId("123456")
        assertEquals("0012345600123456", id.cryptKey()!!.decodeToString())
        assertEquals("e60d4a7999b0fbb2", id.computeHash(token, aes)!!.g6Hex())
    }

    @Test
    fun authRequestAndChallengeHaveNoCrc() {
        val hash = G6TransmitterId("123456").computeHash(token, aes)!!
        val request = G6Messages.authRequest(token, G6TransmitterSlot.PHONE_APP)
        assertEquals("010123456789abcdef02", request.g6Hex())
        assertEquals(10, request.size)
        val challenge = G6Messages.authChallenge(hash)
        assertEquals("04e60d4a7999b0fbb2", challenge.g6Hex())
    }

    @Test
    fun aShortTokenOrIdHasNoHash() {
        assertNull(G6TransmitterId("123456").computeHash(byteArrayOf(1), aes))
        assertNull(G6TransmitterId("12").computeHash(token, aes))
    }

    @Test
    fun modelFollowsTheIdPrefix() {
        assertEquals(G6TransmitterModel.G6, G6TransmitterId("8ZXY12").model)
        assertEquals(G6TransmitterModel.ONE, G6TransmitterId("5ZXY12").model)
        assertEquals(G6TransmitterModel.ONE, G6TransmitterId("CZXY12").model)
        assertEquals(G6TransmitterModel.ONE, G6TransmitterId("cZXY12").model)
        assertEquals(G6TransmitterModel.G6, G6TransmitterId("9ZXY12").model)
    }

    @Test
    fun advertisedNameIsTheSuffixAndAMissingNameIsAccepted() {
        val id = G6TransmitterId("8ZXY12")
        assertTrue(id.matchesAdvertisedName("Dexcom12"))
        assertTrue(id.matchesAdvertisedName(null))
        assertEquals(false, id.matchesAdvertisedName("Dexcom99"))
    }

    @Test
    fun anubisExtraSlotFallsBackUntilTheFirmwareIsKnown() {
        assertEquals(G6TransmitterSlot.PHONE_APP, G6TransmitterSlot.ANUBIS_EXTRA.resolved(isAnubis = false))
        assertEquals(G6TransmitterSlot.ANUBIS_EXTRA, G6TransmitterSlot.ANUBIS_EXTRA.resolved(isAnubis = true))
        assertEquals(
            G6TransmitterSlot.RECEIVER_OR_PUMP,
            G6TransmitterSlot.secondary(G6TransmitterSlot.PHONE_APP, isAnubis = false),
        )
        assertEquals(
            G6TransmitterSlot.ANUBIS_EXTRA,
            G6TransmitterSlot.secondary(G6TransmitterSlot.PHONE_APP, isAnubis = true),
        )
    }
}
