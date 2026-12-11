package app.aaps.plugins.libre3

import kotlin.time.Clock

/**
 * iOS sink. It prints to standard output, which Xcode shows, with the same tag Android uses so the
 * two logs read the same way.
 *
 * iPhone has no AAPS log file yet, so the line also goes to [Libre3CommLog.shared]. That buffer is
 * what a log screen can show on this phone. [Libre3CommLog.add] cuts down addresses, peripheral ids
 * and hex dumps before it keeps the line. The print keeps the text the driver wrote, so a person
 * debugging in Xcode still sees it. [app.aaps.plugins.libre3.session.Libre3PairingTrace] does not
 * write key bytes unless its secret flag is turned on, and that flag stays off.
 */
internal actual fun libre3LogWrite(level: Libre3LogLevel, message: String, cause: Throwable?) {
    val suffix = if (cause == null) "" else " cause=$cause"
    println("${Libre3LogMarkers.TAG} ${level.name} $message$suffix")
    Libre3CommLog.shared.add(Clock.System.now().toEpochMilliseconds(), level.name, message + suffix)
}
