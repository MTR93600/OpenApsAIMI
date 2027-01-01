package app.aaps.plugins.source.libre3.gatt

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * How a sensor is known by its advertisement where the phone gives no address (iOS): the local
 * name is the stored address as twelve hex digits with no separators. A missing name is not a match.
 */
class Libre3AdvertisementMatchTest {

    private val mac = "AA:BB:CC:DD:EE:FF"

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
}
