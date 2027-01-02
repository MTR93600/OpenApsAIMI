package app.aaps.plugins.source.libre3.emulator

/**
 * The plain bytes of the two messages the emulated sensor sends, in the layouts that `Libre3GlucoseParser` and
 * `Libre3PatchStatusParser` read (LibreCRKit `RealtimeGlucoseReading.swift` and `PatchStatus.swift`, pin `a86b92f`).
 */
internal object EmulatedLibre3Format {

    /** State 4: a sensor that runs normally. */
    private const val PATCH_STATE_ACTIVE: Byte = 0x04

    /** Trend bits 3 (stable), and bit 3: the reading may be acted on. */
    private const val TREND_STABLE_ACTIONABLE = 0x03 or 0x08

    /** A reading of 29 bytes: the minute, the packed value, no rate of change, the trend, the value. */
    fun glucose(minute: Int, mgdl: Int): ByteArray {
        val out = ByteArray(29)
        put16(out, 0, minute)
        put16(out, 2, mgdl and 0x1FFF)
        put16(out, 4, RATE_MISSING)
        out[14] = TREND_STABLE_ACTIONABLE.toByte()
        put16(out, 15, mgdl)
        return out
    }

    /** A health message of 12 bytes: the minute, no error, state active. */
    fun patchStatus(minute: Int): ByteArray {
        val out = ByteArray(12)
        put16(out, 0, minute)
        out[7] = PATCH_STATE_ACTIVE
        put16(out, 8, minute)
        return out
    }

    /** The lowest signed 16 bit value: "not known". */
    private const val RATE_MISSING = 0x8000

    private fun put16(out: ByteArray, offset: Int, value: Int) {
        out[offset] = (value and 0xFF).toByte()
        out[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }
}
