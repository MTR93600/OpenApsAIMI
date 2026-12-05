package app.aaps.pump.omnipod.dashctl.comm.command

/**
 * The first byte of a packet on the CMD characteristic.
 *
 * Port of the Android `app.aaps.pump.omnipod.common.bledriver.comm.command.BleCommandType`.
 * The values are the same.
 */
enum class BleCommandType(val value: Byte) {
    RTS(0x00.toByte()),
    CTS(0x01.toByte()),
    NACK(0x02.toByte()),
    ABORT(0x03.toByte()),
    SUCCESS(0x04.toByte()),
    FAIL(0x05.toByte()),
    HELLO(0x06.toByte()),
    INCORRECT(0x09.toByte());

    companion object {

        /**
         * PAIR_STATUS (0x08): an Omnipod 5 pod may send it on CMD while it prepares its answer,
         * before the real answer (for example SUCCESS). OmnipodKit `PeripheralManager.waitForCommand`
         * and milos/o5 `CmdBleIO.expectCommandType` skip it. See `PodProfile.skipsPairStatus`.
         *
         * Upstream adds it as an enum value. Here it is only a constant: as an enum value it would
         * change how [BleCommand.parse] reads 0x08 on a Dash link (now "Incorrect command payload"),
         * and the Dash change is open question Q5 of the O5 port plan.
         */
        const val PAIR_STATUS_VALUE: Byte = 0x08

        fun byValue(value: Byte): BleCommandType =
            BleCommandType.entries.firstOrNull { it.value == value }
                ?: throw IllegalArgumentException("Unknown BleCommandType: $value")
    }
}
