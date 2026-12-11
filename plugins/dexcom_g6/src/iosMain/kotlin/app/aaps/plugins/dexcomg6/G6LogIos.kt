package app.aaps.plugins.dexcomg6

import kotlin.time.Clock

/**
 * iOS sink. The line is printed for Xcode and stored in [G6CommLog.shared].
 *
 * The shared buffer is what the iOS log screen reads. A line that only Xcode can see is no
 * help when a transmitter will not connect.
 */
internal actual fun g6LogWrite(level: G6LogLevel, message: String, cause: Throwable?) {
    val suffix = if (cause == null) "" else " cause=$cause"
    println("${G6LogMarkers.TAG} ${level.name} $message$suffix")
    G6CommLog.shared.add(Clock.System.now().toEpochMilliseconds(), level.name, message + suffix)
}
