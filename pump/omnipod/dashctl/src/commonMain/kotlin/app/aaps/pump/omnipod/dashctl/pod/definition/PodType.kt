package app.aaps.pump.omnipod.dashctl.pod.definition

/**
 * The pod generation, known from the product id byte of the pod's version answer.
 *
 * Ported from milos/o5 `pump/omnipod/common/.../pod/definition/PodType.kt` (itself from
 * OmnipodKit's PodType.swift, loopandlearn/OmnipodKit). Same values and same properties. Only
 * change: the upstream file starts with a byte order mark, this one does not.
 */
enum class PodType(val value: Int) {

    /** Can be used before the real pod type is known. */
    UNKNOWN(0x0),

    /** Omnipod Eros (PM=PI=2.x.y), also called "Omnipod Classic (gen 3)". Uses RileyLink. */
    EROS(0x2),

    /** Omnipod DASH: TWI board (firmware 4.x.y) or NXP BLE (firmware 3.x.y). */
    DASH(0x4),

    /** Omnipod 5. Upstream says the value still needs a check against real pod hardware. */
    OMNIPOD_5(0x5);

    companion object {

        private const val NEAR_ZERO_BASAL_RATE = 0.01

        fun fromValue(value: Int): PodType =
            entries.firstOrNull { it.value == value } ?: UNKNOWN
    }

    val briefName: String
        get() = when (this) {
            UNKNOWN   -> ""
            EROS      -> "Eros"
            DASH      -> "DASH"
            OMNIPOD_5 -> "O5"
        }

    val fullName: String
        get() = when (this) {
            UNKNOWN   -> "Omnipod"
            EROS      -> "Omnipod Classic"
            DASH      -> "Omnipod DASH"
            OMNIPOD_5 -> "Omnipod 5"
        }

    /** DASH has a blue needle tab; Eros and O5 pods have a clear one. */
    val tabColor: String
        get() = if (this == DASH) "blue" else "clear"

    /** Only Eros pods talk through a RileyLink. */
    val usesRileyLink: Boolean
        get() = this == EROS

    /** Only Eros pods report an RSSI value in the detailed status. */
    val reportsRSSI: Boolean
        get() = this == EROS

    /**
     * Pods other than Eros use a small near-zero basal rate for pulse timing when the programmed
     * basal rate is zero.
     */
    val zeroBasalRate: Double
        get() = if (this == EROS) 0.0 else NEAR_ZERO_BASAL_RATE

    /**
     * Top byte of the fixed 32-bit controller id: Eros 0x1F, Dash 0x17. For O5 upstream keeps 0x00
     * as a placeholder (the O5 controller id comes from the certificate).
     */
    val topIdByte: Int
        get() = when (this) {
            EROS      -> 0x1F
            DASH      -> 0x17
            OMNIPOD_5 -> 0x00
            UNKNOWN   -> 0x00
        }

    val isEros: Boolean get() = this == EROS
    val isDash: Boolean get() = this == DASH
    val isO5: Boolean get() = this == OMNIPOD_5
}
