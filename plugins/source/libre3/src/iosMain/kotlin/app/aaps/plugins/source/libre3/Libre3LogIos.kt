package app.aaps.plugins.source.libre3

/**
 * iOS: standard output, with the same tag as Android. The iOS app does not have the Libre 3 driver
 * yet, so only the shared tests write lines here.
 */
internal actual fun libre3LogWrite(level: Libre3LogLevel, message: String, cause: Throwable?) {
    val causeSuffix = if (cause == null) "" else " cause=$cause"
    println("${Libre3LogMarkers.TAG} ${level.name} $message$causeSuffix")
}
