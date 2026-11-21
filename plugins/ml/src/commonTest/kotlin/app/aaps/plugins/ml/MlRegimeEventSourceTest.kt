// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.data.Block
import app.aaps.core.data.pump.defs.PumpType
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.regime.RegimeCause
import app.aaps.plugins.aimilearning.regime.RegimeEvent
import app.aaps.plugins.aimilearning.regime.RegimeSample
import app.aaps.plugins.aimilearning.regime.RegimeTimeline
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The AAPS records to regime events mapping, on SYNTHETIC values only. */
class MlRegimeEventSourceTest {

    private val day = 24 * 60 * 60_000L
    private val t0 = 1_700_000_000_000L

    private fun eps(isf: Double, unit: GlucoseUnit, basal: Double = 1.0, ic: Double = 10.0, percentage: Int = 100) = EPS(
        timestamp = t0,
        utcOffset = 0L,
        basalBlocks = listOf(Block(duration = day, amount = basal)),
        isfBlocks = listOf(Block(duration = day, amount = isf)),
        icBlocks = listOf(Block(duration = day, amount = ic)),
        targetBlocks = emptyList(),
        glucoseUnit = unit,
        originalProfileName = "synthetic",
        originalCustomizedName = "synthetic",
        originalTimeshift = 0L,
        originalPercentage = percentage,
        originalDuration = 0L,
        originalEnd = t0,
        iCfg = ICfg(insulinLabel = "test", peak = 75, dia = 5.0, concentration = 1.0),
    )

    private fun te(type: TE.Type) = TE(timestamp = t0, utcOffset = 0L, type = type, glucoseUnit = GlucoseUnit.MGDL)

    @Test
    fun profileValuesAreTakenAsTheyAreInForce() {
        val event = eps(isf = 45.0, unit = GlucoseUnit.MGDL, basal = 0.8, ic = 12.0).toRegimeEvent()
        assertEquals(t0, event.timestampMs)
        assertEquals(45.0, event.profile.isfBlocks.single().value)
        assertEquals(12.0, event.profile.icBlocks.single().value)
        assertEquals(0.8, event.profile.basalBlocks.single().value)
        assertEquals(day, event.profile.basalBlocks.single().durationMs)
    }

    @Test
    fun isfInMmolIsReadInMgdlSoAChangeOfUnitIsNotAChangeOfIsf() {
        val mgdl = eps(isf = 54.0, unit = GlucoseUnit.MGDL).toRegimeEvent().profile
        val mmol = eps(isf = 54.0 / Constants.MMOLL_TO_MGDL, unit = GlucoseUnit.MMOL).toRegimeEvent().profile
        assertFalse(RegimeTimeline.profileChanged(mgdl, mmol))
        assertTrue(RegimeTimeline.profileChanged(mgdl, eps(isf = 2.0, unit = GlucoseUnit.MMOL).toRegimeEvent().profile))
    }

    @Test
    fun onlyANewSensorIsASensorEvent() {
        assertEquals(RegimeEvent.SensorChanged(t0), te(TE.Type.SENSOR_CHANGE).toRegimeEvent())
        assertEquals(RegimeEvent.SensorChanged(t0), te(TE.Type.SENSOR_STARTED).toRegimeEvent())
        for (type in listOf(
            TE.Type.SENSOR_STOPPED, TE.Type.CANNULA_CHANGE, TE.Type.INSULIN_CHANGE, TE.Type.PUMP_BATTERY_CHANGE,
            TE.Type.TUBE_CHANGE, TE.Type.RESERVOIR_EMPTY, TE.Type.OCCLUSION, TE.Type.NOTE,
        )) assertNull(te(type).toRegimeEvent(), type.name)
    }

    @Test
    fun pumpModelComesFromThePumpTypeNeverFromTheSerial() {
        val first = pumpSeen(t0, IDs(pumpType = PumpType.OMNIPOD_DASH, pumpSerial = "pod-1"))
        val second = pumpSeen(t0, IDs(pumpType = PumpType.OMNIPOD_DASH, pumpSerial = "pod-2"))
        assertEquals(first, second)
        assertEquals(PumpType.OMNIPOD_DASH.name, first?.pumpModel)
    }

    @Test
    fun userEntriesCachedValuesAndRecordsWithoutPumpTypeAreNotPumpRecords() {
        assertNull(pumpSeen(t0, IDs()))
        for (tag in PumpType.RECORD_TAGS) assertNull(pumpSeen(t0, IDs(pumpType = tag)), tag.name)
    }

    @Test
    fun probeAPumpChangeAtTheStartOfTheWindowIsSeenThanksToTheRecordBeforeIt() {
        // Window from t0. The pump wrote a DASH bolus 2 days before, and nothing else since.
        // In the window, the first record is a MEDTRUM temporary basal: that is a pump change.
        val before = listOf(
            RegimeEvent.PumpSeen(t0 - 3 * day, "OMNIPOD_DASH"),
            RegimeEvent.PumpSeen(t0 - 2 * day, "OMNIPOD_DASH"),
        )
        val reference = lastPumpRecordBefore(fromMs = t0, records = before)
        assertEquals(RegimeEvent.PumpSeen(t0 - 2 * day, "OMNIPOD_DASH"), reference)
        val samples = (0 until 3).map {
            RegimeSample(timestampMs = t0 + it * 300_000L, hostId = "AIMI", baselineVersion = 1, provenance = CorpusProvenance.NATIVE)
        }
        val inWindow = listOf(RegimeEvent.PumpSeen(t0 + 400_000L, "MEDTRUM_NANO"))
        val result = RegimeTimeline.assign(samples, listOfNotNull(reference) + inWindow)
        assertEquals(listOf(0, 0, 1), result.regimeIds)
        assertEquals(setOf(RegimeCause.PUMP), result.changes.single().causes)
        // Without the record before the window, the change is missed: this is the case the lookback fixes.
        assertEquals(listOf(0, 0, 0), RegimeTimeline.assign(samples, inWindow).regimeIds)
    }

    @Test
    fun theRecordBeforeTheWindowIsBoundedAndStrictlyBefore() {
        val tooOld = RegimeEvent.PumpSeen(t0 - PUMP_REFERENCE_LOOKBACK_MS - 1L, "OMNIPOD_DASH")
        val atTheLimit = RegimeEvent.PumpSeen(t0 - PUMP_REFERENCE_LOOKBACK_MS, "MEDTRUM_NANO")
        val atTheStart = RegimeEvent.PumpSeen(t0, "OMNIPOD_EROS")
        assertNull(lastPumpRecordBefore(fromMs = t0, records = listOf(tooOld, atTheStart)))
        assertEquals(atTheLimit, lastPumpRecordBefore(fromMs = t0, records = listOf(atTheStart, tooOld, atTheLimit)))
        assertNull(lastPumpRecordBefore(fromMs = t0, records = emptyList()))
    }

    @Test
    fun lookbackLengthsAreSevenDaysForThePumpAndTheWashoutForSensors() {
        assertEquals(7 * day, PUMP_REFERENCE_LOOKBACK_MS)
        assertEquals(6, REGIME_WASHOUT_HOURS)
        assertEquals(6 * 60 * 60_000L, SENSOR_LOOKBACK_MS)
    }
}
