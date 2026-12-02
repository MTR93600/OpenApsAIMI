package app.aaps.pump.omnipod.dashctl.comm

import app.aaps.pump.omnipod.dashctl.comm.io.BleCharacteristicIO
import app.aaps.pump.omnipod.dashctl.comm.packet.BlePacketLayout
import app.aaps.pump.omnipod.dashctl.comm.packet.blePacketLayout
import app.aaps.pump.omnipod.dashctl.pod.definition.PodType

/**
 * The link rules that differ between a Dash pod and an Omnipod 5 pod. Every class that takes one has
 * [DASH] as its default, so Dash code that does not pass one works exactly as before.
 *
 * Upstream (milos/o5) passes a `PodType` to `MessageIO` and asks `podType.isO5` at each place. This
 * object holds the same answers in one value, so a test can see all of them, and the next part of the
 * port (the DATA characteristic, notify or indicate) can be added here. The values are upstream's:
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
 *
 * The response CRC check, the command signing and "a NAK or alarm answer fails the command" are
 * NOT here: as upstream, the `Session` turns them on when it has a `CommandSigner` (only O5 has one).
 */
data class PodProfile(
    val podType: PodType,
    val packetLayout: BlePacketLayout,
    val usesRtsCts: Boolean,
    val messageReadTimeoutMs: Long,
    val skipsPairStatus: Boolean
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
            skipsPairStatus = true
        )

        /** [OMNIPOD_5] for an O5 pod, [DASH] for every other type (as upstream `PodType.isO5`). */
        fun of(podType: PodType): PodProfile = if (podType.isO5) OMNIPOD_5 else DASH
    }
}
