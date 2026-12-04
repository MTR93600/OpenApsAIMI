package app.aaps.plugins.aps.openAPSAIMI.report.ui

import app.aaps.plugins.aps.openAPSAIMI.report.AimiReport
import app.aaps.plugins.aps.openAPSAIMI.report.DayEpisodes
import app.aaps.plugins.aps.openAPSAIMI.report.ReportPeriod
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
