package app.aaps.plugins.aps.openAPSAIMI.wcycle

import com.google.common.truth.Truth.assertThat
import kotlinx.datetime.LocalDate
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.mock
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

    @Test
    fun csvWriteFailure_doesNotChangeTheDose() {
        val facade = facade(writeOk = false)
        val result = facade.infoAndLog(today, emptyMap())
        assertThat(result.basalMultiplier).isEqualTo(1.25)
        assertThat(result.smbMultiplier).isEqualTo(1.12)
        assertThat(result.icMultiplier).isEqualTo(1.15)
        assertThat(result.isfMultiplier).isEqualTo(0.85)
        assertThat(result.reason).endsWith("| CSV FAIL")
    }

    @Test
    fun csvWriteOk_returnsTheInfoAsItIs() {
        assertThat(facade(writeOk = true).infoAndLog(today, emptyMap())).isEqualTo(info)
    }

    private fun facade(writeOk: Boolean): WCycleFacade {
        val adjuster = mock<WCycleAdjuster>()
        whenever(adjuster.getInfo(today)).thenReturn(info)
        val logger = mock<WCycleCsvLogger>()
        whenever(logger.append(any())).thenReturn(writeOk)
        return WCycleFacade(adjuster, logger)
    }
}
