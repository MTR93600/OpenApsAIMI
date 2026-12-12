// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.registry

import app.aaps.plugins.aimilearning.schema.AimiUamFeatureSchemaV1
import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1

/**
 * The mode of the model head (spec 7 section 2). It is written in `TRAINING_META` byte 124 of the
 * `.aimi` file (0 = RESIDUAL, 1 = VALUE) and stored in each registry entry.
 */
enum class HeadMode(val code: Int) {

    /** A bounded change of the host SMB (spec 6). Host V1: OpenAPS SMB. */
    RESIDUAL(0),

    /** A full SMB dose in U, in place of the `modelUAM.tflite` output (spec 7). Host V1: AIMI. */
    VALUE(1),
}

/**
 * The life cycle state of one model (spec 4 section 2.3, changed by spec 7 section 2.2 and 3).
 *
 * Spec 7 adds [READY]: the promotion rule makes a model "ready", and only a gesture of the user
 * makes it [ACTIVE]. There is no CANDIDATE state here: the training refuses a model before it
 * writes the file (spec 7 section 7.1, rust SPEC_NOTES point 24), so a model reaches the registry
 * only after its training gates passed, and it enters [SHADOW] at once.
 */
enum class ModelState {

    /** Answers on every tick, but the answer is only recorded, never used for a dose. */
    SHADOW,

    /** Passed the promotion rule. Still answers in shadow. Waits for the user. */
    READY,

    /** The user turned it on. The only state whose answer reaches the dose. At most one per host. */
    ACTIVE,

    /** Was [ACTIVE] before. Can be turned on again (rollback) while it is in the ring. */
    RETIRED,

    /** Failed a rule or was replaced before it was ever active. Terminal. File deleted. */
    REJECTED,

    /** The file is not the file the registry knows (fingerprint, size) or it gave a bad output. Never served. */
    QUARANTINED,
}

/** The role of a model (spec 7 section 3). It comes from the state, it is never stored. */
enum class ModelRole {

    /** The [ModelState.ACTIVE] model. */
    CHAMPION,

    /** The [ModelState.SHADOW] or [ModelState.READY] model. At most one per host. */
    CHALLENGER,

    /** Any other state. */
    NONE,
}

/** Who took the last decision on an entry (spec 4 section 2.2, field `decisionBy`). */
enum class DecisionBy {

    /** A rule of the registry or of the gates. */
    AUTO,

    /** The user, on the status screen. */
    USER,

    /** An automatic safety action: hypo veto, integrity, audit. */
    VETO,
}

/**
 * The reason of the last decision on an entry (spec 4 section 2.6, a closed list). The registry
 * refuses to read a name that is not in this list.
 *
 * [PURGED_MANUAL] is not in spec 4: spec 4 lets the user move a quarantined model to REJECTED but
 * gives no code for it. It is added here and listed as a spec gap.
 *
 * [ROLLBACK_AUTO] is not in spec 4 either: it marks the model that the registry turned on again by
 * itself after a safety action stopped the active model (spec 7 D7-14).
 */
enum class DecisionCode {
    CREATED,
    SHADOW_STARTED,
    PROMOTED,
    ACTIVATED_MANUAL,
    SUPERSEDED,
    GATE_MAE_RATIO,
    GATE_RMSE_RATIO,
    GATE_CHAMPION_MARGIN,
    NOTHING_TO_LEARN,
    HELDOUT_TOO_SMALL,
    HELDOUT_CONTAMINATED,
    GATE_NONFINITE,
    GATE_RANGE,
    GATE_SPREAD,
    HYPO_VETO_RETRO,
    HYPO_VETO_LIVE,
    DIFF_TIR_DEGRADED,
    DIFF_VETO_BELOW70,
    DIFF_VETO_BELOW54,
    DIFF_INSULIN_OUT_OF_BAND,
    DIFF_INCONCLUSIVE,
    REPLAY_PARITY_FAIL,
    COVERAGE_ALL_ABSENT,
    RAMP_STAGE_UP,
    RAMP_STAGE_DOWN_VETO,
    ROLLBACK_MANUAL,
    ROLLBACK_AUTO,
    ROLLBACK_VETO,
    ROLLBACK_AUDIT,
    ROLLBACK_BREAKER,
    BASELINE_ONLY_MANUAL,
    BASELINE_ONLY_AUDIT,
    QUARANTINE_HASH,
    QUARANTINE_NONFINITE_PROD,
    QUARANTINE_ORIGIN,
    ORPHAN_ARTIFACT,
    RING_EVICTED,
    RETIRED_MANUAL,
    PURGED_MANUAL,
}

/**
 * Which head mode and which feature schema each host takes (spec 6, spec 7 section 4 and D7-18).
 *
 * - `AIMI` takes [HeadMode.RESIDUAL] models of `aimi-uam-v1` (D7-18: before, VALUE models).
 * - `OPENAPS_SMB` takes [HeadMode.RESIDUAL] models of `aimi-smb-core-v1`.
 *
 * Any other host, mode or schema is unknown, and the registry refuses it. A VALUE model serves no
 * host any more: an AIMI registry written for VALUE models is obsolete
 * ([ModelRegistryJson.decodeObsolete]).
 */
object HostModelKind {

    /** Host id of AIMI (spec 6 section 2.3). */
    const val HOST_AIMI = "AIMI"

    /** Host id of OpenAPS SMB (spec 6 section 2.3). */
    const val HOST_OPENAPS_SMB = "OPENAPS_SMB"

    /** The head mode of [hostId], or null when the host is not a V1 host. */
    fun headModeOf(hostId: String): HeadMode? = when (hostId) {
        HOST_AIMI -> HeadMode.RESIDUAL
        HOST_OPENAPS_SMB -> HeadMode.RESIDUAL
        else -> null
    }

    /** The only feature schema id a model of [hostId] may have, or null when the host is not a V1 host. */
    fun schemaIdOf(hostId: String): String? = when (hostId) {
        HOST_AIMI -> AimiUamFeatureSchemaV1.SCHEMA_ID
        HOST_OPENAPS_SMB -> SmbFeatureSchemaV1.SCHEMA_ID
        else -> null
    }
}
