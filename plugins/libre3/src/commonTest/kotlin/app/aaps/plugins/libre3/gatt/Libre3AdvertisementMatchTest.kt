package app.aaps.plugins.libre3.gatt

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iOS first-connect match. The service has to be listed, and the local name has to be the
 * stored address as twelve hex digits with no separators. A missing name is not a match.
 */
class Libre3AdvertisementMatchTest {

    private val mac = "AA:BB:CC:DD:EE:FF"
    private val service = Libre3BluetoothUuids.SERVICE

    @Test
    fun theGlucoseServiceMatchesInAnyCase() {
        assertTrue(Libre3AdvertisementMatch.offersGlucoseService(listOf(service.lowercase())))
        assertTrue(Libre3AdvertisementMatch.offersGlucoseService(listOf("other", service)))
    }

    @Test
    fun anotherServiceDoesNotMatch() {
        assertFalse(Libre3AdvertisementMatch.offersGlucoseService(emptyList()))
        assertFalse(Libre3AdvertisementMatch.offersGlucoseService(listOf(Libre3BluetoothUuids.SECURITY_SERVICE)))
    }

    @Test
    fun manufacturerBytesThatHoldTheAddressAreNoticed() {
        val forward = byteArrayOf(0x01, 0xAA.toByte(), 0xBB.toByte(), 0xCC.toByte(), 0xDD.toByte(), 0xEE.toByte(), 0xFF.toByte())
        val reversed = byteArrayOf(0xFF.toByte(), 0xEE.toByte(), 0xDD.toByte(), 0xCC.toByte(), 0xBB.toByte(), 0xAA.toByte(), 0x02)
        assertTrue(Libre3AdvertisementMatch.mentionsStoredAddress(forward, mac))
        assertTrue(Libre3AdvertisementMatch.mentionsStoredAddress(reversed, "aa:bb:cc:dd:ee:ff"))
    }

    @Test
    fun theAdvertisedNameMatchesTheAddressWithoutSeparators() {
        assertTrue(Libre3AdvertisementMatch.nameIsStoredAddress("AABBCCDDEEFF", mac))
        assertTrue(Libre3AdvertisementMatch.nameIsStoredAddress(" aabbccddeeff ", "aa:bb:cc:dd:ee:ff"))
        assertTrue(Libre3AdvertisementMatch.nameIsStoredAddress("AABBCCDDEEFF", "AA-BB-CC-DD-EE-FF"))
    }

    @Test
    fun aMissingOrDifferentNameIsNotTheStoredAddress() {
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress(null, mac))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress("", mac))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress("   ", mac))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress("112233445566", mac))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress(mac, mac))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress("AABBCCDDEEFF", "not-a-mac"))
        assertFalse(Libre3AdvertisementMatch.nameIsStoredAddress("AABBCCDDEE", mac))
    }

    @Test
    fun bytesThatDoNotHoldTheAddressAreNotAMatch() {
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(null, mac))
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(byteArrayOf(0x01, 0x02), mac))
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(byteArrayOf(0xAA.toByte()), "not-a-mac"))
    }
}
