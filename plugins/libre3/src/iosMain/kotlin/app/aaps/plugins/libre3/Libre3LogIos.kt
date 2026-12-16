package app.aaps.plugins.libre3

import kotlin.time.Clock

/**
 * iOS sink. It prints to standard output, which Xcode shows, with the same tag Android uses so the
 * two logs read the same way.
 *
 * The same line is written to [Libre3FileLog], a few files in the logs folder, and to
 * [Libre3CommLog.shared], the memory copy the screen uses when the file is not there yet. The
 * message is scrubbed before the cause is joined on, so a ` cause=` tail cannot hide a hex dump.
 * The file scrubs again, so a PIN, a key or a receiver id in the cause does not reach the disk.
 * The print keeps the text the driver wrote, so a person debugging in Xcode still sees it.
 * [app.aaps.plugins.libre3.session.Libre3PairingTrace] does not write key bytes unless its secret
 * flag is turned on, and that flag stays off.
 */
internal actual fun libre3LogWrite(level: Libre3LogLevel, message: String, cause: Throwable?) {
    val rawSuffix = if (cause == null) "" else " cause=$cause"
    println("${Libre3LogMarkers.TAG} ${level.name} $message$rawSuffix")
    // One scrub for the memory buffer and the file. `append` scrubs again, which is a no-op
    // on text that is already clean, and it still covers a caller that writes the file directly.
    val kept = Libre3FileLogRedaction.redact(message + rawSuffix)
    Libre3CommLog.shared.add(Clock.System.now().toEpochMilliseconds(), level.name, kept)
    Libre3FileLog.append(level.name, kept)
}
