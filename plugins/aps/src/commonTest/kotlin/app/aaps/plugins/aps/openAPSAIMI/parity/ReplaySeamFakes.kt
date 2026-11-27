package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.BasalData
import app.aaps.core.data.format.NumberFormat
import app.aaps.core.data.iob.CobInfo
import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.GV
import app.aaps.core.interfaces.aps.AutosensData
import app.aaps.core.interfaces.aps.AutosensDataStore
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.concurrent.AapsLock
import app.aaps.core.interfaces.iob.IobCobCalculator
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.profile.EffectiveProfile
import app.aaps.core.interfaces.profile.Profile
import app.aaps.core.interfaces.pump.PumpInsulin
import app.aaps.core.interfaces.resources.TextResolver
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.DecimalFormatter
import app.aaps.core.interfaces.utils.TimeDiff

/*
 * Small fakes of the big interfaces behind the replay seams, for the common tests. Each one
 * answers the one thing the recorder looks at. Every other call throws, so a test fails loudly
 * when the code under test starts to use more.
 */

private fun notInFake(): Nothing = error("this call is not part of the fake")

/** A glucose store that only has a bucketed table. It counts how often the table is asked for. */
internal class TableOnlyStore(var table: MutableList<InMemoryGlucoseValue>?) : AutosensDataStore {

    var tableReads = 0

    override fun getBucketedDataTableCopy(): MutableList<InMemoryGlucoseValue>? {
        tableReads++
        return table
    }

    override val dataLock: AapsLock = AapsLock()
    override var bgReadings: List<GV>
        get() = notInFake()
        set(_) = notInFake()
    override var autosensDataTable: LongSparseArray<AutosensData>
        get() = notInFake()
        set(_) = notInFake()
    override var bucketedData: MutableList<InMemoryGlucoseValue>?
        get() = notInFake()
        set(_) = notInFake()
    override var lastUsed5minCalculation: Boolean?
        get() = notInFake()
        set(_) = notInFake()

    override fun lastBg(): InMemoryGlucoseValue? = notInFake()
    override fun actualBg(): InMemoryGlucoseValue? = notInFake()
    override fun lastDataTime(dateUtil: DateUtil): String = notInFake()
    override fun clone(): AutosensDataStore = notInFake()
    override fun getBgReadingsDataTableCopy(): List<GV> = notInFake()
    override fun getLastAutosensData(reason: String, aapsLogger: AAPSLogger, dateUtil: DateUtil): AutosensData? = notInFake()
    override fun getAutosensDataAtTime(fromTime: Long): AutosensData? = notInFake()
    override fun createBucketedData(aapsLogger: AAPSLogger, dateUtil: DateUtil): Unit = notInFake()
    override fun slowAbsorptionPercentage(timeInMinutes: Int): Double = notInFake()
    override fun holdsSameData(gv: GV): Boolean = notInFake()
    override fun newHistoryData(time: Long, aapsLogger: AAPSLogger, dateUtil: DateUtil): Unit = notInFake()
    override fun pruneOlderThan(time: Long, aapsLogger: AAPSLogger, dateUtil: DateUtil): Unit = notInFake()
    override fun roundUpTime(time: Long): Long = notInFake()
    override fun reset(): Unit = notInFake()
}

/** An IOB calculator that only has a glucose store. */
internal class StoreOnlyIobCobCalculator(override var ads: AutosensDataStore) : IobCobCalculator {

    override suspend fun apsResultsStored(oldest: Long): Unit = notInFake()
    override suspend fun getMealDataWithWaitingForCalculationFinish(): MealData = notInFake()
    override suspend fun getLastAutosensDataWithWaitForCalculationFinish(reason: String): AutosensData? = notInFake()
    override suspend fun calculateFromTreatmentsAndTemps(toTime: Long, profile: EffectiveProfile): IobTotal = notInFake()
    override suspend fun calculateDetectionStart(from: Long, limitDataToOldestAvailable: Boolean): Long = notInFake()
    override suspend fun getBasalData(profile: Profile, fromTime: Long): BasalData = notInFake()
    override suspend fun calculateIobArrayInDia(profile: EffectiveProfile): Array<IobTotal> = notInFake()
    override suspend fun calculateIobArrayForSMB(lastAutosensResult: AutosensResult, exerciseMode: Boolean, halfBasalExerciseTarget: Int, isTempTarget: Boolean): Array<IobTotal> =
        notInFake()

    override fun iobArrayToString(array: Array<IobTotal>): String = notInFake()
    override fun clearCache(): Unit = notInFake()
    override fun bgDataReloaded(): Unit = notInFake()
    override suspend fun getCobInfo(reason: String): CobInfo = notInFake()
    override suspend fun calculateIobFromBolus(): IobTotal = notInFake()
    override suspend fun calculateAbsoluteIobFromBaseBasals(toTime: Long): IobTotal = notInFake()
    override suspend fun calculateIobToTimeFromTempBasalsIncludingConvertedExtended(toTime: Long): IobTotal = notInFake()
    override suspend fun calculateIobFromTempBasalsIncludingConvertedExtended(): IobTotal = notInFake()
}

/**
 * A clock that gives [nextNow] and then adds one millisecond, so two reads never give the same
 * value. [dateString] is answered too, to show that a call other than [now] is passed on.
 */
internal class SteppingDateUtil(var nextNow: Long) : DateUtil {

    var nowReads = 0

    override fun now(): Long {
        nowReads++
        return nextNow++
    }

    override fun dateString(mills: Long): String = "date of $mills"

    override fun fromISODateString(isoDateString: String): Long = notInFake()
    override fun toISOString(date: Long): String = notInFake()
    override fun toISOAsUTC(timestamp: Long): String = notInFake()
    override fun toISONoZone(timestamp: Long): String = notInFake()
    override fun secondsOfTheDayToMillisecondsOfHoursAndMinutes(seconds: Int): Long = notInFake()
    override fun secondsOfTheDayToMilliseconds(seconds: Int): Long = notInFake()
    override fun toSeconds(hhColonMm: String): Int = notInFake()
    override fun dateStringRelative(mills: Long, rh: TextResolver): String = notInFake()
    override fun dateStringShort(mills: Long): String = notInFake()
    override fun timeString(): String = notInFake()
    override fun timeString(mills: Long): String = notInFake()
    override fun secondString(): String = notInFake()
    override fun secondString(mills: Long): String = notInFake()
    override fun minuteString(): String = notInFake()
    override fun minuteString(mills: Long): String = notInFake()
    override fun hourStringFromSeconds(seconds: Int): String = notInFake()
    override fun hourString(): String = notInFake()
    override fun hourString(mills: Long): String = notInFake()
    override fun amPm(): String = notInFake()
    override fun amPm(mills: Long): String = notInFake()
    override fun dayNameString(format: String): String = notInFake()
    override fun dayNameString(mills: Long, format: String): String = notInFake()
    override fun dayString(mills: Long): String = notInFake()
    override fun monthString(format: String): String = notInFake()
    override fun monthString(mills: Long, format: String): String = notInFake()
    override fun weekString(): String = notInFake()
    override fun weekString(mills: Long): String = notInFake()
    override fun timeStringWithSeconds(mills: Long): String = notInFake()
    override fun dateAndTimeRangeString(start: Long, end: Long): String = notInFake()
    override fun timeRangeString(start: Long, end: Long): String = notInFake()
    override fun dateAndTimeString(mills: Long): String = notInFake()
    override fun dateAndTimeStringNullable(mills: Long?): String? = notInFake()
    override fun dateAndTimeAndSecondsString(mills: Long): String = notInFake()
    override fun minAgo(rh: TextResolver, time: Long?): String = notInFake()
    override fun minOrSecAgo(rh: TextResolver, time: Long?): String = notInFake()
    override fun minOrSec(rh: TextResolver, durationMs: Long): String = notInFake()
    override fun minAgoShort(time: Long?): String = notInFake()
    override fun minAgoLong(rh: TextResolver, time: Long?): String = notInFake()
    override fun hourAgo(time: Long, rh: TextResolver): String = notInFake()
    override fun dayAgo(time: Long, rh: TextResolver, round: Boolean): String = notInFake()
    override fun beginOfDay(mills: Long): Long = notInFake()
    override fun timeStringFromSeconds(seconds: Int): String = notInFake()
    override fun timeFrameString(timeInMillis: Long, rh: TextResolver, withParentheses: Boolean): String = notInFake()
    override fun sinceString(timestamp: Long, rh: TextResolver): String = notInFake()
    override fun untilString(timestamp: Long, rh: TextResolver, withParentheses: Boolean): String = notInFake()
    override fun timeRemainingString(timeInMillis: Long, rh: TextResolver): String = notInFake()
    override fun nowWithoutMilliseconds(): Long = notInFake()
    override fun isOlderThan(date: Long, minutes: Long): Boolean = notInFake()
    override fun getTimeZoneOffsetMs(): Long = notInFake()
    override fun getTimeZoneOffsetMsWithDST(): Long = notInFake()
    override fun getTimeZoneOffsetMinutes(timestamp: Long): Int = notInFake()
    override fun isSameDay(timestamp1: Long, timestamp2: Long): Boolean = notInFake()
    override fun isAfterNoon(): Boolean = notInFake()
    override fun isSameDayGroup(timestamp1: Long, timestamp2: Long): Boolean = notInFake()
    override fun computeDiff(date1: Long, date2: Long): TimeDiff = notInFake()
    override fun qs(x: Double, numDigits: Int): String = notInFake()
    override fun formatHHMM(timeAsSeconds: Int): String = notInFake()
    override fun timeZoneByOffset(offsetInMilliseconds: Long): String = notInFake()
    override fun timeStampToUtcDateMillis(timestamp: Long): Long = notInFake()
    override fun getTimestampWithCurrentTimeOfDay(timestamp: Long): Long = notInFake()
    override fun mergeUtcDateToTimestamp(timestamp: Long, dateUtcMillis: Long): Long = notInFake()
    override fun mergeHourMinuteToTimestamp(timestamp: Long, hour: Int, minute: Int, randomSecond: Boolean): Long = notInFake()
}

/** A number formatter that writes the number as it is. The glucose calculator needs one for its log lines. */
internal object PlainDecimalFormatter : DecimalFormatter {

    override fun to0Decimal(value: Double): String = value.toString()
    override fun to0Decimal(value: Double, unit: String): String = value.toString()
    override fun to1Decimal(value: Double): String = value.toString()
    override fun to1Decimal(value: Double, unit: String): String = value.toString()
    override fun to2Decimal(value: Double): String = value.toString()
    override fun to2Decimal(value: Double, unit: String): String = value.toString()
    override fun to3Decimal(value: Double): String = value.toString()
    override fun to3Decimal(value: Double, unit: String): String = value.toString()
    override fun toPumpSupportedBolus(value: Double, bolusStep: Double): String = value.toString()
    override fun toPumpSupportedBolusWithUnits(value: Double, bolusStep: Double): String = value.toString()
    override fun toPumpSupportedBolusWithUnits(value: PumpInsulin, bolusStep: Double): String = value.cU.toString()
    override fun pumpSupportedBolusFormat(bolusStep: Double): NumberFormat = NumberFormat()
}
