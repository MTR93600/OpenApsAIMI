// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.training

import app.aaps.core.interfaces.aps.ml.MlSample
import app.aaps.core.interfaces.aps.ml.MlSampleRegimeRow
import app.aaps.core.interfaces.aps.ml.MlSampleRow
import app.aaps.core.interfaces.aps.ml.MlSampleStore
import app.aaps.plugins.aimilearning.corpus.CorpusEncoder
import app.aaps.plugins.aimilearning.corpus.CorpusHeadMode
import app.aaps.plugins.aimilearning.corpus.CorpusSchema
import app.aaps.plugins.aimilearning.corpus.residual.ResidualCorpusBuilder
import app.aaps.plugins.aimilearning.corpus.value.ValueCorpusBuilder
import app.aaps.plugins.aimilearning.registry.ResidualTrainingReference
import app.aaps.plugins.ml.HostRegimeIds
import app.aaps.plugins.ml.MlRegimeEventSource
import app.aaps.plugins.ml.hostRegimeIds
import app.aaps.plugins.ml.toResidualCorpusSample
import app.aaps.plugins.ml.toValueCorpusSample

/** Samples read from the store in one go when the corpus is built. About 1.4 days of a 1-minute CGM. */
internal const val CORPUS_PAGE_ROWS = 2_000

/**
 * The corpus of one host, ready for `aimi_ml_train_start`.
 *
 * @property labelledRows rows with a label in [bytes]
 * @property bytes the corpus buffer ([CorpusEncoder.assemble])
 * @property residualReference RESIDUAL corpus only: the median and the mean of the labels the
 *   reference counts ([ResidualTrainingReference.countsRow]); null for a VALUE corpus, or when no
 *   row counts
 */
internal class EncodedCorpus(val labelledRows: Int, val bytes: ByteArray, val residualReference: ResidualTrainingReference? = null)

/**
 * Reads the samples of [hostId] in [fromMs]..[toMs] and builds the encoded VALUE corpus (AIMI host)
 * with [readCorpusPages]. Pending rows are left out ([isPending]).
 */
internal suspend fun readValueCorpus(
    samples: MlSampleStore,
    regimeEvents: MlRegimeEventSource,
    hostId: String,
    fromMs: Long,
    toMs: Long,
    pageRows: Int = CORPUS_PAGE_ROWS,
): EncodedCorpus {
    // The AIMI host has no imported rows (live loop only), so the first native row is not needed here.
    val pages = readCorpusPages(samples, regimeEvents, hostId, fromMs, toMs, pageRows) { page, regimes, _ ->
        val corpusSamples = page.mapNotNull { row ->
            if (row.isPending()) null else regimes.regimeOf(row.rowId)?.let { row.toValueCorpusSample(it) }
        }
        val built = ValueCorpusBuilder.build(corpusSamples)
        PagePart(labelledRows = built.rows.size, bytes = CorpusEncoder.encodeRows(CorpusSchema.AIMI_UAM_V1, built.rows))
    }
    return EncodedCorpus(
        labelledRows = pages.labelledRows,
        bytes = CorpusEncoder.assemble(CorpusSchema.AIMI_UAM_V1, CorpusHeadMode.VALUE, hostId, pages.rowsInTable, pages.parts),
    )
}

/**
 * Reads the samples of [hostId] in [fromMs]..[toMs] and builds the encoded RESIDUAL corpus
 * (OpenAPS SMB host, schema `aimi-smb-core-v1`) with [readCorpusPages] and [ResidualCorpusBuilder].
 *
 * It also keeps the label of each row that counts for the training reference
 * ([ResidualTrainingReference.countsRow]): 8 bytes per row, about 1 MB for 90 days of a 1-minute
 * CGM. Their median and mean are [EncodedCorpus.residualReference].
 *
 * Each tick counts once: an imported row (`RECONSTRUCTED_BDD`) at or after the first native row of
 * the host in the window is left out ([isImportedTwin]). Pending rows are left out ([isPending]). The table is unique on (timestamp,
 * provenance), so the import can store a second row for a tick the phone already recorded live.
 * The live row wins.
 */
internal suspend fun readResidualCorpus(
    samples: MlSampleStore,
    regimeEvents: MlRegimeEventSource,
    hostId: String,
    fromMs: Long,
    toMs: Long,
    pageRows: Int = CORPUS_PAGE_ROWS,
): EncodedCorpus {
    val labels = LabelList()
    val pages = readCorpusPages(samples, regimeEvents, hostId, fromMs, toMs, pageRows) { page, regimes, firstNativeMs ->
        val corpusSamples = page.mapNotNull { row ->
            if (row.isPending() || row.isImportedTwin(firstNativeMs)) null else regimes.regimeOf(row.rowId)?.let { row.toResidualCorpusSample(it) }
        }
        val built = ResidualCorpusBuilder.build(corpusSamples)
        built.rows.forEach { if (ResidualTrainingReference.countsRow(it)) labels.add(it.label) }
        PagePart(labelledRows = built.rows.size, bytes = CorpusEncoder.encodeRows(CorpusSchema.SMB_CORE_V1, built.rows))
    }
    return EncodedCorpus(
        labelledRows = pages.labelledRows,
        bytes = CorpusEncoder.assemble(CorpusSchema.SMB_CORE_V1, CorpusHeadMode.RESIDUAL, hostId, pages.rowsInTable, pages.parts),
        residualReference = ResidualTrainingReference.fromLabels(labels.values, labels.size),
    )
}

/**
 * True for a pending row: the tick is stored, its result is not (`resolvedAtMs` null). Its outcome,
 * delivered SMB, label and filters are not known yet, so both corpora leave it out. Checked on its
 * own, not through a missing outcome: a pending row has exclusion flags 0, which would read as
 * "passed every filter".
 */
internal fun MlSampleRow.isPending(): Boolean = sample.resolvedAtMs == null

/**
 * True for an imported row (`RECONSTRUCTED_BDD`) with a timestamp at or after [firstNativeMs], the
 * first native row of the host in the window. From that moment the phone records the ticks live, so
 * an imported row there would count a tick twice. Null [firstNativeMs] (no native row): every
 * imported row is kept.
 */
internal fun MlSampleRow.isImportedTwin(firstNativeMs: Long?): Boolean =
    firstNativeMs != null && sample.provenance == MlSample.Provenance.RECONSTRUCTED_BDD && sample.timestamp >= firstNativeMs

/**
 * The timestamp of the first native row of [hostId] in [rows] (sorted by timestamp), or null. A
 * pending native row counts: from that tick on the phone records live, and the row is completed
 * later. So the start of the native period does not move when the row is completed.
 */
internal fun firstNativeMs(rows: List<MlSampleRegimeRow>, hostId: String): Long? =
    rows.firstOrNull { it.hostId == hostId && it.provenance == MlSample.Provenance.NATIVE }?.timestamp

/** A growing list of doubles in one primitive array (no boxing). */
private class LabelList {

    var values = DoubleArray(1_024)
        private set
    var size = 0
        private set

    fun add(value: Double) {
        if (size == values.size) values = values.copyOf(values.size * 2)
        values[size++] = value
    }
}

/** The labelled rows of one page, as row bytes without the header ([CorpusEncoder.encodeRows]). */
internal class PagePart(val labelledRows: Int, val bytes: ByteArray)

/**
 * The encoded pages of one corpus, not joined yet.
 *
 * @property rowsInTable rows of every host in the window (journal `rows_in_table`)
 */
internal class CorpusPages(val labelledRows: Int, val rowsInTable: Int, val parts: List<ByteArray>)

/**
 * Reads the samples of [hostId] in [fromMs]..[toMs] page by page, without holding the whole window
 * in memory, and gives each page to [encodePage]. The part that is the same for every head mode.
 *
 * 1. The regime timeline needs the rows of every host, but only five small columns of them
 *    ([MlSampleStore.loadRegimeRows]). Only the regime ids of the rows of [hostId] are kept
 *    ([HostRegimeIds], about 12 bytes per row); the small rows are dropped before step 2.
 *    The same small rows give the time of the first native row of [hostId] ([firstNativeMs]).
 * 2. The full samples of [hostId] only are read [pageRows] at a time
 *    ([MlSampleStore.loadHostSamples]). [encodePage] maps, filters and encodes each page to bytes
 *    ([CorpusEncoder.encodeRows]); its objects are dropped before the next page. It also gets the
 *    time of the first native row, null when there is none.
 * 3. The caller joins the parts with the header ([CorpusEncoder.assemble]). Pages come in
 *    (timestamp, row id) order, so the buffer is byte for byte the one of a corpus built at once.
 *
 * Expected peak for 130 000 rows of a 1-minute CGM (90 days): step 1 about 20 to 40 MB for a short
 * moment (the small rows, their regime inputs and the timeline), then about 2 MB of regime ids, one
 * page of about 5 MB, and the encoded rows (152 bytes each for the VALUE schema, about 20 MB at
 * most). The last step holds the parts and the joined buffer together, about 40 MB. Before this, the
 * whole window of every host was held as full objects several times over: several hundred MB.
 *
 * A row written between step 1 and step 2 has no regime id: it is left out, and the next run
 * takes it.
 *
 * @throws IllegalStateException when the store gives the samples out of order (the corpus would not
 *   be sorted, and the paging could loop)
 */
internal suspend fun readCorpusPages(
    samples: MlSampleStore,
    regimeEvents: MlRegimeEventSource,
    hostId: String,
    fromMs: Long,
    toMs: Long,
    pageRows: Int,
    encodePage: (page: List<MlSampleRow>, regimes: HostRegimeIds, firstNativeMs: Long?) -> PagePart,
): CorpusPages {
    require(pageRows > 0) { "pageRows must be positive" }
    val timeline = readTimeline(samples, regimeEvents, hostId, fromMs, toMs)
    val parts = ArrayList<ByteArray>()
    var labelled = 0
    var after: MlSampleRow? = null
    while (true) {
        val page = samples.loadHostSamples(hostId, fromMs, toMs, after, pageRows)
        checkOrder(page, after)
        if (page.isEmpty()) break
        val part = encodePage(page, timeline.regimes, timeline.firstNativeMs)
        labelled += part.labelledRows
        parts += part.bytes
        if (page.size < pageRows) break
        after = page.last()
    }
    return CorpusPages(labelledRows = labelled, rowsInTable = timeline.rowsInTable, parts = parts)
}

/**
 * The regime ids of the host, the rows of every host in the window (journal `rows_in_table`), and
 * the time of the first native row of the host ([firstNativeMs]).
 */
private class Timeline(val regimes: HostRegimeIds, val rowsInTable: Int, val firstNativeMs: Long?)

/** Step 1, in its own function so the small rows are no longer referenced once it returns. */
private suspend fun readTimeline(samples: MlSampleStore, regimeEvents: MlRegimeEventSource, hostId: String, fromMs: Long, toMs: Long): Timeline {
    val rows = samples.loadRegimeRows(fromMs, toMs)
    val events = regimeEvents.load(fromMs, toMs)
    return Timeline(regimes = hostRegimeIds(rows, events, hostId), rowsInTable = rows.size, firstNativeMs = firstNativeMs(rows, hostId))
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
