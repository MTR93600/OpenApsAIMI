package app.aaps.plugins.dexcomg6

/**
 * GATT identifiers of a G6-family transmitter.
 *
 * Lot 2 turns these strings into the platform UUID type. This file does not open a radio.
 * The phone session uses [CGM_SERVICE]. A scan filters on [ADVERTISEMENT].
 */
object G6Uuids {

    /** Advertised 16-bit service. A background scan on iOS has to filter on this. */
    const val ADVERTISEMENT: String = "FEBC"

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
}

/** Which characteristic a write or an indication belongs to. */
enum class G6Characteristic(val uuid: String) {
    COMMUNICATION(G6Uuids.COMMUNICATION),
    CONTROL(G6Uuids.CONTROL),
    AUTHENTICATION(G6Uuids.AUTHENTICATION),
    BACKFILL(G6Uuids.BACKFILL),
}
