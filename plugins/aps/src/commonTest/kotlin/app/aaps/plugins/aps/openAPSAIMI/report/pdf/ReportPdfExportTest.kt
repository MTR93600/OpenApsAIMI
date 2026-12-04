package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiSharing
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReportPdfExportTest {

    private val report = AimiReport(
        period = ReportPeriod.WEEK_1,
        firstDay = LocalDate(2026, 11, 22),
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

    private val format = ReportFormat(
        glucose = { it.toString() },
        glucoseWithUnit = { it.toString() },
        glucoseUnit = "mg/dL",
        date = { "d$it" },
        dateTime = { it.toString() },
        dayStartMs = { 0L }
    )

    /** Answers the name of the string and its arguments, so a test sees which text was asked for. */
    private val text: (TextRef) -> String = { ref -> (ref as TextRef.Named).let { "${it.name}${it.args}" } }

    private class FakeExporter : ReportPdfExporter {

        override val isAvailable = true
        val painter = RecordingPainter()
        var fileName: String? = null

        override fun write(fileName: String, draw: (ReportPainter) -> Unit): AimiPath {
            this.fileName = fileName
            draw(painter)
            return AimiPath("/tmp/$fileName")
        }
    }

    private class FakeSharing : AimiSharing {

        val files = mutableListOf<List<String>>()

        override fun shareText(text: String, subject: String, chooserTitle: String) = Unit

        override fun shareFile(path: AimiPath, mimeType: String, subject: String, text: String, chooserTitle: String) {
            files += listOf(path.value, mimeType, subject, text, chooserTitle)
        }
    }

    @Test
    fun `the file name holds only the dates of the period`() {
        assertEquals("aimi_report_2026-11-22_2026-11-28.pdf", ReportPdfExport.fileName(report))
    }

    @Test
    fun `write draws the report into the file and answers its path`() {
        val exporter = FakeExporter()
        val path = ReportPdfExport(exporter, FakeSharing(), text, format).write(report, 0L)
        assertEquals(AimiPath("/tmp/aimi_report_2026-11-22_2026-11-28.pdf"), path)
        assertEquals(1, exporter.painter.pages)
        assertTrue(exporter.painter.texts.isNotEmpty())
    }

    @Test
    fun `share sends a PDF with the period in the subject`() {
        val sharing = FakeSharing()
        ReportPdfExport(FakeExporter(), sharing, text, format).share(AimiPath("/tmp/a.pdf"), report)
        assertEquals(
            listOf("/tmp/a.pdf", "application/pdf", "aimi_report_pdf_subject[d2026-11-22, d2026-11-28]", "aimi_report_pdf_share_text[]", "aimi_report_pdf_chooser[]"),
            sharing.files.single()
        )
    }
}
