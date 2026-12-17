package app.aaps.plugins.libre3.session

import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The invariant: one sensor, one driver instance. Two links on one Libre 3 break both pairings, so
 * the refusal here is what keeps a pre-soak from taking the sensor that feeds the loop — see
 * [Libre3MacArbiter] and `docs/LIBRE3_PRESOAK_PLAN.md` §11.2.
 */
class Libre3MacArbiterTest {

    private val mac = "CC:22:DF:B8:F9:58"
    private val other = "D1:22:9C:4E:80:74"

    @BeforeTest
    fun clear() {
        Libre3MacArbiter.reset()
    }

    @Test
    fun `the first owner to ask gets the sensor`() {
        assertTrue(Libre3MacArbiter.claim(mac, "prod#1"))
        assertEquals("prod#1", Libre3MacArbiter.ownerOf(mac))
    }

    @Test
    fun `the other slot is refused the same sensor`() {
        Libre3MacArbiter.claim(mac, "prod#1")
        assertFalse(Libre3MacArbiter.claim(mac, "presoak#2"))
        assertEquals("prod#1", Libre3MacArbiter.ownerOf(mac))
    }

    @Test
    fun `case and padding do not let a second slot slip through`() {
        // The address comes from a stored identity, from an NFC answer or from a scan hit, and only
        // some of those upper-case it.
        Libre3MacArbiter.claim(mac, "prod#1")
        assertFalse(Libre3MacArbiter.claim(" cc:22:df:b8:f9:58 ", "presoak#2"))
    }

    @Test
    fun `an owner may re-claim what it already holds`() {
        // Reconnects and repairs inside one slot are normal and must not be refused.
        assertTrue(Libre3MacArbiter.claim(mac, "prod#1"))
        assertTrue(Libre3MacArbiter.claim(mac, "prod#1"))
        assertTrue(Libre3MacArbiter.claim(mac.lowercase(), "prod#1"))
    }

    @Test
    fun `the two slots may hold two different sensors`() {
        assertTrue(Libre3MacArbiter.claim(mac, "prod#1"))
        assertTrue(Libre3MacArbiter.claim(other, "presoak#2"))
    }

    @Test
    fun `moving an owner to another sensor frees the one it left`() {
        Libre3MacArbiter.claim(mac, "prod#1")
        assertTrue(Libre3MacArbiter.claim(other, "prod#1"))
        assertNull(Libre3MacArbiter.ownerOf(mac))
        // The sensor production walked away from is now free for the pre-soak.
        assertTrue(Libre3MacArbiter.claim(mac, "presoak#2"))
    }

    @Test
    fun `release hands the sensor back`() {
        Libre3MacArbiter.claim(mac, "prod#1")
        Libre3MacArbiter.release("prod#1")
        assertNull(Libre3MacArbiter.ownerOf(mac))
        assertTrue(Libre3MacArbiter.claim(mac, "presoak#2"))
    }

    @Test
    fun `releasing an owner that holds nothing is harmless`() {
        Libre3MacArbiter.claim(mac, "prod#1")
        Libre3MacArbiter.release("presoak#2")
        assertEquals("prod#1", Libre3MacArbiter.ownerOf(mac))
    }

    @Test
    fun `a blank address is never claimable`() {
        assertFalse(Libre3MacArbiter.claim("", "prod#1"))
        assertFalse(Libre3MacArbiter.claim("   ", "prod#1"))
        assertNull(Libre3MacArbiter.ownerOf(""))
    }

    @Test
    fun `a promoted instance keeps its sensor when the next pre-soak starts`() {
        // The defect this guards against: the driver's slot NAME stays "presoak" after a promotion,
        // so keying the map on the name would let the second pre-soak take the promoted instance's
        // sensor away, and one sensor would be held by two slots again. The token is per instance,
        // so the promoted one keeps what it holds.
        val promoted = "presoak#1"
        val nextPresoak = "presoak#2"
        Libre3MacArbiter.claim(mac, promoted)

        assertFalse(Libre3MacArbiter.claim(mac, nextPresoak))
        assertTrue(Libre3MacArbiter.claim(other, nextPresoak))
        assertEquals(promoted, Libre3MacArbiter.ownerOf(mac))
    }
}
