package app.aaps.plugins.aps.openAPSAIMI.report.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.tooling.preview.Preview
import app.aaps.core.utils.glucosestats.GlucoseBand
import app.aaps.core.utils.glucosestats.GlucoseHourSummary
import app.aaps.core.utils.glucosestats.GlucoseSummary
import app.aaps.plugins.aps.openAPSAIMI.llm.LlmTextResult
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
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiCause
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiInterpretation
import app.aaps.plugins.aps.openAPSAIMI.report.ai.ReportAiResult
import kotlinx.datetime.LocalDate
import kotlin.math.roundToInt

/**
 * Synthetic data for the previews of the report screen. No real person's data. The screen has its own fixed dark
 * "glass" look (see [ReportGlass]), so the previews look the same in a light and a dark theme.
 */
private object PreviewReports {

    const val START_MS = 1_764_000_000_000L

    val format = ReportFormat(
        glucose = { it.toInt().toString() },
        glucoseWithUnit = { it.toInt().toString() },
        glucoseUnit = "mg/dL",
        date = { it.toString() },
        dateTime = { it.toString() },
        dayStartMs = { 0L },
        otherGlucose = { mgdl -> (mgdl / 1.8).roundToInt().div(10.0).toString() },
        otherGlucoseUnit = "mmol/L",
    )

    private fun hour(hour: Int) = GlucoseHourSummary(
        hour = hour, minutes = 600.0, p10Mgdl = 70.0 + hour, p25Mgdl = 95.0 + hour, medianMgdl = 130.0 + hour,
        p75Mgdl = 170.0 + hour, p90Mgdl = 230.0 + hour, belowPercent = 1.0, veryLowPercent = 0.3, lbgi = 1.0, hbgi = 3.0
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
        hourly = (0 until 24).map { hour(it) }
    )

    fun full(lowCoverage: Boolean = false) = AimiReport(
        period = ReportPeriod.WEEKS_4,
        firstDay = LocalDate(2026, 11, 1),
        lastDay = LocalDate(2026, 11, 28),
        daysWithCgm = 28,
        validDays = 27,
        cgmCoverage = if (lowCoverage) 0.35 else 0.93,
        glucose = glucose,
        previousGlucose = glucose.copy(meanMgdl = 160.0),
        insulin = ReportInsulin(
            days = 27, smbPerDay = 14.2, smbSeriesPerDay = 1.0, userBolusPerDay = 6.0, extendedPerDay = 0.0, basalPerDay = 16.4,
            profileBasalPerDay = 18.0, basalInsulinPerDay = 0.0, prebolusPerDay = 3.1, zeroBasalShare = 0.12, highTempShare = 0.2
        ),
        previousInsulin = null,
        carbsPerDay = 145.0,
        episodes = DayEpisodes(
            hypos = listOf(HypoEpisode(START_MS, START_MS + 35 * 60_000L, 3, 52.0, severe = true, reboundPeakMgdl = null, recoveryMinutes = 20.0, afterDataMinutes = 60.0)),
            hypers = listOf(HyperEpisode(START_MS, START_MS + 95 * 60_000L, 14, 290.0)),
            rises = listOf(RiseEpisode(START_MS, START_MS + 60 * 60_000L, 12, 110.0, 190.0, afterHypo = false, announcement = RiseEpisode.Announcement.LATE, delayMinutes = 18.0))
        ),
        highlights = listOf(Highlight.HypoWindow(2, 5, 4, 6), Highlight.SevereHypos(2, 6)),
        announcementsComplete = true,
        health = ReportHealth(
            days = 28, ticks = 8_000,
            problems = listOf(HealthProblem(ReportHealthKind.UAM_MODEL_MISSING, 120, 4, LocalDate(2026, 11, 3), LocalDate(2026, 11, 9)))
        ),
        ml = ReportMl(
            runs = 4, runsWithoutModel = mapOf("NOT_ENOUGH_DATA" to 3), errorRuns = 0, modelsAdded = 1,
            activeModels = listOf(ActiveMlModel("smb", "m-0001", START_MS)), runsKnownFromMs = null
        ),
        body = ReportBody(
            days = 28,
            steps = BodySteps(daysKnown = 22, meanPerDay = 6412.0, activeDays = 10),
            hyposAfterSteps = BodyHyposAfterSteps(hypos = 6, known = 5, afterHighSteps = 2),
            sleep = BodySleep(nightsKnown = 3, meanMinutesAsleep = 412.0, shortNights = 1),
            nextDay = BodyNextDay(shortNights = 1, normalNights = 2, afterShort = BodyDayResult(58.0, 0.7), afterNormal = BodyDayResult(71.0, 0.2)),
            declaredStress = BodyDeclaredStress(stressHours = 14, stressHoursHigh = 6, otherHours = 600, otherHoursHigh = 108),
            possibleStress = BodyPossibleStress(highHours = 45, checked = 30, possible = 7)
        )
    )

    val ai = ReportAiResult(
        interpretation = ReportAiInterpretation(
            summary = "Time in range is 68.4 %. Most lows are between 2 and 5 in the night.",
            causes = listOf(ReportAiCause("Lows cluster in the night.", 4.0, "highlights[0].count")),
            discussionPoints = listOf("Is the night basal right for the lows between 2 and 5?"),
            questionsForDoctor = listOf("Should we look at the night profile together?")
        ),
        provider = "OpenAI",
        model = "preview-model",
        generatedAtMs = START_MS
    )
}

@Composable
private fun ReportPreview(content: ReportContent, aiState: ReportAiState = ReportAiState.Idle, pdfState: PdfExportState? = PdfExportState.Idle) {
    MaterialTheme {
        AimiReportContent(
            state = ReportUiState(ReportPeriod.WEEKS_4, content),
            pdfState = pdfState,
            aiState = aiState,
            includeAi = aiState is ReportAiState.Ready,
            format = PreviewReports.format,
            onBack = {},
            onSelect = {},
            onExportPdf = {},
            onIncludeAi = {},
            onRetry = {},
            onRequestAi = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
internal fun AimiReportLoadingPreview() {
    ReportPreview(ReportContent.Loading(request = 1, done = 9, total = 28))
}

@Preview(showBackground = true)
@Composable
internal fun AimiReportFailedPreview() {
    ReportPreview(ReportContent.Failed, pdfState = null)
}

// Tall, so the cards further down the list are drawn too.
@Preview(showBackground = true, heightDp = 3000)
@Composable
internal fun AimiReportFullPreview() {
    ReportPreview(ReportContent.Ready(PreviewReports.full(), PreviewReports.START_MS))
}

// Tall, so the cards further down the list are drawn too.
@Preview(showBackground = true, heightDp = 3000)
@Composable
internal fun AimiReportLowCoveragePreview() {
    ReportPreview(ReportContent.Ready(PreviewReports.full(lowCoverage = true), PreviewReports.START_MS), aiState = ReportAiState.Off)
}

// Tall, so the cards further down the list are drawn too.
@Preview(showBackground = true, heightDp = 3000)
@Composable
internal fun AimiReportAiPreview() {
    ReportPreview(ReportContent.Ready(PreviewReports.full(), PreviewReports.START_MS), aiState = ReportAiState.Ready(PreviewReports.ai))
}

// The PDF is being written while the AI text is shown: the progress and the "Include the AI interpretation" box.
@Preview(showBackground = true)
@Composable
internal fun AimiReportPdfWritingPreview() {
    ReportPreview(
        ReportContent.Ready(PreviewReports.full(), PreviewReports.START_MS),
        aiState = ReportAiState.Ready(PreviewReports.ai),
        pdfState = PdfExportState.Writing,
    )
}

// Tall, so the cards further down the list are drawn too.
@Preview(showBackground = true, heightDp = 3000)
@Composable
internal fun AimiReportAiFailedPreview() {
    ReportPreview(
        ReportContent.Ready(PreviewReports.full(), PreviewReports.START_MS),
        aiState = ReportAiState.Failed(LlmTextResult.ErrorKind.NO_NETWORK),
        pdfState = PdfExportState.Failed,
    )
}
