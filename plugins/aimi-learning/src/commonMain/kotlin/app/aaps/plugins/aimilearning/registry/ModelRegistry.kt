// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.inference.ValueModelInputPlan

/**
 * The summary of a hypo veto check over a set of ticks (spec 4 section 1 step 3, live rule, with
 * the change of spec 6 section 5.4). Built by [HypoVetoRule.summarize].
 *
 * - [hypoSetTicks]: ticks of the set `H`, a tick whose 60 minute horizon is over and that was
 *   followed by a CGM reading below 70 mg/dL.
 * - [vetoEvents]: ticks of `H` whose excess was above 0.02 U.
 * - [maxExcessU] and [worstTickMs]: the largest excess in `H` and its tick, null when `H` is empty.
 */
data class HypoVetoSummary(
    val hypoSetTicks: Int,
    val vetoEvents: Int,
    val maxExcessU: Double?,
    val worstTickMs: Long?,
)

/**
 * What the shadow evaluation of one challenger measured (spec 7 section 2.2). It covers the ticks
 * from [fromMs] to [toMs]; the caller computes it from the sample table.
 *
 * It must cover the WHOLE shadow phase: [fromMs] is always the shadow start of the model
 * ([ModelEntry.shadowStartedAtMs]). A sliding window (for example "the last 14 days") is refused,
 * because it could forget a hypo veto event that happened earlier in the shadow.
 *
 * - [predictions]: ticks where the model answered and the label D7-3 is known.
 * - [modelMaeU] and [tfliteMaeU]: mean absolute error, in U, against the label D7-3, of the model
 *   and of `modelUAM.tflite`, on these same ticks.
 * - [hypo]: the live hypo veto over the same ticks.
 */
data class ShadowEvidence(
    val fromMs: Long,
    val toMs: Long,
    val predictions: Int,
    val modelMaeU: Double,
    val tfliteMaeU: Double,
    val hypo: HypoVetoSummary,
    val recordedAtMs: Long,
)

/**
 * One model in the registry (spec 4 section 2.2, with spec 6 section 5.4 and spec 7 section 3).
 *
 * Only the fields this lot uses are here. The gate list, the coverage, the cap ramp and the
 * training windows of spec 4 belong to the residual gates and are left for that lot.
 *
 * [blockMask] and [stepsMissingPermille] are the two raw fields that the `.aimi` reader returned
 * (rust SPEC_NOTES point 24). The registry never reads the `.aimi` bytes itself.
 *
 * [liveVetoEvents] is the running count of live hypo veto events seen in the shadow evidence of
 * this model. It never goes down. A model with one event or more is never served again: it is
 * REJECTED (or QUARANTINED).
 *
 * [firstUserActivationMs] is the time of the first activation by a gesture of the user
 * ([RegistryMachine.activateByUser] or [RegistryMachine.rollbackByUser]), null when the user never
 * turned this model on. It never changes after that. Only such a model can be turned on again by
 * the registry itself (spec 7 D7-14).
 *
 * [safetyStoppedAtMs] is the time a safety action stopped this model (hypo veto, fingerprint or
 * size mismatch, non-finite output, audit), null when it never happened. It never goes back to
 * null: a model stopped once by a safety action is never turned on again automatically, and the
 * user cannot roll back to it either.
 *
 * RESIDUAL models only (host OpenAPS SMB), null for a VALUE model and in registry files written
 * before these fields existed:
 * - [trainingReference]: the median and the mean of the training labels, computed by the training
 *   on the phone. The shadow evaluation measures the model against these constants (spec 6 section
 *   5.4). Without it no evidence can be computed.
 * - [residualEvidence]: the latest shadow evidence of the model
 *   ([RegistryMachine.recordResidualShadowEvidence]). [shadowEvidence] stays null for such a model.
 */
data class ModelEntry(
    val modelId: String,
    val hostId: String,
    val headMode: HeadMode,
    val schemaId: String,
    val modelVersion: Long,
    val formatVersion: Int,
    val trainingRunId: String,
    val datasetFingerprint: String,
    val artifactFileName: String,
    val artifactSha256: String,
    val artifactSizeBytes: Long,
    val blockMask: Int,
    val stepsMissingPermille: Int,
    val parentModelId: String?,
    val state: ModelState,
    val decisionCode: DecisionCode,
    val decisionBy: DecisionBy,
    val decisionDetail: String?,
    val createdAtMs: Long,
    val shadowStartedAtMs: Long?,
    val readyAtMs: Long?,
    val activatedAtMs: Long?,
    val retiredAtMs: Long?,
    val artifactDeletedAtMs: Long?,
    val inRing: Boolean,
    val shadowEvidence: ShadowEvidence?,
    val liveVetoEvents: Int,
    val author: String = AUTHOR,
    val firstUserActivationMs: Long? = null,
    val safetyStoppedAtMs: Long? = null,
    val trainingReference: ResidualTrainingReference? = null,
    val residualEvidence: ResidualShadowEvidence? = null,
) {

    /** Champion when [ModelState.ACTIVE], challenger when [ModelState.SHADOW] or [ModelState.READY]. */
    val role: ModelRole
        get() = when (state) {
            ModelState.ACTIVE -> ModelRole.CHAMPION
            ModelState.SHADOW, ModelState.READY -> ModelRole.CHALLENGER
            else -> ModelRole.NONE
        }

    /**
     * The input plan of a VALUE model (spec 7 section 4.1), or null when this is not a VALUE model
     * or when the stored mask is not valid.
     */
    fun valueInputPlan(): ValueModelInputPlan? =
        if (headMode == HeadMode.VALUE) ValueModelInputPlan.fromModelFile(blockMask, stepsMissingPermille) else null

    companion object {

        /** Author mark of the registry (decision n° 3 of the specification). */
        const val AUTHOR = "MTRDIAB"
    }
}

/**
 * The registry of one host (spec 4 section 2.1). One file `model_registry.json` per host folder,
 * next to the `.aimi` files (spec 7 section 3). Every entry has the [hostId] and [headMode] of the
 * registry. Records are never removed: only the model files are deleted.
 */
data class ModelRegistry(
    val hostId: String,
    val headMode: HeadMode,
    val models: List<ModelEntry>,
) {

    /** The active model, or null. */
    val active: ModelEntry? get() = models.firstOrNull { it.state == ModelState.ACTIVE }

    /** The shadow or ready model, or null. */
    val challenger: ModelEntry? get() = models.firstOrNull { it.role == ModelRole.CHALLENGER }

    /** The models of the ring: the active one and the retired ones whose file is kept. */
    val ring: List<ModelEntry> get() = models.filter { it.inRing }

    fun byId(modelId: String): ModelEntry? = models.firstOrNull { it.modelId == modelId }

    /** Every broken rule. An empty list means the registry can be used. */
    fun problems(): List<String> = RegistryRules.problems(this)

    companion object {

        /** A registry with no model for [hostId], or null when the host is not a V1 host. */
        fun empty(hostId: String): ModelRegistry? {
            val mode = HostModelKind.headModeOf(hostId) ?: return null
            return ModelRegistry(hostId = hostId, headMode = mode, models = emptyList())
        }
    }
}

/** The rules a registry must follow. A registry that breaks one is not used at all. */
object RegistryRules {

    /** Spec 4 section 2.4: the ring holds 3 models at most. */
    const val RING_SIZE = 3

    /** A model file name: `<modelId>.aimi` (spec 7 section 3). */
    const val MODEL_FILE_EXTENSION = ".aimi"

    /** Spec 6 A1: a host id has 16 ASCII characters at most. */
    const val MAX_HOST_ID_LENGTH = 16

    /** Longest model id. A UUID has 36 characters. */
    const val MAX_MODEL_ID_LENGTH = 64

    /** Host ids are upper-case letters, digits and `_`; this keeps them safe as a folder name. */
    fun isValidHostId(hostId: String): Boolean =
        hostId.isNotEmpty() && hostId.length <= MAX_HOST_ID_LENGTH &&
            hostId.all { it in 'A'..'Z' || it in '0'..'9' || it == '_' }

    /** Model ids are letters, digits and `-`; never a `/`, a `.` or a space, so they are safe in a path. */
    fun isValidModelId(modelId: String): Boolean =
        modelId.isNotEmpty() && modelId.length <= MAX_MODEL_ID_LENGTH &&
            modelId.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' }

    fun fileNameOf(modelId: String): String = modelId + MODEL_FILE_EXTENSION

    /**
     * The problems of the model kind: host, head mode, schema and the block mask fields.
     * Null when the kind is valid.
     *
     * - The host must take [mode] (a VALUE model never serves a RESIDUAL host, and the other way round).
     * - The schema must be the one of [mode].
     * - VALUE on `aimi-uam-v1`: exactly one of the bits masked / kept-gated, checked with
     *   [ValueModelInputPlan.fromModelFile] (round-5 contract).
     * - RESIDUAL: mask 0 and missing rate 0 (rust SPEC_NOTES point 24).
     */
    fun kindProblem(hostId: String, mode: HeadMode, schemaId: String, blockMask: Int, missingPermille: Int): String? {
        val hostMode = HostModelKind.headModeOf(hostId) ?: return "unknown host $hostId"
        if (hostMode != mode) return "host $hostId takes $hostMode models, not $mode"
        val schema = HostModelKind.schemaIdOf(mode)
        if (schemaId != schema) return "a $mode model must use schema $schema, not $schemaId"
        return when (mode) {
            HeadMode.VALUE ->
                if (ValueModelInputPlan.fromModelFile(blockMask, missingPermille) == null) {
                    "VALUE model: block mask $blockMask and missing rate $missingPermille are not valid"
                } else {
                    null
                }

            HeadMode.RESIDUAL ->
                if (blockMask != 0 || missingPermille != 0) "RESIDUAL model: block mask and missing rate must be 0" else null
        }
    }

    fun problems(registry: ModelRegistry): List<String> {
        val out = mutableListOf<String>()
        if (!isValidHostId(registry.hostId)) out += "host id ${registry.hostId} is not valid"
        val hostMode = HostModelKind.headModeOf(registry.hostId)
        if (hostMode != registry.headMode) out += "host ${registry.hostId} does not take ${registry.headMode} models"
        val ids = registry.models.map { it.modelId }
        if (ids.size != ids.toSet().size) out += "two models have the same id"
        for (m in registry.models) {
            if (!isValidModelId(m.modelId)) out += "model id ${m.modelId} is not valid"
            if (m.hostId != registry.hostId) out += "model ${m.modelId} belongs to host ${m.hostId}"
            if (m.headMode != registry.headMode) out += "model ${m.modelId} is a ${m.headMode} model"
            kindProblem(m.hostId, m.headMode, m.schemaId, m.blockMask, m.stepsMissingPermille)?.let { out += "model ${m.modelId}: $it" }
            if (m.artifactFileName != fileNameOf(m.modelId)) out += "model ${m.modelId} has file name ${m.artifactFileName}"
            if (!Sha256.isFingerprint(m.artifactSha256)) out += "model ${m.modelId} has a bad fingerprint"
            if (m.artifactSizeBytes <= 0) out += "model ${m.modelId} has a bad size"
            if (m.inRing && m.state != ModelState.ACTIVE && m.state != ModelState.RETIRED) {
                out += "model ${m.modelId} is in the ring in state ${m.state}"
            }
            if (m.state == ModelState.ACTIVE && !m.inRing) out += "active model ${m.modelId} is not in the ring"
            if (m.inRing && m.artifactDeletedAtMs != null) out += "model ${m.modelId} is in the ring with no file"
            if (m.state == ModelState.ACTIVE && m.activatedAtMs == null) out += "active model ${m.modelId} has no activation time"
            if (m.inRing && m.activatedAtMs == null) out += "model ${m.modelId} is in the ring but was never active"
            out += activeOrRetiredProblems(m)
            if (m.headMode == HeadMode.VALUE && (m.trainingReference != null || m.residualEvidence != null)) {
                out += "VALUE model ${m.modelId} has RESIDUAL fields"
            }
            if (m.liveVetoEvents < 0) out += "model ${m.modelId} has a negative veto count"
            if (m.liveVetoEvents > 0 && m.state != ModelState.REJECTED && m.state != ModelState.QUARANTINED) {
                out += "model ${m.modelId} had a live hypo veto but is ${m.state}"
            }
        }
        if (registry.models.count { it.state == ModelState.ACTIVE } > 1) out += "more than one active model"
        if (registry.models.count { it.role == ModelRole.CHALLENGER } > 1) out += "more than one challenger"
        if (registry.models.count { it.inRing } > RING_SIZE) out += "more than $RING_SIZE models in the ring"
        return out
    }

    /** Spec 7 section 2.2: the decisions of the user that can make a model ACTIVE. */
    val ACTIVE_DECISION_CODES: Set<DecisionCode> = setOf(DecisionCode.ACTIVATED_MANUAL, DecisionCode.ROLLBACK_MANUAL)

    /**
     * An ACTIVE model must come from one of two decisions:
     * - a gesture of the user: decision by [DecisionBy.USER] with a code of [ACTIVE_DECISION_CODES];
     * - the automatic rollback of spec 7 D7-14: decision by [DecisionBy.AUTO] with code
     *   `ROLLBACK_AUTO`, and only on a model the user turned on before ([ModelEntry.firstUserActivationMs]).
     *
     * In both cases the model must have a ready time and stored shadow evidence of its head mode, and it must never
     * have been stopped by a safety action ([ModelEntry.safetyStoppedAtMs] is null). A RETIRED model
     * of the ring must also have been ready and active. A file edited by hand that breaks this is
     * not used at all (no model is served).
     */
    private fun activeOrRetiredProblems(m: ModelEntry): List<String> {
        val out = mutableListOf<String>()
        if (m.state == ModelState.ACTIVE) {
            when (m.decisionBy) {
                DecisionBy.USER ->
                    if (m.decisionCode !in ACTIVE_DECISION_CODES) out += "active model ${m.modelId} has code ${m.decisionCode}"

                DecisionBy.AUTO -> {
                    if (m.decisionCode != DecisionCode.ROLLBACK_AUTO) out += "active model ${m.modelId} has code ${m.decisionCode}"
                    if (m.firstUserActivationMs == null) out += "active model ${m.modelId} is back by itself but the user never turned it on"
                }

                DecisionBy.VETO -> out += "active model ${m.modelId} was not turned on by the user or by a rollback"
            }
            if (m.safetyStoppedAtMs != null) out += "active model ${m.modelId} was stopped by a safety action before"
            if (m.readyAtMs == null) out += "active model ${m.modelId} was never ready"
            val evidence = if (m.headMode == HeadMode.RESIDUAL) m.residualEvidence else m.shadowEvidence
            if (evidence == null) out += "active model ${m.modelId} has no shadow evidence"
        }
        if (m.state == ModelState.RETIRED && m.inRing) {
            if (m.readyAtMs == null) out += "retired model ${m.modelId} in the ring was never ready"
            if (m.activatedAtMs == null) out += "retired model ${m.modelId} in the ring was never active"
        }
        return out
    }
}
