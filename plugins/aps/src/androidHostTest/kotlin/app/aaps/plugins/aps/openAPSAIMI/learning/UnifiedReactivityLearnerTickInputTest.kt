package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStorage
import app.aaps.shared.tests.TestBase
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test
import org.mockito.Mock
import org.mockito.kotlin.any
import org.mockito.kotlin.verifyNoInteractions
import org.mockito.kotlin.whenever

/**
 * [UnifiedReactivityLearner.tickInput] is what a tick gets in place of the learner. It must give
 * the same factor as the learner at every hour, must not change when the learner learns later, and
 * taking it must read nothing.
 */
class UnifiedReactivityLearnerTickInputTest : TestBase() {

    @Mock lateinit var persistenceLayer: PersistenceLayer
    @Mock lateinit var dateUtil: DateUtil
    @Mock lateinit var preferences: Preferences
    @Mock lateinit var storage: AimiStorage

    private val storedState = """
        {"globalFactor":0.83,"shortTermFactor":1.17,"lastAnalysisTime":1699999000000,"lastShortAnalysisTime":1699999600000,
         "lastSeenHypoBurdenPct":0.0,
         "segmentFactors":{"NIGHT_0_6":0.61,"MORNING_6_11":0.79,"MIDDAY_11_16":1.13,"EVENING_16_24":1.37}}
    """.trimIndent()

    private fun buildLearner(stored: String? = null): UnifiedReactivityLearner {
        val path = AimiPath("test-unified-reactivity")
        whenever(storage.file(any())).thenReturn(path)
        if (stored != null) {
            whenever(storage.exists(path)).thenReturn(true)
            whenever(storage.canRead(path)).thenReturn(true)
            whenever(storage.readText(path)).thenReturn(stored)
        }
        return UnifiedReactivityLearner(
            persistenceLayer = persistenceLayer,
            dateUtil = dateUtil,
            preferences = preferences,
            log = aapsLogger,
            storage = storage,
        )
    }

    /** A two hour window with a low in it: the short-term factor goes down. */
    private val windowWithLow = UnifiedReactivityLearner.GlycemicPerformance(
        tir70_180 = 80.0, tir70_140 = 60.0, tir140_180 = 20.0, tir180_250 = 0.0, tir_above_250 = 0.0, tir_above_180 = 0.0,
        hypo_count = 1, tir_below_70 = 20.0, cv_percent = 20.0, crossing_count = 0, mean_bg = 100.0, total_readings = 24,
    )

    @Test
    fun `a new learner gives the neutral input`() {
        assertThat(buildLearner().tickInput()).isEqualTo(AimiReactivityInput.neutral())
    }

    @Test
    fun `the input gives the factor of the learner at every hour, bit for bit`() {
        val learner = buildLearner(storedState)
        val input = learner.tickInput()

        assertThat(input.globalFactor).isEqualTo(0.83)
        assertThat(input.shortTermFactor).isEqualTo(1.17)
        assertThat(input.segmentFactors).containsExactly(
            ReactivityDaypart.NIGHT_0_6, 0.61,
            ReactivityDaypart.MORNING_6_11, 0.79,
            ReactivityDaypart.MIDDAY_11_16, 1.13,
            ReactivityDaypart.EVENING_16_24, 1.37,
        )
        for (hour in 0..23) {
            assertThat(input.combinedFactor(hour).toRawBits()).isEqualTo(learner.getCombinedFactor(hour).toRawBits())
        }
    }

    @Test
    fun `the input carries the night alert of the learner`() {
        val learner = buildLearner(storedState)
        learner.nightHeartRateAlert = true
        val input = learner.tickInput()

        assertThat(input.nightHeartRateAlert).isTrue()
        for (hour in 0..23) {
            assertThat(input.combinedFactor(hour).toRawBits()).isEqualTo(learner.getCombinedFactor(hour).toRawBits())
        }
        // The alert is in the factor: the stored short-term factor is not neutral.
        assertThat(input.combinedFactor(9)).isNotEqualTo(input.copy(nightHeartRateAlert = false).combinedFactor(9))
    }

    @Test
    fun `an input taken before the learner learns does not change`() {
        val learner = buildLearner(storedState)
        val before = learner.tickInput()
        val copyOfBefore = before.copy()

        learner.computeShortTermAdjustment(windowWithLow)
        learner.nightHeartRateAlert = true

        assertThat(learner.shortTermFactor).isLessThan(1.17)
        assertThat(before).isEqualTo(copyOfBefore)
        assertThat(before.combinedFactor(9)).isNotEqualTo(learner.getCombinedFactor(9))
        // The next input sees what the learner learned.
        assertThat(learner.tickInput().combinedFactor(9).toRawBits()).isEqualTo(learner.getCombinedFactor(9).toRawBits())
    }

    @Test
    fun `taking the input reads no clock and no database`() {
        val learner = buildLearner(storedState)

        learner.tickInput()

        verifyNoInteractions(persistenceLayer)
        verifyNoInteractions(dateUtil)
    }
}
