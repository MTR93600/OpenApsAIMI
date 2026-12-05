package app.aaps.plugins.aps.openAPSAIMI.report

import androidx.health.connect.client.records.SleepSessionRecord
import app.aaps.plugins.aps.openAPSAIMI.physio.SleepNights
import kotlin.test.Test
import kotlin.test.assertEquals

/** Synthetic sessions: the rule that turns Health Connect sleep into asleep time. */
class AndroidReportBodySourceTest {

    @Test
    fun sessionWithStages_keepsOnlyTheAsleepStages() {
        val session = HcSleepSession(
            startMs = 0, endMs = 100,
            stages = listOf(
                HcSleepStage(0, 10, SleepSessionRecord.STAGE_TYPE_AWAKE_IN_BED),
                HcSleepStage(10, 40, SleepSessionRecord.STAGE_TYPE_LIGHT),
                HcSleepStage(40, 50, SleepSessionRecord.STAGE_TYPE_DEEP),
                HcSleepStage(50, 60, SleepSessionRecord.STAGE_TYPE_AWAKE),
                HcSleepStage(60, 80, SleepSessionRecord.STAGE_TYPE_REM),
                HcSleepStage(80, 90, SleepSessionRecord.STAGE_TYPE_SLEEPING),
                HcSleepStage(90, 95, SleepSessionRecord.STAGE_TYPE_OUT_OF_BED),
                HcSleepStage(95, 100, SleepSessionRecord.STAGE_TYPE_UNKNOWN)
            )
        )
        assertEquals(
            listOf(SleepNights.Span(10, 40), SleepNights.Span(40, 50), SleepNights.Span(60, 80), SleepNights.Span(80, 90)),
            asleepSpansOf(listOf(session))
        )
    }

    @Test
    fun sessionWithoutStages_countsAsOneBlock() {
        assertEquals(listOf(SleepNights.Span(0, 100)), asleepSpansOf(listOf(HcSleepSession(0, 100, emptyList()))))
    }
}
