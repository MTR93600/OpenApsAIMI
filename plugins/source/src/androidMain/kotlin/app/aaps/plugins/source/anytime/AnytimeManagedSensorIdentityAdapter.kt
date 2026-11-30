package app.aaps.plugins.source.anytime

import android.content.Context
import java.util.Locale

data class AnytimeRestoredSensorCallbacks(
    val sensorId: String,
    val displayName: String,
    val family: AnytimeConstants.Family,
    val qrContent: String,
    val k: Float,
    val r: Float,
    val lastGlucoseId: Int,
    val sensorStartAtMs: Long,
    val timelineStartAtMs: Long,
    val warmupStartedAtMs: Long,
    val isBound: Boolean,
)

class AnytimeManagedSensorIdentityAdapter(
    private val context: Context,
    private val registry: AnytimeRegistry = AnytimeRegistry(context),
) {
    fun canonicalize(rawId: String?): String = AnytimeConstants.canonicalSensorId(rawId)

    fun matches(a: String?, b: String?): Boolean =
        AnytimeConstants.matchesCanonicalOrKnownNativeAlias(a, b)

    fun resolveCanonical(rawOrAlias: String?): String {
        val canonical = canonicalize(rawOrAlias)
        if (canonical.isEmpty()) return ""
        val known = registry.sensors()
        if (canonical in known) return canonical
        return known.firstOrNull { matches(it, canonical) } ?: canonical
    }

    fun aliasesFor(sensorId: String): Set<String> {
        val canonical = resolveCanonical(sensorId)
        if (canonical.isEmpty()) return emptySet()
        val result = linkedSetOf(canonical)
        AnytimeConstants.macAddressFromSensorId(canonical)?.let { result.add(it) }
        val deviceName = registry.getDeviceName(canonical)
        if (deviceName.isNotBlank()) result.add(deviceName.trim().uppercase(Locale.US))
        return result
    }

    fun managesOwnStorage(): Boolean = true

    fun createRestoredCallbacks(sensorId: String): AnytimeRestoredSensorCallbacks? {
        val canonical = resolveCanonical(sensorId)
        if (canonical.isEmpty()) return null
        val displayName = registry.getDeviceName(canonical).ifBlank {
            AnytimeConstants.macAddressFromSensorId(canonical) ?: canonical
        }
        val familyEntry = AnytimeConstants.resolveFamily(displayName)
        return AnytimeRestoredSensorCallbacks(
            sensorId = canonical,
            displayName = displayName,
            family = familyEntry.family,
            qrContent = registry.getQrContent(canonical),
            k = registry.getK(canonical),
            r = registry.getR(canonical),
            lastGlucoseId = registry.getLastGlucoseId(canonical),
            sensorStartAtMs = registry.getSensorStartAtMs(canonical),
            timelineStartAtMs = registry.getTimelineStartAtMs(canonical),
            warmupStartedAtMs = registry.getWarmupStartedAtMs(canonical),
            isBound = registry.isBound(canonical),
        )
    }
}