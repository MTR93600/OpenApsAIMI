package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AimiReportStateHolderTest {

    private fun report(period: ReportPeriod) = AimiReport(
        period = period,
        firstDay = LocalDate(2026, 11, 1),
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

    /** A loader whose builds end only when the test says so. */
    private class FakeLoader {

        class Call(val period: ReportPeriod, val onProgress: (Int, Int) -> Unit, val result: CompletableDeferred<AimiReport>) {

            var cancelled = false
        }

        val calls = mutableListOf<Call>()

        val loader: ReportLoader = { period, onProgress ->
            val call = Call(period, onProgress, CompletableDeferred())
            calls.add(call)
            try {
                call.result.await()
            } catch (e: CancellationException) {
                call.cancelled = true
                throw e
            }
        }
    }

    @Test
    fun `start builds the default period and shows it with the time it was made`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 1234L })
        holder.start()
        runCurrent()
        assertEquals(ReportPeriod.DEFAULT, fake.calls.single().period)
        assertEquals(ReportContent.Loading(request = 1), holder.state.value.content)

        val built = report(ReportPeriod.DEFAULT)
        fake.calls.single().result.complete(built)
        runCurrent()
        assertEquals(ReportUiState(ReportPeriod.DEFAULT, ReportContent.Ready(built, 1234L)), holder.state.value)
    }

    @Test
    fun `progress is shown while days are built`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L })
        holder.start()
        runCurrent()
        fake.calls.single().onProgress(12, 91)
        assertEquals(ReportContent.Loading(request = 1, done = 12, total = 91), holder.state.value.content)
    }

    @Test
    fun `a new period cancels the running build`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L })
        holder.start()
        runCurrent()
        holder.select(ReportPeriod.MONTHS_3)
        runCurrent()
        assertTrue(fake.calls[0].cancelled)
        assertEquals(listOf(ReportPeriod.DEFAULT, ReportPeriod.MONTHS_3), fake.calls.map { it.period })
        assertEquals(ReportPeriod.MONTHS_3, holder.state.value.period)

        // A late progress call of the cancelled build changes nothing.
        fake.calls[0].onProgress(5, 10)
        assertEquals(ReportContent.Loading(request = 2), holder.state.value.content)

        val built = report(ReportPeriod.MONTHS_3)
        fake.calls[1].result.complete(built)
        runCurrent()
        assertEquals(ReportContent.Ready(built, 0L), holder.state.value.content)
    }

    @Test
    fun `the period already shown or being built is not built again`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L })
        holder.start()
        runCurrent()
        holder.select(ReportPeriod.DEFAULT)
        holder.start()
        runCurrent()
        assertEquals(1, fake.calls.size)
        fake.calls.single().result.complete(report(ReportPeriod.DEFAULT))
        runCurrent()
        holder.select(ReportPeriod.DEFAULT)
        runCurrent()
        assertEquals(1, fake.calls.size)
    }

    @Test
    fun `an error shows the error and retry builds again`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L })
        holder.start()
        runCurrent()
        fake.calls.single().result.completeExceptionally(IllegalStateException("database"))
        runCurrent()
        assertEquals(ReportUiState(ReportPeriod.DEFAULT, ReportContent.Failed), holder.state.value)

        holder.retry()
        runCurrent()
        assertEquals(2, fake.calls.size)
        assertEquals(ReportContent.Loading(request = 2), holder.state.value.content)
        val built = report(ReportPeriod.DEFAULT)
        fake.calls[1].result.complete(built)
        runCurrent()
        assertEquals(ReportContent.Ready(built, 0L), holder.state.value.content)
    }

    @Test
    fun `selecting the failed period builds it again`() = runTest {
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L })
        holder.start()
        runCurrent()
        fake.calls.single().result.completeExceptionally(IllegalStateException("database"))
        runCurrent()
        holder.select(ReportPeriod.DEFAULT)
        runCurrent()
        assertEquals(2, fake.calls.size)
    }

    /** A PDF export whose writing ends only when the test says so. */
    private class FakePdf {

        val writes = mutableListOf<Pair<AimiReport, Long>>()
        val shared = mutableListOf<AimiPath>()
        var result = CompletableDeferred<AimiPath>()
        var shareFails = false
        val errors = mutableListOf<Throwable>()

        val actions = ReportPdfActions(
            write = { report, generatedAtMs, _ ->
                writes += report to generatedAtMs
                result.await()
            },
            share = { path, _ ->
                if (shareFails) throw IllegalStateException("no screen")
                shared += path
            },
            onError = { errors += it }
        )
    }

    private fun TestScope.readyHolder(fake: FakeLoader, pdf: FakePdf?): AimiReportStateHolder {
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 77L }, pdf = pdf?.actions)
        holder.start()
        runCurrent()
        fake.calls.single().result.complete(report(ReportPeriod.DEFAULT))
        runCurrent()
        return holder
    }

    @Test
    fun `without a PDF export the screen has no export`() = runTest {
        val holder = readyHolder(FakeLoader(), pdf = null)
        assertFalse(holder.pdfAvailable)
        holder.exportPdf()
        runCurrent()
        assertEquals(PdfExportState.Idle, holder.pdfState.value)
    }

    @Test
    fun `export writes the shown report then shares the file`() = runTest {
        val pdf = FakePdf()
        val holder = readyHolder(FakeLoader(), pdf)
        assertTrue(holder.pdfAvailable)
        holder.exportPdf()
        runCurrent()
        assertEquals(PdfExportState.Writing, holder.pdfState.value)
        assertEquals(listOf(report(ReportPeriod.DEFAULT) to 77L), pdf.writes)

        // A second press while writing does nothing.
        holder.exportPdf()
        runCurrent()
        assertEquals(1, pdf.writes.size)

        pdf.result.complete(AimiPath("/tmp/r.pdf"))
        runCurrent()
        assertEquals(PdfExportState.Idle, holder.pdfState.value)
        assertEquals(listOf(AimiPath("/tmp/r.pdf")), pdf.shared)
    }

    @Test
    fun `nothing is exported while the report is not built`() = runTest {
        val pdf = FakePdf()
        val fake = FakeLoader()
        val holder = AimiReportStateHolder(fake.loader, backgroundScope, now = { 0L }, pdf = pdf.actions)
        holder.start()
        runCurrent()
        holder.exportPdf()
        runCurrent()
        assertTrue(pdf.writes.isEmpty())
        assertEquals(PdfExportState.Idle, holder.pdfState.value)
    }

    @Test
    fun `a failed write is shown and the export can be tried again`() = runTest {
        val pdf = FakePdf()
        val holder = readyHolder(FakeLoader(), pdf)
        holder.exportPdf()
        runCurrent()
        pdf.result.completeExceptionally(IllegalStateException("disk full"))
        runCurrent()
        assertEquals(PdfExportState.Failed, holder.pdfState.value)
        assertTrue(pdf.shared.isEmpty())
        assertEquals(listOf("disk full"), pdf.errors.map { it.message })

        pdf.result = CompletableDeferred()
        holder.exportPdf()
        runCurrent()
        assertEquals(PdfExportState.Writing, holder.pdfState.value)
        pdf.result.complete(AimiPath("/tmp/r.pdf"))
        runCurrent()
        assertEquals(PdfExportState.Idle, holder.pdfState.value)
        assertEquals(1, pdf.shared.size)
    }

    @Test
    fun `a share sheet that cannot open is shown as a failure`() = runTest {
        val pdf = FakePdf().apply { shareFails = true }
        val holder = readyHolder(FakeLoader(), pdf)
        holder.exportPdf()
        pdf.result.complete(AimiPath("/tmp/r.pdf"))
        runCurrent()
        assertEquals(PdfExportState.Failed, holder.pdfState.value)
        assertEquals(listOf("no screen"), pdf.errors.map { it.message })
    }

    @Test
    fun `another period stops a running export and clears its failure`() = runTest {
        val pdf = FakePdf()
        val fake = FakeLoader()
        val holder = readyHolder(fake, pdf)
        holder.exportPdf()
        runCurrent()
        holder.select(ReportPeriod.MONTHS_3)
        runCurrent()
        assertEquals(PdfExportState.Idle, holder.pdfState.value)
        pdf.result.complete(AimiPath("/tmp/r.pdf"))
        runCurrent()
        assertTrue(pdf.shared.isEmpty())
    }
}
