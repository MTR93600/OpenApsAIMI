package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.UE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.stats.TIR
import app.aaps.plugins.aps.openAPSAIMI.AimiBgFeatures
import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNote
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import app.aaps.plugins.aps.openAPSAIMI.physio.HealthContextSnapshot
import app.aaps.plugins.aps.openAPSAIMI.physio.HrvMetric
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioContextMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioDecisionTraceMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioFeaturesMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.PhysioStateMTR
import app.aaps.plugins.aps.openAPSAIMI.physio.thermal.ThermalBeliefDigest
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import app.aaps.plugins.aps.openAPSAIMI.trajectory.PhaseSpaceState
import kotlinx.serialization.Serializable

/*
 * Transfer objects for the database and statistics values that one AIMI tick reads.
 *
 * The real types (BS, TB, CA, ...) are not `@Serializable`, so a tick capture cannot store them
 * as they are. Each type here is a plain copy of the fields, with a mapper in both directions:
 * `toReplayDto()` from the real type and `toModel()` back to it.
 *
 * Rules that hold for every type in this file:
 *
 * - The `ids` field of the real type is left out. It holds the Nightscout id, the pump serial and
 *   the pump record id, which identify a person or a device. `toModel()` gives back an empty `IDs()`.
 *   The AIMI code does not read `ids`.
 * - A `Double` is copied as it is, so the bits stay the same. In JSON a NaN is written as `NaN`,
 *   so only the standard NaN comes back, not a NaN with other payload bits.
 * - DTO -> model -> DTO gives an equal DTO. Model -> DTO -> model gives an equal model only when
 *   the left-out fields were empty.
 * - `toModel()` runs the checks of the real type. `TB` needs `duration > 0`, and `CA` has limits
 *   on duration and amount. A DTO made from a real record always passes them.
 *
 * Free text is kept where the dose path reads it: the notes of a bolus, of carbs, of a therapy
 * event and of a user entry. The AIMI code looks for key words in these notes, so a replay needs
 * them. A capture is health data and must be handled like the database it comes from.
 */

/** Copy of [ICfg]. `insulinNickname` is left out: only the insulin editor uses it. */
@Serializable
data class AimiInsulinConfigDto(
    val insulinLabel: String,
    val insulinEndTime: Long,
    val insulinPeakTime: Long,
    val concentration: Double,
)

fun ICfg.toReplayDto(): AimiInsulinConfigDto = AimiInsulinConfigDto(
    insulinLabel = insulinLabel,
    insulinEndTime = insulinEndTime,
    insulinPeakTime = insulinPeakTime,
    concentration = concentration,
)

fun AimiInsulinConfigDto.toModel(): ICfg = ICfg(
    insulinLabel = insulinLabel,
    insulinEndTime = insulinEndTime,
    insulinPeakTime = insulinPeakTime,
    concentration = concentration,
)

/** Copy of [BS] (bolus). `ids` and `iCfgFromNightscout` are left out. */
@Serializable
data class AimiBolusDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val amount: Double,
    val type: BS.Type,
    val notes: String?,
    val isBasalInsulin: Boolean,
    val iCfg: AimiInsulinConfigDto,
)

fun BS.toReplayDto(): AimiBolusDto = AimiBolusDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    amount = amount,
    type = type,
    notes = notes,
    isBasalInsulin = isBasalInsulin,
    iCfg = iCfg.toReplayDto(),
)

fun AimiBolusDto.toModel(): BS = BS(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    amount = amount,
    type = type,
    notes = notes,
    isBasalInsulin = isBasalInsulin,
    iCfg = iCfg.toModel(),
)

/** Copy of [TB] (temporary basal). `ids` is left out. [duration] is in milliseconds. */
@Serializable
data class AimiTemporaryBasalDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val type: TB.Type,
    val isAbsolute: Boolean,
    val rate: Double,
    val duration: Long,
)

fun TB.toReplayDto(): AimiTemporaryBasalDto = AimiTemporaryBasalDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    type = type,
    isAbsolute = isAbsolute,
    rate = rate,
    duration = duration,
)

fun AimiTemporaryBasalDto.toModel(): TB = TB(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    type = type,
    isAbsolute = isAbsolute,
    rate = rate,
    duration = duration,
)

/** Copy of [CA] (carbs). `ids` is left out. [duration] is in milliseconds. */
@Serializable
data class AimiCarbsDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val duration: Long,
    val amount: Double,
    val notes: String?,
)

fun CA.toReplayDto(): AimiCarbsDto = AimiCarbsDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    duration = duration,
    amount = amount,
    notes = notes,
)

fun AimiCarbsDto.toModel(): CA = CA(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    duration = duration,
    amount = amount,
    notes = notes,
)

/**
 * Copy of [TE] (therapy event). `ids` is left out.
 *
 * `enteredBy` is left out too: it can hold the name of a person, and the AIMI code does not read
 * it. `toModel()` gives back `null` for it.
 */
@Serializable
data class AimiTherapyEventDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val duration: Long,
    val type: TE.Type,
    val note: String?,
    val glucose: Double?,
    val glucoseType: TE.MeterType?,
    val glucoseUnit: GlucoseUnit,
    val location: TE.Location?,
    val arrow: TE.Arrow?,
)

fun TE.toReplayDto(): AimiTherapyEventDto = AimiTherapyEventDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    duration = duration,
    type = type,
    note = note,
    glucose = glucose,
    glucoseType = glucoseType,
    glucoseUnit = glucoseUnit,
    location = location,
    arrow = arrow,
)

fun AimiTherapyEventDto.toModel(): TE = TE(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    duration = duration,
    type = type,
    note = note,
    glucose = glucose,
    glucoseType = glucoseType,
    glucoseUnit = glucoseUnit,
    location = location,
    arrow = arrow,
)

/**
 * Copy of [AimiTherapyNote]: one therapy event as the tick reads it. It has no `ids` and no
 * `enteredBy`, because the tick does not get them. The note text is kept: the dose path looks for
 * key words in it.
 */
@Serializable
data class AimiTherapyNoteDto(
    val timestamp: Long,
    val duration: Long,
    val type: TE.Type,
    val note: String?,
)

/** Copy of [AimiTherapyNotes]: the `therapyNotes` argument of `determine_basal`. */
@Serializable
data class AimiTherapyNotesDto(
    val events: List<AimiTherapyNoteDto>,
    val readAtMs: Long,
    val readFailed: Boolean,
)

fun AimiTherapyNotes.toReplayDto(): AimiTherapyNotesDto = AimiTherapyNotesDto(
    events = events.map { AimiTherapyNoteDto(timestamp = it.timestamp, duration = it.duration, type = it.type, note = it.note) },
    readAtMs = readAtMs,
    readFailed = readFailed,
)

fun AimiTherapyNotesDto.toModel(): AimiTherapyNotes = AimiTherapyNotes(
    events = events.map { AimiTherapyNote(timestamp = it.timestamp, duration = it.duration, type = it.type, note = it.note) },
    readAtMs = readAtMs,
    readFailed = readFailed,
)

/**
 * Copy of [UE] (user entry).
 *
 * `values` is left out: the AIMI code reads only the time and the note of a user entry.
 * `toModel()` gives back an empty list for it.
 */
@Serializable
data class AimiUserEntryDto(
    val id: Long,
    val timestamp: Long,
    val utcOffset: Long,
    val action: Action,
    val source: Sources,
    val note: String,
)

fun UE.toReplayDto(): AimiUserEntryDto = AimiUserEntryDto(
    id = id,
    timestamp = timestamp,
    utcOffset = utcOffset,
    action = action,
    source = source,
    note = note,
)

fun AimiUserEntryDto.toModel(): UE = UE(
    id = id,
    timestamp = timestamp,
    utcOffset = utcOffset,
    action = action,
    source = source,
    note = note,
    values = emptyList(),
)

/**
 * Copy of [HR] (heart rate). `ids` is left out.
 *
 * [device] is kept: the AIMI code uses it to choose between watch, phone and health store
 * samples. It is the name of the source, not a serial number.
 */
@Serializable
data class AimiHeartRateDto(
    val id: Long,
    val duration: Long,
    val timestamp: Long,
    val beatsPerMinute: Double,
    val device: String,
    val utcOffset: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
)

fun HR.toReplayDto(): AimiHeartRateDto = AimiHeartRateDto(
    id = id,
    duration = duration,
    timestamp = timestamp,
    beatsPerMinute = beatsPerMinute,
    device = device,
    utcOffset = utcOffset,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
)

fun AimiHeartRateDto.toModel(): HR = HR(
    id = id,
    duration = duration,
    timestamp = timestamp,
    beatsPerMinute = beatsPerMinute,
    device = device,
    utcOffset = utcOffset,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
)

/**
 * Copy of [SC] (steps count). `ids` is left out.
 *
 * [device] is kept for the same reason as in [AimiHeartRateDto].
 */
@Serializable
data class AimiStepsCountDto(
    val id: Long,
    val duration: Long,
    val timestamp: Long,
    val steps5min: Int,
    val steps10min: Int,
    val steps15min: Int,
    val steps30min: Int,
    val steps60min: Int,
    val steps180min: Int,
    val device: String,
    val utcOffset: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
)

fun SC.toReplayDto(): AimiStepsCountDto = AimiStepsCountDto(
    id = id,
    duration = duration,
    timestamp = timestamp,
    steps5min = steps5min,
    steps10min = steps10min,
    steps15min = steps15min,
    steps30min = steps30min,
    steps60min = steps60min,
    steps180min = steps180min,
    device = device,
    utcOffset = utcOffset,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
)

fun AimiStepsCountDto.toModel(): SC = SC(
    id = id,
    duration = duration,
    timestamp = timestamp,
    steps5min = steps5min,
    steps10min = steps10min,
    steps15min = steps15min,
    steps30min = steps30min,
    steps60min = steps60min,
    steps180min = steps180min,
    device = device,
    utcOffset = utcOffset,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
)

/** Copy of [GV] (glucose value). `ids` is left out. */
@Serializable
data class AimiGlucoseValueDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val raw: Double?,
    val value: Double,
    val trendArrow: TrendArrow,
    val noise: Double?,
    val sourceSensor: SourceSensor,
)

fun GV.toReplayDto(): AimiGlucoseValueDto = AimiGlucoseValueDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    raw = raw,
    value = value,
    trendArrow = trendArrow,
    noise = noise,
    sourceSensor = sourceSensor,
)

fun AimiGlucoseValueDto.toModel(): GV = GV(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    raw = raw,
    value = value,
    trendArrow = trendArrow,
    noise = noise,
    sourceSensor = sourceSensor,
)

/** Copy of [TDD] (total daily dose). `ids` is left out. */
@Serializable
data class AimiTotalDailyDoseDto(
    val id: Long,
    val version: Int,
    val dateCreated: Long,
    val isValid: Boolean,
    val referenceId: Long?,
    val timestamp: Long,
    val utcOffset: Long,
    val basalAmount: Double,
    val bolusAmount: Double,
    val totalAmount: Double,
    val carbs: Double,
    val carbInsulin: Double,
)

fun TDD.toReplayDto(): AimiTotalDailyDoseDto = AimiTotalDailyDoseDto(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    basalAmount = basalAmount,
    bolusAmount = bolusAmount,
    totalAmount = totalAmount,
    carbs = carbs,
    carbInsulin = carbInsulin,
)

fun AimiTotalDailyDoseDto.toModel(): TDD = TDD(
    id = id,
    version = version,
    dateCreated = dateCreated,
    isValid = isValid,
    referenceId = referenceId,
    timestamp = timestamp,
    utcOffset = utcOffset,
    basalAmount = basalAmount,
    bolusAmount = bolusAmount,
    totalAmount = totalAmount,
    carbs = carbs,
    carbInsulin = carbInsulin,
)

/** Copy of [AverageTDD]. */
@Serializable
data class AimiAverageTddDto(
    val data: AimiTotalDailyDoseDto,
    val allDaysHaveCarbs: Boolean,
)

fun AverageTDD.toReplayDto(): AimiAverageTddDto = AimiAverageTddDto(
    data = data.toReplayDto(),
    allDaysHaveCarbs = allDaysHaveCarbs,
)

fun AimiAverageTddDto.toModel(): AverageTDD = AverageTDD(
    data = data.toModel(),
    allDaysHaveCarbs = allDaysHaveCarbs,
)

/** One entry of a `LongSparseArray<TDD>`: the array key and its value. */
@Serializable
data class AimiTddEntryDto(
    val key: Long,
    val value: AimiTotalDailyDoseDto,
)

/** The entries of the array in key order, which is the order of the array itself. */
fun LongSparseArray<TDD>.toTddEntryDtos(): List<AimiTddEntryDto> =
    (0 until size()).map { index -> AimiTddEntryDto(key = keyAt(index), value = valueAt(index).toReplayDto()) }

fun List<AimiTddEntryDto>.toTddSparseArray(): LongSparseArray<TDD> {
    val result = LongSparseArray<TDD>()
    forEach { entry -> result.put(entry.key, entry.value.toModel()) }
    return result
}

/** Copy of the data of a [TIR] (time in range): the two limits and the five counters. */
@Serializable
data class AimiTirDto(
    val date: Long,
    val lowThreshold: Double,
    val highThreshold: Double,
    val below: Int,
    val inRange: Int,
    val above: Int,
    val error: Int,
    val count: Int,
)

fun TIR.toReplayDto(): AimiTirDto = AimiTirDto(
    date = date,
    lowThreshold = lowThreshold,
    highThreshold = highThreshold,
    below = below,
    inRange = inRange,
    above = above,
    error = error,
    count = count,
)

fun AimiTirDto.toModel(): TIR {
    val result = AimiReplayTir(date = date, lowThreshold = lowThreshold, highThreshold = highThreshold)
    result.below = below
    result.inRange = inRange
    result.above = above
    result.error = error
    result.count = count
    return result
}

/**
 * A [TIR] rebuilt from a capture.
 *
 * [TIR] is an interface and its real class, `TirImpl`, lives in the `:implementation` module,
 * which this module does not depend on. So the replay needs its own class. The three percent
 * functions use the same formulas as `TirImpl`, in the same order of operations, so they give
 * the same bits. If `TirImpl` changes, this class must change with it.
 */
class AimiReplayTir(
    override val date: Long,
    override val lowThreshold: Double,
    override val highThreshold: Double,
) : TIR {

    override var below = 0
    override var inRange = 0
    override var above = 0
    override var error = 0
    override var count = 0

    override fun error() {
        error++
    }

    override fun below() {
        below++
        count++
    }

    override fun inRange() {
        inRange++
        count++
    }

    override fun above() {
        above++
        count++
    }

    override fun belowPct(): Double = if (count > 0) below.toDouble() / count * 100.0 else 0.0
    override fun inRangePct(): Double = if (count > 0) 100 - belowPct() - abovePct() else 0.0
    override fun abovePct(): Double = if (count > 0) above.toDouble() / count * 100.0 else 0.0
}

/** One entry of a `LongSparseArray<TIR>`: the array key and its value. */
@Serializable
data class AimiTirEntryDto(
    val key: Long,
    val value: AimiTirDto,
)

/** The entries of the array in key order, which is the order of the array itself. */
fun LongSparseArray<TIR>.toTirEntryDtos(): List<AimiTirEntryDto> =
    (0 until size()).map { index -> AimiTirEntryDto(key = keyAt(index), value = valueAt(index).toReplayDto()) }

fun List<AimiTirEntryDto>.toTirSparseArray(): LongSparseArray<TIR> {
    val result = LongSparseArray<TIR>()
    forEach { entry -> result.put(entry.key, entry.value.toModel()) }
    return result
}

/** Copy of the TIR snapshot the tick takes from its `tirWarmupCache`. All fields are kept. */
@Serializable
data class AimiTirWarmupDto(
    val tir1DayAbove: Double,
    val tir1DayInRange: Double,
    val tir1DayReadings: Int,
    val currentTirLow: Double,
    val currentTirRange: Double,
    val currentTirAbove: Double,
    val lastHourTirLow: Double,
    val lastHourTirAbove: Double?,
    val lastHourTirLow100: Double,
    val lastHourTirAbove170: Double,
    val lastHourTirAbove120: Double,
    /** No longer in the tick (removed with the pregnancy rework). Kept so older captures still read; written as null. */
    val tirBasal3InRange: Double?,
    val tirBasal3Below: Double?,
    /** Same as [tirBasal3InRange]: kept for older captures, written as null. */
    val tirBasal3Above: Double?,
    val tirBasalHourAbove: Double?,
)

internal fun DetermineBasalaimiSMB2.TirWarmupSnapshot.toReplayDto(): AimiTirWarmupDto = AimiTirWarmupDto(
    tir1DayAbove = tir1DayAbove,
    tir1DayInRange = tir1DayInRange,
    tir1DayReadings = tir1DayReadings,
    currentTirLow = currentTirLow,
    currentTirRange = currentTirRange,
    currentTirAbove = currentTirAbove,
    lastHourTirLow = lastHourTirLow,
    lastHourTirAbove = lastHourTirAbove,
    lastHourTirLow100 = lastHourTirLow100,
    lastHourTirAbove170 = lastHourTirAbove170,
    lastHourTirAbove120 = lastHourTirAbove120,
    tirBasal3InRange = null,
    tirBasal3Below = tirBasal3Below,
    tirBasal3Above = null,
    tirBasalHourAbove = tirBasalHourAbove,
)

internal fun AimiTirWarmupDto.toModel(): DetermineBasalaimiSMB2.TirWarmupSnapshot = DetermineBasalaimiSMB2.TirWarmupSnapshot(
    tir1DayAbove = tir1DayAbove,
    tir1DayInRange = tir1DayInRange,
    tir1DayReadings = tir1DayReadings,
    currentTirLow = currentTirLow,
    currentTirRange = currentTirRange,
    currentTirAbove = currentTirAbove,
    lastHourTirLow = lastHourTirLow,
    lastHourTirAbove = lastHourTirAbove,
    lastHourTirLow100 = lastHourTirLow100,
    lastHourTirAbove170 = lastHourTirAbove170,
    lastHourTirAbove120 = lastHourTirAbove120,
    tirBasal3Below = tirBasal3Below,
    tirBasalHourAbove = tirBasalHourAbove,
)

/**
 * Copy of the carbs snapshot the tick takes from its `carbContextCache`. The notes are user
 * entries, so they are kept as [AimiUserEntryDto] and hold free text.
 */
@Serializable
data class AimiCarbContextDto(
    val lastCarbTimestamp: Long,
    val lastCarbAgeMin: Int,
    val futureCarbs: Float,
    val effectiveCob: Float,
    val recentNotes: List<AimiUserEntryDto>,
)

internal fun DetermineBasalaimiSMB2.CarbContextSnapshot.toReplayDto(): AimiCarbContextDto = AimiCarbContextDto(
    lastCarbTimestamp = lastCarbTimestamp,
    lastCarbAgeMin = lastCarbAgeMin,
    futureCarbs = futureCarbs,
    effectiveCob = effectiveCob,
    recentNotes = recentNotes.map { it.toReplayDto() },
)

internal fun AimiCarbContextDto.toModel(): DetermineBasalaimiSMB2.CarbContextSnapshot = DetermineBasalaimiSMB2.CarbContextSnapshot(
    lastCarbTimestamp = lastCarbTimestamp,
    lastCarbAgeMin = lastCarbAgeMin,
    futureCarbs = futureCarbs,
    effectiveCob = effectiveCob,
    recentNotes = recentNotes.map { it.toModel() },
)

/** Copy of [PhaseSpaceState], one point of the trajectory history. All fields are kept. */
@Serializable
data class AimiPhaseSpaceStateDto(
    val timestamp: Long,
    val bg: Double,
    val bgDelta: Double,
    val bgAccel: Double,
    val insulinActivity: Double,
    val iob: Double,
    val pkpdStage: ActivityStage,
    val timeSinceLastBolus: Int,
    val cob: Double,
    val tissueDelay: Double,
)

fun PhaseSpaceState.toReplayDto(): AimiPhaseSpaceStateDto = AimiPhaseSpaceStateDto(
    timestamp = timestamp,
    bg = bg,
    bgDelta = bgDelta,
    bgAccel = bgAccel,
    insulinActivity = insulinActivity,
    iob = iob,
    pkpdStage = pkpdStage,
    timeSinceLastBolus = timeSinceLastBolus,
    cob = cob,
    tissueDelay = tissueDelay,
)

fun AimiPhaseSpaceStateDto.toModel(): PhaseSpaceState = PhaseSpaceState(
    timestamp = timestamp,
    bg = bg,
    bgDelta = bgDelta,
    bgAccel = bgAccel,
    insulinActivity = insulinActivity,
    iob = iob,
    pkpdStage = pkpdStage,
    timeSinceLastBolus = timeSinceLastBolus,
    cob = cob,
    tissueDelay = tissueDelay,
)


/**
 * Copy of [InMemoryGlucoseValue], one row of the bucketed glucose table of the IOB calculator.
 * All fields are kept. The real type has no `ids`.
 */
@Serializable
data class AimiBucketedGlucoseDto(
    val timestamp: Long,
    val value: Double,
    val trendArrow: TrendArrow,
    val smoothed: Double?,
    val calibrated: Double?,
    val filledGap: Boolean,
    val sourceSensor: SourceSensor,
)

fun InMemoryGlucoseValue.toReplayDto(): AimiBucketedGlucoseDto = AimiBucketedGlucoseDto(
    timestamp = timestamp,
    value = value,
    trendArrow = trendArrow,
    smoothed = smoothed,
    calibrated = calibrated,
    filledGap = filledGap,
    sourceSensor = sourceSensor,
)

fun AimiBucketedGlucoseDto.toModel(): InMemoryGlucoseValue = InMemoryGlucoseValue(
    timestamp = timestamp,
    value = value,
    trendArrow = trendArrow,
    smoothed = smoothed,
    calibrated = calibrated,
    filledGap = filledGap,
    sourceSensor = sourceSensor,
)

/** Copy of [AimiGlucoseInput]: the `glucose` argument of `determine_basal`. */
@Serializable
data class AimiGlucoseInputDto(
    val rows: List<AimiBucketedGlucoseDto>,
    val failure: String?,
)

fun AimiGlucoseInput.toReplayDto(): AimiGlucoseInputDto = AimiGlucoseInputDto(
    rows = rows.map { it.toReplayDto() },
    failure = failure,
)

fun AimiGlucoseInputDto.toModel(): AimiGlucoseInput = AimiGlucoseInput(
    rows = rows.map { it.toModel() },
    failure = failure,
)

/**
 * Copy of [AimiBgFeatures], the extra glucose features of the glucose calculator. All fields are kept.
 *
 * No capture of today holds it: the tick works the features out from its glucose rows
 * ([AimiGlucoseInputDto]). It is kept as the shape of the `getAimiFeatures` reads of an old capture
 * file (seam [AIMI_SEAM_GLUCOSE_CALCULATOR]).
 */
@Serializable
data class AimiBgFeaturesDto(
    val accel: Double,
    val delta5Prev: Double,
    val delta5Next: Double,
    val corrR2: Double,
    val parabolaMinutes: Double,
    val a0: Double,
    val a1: Double,
    val a2: Double,
    val stable5pctMinutes: Double,
    val stable5pctAverage: Double,
    val combinedDelta: Double,
    val isNightGrowthCandidate: Boolean,
)

fun AimiBgFeatures.toReplayDto(): AimiBgFeaturesDto = AimiBgFeaturesDto(
    accel = accel,
    delta5Prev = delta5Prev,
    delta5Next = delta5Next,
    corrR2 = corrR2,
    parabolaMinutes = parabolaMinutes,
    a0 = a0,
    a1 = a1,
    a2 = a2,
    stable5pctMinutes = stable5pctMinutes,
    stable5pctAverage = stable5pctAverage,
    combinedDelta = combinedDelta,
    isNightGrowthCandidate = isNightGrowthCandidate,
)

fun AimiBgFeaturesDto.toModel(): AimiBgFeatures = AimiBgFeatures(
    accel = accel,
    delta5Prev = delta5Prev,
    delta5Next = delta5Next,
    corrR2 = corrR2,
    parabolaMinutes = parabolaMinutes,
    a0 = a0,
    a1 = a1,
    a2 = a2,
    stable5pctMinutes = stable5pctMinutes,
    stable5pctAverage = stable5pctAverage,
    combinedDelta = combinedDelta,
    isNightGrowthCandidate = isNightGrowthCandidate,
)

/**
 * Copy of [GlucoseStatusCalculatorAimi.Result], what `compute` of the glucose calculator gives:
 * the glucose status and the features, each null when the calculator had no data.
 *
 * No capture of today holds it. It is kept as the shape of the `compute` reads of an old capture
 * file (seam [AIMI_SEAM_GLUCOSE_CALCULATOR]).
 */
@Serializable
data class AimiGlucosePackDto(
    val gs: GlucoseStatusAIMI?,
    val features: AimiBgFeaturesDto?,
)

fun GlucoseStatusCalculatorAimi.Result.toReplayDto(): AimiGlucosePackDto = AimiGlucosePackDto(
    gs = gs,
    features = features?.toReplayDto(),
)

fun AimiGlucosePackDto.toModel(): GlucoseStatusCalculatorAimi.Result = GlucoseStatusCalculatorAimi.Result(
    gs = gs,
    features = features?.toModel(),
)

/**
 * Copy of [TimestampedBgSample], one glucose reading with its time.
 *
 * No capture of today holds it. It is kept as the shape of the `getBucketedGlucoseSinceMinutes`
 * reads of an old capture file (seam [AIMI_SEAM_GLUCOSE_CALCULATOR]).
 */
@Serializable
data class AimiTimedGlucoseDto(
    val timestampMs: Long,
    val bgMgdl: Double,
)

fun TimestampedBgSample.toReplayDto(): AimiTimedGlucoseDto = AimiTimedGlucoseDto(timestampMs = timestampMs, bgMgdl = bgMgdl)

fun AimiTimedGlucoseDto.toModel(): TimestampedBgSample = TimestampedBgSample(timestampMs = timestampMs, bgMgdl = bgMgdl)

/*
 * Transfer objects for the physiology input of a tick (`AimiPhysioInput`).
 *
 * The real types have default values that read the clock (`timestamp`). A serializer would run
 * such a default when a field is missing, so the real types are not written as they are. No type
 * here has a default, and each `toModel()` sets every field of the real type, so nothing in this
 * path reads a clock.
 */

/** Copy of [HealthContextSnapshot], every field. */
@Serializable
data class AimiHealthSnapshotDto(
    val stepsLast5m: Int,
    val stepsLast15m: Int,
    val stepsLast60m: Int,
    val activityState: String,
    val hrNow: Int,
    val hrAvg15m: Int,
    val hrMeasuredAtMs: Long,
    val hrvRmssd: Double,
    val hrvMetric: HrvMetric,
    val hrvDepression: Double,
    val hrvBaselineMean: Double,
    val hrvBaselineSd: Double,
    val hrvBaselineSamples: Int,
    val rhrResting: Int,
    val sleepDebtMinutes: Int,
    val sleepEfficiency: Double,
    val hcSleepSessionActive: Boolean,
    val asleepLiveConfidence: Double,
    val asleepLiveSource: String,
    val bpSys: Int,
    val bpDia: Int,
    val thermalBelief: ThermalBeliefDigest,
    val timestamp: Long,
    val confidence: Double,
    val source: String,
    val isValid: Boolean,
)

fun HealthContextSnapshot.toReplayDto(): AimiHealthSnapshotDto = AimiHealthSnapshotDto(
    stepsLast5m = stepsLast5m,
    stepsLast15m = stepsLast15m,
    stepsLast60m = stepsLast60m,
    activityState = activityState,
    hrNow = hrNow,
    hrAvg15m = hrAvg15m,
    hrMeasuredAtMs = hrMeasuredAtMs,
    hrvRmssd = hrvRmssd,
    hrvMetric = hrvMetric,
    hrvDepression = hrvDepression,
    hrvBaselineMean = hrvBaselineMean,
    hrvBaselineSd = hrvBaselineSd,
    hrvBaselineSamples = hrvBaselineSamples,
    rhrResting = rhrResting,
    sleepDebtMinutes = sleepDebtMinutes,
    sleepEfficiency = sleepEfficiency,
    hcSleepSessionActive = hcSleepSessionActive,
    asleepLiveConfidence = asleepLiveConfidence,
    asleepLiveSource = asleepLiveSource,
    bpSys = bpSys,
    bpDia = bpDia,
    thermalBelief = thermalBelief,
    timestamp = timestamp,
    confidence = confidence,
    source = source,
    isValid = isValid,
)

fun AimiHealthSnapshotDto.toModel(): HealthContextSnapshot = HealthContextSnapshot(
    stepsLast5m = stepsLast5m,
    stepsLast15m = stepsLast15m,
    stepsLast60m = stepsLast60m,
    activityState = activityState,
    hrNow = hrNow,
    hrAvg15m = hrAvg15m,
    hrMeasuredAtMs = hrMeasuredAtMs,
    hrvRmssd = hrvRmssd,
    hrvMetric = hrvMetric,
    hrvDepression = hrvDepression,
    hrvBaselineMean = hrvBaselineMean,
    hrvBaselineSd = hrvBaselineSd,
    hrvBaselineSamples = hrvBaselineSamples,
    rhrResting = rhrResting,
    sleepDebtMinutes = sleepDebtMinutes,
    sleepEfficiency = sleepEfficiency,
    hcSleepSessionActive = hcSleepSessionActive,
    asleepLiveConfidence = asleepLiveConfidence,
    asleepLiveSource = asleepLiveSource,
    bpSys = bpSys,
    bpDia = bpDia,
    thermalBelief = thermalBelief,
    timestamp = timestamp,
    confidence = confidence,
    source = source,
    isValid = isValid,
)

/** Copy of [PhysioFeaturesMTR], every field. */
@Serializable
data class AimiPhysioFeaturesDto(
    val sleepDurationHours: Double,
    val sleepEfficiency: Double,
    val sleepFragmentation: Double,
    val sleepQualityScore: Double,
    val deepSleepPercent: Double,
    val hrvMeanRMSSD: Double,
    val hrvTrend: Double,
    val hrvVariability: Double,
    val rhrMorning: Int,
    val rhrDeviation: Double,
    val stepsDailyAverage: Int,
    val stepsTrend: Double,
    val timestamp: Long,
    val dataQuality: Double,
    val hasValidData: Boolean,
)

fun PhysioFeaturesMTR.toReplayDto(): AimiPhysioFeaturesDto = AimiPhysioFeaturesDto(
    sleepDurationHours = sleepDurationHours,
    sleepEfficiency = sleepEfficiency,
    sleepFragmentation = sleepFragmentation,
    sleepQualityScore = sleepQualityScore,
    deepSleepPercent = deepSleepPercent,
    hrvMeanRMSSD = hrvMeanRMSSD,
    hrvTrend = hrvTrend,
    hrvVariability = hrvVariability,
    rhrMorning = rhrMorning,
    rhrDeviation = rhrDeviation,
    stepsDailyAverage = stepsDailyAverage,
    stepsTrend = stepsTrend,
    timestamp = timestamp,
    dataQuality = dataQuality,
    hasValidData = hasValidData,
)

fun AimiPhysioFeaturesDto.toModel(): PhysioFeaturesMTR = PhysioFeaturesMTR(
    sleepDurationHours = sleepDurationHours,
    sleepEfficiency = sleepEfficiency,
    sleepFragmentation = sleepFragmentation,
    sleepQualityScore = sleepQualityScore,
    deepSleepPercent = deepSleepPercent,
    hrvMeanRMSSD = hrvMeanRMSSD,
    hrvTrend = hrvTrend,
    hrvVariability = hrvVariability,
    rhrMorning = rhrMorning,
    rhrDeviation = rhrDeviation,
    stepsDailyAverage = stepsDailyAverage,
    stepsTrend = stepsTrend,
    timestamp = timestamp,
    dataQuality = dataQuality,
    hasValidData = hasValidData,
)

/**
 * Copy of [PhysioContextMTR], every field. The `narrative` text is kept so the copy is complete;
 * the dose path does not read it.
 */
@Serializable
data class AimiPhysioContextDto(
    val state: PhysioStateMTR,
    val confidence: Double,
    val poorSleepDetected: Boolean,
    val hrvDepressed: Boolean,
    val rhrElevated: Boolean,
    val activityReduced: Boolean,
    val sleepDeviationZ: Double,
    val hrvDeviationZ: Double,
    val rhrDeviationZ: Double,
    val recommendReduceBasal: Boolean,
    val recommendReduceSMB: Boolean,
    val recommendIncreaseISF: Boolean,
    val timestamp: Long,
    val validUntil: Long,
    val narrative: String,
    val features: AimiPhysioFeaturesDto?,
)

fun PhysioContextMTR.toReplayDto(): AimiPhysioContextDto = AimiPhysioContextDto(
    state = state,
    confidence = confidence,
    poorSleepDetected = poorSleepDetected,
    hrvDepressed = hrvDepressed,
    rhrElevated = rhrElevated,
    activityReduced = activityReduced,
    sleepDeviationZ = sleepDeviationZ,
    hrvDeviationZ = hrvDeviationZ,
    rhrDeviationZ = rhrDeviationZ,
    recommendReduceBasal = recommendReduceBasal,
    recommendReduceSMB = recommendReduceSMB,
    recommendIncreaseISF = recommendIncreaseISF,
    timestamp = timestamp,
    validUntil = validUntil,
    narrative = narrative,
    features = features?.toReplayDto(),
)

fun AimiPhysioContextDto.toModel(): PhysioContextMTR = PhysioContextMTR(
    state = state,
    confidence = confidence,
    poorSleepDetected = poorSleepDetected,
    hrvDepressed = hrvDepressed,
    rhrElevated = rhrElevated,
    activityReduced = activityReduced,
    sleepDeviationZ = sleepDeviationZ,
    hrvDeviationZ = hrvDeviationZ,
    rhrDeviationZ = rhrDeviationZ,
    recommendReduceBasal = recommendReduceBasal,
    recommendReduceSMB = recommendReduceSMB,
    recommendIncreaseISF = recommendIncreaseISF,
    timestamp = timestamp,
    validUntil = validUntil,
    narrative = narrative,
    features = features?.toModel(),
)

/** Copy of [PhysioDecisionTraceMTR], every field. */
@Serializable
data class AimiPhysioTraceDto(
    val timestamp: Long,
    val physioState: String,
    val physioConfidence: Double,
    val physioDataQuality: Double,
    val sleepQualityScore: Double?,
    val isfFactor: Double,
    val basalFactor: Double,
    val smbFactor: Double,
    val reactivityFactor: Double,
    val inflammationLatentIndex: Double,
    val inflammationConfidence: Double,
    val inflammationTimescale: String,
    val inflammationDrivers: List<String>,
    val shadowOrchestratorEnabled: Boolean,
    val shadowBudgetedIsfFactor: Double,
    val shadowBudgetedBasalFactor: Double,
    val shadowBudgetedSmbFactor: Double,
    val shadowOverlapPenalty: Double,
    val shadowContributions: Map<String, Double>,
    val shadowNotes: List<String>,
    val vetoReason: String?,
    val finalLoopDecisionType: String?,
    val smbActionType: String?,
    val basalActionType: String?,
    val decisionConflictFlags: List<String>,
    val source: String,
)

fun PhysioDecisionTraceMTR.toReplayDto(): AimiPhysioTraceDto = AimiPhysioTraceDto(
    timestamp = timestamp,
    physioState = physioState,
    physioConfidence = physioConfidence,
    physioDataQuality = physioDataQuality,
    sleepQualityScore = sleepQualityScore,
    isfFactor = isfFactor,
    basalFactor = basalFactor,
    smbFactor = smbFactor,
    reactivityFactor = reactivityFactor,
    inflammationLatentIndex = inflammationLatentIndex,
    inflammationConfidence = inflammationConfidence,
    inflammationTimescale = inflammationTimescale,
    inflammationDrivers = inflammationDrivers,
    shadowOrchestratorEnabled = shadowOrchestratorEnabled,
    shadowBudgetedIsfFactor = shadowBudgetedIsfFactor,
    shadowBudgetedBasalFactor = shadowBudgetedBasalFactor,
    shadowBudgetedSmbFactor = shadowBudgetedSmbFactor,
    shadowOverlapPenalty = shadowOverlapPenalty,
    shadowContributions = shadowContributions,
    shadowNotes = shadowNotes,
    vetoReason = vetoReason,
    finalLoopDecisionType = finalLoopDecisionType,
    smbActionType = smbActionType,
    basalActionType = basalActionType,
    decisionConflictFlags = decisionConflictFlags,
    source = source,
)

fun AimiPhysioTraceDto.toModel(): PhysioDecisionTraceMTR = PhysioDecisionTraceMTR(
    timestamp = timestamp,
    physioState = physioState,
    physioConfidence = physioConfidence,
    physioDataQuality = physioDataQuality,
    sleepQualityScore = sleepQualityScore,
    isfFactor = isfFactor,
    basalFactor = basalFactor,
    smbFactor = smbFactor,
    reactivityFactor = reactivityFactor,
    inflammationLatentIndex = inflammationLatentIndex,
    inflammationConfidence = inflammationConfidence,
    inflammationTimescale = inflammationTimescale,
    inflammationDrivers = inflammationDrivers,
    shadowOrchestratorEnabled = shadowOrchestratorEnabled,
    shadowBudgetedIsfFactor = shadowBudgetedIsfFactor,
    shadowBudgetedBasalFactor = shadowBudgetedBasalFactor,
    shadowBudgetedSmbFactor = shadowBudgetedSmbFactor,
    shadowOverlapPenalty = shadowOverlapPenalty,
    shadowContributions = shadowContributions,
    shadowNotes = shadowNotes,
    vetoReason = vetoReason,
    finalLoopDecisionType = finalLoopDecisionType,
    smbActionType = smbActionType,
    basalActionType = basalActionType,
    decisionConflictFlags = decisionConflictFlags,
    source = source,
)

/** Copy of [AimiPhysioInput]: the `physio` argument of `determine_basal`. */
@Serializable
data class AimiPhysioInputDto(
    val snapshot: AimiHealthSnapshotDto,
    val context: AimiPhysioContextDto,
    val stepsToday: Int,
    val heartRateNow: Int,
    val awakeRestingHeartRateBpm: Int?,
    val recentHypoNote: Boolean,
    val detailLog: String,
    val trace: AimiPhysioTraceDto?,
    val failure: String?,
)

fun AimiPhysioInput.toReplayDto(): AimiPhysioInputDto = AimiPhysioInputDto(
    snapshot = snapshot.toReplayDto(),
    context = context.toReplayDto(),
    stepsToday = stepsToday,
    heartRateNow = heartRateNow,
    awakeRestingHeartRateBpm = awakeRestingHeartRateBpm,
    recentHypoNote = recentHypoNote,
    detailLog = detailLog,
    trace = trace?.toReplayDto(),
    failure = failure,
)

fun AimiPhysioInputDto.toModel(): AimiPhysioInput = AimiPhysioInput(
    snapshot = snapshot.toModel(),
    context = context.toModel(),
    stepsToday = stepsToday,
    heartRateNow = heartRateNow,
    awakeRestingHeartRateBpm = awakeRestingHeartRateBpm,
    recentHypoNote = recentHypoNote,
    detailLog = detailLog,
    trace = trace?.toModel(),
    failure = failure,
)
