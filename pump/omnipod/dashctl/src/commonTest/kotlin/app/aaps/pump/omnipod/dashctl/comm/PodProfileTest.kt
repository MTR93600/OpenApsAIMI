package app.aaps.pump.omnipod.dashctl.comm

import app.aaps.pump.omnipod.dashctl.comm.io.BleCharacteristicIO
import app.aaps.pump.omnipod.dashctl.comm.io.CharacteristicType
import app.aaps.pump.omnipod.dashctl.comm.io.DashBleLink
import app.aaps.pump.omnipod.dashctl.comm.io.sameUuid
import app.aaps.pump.omnipod.dashctl.comm.packet.BlePacketLayout
import app.aaps.pump.omnipod.dashctl.parity.toParityHex
import app.aaps.pump.omnipod.dashctl.pod.definition.BluetoothServiceUuids
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The small step 2 extension points of the O5 port: [PodProfile], [PodType], [BluetoothServiceUuids]
 * and [Ids.forController]. The Dash values must be the ones the Dash code used before.
 */
class PodProfileTest {

    @Test
    fun dashProfileHasTheOldDashValues() {
        val dash = PodProfile.DASH
        assertEquals(PodType.DASH, dash.podType)
        assertEquals(BlePacketLayout.DASH, dash.packetLayout)
        assertTrue(dash.usesRtsCts)
        assertEquals(BleCharacteristicIO.DEFAULT_IO_TIMEOUT_MS, dash.messageReadTimeoutMs)
        assertFalse(dash.skipsPairStatus)
    }

    @Test
    fun o5ProfileHasTheUpstreamO5Values() {
        val o5 = PodProfile.OMNIPOD_5
        assertEquals(PodType.OMNIPOD_5, o5.podType)
        assertEquals(BlePacketLayout.OMNIPOD_5, o5.packetLayout)
        assertFalse(o5.usesRtsCts)
        assertEquals(5000L, o5.messageReadTimeoutMs)
        assertTrue(o5.skipsPairStatus)
    }

    @Test
    fun profileOfPicksO5OnlyForO5() {
        assertEquals(PodProfile.OMNIPOD_5, PodProfile.of(PodType.OMNIPOD_5))
        for (type in listOf(PodType.DASH, PodType.EROS, PodType.UNKNOWN)) assertEquals(PodProfile.DASH, PodProfile.of(type))
    }

    @Test
    fun podTypeValuesAndNamesAreUpstreams() {
        assertEquals(PodType.OMNIPOD_5, PodType.fromValue(5))
        assertEquals(PodType.DASH, PodType.fromValue(4))
        assertEquals(PodType.EROS, PodType.fromValue(2))
        assertEquals(PodType.UNKNOWN, PodType.fromValue(9))
        assertEquals("O5", PodType.OMNIPOD_5.briefName)
        assertEquals("Omnipod 5", PodType.OMNIPOD_5.fullName)
        assertEquals("clear", PodType.OMNIPOD_5.tabColor)
        assertEquals("blue", PodType.DASH.tabColor)
        assertEquals(0x17, PodType.DASH.topIdByte)
        assertEquals(0.01, PodType.OMNIPOD_5.zeroBasalRate)
        assertTrue(PodType.OMNIPOD_5.isO5)
        assertFalse(PodType.DASH.isO5)
    }

    @Test
    fun theSharedUuidsAreTheDashUuidsOfThisModule() {
        assertTrue(sameUuid(BluetoothServiceUuids.SERVICE_UUID, DashBleLink.SERVICE_UUID))
        assertTrue(sameUuid(BluetoothServiceUuids.COMMAND_CHARACTERISTIC_UUID, CharacteristicType.CMD.value))
        assertTrue(sameUuid(BluetoothServiceUuids.DASH_DATA_CHARACTERISTIC_UUID, CharacteristicType.DATA.value))
        assertEquals(BluetoothServiceUuids.O5_DATA_CHARACTERISTIC_UUID, BluetoothServiceUuids.dataCharacteristicUuid(PodType.OMNIPOD_5))
        assertEquals(BluetoothServiceUuids.DASH_DATA_CHARACTERISTIC_UUID, BluetoothServiceUuids.dataCharacteristicUuid(PodType.DASH))
        assertEquals(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID, BluetoothServiceUuids.unpairedAdvertisementUuid(PodType.OMNIPOD_5))
    }

    /** Same text as upstream `"CE1F923D-C539-48EA-7300-0A%08X00".format(pdmId and 0xFFFFFFFFL)`. */
    @Test
    fun o5AdvertisementUuidHoldsThePdmIdAsEightUpperCaseHexDigits() {
        assertEquals(BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID, BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0xFFFFFFFEL))
        assertEquals("CE1F923D-C539-48EA-7300-0A00ABCDEF00", BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0xABCDEFL))
        assertEquals("CE1F923D-C539-48EA-7300-0A0000000100", BluetoothServiceUuids.o5AdvertisementUuidForPdmId(0x1_0000_0001L))
    }

    @Test
    fun idsForControllerKeepsBothIdsAndTheUniqueIdConstructorIsUnchanged() {
        val ids = Ids.forController(Id.fromLong(0x11223344L), Id.fromLong(0x11223345L))
        assertEquals("11223344", ids.myId.address.toParityHex())
        assertEquals("11223345", ids.podId.address.toParityHex())

        // Same values as IdsTest: the Dash id 4242 and its increment().
        assertEquals("00001092", Ids(null).myId.address.toParityHex())
        assertEquals(Id.fromInt(DashBleLink.CONTROLLER_ID).increment().address.toParityHex(), Ids(null).podId.address.toParityHex())
        assertEquals("00000123", Ids(0x123L).podId.address.toParityHex())
    }
}
