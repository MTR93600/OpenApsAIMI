package app.aaps.plugins.dexcomg6

/**
 * What the status screen can show after a protocol cycle.
 *
 * Lot 3 maps these fields onto the G7/ONE+ status: warm-up, glucose, arrow, battery,
 * firmware, bond, and the last failure line. This object does not draw a screen.
 */
data class G6StatusSnapshot(
    val phase: G6SessionPhase,
    val model: G6TransmitterModel,
    val transmitterId: String,
    val slot: Int,
    val authenticated: Boolean = false,
    val bonded: Boolean? = null,
    val sensorStateRaw: Int? = null,
    val inWarmup: Boolean = false,
    val sensorFailed: Boolean = false,
    val needsCalibration: Boolean = false,
    val stopped: Boolean = false,
    val glucoseMgDl: Int? = null,
    /** Transmitter time of the live glucose point, in Dex seconds. */
    val timestampDexSeconds: Long? = null,
    val displayOnly: Boolean = false,
    val trendArrow: G6TrendArrow? = null,
    val trendRateMgDlPerMin: Double? = null,
    val sequence: Long? = null,
    val transmitterTimeDexSeconds: Long? = null,
    val sessionStartDexSeconds: Long? = null,
    val hasSensorSession: Boolean = false,
    val batteryVoltageAHundredths: Int? = null,
    val runtimeDays: Int? = null,
    val temperatureC: Int? = null,
    val firmware: String? = null,
    val expiryDays: Int? = null,
    val anubis: Boolean = false,
    val effectiveSensorLifeDays: Int = G6SensorLife.STOCK_DAYS,
    val lastFailure: String? = null,
)

/** Where the session is. Lot 2 drives the radio from this. */
enum class G6SessionPhase {
    IDLE,
    WAITING_FOR_AUTH,
    WAITING_FOR_CHALLENGE,
    WAITING_FOR_BOND,
    BOND_DEFERRED,
    READING,
    WAITING_FOR_BACKFILL,
    FAILED,
    CLOSED,
}

/** One write Lot 2 puts on the radio, and the events of that step. */
data class G6Write(val characteristic: G6Characteristic, val bytes: ByteArray) {
    override fun equals(other: Any?): Boolean {
        if (other !is G6Write) return false
        return characteristic == other.characteristic && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = characteristic.hashCode() xor bytes.contentHashCode()
}

data class G6Turn(
    val phase: G6SessionPhase,
    val writes: List<G6Write>,
    val events: List<G6ProtocolEvent>,
    val snapshot: G6StatusSnapshot,
    /** Glucose records from a backfill whose CRC matched. Empty on every other step. */
    val backfillGlucose: List<G6GlucosePoint> = emptyList(),
)

/**
 * How long the authentication reply is allowed to take, and the keep-alive used while pairing.
 *
 * The transmitter holds the link for about fifteen seconds. Two seconds drops a reply that is
 * still on the way. Ten seconds is inside that window. Sixty seconds is the pairing prompt.
 */
object G6SessionTiming {
    const val AUTH_TIMEOUT_MS: Long = 10_000L
    const val PAIRING_KEEP_ALIVE_SECONDS: Int = 60

    /**
     * How long to wait for the next backfill frame. G6SensorKit uses 5 s, so the wait ends well
     * inside the time the transmitter keeps the link open.
     */
    const val BACKFILL_FRAME_TIMEOUT_MS: Long = 5_000L

    /**
     * A live reading this much later than the last stored one means at least one reading was
     * missed, so backfill is asked. Readings come every 300 s; 330 s leaves room for clock jitter.
     */
    const val BACKFILL_GAP_SECONDS: Long = 330L
}
