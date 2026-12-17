package app.aaps.plugins.libre3

import kotlin.time.Clock

/**
 * iOS sink. It prints to standard output, which Xcode shows, with the same tag Android uses so the
 * two logs read the same way.
 *
 * The line is scrubbed once in [Libre3FileLog.append], then stored in the file and in
 * [Libre3CommLog.shared]. The print keeps the text the driver wrote.
 * [app.aaps.plugins.libre3.session.Libre3PairingTrace] does not write key bytes unless its secret
 * flag is turned on, and that flag stays off.
 */
internal actual fun libre3LogWrite(level: Libre3LogLevel, message: String, cause: Throwable?) {
    val rawSuffix = if (cause == null) "" else " cause=$cause"
    println("${Libre3LogMarkers.TAG} ${level.name} $message$rawSuffix")
    val kept = Libre3FileLog.append(level.name, message + rawSuffix)
    Libre3CommLog.shared.add(Clock.System.now().toEpochMilliseconds(), level.name, kept)
}
