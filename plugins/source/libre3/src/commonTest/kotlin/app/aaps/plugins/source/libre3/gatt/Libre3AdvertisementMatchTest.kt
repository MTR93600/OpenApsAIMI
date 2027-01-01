package app.aaps.plugins.source.libre3.gatt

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
