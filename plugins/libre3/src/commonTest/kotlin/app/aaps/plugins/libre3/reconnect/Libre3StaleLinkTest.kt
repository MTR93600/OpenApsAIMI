package app.aaps.plugins.libre3.reconnect

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * A link that stays up and sends nothing. Time moves only when the test says
 * so, on a monotonic source, not on the wall clock.
 */
class Libre3StaleLinkTest {

    private class FakeTime : TimeSource {
        var nowMs: Long = 0L
        override fun markNow(): TimeMark = Mark(nowMs)

        private inner class Mark(private val atMs: Long) : TimeMark {
            override fun elapsedNow(): Duration = (nowMs - atMs).milliseconds
            override fun plus(duration: Duration): TimeMark = Mark(atMs + duration.inWholeMilliseconds)
        }
    }

    @Test
    fun limitMatchesFiveMinutes() {
        assertEquals(5L * 60L * 1000L, Libre3StaleLink.LIMIT_MS)
    }

    @Test
    fun pairingAndHandshakeNeverDrop() {
        val time = FakeTime()
        val link = Libre3StaleLink(time)
        time.nowMs += 11 * 60_000L
        assertFalse(link.shouldDrop())
    }

    @Test
    fun justUnderFiveMinutesOfSilenceStaysUp() {
        val time = FakeTime()
        val link = Libre3StaleLink(time)
        link.startStreaming()
        time.nowMs = Libre3StaleLink.LIMIT_MS - 1L
        assertFalse(link.shouldDrop())
    }

    @Test
    fun fiveMinutesOfSilenceDrops() {
        val time = FakeTime()
        val link = Libre3StaleLink(time)
        link.startStreaming()
        time.nowMs = Libre3StaleLink.LIMIT_MS
        assertTrue(link.shouldDrop())
    }

    @Test
    fun aPacketResetsTheWait() {
        val time = FakeTime()
        val link = Libre3StaleLink(time)
        link.startStreaming()
        time.nowMs = 4 * 60_000L
        link.onPacket()
        time.nowMs += Libre3StaleLink.LIMIT_MS - 1L
        assertFalse(link.shouldDrop())
        time.nowMs += 1L
        assertTrue(link.shouldDrop())
    }
}
