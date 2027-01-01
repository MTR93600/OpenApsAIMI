package app.aaps.plugins.source.libre3.staging

import app.aaps.plugins.source.libre3.staging.Libre3AutoSwitch.Decision
import kotlin.test.Test
import kotlin.test.assertEquals

/** When the second sensor may take over by itself. The switch checks its own rules after this. */
class Libre3AutoSwitchTest {

    private companion object {

        const val MINUTE = 60_000L
        const val HOUR = 60 * MINUTE
        const val START = 1_777_216_508_000L
        const val NOW = START + 11 * HOUR
    }

    /** One reading each minute for the last [minutes], the newest [newestAgo] ago. */
    private fun readings(minutes: Int, newestAgo: Long = MINUTE, mgdl: Double = 120.0) =
        (0 until minutes).map { NOW - newestAgo - it * MINUTE to mgdl }

    private fun decide(enabled: Boolean = true, hours: Int = 10, start: Long = START, readings: List<Pair<Long, Double>> = readings(20)) =
        Libre3AutoSwitch.decide(enabled, hours, start, readings, NOW)

    @Test
    fun recentReadingsAfterTheSetHoursSwitch() = assertEquals(Decision.SWITCH, decide())

    @Test
    fun offDoesNothing() = assertEquals(Decision.DISABLED, decide(enabled = false))

    @Test
    fun notBeforeTheSetHours() = assertEquals(Decision.TOO_EARLY, decide(hours = 12))

    @Test
    fun anUnknownStartNeverSwitches() = assertEquals(Decision.NO_START, decide(start = 0))

    @Test
    fun tenReadingsInTheLastHalfHourAreNeeded() {
        assertEquals(Decision.TOO_FEW_RECENT, decide(readings = readings(9)))
        assertEquals(Decision.SWITCH, decide(readings = readings(10)))
    }

    @Test
    fun aSensorThatWentSilentDoesNotSwitch() = assertEquals(Decision.STALE, decide(readings = readings(12, newestAgo = 16 * MINUTE)))

    @Test
    fun aValueAtTheLimitOfTheSensorDoesNotSwitch() = assertEquals(Decision.AT_LIMIT, decide(readings = readings(19) + (NOW to 40.0)))
}
