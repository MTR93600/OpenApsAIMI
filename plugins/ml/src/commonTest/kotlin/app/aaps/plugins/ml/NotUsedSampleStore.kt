// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore

/**
 * The base of the test fakes of [MlSampleStore]: every method fails with "not used here". A fake
 * overrides only the methods its test uses, so a call to any other method fails the test loudly.
 */
internal open class NotUsedSampleStore : MlSampleStore {

    override suspend fun insertSamples(samples: List<MlSample>): Int = notUsed()
    override suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?> = notUsed()
    override suspend fun completeSamples(completions: List<MlSampleCompletion>): Int = notUsed()
    override suspend fun clearExclusionBit(rowIds: List<Long>, bit: Int): Int = notUsed()
    override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> = notUsed()
    override suspend fun oldestPendingMs(hostId: String): Long? = notUsed()
    override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = notUsed()
    override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = notUsed()
    override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> = notUsed()

    private fun notUsed(): Nothing = throw UnsupportedOperationException("not used here")
}
