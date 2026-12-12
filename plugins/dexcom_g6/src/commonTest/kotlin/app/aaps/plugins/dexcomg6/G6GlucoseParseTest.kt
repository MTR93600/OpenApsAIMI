package app.aaps.plugins.dexcomg6

import app.aaps.plugins.dexcomg6.parse.G6Messages
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class G6GlucoseParseTest {

    @Test
    fun publishedGlucoseRecords() {
        val first = G6Messages.parseGlucoseRx("3100680a00008a715700cc0006ffc42a".g6Hex())!!
        assertEquals(0, first.status)
        assertEquals(2664L, first.sequence)
        assertEquals(5730698L, first.point.timestampDexSeconds)
        assertFalse(first.point.displayOnly)
        assertEquals(204, first.point.rawMgDl)
        assertEquals(6, first.point.state.raw)
        assertEquals(-1, first.point.trend)
        assertEquals(204, first.point.mgDl)
        assertEquals(-1 / 10.0, first.point.rateMgDlPerMinute)
        assertEquals(G6TrendArrow.FLAT, first.point.arrow)

        val negative = G6Messages.parseGlucoseRx("31006f0a0000be7957007a0006e4818d".g6Hex())!!
        assertEquals(2671L, negative.sequence)
        assertEquals(122, negative.point.rawMgDl)
        assertEquals(-28, negative.point.trend)

        val display = G6Messages.parseGlucoseRx("3100700a0000f17a5700584006e3cee9".g6Hex())!!
        assertTrue(display.point.displayOnly)
        assertEquals(88, display.point.rawMgDl)
        assertEquals(88, display.point.mgDl)

        val old = G6Messages.parseGlucoseRx("3100aa00000095a078008b00060a8b34".g6Hex())!!
        assertEquals(170L, old.sequence)
        assertEquals(139, old.point.rawMgDl)
        assertEquals(10, old.point.trend)

        val zero = G6Messages.parseGlucoseRx("3100000000008eb14d00820006f6a038".g6Hex())!!
        assertEquals(0L, zero.sequence)
        assertEquals(130, zero.point.rawMgDl)
        assertEquals(-10, zero.point.trend)
    }

    @Test
    fun sensorStateWithholdsOrKeepsTheValue() {
        assertTrue(G6CalibrationState(6).hasReliableGlucose)
        assertFalse(G6CalibrationState(6).needsCalibration)
        assertTrue(G6CalibrationState(2).isInWarmup)
        assertFalse(G6CalibrationState(2).hasReliableGlucose)
        assertTrue(G6CalibrationState(1).isStopped)
        for (raw in listOf(11, 12, 15, 16, 17)) {
            assertTrue(G6CalibrationState(raw).isSensorFailed)
            assertFalse(G6CalibrationState(raw).hasReliableGlucose)
        }
        for (raw in listOf(7, 14)) {
            assertTrue(G6CalibrationState(raw).needsCalibration)
            assertTrue(G6CalibrationState(raw).hasReliableGlucose)
        }
        for (raw in listOf(4, 5)) {
            assertTrue(G6CalibrationState(raw).needsCalibration)
            assertFalse(G6CalibrationState(raw).hasReliableGlucose)
        }
        val unknown = G6CalibrationState(200)
        assertFalse(unknown.hasReliableGlucose)
        assertFalse(unknown.isSensorFailed)
        assertFalse(unknown.needsCalibration)
    }

    @Test
    fun glucoseIsClampedAndTrendSentinelsHaveNoArrow() {
        val high = point(raw = 401, state = 6, trend = 30)
        assertEquals(400, high.mgDl)
        assertEquals(G6TrendArrow.UP_UP_UP, high.arrow)
        assertEquals(G6TrendArrow.UP_UP, point(raw = 100, state = 6, trend = 20).arrow)
        val low = point(raw = 39, state = 6, trend = 0)
        assertEquals(40, low.mgDl)
        assertNull(point(raw = 38, state = 6, trend = 0).mgDl)
        assertNull(point(raw = 100, state = 2, trend = 0).mgDl)
        assertNull(point(raw = 100, state = 6, trend = 127).rateMgDlPerMinute)
        assertNull(point(raw = 100, state = 6, trend = -128).arrow)
        assertEquals(G6TrendArrow.DOWN, G6TrendArrow.fromRate(-1.0))
        assertEquals(G6TrendArrow.DOWN_DOWN_DOWN, G6TrendArrow.fromRate(-3.0))
        assertNull(G6TrendArrow.fromRate(8.1))
        assertNull(G6TrendArrow.fromRate(null))
    }

    @Test
    fun backfillFramesYieldTheGlucoseAfterTheHeader() {
        val record = "8a715700cc0006ff".g6Hex()
        val frame = byteArrayOf(1, 0, 0, 0, 0, 0) + record
        val assembler = G6BackfillAssembler()
        assembler.append(frame)
        assembler.append(byteArrayOf(0, 0))
        assertEquals(1, assembler.frameCount)
        assertEquals(14, assembler.byteCount)
        assertEquals(0, assembler.identifier)
        val points = assembler.glucose()
        assertEquals(1, points.size)
        assertEquals(204, points[0].rawMgDl)
    }

    @Test
    fun frameOneStartsANewBufferAndAFrameOutOfOrderIsDropped() {
        val record = "8a715700cc0006ff".g6Hex()
        val assembler = G6BackfillAssembler()
        // Frame 2 before any frame 1: dropped.
        assembler.append(byteArrayOf(2, 5) + record)
        assertEquals(0, assembler.frameCount)
        assembler.append(byteArrayOf(1, 5, 0, 0, 0, 0) + record)
        assembler.append(byteArrayOf(3, 5) + record)
        assertEquals(1, assembler.frameCount)
        assembler.append(byteArrayOf(2, 9) + record)
        assertEquals(1, assembler.frameCount)
        assembler.append(byteArrayOf(2, 5) + record)
        assertEquals(2, assembler.frameCount)
        assertEquals(5, assembler.identifier)
        // A new frame 1 starts again.
        assembler.append(byteArrayOf(1, 6, 0, 0, 0, 0) + record)
        assertEquals(1, assembler.frameCount)
        assertEquals(6, assembler.identifier)
    }

    private fun point(raw: Int, state: Int, trend: Int): G6GlucosePoint =
        G6GlucosePoint(0, displayOnly = false, rawMgDl = raw, state = G6CalibrationState(state), trend = trend)
}
