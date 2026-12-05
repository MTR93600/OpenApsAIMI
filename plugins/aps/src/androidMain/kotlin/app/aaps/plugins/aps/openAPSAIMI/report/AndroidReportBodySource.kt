package app.aaps.plugins.aps.openAPSAIMI.report

import android.content.Context
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.HeartRateVariabilityRmssdRecord
import androidx.health.connect.client.records.Record
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import java.time.Instant
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/**
 * The Android half of [ReportBodySource].
 *
 * - Steps and heart rate per hour come from the database (`StepsCount`, `HeartRate`), which the phone fills about
 *   every 5 minutes.
 * - Sleep, resting heart rate and HRV (RMSSD) come from Health Connect, read here with its own client. The physio
 *   reader of the loop and its caches are not touched.
 * - The declared contexts come from the database notes.
 *
 * Health Connect is read only with the permissions the person already gave to AIMI; nothing is asked here. Without a
 * permission, or for days older than Health Connect lets an app read (30 days before the permission was given, unless
 * the person also gave the history permission), the value is unknown.
 */
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class AndroidReportBodySource @Inject constructor(
    private val context: Context,
    private val persistenceLayer: PersistenceLayer,
    private val aapsLogger: AAPSLogger
) : ReportBodySource {

    private val contextReader = ReportContextReader(persistenceLayer)

    private val healthConnect: HealthConnectClient? by lazy {
        try {
            if (HealthConnectClient.getSdkStatus(context) == HealthConnectClient.SDK_AVAILABLE) HealthConnectClient.getOrCreate(context) else null
        } catch (e: Exception) {
            aapsLogger.warn(LTag.APS, "[$TAG] Health Connect not available: ${e.message}")
            null
        }
    }

    override suspend fun day(date: LocalDate, zone: TimeZone): ReportBodyDay {
        val bounds = DayAggregator.dayBounds(date, zone)
        val slots = ReportBodyMath.hourSlots(date, zone)
        val failures = ReportBodyReadFailures()
        val steps = readOrNull("steps", failures) {
            ReportBodyMath.stepsFromCountRows(slots, persistenceLayer.getStepsCountFromTimeToTime(bounds.startMs, bounds.endMs + ROW_MARGIN_MS))
        } ?: slots.map { null }
        val heartRate = readOrNull("heart rate", failures) {
            ReportBodyMath.heartRateFromRows(slots, persistenceLayer.getHeartRatesFromTimeToTime(bounds.startMs, bounds.endMs + ROW_MARGIN_MS))
        } ?: slots.map { null }
        return ReportBodyDay(
            date = date,
            hours = ReportBodyMath.hoursOf(slots, steps, heartRate),
            night = night(date, zone, failures),
            vitals = vitals(bounds, failures),
            contexts = contextReader.contexts(bounds),
            readFailed = failures.any
        )
    }

    private suspend fun night(date: LocalDate, zone: TimeZone, failures: ReportBodyReadFailures): ReportNight? {
        val window = ReportBodyMath.sleepWindow(date, zone)
        // A session that started before the window can still end in it; the maths cuts it to the window.
        val sessions = readHealthConnect<SleepSessionRecord>("sleep", window.startMs - SLEEP_LOOKBACK_MS, window.endMs, failures) ?: return null
        val spans = asleepSpansOf(
            sessions.map { session ->
                HcSleepSession(
                    startMs = session.startTime.toEpochMilli(),
                    endMs = session.endTime.toEpochMilli(),
                    stages = session.stages.map { HcSleepStage(it.startTime.toEpochMilli(), it.endTime.toEpochMilli(), it.stage) }
                )
            }
        )
        return ReportBodyMath.nightFrom(spans, date, zone)
    }

    private suspend fun vitals(bounds: DayBounds, failures: ReportBodyReadFailures): ReportDailyVitals {
        val resting = readHealthConnect<RestingHeartRateRecord>("resting heart rate", bounds.startMs, bounds.endMs, failures)
            ?.let { records -> ReportBodyMath.restingHeartRateOf(records.map { it.beatsPerMinute.toDouble() }) }
        val hrv = readHealthConnect<HeartRateVariabilityRmssdRecord>("HRV", bounds.startMs, bounds.endMs, failures)
            ?.let { records -> ReportBodyMath.hrvOf(records.map { it.heartRateVariabilityMillis }) }
        return ReportDailyVitals(restingHeartRate = resting, hrvMs = hrv, hrvMetric = if (hrv != null) ReportHrvMetric.RMSSD else null)
    }

    /**
     * Every record of type [T] between the two times, all pages. Null when Health Connect is missing (not a failure) or
     * the read fails (noted in [failures]).
     */
    private suspend inline fun <reified T : Record> readHealthConnect(label: String, startMs: Long, endMs: Long, failures: ReportBodyReadFailures): List<T>? {
        val client = healthConnect ?: return null
        return readOrNull(label, failures) {
            withTimeout(API_TIMEOUT_MS) {
                withContext(Dispatchers.IO) {
                    val records = mutableListOf<T>()
                    var pageToken: String? = null
                    do {
                        val response = client.readRecords(
                            ReadRecordsRequest(
                                recordType = T::class,
                                timeRangeFilter = TimeRangeFilter.between(Instant.ofEpochMilli(startMs), Instant.ofEpochMilli(endMs)),
                                pageToken = pageToken
                            )
                        )
                        records += response.records
                        pageToken = response.pageToken
                    } while (pageToken != null && records.size < MAX_RECORDS)
                    records
                }
            }
        }
    }

    /**
     * Runs one read. A timeout or an error is noted in [failures], so the day is read again later. A missing permission
     * (SecurityException) is not: reading again does not change it, and the part simply stays unknown.
     */
    private suspend fun <T> readOrNull(label: String, failures: ReportBodyReadFailures, read: suspend () -> T): T? = try {
        read()
    } catch (_: TimeoutCancellationException) {
        // A timeout is a cancellation too, but only of this read: the part is unknown, the day goes on.
        aapsLogger.warn(LTag.APS, "[$TAG] $label read timed out")
        failures.add()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: SecurityException) {
        aapsLogger.warn(LTag.APS, "[$TAG] $label read not allowed: ${e.message}")
        null
    } catch (e: Exception) {
        aapsLogger.warn(LTag.APS, "[$TAG] $label read failed: ${e.message}")
        failures.add()
        null
    }

    private companion object {

        const val TAG = "ReportBody"
        const val API_TIMEOUT_MS = 10_000L

        /** A row is placed at the middle of its period, so a row a little after midnight still belongs to the day. */
        const val ROW_MARGIN_MS = 10L * 60L * 1000L

        /** A sleep session longer than this before the window is not looked for. */
        const val SLEEP_LOOKBACK_MS = 12L * 60L * 60L * 1000L

        /** A guard against an endless page loop. One day never holds this many records of one type. */
        const val MAX_RECORDS = 20_000
    }
}

/** One Health Connect sleep session, reduced to plain numbers so the rule below can be tested without Health Connect. */
internal data class HcSleepSession(val startMs: Long, val endMs: Long, val stages: List<HcSleepStage>)

/** One stage of a session; [type] is a `SleepSessionRecord.STAGE_TYPE_*` value. */
internal data class HcSleepStage(val startMs: Long, val endMs: Long, val type: Int)

/**
 * The time really asleep in Health Connect sessions.
 *
 * A session with stages gives its asleep stages (sleeping, light, deep, REM); awake, awake in bed, out of bed and
 * unknown stages are not sleep. A session with no stage at all is only known as one block of sleep, so the whole
 * session counts, as it does for the loop.
 */
internal fun asleepSpansOf(sessions: List<HcSleepSession>): List<SleepNights.Span> =
    sessions.flatMap { session ->
        if (session.stages.isEmpty()) listOf(SleepNights.Span(session.startMs, session.endMs))
        else session.stages.filter { it.type in ASLEEP_STAGES }.map { SleepNights.Span(it.startMs, it.endMs) }
    }

private val ASLEEP_STAGES = setOf(
    SleepSessionRecord.STAGE_TYPE_SLEEPING,
    SleepSessionRecord.STAGE_TYPE_LIGHT,
    SleepSessionRecord.STAGE_TYPE_DEEP,
    SleepSessionRecord.STAGE_TYPE_REM
)
