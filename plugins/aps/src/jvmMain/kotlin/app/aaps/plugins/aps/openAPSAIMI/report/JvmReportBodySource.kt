package app.aaps.plugins.aps.openAPSAIMI.report

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** The desktop JVM half of [ReportBodySource]. The desktop has no health store, so every value is unknown. */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class JvmReportBodySource : ReportBodySource {

    override suspend fun day(date: LocalDate, zone: TimeZone): ReportBodyDay = ReportBodyDay.unknown(date, zone)
}
