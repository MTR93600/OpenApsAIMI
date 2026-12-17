package app.aaps.plugins.libre3

import java.util.Calendar

/**
 * Android keeps the driver log in `AndroidAPS.log` through slf4j. It does not open a second file.
 */
internal actual fun libre3EnsureFileLog() = Unit

/** Local time, `HH:mm:ss.SSS`, the same shape as a line in `AndroidAPS.log`. */
internal actual fun libre3LogStamp(nowMs: Long): String {
    val calendar = Calendar.getInstance()
    calendar.timeInMillis = nowMs
    return pad2(calendar.get(Calendar.HOUR_OF_DAY)) + ":" +
        pad2(calendar.get(Calendar.MINUTE)) + ":" +
        pad2(calendar.get(Calendar.SECOND)) + "." +
        pad3(calendar.get(Calendar.MILLISECOND))
}

private fun pad2(value: Int): String = if (value < 10) "0$value" else "$value"

private fun pad3(value: Int): String = when {
    value < 10  -> "00$value"
    value < 100 -> "0$value"
    else        -> "$value"
}
