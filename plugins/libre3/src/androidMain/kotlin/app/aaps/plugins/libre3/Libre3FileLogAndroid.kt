package app.aaps.plugins.libre3

/**
 * Android keeps the driver log in `AndroidAPS.log` through slf4j. It does not open a second file.
 */
internal actual fun libre3EnsureFileLog() = Unit
