package app.aaps.plugins.dexcomg6

/**
 * How serious a driver line is. Each platform maps this onto its own log.
 */
internal enum class G6LogLevel { DEBUG, INFO, WARN, ERROR }

/**
 * Writes one driver line on the platform the driver is running on.
 *
 * The session machine records protocol lines in [G6CommLog]. This function is the other half:
 * scan, connect, and radio lines. Android sends them through slf4j under [G6LogMarkers.TAG],
 * which is the name Lot 3's log screen filters on. iOS writes them into [G6CommLog.shared].
 */
internal expect fun g6LogWrite(level: G6LogLevel, message: String, cause: Throwable?)

internal object G6Log {

    fun d(message: String) = g6LogWrite(G6LogLevel.DEBUG, message, null)

    fun i(message: String) = g6LogWrite(G6LogLevel.INFO, message, null)

    fun w(message: String) = g6LogWrite(G6LogLevel.WARN, message, null)

    fun e(message: String) = g6LogWrite(G6LogLevel.ERROR, message, null)

    fun e(message: String, cause: Throwable) = g6LogWrite(G6LogLevel.ERROR, message, cause)
}
