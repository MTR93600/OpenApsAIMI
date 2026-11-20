// Plugin ML AIMI - MTRDIAB
package app.aaps.database.persistence.converters

import app.aaps.core.interfaces.aps.ml.MlContextCounts
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCounts
import app.aaps.database.daos.AimiMlContextCounts
import app.aaps.database.daos.AimiMlSampleCounts

fun AimiMlSampleCounts.fromDb(): MlSampleCounts =
    MlSampleCounts(
        samples = samples,
        usableSamples = usableSamples,
        usableDosedSamples = usableDosedSamples,
        usableDosedOutsideMealSamples = usableDosedOutsideMealSamples,
        collectionDays = collectionDays,
        firstSampleMs = firstSampleMs,
        lastSampleMs = lastSampleMs,
    )

/**
 * Contexts are mapped by name, like the sample converter. A stored name that is not a known context
 * is left out rather than counted under the wrong one.
 */
fun List<AimiMlContextCounts>.fromDb(): List<MlContextCounts> =
    mapNotNull { row ->
        MlSample.ContextCode.entries.firstOrNull { it.name == row.contextCode }?.let { context ->
            MlContextCounts(
                context = context,
                samples = row.samples,
                usableSamples = row.usableSamples,
                usableLabelNonZero = row.usableLabelNonZero,
            )
        }
    }
