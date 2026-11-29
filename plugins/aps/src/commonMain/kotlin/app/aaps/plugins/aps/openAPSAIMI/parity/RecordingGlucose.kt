package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.iob.IobCobCalculator
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonNull

/**
 * An [IobCobCalculator] that passes every call to [delegate] and writes into [log] each bucketed
 * glucose table the AIMI tick reads through it.
 *
 * Only `ads.getBucketedDataTableCopy()` is recorded. The tick does not read the table any more: the
 * rows are its `glucose` argument (`AimiGlucoseInput`), which the caller copies before the tick, so
 * a capture of today holds no such read. The decorator stays so that a table read that someone adds
 * to the tick later is recorded and seen. While no tick is recorded, [ads] is the store of
 * [delegate] itself, with no wrapper around it.
 *
 * It never changes a result and never throws because of recording, see [recordRead].
 */
class RecordingIobCobCalculator(
    private val delegate: IobCobCalculator,
    private val log: AimiReadLog,
) : IobCobCalculator by delegate {

    override var ads: AutosensDataStore
        get() {
            val store = delegate.ads
            return if (log.isOpen) RecordingAutosensDataStore(store, log) else store
        }
        set(value) {
            delegate.ads = value
        }
}

/** The store [RecordingIobCobCalculator] hands out while a tick is recorded. */
private class RecordingAutosensDataStore(
    private val delegate: AutosensDataStore,
    private val log: AimiReadLog,
) : AutosensDataStore by delegate {

    override fun getBucketedDataTableCopy(): MutableList<InMemoryGlucoseValue>? =
        log.recordRead<MutableList<InMemoryGlucoseValue>?>(
            seam = AIMI_SEAM_GLUCOSE_TABLE,
            method = "getBucketedDataTableCopy",
            arguments = { emptyList() },
            encode = { table ->
                if (table == null) JsonNull else replayJsonElement(ListSerializer(AimiBucketedGlucoseDto.serializer()), table.map { it.toReplayDto() })
            },
        ) { delegate.getBucketedDataTableCopy() }
}
