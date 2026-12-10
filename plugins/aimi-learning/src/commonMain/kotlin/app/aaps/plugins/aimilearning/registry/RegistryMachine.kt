// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

/** Why a transition was refused. The registry is then unchanged. */
enum class RefusalReason {

    /** The registry itself breaks a rule ([ModelRegistry.problems]). Nothing can be changed. */
    REGISTRY_NOT_VALID,

    /** No model with this id. */
    UNKNOWN_MODEL,

    /** The model id or the dataset fingerprint is already in the registry (spec 4 section 2.3: duplicate). */
    DUPLICATE,

    /** Host, head mode, schema or block mask do not fit the registry (see [RegistryRules.kindProblem]). */
    WRONG_KIND,

    /** The model id, file name, fingerprint or size of the new model is not valid. */
    BAD_INPUT,

    /** The transition is not allowed from the current state (spec 4 section 2.3). */
    WRONG_STATE,

    /** The bytes the caller read do not match the stored fingerprint and size. */
    INTEGRITY_MISMATCH,

    /** The shadow evidence is not valid for this model (times, counts, errors). */
    BAD_EVIDENCE,

    /** The promotion rule did not pass; see [RegistryOutcome.Refused.promotionBlocks]. */
    PROMOTION_BLOCKED,

    /** No retired model with its file is left in the ring. */
    NO_ROLLBACK_TARGET,
}

/** The result of a transition. Pure data: the caller writes the registry, then deletes the files. */
sealed interface RegistryOutcome {

    /**
     * The new registry, and the model file names (`<modelId>.aimi`, in the host folder) to delete
     * **after** the registry was written (spec 4 section 2.4).
     *
     * [autoRollback] is set only when a safety action stopped the ACTIVE model: it tells what the
     * automatic rollback of spec 7 D7-14 did. It is null for every other transition.
     */
    data class Applied(
        val registry: ModelRegistry,
        val filesToDelete: List<String> = emptyList(),
        val autoRollback: AutoRollback? = null,
    ) : RegistryOutcome

    /** Nothing changed. */
    data class Refused(
        val reason: RefusalReason,
        val detail: String,
        val promotionBlocks: List<PromotionBlock> = emptyList(),
    ) : RegistryOutcome
}

/** What the automatic rollback did after a safety action stopped the active model (spec 7 D7-14). */
enum class AutoRollback {

    /** The previous valid model of the ring is ACTIVE again (decision by AUTO, code `ROLLBACK_AUTO`). */
    RESTORED,

    /** No valid model to go back to. No model is active: the host uses its fallback (the UAM model for AIMI). */
    NO_CANDIDATE,

    /**
     * There is a candidate, but the caller gave no bytes for it, or bytes of another model. No model
     * is active. The stop itself is never refused for this: stopping a bad model comes first.
     */
    NOT_VERIFIED,

    /** The bytes of the candidate do not match the registry: it is quarantined too. No model is active. */
    CANDIDATE_QUARANTINED,
}

/**
 * The fingerprint and size of the bytes the caller just read from the file of [modelId]. The caller
 * gets [modelId] from [RegistryMachine.autoRollbackTarget] before it calls a safety action.
 */
data class ObservedArtifact(val modelId: String, val sha256: String, val sizeBytes: Long)

/**
 * What the caller knows about a new model, after it wrote the `.aimi` file and the reader accepted
 * it. [blockMask] and [stepsMissingPermille] are the values the reader returned.
 * [trainingReference] is given for a RESIDUAL model only (see [ModelEntry.trainingReference]).
 */
data class NewChallenger(
    val modelId: String,
    val schemaId: String,
    val headMode: HeadMode,
    val modelVersion: Long,
    val formatVersion: Int,
    val trainingRunId: String,
    val datasetFingerprint: String,
    val artifactSha256: String,
    val artifactSizeBytes: Long,
    val blockMask: Int,
    val stepsMissingPermille: Int,
    val trainingReference: ResidualTrainingReference? = null,
)

/**
 * The life cycle of the models of one host, as pure transitions (spec 4 section 2.3 to 2.5, with
 * spec 6 section 5.4 and spec 7 section 2.2 and 3). Every function takes a registry and gives a
 * [RegistryOutcome]; nothing is written here.
 *
 * Allowed transitions:
 *
 * | Function | From | To |
 * |---|---|---|
 * | [addChallenger] | (new) | SHADOW (an old SHADOW or READY becomes REJECTED / SUPERSEDED) |
 * | [recordShadowEvidence] | SHADOW, READY | same state, READY back to SHADOW when the rule no longer passes, or REJECTED on a live hypo veto |
 * | [recordResidualShadowEvidence] | SHADOW, READY (RESIDUAL host) | same state, READY back to SHADOW when [ResidualPromotionRule] no longer passes, or REJECTED on a live hypo veto |
 * | [promoteToReady] | SHADOW | READY |
 * | [activateByUser] | READY | ACTIVE (the old ACTIVE becomes RETIRED) |
 * | [deactivate] | ACTIVE | RETIRED (by a safety action: the previous valid model may become ACTIVE, see below) |
 * | [rollbackByUser] | RETIRED in the ring | ACTIVE (the old ACTIVE becomes RETIRED) |
 * | [rejectChallenger] | SHADOW, READY | REJECTED |
 * | [quarantine] | SHADOW, READY, ACTIVE, RETIRED | QUARANTINED (from ACTIVE: the previous valid model may become ACTIVE) |
 * | [purgeQuarantined] | QUARANTINED | REJECTED |
 *
 * Every other move is refused with [RefusalReason.WRONG_STATE].
 *
 * Automatic rollback (spec 7 D7-14). A safety action on the ACTIVE model ([deactivate] by
 * [DecisionBy.VETO] or [DecisionBy.AUTO], [quarantine], or [verifyArtifact] on a mismatch) stops it
 * and, in the same transition, turns on again the model of [autoRollbackTarget], with decision by
 * [DecisionBy.AUTO] and code `ROLLBACK_AUTO`. This is the only move to ACTIVE that is not a gesture
 * of the user, and it only goes to a model the user turned on before, did not turn off, and that no
 * safety action ever stopped. The model just stopped can never come back by itself.
 *
 * The caller must pass the bytes of the candidate ([ObservedArtifact]): it asks [autoRollbackTarget]
 * first, reads that file, then calls the safety action. Without bytes, or with bytes of another
 * model, the stop still happens and no model is active ([AutoRollback.NOT_VERIFIED]). With bytes that
 * do not match, the candidate is quarantined too ([AutoRollback.CANDIDATE_QUARANTINED]). The safety
 * stop is never refused because of the rollback. With no candidate, the host falls back to the UAM model.
 */
object RegistryMachine {

    fun addChallenger(registry: ModelRegistry, model: NewChallenger, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        if (!RegistryRules.isValidModelId(model.modelId)) return refused(RefusalReason.BAD_INPUT, "model id ${model.modelId}")
        if (!Sha256.isFingerprint(model.artifactSha256)) return refused(RefusalReason.BAD_INPUT, "fingerprint ${model.artifactSha256}")
        if (model.artifactSizeBytes <= 0) return refused(RefusalReason.BAD_INPUT, "size ${model.artifactSizeBytes}")
        RegistryRules.kindProblem(registry.hostId, model.headMode, model.schemaId, model.blockMask, model.stepsMissingPermille)
            ?.let { return refused(RefusalReason.WRONG_KIND, it) }
        if (model.trainingReference != null && (model.headMode != HeadMode.RESIDUAL || !model.trainingReference.isFinite)) {
            return refused(RefusalReason.BAD_INPUT, "training reference ${model.trainingReference}")
        }
        if (registry.byId(model.modelId) != null) return refused(RefusalReason.DUPLICATE, "model id ${model.modelId}")
        // Spec 4 section 2.3: the dataset fingerprint alone must not be in the registry yet, in any
        // state (records are never removed). Spec 4 section 2.2 speaks of the pair (run, fingerprint);
        // the fingerprint alone is the stricter reading.
        if (registry.models.any { it.datasetFingerprint == model.datasetFingerprint }) {
            return refused(RefusalReason.DUPLICATE, "dataset ${model.datasetFingerprint}")
        }
        val toDelete = mutableListOf<String>()
        val updated = registry.models.map { m ->
            if (m.role == ModelRole.CHALLENGER) {
                toDelete += m.artifactFileName
                m.copy(
                    state = ModelState.REJECTED,
                    decisionCode = DecisionCode.SUPERSEDED,
                    decisionBy = DecisionBy.AUTO,
                    decisionDetail = "replaced by ${model.modelId}",
                    retiredAtMs = nowMs,
                    artifactDeletedAtMs = nowMs,
                )
            } else {
                m
            }
        }
        val entry = ModelEntry(
            modelId = model.modelId,
            hostId = registry.hostId,
            headMode = model.headMode,
            schemaId = model.schemaId,
            modelVersion = model.modelVersion,
            formatVersion = model.formatVersion,
            trainingRunId = model.trainingRunId,
            datasetFingerprint = model.datasetFingerprint,
            artifactFileName = RegistryRules.fileNameOf(model.modelId),
            artifactSha256 = model.artifactSha256,
            artifactSizeBytes = model.artifactSizeBytes,
            blockMask = model.blockMask,
            stepsMissingPermille = model.stepsMissingPermille,
            parentModelId = registry.active?.modelId,
            state = ModelState.SHADOW,
            decisionCode = DecisionCode.SHADOW_STARTED,
            decisionBy = DecisionBy.AUTO,
            decisionDetail = null,
            createdAtMs = nowMs,
            shadowStartedAtMs = nowMs,
            readyAtMs = null,
            activatedAtMs = null,
            retiredAtMs = null,
            artifactDeletedAtMs = null,
            inRing = false,
            shadowEvidence = null,
            liveVetoEvents = 0,
            trainingReference = model.trainingReference,
        )
        return applied(registry.copy(models = updated + entry), toDelete)
    }

    /**
     * Stores the latest [evidence] of the challenger [modelId].
     *
     * The evidence must cover the whole shadow phase: it starts exactly at the shadow start of the
     * model, and ends at or before [nowMs] and not before the evidence already stored. A sliding
     * window is refused. The running veto count of the entry ([ModelEntry.liveVetoEvents]) never
     * goes down: evidence with fewer veto events than already counted is refused.
     *
     * - With one veto event or more, the challenger is rejected at once (`HYPO_VETO_LIVE`, spec 4
     *   section 1 step 3, live rule), also when it is already READY.
     * - A READY model whose new evidence no longer passes [PromotionRule] goes back to SHADOW. Its
     *   shadow start does not change. Spec 4 has no code for this move; `SHADOW_STARTED` is used,
     *   with the blocks in the detail (a spec gap).
     */
    fun recordShadowEvidence(registry: ModelRegistry, modelId: String, evidence: ShadowEvidence, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.role != ModelRole.CHALLENGER) return refused(RefusalReason.WRONG_STATE, "${m.state} is not a challenger")
        evidenceProblem(m, evidence, nowMs)?.let { return refused(RefusalReason.BAD_EVIDENCE, it) }
        val vetoCount = maxOf(m.liveVetoEvents, evidence.hypo.vetoEvents)
        if (vetoCount > 0) {
            val rejected = m.copy(
                state = ModelState.REJECTED,
                decisionCode = DecisionCode.HYPO_VETO_LIVE,
                decisionBy = DecisionBy.VETO,
                decisionDetail = "events $vetoCount",
                retiredAtMs = nowMs,
                artifactDeletedAtMs = nowMs,
                shadowEvidence = evidence,
                liveVetoEvents = vetoCount,
            )
            return applied(registry.replace(rejected), listOf(m.artifactFileName))
        }
        val stored = m.copy(shadowEvidence = evidence, liveVetoEvents = vetoCount)
        if (m.state == ModelState.READY) {
            val blocks = PromotionRule.blocks(evidence, lastActivationOf(registry), nowMs)
            if (blocks.isNotEmpty()) {
                val back = stored.copy(
                    state = ModelState.SHADOW,
                    decisionCode = DecisionCode.SHADOW_STARTED,
                    decisionBy = DecisionBy.AUTO,
                    decisionDetail = "back to shadow: ${blocks.joinToString { it.storedName }}",
                    readyAtMs = null,
                )
                return applied(registry.replace(back))
            }
        }
        return applied(registry.replace(stored))
    }

    /**
     * Stores the latest [evidence] of the RESIDUAL challenger [modelId] (host OpenAPS SMB, spec 6
     * section 5.4) in [ModelEntry.residualEvidence]. Same checks as [recordShadowEvidence]: the
     * evidence starts at the shadow start, ends at or before [nowMs] and not before the evidence
     * already stored, and the running veto count never goes down.
     *
     * - With one veto event or more, the challenger is rejected at once (`HYPO_VETO_LIVE`).
     * - A READY model whose new evidence no longer passes [ResidualPromotionRule] goes back to
     *   SHADOW, like a VALUE model ([recordShadowEvidence]).
     * - Otherwise the evidence is stored and the state does not change. Only [promoteToReady] makes
     *   a model READY.
     */
    fun recordResidualShadowEvidence(registry: ModelRegistry, modelId: String, evidence: ResidualShadowEvidence, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        if (registry.headMode != HeadMode.RESIDUAL) return refused(RefusalReason.WRONG_KIND, "host ${registry.hostId} takes ${registry.headMode} models")
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.role != ModelRole.CHALLENGER) return refused(RefusalReason.WRONG_STATE, "${m.state} is not a challenger")
        residualEvidenceProblem(m, evidence, nowMs)?.let { return refused(RefusalReason.BAD_EVIDENCE, it) }
        val vetoCount = maxOf(m.liveVetoEvents, evidence.hypo.vetoEvents)
        if (vetoCount > 0) {
            val rejected = m.copy(
                state = ModelState.REJECTED,
                decisionCode = DecisionCode.HYPO_VETO_LIVE,
                decisionBy = DecisionBy.VETO,
                decisionDetail = "events $vetoCount",
                retiredAtMs = nowMs,
                artifactDeletedAtMs = nowMs,
                residualEvidence = evidence,
                liveVetoEvents = vetoCount,
            )
            return applied(registry.replace(rejected), listOf(m.artifactFileName))
        }
        val stored = m.copy(residualEvidence = evidence, liveVetoEvents = vetoCount)
        if (m.state == ModelState.READY) {
            val blocks = ResidualPromotionRule.blocks(evidence, lastActivationOf(registry), nowMs)
            if (blocks.isNotEmpty()) {
                val back = stored.copy(
                    state = ModelState.SHADOW,
                    decisionCode = DecisionCode.SHADOW_STARTED,
                    decisionBy = DecisionBy.AUTO,
                    decisionDetail = "back to shadow: ${blocks.joinToString { it.storedName }}",
                    readyAtMs = null,
                )
                return applied(registry.replace(back))
            }
        }
        return applied(registry.replace(stored))
    }

    /**
     * SHADOW to READY, when the stored evidence of the model passes the rule of the host:
     * [PromotionRule] on [ModelEntry.shadowEvidence] for a VALUE host, [ResidualPromotionRule] on
     * [ModelEntry.residualEvidence] for a RESIDUAL host. No evidence of the right kind blocks it.
     */
    fun promoteToReady(registry: ModelRegistry, modelId: String, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.state != ModelState.SHADOW) return refused(RefusalReason.WRONG_STATE, "${m.state} cannot be promoted")
        promotionRefusal(registry, m, nowMs)?.let { return it }
        val ready = m.copy(
            state = ModelState.READY,
            decisionCode = DecisionCode.PROMOTED,
            decisionBy = DecisionBy.AUTO,
            decisionDetail = null,
            readyAtMs = nowMs,
        )
        return applied(registry.replace(ready))
    }

    /**
     * READY to ACTIVE, by a gesture of the user. [observedSha256] and [observedSizeBytes] come from
     * the bytes the caller just read; a mismatch refuses the activation (call [quarantine] then).
     * The promotion rule of the host ([PromotionRule] or [ResidualPromotionRule], as in
     * [promoteToReady]) is checked again on the stored evidence at [nowMs]; any block refuses the
     * activation (the model stays READY until new evidence moves it). The old ACTIVE model becomes
     * RETIRED; the ring is then cut to [RegistryRules.RING_SIZE].
     */
    fun activateByUser(
        registry: ModelRegistry,
        modelId: String,
        observedSha256: String,
        observedSizeBytes: Long,
        nowMs: Long,
    ): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.state != ModelState.READY) return refused(RefusalReason.WRONG_STATE, "${m.state} cannot be activated")
        promotionRefusal(registry, m, nowMs)?.let { return it }
        integrityProblem(m, observedSha256, observedSizeBytes)?.let { return refused(RefusalReason.INTEGRITY_MISMATCH, it) }
        val activated = m.copy(
            state = ModelState.ACTIVE,
            decisionCode = DecisionCode.ACTIVATED_MANUAL,
            decisionBy = DecisionBy.USER,
            decisionDetail = null,
            activatedAtMs = nowMs,
            inRing = true,
            firstUserActivationMs = m.firstUserActivationMs ?: nowMs,
        )
        return switchActive(registry, activated, DecisionCode.SUPERSEDED, DecisionBy.USER, nowMs)
    }

    /**
     * ACTIVE to RETIRED. The model stays in the ring.
     * - by [DecisionBy.USER]: code `BASELINE_ONLY_MANUAL` (button "turn the ML off"). The host falls
     *   back to the UAM model at the next tick; the user can turn the model on again with [rollbackByUser].
     *   [rollback] is not used: the user asked for no model.
     * - by [DecisionBy.VETO] or [DecisionBy.AUTO]: code `BASELINE_ONLY_AUDIT`, a safety action (for
     *   example the live hypo veto). The model is marked as stopped by a safety action for ever, and
     *   the automatic rollback of spec 7 D7-14 runs with [rollback] (see the class documentation).
     */
    fun deactivate(
        registry: ModelRegistry,
        by: DecisionBy,
        nowMs: Long,
        detail: String? = null,
        rollback: ObservedArtifact? = null,
    ): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.active ?: return refused(RefusalReason.WRONG_STATE, "no active model")
        if (by == DecisionBy.USER) {
            val retired = m.copy(
                state = ModelState.RETIRED,
                decisionCode = DecisionCode.BASELINE_ONLY_MANUAL,
                decisionBy = by,
                decisionDetail = detail,
                retiredAtMs = nowMs,
            )
            return applied(registry.replace(retired))
        }
        val stopped = m.copy(
            state = ModelState.RETIRED,
            decisionCode = DecisionCode.BASELINE_ONLY_AUDIT,
            decisionBy = by,
            decisionDetail = detail,
            retiredAtMs = nowMs,
            safetyStoppedAtMs = m.safetyStoppedAtMs ?: nowMs,
        )
        return autoRollBack(registry.replace(stopped), m.modelId, rollback, nowMs)
    }

    /**
     * The most recent RETIRED model of the ring becomes ACTIVE again (spec 4 section 2.5, button
     * "go back to the previous model"). Allowed with or without an active model; the active one
     * becomes RETIRED. [observedSha256] and [observedSizeBytes] are checked against the target.
     */
    fun rollbackByUser(registry: ModelRegistry, observedSha256: String, observedSizeBytes: Long, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val target = rollbackTarget(registry) ?: return refused(RefusalReason.NO_ROLLBACK_TARGET, "no retired model in the ring")
        integrityProblem(target, observedSha256, observedSizeBytes)?.let { return refused(RefusalReason.INTEGRITY_MISMATCH, it) }
        val restored = target.copy(
            state = ModelState.ACTIVE,
            decisionCode = DecisionCode.ROLLBACK_MANUAL,
            decisionBy = DecisionBy.USER,
            decisionDetail = null,
            activatedAtMs = nowMs,
            retiredAtMs = null,
            firstUserActivationMs = target.firstUserActivationMs ?: nowMs,
        )
        return switchActive(registry, restored, DecisionCode.ROLLBACK_MANUAL, DecisionBy.USER, nowMs)
    }

    /**
     * The model [rollbackByUser] would restore: among the RETIRED models of the ring with their file,
     * the one with the latest retire time, but only a model retired by a user gesture or by a newer
     * activation ([isRollbackCandidate]). A model taken out by a safety action (decision by
     * [DecisionBy.VETO] or [DecisionBy.AUTO], code `BASELINE_ONLY_AUDIT` or a veto code) is never
     * the target: the user cannot turn it back on by "go back to the previous model".
     */
    fun rollbackTarget(registry: ModelRegistry): ModelEntry? =
        registry.models
            .filter { it.state == ModelState.RETIRED && it.inRing && it.artifactDeletedAtMs == null && isRollbackCandidate(it) }
            .maxByOrNull { it.retiredAtMs ?: Long.MIN_VALUE }

    /**
     * The decision codes of a RETIRED model that can be rolled back to, always with
     * [DecisionBy.USER]: replaced by a newer activation (`SUPERSEDED`), replaced by a rollback
     * (`ROLLBACK_MANUAL`), or turned off by the user (`BASELINE_ONLY_MANUAL`). A list of what is
     * allowed, so a new safety code is never a rollback target by mistake.
     */
    val ROLLBACK_CANDIDATE_CODES: Set<DecisionCode> =
        setOf(DecisionCode.SUPERSEDED, DecisionCode.ROLLBACK_MANUAL, DecisionCode.BASELINE_ONLY_MANUAL)

    /**
     * True when [entry] was retired by a user gesture or a newer activation, and no safety action
     * ever stopped it ([ModelEntry.safetyStoppedAtMs] is null).
     */
    fun isRollbackCandidate(entry: ModelEntry): Boolean =
        entry.decisionBy == DecisionBy.USER && entry.decisionCode in ROLLBACK_CANDIDATE_CODES && entry.safetyStoppedAtMs == null

    /**
     * The model the automatic rollback of spec 7 D7-14 would turn on again after a safety action on
     * the active model, or null when there is none. The same choice as [rollbackTarget], but only
     * among models the user turned on before ([ModelEntry.firstUserActivationMs]), and never a model
     * the user turned off (`BASELINE_ONLY_MANUAL`): the user said they did not want that model, so
     * only the user can turn it on again ([rollbackByUser]). This keeps both conditions of D7-14 and
     * adds this one. The active model itself is never the target. Before a safety action, the caller
     * reads the file of this model and passes its fingerprint and size as an [ObservedArtifact].
     */
    fun autoRollbackTarget(registry: ModelRegistry): ModelEntry? =
        registry.models
            .filter {
                it.state == ModelState.RETIRED && it.inRing && it.artifactDeletedAtMs == null &&
                    isRollbackCandidate(it) && it.firstUserActivationMs != null &&
                    it.decisionCode != DecisionCode.BASELINE_ONLY_MANUAL
            }
            .maxByOrNull { it.retiredAtMs ?: Long.MIN_VALUE }

    /** SHADOW or READY to REJECTED, for a rule that failed outside this module (for example a replay). */
    fun rejectChallenger(registry: ModelRegistry, modelId: String, code: DecisionCode, by: DecisionBy, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.role != ModelRole.CHALLENGER) return refused(RefusalReason.WRONG_STATE, "${m.state} is not a challenger")
        val rejected = m.copy(
            state = ModelState.REJECTED,
            decisionCode = code,
            decisionBy = by,
            decisionDetail = null,
            retiredAtMs = nowMs,
            artifactDeletedAtMs = nowMs,
        )
        return applied(registry.replace(rejected), listOf(m.artifactFileName))
    }

    /**
     * Any served or restorable model to QUARANTINED (spec 4 section 2.3): it leaves the ring, it is
     * never served again, its file is kept for inspection. It is marked as stopped by a safety
     * action for ever. For a non-finite output of the active model use code `QUARANTINE_NONFINITE_PROD`,
     * for a fingerprint or size mismatch `QUARANTINE_HASH`.
     *
     * When the model was ACTIVE, the automatic rollback of spec 7 D7-14 runs with [rollback] (see the
     * class documentation). For any other state [rollback] is not used.
     */
    fun quarantine(
        registry: ModelRegistry,
        modelId: String,
        code: DecisionCode,
        nowMs: Long,
        detail: String? = null,
        rollback: ObservedArtifact? = null,
    ): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        val allowed = m.state == ModelState.SHADOW || m.state == ModelState.READY ||
            m.state == ModelState.ACTIVE || (m.state == ModelState.RETIRED && m.inRing)
        if (!allowed) return refused(RefusalReason.WRONG_STATE, "${m.state} cannot be quarantined")
        val q = m.copy(
            state = ModelState.QUARANTINED,
            decisionCode = code,
            decisionBy = DecisionBy.VETO,
            decisionDetail = detail,
            retiredAtMs = nowMs,
            inRing = false,
            safetyStoppedAtMs = m.safetyStoppedAtMs ?: nowMs,
        )
        if (m.state == ModelState.ACTIVE) return autoRollBack(registry.replace(q), m.modelId, rollback, nowMs)
        return applied(registry.replace(q))
    }

    /**
     * Checks the bytes of [modelId] against the registry. A mismatch quarantines the model
     * (`QUARANTINE_HASH`); a match changes nothing. Use it when a model file is loaded. A mismatch
     * on the ACTIVE model runs the automatic rollback with [rollback], like [quarantine].
     */
    fun verifyArtifact(
        registry: ModelRegistry,
        modelId: String,
        observedSha256: String,
        observedSizeBytes: Long,
        nowMs: Long,
        rollback: ObservedArtifact? = null,
    ): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        val problem = integrityProblem(m, observedSha256, observedSizeBytes) ?: return applied(registry)
        return quarantine(registry, modelId, DecisionCode.QUARANTINE_HASH, nowMs, problem, rollback)
    }

    /** QUARANTINED to REJECTED, by the user only, after inspection. The file is deleted. */
    fun purgeQuarantined(registry: ModelRegistry, modelId: String, nowMs: Long): RegistryOutcome {
        validOrRefused(registry)?.let { return it }
        val m = registry.byId(modelId) ?: return refused(RefusalReason.UNKNOWN_MODEL, modelId)
        if (m.state != ModelState.QUARANTINED) return refused(RefusalReason.WRONG_STATE, "${m.state} is not quarantined")
        val purged = m.copy(
            state = ModelState.REJECTED,
            decisionCode = DecisionCode.PURGED_MANUAL,
            decisionBy = DecisionBy.USER,
            decisionDetail = null,
            artifactDeletedAtMs = nowMs,
        )
        return applied(registry.replace(purged), listOf(m.artifactFileName))
    }

    /** Null when the bytes match [entry], else the reason. */
    fun integrityProblem(entry: ModelEntry, observedSha256: String, observedSizeBytes: Long): String? = when {
        entry.artifactDeletedAtMs != null -> "file of ${entry.modelId} was deleted"
        observedSha256 != entry.artifactSha256 -> "fingerprint of ${entry.modelId} does not match"
        observedSizeBytes != entry.artifactSizeBytes -> "size of ${entry.modelId} does not match"
        else -> null
    }

    /**
     * Spec 7 D7-14. [stopped] is the registry right after the safety action took the active model
     * [stoppedId] out, so it has no active model. Turns on the [autoRollbackTarget] when [observed]
     * is for that model and matches it. Any doubt leaves no active model (the host uses the UAM model).
     */
    private fun autoRollBack(stopped: ModelRegistry, stoppedId: String, observed: ObservedArtifact?, nowMs: Long): RegistryOutcome.Applied {
        val target = autoRollbackTarget(stopped) ?: return RegistryOutcome.Applied(stopped, autoRollback = AutoRollback.NO_CANDIDATE)
        if (observed == null || observed.modelId != target.modelId) {
            return RegistryOutcome.Applied(stopped, autoRollback = AutoRollback.NOT_VERIFIED)
        }
        val problem = integrityProblem(target, observed.sha256, observed.sizeBytes)
        if (problem != null) {
            val q = target.copy(
                state = ModelState.QUARANTINED,
                decisionCode = DecisionCode.QUARANTINE_HASH,
                decisionBy = DecisionBy.VETO,
                decisionDetail = problem,
                retiredAtMs = nowMs,
                inRing = false,
                safetyStoppedAtMs = target.safetyStoppedAtMs ?: nowMs,
            )
            return RegistryOutcome.Applied(stopped.replace(q), autoRollback = AutoRollback.CANDIDATE_QUARANTINED)
        }
        val restored = target.copy(
            state = ModelState.ACTIVE,
            decisionCode = DecisionCode.ROLLBACK_AUTO,
            decisionBy = DecisionBy.AUTO,
            decisionDetail = "back after the safety stop of $stoppedId",
            activatedAtMs = nowMs,
            retiredAtMs = null,
        )
        val next = stopped.replace(restored)
        // The rules must accept the result; if not, keep no active model rather than a doubtful one.
        if (next.problems().isNotEmpty()) return RegistryOutcome.Applied(stopped, autoRollback = AutoRollback.NO_CANDIDATE)
        return RegistryOutcome.Applied(next, autoRollback = AutoRollback.RESTORED)
    }

    // The new active model replaces the old one in one step, then the ring is cut.
    private fun switchActive(
        registry: ModelRegistry,
        newActive: ModelEntry,
        oldCode: DecisionCode,
        by: DecisionBy,
        nowMs: Long,
    ): RegistryOutcome {
        val models = registry.models.map { m ->
            when {
                m.modelId == newActive.modelId -> newActive
                m.state == ModelState.ACTIVE -> m.copy(
                    state = ModelState.RETIRED,
                    decisionCode = oldCode,
                    decisionBy = by,
                    decisionDetail = "replaced by ${newActive.modelId}",
                    retiredAtMs = nowMs,
                )

                else -> m
            }
        }
        return evictOutsideRing(registry.copy(models = models), nowMs)
    }

    /**
     * Spec 4 section 2.4: while more than [RegistryRules.RING_SIZE] models are in the ring, the
     * RETIRED model with the oldest activation leaves it, and its file is deleted. The ACTIVE model
     * is never evicted. The record stays.
     */
    fun evictOutsideRing(registry: ModelRegistry, nowMs: Long): RegistryOutcome.Applied {
        var models = registry.models
        val toDelete = mutableListOf<String>()
        while (models.count { it.inRing } > RegistryRules.RING_SIZE) {
            val oldest = models
                .filter { it.inRing && it.state == ModelState.RETIRED }
                .minByOrNull { it.activatedAtMs ?: Long.MIN_VALUE } ?: break
            toDelete += oldest.artifactFileName
            models = models.map {
                if (it.modelId == oldest.modelId) {
                    it.copy(
                        inRing = false,
                        artifactDeletedAtMs = nowMs,
                        decisionCode = DecisionCode.RING_EVICTED,
                        decisionBy = DecisionBy.AUTO,
                        decisionDetail = null,
                    )
                } else {
                    it
                }
            }
        }
        return RegistryOutcome.Applied(registry.copy(models = models), toDelete)
    }

    /**
     * The latest activation of any model of the host, null when none (spec 4: 7 days between
     * promotions). Also read by [app.aaps.plugins.aimilearning.training.TrainingRules].
     */
    internal fun lastActivationOf(registry: ModelRegistry): Long? = registry.models.mapNotNull { it.activatedAtMs }.maxOrNull()

    /**
     * Null when the stored evidence of [m] passes the promotion rule of the head mode of [registry]
     * at [nowMs], else the refusal with its blocks. No evidence of the right kind counts as a shadow
     * phase that is too short.
     */
    private fun promotionRefusal(registry: ModelRegistry, m: ModelEntry, nowMs: Long): RegistryOutcome.Refused? {
        val lastActivationMs = lastActivationOf(registry)
        val blocks = when (registry.headMode) {
            HeadMode.VALUE    -> m.shadowEvidence?.let { PromotionRule.blocks(it, lastActivationMs, nowMs) }
            HeadMode.RESIDUAL -> m.residualEvidence?.let { ResidualPromotionRule.blocks(it, lastActivationMs, nowMs) }
        } ?: return refused(RefusalReason.PROMOTION_BLOCKED, "no evidence", listOf(PromotionBlock.SHADOW_TOO_SHORT))
        return if (blocks.isEmpty()) null else refused(RefusalReason.PROMOTION_BLOCKED, blocks.joinToString { it.storedName }, blocks)
    }

    private fun evidenceProblem(m: ModelEntry, e: ShadowEvidence, nowMs: Long): String? {
        val start = m.shadowStartedAtMs ?: return "model has no shadow start"
        val old = m.shadowEvidence
        return when {
            e.fromMs != start -> "evidence must start at the shadow start"
            old != null && e.toMs < old.toMs -> "evidence ends before the stored evidence"
            e.hypo.vetoEvents < m.liveVetoEvents -> "fewer veto events than already counted"
            e.toMs < e.fromMs -> "evidence ends before it starts"
            e.toMs > nowMs -> "evidence ends in the future"
            e.predictions < 0 -> "negative prediction count"
            !e.modelMaeU.isFinite() || !e.uamModelMaeU.isFinite() || e.modelMaeU < 0.0 || e.uamModelMaeU < 0.0 -> "errors must be finite and not negative"
            e.hypo.hypoSetTicks < 0 || e.hypo.vetoEvents < 0 || e.hypo.vetoEvents > e.hypo.hypoSetTicks -> "bad hypo counts"
            else -> null
        }
    }

    private fun residualEvidenceProblem(m: ModelEntry, e: ResidualShadowEvidence, nowMs: Long): String? {
        val start = m.shadowStartedAtMs ?: return "model has no shadow start"
        val old = m.residualEvidence
        val errors = listOf(e.modelMaeU, e.constantMaeU, e.modelRmseU, e.constantRmseU)
        return when {
            e.fromMs != start -> "evidence must start at the shadow start"
            old != null && e.toMs < old.toMs -> "evidence ends before the stored evidence"
            e.hypo.vetoEvents < m.liveVetoEvents -> "fewer veto events than already counted"
            e.toMs < e.fromMs -> "evidence ends before it starts"
            e.toMs > nowMs -> "evidence ends in the future"
            e.predictions < 0 -> "negative prediction count"
            errors.any { !it.isFinite() || it < 0.0 } -> "errors must be finite and not negative"
            e.hypo.hypoSetTicks < 0 || e.hypo.vetoEvents < 0 || e.hypo.vetoEvents > e.hypo.hypoSetTicks -> "bad hypo counts"
            else -> null
        }
    }

    private fun ModelRegistry.replace(entry: ModelEntry): ModelRegistry =
        copy(models = models.map { if (it.modelId == entry.modelId) entry else it })

    private fun validOrRefused(registry: ModelRegistry): RegistryOutcome.Refused? {
        val problems = registry.problems()
        return if (problems.isEmpty()) null else RegistryOutcome.Refused(RefusalReason.REGISTRY_NOT_VALID, problems.joinToString("; "))
    }

    private fun refused(reason: RefusalReason, detail: String, blocks: List<PromotionBlock> = emptyList()) =
        RegistryOutcome.Refused(reason, detail, blocks)

    private fun applied(registry: ModelRegistry, filesToDelete: List<String> = emptyList()) =
        RegistryOutcome.Applied(registry, filesToDelete)
}
