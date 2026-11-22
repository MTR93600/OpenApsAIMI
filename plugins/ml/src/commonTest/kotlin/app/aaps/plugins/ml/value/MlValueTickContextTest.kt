// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml.value

import app.aaps.plugins.aimilearning.history.GlucoseEntry
import app.aaps.plugins.aimilearning.history.HistoryWindow
import app.aaps.plugins.aimilearning.history.TreatmentHistory
import app.aaps.plugins.ml.MlHistorySource
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The context of an OpenAPS SMB tick sets the cap of the model: an unknown context gives no adjustment. */
class MlValueTickContextTest {

    private val now = 1_795_219_200_000L
    private val minute = 60_000L

    private class FakeHistory(var glucose: List<GlucoseEntry>) : MlHistorySource {
        override suspend fun load(window: HistoryWindow): TreatmentHistory = TreatmentHistory(glucose = glucose)
    }

    private fun TestScope.context(history: FakeHistory): MlValueTickContext {
        val context = MlValueTickContext(historySource = history, scope = backgroundScope, timeZone = { TimeZone.UTC }, logError = {})
        context.onTick(now)
        runCurrent()
        return context
    }

    @Test
    fun noRecentReadingGivesAnUnknownContext() = runTest {
        // Without readings a low of 20 minutes ago cannot be seen: the context must not be guessed.
        val context = context(FakeHistory(glucose = emptyList()))

        assertNull(context.contextAt(now, bgMgdl = 75.0, shortAvgDeltaMgdl5m = 2.0, cobG = 0.0, localHour = 14))
    }

    @Test
    fun recentReadingsGiveAKnownContext() = runTest {
        val readings = (0..24).map { GlucoseEntry(now - it * 5 * minute, 120.0) }
        val context = context(FakeHistory(glucose = readings))

        assertNotNull(context.contextAt(now, bgMgdl = 120.0, shortAvgDeltaMgdl5m = 0.0, cobG = 0.0, localHour = 14))
    }
}
