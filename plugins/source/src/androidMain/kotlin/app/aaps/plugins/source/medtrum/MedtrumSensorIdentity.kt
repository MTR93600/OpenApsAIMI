package app.aaps.plugins.source.medtrum

object MedtrumSensorLife {

    const val LIFETIME_MS = 14L * 24L * 60L * 60L * 1000L
    private const val MIN_ELAPSED_SECONDS = 1L
    internal const val RESTART_TOLERANCE_MS = 2L * 60L * 1000L

    fun startFromElapsed(nowMs: Long, elapsedSeconds: Long): Long {
        if (elapsedSeconds < MIN_ELAPSED_SECONDS) return 0L
        return nowMs - elapsedSeconds * 1000L
    }

    fun endFromStart(startMs: Long): Long = if (startMs > 0L) startMs + LIFETIME_MS else 0L

    fun shouldReplaceStart(storedMs: Long, candidateMs: Long): Boolean {
        if (candidateMs <= 0L) return false
        if (storedMs <= 0L) return true
        return kotlin.math.abs(candidateMs - storedMs) > RESTART_TOLERANCE_MS
    }

    fun ageHours(startMs: Long, nowMs: Long): Int =
        if (startMs > 0L && nowMs >= startMs) ((nowMs - startMs) / 3_600_000L).toInt() else -1

    fun remainingHours(startMs: Long, nowMs: Long): Int {
        if (startMs <= 0L) return -1
        val left = endFromStart(startMs) - nowMs
        return if (left > 0L) (left / 3_600_000L).toInt() else 0
    }
}

object MedtrumSensorSession {

    fun key(sensorId: Int, insertTime: Long): String = "$sensorId:$insertTime"

    fun isNewSession(storedKey: String, key: String, storedStartMs: Long, candidateStartMs: Long): Boolean {
        if (storedKey.isBlank() || storedKey == key) return false
        if (storedStartMs <= 0L || candidateStartMs <= 0L) return false
        return candidateStartMs - storedStartMs > MedtrumSensorLife.RESTART_TOLERANCE_MS
    }

    fun archiveId(serial: String, previousStartMs: Long): String = "$serial@$previousStartMs"
}

object MedtrumSerialAlias {

    const val NATIVE_SHORT_NAME_LENGTH = 5
    const val MIN_SERIAL_LENGTH = 6

    fun isShortForm(candidate: String?, serial: String?): Boolean {
        val short = candidate?.trim().orEmpty()
        val full = serial?.trim().orEmpty()
        if (short.length != NATIVE_SHORT_NAME_LENGTH || full.length < MIN_SERIAL_LENGTH) return false
        if (!short.all { it.isDigit() } || !full.all { it.isDigit() }) return false
        return full.endsWith(short)
    }
}