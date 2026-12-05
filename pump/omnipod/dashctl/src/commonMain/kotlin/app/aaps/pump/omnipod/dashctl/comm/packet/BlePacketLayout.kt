package app.aaps.pump.omnipod.dashctl.comm.packet

import app.aaps.pump.omnipod.dashctl.pod.definition.PodType

/**
 * How a message is cut into BLE packets. Dash and Omnipod 5 use the same header bytes, but a
 * different packet size (Dash 20 bytes, O5 244 bytes), so every capacity below differs.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../comm/packet/BlePacketLayout.kt` (itself from
 * OmnipodKit's BlePodProfile.swift, loopandlearn/OmnipodKit). Same values, unchanged.
 *
 * [padToMaxPayloadSize]: Dash pads every packet with zero bytes up to 20 bytes, as the Android Dash
 * driver always did. O5 writes each packet at its real length, as OmnipodKit and the real PDM do
 * (a 44-byte pairing message is one 51-byte write, not 244 bytes).
 */
data class BlePacketLayout(
    val maxPayloadSize: Int,
    val maxFragments: Int,
    val firstPacketHeaderSizeWithoutMiddlePackets: Int,
    val firstPacketHeaderSizeWithMiddlePackets: Int,
    val lastPacketHeaderSize: Int,
    val padToMaxPayloadSize: Boolean
) {

    val firstPacketCapacityWithoutMiddlePackets: Int
        get() = maxPayloadSize - firstPacketHeaderSizeWithoutMiddlePackets

    val firstPacketCapacityWithMiddlePackets: Int
        get() = maxPayloadSize - firstPacketHeaderSizeWithMiddlePackets

    val firstPacketCapacityWithOptionalPlusOnePacket: Int
        get() = firstPacketCapacityWithMiddlePackets

    val middlePacketCapacity: Int
        get() = maxPayloadSize - 1

    val lastPacketCapacity: Int
        get() = maxPayloadSize - lastPacketHeaderSize

    companion object {

        val DASH = BlePacketLayout(
            maxPayloadSize = 20,
            maxFragments = 15,
            firstPacketHeaderSizeWithoutMiddlePackets = 7,
            firstPacketHeaderSizeWithMiddlePackets = 2,
            lastPacketHeaderSize = 6,
            padToMaxPayloadSize = true
        )

        val OMNIPOD_5 = BlePacketLayout(
            maxPayloadSize = 244,
            maxFragments = 15,
            firstPacketHeaderSizeWithoutMiddlePackets = 7,
            firstPacketHeaderSizeWithMiddlePackets = 2,
            lastPacketHeaderSize = 6,
            padToMaxPayloadSize = false
        )
    }
}

/** [BlePacketLayout.OMNIPOD_5] for an O5 pod, [BlePacketLayout.DASH] for every other type. */
val PodType.blePacketLayout: BlePacketLayout
    get() = if (isO5) BlePacketLayout.OMNIPOD_5 else BlePacketLayout.DASH
