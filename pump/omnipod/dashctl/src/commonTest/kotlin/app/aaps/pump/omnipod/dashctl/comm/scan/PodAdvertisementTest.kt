package app.aaps.pump.omnipod.dashctl.comm.scan

import app.aaps.pump.omnipod.dashctl.pod.definition.BluetoothServiceUuids
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [PodAdvertisement], the port of milos/o5 `PodAdvertisement` (from OmnipodKit). Upstream has no test
 * for it; the vectors are the upstream UUIDs: the unpaired O5 advertisement
 * ([BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID]) and the paired one
 * ([BluetoothServiceUuids.o5AdvertisementUuidForPdmId]), and the Dash layout of `BleDiscoveredDevice`.
 */
class PodAdvertisementTest {

    @Test
    fun theUnpairedO5AdvertisementIsPairableWithThePlaceholderPdmId() {
        val parsed = assertNotNull(PodAdvertisement.parse(listOf(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID), PodType.OMNIPOD_5))

        assertEquals(PodType.OMNIPOD_5, parsed.podType)
        assertEquals(0xFFFFFFFEL, parsed.pdmId)
        assertTrue(parsed.pairable)
        assertNull(parsed.podId)
        assertNull(parsed.lotNo)
        assertNull(parsed.sequenceNo)
    }

    /** `CoreBluetoothCentral` gives the advertised UUIDs in lower case. */
    @Test
    fun theLowerCaseFormOfCoreBluetoothReadsTheSame() {
        val parsed = assertNotNull(PodAdvertisement.parse(listOf(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID.lowercase()), PodType.OMNIPOD_5))

        assertEquals(0xFFFFFFFEL, parsed.pdmId)
        assertTrue(parsed.pairable)
    }

    @Test
    fun aPairedO5PodShowsItsPdmIdAndIsNotPairable() {
        val uuid = BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0x12AB34CDL)
        assertEquals("CE1F923D-C539-48EA-7300-0A12AB34CD00", uuid)

        val parsed = assertNotNull(PodAdvertisement.parse(listOf(uuid), PodType.OMNIPOD_5))

        assertEquals(0x12AB34CDL, parsed.pdmId)
        assertFalse(parsed.pairable)
    }

    @Test
    fun anO5AdvertisementNeedsExactlyOneUuidOf36Characters() {
        val unpaired = BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID
        assertNull(PodAdvertisement.parse(listOf(unpaired, unpaired), PodType.OMNIPOD_5))
        assertNull(PodAdvertisement.parse(listOf(unpaired.dropLast(1)), PodType.OMNIPOD_5))
        assertNull(PodAdvertisement.parse(listOf("4024"), PodType.OMNIPOD_5))
        assertNull(PodAdvertisement.parse(emptyList(), PodType.OMNIPOD_5))
        assertNull(PodAdvertisement.parse(null, PodType.OMNIPOD_5))
    }

    @Test
    fun anO5PdmIdThatIsNotHexIsRefused() {
        assertNull(PodAdvertisement.parse(listOf("CE1F923D-C539-48EA-7300-0AFFFFZZFE00"), PodType.OMNIPOD_5))
    }

    /** The Dash advertisement (9 UUIDs) is not an O5 advertisement, and the other way round. */
    @Test
    fun theTwoLayoutsDoNotMix() {
        assertNull(PodAdvertisement.parse(dashUuids(), PodType.OMNIPOD_5))
        assertNull(PodAdvertisement.parse(listOf(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID), PodType.DASH))
    }

    @Test
    fun erosAndUnknownPodsAreNeverParsed() {
        assertNull(PodAdvertisement.parse(dashUuids(), PodType.EROS))
        assertNull(PodAdvertisement.parse(listOf(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID), PodType.UNKNOWN))
    }

    @Test
    fun aDashPodThatCanBePairedGivesItsLotAndSequence() {
        val parsed = assertNotNull(PodAdvertisement.parse(dashUuids(), PodType.DASH))

        assertEquals(PodType.DASH, parsed.podType)
        assertEquals(0xFFFFFFFEL, parsed.podId)
        assertEquals(0x0812345678L, parsed.lotNo)
        assertEquals(0x09abcd, parsed.sequenceNo)
        assertNull(parsed.pdmId)
        assertTrue(parsed.pairable)
    }

    /** The same values as the Dash parser of this module ([DashPodAdvertisement.check]). */
    @Test
    fun theDashBranchAgreesWithTheDashParserOfThisModule() {
        for (uuids in listOf(dashUuids(), dashUuids(high = "1700", low = "0001"), dashUuids().map { it.uppercase() })) {
            val parsed = assertNotNull(PodAdvertisement.parse(uuids, PodType.DASH))
            val dash = DashPodAdvertisement.check(uuids, assertNotNull(parsed.podId))
            dash as DashAdvertisement.Pod
            assertEquals(dash.podId, parsed.podId)
            assertEquals(dash.lotNo, parsed.lotNo)
            assertEquals(dash.sequenceNo, parsed.sequenceNo)
        }
    }

    @Test
    fun anActivatedDashPodIsNotPairable() {
        val parsed = assertNotNull(PodAdvertisement.parse(dashUuids(high = "1700", low = "0001"), PodType.DASH))

        assertEquals(0x17000001L, parsed.podId)
        assertFalse(parsed.pairable)
    }

    @Test
    fun aWrongDashLayoutIsRefused() {
        assertNull(PodAdvertisement.parse(dashUuids().dropLast(1), PodType.DASH))
        assertNull(PodAdvertisement.parse(dashUuids(first = "4025"), PodType.DASH))
        assertNull(PodAdvertisement.parse(dashUuids(third = "000b"), PodType.DASH))
        assertNull(PodAdvertisement.parse(dashUuids().toMutableList().also { it[3] = "ff" }, PodType.DASH))
    }

    private fun dashUuids(
        first: String = "4024",
        third: String = "000a",
        high: String = "ffff",
        low: String = "fffe",
    ): List<String> = listOf(first, "0000", third, high, low, "0812", "3456", "7809", "abcd").map { "0000$it-0000-1000-8000-00805f9b34fb" }
}
