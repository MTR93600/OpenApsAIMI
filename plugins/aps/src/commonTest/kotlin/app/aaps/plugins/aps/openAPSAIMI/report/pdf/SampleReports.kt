package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.interfaces.resources.formatTemplate
import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.ApsStringsValues
import app.aaps.plugins.aps.openAPSAIMI.report.ActiveMlModel
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.BodyDayResult
import app.aaps.plugins.aps.openAPSAIMI.report.BodyDeclaredStress
import app.aaps.plugins.aps.openAPSAIMI.report.BodyHyposAfterSteps
import app.aaps.plugins.aps.openAPSAIMI.report.BodyNextDay
import app.aaps.plugins.aps.openAPSAIMI.report.BodyPossibleStress
import app.aaps.plugins.aps.openAPSAIMI.report.BodySleep
import app.aaps.plugins.aps.openAPSAIMI.report.BodySteps
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.HealthProblem
import app.aaps.plugins.aps.openAPSAIMI.report.Highlight
import app.aaps.plugins.aps.openAPSAIMI.report.HyperEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.HypoEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ReportBody
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealth
import app.aaps.plugins.aps.openAPSAIMI.report.ReportHealthKind
import app.aaps.plugins.aps.openAPSAIMI.report.ReportInsulin
import app.aaps.plugins.aps.openAPSAIMI.report.ReportMl
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.RiseEpisode
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import kotlinx.datetime.LocalDate

/** Synthetic reports for the PDF tests, on every platform. No real person's data. */
object SampleReports {

    val format = ReportFormat(
        glucose = { it.toInt().toString() },
        glucoseWithUnit = { "${it.toInt()} mg/dL" },
        glucoseUnit = "mg/dL",
        date = { it.toString() },
        dateTime = { "t$it" },
        dayStartMs = { 0L }
    )

    /** The generated text of [locale] (English when null), with its arguments filled in, as the phones do. */
    fun resolver(locale: String?): (TextRef) -> String = { ref ->
        when (ref) {
            is TextRef.Literal -> ref.text
            else               -> {
                val named = ref as TextRef.Named
                formatTemplate(ApsStringsValues.textOf(named.name, locale) ?: named.name, named.args)
            }
        }
    }

    private fun hour(hour: Int, below: Double) = GlucoseHourSummary(
        hour = hour, minutes = 600.0, p10Mgdl = 70.0 + hour, p25Mgdl = 95.0 + hour, medianMgdl = 130.0 + hour,
        p75Mgdl = 170.0 + hour, p90Mgdl = 230.0 + hour, belowPercent = below, veryLowPercent = below / 3.0, lbgi = 1.0, hbgi = 3.0
    )

    private val glucose = GlucoseSummary(
        minutes = 38_000.0,
        readingCount = 7_600,
        meanMgdl = 152.0,
        standardDeviationMgdl = 52.0,
        coefficientOfVariation = 34.2,
        gmiPercent = 6.95,
        eA1cPercent = 6.9,
        bandPercent = mapOf(
            GlucoseBand.VERY_LOW to 0.8, GlucoseBand.LOW to 2.9, GlucoseBand.IN_RANGE to 68.4,
            GlucoseBand.HIGH to 21.0, GlucoseBand.VERY_HIGH to 6.9
        ),
        medianMgdl = 140.0,
        lbgi = 1.3,
        hbgi = 6.1,
        // Hours 4 and 5 have no data, so the no-data marks are drawn too.
        hourly = (0 until 24).filterNot { it == 4 || it == 5 }.map { hour(it, if (it in 1..3) 6.5 else 1.0) }
    )

    private fun hypos(count: Int) = (0 until count).map { i ->
        val start = 1_000_000_000_000L + i * 86_400_000L / 2
        HypoEpisode(start, start + 35 * 60_000L, 3, 52.0 + i % 10, severe = i % 4 == 0, reboundPeakMgdl = null, recoveryMinutes = 20.0, afterDataMinutes = 60.0)
    }

    private fun hypers(count: Int) = (0 until count).map { i ->
        val start = 1_000_000_000_000L + i * 86_400_000L
        HyperEpisode(start, start + 95 * 60_000L, 14, 290.0 + i)
    }

    fun full(hypoCount: Int = 6, hyperCount: Int = 4) = AimiReport(
        period = ReportPeriod.WEEKS_4,
        firstDay = LocalDate(2026, 11, 1),
        lastDay = LocalDate(2026, 11, 28),
        daysWithCgm = 28,
        validDays = 27,
        cgmCoverage = 0.93,
        glucose = glucose,
        previousGlucose = glucose.copy(meanMgdl = 160.0, bandPercent = glucose.bandPercent + (GlucoseBand.IN_RANGE to 64.0)),
        insulin = ReportInsulin(
            days = 27, smbPerDay = 14.2, smbSeriesPerDay = 1.0, userBolusPerDay = 6.0, extendedPerDay = 0.0, basalPerDay = 16.4,
            profileBasalPerDay = 18.0, basalInsulinPerDay = 0.0, prebolusPerDay = 3.1, zeroBasalShare = 0.12, highTempShare = 0.2
        ),
        previousInsulin = null,
        carbsPerDay = 145.0,
        episodes = DayEpisodes(
            hypos = hypos(hypoCount),
            hypers = hypers(hyperCount),
            rises = listOf(RiseEpisode(1L, 2L, 12, 110.0, 190.0, afterHypo = false, announcement = RiseEpisode.Announcement.LATE, delayMinutes = 18.0))
        ),
        highlights = listOf(Highlight.HypoWindow(2, 5, 4, 6), Highlight.SevereHypos(2, 6)),
        announcementsComplete = true,
        health = ReportHealth(
            days = 28, ticks = 8_000,
            problems = listOf(HealthProblem(ReportHealthKind.UAM_MODEL_MISSING, 120, 4, LocalDate(2026, 11, 3), LocalDate(2026, 11, 9)))
        ),
        ml = ReportMl(
            runs = 4, runsWithoutModel = mapOf("NOT_ENOUGH_DATA" to 3), errorRuns = 0, modelsAdded = 1,
            activeModels = listOf(ActiveMlModel("smb", "m-0001", 1_000_000_000_000L)), runsKnownFromMs = null
        ),
        body = body
    )

    /** A body block where every fact has enough data. */
    val body = ReportBody(
        days = 28,
        steps = BodySteps(daysKnown = 22, meanPerDay = 6412.4, activeDays = 10),
        hyposAfterSteps = BodyHyposAfterSteps(hypos = 6, known = 5, afterHighSteps = 2),
        sleep = BodySleep(nightsKnown = 20, meanMinutesAsleep = 412.3, shortNights = 6),
        nextDay = BodyNextDay(shortNights = 6, normalNights = 14, afterShort = BodyDayResult(58.04, 0.67), afterNormal = BodyDayResult(71.0, 0.21)),
        declaredStress = BodyDeclaredStress(stressHours = 14, stressHoursHigh = 6, otherHours = 600, otherHoursHigh = 108),
        possibleStress = BodyPossibleStress(highHours = 45, checked = 30, possible = 7)
    )

    val empty = AimiReport(
        period = ReportPeriod.WEEKS_2,
        firstDay = LocalDate(2026, 11, 15),
        lastDay = LocalDate(2026, 11, 28),
        daysWithCgm = 0,
        validDays = 0,
        cgmCoverage = 0.0,
        glucose = null,
        previousGlucose = null,
        insulin = null,
        previousInsulin = null,
        carbsPerDay = null,
        episodes = DayEpisodes(),
        highlights = emptyList(),
        announcementsComplete = false,
        health = null
    )
}
