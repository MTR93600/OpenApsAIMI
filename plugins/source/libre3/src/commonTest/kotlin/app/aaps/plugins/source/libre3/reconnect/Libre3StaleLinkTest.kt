package app.aaps.plugins.source.libre3.reconnect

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
    fun anEndedWindowArmsEvenIfThePhaseWouldStillSayWarming() {
        val start = 1_700_000_000_000L
        val warmupMinutes = 60
        val armed = Libre3StaleLink.shouldArm(
            startTimeMs = start,
            nowMs = start + warmupMinutes * 60_000L,
            warmupMinutes = warmupMinutes,
            lastLifeCount = 10,
            lifeCountAgeMs = 0L,
            readingAgeMs = 0L,
        )
        assertTrue(armed)
    }

    @Test
    fun aMissingStartAndALifeCountStillInWarmupStaysOff() {
        val armed = Libre3StaleLink.shouldArm(
            startTimeMs = 0L,
            nowMs = 5_000L,
            warmupMinutes = 60,
            lastLifeCount = 10,
            lifeCountAgeMs = 20 * 60_000L,
            readingAgeMs = 61 * 60_000L,
        )
        assertFalse(armed)
    }

    @Test
    fun aMissingStartAndNoLifeCountStaysOffUntilWarmupTime() {
        val warmupMinutes = 60
        val warmupMs = warmupMinutes * 60_000L
        assertFalse(
            Libre3StaleLink.shouldArm(
                startTimeMs = 0L,
                nowMs = 5_000L,
                warmupMinutes = warmupMinutes,
                lastLifeCount = null,
                lifeCountAgeMs = 0L,
                readingAgeMs = warmupMs - 1L,
            ),
        )
        assertTrue(
            Libre3StaleLink.shouldArm(
                startTimeMs = 0L,
                nowMs = 5_000L,
                warmupMinutes = warmupMinutes,
                lastLifeCount = null,
                lifeCountAgeMs = 0L,
                readingAgeMs = warmupMs,
            ),
        )
    }

    @Test
    fun aLifeCountWindowEndsOnItsMonotonicAge() {
        val warmupMinutes = 60
        val lifeCount = 10
        val remainingMs = (warmupMinutes - lifeCount) * 60_000L
        assertFalse(
            Libre3StaleLink.shouldArm(
                startTimeMs = 0L,
                nowMs = 0L,
                warmupMinutes = warmupMinutes,
                lastLifeCount = lifeCount,
                lifeCountAgeMs = remainingMs - 1L,
                readingAgeMs = 0L,
            ),
        )
        assertTrue(
            Libre3StaleLink.shouldArm(
                startTimeMs = 0L,
                nowMs = 0L,
                warmupMinutes = warmupMinutes,
                lastLifeCount = lifeCount,
                lifeCountAgeMs = remainingMs,
                readingAgeMs = 0L,
            ),
        )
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
