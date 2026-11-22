// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import java.security.SecureRandom

internal actual fun platformSecureSeed(): Long? = runCatching { SecureRandom().nextLong() }.getOrNull()
