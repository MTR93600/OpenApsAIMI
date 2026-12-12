package app.aaps.plugins.source

import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DexcomG6SensorChangeTest {

    private val now = 1_700_000_000_000L

    @Test
    fun theSessionStartIsMovedOntoThePhoneClock() {
        // The session started one hour before the transmitter time of this link.
        val start = DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = 13_600L), now, loggedAtMs = 0L)
        assertEquals(now - 3_600_000L, start)
    }

    @Test
    fun theSameSessionIsWrittenOnlyOnce() {
        val first = DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = 13_600L), now, loggedAtMs = 0L)!!
        // The next link estimates the same start a few seconds apart.
        assertNull(DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = 13_903L), now + 300_000L, loggedAtMs = first))
        // A new session, days later, is written.
        val later = now + 11L * 24L * 3_600_000L
        assertEquals(later - 60_000L, DexcomG6SensorChange.startToLog(snapshot(start = 20_000L, tx = 20_060L), later, loggedAtMs = first))
    }

    @Test
    fun noSessionNoClockAFutureOrAVeryOldStartWritesNothing() {
        assertNull(DexcomG6SensorChange.startToLog(null, now, 0L))
        assertNull(DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = 13_600L, session = false), now, 0L))
        assertNull(DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = null), now, 0L))
        assertNull(DexcomG6SensorChange.startToLog(snapshot(start = 20_000L, tx = 13_600L), now, 0L))
        // Older than the 10-day life plus the margin.
        val thirteenDays = 13L * 24L * 3_600L
        assertNull(DexcomG6SensorChange.startToLog(snapshot(start = 10_000L, tx = 10_000L + thirteenDays), now, 0L))
    }

    @Test
    fun anubisWarmsUpForFiftyMinutes() {
        assertEquals(50L * 60L, dexcomG6WarmupSeconds(anubis = true))
        assertEquals(2L * 60L * 60L, dexcomG6WarmupSeconds(anubis = false))
        val warming = snapshot(start = 10_000L, tx = 10_600L).copy(inWarmup = true, anubis = true)
        // 50 minutes minus the 10 that passed.
        assertEquals(40L * 60L * 1000L, dexcomG6RemainingMs(warming))
        assertEquals(50L * 60L * 1000L, dexcomG6Screen(warming, "8ABCDE", running = true).warmupTotalMs)
    }

    private fun snapshot(start: Long, tx: Long?, session: Boolean = true) = G6StatusSnapshot(
        phase = G6SessionPhase.CLOSED,
        model = G6TransmitterModel.G6,
        transmitterId = "8ABCDE",
        slot = 2,
        transmitterTimeDexSeconds = tx,
        sessionStartDexSeconds = start,
        hasSensorSession = session,
        effectiveSensorLifeDays = 10,
    )
}
