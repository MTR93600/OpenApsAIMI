package app.aaps.plugins.dexcomg6

/**
 * First byte of a G6-family packet.
 *
 * Auth packets on the authentication characteristic are the opcode and the payload.
 * Control packets on the control characteristic are the opcode, the payload, and a CRC-16.
 * [KEEP_ALIVE] is also the advertisement-parameter write when it is sent on control.
 * This driver sends it on authentication, ahead of the bond request.
 */
object G6Opcode {
    const val AUTH_REQUEST_TX: Int = 0x01
    const val AUTH_REQUEST_RX: Int = 0x03
    const val AUTH_CHALLENGE_TX: Int = 0x04
    const val AUTH_CHALLENGE_RX: Int = 0x05
    const val KEEP_ALIVE: Int = 0x06
    const val BOND_REQUEST: Int = 0x07

    const val DISCONNECT_TX: Int = 0x09
    const val SET_ADVERTISEMENT_PARAMETERS_RX: Int = 0x1c

    const val FIRMWARE_VERSION_TX: Int = 0x20
    const val FIRMWARE_VERSION_RX: Int = 0x21
    const val BATTERY_STATUS_TX: Int = 0x22
    const val BATTERY_STATUS_RX: Int = 0x23
    const val TRANSMITTER_TIME_TX: Int = 0x24
    const val TRANSMITTER_TIME_RX: Int = 0x25
    const val SESSION_START_TX: Int = 0x26
    const val SESSION_START_RX: Int = 0x27
    const val SESSION_STOP_TX: Int = 0x28
    const val SESSION_STOP_RX: Int = 0x29

    /** Older glucose request. A G6 or ONE answers [GLUCOSE_G6_RX], and this driver still accepts [GLUCOSE_RX]. */
    const val GLUCOSE_TX: Int = 0x30
    const val GLUCOSE_RX: Int = 0x31
    const val CALIBRATION_DATA_TX: Int = 0x32
    const val CALIBRATION_DATA_RX: Int = 0x33
    const val CALIBRATE_GLUCOSE_TX: Int = 0x34
    const val CALIBRATE_GLUCOSE_RX: Int = 0x35

    const val GLUCOSE_HISTORY_TX: Int = 0x3e

    const val RESET_TX: Int = 0x42
    const val RESET_RX: Int = 0x43

    const val TRANSMITTER_VERSION_TX: Int = 0x4a
    const val TRANSMITTER_VERSION_RX: Int = 0x4b

    /** Glucose request this driver sends for G6, Dexcom ONE, and Anubis. */
    const val GLUCOSE_G6_TX: Int = 0x4e
    const val GLUCOSE_G6_RX: Int = 0x4f

    const val GLUCOSE_BACKFILL_TX: Int = 0x50
    const val GLUCOSE_BACKFILL_RX: Int = 0x51
}
