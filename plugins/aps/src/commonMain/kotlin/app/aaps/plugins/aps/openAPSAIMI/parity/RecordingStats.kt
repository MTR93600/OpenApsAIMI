package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull

/**
 * A [TddCalculator] that passes every call to [delegate] and writes the reads of the AIMI tick
 * into [log].
 *
 * It never changes a result and never throws because of recording, see [recordRead].
 *
 * Recorded are the four functions that the AIMI package calls: `calculate(days, allowMissingDays)`,
 * `calculateToday`, `calculateDaily(startHours, endHours)` and `averageTDD`. The other functions
 * go straight to [delegate] and are not recorded.
 *
 * `averageTDD` reads no database, it only sums its argument. It is recorded all the same, with the
 * argument written as JSON text, so a replay can give the same answer without the real calculator.
 */
class RecordingTddCalculator(
    private val delegate: TddCalculator,
    private val log: AimiReadLog,
) : TddCalculator by delegate {

    override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? =
        log.recordRead<LongSparseArray<TDD>?>(
            seam = AIMI_SEAM_TDD_CALCULATOR,
            method = "calculate",
            arguments = { listOf(days.toString(), allowMissingDays.toString()) },
            encode = { tddArrayOrNull(it) },
        ) { delegate.calculate(days, allowMissingDays) }

    override suspend fun calculateToday(): TDD? =
        log.recordRead<TDD?>(
            seam = AIMI_SEAM_TDD_CALCULATOR,
            method = "calculateToday",
            arguments = { emptyList() },
            encode = { tddOrNull(it) },
        ) { delegate.calculateToday() }

    override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? =
        log.recordRead<TDD?>(
            seam = AIMI_SEAM_TDD_CALCULATOR,
            method = "calculateDaily",
            arguments = { listOf(startHours.toString(), endHours.toString()) },
            encode = { tddOrNull(it) },
        ) { delegate.calculateDaily(startHours, endHours) }

    /**
     * Recorded because the tick reads it: `delivered_since_last_tick` asks the treatment history what
     * the pump really took since the previous tick. A read the tick makes and the capture does not
     * hold cannot be replayed, and the G1 gate fails with "unrecorded reads of the tick".
     */
    override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? =
        log.recordRead<TDD?>(
            seam = AIMI_SEAM_TDD_CALCULATOR,
            method = "calculateInterval",
            arguments = { listOf(startTime.toString(), endTime.toString(), allowMissingData.toString()) },
            encode = { tddOrNull(it) },
        ) { delegate.calculateInterval(startTime, endTime, allowMissingData) }

    override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? =
        log.recordRead<AverageTDD?>(
            seam = AIMI_SEAM_TDD_CALCULATOR,
            method = "averageTDD",
            arguments = { listOf(tddArrayOrNull(tdds).toString()) },
            encode = { average -> if (average == null) JsonNull else replayJsonElement(AimiAverageTddDto.serializer(), average.toReplayDto()) },
        ) { delegate.averageTDD(tdds) }

    private fun tddOrNull(tdd: TDD?): JsonElement =
        if (tdd == null) JsonNull else replayJsonElement(AimiTotalDailyDoseDto.serializer(), tdd.toReplayDto())

    private fun tddArrayOrNull(tdds: LongSparseArray<TDD>?): JsonElement =
        if (tdds == null) JsonNull else replayJsonElement(ListSerializer(AimiTddEntryDto.serializer()), tdds.toTddEntryDtos())
}

/**
 * A [TirCalculator] that passes every call to [delegate] and writes the reads of the AIMI tick
 * into [log].
 *
 * It never changes a result and never throws because of recording, see [recordRead].
 *
 * All four functions of the interface are recorded, because the AIMI package calls all four:
 * `calculate`, `calculateHour`, `calculateDaily` and `averageTIR`. For `averageTIR` see the note
 * about `averageTDD` in [RecordingTddCalculator].
 */
class RecordingTirCalculator(
    private val delegate: TirCalculator,
    private val log: AimiReadLog,
) : TirCalculator by delegate {

    override suspend fun calculate(days: Long, lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        log.recordRead<LongSparseArray<TIR>>(
            seam = AIMI_SEAM_TIR_CALCULATOR,
            method = "calculate",
            arguments = { listOf(days.toString(), lowMgdl.toString(), highMgdl.toString()) },
            encode = { tirArray(it) },
        ) { delegate.calculate(days, lowMgdl, highMgdl) }

    override fun averageTIR(tirs: LongSparseArray<TIR>): TIR =
        log.recordRead<TIR>(
            seam = AIMI_SEAM_TIR_CALCULATOR,
            method = "averageTIR",
            arguments = { listOf(tirArray(tirs).toString()) },
            encode = { replayJsonElement(AimiTirDto.serializer(), it.toReplayDto()) },
        ) { delegate.averageTIR(tirs) }

    override fun calculateHour(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        log.recordRead<LongSparseArray<TIR>>(
            seam = AIMI_SEAM_TIR_CALCULATOR,
            method = "calculateHour",
            arguments = { listOf(lowMgdl.toString(), highMgdl.toString()) },
            encode = { tirArray(it) },
        ) { delegate.calculateHour(lowMgdl, highMgdl) }

    override fun calculateDaily(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> =
        log.recordRead<LongSparseArray<TIR>>(
            seam = AIMI_SEAM_TIR_CALCULATOR,
            method = "calculateDaily",
            arguments = { listOf(lowMgdl.toString(), highMgdl.toString()) },
            encode = { tirArray(it) },
        ) { delegate.calculateDaily(lowMgdl, highMgdl) }

    private fun tirArray(tirs: LongSparseArray<TIR>): JsonElement =
        replayJsonElement(ListSerializer(AimiTirEntryDto.serializer()), tirs.toTirEntryDtos())
}
