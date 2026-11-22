// Plugin ML AIMI - MTRDIAB
package app.aaps.database.persistence

import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.database.AppRepository
import app.aaps.database.persistence.converters.fromDb
import app.aaps.database.persistence.converters.toDb
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.withContext

@ContributesBinding(AppScope::class)
@SingleIn(AppScope::class)
@Inject
class MlSampleStoreImpl(
    private val repository: AppRepository
) : MlSampleStore {

    override suspend fun insertSamples(samples: List<MlSample>): Int = withContext(aapsIoDispatcher) {
        if (samples.isEmpty()) 0
        else repository.insertAimiMlSamples(samples.map { it.toDb() }).count { it > 0 }
    }

    override suspend fun countSamples(hostId: String): Int = withContext(aapsIoDispatcher) {
        repository.countAimiMlSamples(hostId)
    }

    override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = withContext(aapsIoDispatcher) {
        MlHostSampleStats(
            hostId = hostId,
            all = repository.getAimiMlSampleCounts(hostId, since = 0L).fromDb(),
            recent = repository.getAimiMlSampleCounts(hostId, since = recentSinceMs).fromDb(),
            contexts = repository.getAimiMlContextCounts(hostId).fromDb(),
        )
    }

    override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = withContext(aapsIoDispatcher) {
        repository.getAimiMlRegimeRowsBetween(fromMs, toMs).map {
            MlSampleRegimeRow(
                rowId = it.id,
                timestamp = it.timestamp,
                hostId = it.algorithm,
                baselineFormulaVersion = it.baselineFormulaVersion,
                provenance = MlSample.Provenance.valueOf(it.provenance),
            )
        }
    }

    override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
        withContext(aapsIoDispatcher) {
            // The first page starts at fromMs: every row id is above Long.MIN_VALUE.
            val afterTimestamp = after?.sample?.timestamp?.coerceAtLeast(fromMs) ?: fromMs
            val afterId = if (after == null || after.sample.timestamp < fromMs) Long.MIN_VALUE else after.rowId
            repository.getAimiMlHostSamplesAfter(hostId, afterTimestamp, afterId, toMs, limit).map { MlSampleRow(rowId = it.id, sample = it.fromDb()) }
        }
}
