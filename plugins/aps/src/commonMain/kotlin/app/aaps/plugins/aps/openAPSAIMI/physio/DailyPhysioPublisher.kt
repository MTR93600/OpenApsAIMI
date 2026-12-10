package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.sync.DailyPhysioSummary
import app.aaps.core.interfaces.sync.NsClient
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.StringNonKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBodySource
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Instant
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Sends one physiology summary a day to Nightscout ([DailyPhysio], [NsClient.uploadDailyPhysio]),
 * when the switch [BooleanKey.NsClientUploadDailyPhysio] is on. It is health data, for a person who
 * follows the data outside the loop (for example a pregnancy follow-up); the loop never reads it.
 *
 * Rules:
 * - the summary of a day is sent from 10:00 local on the day after ([DailyPhysio.isReady]);
 * - days not sent yet are caught up, at most [CATCH_UP_DAYS] days back;
 * - the last [RECHECK_DAYS] days are built again on each run and sent again when they changed (data
 *   of a watch that came late). Nightscout updates the same document (same time and event type);
 * - a day whose health store read failed is not sent: it is tried again on the next run.
 *
 * What was sent is kept in [StringNonKey.NsClientDailyPhysioSent] as `2026-12-09=hash` pairs.
 */
@SingleIn(AppScope::class)
class DailyPhysioPublisher @Inject constructor(
    private val preferences: Preferences,
    private val persistenceLayer: PersistenceLayer,
    private val bodySource: ReportBodySource,
    private val nsClient: NsClient,
    private val dateUtil: DateUtil,
    private val aapsLogger: AAPSLogger,
) {

    private val mutex = Mutex()

    /** One pass. Never throws (except cancellation). Returns how many days were sent. */
    suspend fun runOnce(): Int = mutex.withLock {
        if (!preferences.get(BooleanKey.NsClientUploadDailyPhysio)) return@withLock 0
        val now = dateUtil.now()
        val zone = SystemTimeZone.current()
        val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
        val sent = parseSent(preferences.get(StringNonKey.NsClientDailyPhysioSent))
        val days = DailyPhysio.previousDays(today, CATCH_UP_DAYS).filter { DailyPhysio.isReady(it, zone, now) }
        val recheckFrom = DailyPhysio.previousDays(today, RECHECK_DAYS).first()
        var count = 0
        for (date in days) {
            val key = date.toString()
            if (key in sent && date < recheckFrom) continue
            val summary = try {
                build(date, zone) ?: continue
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                aapsLogger.error(LTag.APS, "Daily physio: $key not built", e)
                continue
            }
            val hash = summary.hashCode().toString()
            if (sent[key] == hash) continue
            if (nsClient.uploadDailyPhysio(summary)) {
                sent[key] = hash
                count++
                aapsLogger.info(LTag.APS, "Daily physio: $key sent")
            } else {
                // Not connected or upload off: the next run tries again.
                break
            }
        }
        val keep = days.map { it.toString() }.toSet()
        preferences.put(StringNonKey.NsClientDailyPhysioSent, formatSent(sent.filterKeys { it in keep }))
        count
    }

    /** The summary of [date], or null when a health store read failed (tried again later). */
    private suspend fun build(date: LocalDate, zone: TimeZone): DailyPhysioSummary? {
        val body = bodySource.day(date, zone)
        if (body.readFailed) return null
        val (fixedStart, fixedEnd) = DailyPhysio.fixedNight(date, zone)
        val from = minOf(fixedStart, body.night?.startMs ?: fixedStart)
        val to = maxOf(fixedEnd, body.night?.endMs ?: fixedEnd)
        val heartRates = persistenceLayer.getHeartRatesFromTimeToTime(from, to)
            .filter { it.isValid }
            .map { DailyPhysio.HeartRateSample(it.timestamp, it.beatsPerMinute) }
        return DailyPhysio.summary(date, zone, body, heartRates)
    }

    companion object {

        /** How far back a day that was never sent is still sent. */
        const val CATCH_UP_DAYS: Int = 7

        /** The last days built again on each run, to send late data. */
        const val RECHECK_DAYS: Int = 2

        /** How often the plugin runs [runOnce]. */
        const val RUN_EVERY_MS: Long = 60L * 60L * 1000L

        /** Wait before the first run after a start, so Nightscout can connect. */
        const val FIRST_RUN_DELAY_MS: Long = 2L * 60L * 1000L

        internal fun parseSent(text: String): MutableMap<String, String> =
            text.split(';').mapNotNull { pair ->
                val key = pair.substringBefore('=', missingDelimiterValue = "")
                val value = pair.substringAfter('=', missingDelimiterValue = "")
                if (key.isEmpty() || value.isEmpty()) null else key to value
            }.toMap(LinkedHashMap())

        internal fun formatSent(sent: Map<String, String>): String =
            sent.entries.sortedBy { it.key }.joinToString(";") { "${it.key}=${it.value}" }
    }
}
