package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.UE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.db.PersistenceLayer.TransactionResult
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * A [PersistenceLayer] that passes every call to [delegate] and writes the reads of the AIMI tick
 * into [log].
 *
 * It never changes a result and never throws because of recording, see [recordRead]. When no tick
 * is open in [log] it only passes the call on.
 *
 * Recorded are the reads that the AIMI package calls and that return bolus, carbs, glucose,
 * temporary basal, therapy event, heart rate, steps or user entry data, or a plain number. Every
 * other read goes straight to [delegate] through Kotlin delegation and is not recorded. That
 * includes the reads of loop results and temporary targets, which the plugin and the advisor make
 * outside `determine_basal`.
 *
 * Four writes are recorded as effects, see [recordEffect]: `deleteLastEventMatchingKeyword`,
 * `invalidateTherapyEventsWithNote`, `insertOrUpdateTherapyEvent` and `insertOrUpdateStepsCount`.
 * These are the writes the AIMI package makes outside its screens. The effect is added before the
 * write is passed on, so a write that throws is in the list too. Every other write is passed on
 * and not recorded.
 *
 * Two overloads of one function are recorded under the same name. The number of arguments tells
 * them apart.
 */
class RecordingPersistenceLayer(
    private val delegate: PersistenceLayer,
    private val log: AimiReadLog,
) : PersistenceLayer by delegate {

    override suspend fun getNewestBolus(): BS? =
        log.recordRead<BS?>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getNewestBolus",
            arguments = { emptyList() },
            encode = { bolusOrNull(it) },
        ) { delegate.getNewestBolus() }

    override suspend fun getNewestBolusOfType(type: BS.Type): BS? =
        log.recordRead<BS?>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getNewestBolusOfType",
            arguments = { listOf(type.name) },
            encode = { bolusOrNull(it) },
        ) { delegate.getNewestBolusOfType(type) }

    override suspend fun getBolusesFromTime(startTime: Long, ascending: Boolean): List<BS> =
        log.recordRead<List<BS>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getBolusesFromTime",
            arguments = { listOf(startTime.toString(), ascending.toString()) },
            encode = { boluses(it) },
        ) { delegate.getBolusesFromTime(startTime, ascending) }

    override suspend fun getBolusesFromTimeToTime(startTime: Long, endTime: Long, ascending: Boolean): List<BS> =
        log.recordRead<List<BS>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getBolusesFromTimeToTime",
            arguments = { listOf(startTime.toString(), endTime.toString(), ascending.toString()) },
            encode = { boluses(it) },
        ) { delegate.getBolusesFromTimeToTime(startTime, endTime, ascending) }

    override suspend fun getCarbsFromTimeToTimeExpanded(startTime: Long, endTime: Long, ascending: Boolean): List<CA> =
        log.recordRead<List<CA>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getCarbsFromTimeToTimeExpanded",
            arguments = { listOf(startTime.toString(), endTime.toString(), ascending.toString()) },
            encode = { carbs -> replayJsonElement(ListSerializer(AimiCarbsDto.serializer()), carbs.map { it.toReplayDto() }) },
        ) { delegate.getCarbsFromTimeToTimeExpanded(startTime, endTime, ascending) }

    override suspend fun getBgReadingsDataFromTimeToTime(start: Long, end: Long, ascending: Boolean): List<GV> =
        log.recordRead<List<GV>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getBgReadingsDataFromTimeToTime",
            arguments = { listOf(start.toString(), end.toString(), ascending.toString()) },
            encode = { glucoseValues(it) },
        ) { delegate.getBgReadingsDataFromTimeToTime(start, end, ascending) }

    override suspend fun getBgReadingsDataFromTime(timestamp: Long, ascending: Boolean): List<GV> =
        log.recordRead<List<GV>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getBgReadingsDataFromTime",
            arguments = { listOf(timestamp.toString(), ascending.toString()) },
            encode = { glucoseValues(it) },
        ) { delegate.getBgReadingsDataFromTime(timestamp, ascending) }

    override suspend fun getTemporaryBasalsStartingFromTime(startTime: Long, ascending: Boolean): List<TB> =
        log.recordRead<List<TB>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getTemporaryBasalsStartingFromTime",
            arguments = { listOf(startTime.toString(), ascending.toString()) },
            encode = { basals -> replayJsonElement(ListSerializer(AimiTemporaryBasalDto.serializer()), basals.map { it.toReplayDto() }) },
        ) { delegate.getTemporaryBasalsStartingFromTime(startTime, ascending) }

    override suspend fun getTherapyEventDataFromTime(timestamp: Long, ascending: Boolean): List<TE> =
        log.recordRead<List<TE>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getTherapyEventDataFromTime",
            arguments = { listOf(timestamp.toString(), ascending.toString()) },
            encode = { therapyEvents(it) },
        ) { delegate.getTherapyEventDataFromTime(timestamp, ascending) }

    override suspend fun getTherapyEventDataFromTime(timestamp: Long, type: TE.Type, ascending: Boolean): List<TE> =
        log.recordRead<List<TE>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getTherapyEventDataFromTime",
            arguments = { listOf(timestamp.toString(), type.name, ascending.toString()) },
            encode = { therapyEvents(it) },
        ) { delegate.getTherapyEventDataFromTime(timestamp, type, ascending) }

    override suspend fun getHeartRatesFromTimeToTime(startTime: Long, endTime: Long): List<HR> =
        log.recordRead<List<HR>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getHeartRatesFromTimeToTime",
            arguments = { listOf(startTime.toString(), endTime.toString()) },
            encode = { rates -> replayJsonElement(ListSerializer(AimiHeartRateDto.serializer()), rates.map { it.toReplayDto() }) },
        ) { delegate.getHeartRatesFromTimeToTime(startTime, endTime) }

    override suspend fun getUserEntryDataFromTime(timestamp: Long): List<UE> =
        log.recordRead<List<UE>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getUserEntryDataFromTime",
            arguments = { listOf(timestamp.toString()) },
            encode = { entries -> replayJsonElement(ListSerializer(AimiUserEntryDto.serializer()), entries.map { it.toReplayDto() }) },
        ) { delegate.getUserEntryDataFromTime(timestamp) }

    override suspend fun getStepsCountFromTimeToTime(startTime: Long, endTime: Long): List<SC> =
        log.recordRead<List<SC>>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getStepsCountFromTimeToTime",
            arguments = { listOf(startTime.toString(), endTime.toString()) },
            encode = { counts -> replayJsonElement(ListSerializer(AimiStepsCountDto.serializer()), counts.map { it.toReplayDto() }) },
        ) { delegate.getStepsCountFromTimeToTime(startTime, endTime) }

    override suspend fun getLastStepsCountFromTimeToTime(startTime: Long, endTime: Long): SC? =
        log.recordRead<SC?>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getLastStepsCountFromTimeToTime",
            arguments = { listOf(startTime.toString(), endTime.toString()) },
            encode = { count -> if (count == null) JsonNull else replayJsonElement(AimiStepsCountDto.serializer(), count.toReplayDto()) },
        ) { delegate.getLastStepsCountFromTimeToTime(startTime, endTime) }

    override suspend fun getMostRecentCarbByDate(): Long? =
        log.recordRead<Long?>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getMostRecentCarbByDate",
            arguments = { emptyList() },
            encode = { replayJsonElement(Long.serializer().nullable, it) },
        ) { delegate.getMostRecentCarbByDate() }

    override suspend fun getMostRecentCarbAmount(): Double? =
        log.recordRead<Double?>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getMostRecentCarbAmount",
            arguments = { emptyList() },
            encode = { replayJsonElement(Double.serializer().nullable, it) },
        ) { delegate.getMostRecentCarbAmount() }

    override suspend fun getFutureCob(): Double =
        log.recordRead<Double>(
            seam = AIMI_SEAM_PERSISTENCE_LAYER,
            method = "getFutureCob",
            arguments = { emptyList() },
            encode = { replayJsonElement(Double.serializer(), it) },
        ) { delegate.getFutureCob() }

    override suspend fun deleteLastEventMatchingKeyword(noteKeyword: String) {
        log.recordEffect(AIMI_SEAM_PERSISTENCE_LAYER, "deleteLastEventMatchingKeyword") { listOf(noteKeyword) }
        delegate.deleteLastEventMatchingKeyword(noteKeyword)
    }

    override suspend fun invalidateTherapyEventsWithNote(note: String, action: Action, source: Sources): TransactionResult<TE> {
        log.recordEffect(AIMI_SEAM_PERSISTENCE_LAYER, "invalidateTherapyEventsWithNote") { listOf(note, action.name, source.name) }
        return delegate.invalidateTherapyEventsWithNote(note, action, source)
    }

    /** The event is recorded as the JSON text of its [AimiTherapyEventDto], so without `ids` and `enteredBy`. */
    override suspend fun insertOrUpdateTherapyEvent(therapyEvent: TE): TransactionResult<TE> {
        log.recordEffect(AIMI_SEAM_PERSISTENCE_LAYER, "insertOrUpdateTherapyEvent") {
            listOf(aimiReplayJson.encodeToString(AimiTherapyEventDto.serializer(), therapyEvent.toReplayDto()))
        }
        return delegate.insertOrUpdateTherapyEvent(therapyEvent)
    }

    /** The record is recorded as the JSON text of its [AimiStepsCountDto], so without `ids`. */
    override suspend fun insertOrUpdateStepsCount(stepsCount: SC): TransactionResult<SC> {
        log.recordEffect(AIMI_SEAM_PERSISTENCE_LAYER, "insertOrUpdateStepsCount") {
            listOf(aimiReplayJson.encodeToString(AimiStepsCountDto.serializer(), stepsCount.toReplayDto()))
        }
        return delegate.insertOrUpdateStepsCount(stepsCount)
    }

    private fun bolusOrNull(bolus: BS?): JsonElement =
        if (bolus == null) JsonNull else replayJsonElement(AimiBolusDto.serializer(), bolus.toReplayDto())

    private fun boluses(boluses: List<BS>): JsonElement =
        replayJsonElement(ListSerializer(AimiBolusDto.serializer()), boluses.map { it.toReplayDto() })

    private fun glucoseValues(values: List<GV>): JsonElement =
        replayJsonElement(ListSerializer(AimiGlucoseValueDto.serializer()), values.map { it.toReplayDto() })

    private fun therapyEvents(events: List<TE>): JsonElement =
        replayJsonElement(ListSerializer(AimiTherapyEventDto.serializer()), events.map { it.toReplayDto() })
}
