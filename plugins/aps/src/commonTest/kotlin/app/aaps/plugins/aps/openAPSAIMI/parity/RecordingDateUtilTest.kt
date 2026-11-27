package app.aaps.plugins.aps.openAPSAIMI.parity

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * [RecordingDateUtil] must give the value of the real clock unchanged, and must keep the values
 * the tick thread got, in order, while a tick is recorded.
 */
class RecordingDateUtilTest {

    @Test
    fun withNoOpenTickNothingIsKept() {
        val log = AimiReadLog()
        val clock = SteppingDateUtil(500L)
        val recording = RecordingDateUtil(clock, log)

        assertEquals(500L, recording.now())
        assertEquals(501L, recording.now())

        assertEquals(2, clock.nowReads)
        assertTrue(log.endTick().dateUtilReads.isEmpty())
    }

    @Test
    fun theValuesOfTheTickThreadAreKeptInOrder() {
        val log = AimiReadLog()
        val clock = SteppingDateUtil(500L)
        val recording = RecordingDateUtil(clock, log)

        log.begin()
        val first = recording.now()
        val second = recording.now()
        val third = recording.now()
        val tick = log.endTick()

        assertEquals(listOf(500L, 501L, 502L), listOf(first, second, third))
        assertEquals(listOf(500L, 501L, 502L), tick.dateUtilReads)
        assertEquals(3, clock.nowReads)
        assertTrue(tick.reads.isEmpty())
    }

    @Test
    fun aReadOfAnotherThreadGetsItsValueAndIsNotKept() = runTest {
        val log = AimiReadLog()
        val recording = RecordingDateUtil(SteppingDateUtil(500L), log)

        log.begin()
        val onTickThread = recording.now()
        val onOtherThread = withContext(Dispatchers.Default) { recording.now() }
        val tick = log.endTick()

        assertEquals(500L, onTickThread)
        assertEquals(501L, onOtherThread)
        assertEquals(listOf(500L), tick.dateUtilReads)
    }

    @Test
    fun aNewTickStartsWithAnEmptyList() {
        val log = AimiReadLog()
        val recording = RecordingDateUtil(SteppingDateUtil(500L), log)

        log.begin()
        recording.now()
        log.begin()
        recording.now()

        assertEquals(listOf(501L), log.endTick().dateUtilReads)
        recording.now()
        assertTrue(log.endTick().dateUtilReads.isEmpty())
    }

    @Test
    fun anotherFunctionIsPassedOnAndNotKept() {
        val log = AimiReadLog()
        val recording = RecordingDateUtil(SteppingDateUtil(500L), log)

        log.begin()
        val text = recording.dateString(42L)

        assertEquals("date of 42", text)
        assertTrue(log.endTick().dateUtilReads.isEmpty())
    }
}
