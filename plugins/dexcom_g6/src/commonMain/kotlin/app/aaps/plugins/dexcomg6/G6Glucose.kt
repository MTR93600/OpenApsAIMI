package app.aaps.plugins.dexcomg6

/**
 * The Dexcom arrow for a rate in (mg/dL)/min.
 *
 * Each threshold belongs to the steeper arrow. Flat excludes both of its ends.
 * A rate outside -8..8 has no arrow.
 */
enum class G6TrendArrow {
    UP_UP_UP,
    UP_UP,
    UP,
    FLAT,
    DOWN,
    DOWN_DOWN,
    DOWN_DOWN_DOWN,
    ;

    companion object {
        private const val LIMIT: Double = 8.0

        fun fromRate(rateMgDlPerMinute: Double?): G6TrendArrow? {
            val rate = rateMgDlPerMinute ?: return null
            if (rate !in -LIMIT..LIMIT) return null
            return when {
                rate <= -3.0 -> DOWN_DOWN_DOWN
                rate <= -2.0 -> DOWN_DOWN
                rate <= -1.0 -> DOWN
                rate < 1.0 -> FLAT
                rate < 2.0 -> UP
                rate < 3.0 -> UP_UP
                else -> UP_UP_UP
            }
        }
    }
}

/**
 * One 8-byte glucose record, live or from backfill.
 *
 * The value is withheld when the state is not reliable, and when the raw value is below 39.
 * A reliable value is clamped to 40..400. 127 and -128 are the "no trend" bytes.
 */
class G6GlucosePoint(
    val timestampDexSeconds: Long,
    val displayOnly: Boolean,
    val rawMgDl: Int,
    val state: G6CalibrationState,
    val trend: Int,
) {

    val rateMgDlPerMinute: Double? =
        if (trend < 127 && trend > -128) trend / 10.0 else null

    val arrow: G6TrendArrow? = G6TrendArrow.fromRate(rateMgDlPerMinute)

    val mgDl: Int? =
        if (state.hasReliableGlucose && rawMgDl >= 39) rawMgDl.coerceIn(40, 400) else null
}

/** Glucose response, opcode 0x31 or 0x4f. */
class G6GlucoseRx(
    val status: Int,
    val transmitterStatus: G6TransmitterStatus,
    val sequence: Long,
    val point: G6GlucosePoint,
)

/** The low 12 bits of a glucose word, and the display-only flag in the high nibble. */
internal fun glucoseWord(word: Int): Pair<Boolean, Int> =
    ((word and 0xf000) != 0) to (word and 0xfff)
