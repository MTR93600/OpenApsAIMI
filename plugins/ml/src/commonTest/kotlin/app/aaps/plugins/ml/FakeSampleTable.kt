// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleCompletion
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import kotlinx.coroutines.awaitCancellation

/**
 * A fake sample table with the rules of the real one: unique on (timestamp, provenance), row ids,
 * pending rows, and a completion that changes a row only while it is pending. Writes can fail
 * ([failWith], [failNextWrites]) or never end ([blockWrites], [blockCompletions]); reads never fail.
 */
internal class FakeSampleTable : NotUsedSampleStore() {

    private val rows = mutableListOf<MlSampleRow>()
    private var nextId = 1L

    var failWith: Exception? = null

    /** The next this many writes fail, then writes work again. */
    var failNextWrites = 0
    var blockWrites = false

    /** Completions never end; inserts still work. */
    var blockCompletions = false

    var pendingInsertCalls = 0
        private set
    var wholeInsertCalls = 0
        private set
    var completeCalls = 0
        private set
    var pendingReads = 0
        private set

    /**
     * The row id of every completion the capture asked for in a write that worked, in order, also when
     * the row was already resolved and the table left it as it was.
     */
    val completionRequests = mutableListOf<Long>()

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
        if (blockCompletions) awaitCancellation()
        write()
        completionRequests += completions.map { it.rowId }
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
        return true
    }

    private val order = compareBy<MlSampleRow>({ it.sample.timestamp }, { it.rowId })

    private fun MlSampleRow.isAfter(after: MlSampleRow?) = after == null || order.compare(this, after) > 0

    override suspend fun loadPendingSamples(after: MlSampleRow?, limit: Int): List<MlSampleRow> {
        pendingReads++
        return rows.filter { it.sample.provenance == MlSample.Provenance.NATIVE && it.sample.resolvedAtMs == null && it.isAfter(after) }
            .sortedWith(order).take(limit)
    }

    var clearBitCalls = 0
        private set

    override suspend fun clearExclusionBit(rowIds: List<Long>, bit: Int): Int {
        clearBitCalls++
        write()
        var updated = 0
        for (i in rows.indices) {
            val row = rows[i]
            if (row.rowId !in rowIds || row.sample.resolvedAtMs == null) continue
            rows[i] = MlSampleRow(row.rowId, row.sample.copy(exclusionFlags = row.sample.exclusionFlags and bit.inv()))
            updated++
        }
        return updated
    }

    override suspend fun loadHostSamples(hostId: String, fromMs: Long, toMs: Long, after: MlSampleRow?, limit: Int): List<MlSampleRow> =
        rows.filter { it.sample.hostId == hostId && it.sample.timestamp in fromMs..toMs && it.isAfter(after) }.sortedWith(order).take(limit)

    /** The row with id [rowId] as it is now. */
    fun row(rowId: Long): MlSample = rows.single { it.rowId == rowId }.sample

    override suspend fun oldestPendingMs(hostId: String): Long? =
        rows.filter { it.sample.hostId == hostId && it.sample.provenance == MlSample.Provenance.NATIVE && it.sample.resolvedAtMs == null }
            .minOfOrNull { it.sample.timestamp }
}
