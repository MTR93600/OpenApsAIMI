package app.aaps.plugins.aps.openAPSAIMI.report

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

class JvmReportBodySourceTest {

    @Test
    fun desktopKnowsNothing() = runTest {
        val day = JvmReportBodySource().day(LocalDate(2026, 6, 10), TimeZone.of("Europe/Paris"))
        assertEquals(24, day.hours.size)
        assertTrue(day.hours.all { it.hasNoData })
        assertNull(day.night)
        assertEquals(ReportDailyVitals.UNKNOWN, day.vitals)
        assertNull(day.contexts)
    }
}
