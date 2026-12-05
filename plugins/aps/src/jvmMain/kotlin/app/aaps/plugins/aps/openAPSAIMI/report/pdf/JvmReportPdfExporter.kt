package app.aaps.plugins.aps.openAPSAIMI.report.pdf

import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn

/**
 * The desktop JVM half of [ReportPdfExporter]. **It cannot write a PDF**, and says so with [isAvailable], so the report
 * screen shows no export button here. The desktop has no share sheet either (see `JvmAimiSharing`), so a file written
 * here could go nowhere.
 */
@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class JvmReportPdfExporter : ReportPdfExporter {

    override val isAvailable: Boolean = false

    override fun write(fileName: String, draw: (ReportPainter) -> Unit): AimiPath =
        throw UnsupportedOperationException("this platform cannot write a PDF")
}
