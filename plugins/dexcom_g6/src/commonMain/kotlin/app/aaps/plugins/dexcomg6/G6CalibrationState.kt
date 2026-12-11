package app.aaps.plugins.dexcomg6

/**
 * The sensor byte in a glucose record.
 *
 * Unknown bytes withhold the glucose value. Bytes 7 and 14 still have a usable value
 * and ask for a fingerstick. Bytes 4 and 5 ask for the first pair of fingersticks
 * and withhold the value.
 */
class G6CalibrationState(val raw: Int) {

    enum class Kind(val raw: Int) {
        STOPPED(1),
        WARMUP(2),
        NEED_FIRST_INITIAL(4),
        NEED_SECOND_INITIAL(5),
        OK(6),
        NEED_CALIBRATION_7(7),
        CALIBRATION_ERROR_8(8),
        CALIBRATION_ERROR_9(9),
        CALIBRATION_ERROR_10(10),
        SENSOR_FAILURE_11(11),
        SENSOR_FAILURE_12(12),
        CALIBRATION_ERROR_13(13),
        NEED_CALIBRATION_14(14),
        SESSION_FAILURE_15(15),
        SESSION_FAILURE_16(16),
        SESSION_FAILURE_17(17),
        QUESTION_MARKS(18),
        ;

        companion object {
            fun of(raw: Int): Kind? = entries.firstOrNull { it.raw == raw }
        }
    }

    val kind: Kind? = Kind.of(raw)

    val hasReliableGlucose: Boolean = when (kind) {
        Kind.OK, Kind.NEED_CALIBRATION_7, Kind.NEED_CALIBRATION_14 -> true
        else -> false
    }

    val isSensorFailed: Boolean = when (kind) {
        Kind.SENSOR_FAILURE_11, Kind.SENSOR_FAILURE_12,
        Kind.SESSION_FAILURE_15, Kind.SESSION_FAILURE_16, Kind.SESSION_FAILURE_17 -> true
        else -> false
    }

    val needsCalibration: Boolean = when (kind) {
        Kind.NEED_FIRST_INITIAL, Kind.NEED_SECOND_INITIAL,
        Kind.NEED_CALIBRATION_7, Kind.NEED_CALIBRATION_14,
        Kind.CALIBRATION_ERROR_8, Kind.CALIBRATION_ERROR_9,
        Kind.CALIBRATION_ERROR_10, Kind.CALIBRATION_ERROR_13 -> true
        else -> false
    }

    val isInWarmup: Boolean = kind == Kind.WARMUP

    val isStopped: Boolean = kind == Kind.STOPPED

    override fun equals(other: Any?): Boolean = other is G6CalibrationState && raw == other.raw

    override fun hashCode(): Int = raw
}

/** Transmitter status byte. 0 is fine. 0x81 is a low battery. */
enum class G6TransmitterStatus {
    OK,
    LOW_BATTERY,
    UNKNOWN,
    ;

    companion object {
        fun of(raw: Int): G6TransmitterStatus = when (raw) {
            0 -> OK
            0x81 -> LOW_BATTERY
            else -> UNKNOWN
        }
    }
}

/**
 * How long a sensor session lasts, and whether the transmitter is Anubis.
 *
 * Stock G6 and Dexcom ONE report 90 days. Anubis reports 180. Anything else is stock.
 * Anubis can run a session of 10 to 60 days. Stock always runs 10.
 */
object G6SensorLife {
    const val STOCK_DAYS: Int = 10
    const val ANUBIS_MIN_DAYS: Int = 10
    const val ANUBIS_MAX_DAYS: Int = 60
    const val STOCK_EXPIRY_DAYS: Int = 90
    const val ANUBIS_EXPIRY_DAYS: Int = 180

    fun isAnubis(expiryDays: Int?): Boolean = expiryDays == ANUBIS_EXPIRY_DAYS

    fun clamp(days: Int): Int = days.coerceIn(ANUBIS_MIN_DAYS, ANUBIS_MAX_DAYS)

    fun effectiveDays(expiryDays: Int?, requestedDays: Int): Int =
        if (isAnubis(expiryDays)) clamp(requestedDays) else STOCK_DAYS
}
