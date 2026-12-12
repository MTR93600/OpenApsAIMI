package app.aaps.plugins.dexcomg6

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * Android sink. The logger name is [G6LogMarkers.TAG] (`DEXCOM_G6`).
 *
 * AAPS writes slf4j to `AndroidAPS.log`. Lot 3's log screen keeps a line when that name is in
 * `DriverLogFilter.loggerNames`. The line is also in logcat under the same tag.
 *
 * The line also goes to [G6CommLog.shared], like on iOS and the JVM, so every platform has the
 * same in-memory buffer of the last 24 hours (a few hundred short lines a day).
 */
private val logger: Logger = LoggerFactory.getLogger(G6LogMarkers.TAG)

internal actual fun g6LogWrite(level: G6LogLevel, message: String, cause: Throwable?) {
    val suffix = if (cause == null) "" else " cause=$cause"
    G6CommLog.shared.add(System.currentTimeMillis(), level.name, message + suffix)
    when (level) {
        G6LogLevel.DEBUG -> logger.debug(message)
        G6LogLevel.INFO -> logger.info(message)
        G6LogLevel.WARN -> logger.warn(message)
        G6LogLevel.ERROR -> if (cause == null) logger.error(message) else logger.error(message, cause)
    }
}
