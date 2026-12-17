package app.aaps.plugins.libre3

internal actual fun libre3Sleep(millis: Long): Boolean =
    try {
        Thread.sleep(millis)
        true
    } catch (_: InterruptedException) {
        Thread.currentThread().interrupt()
        false
    }
