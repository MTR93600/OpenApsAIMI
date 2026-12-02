package app.aaps.pump.omnipod.dashctl.comm

import app.aaps.pump.omnipod.dashctl.comm.io.BleCharacteristicIO
import app.aaps.pump.omnipod.dashctl.comm.io.CharacteristicType
import app.aaps.pump.omnipod.dashctl.comm.packet.BlePacketLayout
import app.aaps.pump.omnipod.dashctl.comm.packet.blePacketLayout
import app.aaps.pump.omnipod.dashctl.pod.definition.BluetoothServiceUuids
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType

/**
 * The link rules that differ between a Dash pod and an Omnipod 5 pod. Every class that takes one has
 * [DASH] as its default, so Dash code that does not pass one works exactly as before.
 *
 * Upstream (milos/o5) passes a `PodType` to `MessageIO` and asks `podType.isO5` at each place. This
 * object holds the same answers in one value, so a test can see all of them. The values are upstream's:
 *
 * - [packetLayout]: 20-byte padded packets for Dash, 244-byte unpadded packets for O5
 *   (`PodType.blePacketLayout`);
 * - [usesRtsCts]: Dash asks with RTS and waits for CTS before each message, in both directions.
 *   O5 does not (upstream `MessageIO`, `if (podType.isDash)`);
 * - [messageReadTimeoutMs]: the wait for a DATA packet and for the SUCCESS after a sent message.
 *   1 s for Dash (the old default), 5 s for O5 (upstream `MessageIO.readTimeoutMs`);
 * - [skipsPairStatus]: while waiting for a CMD answer, an O5 pod may first send PAIR_STATUS (0x08),
 *   "still working". O5 skips it. Upstream skips it for every pod type; here Dash keeps its old
 *   behaviour (the change for Dash is open question Q5 of `docs/o5-kmp/PLAN.md`).
 * - [dataCharacteristic]: the DATA characteristic of the link. O5 has its own
 *   ([CharacteristicType.DATA_O5], upstream `ServiceDiscoverer` and `SharedBleConnection.createMessageIO`);
 * - [chooseNotifyByProperty]: upstream `BleIO.usesIndicate` turns on indications when the
 *   characteristic has the INDICATE property, otherwise notifications. Upstream does this for every
 *   pod type; here only O5 does, and Dash always asks for indications as before (a Dash pod has the
 *   INDICATE property, so the result is the same, and the Dash tests stay as they are). On iOS this
 *   choice has no effect: CoreBluetooth picks notify or indicate by itself;
 * - [minimumWriteLength]: the smallest write the link must be able to send in one ATT packet, or
 *   null for no check. O5 packets are up to 244 bytes (upstream asks for MTU 247 and only logs a
 *   warning when it gets less). Deliberate difference from upstream, risk R6 of the plan: an O5 link
 *   on which the platform reports less is refused, with a clear reason, because the pod would get
 *   cut packets. A platform that cannot tell is not refused;
 * - [scanFilterUuid]: the advertisement UUID of a pod that can be paired, the scan filter
 *   (upstream `BluetoothServiceUuids.unpairedAdvertisementUuid`).
 *
 * The response CRC check, the command signing and "a NAK or alarm answer fails the command" are
 * NOT here: as upstream, the `Session` turns them on when it has a `CommandSigner` (only O5 has one).
 */
data class PodProfile(
    val podType: PodType,
    val packetLayout: BlePacketLayout,
    val usesRtsCts: Boolean,
    val messageReadTimeoutMs: Long,
    val skipsPairStatus: Boolean,
    val dataCharacteristic: CharacteristicType = CharacteristicType.DATA,
    val chooseNotifyByProperty: Boolean = false,
    val minimumWriteLength: Int? = null,
    val scanFilterUuid: String = BluetoothServiceUuids.DASH_ADVERTISEMENT_UUID
) {

    companion object {

        /** The O5 wait for a DATA packet or a SUCCESS. Upstream `MessageIO.MESSAGE_READ_TIMEOUT_MS`. */
        const val O5_MESSAGE_READ_TIMEOUT_MS = 5000L

        val DASH = PodProfile(
            podType = PodType.DASH,
            packetLayout = PodType.DASH.blePacketLayout,
            usesRtsCts = true,
            messageReadTimeoutMs = BleCharacteristicIO.DEFAULT_IO_TIMEOUT_MS,
            skipsPairStatus = false
        )

        val OMNIPOD_5 = PodProfile(
            podType = PodType.OMNIPOD_5,
            packetLayout = PodType.OMNIPOD_5.blePacketLayout,
            usesRtsCts = false,
            messageReadTimeoutMs = O5_MESSAGE_READ_TIMEOUT_MS,
            skipsPairStatus = true,
            dataCharacteristic = CharacteristicType.DATA_O5,
            chooseNotifyByProperty = true,
            minimumWriteLength = PodType.OMNIPOD_5.blePacketLayout.maxPayloadSize,
            scanFilterUuid = BluetoothServiceUuids.O5_UNPAIRED_ADVERTISEMENT_UUID
        )

        /** [OMNIPOD_5] for an O5 pod, [DASH] for every other type (as upstream `PodType.isO5`). */
        fun of(podType: PodType): PodProfile = if (podType.isO5) OMNIPOD_5 else DASH
    }
}
