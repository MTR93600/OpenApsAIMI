package app.aaps.plugins.libre3.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * A link that stays up and sends nothing. The clock is fake, so the five minutes
 * do not really pass.
 */
class Libre3StaleLinkTest {

    private class FakeClock(var nowMs: Long) : Clock {
        override fun now(): Instant = Instant.fromEpochMilliseconds(nowMs)
    }

    @Test
    fun limitMatchesFiveMinutes() {
        assertEquals(5L * 60L * 1000L, Libre3StaleLink.LIMIT_MS)
    }

    @Test
    fun pairingAndHandshakeNeverDrop() {
        val clock = FakeClock(1_000L)
        val link = Libre3StaleLink(clock)
        clock.nowMs += 11 * 60_000L
        assertFalse(link.shouldDrop(connected = true))
    }

    @Test
    fun aPacketBeforeTheReadLoopDoesNotStartTheWait() {
        val clock = FakeClock(0L)
        val link = Libre3StaleLink(clock)
        link.onPacket()
        clock.nowMs = 11 * 60_000L
        assertFalse(link.shouldDrop(connected = true))
    }

    @Test
    fun justUnderFiveMinutesOfSilenceStaysUp() {
        val clock = FakeClock(0L)
        val link = Libre3StaleLink(clock)
        link.startStreaming()
        clock.nowMs = Libre3StaleLink.LIMIT_MS - 1L
        assertFalse(link.shouldDrop(connected = true))
    }

    @Test
    fun fiveMinutesOfSilenceOnAConnectedLinkDrops() {
        val clock = FakeClock(0L)
        val link = Libre3StaleLink(clock)
        link.startStreaming()
        clock.nowMs = Libre3StaleLink.LIMIT_MS
        assertTrue(link.shouldDrop(connected = true))
    }

    @Test
    fun aLinkThatIsAlreadyDownIsNotThisCheck() {
        val clock = FakeClock(0L)
        val link = Libre3StaleLink(clock)
        link.startStreaming()
        clock.nowMs = 11 * 60_000L
        assertFalse(link.shouldDrop(connected = false))
    }

    @Test
    fun aHealthPacketDuringWarmupResetsTheWait() {
        val clock = FakeClock(0L)
        val link = Libre3StaleLink(clock)
        link.startStreaming()
        clock.nowMs = 4 * 60_000L
        link.onPacket()
        clock.nowMs += Libre3StaleLink.LIMIT_MS - 1L
        assertFalse(link.shouldDrop(connected = true))
        clock.nowMs += 1L
        assertTrue(link.shouldDrop(connected = true))
    }
}
