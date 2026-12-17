package app.aaps.plugins.libre3.crypto

import app.aaps.plugins.libre3.libre3HexLower
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The certificate rules. No real certificate is used here, only shapes, because the real bytes are
 * not in this repository yet, see `docs/LIBRE3_NATIVE_LICENCE_MEMO.md`.
 */
class Libre3PhoneCertTest {

    /** Builds a certificate shaped blob whose first two bytes are the given family. */
    private fun certOfFamily(family: ByteArray): ByteArray {
        val raw = ByteArray(Libre3PhoneCert.TOTAL_SIZE) { (it % 251).toByte() }
        family.copyInto(raw, 0)
        raw[Libre3PhoneCert.PUBLIC_KEY_START] = 0x04
        return raw
    }

    @Test
    fun `the accepted family is read`() {
        val cert = Libre3PhoneCert.parse(certOfFamily(Libre3PhoneCert.ACCEPTED_FAMILY))

        assertTrue(cert.isAcceptedFamily)
        assertEquals(65, cert.staticPublicKey.size)
        assertEquals(0x04.toByte(), cert.staticPublicKey[0])
    }

    /**
     * The piece that no other test could catch.
     *
     * A live sensor refuses Phase 5 when the static scalar of the first pairing is worked out from
     * the entry source instead of taken from the `03 03` certificate. Every test of the source path
     * passes the window in as a parameter, so only this test says where the window must come from.
     */
    @Test
    fun `the accepted family brings its own static scalar window`() {
        val cert = Libre3PhoneCert.parse(certOfFamily(Libre3PhoneCert.ACCEPTED_FAMILY))

        val window = assertNotNull(cert.phase5StaticScalarWindowOverride)
        assertEquals(Libre3FirstPairStaticScalarWindow.WINDOW_SIZE, window.size)
        // Thirty two bytes of scalar, then zeros to the end of the window.
        assertEquals("978d11ed", window.copyOfRange(0, 4).libre3HexLower())
        assertEquals("c8a997bf", window.copyOfRange(28, 32).libre3HexLower())
        assertTrue(window.copyOfRange(32, window.size).all { it == 0.toByte() })
    }

    @Test
    fun theWindowIsAFreshCopySoOnePairingCannotChangeTheNext() {
        val first = Libre3FirstPairStaticScalarWindow.firstPairIndex1()
        first[0] = 0x00

        assertEquals(0x97.toByte(), Libre3FirstPairStaticScalarWindow.firstPairIndex1()[0])
    }

    @Test
    fun `the family that live sensors refuse is refused here too`() {
        assertFailsWith<Libre3CryptoException> { Libre3PhoneCert.parse(certOfFamily(Libre3PhoneCert.REFUSED_FAMILY)) }
    }

    @Test
    fun `a certificate of the wrong size is refused`() {
        assertFailsWith<Libre3CryptoException> { Libre3PhoneCert.parse(ByteArray(161)) }
        assertFailsWith<Libre3CryptoException> { Libre3PhoneCert.parse(ByteArray(163)) }
    }

    @Test
    fun `a certificate whose point is not uncompressed is refused`() {
        val raw = certOfFamily(Libre3PhoneCert.ACCEPTED_FAMILY)
        raw[Libre3PhoneCert.PUBLIC_KEY_START] = 0x02

        assertFailsWith<Libre3CryptoException> { Libre3PhoneCert.parse(raw) }
    }

    @Test
    fun theCertificateThatShipsWithTheAppWhenItIsThereIsTheAcceptedFamily() {
        val bundled = Libre3PhoneCert.bundled()

        // The file is optional in the build. When it is missing a first pairing is simply not
        // possible, and nothing is ever made up in its place. When it is there it must be right.
        if (bundled == null) {
            assertNull(Libre3RuntimeTables.load(Libre3RuntimeTables.PHONE_CERT))
        } else {
            assertEquals(162, bundled.raw.size)
            assertTrue(bundled.isAcceptedFamily)
            assertEquals(0x04.toByte(), bundled.staticPublicKey[0])
        }
    }

    @Test
    fun aMissingTableIsNamedSoTheReasonIsNeverASilentFailure() {
        val missing = Libre3RuntimeTables.missingTables()

        if (missing.isEmpty()) {
            assertTrue(Libre3RuntimeTables.pairingTablesPresent())
        } else {
            assertFalse(Libre3RuntimeTables.pairingTablesPresent())
            assertTrue(missing.contains(Libre3RuntimeTables.PHONE_CERT))
        }
    }
}
