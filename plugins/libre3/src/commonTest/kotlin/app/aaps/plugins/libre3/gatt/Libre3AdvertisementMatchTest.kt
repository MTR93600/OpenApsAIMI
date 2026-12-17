package app.aaps.plugins.libre3.gatt

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The iOS first-connect match. It is a guess until a real sensor is seen: the service has to be
 * listed, and the stored address is only noticed when its bytes sit in the advertisement.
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
    fun bytesThatDoNotHoldTheAddressAreNotAMatch() {
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(null, mac))
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(byteArrayOf(0x01, 0x02), mac))
        assertFalse(Libre3AdvertisementMatch.mentionsStoredAddress(byteArrayOf(0xAA.toByte()), "not-a-mac"))
    }
}
