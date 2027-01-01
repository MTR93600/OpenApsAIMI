package app.aaps.plugins.source.libre3.crypto

import java.security.SecureRandom

/** JVM secure random (Android and desktop), the same `java.security.SecureRandom` the driver always used. */
internal actual fun libre3SecureRandom(): Libre3RandomSource {
    val random = SecureRandom()
    return Libre3RandomSource { out -> random.nextBytes(out) }
}
