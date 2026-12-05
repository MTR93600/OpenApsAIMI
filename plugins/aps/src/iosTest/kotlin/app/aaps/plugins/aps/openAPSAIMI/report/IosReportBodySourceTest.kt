package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.plugins.aps.openAPSAIMI.physio.IosHealthKitPhysioMath
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import kotlin.test.Test
import kotlin.test.assertEquals

/** Synthetic HealthKit sleep samples: only the asleep stages are sleep for the report. */
class IosReportBodySourceTest {

    private fun segment(startMs: Long, endMs: Long, value: Long) = IosHealthKitPhysioMath.SleepSegment(startMs, endMs, value)

    @Test
    fun asleepStagesAreKept_inBedAndAwakeAreNot() {
        val segments = listOf(
            segment(0, 100, IosHealthKitPhysioMath.SLEEP_IN_BED),
            segment(10, 40, IosHealthKitPhysioMath.SLEEP_ASLEEP_CORE),
            segment(40, 50, IosHealthKitPhysioMath.SLEEP_ASLEEP_DEEP),
            segment(50, 60, IosHealthKitPhysioMath.SLEEP_AWAKE),
            segment(60, 80, IosHealthKitPhysioMath.SLEEP_ASLEEP_REM),
            segment(80, 90, IosHealthKitPhysioMath.SLEEP_ASLEEP_UNSPECIFIED)
        )
        assertEquals(
            listOf(SleepNights.Span(10, 40), SleepNights.Span(40, 50), SleepNights.Span(60, 80), SleepNights.Span(80, 90)),
            iosAsleepSpans(segments)
        )
    }

    @Test
    fun onlyInBed_givesNoSleep() {
        assertEquals(emptyList(), iosAsleepSpans(listOf(segment(0, 100, IosHealthKitPhysioMath.SLEEP_IN_BED))))
    }
}
