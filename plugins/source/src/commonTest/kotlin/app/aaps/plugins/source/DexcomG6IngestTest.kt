package app.aaps.plugins.source

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.dexcomg6.G6CalibrationState
import app.aaps.plugins.dexcomg6.G6GlucosePoint
import app.aaps.plugins.dexcomg6.G6SessionPhase
import app.aaps.plugins.dexcomg6.G6StatusSnapshot
import app.aaps.plugins.dexcomg6.G6TransmitterModel
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DexcomG6IngestTest {

    @BeforeTest
    fun reset() = DexcomG6Ingest.clearForTests()

    @Test
    fun liveReadingUsesTheTransmitterClockAndTheNativeSource() {
        val now = 1_700_000_000_000L
        val gv = DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 12), snapshot(tx = 10_000L), now)
        assertEquals(now - 300_000L, gv?.timestamp)
        assertEquals(204.0, gv?.value)
        assertEquals(TrendArrow.FORTY_FIVE_UP, gv?.trendArrow)
        assertEquals(SourceSensor.DEXCOM_G6_NATIVE, gv?.sourceSensor)
    }

    @Test
    fun theSameDexTimeAndANearWallTimeAreDropped() {
        val now = 1_700_000_000_000L
        val snap = snapshot(tx = 10_000L)
        assertEquals(204.0, DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snap, now)?.value)
        assertNull(DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 180, trend = 0), snap, now))
        assertNull(DexcomG6Ingest.take(point(dex = 9_500L, mgdl = 190, trend = 0), snap, now))
    }

    @Test
    fun backfillOlderThanFourMinutesIsKeptAfterTheLivePoint() {
        val now = 1_700_000_000_000L
        val snap = snapshot(tx = 10_000L)
        val live = DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snap, now)
        val older = DexcomG6Ingest.take(point(dex = 9_400L, mgdl = 198, trend = -10), snap, now)
        assertEquals(204.0, live?.value)
        assertEquals(198.0, older?.value)
        assertEquals(TrendArrow.FORTY_FIVE_DOWN, older?.trendArrow)
        assertEquals(live!!.timestamp - 300_000L, older?.timestamp)
    }

    @Test
    fun warmupAndAMissingValueAndABadClockAreDropped() {
        val now = 1_700_000_000_000L
        assertNull(DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0, state = 2), snapshot(tx = 10_000L), now))
        assertNull(DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snapshot(tx = 10_000L, inWarmup = true), now))
        assertNull(DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snapshot(tx = null), now))
        assertNull(DexcomG6Ingest.take(point(dex = 0L, mgdl = 204, trend = 0), snapshot(tx = 30_000L), now))
        assertNull(DexcomG6Ingest.take(point(dex = 20_000L, mgdl = 204, trend = 0), snapshot(tx = 10_000L), now))
    }

    @Test
    fun aDisplayOnlyValueIsNotSentToAaps() {
        // A value made by a calibration: for the loop it would look like a real step in glucose.
        val displayOnly = point(dex = 9_700L, mgdl = 88, trend = 0, displayOnly = true)
        val gv = DexcomG6Ingest.take(displayOnly, snapshot(tx = 10_000L), 1_700_000_000_000L)
        assertNull(gv)
        assertTrue(DexcomG6Ingest.isDisplayOnlyValue(displayOnly))
        // It does not reserve the slot either: the next real reading of that time is stored.
        val real = DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 90, trend = 0), snapshot(tx = 10_000L), 1_700_000_000_000L)
        assertEquals(90.0, real?.value)
    }

    @Test
    fun aSeededTimestampBlocksARestartDuplicate() {
        val now = 1_700_000_000_000L
        val wall = DexcomG6Ingest.wallClockMs(9_700L, 10_000L, now)!!
        DexcomG6Ingest.seed(listOf(wall))
        assertNull(DexcomG6Ingest.take(point(dex = 9_800L, mgdl = 110, trend = 0), snapshot(tx = 10_000L), now))
    }

    @Test
    fun aReleasedReservationCanBeTakenAgain() {
        val now = 1_700_000_000_000L
        val snap = snapshot(tx = 10_000L)
        val pending = DexcomG6Ingest.hold(point(dex = 9_700L, mgdl = 204, trend = 0), snap, now)
        assertEquals(204.0, pending?.reading?.value)
        assertNull(DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snap, now))
        DexcomG6Ingest.release(pending!!)
        assertEquals(204.0, DexcomG6Ingest.take(point(dex = 9_700L, mgdl = 204, trend = 0), snap, now)?.value)
    }

    @Test
    fun aLowercaseTransmitterIdIsNormalizedAndTheSettingChecksSixCharacters() {
        assertEquals("8ABCDE", normalizedG6TransmitterId(" 8abcde "))
        val validator = app.aaps.plugins.source.keys.DexcomG6StringKey.TransmitterId.validator
        assertTrue(validator.validate("8abcde").isValid)
        assertTrue(validator.validate("").isValid)
        assertTrue(!validator.validate("8ABCD").isValid)
        assertTrue(!validator.validate("8ABCDE!").isValid)
    }

    @Test
    fun trendStepsMatchTheSharedDexcomThresholds() {
        assertEquals(TrendArrow.NONE, DexcomG6Ingest.trendArrow(null))
        assertEquals(TrendArrow.DOUBLE_UP, DexcomG6Ingest.trendArrow(3.0))
        assertEquals(TrendArrow.SINGLE_UP, DexcomG6Ingest.trendArrow(2.0))
        assertEquals(TrendArrow.FORTY_FIVE_UP, DexcomG6Ingest.trendArrow(1.0))
        assertEquals(TrendArrow.FLAT, DexcomG6Ingest.trendArrow(0.0))
        assertEquals(TrendArrow.FORTY_FIVE_DOWN, DexcomG6Ingest.trendArrow(-1.0))
        assertEquals(TrendArrow.SINGLE_DOWN, DexcomG6Ingest.trendArrow(-2.0))
        assertEquals(TrendArrow.DOUBLE_DOWN, DexcomG6Ingest.trendArrow(-3.0))
    }

    private fun point(
        dex: Long,
        mgdl: Int,
        trend: Int,
        state: Int = 6,
        displayOnly: Boolean = false,
    ) = G6GlucosePoint(
        timestampDexSeconds = dex,
        displayOnly = displayOnly,
        rawMgDl = mgdl,
        state = G6CalibrationState(state),
        trend = trend,
    )

    private fun snapshot(tx: Long?, inWarmup: Boolean = false) = G6StatusSnapshot(
        phase = G6SessionPhase.CLOSED,
        model = G6TransmitterModel.G6,
        transmitterId = "8ABCDE",
        slot = 2,
        transmitterTimeDexSeconds = tx,
        inWarmup = inWarmup,
        hasSensorSession = true,
    )
}
