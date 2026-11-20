// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.plugins.aimilearning.bootstrap.StoredApsRun
import app.aaps.plugins.aimilearning.bootstrap.StoredApsSpan
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject

/** The stored APS results the bootstrap reads (spec 1 section 3.2, R2 and R3). */
interface MlBootstrapSource {

    /** For each stored algorithm: first run, last run, number of runs. */
    suspend fun spans(): List<StoredApsSpan>

    /** Every stored run in [fromMs, toMs), oldest first, with its JSON as stored. */
    suspend fun runs(fromMs: Long, toMs: Long): List<StoredApsRun>
}

/** [MlBootstrapSource] over the AAPS database. The reads run on the IO dispatcher of the persistence layer. */
@ContributesBinding(AppScope::class)
@Inject
class PersistenceMlBootstrapSource(private val persistenceLayer: PersistenceLayer) : MlBootstrapSource {

    override suspend fun spans(): List<StoredApsSpan> =
        persistenceLayer.getApsResultSpans().map { StoredApsSpan(it.algorithm.name, it.firstMs, it.lastMs, it.count) }

    override suspend fun runs(fromMs: Long, toMs: Long): List<StoredApsRun> =
        persistenceLayer.getApsResultRecords(fromMs, toMs).map {
            StoredApsRun(
                id = it.id,
                timestamp = it.timestamp,
                utcOffset = it.utcOffset,
                algorithm = it.algorithm.name,
                glucoseStatusJson = it.glucoseStatusJson,
                iobDataJson = it.iobDataJson,
                profileJson = it.profileJson,
                mealDataJson = it.mealDataJson,
                autosensDataJson = it.autosensDataJson,
                resultJson = it.resultJson,
            )
        }
}
