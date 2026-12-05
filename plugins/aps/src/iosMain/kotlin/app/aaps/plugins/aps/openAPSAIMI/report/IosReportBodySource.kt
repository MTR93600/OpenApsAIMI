package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.physio.IosHealthKitPhysioMath
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.resume
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import platform.Foundation.NSDate
import platform.Foundation.NSDateComponents
import platform.Foundation.NSPredicate
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Foundation.timeIntervalSince1970
import platform.HealthKit.HKCategorySample
import platform.HealthKit.HKCategoryTypeIdentifierSleepAnalysis
import platform.HealthKit.HKHealthStore
import platform.HealthKit.HKMetricPrefixMilli
import platform.HealthKit.HKObjectQueryNoLimit
import platform.HealthKit.HKObjectType
import platform.HealthKit.HKQuantity
import platform.HealthKit.HKQuantitySample
import platform.HealthKit.HKQuantityType
import platform.HealthKit.HKQuantityTypeIdentifierHeartRate
import platform.HealthKit.HKQuantityTypeIdentifierHeartRateVariabilitySDNN
import platform.HealthKit.HKQuantityTypeIdentifierRestingHeartRate
import platform.HealthKit.HKQuantityTypeIdentifierStepCount
import platform.HealthKit.HKQuery
import platform.HealthKit.HKQueryOptionNone
import platform.HealthKit.HKSample
import platform.HealthKit.HKSampleQuery
import platform.HealthKit.HKSampleType
import platform.HealthKit.HKStatistics
import platform.HealthKit.HKStatisticsCollectionQuery
import platform.HealthKit.HKStatisticsOptionCumulativeSum
import platform.HealthKit.HKStatisticsOptionDiscreteAverage
import platform.HealthKit.HKUnit
import platform.HealthKit.countUnit
import platform.HealthKit.minuteUnit
import platform.HealthKit.predicateForSamplesWithStartDate
import platform.HealthKit.secondUnitWithMetricPrefix
import platform.HealthKit.unitDividedByUnit

/**
 * The iOS half of [ReportBodySource]: everything from HealthKit, except the declared contexts, which come from the
 * database notes as on Android.
 *
 * The database is not enough on iOS: it holds no step row, and only one heart rate row every 4 hours (written for
 * the loop by `IosHeartRateSync`, which this class leaves alone). HealthKit keeps the whole history, so it is read
 * here directly.
 *
 * Types read, all already in the one read sheet of the app (`iosHealthKitReadTypes`): step count, heart rate, resting
 * heart rate, heart rate variability SDNN and sleep analysis. **This class never shows the sheet.** It reads with the
 * answer the person already gave; HealthKit gives a refused or never asked type back as empty, and the value is then
 * unknown.
 *
 * It has its own `HKHealthStore` and its own queries. The physio reader of the loop and its caches are not touched.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class IosReportBodySource(
    persistenceLayer: PersistenceLayer,
    private val aapsLogger: AAPSLogger
) : ReportBodySource {

    private val contextReader = ReportContextReader(persistenceLayer)

    /** Built on first use: touching HealthKit while the graph is built, outside a running app, throws. */
    private val store: HKHealthStore? by lazy {
        runCatching { if (HKHealthStore.isHealthDataAvailable()) HKHealthStore() else null }.getOrNull()
    }

    override suspend fun day(date: LocalDate, zone: TimeZone): ReportBodyDay = withContext(aapsIoDispatcher) {
        val bounds = DayAggregator.dayBounds(date, zone)
        val slots = ReportBodyMath.hourSlots(date, zone)
        val healthStore = store
        val failures = ReportBodyReadFailures()
        val steps = healthStore?.let { hourly(it, HKQuantityTypeIdentifierStepCount, bounds, HKStatisticsOptionCumulativeSum, HKUnit.countUnit(), failures) { s -> s.sumQuantity() } }
            ?.let { ReportBodyMath.sumPerHour(slots, it) }
            ?: slots.map { null }
        val heartRate = healthStore?.let { hourly(it, HKQuantityTypeIdentifierHeartRate, bounds, HKStatisticsOptionDiscreteAverage, bpmUnit(), failures) { s -> s.averageQuantity() } }
            ?.let { ReportBodyMath.meanPerHour(slots, it) }
            ?: slots.map { null }
        ReportBodyDay(
            date = date,
            hours = ReportBodyMath.hoursOf(slots, steps, heartRate),
            night = healthStore?.let { night(it, date, zone, failures) },
            vitals = healthStore?.let { vitals(it, bounds, failures) } ?: ReportDailyVitals.UNKNOWN,
            contexts = contextReader.contexts(bounds),
            readFailed = failures.any
        )
    }

    private suspend fun night(healthStore: HKHealthStore, date: LocalDate, zone: TimeZone, failures: ReportBodyReadFailures): ReportNight? {
        val identifier = HKCategoryTypeIdentifierSleepAnalysis ?: return null
        val sleepType = HKObjectType.categoryTypeForIdentifier(identifier) ?: return null
        val window = ReportBodyMath.sleepWindow(date, zone)
        // No strict start: a sleep that started before the window and ends in it is wanted. The maths cuts it.
        val samples = readSamples(healthStore, sleepType, window.startMs, window.endMs, failures) ?: return null
        val segments = samples.filterIsInstance<HKCategorySample>().map { sample ->
            IosHealthKitPhysioMath.SleepSegment(sample.startDate.toEpochMs(), sample.endDate.toEpochMs(), sample.value)
        }
        return ReportBodyMath.nightFrom(iosAsleepSpans(segments), date, zone)
    }

    private suspend fun vitals(healthStore: HKHealthStore, bounds: DayBounds, failures: ReportBodyReadFailures): ReportDailyVitals {
        val resting = quantityType(HKQuantityTypeIdentifierRestingHeartRate)
            ?.let { readSamples(healthStore, it, bounds.startMs, bounds.endMs, failures) }
            ?.let { samples -> ReportBodyMath.restingHeartRateOf(samples.filterIsInstance<HKQuantitySample>().map { it.quantity.doubleValueForUnit(bpmUnit()) }) }
        // HealthKit keeps SDNN in seconds; the report carries milliseconds, as the physio reader does.
        val millisecond = HKUnit.secondUnitWithMetricPrefix(HKMetricPrefixMilli)
        val hrv = quantityType(HKQuantityTypeIdentifierHeartRateVariabilitySDNN)
            ?.let { readSamples(healthStore, it, bounds.startMs, bounds.endMs, failures) }
            ?.let { samples -> ReportBodyMath.hrvOf(samples.filterIsInstance<HKQuantitySample>().map { it.quantity.doubleValueForUnit(millisecond) }) }
        return ReportDailyVitals(restingHeartRate = resting, hrvMs = hrv, hrvMetric = if (hrv != null) ReportHrvMetric.SDNN else null)
    }

    /**
     * One statistic per hour of the day, as points at the start of each hour. An hour HealthKit holds no sample for
     * gives no point, so it stays unknown. HealthKit merges the iPhone and the Watch itself, so a step is counted once.
     * Null when the read fails.
     */
    @OptIn(ExperimentalForeignApi::class)
    private suspend fun hourly(
        healthStore: HKHealthStore,
        identifier: String?,
        bounds: DayBounds,
        option: ULong,
        unit: HKUnit,
        failures: ReportBodyReadFailures,
        pick: (HKStatistics) -> HKQuantity?
    ): List<ReportPoint>? {
        val type = quantityType(identifier) ?: return null
        return awaitQuery(healthStore, type.identifier, failures) { continuation ->
            val query = HKStatisticsCollectionQuery(
                quantityType = type,
                quantitySamplePredicate = predicate(bounds.startMs, bounds.endMs),
                options = option,
                anchorDate = dateOf(bounds.startMs),
                intervalComponents = NSDateComponents().apply { hour = 1 }
            )
            query.initialResultsHandler = { _, results, error ->
                if (error != null || results == null) {
                    aapsLogger.warn(LTag.APS, "[$TAG] ${type.identifier} hours failed: ${error?.localizedDescription ?: "no result"}")
                    failures.add()
                    continuation.resume(null)
                } else {
                    val points = mutableListOf<ReportPoint>()
                    results.enumerateStatisticsFromDate(dateOf(bounds.startMs), dateOf(bounds.endMs)) { statistics, _ ->
                        val value = statistics?.let(pick)?.doubleValueForUnit(unit)
                        if (statistics != null && value != null) points += ReportPoint(statistics.startDate.toEpochMs(), value)
                    }
                    continuation.resume(points)
                }
            }
            query
        }
    }

    private suspend fun readSamples(healthStore: HKHealthStore, sampleType: HKSampleType, startMs: Long, endMs: Long, failures: ReportBodyReadFailures): List<HKSample>? =
        awaitQuery(healthStore, sampleType.identifier, failures) { continuation ->
            HKSampleQuery(sampleType, predicate(startMs, endMs), HKObjectQueryNoLimit, null) { _, raw, error ->
                if (error != null) {
                    aapsLogger.warn(LTag.APS, "[$TAG] ${sampleType.identifier} read failed: ${error.localizedDescription}")
                    failures.add()
                    continuation.resume(null)
                } else {
                    continuation.resume(raw.orEmpty().filterIsInstance<HKSample>())
                }
            }
        }

    /**
     * Runs one query with a timeout, so a query that never calls back cannot hold the report. Null on failure; a timeout
     * or an exception is noted in [failures] (a query error is noted by its callback), so the day is read again later.
     */
    private suspend fun <T> awaitQuery(healthStore: HKHealthStore, label: String, failures: ReportBodyReadFailures, build: (CancellableContinuation<T?>) -> HKQuery): T? = try {
        withTimeout(API_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val query = build(continuation)
                continuation.invokeOnCancellation { runCatching { healthStore.stopQuery(query) } }
                healthStore.executeQuery(query)
            }
        }
    } catch (_: TimeoutCancellationException) {
        aapsLogger.warn(LTag.APS, "[$TAG] $label query timed out")
        failures.add()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        aapsLogger.warn(LTag.APS, "[$TAG] $label query failed: ${e.message}")
        failures.add()
        null
    }

    private fun quantityType(identifier: String?): HKQuantityType? = identifier?.let { HKObjectType.quantityTypeForIdentifier(it) }

    private fun bpmUnit(): HKUnit = HKUnit.countUnit().unitDividedByUnit(HKUnit.minuteUnit())

    private fun dateOf(ms: Long): NSDate = NSDate.dateWithTimeIntervalSince1970(ms / 1000.0)

    private fun NSDate.toEpochMs(): Long = (timeIntervalSince1970 * 1000.0).toLong()

    /** Samples that overlap the window, not only those that start in it. */
    private fun predicate(startMs: Long, endMs: Long): NSPredicate =
        HKQuery.predicateForSamplesWithStartDate(dateOf(startMs), dateOf(endMs), HKQueryOptionNone)

    private companion object {

        const val TAG = "ReportBody"
        const val API_TIMEOUT_MS = 10_000L
    }
}

/**
 * The asleep parts of HealthKit sleep samples: unspecified asleep, core, deep and REM. In bed and awake are not
 * sleep. Unlike the physio reader of the loop, there is no fall back to "in bed": the report says minutes asleep, and
 * time in bed is not that, so a night with only "in bed" samples (an iPhone with no Watch) is unknown.
 */
internal fun iosAsleepSpans(segments: List<IosHealthKitPhysioMath.SleepSegment>): List<SleepNights.Span> =
    segments
        .filter { it.categoryValue in IOS_ASLEEP_VALUES }
        .map { SleepNights.Span(it.startMs, it.endMs) }

private val IOS_ASLEEP_VALUES = setOf(
    IosHealthKitPhysioMath.SLEEP_ASLEEP_UNSPECIFIED,
    IosHealthKitPhysioMath.SLEEP_ASLEEP_CORE,
    IosHealthKitPhysioMath.SLEEP_ASLEEP_DEEP,
    IosHealthKitPhysioMath.SLEEP_ASLEEP_REM
)
