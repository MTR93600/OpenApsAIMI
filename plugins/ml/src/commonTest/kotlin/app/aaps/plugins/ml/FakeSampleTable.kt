// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlHostSampleStats
import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import kotlinx.coroutines.awaitCancellation

/**
 * A fake sample table with the rules of the real one: unique on (timestamp, provenance), row ids,
 * pending rows, and a completion that changes a row only while it is pending. Writes can fail
 * ([failWith], [failNextWrites]) or never end ([blockWrites]); reads never fail.
 */
internal class FakeSampleTable : MlSampleStore {

    private val rows = mutableListOf<MlSampleRow>()
    private var nextId = 1L

    var failWith: Exception? = null

    /** The next this many writes fail, then writes work again. */
    var failNextWrites = 0
    var blockWrites = false

    var pendingInsertCalls = 0
        private set
    var wholeInsertCalls = 0
        private set
    var completeCalls = 0
        private set

    /** The row id of every completion that really changed a row, in order. */
    val completedIds = mutableListOf<Long>()

    val all: List<MlSample> get() = rows.map { it.sample }
    val pending: List<MlSample> get() = all.filter { it.resolvedAtMs == null }

    /** The resolved rows: completed, or written whole. */
    val written: List<MlSample> get() = all.filter { it.resolvedAtMs != null }

    /** Stores [sample] as it is, for example a pending row left by a process that died. Returns its row id. */
    fun put(sample: MlSample): Long = add(sample)

    fun idOf(timestamp: Long): Long = rows.single { it.sample.timestamp == timestamp }.rowId

    private fun add(sample: MlSample): Long {
        val id = nextId++
        rows += MlSampleRow(id, sample)
        return id
    }

    private fun exists(sample: MlSample) = rows.any { it.sample.timestamp == sample.timestamp && it.sample.provenance == sample.provenance }

    private suspend fun write() {
        if (blockWrites) awaitCancellation()
        failWith?.let { throw it }
        if (failNextWrites > 0) {
            failNextWrites--
            throw IllegalStateException("write failed")
        }
    }

    override suspend fun insertSamples(samples: List<MlSample>): Int {
        wholeInsertCalls++
        write()
        var added = 0
        for (s in samples) {
            if (exists(s)) continue
            add(s)
            added++
        }
        return added
    }

    override suspend fun insertPendingSamples(samples: List<MlSample>): List<Long?> {
        pendingInsertCalls++
        write()
        return samples.map { s -> if (exists(s)) null else add(s.copy(resolvedAtMs = null)) }
    }

    override suspend fun completeSamples(completions: List<MlSampleCompletion>): Int {
        completeCalls++
        write()
        return completions.count { complete(it) }
    }

    private fun complete(c: MlSampleCompletion): Boolean {
        val index = rows.indexOfFirst { it.rowId == c.rowId && it.sample.resolvedAtMs == null }
        if (index < 0) return false
        val s = rows[index].sample
        rows[index] = MlSampleRow(
            c.rowId,
            s.copy(
                resolvedAtMs = c.resolvedAtMs,
                deliveredSmbU = c.deliveredSmbU ?: s.deliveredSmbU,
                outcomeBg30Mgdl = c.outcomeBg30Mgdl,
                outcomeTimestampMs = c.outcomeTimestampMs,
                labelSmbU = c.labelSmbU,
                tdd7dPerHour = c.tdd7dPerHour,
                tdd2dPerHour = c.tdd2dPerHour,
                tddDailyPerHour = c.tddDailyPerHour,
                tdd24hPerHour = c.tdd24hPerHour,
                lastCarbAgeMin = c.lastCarbAgeMin,
                contextCode = c.contextCode,
                regimeFlags = c.regimeFlags,
                exclusionFlags = c.exclusionFlags,
                inResidualCorpus = c.inResidualCorpus,
            )
        )
        completedIds += c.rowId
        return true
    }

    private val order = compareBy<MlSampleRow>({ it.sample.timestamp }, { it.rowId })

    private fun MlSampleRow.isAfter(after: MlSampleRow?) = after == null || order.compare(this, after) > 0

    override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> =
        rows.filter { it.sample.provenance == MlSample.Provenance.NATIVE && it.sample.resolvedAtMs == null && it.isAfter(after) }
            .sortedWith(order).take(limit)

    override suspend fun oldestPendingMs(hostId: String): Long? =
        rows.filter { it.sample.hostId == hostId && it.sample.provenance == MlSample.Provenance.NATIVE && it.sample.resolvedAtMs == null }
            .minOfOrNull { it.sample.timestamp }

    override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
        rows.filter { it.sample.hostId == hostId && it.sample.timestamp in fromMs..toMs && it.isAfter(after) }.sortedWith(order).take(limit)

    override suspend fun countSamples(hostId: String): Int = written.count { it.hostId == hostId }

    override suspend fun hostStats(hostId: String, recentSinceMs: Long): MlHostSampleStats = throw UnsupportedOperationException("not used here")
    override suspend fun loadRegimeRows(fromMs: Long, toMs: Long): List<MlSampleRegimeRow> = throw UnsupportedOperationException("not used here")
}
