package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.data.time.SystemTimeZone
import app.aaps.core.interfaces.aps.ml.MlHistory
import app.aaps.core.interfaces.aps.ml.MlTrainingHistory
import app.aaps.core.interfaces.concurrent.aapsIoDispatcher
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlin.time.Instant
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/** Gives the report of a period, on the IO dispatcher, with the phone's time zone and clock. */
@SingleIn(AppScope::class)
class ReportRepository @Inject constructor(
    storage: AimiStorage,
    loader: ReportDayLoader,
    private val dateUtil: DateUtil,
    private val mlHistory: MlTrainingHistory,
    private val preferences: Preferences
) {

    private val days = ReportDays(DailyAggregateStore(storage), loader)

    /** @param onProgress called on the IO thread with (days built, days to build) while days are built from the database */
    suspend fun report(period: ReportPeriod, onProgress: (Int, Int) -> Unit = { _, _ -> }): AimiReport =
        withContext(aapsIoDispatcher) {
            val ml = runCatching { mlHistory.read() }.getOrDefault(MlHistory.EMPTY)
            // Read only: the cycle and condition settings decide which sections are shown, nothing is written.
            val conditions = runCatching { ReportConditionsNow.read(preferences) }.getOrDefault(ReportConditionsNow.NONE)
            days.report(period, SystemTimeZone.current(), dateUtil.now(), onProgress, ml, conditions)
        }
}

/**
 * The days behind the reports. A day is read from the cache when it is final and built from the database otherwise,
 * newest first; then the cache is saved. Safe to call from several coroutines: one report is built at a time.
 */
internal class ReportDays(private val store: DailyAggregateStore, private val loader: ReportDayLoader) {

    private val lock = Mutex()
    private var cache: MutableMap<LocalDate, DayAggregate>? = null

    suspend fun report(
        period: ReportPeriod,
        zone: TimeZone,
        nowMs: Long,
        onProgress: (Int, Int) -> Unit,
        ml: MlHistory = MlHistory.EMPTY,
        conditions: ReportConditionsNow = ReportConditionsNow.NONE
    ): AimiReport = lock.withLock {
        val days = cache ?: store.load().toMutableMap().also { cache = it }
        val today = Instant.fromEpochMilliseconds(nowMs).toLocalDateTime(zone).date
        val dates = period.dates(today)
        val previousDates = period.previousDates(today)
        val toBuild = (dates + previousDates).filterNot { isUsable(days[it], it, zone) }.sortedDescending()
        var unsaved = 0
        try {
            toBuild.forEachIndexed { i, date ->
                onProgress(i, toBuild.size)
                days[date] = keepRecordedHormonal(days[date], loader.load(date, zone, nowMs))
                unsaved++
                // A first 3-month report takes a while: save on the way.
                if (unsaved >= SAVE_EVERY_DAYS) {
                    store.save(days.values)
                    unsaved = 0
                }
            }
            if (toBuild.isNotEmpty()) onProgress(toBuild.size, toBuild.size)
        } finally {
            // Also when the screen is left and the build is cancelled: the days already built are kept.
            if (unsaved > 0) withContext(NonCancellable) { store.save(days.values) }
        }
        // Keep memory bounded over the life of the app, like the file.
        days.keys.sorted().dropLast(DailyAggregateStore.MAX_DAYS).forEach { days.remove(it) }
        val periodStart = DayAggregator.dayBounds(dates.first(), zone).startMs
        val periodEnd = DayAggregator.dayBounds(dates.last(), zone).endMs
        ReportEngine.build(period, dates, dates.mapNotNull { days[it] }, previousDates.mapNotNull { days[it] }, conditions)
            .copy(ml = ReportEngine.mlOf(ml, periodStart, periodEnd))
    }

    /**
     * A stored day can be used when it is final, was cut with the same day bounds (same time zone) and was built with
     * the same kind of announcements as the loader gives now.
     */
    private fun isUsable(day: DayAggregate?, date: LocalDate, zone: TimeZone): Boolean {
        if (day == null || !day.isFinal) return false
        val bounds = DayAggregator.dayBounds(date, zone)
        return day.startMs == bounds.startMs && day.endMs == bounds.endMs &&
            day.announcementsComplete == loader.announcementsCompleteFor(bounds.startMs)
    }

    internal companion object {

        const val SAVE_EVERY_DAYS = 15

        /**
         * [built] with the cycle and conditions block of [stored] when the new build found none. A day can be built again
         * after the event stream dropped it (31 days), for example when its body read failed: the stored block is then
         * the only record left and must not be lost. A failed read of the event stream keeps its failure flag.
         */
        fun keepRecordedHormonal(stored: DayAggregate?, built: DayAggregate): DayAggregate {
            val old = stored?.hormonal ?: return built
            if (built.hormonal != null || stored.startMs != built.startMs || stored.endMs != built.endMs) return built
            return built.copy(hormonal = old)
        }
    }
}
