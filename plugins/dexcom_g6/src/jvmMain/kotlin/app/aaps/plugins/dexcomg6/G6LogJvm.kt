package app.aaps.plugins.dexcomg6

/**
 * JVM sink used by `jvmTest`. Lines go to [G6CommLog.shared], the same buffer iOS shows.
 */
internal actual fun g6LogWrite(level: G6LogLevel, message: String, cause: Throwable?) {
    val suffix = if (cause == null) "" else " cause=$cause"
    G6CommLog.shared.add(System.currentTimeMillis(), level.name, message + suffix)
}
