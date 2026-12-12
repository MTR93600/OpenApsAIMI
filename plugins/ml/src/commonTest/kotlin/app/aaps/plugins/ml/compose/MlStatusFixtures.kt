// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.compose

import app.aaps.plugins.aimilearning.registry.DecisionBy
import app.aaps.plugins.aimilearning.registry.DecisionCode
import app.aaps.plugins.aimilearning.registry.HeadMode
import app.aaps.plugins.aimilearning.registry.HostModelKind
import app.aaps.plugins.aimilearning.registry.ModelEntry
import app.aaps.plugins.aimilearning.registry.ModelRegistry
import app.aaps.plugins.aimilearning.registry.ModelState

/** A synthetic AIMI VALUE model entry for the status screen tests. No real model. */
internal fun syntheticEntry(id: String, state: ModelState, createdAtMs: Long, shadowStartedAtMs: Long? = null) = ModelEntry(
    modelId = id,
    hostId = HostModelKind.HOST_AIMI,
    headMode = HeadMode.VALUE,
    schemaId = "synthetic-schema",
    modelVersion = 1L,
    formatVersion = 1,
    trainingRunId = "run-$id",
    datasetFingerprint = "0".repeat(64),
    artifactFileName = "$id.aimi",
    artifactSha256 = "1".repeat(64),
    artifactSizeBytes = 100L,
    blockMask = 0,
    stepsMissingPermille = 0,
    parentModelId = null,
    state = state,
    decisionCode = DecisionCode.CREATED,
    decisionBy = DecisionBy.AUTO,
    decisionDetail = null,
    createdAtMs = createdAtMs,
    shadowStartedAtMs = shadowStartedAtMs,
    readyAtMs = null,
    activatedAtMs = null,
    retiredAtMs = null,
    artifactDeletedAtMs = null,
    inRing = state == ModelState.ACTIVE || state == ModelState.RETIRED,
    residualEvidence = null,
    liveVetoEvents = 0,
)

/** A synthetic AIMI VALUE registry holding [models]. */
internal fun syntheticRegistry(vararg models: ModelEntry) = ModelRegistry(HostModelKind.HOST_AIMI, HeadMode.VALUE, models.toList())
