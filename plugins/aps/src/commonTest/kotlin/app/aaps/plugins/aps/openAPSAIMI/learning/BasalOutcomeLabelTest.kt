package app.aaps.plugins.aps.openAPSAIMI.learning

import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The outcome label of the basal shadow model ([BasalMlDatasetParser.parseOutcome]) and the clamp
 * that must never turn a label the other way ([BasalMlDatasetParser.clampedBasalLabel]).
 */
class BasalOutcomeLabelTest {

    private val storage = InMemoryAimiStorage()
    private val csv = storage.file("basal_adaptive_records.csv")
    private val startTs = 1_700_000_000_000L
    private val stepMs = 5L * 60_000

    /** Basal 1 U/h, ISF 100 mg/dL/U everywhere. */
    private val profile = object : BasalMlDatasetParser.OutcomeProfile {
        override fun basalUph(timestampMs: Long) = 1.0
        override fun isfMgdl(timestampMs: Long) = 100.0
    }

    /** One row per 5 minutes, BG from [bgAt] (minutes since start), scale [scale], target 100. */
    private fun writeCsv(count: Int, scale: Double = 1.0, bolus: Double = 0.0, bgAt: (Int) -> Double) {
        val lines = buildList {
            add("timestamp,bg,eventualBg,basal,target,accel,duraMin,duraAvg,iob,t3cAgg,basalScale,bolusU,cobG")
            repeat(count) { i ->
                add("${startTs + i * stepMs},${bgAt(i * 5)},100.0,1.0,100.0,0.0,30,120,0.5,1.0,$scale,$bolus,0.0")
            }
        }
        storage.writeText(csv, lines.joinToString("\n") + "\n")
    }

    private fun firstLabel(): Double {
        val data = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile))
        return data.targets.first()[0]
    }

    @Test
    fun slowDriftAboveTargetAsksForMoreBasal() {
        // +2 mg/dL per 15 min: below the fast-rise limit, mean of 45..120 min well above target.
        writeCsv(60) { min -> 150.0 + min * 2.0 / 15.0 }
        assertTrue(firstLabel() > 1.0)
    }

    @Test
    fun fastRiseNeverAsksForMoreBasal() {
        // +30 mg/dL per 15 min: a meal or a rise that SMB handles. The label stays at the scale it ran at.
        writeCsv(60) { min -> 120.0 + min * 30.0 / 15.0 }
        val data = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile))
        assertEquals(1.0, data.targets.first()[0])
        assertTrue(data.stats.heldFastRise > 0)
    }

    /**
     * The limit sits at 20 mg/dL per 15 minutes, so a rise of ordinary size no longer counts as a meal.
     *
     * This test is the decision, written down. It used to fail: at the old limit of 10 a rise of this size
     * was held, and on a real 44-day corpus that rule cancelled 72 % of every request for MORE basal, which
     * left the head almost unable to learn one of its two directions.
     */
    @Test
    fun anOrdinaryRiseBelowTheLimitStillAsksForMoreBasal() {
        // +15 mg/dL per 15 min: above the old limit of 10, below the limit of 20 that is used now.
        writeCsv(60) { min -> 150.0 + min * 15.0 / 15.0 }
        val data = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile))
        assertTrue(data.targets.first()[0] > 1.0)
        assertEquals(0, data.stats.heldFastRise)
    }

    /** The limit is a parameter only so a bench can sweep it; the same rise is held at 10 and free at 20. */
    @Test
    fun theFastRiseLimitCanBeSweptByABench() {
        writeCsv(60) { min -> 150.0 + min * 15.0 / 15.0 }
        val held = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile, fastRiseMgdl = 10.0))
        assertTrue(held.stats.heldFastRise > 0)
        val free = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile, fastRiseMgdl = 20.0))
        assertEquals(0, free.stats.heldFastRise)
    }

    @Test
    fun aLowInTheWindowAsksForLessBasal() {
        writeCsv(60) { min -> if (min in 60..80) 65.0 else 110.0 }
        assertTrue(firstLabel() < 1.0)
    }

    @Test
    fun smbInTheWindowDoesNotDropTheRow() {
        // The live label drops every row with a bolus; the outcome label judges the result instead.
        writeCsv(60, bolus = 0.3) { 100.0 }
        val data = assertNotNull(BasalMlDatasetParser.parseOutcome(storage, csv, profile))
        assertTrue(data.stats.kept > 30)
    }

    @Test
    fun aLessLabelAtTheRuntimeFloorIsDroppedNotTurnedIntoMore() {
        // Scale 0.80 (runtime floor) and a low: 0.80 x 0.85 clamps to 0.85, which would be MORE.
        writeCsv(60, scale = 0.80) { min -> if (min in 60..80) 60.0 else 110.0 }
        val data = BasalMlDatasetParser.parseOutcome(storage, csv, profile)
        data?.targets?.forEach { assertTrue(it[0] <= 0.85) }
        assertTrue((data?.stats?.clampFlip ?: 1) > 0)
    }

    @Test
    fun clampNeverTurnsTheLabelAround() {
        assertNull(BasalMlDatasetParser.clampedBasalLabel(currentScale = 0.80, wanted = 0.70))
        assertNull(BasalMlDatasetParser.clampedBasalLabel(currentScale = 1.40, wanted = 1.50))
        assertEquals(0.85, BasalMlDatasetParser.clampedBasalLabel(currentScale = 0.95, wanted = 0.70))
        assertEquals(1.35, BasalMlDatasetParser.clampedBasalLabel(currentScale = 1.0, wanted = 1.60))
        assertEquals(0.90, BasalMlDatasetParser.clampedBasalLabel(currentScale = 0.80, wanted = 0.90))
        assertEquals(0.85, BasalMlDatasetParser.clampedBasalLabel(currentScale = 0.80, wanted = 0.82))
    }
}
