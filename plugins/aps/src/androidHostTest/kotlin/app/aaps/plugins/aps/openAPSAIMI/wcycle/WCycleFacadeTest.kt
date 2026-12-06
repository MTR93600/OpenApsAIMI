package app.aaps.plugins.aps.openAPSAIMI.wcycle

import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import org.mockito.kotlin.mock
import org.mockito.kotlin.verify
import org.mockito.kotlin.verifyNoMoreInteractions
import org.mockito.kotlin.whenever

class WCycleFacadeTest {

    private val today = LocalDate(2026, 12, 5)

    private val info = WCycleInfo(
        enabled = true,
        dayInCycle = 21,
        phase = CyclePhase.LUTEAL,
        baseBasalMultiplier = 1.25,
        baseSmbMultiplier = 1.12,
        learnedBasalMultiplier = 1.0,
        learnedSmbMultiplier = 1.0,
        basalMultiplier = 1.25,
        smbMultiplier = 1.12,
        icMultiplier = 1.15,
        applied = true,
        reason = "test",
        isfMultiplier = 0.85,
    )

    private val adjuster = mock<WCycleAdjuster>().also { whenever(it.getInfo(today)).thenReturn(info) }

    @Test
    fun infoAndRow_returnsTheInfoAsItIs_andOnlyAsksTheAdjuster() {
        val result = WCycleFacade(adjuster).infoAndRow(today, emptyMap())
        assertThat(result.info).isEqualTo(info)
        verify(adjuster).getInfo(today)
        verifyNoMoreInteractions(adjuster)
    }

    @Test
    fun infoAndRow_buildsTheRowOfTheLog_fromTheContextAndTheInfo() {
        val result = WCycleFacade(adjuster).infoAndRow(
            today,
            mapOf("ts" to "2026-12-05 08:00:00", "trackingMode" to "FIXED_28", "bg" to 120.0, "needBasalScale" to 1.1, "notAColumn" to "dropped"),
        )
        assertThat(result.csvRow).isEqualTo("2026-12-05 08:00:00,FIXED_28,21,LUTEAL,,,,120.0,,,,,,1.25,1.12,1.0,1.0,1.25,1.12,1.1,,true,test\n")
    }

    @Test
    fun row_withNoTime_leavesTheColumnEmpty_andReadsNoClock() {
        assertThat(WCycleCsvLogger.row(emptyMap())).isEqualTo(",".repeat(22) + "\n")
    }
}
