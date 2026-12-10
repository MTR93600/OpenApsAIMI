// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

/** How the model of a tick answers. */
enum class TickAnswer {

    /** No model: the host keeps its fallback (the UAM model for AIMI, its own baseline for OpenAPS SMB). */
    NONE,

    /** A model answers, but the answer is only recorded (spec 7 section 2.2). */
    SHADOW,

    /** The active model answers, and the host may use the answer. */
    ACTIVE,
}

/** Why [TickModelSelector.choose] gave [TickAnswer.NONE]. */
enum class NoModelReason {

    /** The registry could not be read, or breaks a rule. */
    NO_REGISTRY,

    /** The registry belongs to another host. */
    HOST_MISMATCH,

    /** The host asks for another head mode (a VALUE model never serves a RESIDUAL host). */
    HEAD_MODE_MISMATCH,

    /** No active and no challenger model. */
    NO_MODEL,

    /** There is a model, but its loaded bytes were not checked or do not match the registry. */
    NOT_VERIFIED,
}

/**
 * What runs on one tick.
 * - [answering]: the model whose answer is returned to the host, as [answer] says.
 * - [shadowOnly]: a challenger that also runs when an active model answers; its answer is only recorded.
 */
data class TickModels(
    val answer: TickAnswer,
    val answering: ModelEntry?,
    val shadowOnly: ModelEntry?,
    val noModelReason: NoModelReason?,
)

/**
 * Which model answers this tick. Pure, no I/O.
 *
 * - The ACTIVE model answers [TickAnswer.ACTIVE] when it is usable; the challenger (SHADOW or
 *   READY) then runs in shadow next to it.
 * - Else a usable challenger answers [TickAnswer.SHADOW]: READY is still shadow, only the user
 *   makes a model active (spec 7 section 2.2).
 * - Else [TickAnswer.NONE].
 *
 * "Usable" means: same host and head mode as the caller, valid model kind (schema and block mask),
 * and the bytes the caller loaded have the stored fingerprint. [loadedFingerprints] maps a model id
 * to [Sha256.fingerprint] of the bytes that were really loaded. A model not in the map, or with
 * another fingerprint, is never served.
 *
 * The user switches (`aimi_ml_<host>_inference`) are not read here: the plugin checks them before.
 */
object TickModelSelector {

    fun choose(
        registry: ModelRegistry?,
        hostId: String,
        headMode: HeadMode,
        loadedFingerprints: Map<String, String>,
    ): TickModels {
        if (registry == null || registry.problems().isNotEmpty()) return none(NoModelReason.NO_REGISTRY)
        if (registry.hostId != hostId) return none(NoModelReason.HOST_MISMATCH)
        if (HostModelKind.headModeOf(hostId) != headMode || registry.headMode != headMode) return none(NoModelReason.HEAD_MODE_MISMATCH)
        val active = registry.active
        val challenger = registry.challenger
        if (active == null && challenger == null) return none(NoModelReason.NO_MODEL)
        val activeOk = active?.takeIf { usable(it, hostId, headMode, loadedFingerprints) }
        val challengerOk = challenger?.takeIf { usable(it, hostId, headMode, loadedFingerprints) }
        return when {
            activeOk != null -> TickModels(TickAnswer.ACTIVE, activeOk, challengerOk, null)
            challengerOk != null -> TickModels(TickAnswer.SHADOW, challengerOk, null, null)
            else -> none(NoModelReason.NOT_VERIFIED)
        }
    }

    private fun usable(m: ModelEntry, hostId: String, headMode: HeadMode, loaded: Map<String, String>): Boolean =
        m.hostId == hostId &&
            m.headMode == headMode &&
            m.artifactDeletedAtMs == null &&
            RegistryRules.kindProblem(m.hostId, m.headMode, m.schemaId, m.blockMask, m.stepsMissingPermille) == null &&
            loaded[m.modelId] == m.artifactSha256

    private fun none(reason: NoModelReason) = TickModels(TickAnswer.NONE, null, null, reason)
}
