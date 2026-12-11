package app.aaps.plugins.dexcomg6

/**
 * GATT identifiers of a G6-family transmitter.
 *
 * Lot 2 turns these strings into the platform UUID type. This file does not open a radio.
 *
 * The phone session uses [CGM_SERVICE]. [SERVICE_B] is on the same radio map and is not
 * used by the read cycle. [UNKNOWN_1] and [UNKNOWN_2] show up on older G6 firmware.
 * A scan that requires them will miss a current transmitter.
 */
object G6Uuids {

    /** Advertised 16-bit service. A background scan on iOS has to filter on this. */
    const val ADVERTISEMENT: String = "FEBC"

    const val DEVICE_INFO: String = "180A"

    /** Manufacturer string. The transmitter answers "DexcomUN". */
    const val MANUFACTURER_NAME: String = "2A29"

    const val CGM_SERVICE: String = "F8083532-849E-531C-C594-30F1F86A4EA5"

    /** Read and notify. The session in this lot does not write it. */
    const val COMMUNICATION: String = "F8083533-849E-531C-C594-30F1F86A4EA5"

    /** Write and indicate. Time, glucose, session commands, battery, version, disconnect. */
    const val CONTROL: String = "F8083534-849E-531C-C594-30F1F86A4EA5"

    /**
     * Write and indicate. Auth, keep-alive, and the bond request.
     * A read of this characteristic is rejected by the transmitter.
     */
    const val AUTHENTICATION: String = "F8083535-849E-531C-C594-30F1F86A4EA5"

    /** Read, write, and notify. Backfill frames arrive here. */
    const val BACKFILL: String = "F8083536-849E-531C-C594-30F1F86A4EA5"

    const val UNKNOWN_1: String = "F8083537-849E-531C-C594-30F1F86A4EA5"

    const val UNKNOWN_2: String = "F8083538-849E-531C-C594-30F1F86A4EA5"

    const val SERVICE_B: String = "F8084532-849E-531C-C594-30F1F86A4EA5"

    const val SERVICE_B_E: String = "F8084533-849E-531C-C594-30F1F86A4EA5"

    const val SERVICE_B_F: String = "F8084534-849E-531C-C594-30F1F86A4EA5"
}

/** Which characteristic a write or an indication belongs to. */
enum class G6Characteristic(val uuid: String) {
    COMMUNICATION(G6Uuids.COMMUNICATION),
    CONTROL(G6Uuids.CONTROL),
    AUTHENTICATION(G6Uuids.AUTHENTICATION),
    BACKFILL(G6Uuids.BACKFILL),
}
