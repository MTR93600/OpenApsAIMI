package app.aaps.plugins.dexcomg6

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class G6SensorCodeAndLogTest {

    @Test
    fun knownCodesShareParametersAndUnknownCodesAreRejected() {
        val a = G6SensorCode.parse("5915")!!
        val b = G6SensorCode.parse("9759")!!
        assertEquals(3100, a.parameter1)
        assertEquals(3600, a.parameter2)
        assertEquals(a.parameter1, b.parameter1)
        assertTrue(a.carriesParameters)
        assertEquals(G6SensorCode.NONE, G6SensorCode.parse("0000"))
        assertEquals(G6SensorCode.NONE, G6SensorCode.parse(null))
        assertFalse(G6SensorCode.NONE.carriesParameters)
        assertNull(G6SensorCode.parse("1234"))
        assertNull(G6SensorCode.parse(""))
    }

    @Test
    fun sensorLifeIsTenDaysOnStockAndClampedOnAnubis() {
        assertEquals(10, G6SensorLife.effectiveDays(null, 40))
        assertEquals(10, G6SensorLife.effectiveDays(90, 40))
        assertEquals(40, G6SensorLife.effectiveDays(180, 40))
        assertEquals(10, G6SensorLife.effectiveDays(180, 1))
        assertEquals(60, G6SensorLife.effectiveDays(180, 90))
        assertFalse(G6SensorLife.isAnubis(112))
        assertTrue(G6SensorLife.isAnubis(180))
    }

    @Test
    fun commLogKeepsLinesOldestFirst() {
        val log = G6CommLog()
        log.add(1_000L, "INFO", "first")
        log.add(2_000L, "WARN", "second")
        val lines = log.lines(3_000L)
        assertEquals(listOf("first", "second"), lines.map { it.text })
        assertEquals("WARN", lines.last().level)
    }

    @Test
    fun commLogDropsLinesOlderThanOneDay() {
        val log = G6CommLog()
        log.add(0L, "INFO", "old")
        log.add(G6CommLog.MAX_AGE_MS, "INFO", "new")
        assertEquals(listOf("old", "new"), log.lines(G6CommLog.MAX_AGE_MS).map { it.text })
        assertEquals(listOf("new"), log.lines(G6CommLog.MAX_AGE_MS + 1L).map { it.text })
    }

    @Test
    fun commLogNeverKeepsMoreThanTheLimit() {
        val log = G6CommLog(maxLines = 3)
        for (i in 1..5) log.add(i.toLong(), "DEBUG", "line $i")
        assertEquals(listOf("line 3", "line 4", "line 5"), log.lines(6L).map { it.text })
    }

    @Test
    fun commLogClearForgetsEverything() {
        val log = G6CommLog()
        log.add(1L, "INFO", "a")
        log.clear()
        assertTrue(log.lines(2L).isEmpty())
    }

    @Test
    fun commandQueueSupersedesAndDropsAStaleCalibration() {
        val queue = G6CommandQueue()
        queue.enqueue(G6Command.StartSensor(1, 2, G6SensorCode.NONE), queuedAtMs = 0)
        queue.enqueue(G6Command.StartSensor(9, 9, G6SensorCode.NONE), queuedAtMs = 0)
        queue.enqueue(G6Command.Calibrate(100, 1, measuredAtMs = 0), queuedAtMs = 0, notifyIfUndelivered = true)
        val now = G6CommandQueue.STALE_CALIBRATION_MS + 1L
        val dropped = queue.dequeue(now)
        assertTrue(dropped.second.single().command is G6Command.Calibrate)
        val start = dropped.first as G6Command.StartSensor
        assertEquals(9L, start.startDexSeconds)
        assertNull(queue.dequeue(now).first)
    }

    @Test
    fun aCalibrationInTheFutureIsExpiredAndACommandIsDelayed() {
        val queue = G6CommandQueue()
        val now = 1_000_000L
        queue.enqueue(
            G6Command.Calibrate(80, 1, measuredAtMs = now + G6CommandQueue.CLOCK_SET_BACK_MS + 1L),
            queuedAtMs = now,
        )
        val expired = queue.dequeue(now)
        assertTrue(expired.second.isNotEmpty())
        assertNull(expired.first)

        queue.enqueue(
            G6Command.StopSensor(1),
            queuedAtMs = now - G6CommandQueue.DELAYED_MS - 1L,
            notifyIfUndelivered = true,
        )
        assertEquals(1, queue.delayed(now).size)
    }
}
