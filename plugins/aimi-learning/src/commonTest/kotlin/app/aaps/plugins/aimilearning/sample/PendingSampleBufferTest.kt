// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.sample

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PendingSampleBufferTest {

    private val minute = 60_000L
    private val t0 = 1_700_000_000_000L

    @Test
    fun outcome_is_the_reading_closest_to_thirty_minutes() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "tick")
        buffer.offerReading(t0 + 20 * minute, 150.0)
        buffer.offerReading(t0 + 29 * minute, 160.0)
        buffer.offerReading(t0 + 35 * minute, 170.0)

        val out = buffer.drainResolved(t0 + 46 * minute).single()
        assertEquals(160.0, out.outcomeBgMgdl)
        assertEquals(t0 + 29 * minute, out.outcomeTimestampMs)
    }

    @Test
    fun on_a_tie_the_earlier_reading_wins() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "tick")
        buffer.offerReading(t0 + 25 * minute, 140.0)
        buffer.offerReading(t0 + 35 * minute, 180.0)

        assertEquals(140.0, buffer.drainResolved(t0 + 46 * minute).single().outcomeBgMgdl)
    }

    @Test
    fun a_reading_outside_twenty_to_forty_five_minutes_is_never_the_outcome() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "tick")
        buffer.offerReading(t0 + 19 * minute, 150.0)
        buffer.offerReading(t0 + 46 * minute, 150.0)

        val out = buffer.drainResolved(t0 + 50 * minute).single()
        assertNull(out.outcomeBgMgdl)
        assertNull(out.outcomeTimestampMs)
    }

    @Test
    fun a_tick_waits_until_its_window_is_closed() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "tick")

        assertTrue(buffer.drainResolved(t0 + 45 * minute).isEmpty())
        assertEquals(1, buffer.drainResolved(t0 + 45 * minute + 1).size)
        assertEquals(0, buffer.size)
    }

    @Test
    fun final_smb_is_linked_by_timestamp_and_zero_is_kept() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "a")
        buffer.add(t0 + 5 * minute, "b")
        buffer.setFinalSmb(t0, 0.0)
        buffer.setFinalSmb(t0 + 99 * minute, 1.0) // unknown tick: ignored

        val out = buffer.drainResolved(t0 + 60 * minute)
        assertEquals(0.0, out[0].finalSmbU)
        assertNull(out[1].finalSmbU)
    }

    @Test
    fun a_reading_that_is_not_a_real_bg_is_ignored() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "tick")
        buffer.offerReading(t0 + 30 * minute, Double.NaN)
        buffer.offerReading(t0 + 30 * minute, 0.0)

        assertNull(buffer.drainResolved(t0 + 46 * minute).single().outcomeBgMgdl)
    }

    @Test
    fun when_full_the_oldest_tick_is_dropped_and_counted() {
        val buffer = PendingSampleBuffer<Int>(capacity = 2)
        buffer.add(t0, 1)
        buffer.add(t0 + 5 * minute, 2)
        buffer.add(t0 + 10 * minute, 3)

        assertEquals(1L, buffer.droppedCount)
        assertEquals(listOf(2, 3), buffer.drainResolved(t0 + 99 * minute).map { it.payload })
    }

    @Test
    fun the_same_tick_is_added_once() {
        val buffer = PendingSampleBuffer<String>()
        buffer.add(t0, "first")
        buffer.add(t0, "second")

        assertEquals(listOf("first"), buffer.drainResolved(t0 + 46 * minute).map { it.payload })
    }
}
