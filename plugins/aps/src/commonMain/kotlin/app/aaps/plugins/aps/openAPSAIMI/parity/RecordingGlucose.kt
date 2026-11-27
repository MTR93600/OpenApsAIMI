package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.plugins.aps.openAPSAIMI.AimiBgFeatures
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull

/**
 * An [IobCobCalculator] that passes every call to [delegate] and writes into [log] each bucketed
 * glucose table the AIMI tick reads through it.
 *
 * Only `ads.getBucketedDataTableCopy()` is recorded: it is the only thing the dose engine asks its
 * IOB calculator for. While no tick is recorded, [ads] is the store of [delegate] itself, with no
 * wrapper around it.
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

/**
 * Calls the glucose calculator of the dose engine and writes into [log] what the AIMI tick gets
 * from it.
 *
 * [GlucoseStatusCalculatorAimi] is a final class with its own private IOB calculator, so it cannot
 * be wrapped like an interface. The engine calls its calculator through this class instead, once
 * the replay recorder was used for the first time.
 *
 * The result of each call is recorded, not the glucose table behind it: the calculator keeps its
 * own state between calls (a cache of the last result, and the filtered acceleration of the curve
 * fit), so the table alone does not give the same result again.
 *
 * It never changes a result and never throws because of recording, see [recordRead].
 *
 * @param calculator gives the calculator of the engine. Asked on every call, because the engine can get another one.
 */
internal class RecordingGlucoseCalculator(
    private val calculator: () -> GlucoseStatusCalculatorAimi,
    private val log: AimiReadLog,
) {

    fun compute(allowOldData: Boolean): GlucoseStatusCalculatorAimi.Result =
        log.recordRead<GlucoseStatusCalculatorAimi.Result>(
            seam = AIMI_SEAM_GLUCOSE_CALCULATOR,
            method = "compute",
            arguments = { listOf(allowOldData.toString()) },
            encode = { replayJsonElement(AimiGlucosePackDto.serializer(), it.toReplayDto()) },
        ) { calculator().compute(allowOldData) }

    fun getAimiFeatures(allowOldData: Boolean): AimiBgFeatures? =
        log.recordRead<AimiBgFeatures?>(
            seam = AIMI_SEAM_GLUCOSE_CALCULATOR,
            method = "getAimiFeatures",
            arguments = { listOf(allowOldData.toString()) },
            encode = { features -> if (features == null) JsonNull else replayJsonElement(AimiBgFeaturesDto.serializer(), features.toReplayDto()) },
        ) { calculator().getAimiFeatures(allowOldData) }

    fun getRecentGlucose(): List<Float> =
        log.recordRead<List<Float>>(
            seam = AIMI_SEAM_GLUCOSE_CALCULATOR,
            method = "getRecentGlucose",
            arguments = { emptyList() },
            encode = { replayJsonElement(ListSerializer(Float.serializer()), it) },
        ) { calculator().getRecentGlucose() }

    fun getBucketedGlucoseSinceMinutes(lookbackMinutes: Int): List<TimestampedBgSample> =
        log.recordRead<List<TimestampedBgSample>>(
            seam = AIMI_SEAM_GLUCOSE_CALCULATOR,
            method = "getBucketedGlucoseSinceMinutes",
            arguments = { listOf(lookbackMinutes.toString()) },
            encode = { samples -> replayJsonElement(ListSerializer(AimiTimedGlucoseDto.serializer()), samples.map { it.toReplayDto() }) },
        ) { calculator().getBucketedGlucoseSinceMinutes(lookbackMinutes) }
}
