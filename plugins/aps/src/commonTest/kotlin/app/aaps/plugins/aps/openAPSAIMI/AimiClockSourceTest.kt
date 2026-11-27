package app.aaps.plugins.aps.openAPSAIMI

import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext

/**
 * The clock seam of a replayable tick: [AimiClockSource] behind [aimiWallClockMs].
 *
 * The clock source is one object for the whole process and other tests read the clock too, so every
 * test here puts the system clock back at the end.
 */
class AimiClockSourceTest {

    @AfterTest
    fun putTheSystemClockBack() {
        AimiClockSource.endRecording()
        AimiClockSource.stopReplay()
    }

    private fun systemMs(): Long = Clock.System.now().toEpochMilliseconds()

    /**
     * A clock that starts at 1000 and adds 5 on every read. The tests compare its values with each
     * other and not with fixed numbers: a background job left over from another test may read it too.
     */
    private fun steppingClock(): () -> Long {
        var now = 995L
        return {
            now += 5L
            now
        }
    }

    @Test
    fun `with no source set the clock is the system clock`() {
        val before = systemMs()
        val read = aimiWallClockMs()
        val after = systemMs()

        assertTrue(read in before..after, "read $read is not between $before and $after")
    }

    @Test
    fun `a source that is set is used`() {
        AimiClockSource.overrideSource = { 42L }

        assertEquals(42L, aimiWallClockMs())
        assertEquals(42L, aimiWallClockMs())
    }

    @Test
    fun `a recording returns the values in order and nothing after it ended`() {
        AimiClockSource.overrideSource = steppingClock()

        AimiClockSource.beginRecording()
        val first = aimiWallClockMs()
        val second = aimiWallClockMs()
        val third = aimiWallClockMs()
        val recorded = AimiClockSource.endRecording()

        assertTrue(first < second && second < third, "the stepping clock was not used: $first $second $third")
        assertEquals(listOf(first, second, third), recorded)

        // The source that was set before the recording is back, and its reads are not recorded.
        assertTrue(aimiWallClockMs() > third)
        assertEquals(listOf(first, second, third), recorded)
        assertEquals(emptyList<Long>(), AimiClockSource.endRecording())
    }

    @Test
    fun `a recording with no source set records the system clock`() {
        val before = systemMs()
        AimiClockSource.beginRecording()
        val read = aimiWallClockMs()
        val recorded = AimiClockSource.endRecording()
        val after = systemMs()

        assertEquals(listOf(read), recorded)
        assertTrue(read in before..after, "read $read is not between $before and $after")
        assertNull(AimiClockSource.overrideSource)
    }

    @Test
    fun `a read on another thread is not recorded`() = runTest {
        AimiClockSource.overrideSource = steppingClock()

        AimiClockSource.beginRecording()
        val first = aimiWallClockMs()
        val onOtherThread = withContext(Dispatchers.Default) { aimiWallClockMs() }
        val third = aimiWallClockMs()
        val recorded = AimiClockSource.endRecording()

        // The other thread gets a normal value from the same source.
        assertTrue(onOtherThread in (first + 1) until third, "read $onOtherThread is not between $first and $third")
        assertEquals(listOf(first, third), recorded)
    }

    @Test
    fun `a replay returns the list in order then repeats the last value and counts the extra reads`() {
        AimiClockSource.replayFrom(listOf(10L, 20L, 30L))

        assertEquals(10L, aimiWallClockMs())
        assertEquals(20L, aimiWallClockMs())
        assertEquals(30L, aimiWallClockMs())
        assertEquals(0, AimiClockSource.extraReads)

        assertEquals(30L, aimiWallClockMs())
        assertEquals(30L, aimiWallClockMs())
        assertEquals(2, AimiClockSource.extraReads)

        AimiClockSource.stopReplay()
        val before = systemMs()
        val read = aimiWallClockMs()
        val after = systemMs()
        assertTrue(read in before..after, "read $read is not between $before and $after")
        // The count of the finished replay can still be read.
        assertEquals(2, AimiClockSource.extraReads)
    }

    @Test
    fun `a replay of an empty list counts every read as extra`() {
        AimiClockSource.replayFrom(emptyList())

        val before = systemMs()
        val read = aimiWallClockMs()
        val after = systemMs()

        assertTrue(read in before..after, "read $read is not between $before and $after")
        assertEquals(1, AimiClockSource.extraReads)
    }

    @Test
    fun `an untracked read is not recorded`() {
        AimiClockSource.overrideSource = steppingClock()

        AimiClockSource.beginRecording()
        val first = aimiWallClockMs()
        val untracked = AimiClockSource.untracked { aimiWallClockMs() }
        val third = aimiWallClockMs()
        val recorded = AimiClockSource.endRecording()

        // The untracked read still gets a value from the same source.
        assertTrue(untracked in (first + 1) until third, "read $untracked is not between $first and $third")
        assertEquals(listOf(first, third), recorded)
    }

    @Test
    fun `an untracked read takes no replayed value and is not an extra read`() {
        AimiClockSource.replayFrom(listOf(10L, 20L))

        assertEquals(10L, aimiWallClockMs())
        val before = systemMs()
        val untracked = AimiClockSource.untracked { aimiWallClockMs() }
        val after = systemMs()
        assertEquals(20L, aimiWallClockMs())

        assertTrue(untracked in before..after, "read $untracked is not between $before and $after")
        assertEquals(0, AimiClockSource.extraReads)
    }

    @Test
    fun `untracked only runs the block when nothing is attached`() {
        assertEquals(7, AimiClockSource.untracked { 7 })
        assertNull(AimiClockSource.overrideSource)
    }

    @Test
    fun `a read on another thread does not take a replayed value`() = runTest {
        AimiClockSource.replayFrom(listOf(10L, 20L))

        val before = systemMs()
        val onOtherThread = withContext(Dispatchers.Default) { aimiWallClockMs() }
        val after = systemMs()

        assertTrue(onOtherThread in before..after, "read $onOtherThread is not between $before and $after")
        // At least this one: a background job left over from another test may read the clock too.
        assertTrue(AimiClockSource.otherThreadReads >= 1)
        assertEquals(10L, aimiWallClockMs())
        assertEquals(20L, aimiWallClockMs())
        assertEquals(0, AimiClockSource.extraReads)
    }
}
