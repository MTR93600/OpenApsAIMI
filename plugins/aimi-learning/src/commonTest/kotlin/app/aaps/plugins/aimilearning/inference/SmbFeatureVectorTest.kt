// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.aimilearning.inference

import app.aaps.plugins.aimilearning.schema.SmbFeatureSchemaV1
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The `aimi-smb-core-v1` input of a RESIDUAL model, on SYNTHETIC values only. */
class SmbFeatureVectorTest {

    /** Every value inside its domain and different from its neutral value, so each position can be checked. */
    private val tick = SmbTickValues(
        bgMgdl = 150.0,
        deltaMgdl5m = 3.0,
        shortAvgDeltaMgdl5m = 2.5,
        longAvgDeltaMgdl5m = 1.5,
        iobU = 2.2,
        cobG = 15.0,
        targetBgMgdl = 105.0,
        sensUsedMgdlPerU = 45.0,
        sensitivityRatio = 1.1,
        tdd7dPerHour = 1.8,
        tdd2dPerHour = 1.9,
        tddDailyPerHour = 2.0,
        tdd24hPerHour = 2.1,
        hourOfDay = 3,
        isWeekend = true,
        lastCarbAgeMin = 90,
        profileIsfMgdlPerU = 48.0,
        profileIcGPerU = 9.0,
        profileBasalUPerH = 0.9,
        insulinEndHours = 6.0,
    )

    /** The vector of [tick], by feature id 1 to 20. */
    private val tickVector = listOf(
        150.0, 3.0, 2.5, 1.5, 2.2, 15.0, 105.0, 45.0, 1.1, 1.8,
        1.9, 2.0, 2.1, 3.0, 1.0, 90.0, 48.0, 9.0, 0.9, 6.0,
    )

    @Test
    fun completeTickGivesTheVectorInSchemaOrder() {
        val input = SmbFeatureVector.prepare(tick)
        assertIs<SmbInput.UseModel>(input)
        assertEquals(tickVector, input.features)
        assertEquals(SmbFeatureSchemaV1.FEATURE_COUNT, input.features.size)
    }

    @Test
    fun weekdayIsZero() {
        val row = SmbFeatureVector.row(tick.copy(isWeekend = false))
        assertEquals(0.0, row.features[14])
    }

    @Test
    fun missingOptionalFeaturesTakeTheirNeutralValue() {
        val input = SmbFeatureVector.prepare(tick.copy(sensitivityRatio = null, lastCarbAgeMin = null))
        assertIs<SmbInput.UseModel>(input)
        assertEquals(1.0, input.features[8])
        assertEquals(360.0, input.features[15])
    }

    @Test
    fun everyMissingRequiredFeatureStopsTheCall() {
        val required = SmbFeatureSchemaV1.features.filter { it.required }.map { it.id }
        assertEquals(18, required.size)
        for (id in required) {
            val input = SmbFeatureVector.prepare(withoutFeature(id))
            assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.REQUIRED_FEATURE_MISSING, id), input, "feature $id")
        }
    }

    @Test
    fun notFiniteValueIsReadAsMissing() {
        val input = SmbFeatureVector.prepare(tick.copy(iobU = Double.NaN))
        assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.REQUIRED_FEATURE_MISSING, 5), input)
        val optional = SmbFeatureVector.prepare(tick.copy(sensitivityRatio = Double.POSITIVE_INFINITY))
        assertIs<SmbInput.UseModel>(optional)
        assertEquals(1.0, optional.features[8])
    }

    @Test
    fun outOfDomainValueStopsTheCallAndIsNeverClamped() {
        assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.OUT_OF_DOMAIN, 6), SmbFeatureVector.prepare(tick.copy(cobG = 520.0)))
        assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.OUT_OF_DOMAIN, 9), SmbFeatureVector.prepare(tick.copy(sensitivityRatio = 0.05)))
        val row = SmbFeatureVector.row(tick.copy(cobG = 520.0))
        assertEquals(520.0, row.features[5])
        assertEquals(listOf(SmbFault(SmbFallBackReason.OUT_OF_DOMAIN, 6)), row.faults)
    }

    @Test
    fun domainBoundsAreInside() {
        assertIs<SmbInput.UseModel>(SmbFeatureVector.prepare(tick.copy(cobG = 0.0, hourOfDay = 23, insulinEndHours = 12.0)))
        assertIs<SmbInput.UseModel>(SmbFeatureVector.prepare(tick.copy(deltaMgdl5m = -60.0, lastCarbAgeMin = 360)))
    }

    @Test
    fun bgOutsideTheTrainedRangeStopsTheCallOnly() {
        // 39 and 401 are inside the bg domain, outside the trained range 40 to 400.
        for (bg in listOf(39.0, 401.0)) {
            assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.BG_OUTSIDE_TRAINED_RANGE, 1), SmbFeatureVector.prepare(tick.copy(bgMgdl = bg)))
            assertTrue(SmbFeatureVector.row(tick.copy(bgMgdl = bg)).faults.isEmpty())
        }
        assertIs<SmbInput.UseModel>(SmbFeatureVector.prepare(tick.copy(bgMgdl = 40.0)))
        assertIs<SmbInput.UseModel>(SmbFeatureVector.prepare(tick.copy(bgMgdl = 400.0)))
    }

    @Test
    fun bgOutsideTheDomainIsAnOutOfDomainFault() {
        assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.OUT_OF_DOMAIN, 1), SmbFeatureVector.prepare(tick.copy(bgMgdl = 20.0)))
    }

    @Test
    fun rowKeepsEveryFaultInSchemaOrderAndWritesNeutralForMissing() {
        val row = SmbFeatureVector.row(tick.copy(bgMgdl = null, cobG = 600.0, profileBasalUPerH = null))
        assertEquals(
            listOf(
                SmbFault(SmbFallBackReason.REQUIRED_FEATURE_MISSING, 1),
                SmbFault(SmbFallBackReason.OUT_OF_DOMAIN, 6),
                SmbFault(SmbFallBackReason.REQUIRED_FEATURE_MISSING, 19),
            ),
            row.faults,
        )
        assertEquals(120.0, row.features[0])
        assertEquals(600.0, row.features[5])
        assertEquals(1.0, row.features[18])
        // The call stops at the first fault.
        assertEquals(SmbInput.BaselineOnly(SmbFallBackReason.REQUIRED_FEATURE_MISSING, 1), SmbFeatureVector.prepare(tick.copy(bgMgdl = null, cobG = 600.0)))
    }

    /** [tick] with the feature of [id] unknown. */
    private fun withoutFeature(id: Int): SmbTickValues = when (id) {
        1 -> tick.copy(bgMgdl = null)
        2 -> tick.copy(deltaMgdl5m = null)
        3 -> tick.copy(shortAvgDeltaMgdl5m = null)
        4 -> tick.copy(longAvgDeltaMgdl5m = null)
        5 -> tick.copy(iobU = null)
        6 -> tick.copy(cobG = null)
        7 -> tick.copy(targetBgMgdl = null)
        8 -> tick.copy(sensUsedMgdlPerU = null)
        9 -> tick.copy(sensitivityRatio = null)
        10 -> tick.copy(tdd7dPerHour = null)
        11 -> tick.copy(tdd2dPerHour = null)
        12 -> tick.copy(tddDailyPerHour = null)
        13 -> tick.copy(tdd24hPerHour = null)
        14 -> tick.copy(hourOfDay = null)
        15 -> tick.copy(isWeekend = null)
        16 -> tick.copy(lastCarbAgeMin = null)
        17 -> tick.copy(profileIsfMgdlPerU = null)
        18 -> tick.copy(profileIcGPerU = null)
        19 -> tick.copy(profileBasalUPerH = null)
        20 -> tick.copy(insulinEndHours = null)
        else -> error("no feature $id")
    }
}
