package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.core.keys.interfaces.TextRef
import app.aaps.core.keys.interfaces.TextRef.Companion.withArgs
import app.aaps.plugins.aps.ApsStrings
import app.aaps.plugins.aps.openAPSAIMI.advisor.AimiSharing
import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.ui.ReportFormat
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath

/**
 * Writes a PDF file with the platform's own PDF API. The pages are drawn by shared code through [ReportPainter].
 *
 * Implementations: `AndroidReportPdfExporter` (`PdfDocument`), `IosReportPdfExporter` (UIKit PDF context) and
 * `JvmReportPdfExporter`, which cannot write one and says so with [isAvailable]. The screen then shows no export
 * button: a button that does nothing would be worse than none.
 */
interface ReportPdfExporter {

    /** False where this platform cannot write a PDF. [write] must not be called then. */
    val isAvailable: Boolean

    /**
     * Writes a PDF called [fileName] in a folder the share sheet can read, drawing its pages with [draw], and answers
     * its path. A file of that name is replaced. Blocks: call it off the main thread.
     *
     * Throws when the file cannot be written. A partial file is removed first: it holds health data.
     */
    fun write(fileName: String, draw: (ReportPainter) -> Unit): AimiPath
}

/**
 * The PDF export of the report: the file, then the share sheet. Shared code, the same on Android and iOS.
 *
 * @param text turns a text reference into text in the phone language, as the screen does
 */
class ReportPdfExport(
    private val exporter: ReportPdfExporter,
    private val sharing: AimiSharing,
    private val text: (TextRef) -> String,
    private val format: ReportFormat
) {

    /**
     * Writes the PDF of [report], made at [generatedAtMs]. Blocks: call it off the main thread.
     *
     * @param extraSections sections the user chose to add, such as the AI interpretation
     */
    fun write(report: AimiReport, generatedAtMs: Long, extraSections: List<ReportPdfExtraSection> = emptyList()): AimiPath =
        exporter.write(fileName(report)) { painter -> ReportPdfLayout(painter, text, format).draw(report, generatedAtMs, extraSections) }

    /** Hands the PDF at [path] to the share sheet, with the period in the mail subject. */
    fun share(path: AimiPath, report: AimiReport) {
        sharing.shareFile(
            path = path,
            mimeType = MIME_PDF,
            subject = text(ApsStrings.aimi_report_pdf_subject.withArgs(format.date(report.firstDay), format.date(report.lastDay))),
            text = text(ApsStrings.aimi_report_pdf_share_text),
            chooserTitle = text(ApsStrings.aimi_report_pdf_chooser)
        )
    }

    companion object {

        const val MIME_PDF = "application/pdf"

        /** The file name: the dates of the period only, never a name, so the file says nothing about who it is for. */
        fun fileName(report: AimiReport): String = "aimi_report_${report.firstDay}_${report.lastDay}.pdf"
    }
}
