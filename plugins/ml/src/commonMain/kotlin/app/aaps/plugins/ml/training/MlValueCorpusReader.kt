// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.corpus.CorpusEncoder
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.ml.HostRegimeIds
import app.aaps.plugins.ml.MlRegimeEventSource
import app.aaps.plugins.ml.hostRegimeIds
import app.aaps.plugins.ml.toValueCorpusSample

/** Samples read from the store in one go when the corpus is built. About 1.4 days of a 1-minute CGM. */
internal const val VALUE_CORPUS_PAGE_ROWS = 2_000

/**
 * The VALUE corpus of one host, ready for `aimi_ml_train_start`.
 *
 * @property labelledRows rows with a label in [bytes]
 * @property bytes the corpus buffer ([CorpusEncoder.assemble])
 */
internal class EncodedValueCorpus(val labelledRows: Int, val bytes: ByteArray)

/**
 * Reads the samples of [hostId] in [fromMs]..[toMs] and builds the encoded VALUE corpus, without
 * holding the whole window in memory.
 *
 * 1. The regime timeline needs the rows of every host, but only five small columns of them
 *    ([MlSampleStore.loadRegimeRows]). Only the regime ids of the rows of [hostId] are kept
 *    ([HostRegimeIds], about 12 bytes per row); the small rows are dropped before step 2.
 * 2. The full samples of [hostId] only are read [pageRows] at a time
 *    ([MlSampleStore.loadHostSamples]). Each page is mapped, filtered by [ValueCorpusBuilder] and
 *    encoded to bytes ([CorpusEncoder.encodeRows]); its objects are dropped before the next page.
 * 3. The parts are joined with the header ([CorpusEncoder.assemble]). Pages come in (timestamp,
 *    row id) order, so the buffer is byte for byte the one of a corpus built at once.
 *
 * Expected peak for 130 000 rows of a 1-minute CGM (90 days): step 1 about 20 to 40 MB for a short
 * moment (the small rows, their regime inputs and the timeline), then about 2 MB of regime ids, one
 * page of about 5 MB, and the encoded rows (152 bytes each, about 20 MB at most). The last step
 * holds the parts and the joined buffer together, about 40 MB. Before this, the whole window of
 * every host was held as full objects several times over: several hundred MB.
 *
 * A row written between step 1 and step 2 has no regime id: it is left out, and the next run
 * takes it.
 *
 * @throws IllegalStateException when the store gives the samples out of order (the corpus would not
 *   be sorted, and the paging could loop)
 */
internal suspend fun readValueCorpus(
    samples: MlSampleStore,
    regimeEvents: MlRegimeEventSource,
    hostId: String,
    fromMs: Long,
    toMs: Long,
    pageRows: Int = VALUE_CORPUS_PAGE_ROWS,
): EncodedValueCorpus {
    require(pageRows > 0) { "pageRows must be positive" }
    val timeline = readTimeline(samples, regimeEvents, hostId, fromMs, toMs)
    val parts = ArrayList<ByteArray>()
    var labelled = 0
    var after: MlSampleRow? = null
    while (true) {
        val page = samples.loadHostSamples(hostId, fromMs, toMs, after, pageRows)
        checkOrder(page, after)
        if (page.isEmpty()) break
        val part = encodePage(page, timeline.regimes)
        labelled += part.labelledRows
        parts += part.bytes
        if (page.size < pageRows) break
        after = page.last()
    }
    return EncodedValueCorpus(
        labelledRows = labelled,
        bytes = CorpusEncoder.assemble(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, hostId, timeline.rowsInTable, parts),
    )
}

/** The regime ids of the host, and the rows of every host in the window (journal `rows_in_table`). */
private class Timeline(val regimes: HostRegimeIds, val rowsInTable: Int)

/** Step 1, in its own function so the small rows are no longer referenced once it returns. */
private suspend fun readTimeline(samples: MlSampleStore, regimeEvents: MlRegimeEventSource, hostId: String, fromMs: Long, toMs: Long): Timeline {
    val rows = samples.loadRegimeRows(fromMs, toMs)
    val events = regimeEvents.load(fromMs, toMs)
    return Timeline(regimes = hostRegimeIds(rows, events, hostId), rowsInTable = rows.size)
}

/** The labelled rows of one page, as row bytes without the header ([CorpusEncoder.encodeRows]). */
private class PagePart(val labelledRows: Int, val bytes: ByteArray)

/** One page: the labelled rows, encoded. The page objects are no longer referenced once it returns. */
private fun encodePage(page: List<MlSampleRow>, regimes: HostRegimeIds): PagePart {
    val corpusSamples = page.mapNotNull { row -> regimes.regimeOf(row.rowId)?.let { row.toValueCorpusSample(it) } }
    val built = ValueCorpusBuilder.build(corpusSamples)
    return PagePart(labelledRows = built.rows.size, bytes = CorpusEncoder.encodeRows(CorpusSchema.AIMI_UAM_V1, built.rows))
}

/** Every row must come after the one before it in (timestamp, row id) order, the first after [after]. */
private fun checkOrder(page: List<MlSampleRow>, after: MlSampleRow?) {
    var previous = after
    for (row in page) {
        if (previous != null) {
            val later = row.sample.timestamp > previous.sample.timestamp ||
                (row.sample.timestamp == previous.sample.timestamp && row.rowId > previous.rowId)
            check(later) { "the store gave the samples out of order" }
        }
        previous = row
    }
}
