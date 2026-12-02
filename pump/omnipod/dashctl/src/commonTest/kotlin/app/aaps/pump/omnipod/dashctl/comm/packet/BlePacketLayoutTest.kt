package app.aaps.pump.omnipod.dashctl.comm.packet

import app.aaps.pump.omnipod.dashctl.pod.definition.PodType
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Port of the milos/o5 `BlePacketLayoutTest`: [BlePacketLayout] gives the old fixed Dash packet
 * constants, and the O5 values of OmnipodKit's BlePodProfile.swift.
 */
class BlePacketLayoutTest {

    @Test
    fun dashLayoutGivesTheOldFixedPacketConstants() {
        val layout = BlePacketLayout.DASH

        assertEquals(20, layout.maxPayloadSize)
        assertEquals(15, layout.maxFragments)
        assertEquals(13, layout.firstPacketCapacityWithoutMiddlePackets)
        assertEquals(18, layout.firstPacketCapacityWithMiddlePackets)
        assertEquals(18, layout.firstPacketCapacityWithOptionalPlusOnePacket)
        assertEquals(19, layout.middlePacketCapacity)
        assertEquals(14, layout.lastPacketCapacity)
    }

    @Test
    fun o5LayoutMatchesTheOmnipodKitOmnipod5Preset() {
        val layout = BlePacketLayout.OMNIPOD_5

        assertEquals(244, layout.maxPayloadSize)
        assertEquals(15, layout.maxFragments)
        assertEquals(237, layout.firstPacketCapacityWithoutMiddlePackets)
        assertEquals(242, layout.firstPacketCapacityWithMiddlePackets)
        assertEquals(242, layout.firstPacketCapacityWithOptionalPlusOnePacket)
        assertEquals(243, layout.middlePacketCapacity)
        assertEquals(238, layout.lastPacketCapacity)
    }

    @Test
    fun podTypeBlePacketLayoutPicksTheO5LayoutOnlyForO5() {
        assertEquals(BlePacketLayout.OMNIPOD_5, PodType.OMNIPOD_5.blePacketLayout)
        assertEquals(BlePacketLayout.DASH, PodType.DASH.blePacketLayout)
        assertEquals(BlePacketLayout.DASH, PodType.EROS.blePacketLayout)
        assertEquals(BlePacketLayout.DASH, PodType.UNKNOWN.blePacketLayout)
    }
}
