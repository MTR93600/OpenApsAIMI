// Plugin ML AIMI - MTRDIAB
package app.aaps.plugins.ml

import app.aaps.core.data.configuration.Constants
import app.aaps.core.data.model.EPS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.PS
import app.aaps.core.data.model.data.Block
import app.aaps.plugins.aimilearning.corpus.CorpusProvenance
import app.aaps.plugins.aimilearning.regime.RegimeSample
import app.aaps.plugins.aimilearning.regime.RegimeTimeline
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The AAPS records to regime events mapping (D7-16), on SYNTHETIC values only. */
class MlRegimeEventSourceTest {

    private val minute = 60_000L
    private val hour = 60 * minute
    private val day = 24 * hour
    private val t0 = 1_700_000_000_000L

    /** The ids of the profile switches that have a duration, as [PersistenceMlRegimeEventSource] reads them. */
    private val temporaryPsIds = mutableSetOf<Long>()

    /** A persistence that knows [records] and the profile switches behind them. */
    private fun persistence(records: List<EPS>) = EpsOnlyPersistence(records, switchesFor(records))

    /** The profile switches behind the effective ones, so that [EpsOnlyPersistence] can answer for them. */
    private fun switchesFor(records: List<EPS>): List<PS> =
        records.mapNotNull { it.originalPsId }.distinct().map { psId ->
            PS(
                id = psId, timestamp = t0 - 30 * day, utcOffset = 0L,
                basalBlocks = emptyList(), isfBlocks = emptyList(), icBlocks = emptyList(), targetBlocks = emptyList(),
                glucoseUnit = GlucoseUnit.MGDL, profileName = "synthetic", timeshift = 0L, percentage = 100,
                duration = if (psId in temporaryPsIds) hour else 0L,
                iCfg = ICfg(insulinLabel = "test", peak = 75, dia = 5.0, concentration = 1.0)
            )
        }

    private fun eps(
        isf: Double = 50.0,
        unit: GlucoseUnit = GlucoseUnit.MGDL,
        basal: Double = 1.0,
        ic: Double = 10.0,
        percentage: Int = 100,
        durationMs: Long = 0L,
        timestamp: Long = t0,
        id: Long = 0L,
        psId: Long? = null,
    ) = EPS(
        id = id,
        timestamp = timestamp,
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
        originalPsId = (psId ?: id).also { if (durationMs > 0L) temporaryPsIds += it },
        iCfg = ICfg(insulinLabel = "test", peak = 75, dia = 5.0, concentration = 1.0),
    )

    @Test
    fun profileValuesAreTakenAsTheyAreInForce() {
        val event = eps(isf = 45.0, basal = 0.8, ic = 12.0).toRegimeEvent()
        assertEquals(t0, event.timestampMs)
        assertEquals(45.0, event.profile.isfBlocks.single().value)
        assertEquals(12.0, event.profile.icBlocks.single().value)
        assertEquals(0.8, event.profile.basalBlocks.single().value)
        assertEquals(day, event.profile.basalBlocks.single().durationMs)
    }

    @Test
    fun isfInMmolIsReadInMgdlSoAChangeOfUnitIsNotAChangeOfIsf() {
        val mgdl = eps(isf = 54.0).toRegimeEvent().profile
        val mmol = eps(isf = 54.0 / Constants.MMOLL_TO_MGDL, unit = GlucoseUnit.MMOL).toRegimeEvent().profile
        assertFalse(RegimeTimeline.profileChanged(mgdl, mmol))
        assertTrue(RegimeTimeline.profileChanged(mgdl, eps(isf = 2.0, unit = GlucoseUnit.MMOL).toRegimeEvent().profile))
    }

    @Test
    fun aSwitchWithADurationIsTemporaryAndAPermanentPercentageIsNot() {
        // Each one needs its own id: the id is the profile switch behind the record.
        assertTrue(eps(id = 1L, durationMs = 2 * hour).isTemporary(temporaryPsIds))
        assertTrue(eps(id = 2L, percentage = 90, durationMs = hour).isTemporary(temporaryPsIds))
        assertFalse(eps(id = 3L).isTemporary(temporaryPsIds))
        assertFalse(eps(id = 4L, percentage = 90).isTemporary(temporaryPsIds))
    }

    @Test
    fun theReferenceIsThePermanentProfileUnderATemporaryOne() {
        val permanent = eps(id = 1L, timestamp = t0 - 2 * day)
        val olderPermanent = eps(id = 2L, isf = 30.0, timestamp = t0 - 5 * day)
        val temporary = eps(id = 3L, percentage = 80, durationMs = 6 * hour, timestamp = t0 - hour)
        val otherTemporary = eps(id = 4L, durationMs = hour, timestamp = t0 - day)
        assertEquals(permanent, permanentReference(activeAt = permanent, before = emptyList(), temporaryPsIds = temporaryPsIds))
        // Newest first, as the database gives it. Another temporary profile in between is skipped too.
        assertEquals(permanent, permanentReference(activeAt = temporary, before = listOf(temporary, otherTemporary, permanent, olderPermanent), temporaryPsIds = temporaryPsIds))
        // The order given does not matter.
        assertEquals(permanent, permanentReference(activeAt = temporary, before = listOf(olderPermanent, permanent, temporary), temporaryPsIds = temporaryPsIds))
        assertNull(permanentReference(activeAt = temporary, before = listOf(temporary), temporaryPsIds = temporaryPsIds))
        assertNull(permanentReference(activeAt = null, before = listOf(permanent), temporaryPsIds = temporaryPsIds))
    }

    @Test
    fun aTemporaryProfileLeftOutDoesNotCutTheRegimeNorMoveTheReference() {
        // Window from t0. A permanent profile before it, then a temporary 80 % profile for 2 hours, then
        // AAPS writes the permanent profile again when the temporary one ends.
        val permanent = eps(id = 1L, timestamp = t0 - day)
        val temporary = eps(
            id = 2L, isf = 50.0 / 0.8, ic = 10.0 / 0.8, basal = 0.8, percentage = 80,
            durationMs = 2 * hour, timestamp = t0 + 10 * minute,
        )
        val back = eps(id = 3L, timestamp = t0 + 10 * minute + 2 * hour)
        val samples = (0 until 36).map {
            RegimeSample(timestampMs = t0 + it * 5 * minute, hostId = "AIMI", baselineVersion = 1, provenance = CorpusProvenance.NATIVE)
        }
        val records = listOf(permanent, temporary, back)
        val given = records.filterNot { it.isTemporary(temporaryPsIds) }.map { it.toRegimeEvent() }
        assertEquals(List(36) { 0 }, RegimeTimeline.assign(samples, given).regimeIds)
        // Had the temporary profile been given, it would have cut the regime twice: D7-16 removes this.
        assertEquals(2, RegimeTimeline.assign(samples, records.map { it.toRegimeEvent() }).changes.size)
    }

    private fun samplesFrom(start: Long, count: Int) = (0 until count).map {
        RegimeSample(timestampMs = start + it * 5 * minute, hostId = "AIMI", baselineVersion = 1, provenance = CorpusProvenance.NATIVE)
    }

    @Test
    fun sameProfileOnANewPumpWithAnotherBasalStepGivesNoNewRegime() = runTest {
        // The same profile switch (psId 10): the old pump gives 0.15 U/h, the new pump with a 0.1 step
        // gives 0.2 U/h (33 % more). onProfileChanged writes a second effective switch for it.
        val oldPump = eps(id = 1L, psId = 10L, basal = 0.15, timestamp = t0 - day)
        val newPump = eps(id = 2L, psId = 10L, basal = 0.2, timestamp = t0 + hour)
        val source = PersistenceMlRegimeEventSource(persistence(listOf(oldPump, newPump)))
        val events = source.load(t0, t0 + 3 * hour)
        assertEquals(listOf(t0 - day), events.map { it.timestampMs })
        assertEquals(emptyList(), RegimeTimeline.assign(samplesFrom(t0, 36), events).changes)
    }

    @Test
    fun aNewProfileSwitchWithTheSameChangeStillCutsTheRegime() = runTest {
        // Another profile switch (psId 11) with the same 33 % change is a real change of profile.
        val first = eps(id = 1L, psId = 10L, basal = 0.15, timestamp = t0 - day)
        val other = eps(id = 2L, psId = 11L, basal = 0.2, timestamp = t0 + hour)
        val events = PersistenceMlRegimeEventSource(persistence(listOf(first, other))).load(t0, t0 + 3 * hour)
        assertEquals(listOf(t0 - day, t0 + hour), events.map { it.timestampMs })
        assertEquals(1, RegimeTimeline.assign(samplesFrom(t0, 36), events).changes.size)
    }

    @Test
    fun recordsWithoutAProfileSwitchIdAreAlwaysKept() {
        val a = eps(id = 1L, timestamp = t0)
        val b = eps(id = 2L, basal = 0.5, timestamp = t0 + hour)
        assertEquals(listOf(a, b), sameRequestLeftOut(listOf(a, b)))
    }

    @Test
    fun loadUsesThePermanentProfileUnderATemporaryOneAtTheWindowStart() = runTest {
        val permanent = eps(id = 1L, psId = 10L, timestamp = t0 - 2 * day)
        // A temporary 80 % profile runs at the window start, a second one starts inside the window.
        val temporaryAtStart = eps(id = 2L, psId = 11L, basal = 0.8, percentage = 80, durationMs = 6 * hour, timestamp = t0 - hour)
        val temporaryInWindow = eps(id = 3L, psId = 12L, basal = 0.5, percentage = 50, durationMs = hour, timestamp = t0 + 6 * hour)
        // When it ends, AAPS writes the permanent profile again: same profile switch as the reference.
        val back = eps(id = 4L, psId = 10L, timestamp = t0 + 7 * hour)
        // A new permanent profile later in the window, 20 % lower basal.
        val newPermanent = eps(id = 5L, psId = 13L, basal = 0.8, timestamp = t0 + 8 * hour)
        val persistence = persistence(listOf(newPermanent, back, temporaryInWindow, temporaryAtStart, permanent))
        val events = PersistenceMlRegimeEventSource(persistence).load(t0, t0 + 10 * hour)
        // Only the reference and the new permanent profile, in time order.
        assertEquals(listOf(t0 - 2 * day, t0 + 8 * hour), events.map { it.timestampMs })
        val changes = RegimeTimeline.assign(samplesFrom(t0, 120), events).changes
        assertEquals(listOf(t0 + 8 * hour), changes.map { it.timestampMs })
    }

    @Test
    fun aPermanentProfileAtTheWindowStartIsGivenOnce() = runTest {
        // Active at fromMs and also inside [fromMs, toMs]: given only once.
        val atStart = eps(id = 1L, psId = 10L, timestamp = t0)
        val events = PersistenceMlRegimeEventSource(persistence(listOf(atStart))).load(t0, t0 + hour)
        assertEquals(listOf(t0), events.map { it.timestampMs })
    }

    @Test
    fun noReferenceWhenThePermanentProfileIsOlderThanTheLookback() = runTest {
        val tooOld = eps(id = 1L, psId = 10L, timestamp = t0 - PROFILE_REFERENCE_LOOKBACK_MS - day)
        val temporary = eps(id = 2L, psId = 11L, percentage = 80, durationMs = 6 * hour, timestamp = t0 - hour)
        val events = PersistenceMlRegimeEventSource(persistence(listOf(tooOld, temporary))).load(t0, t0 + hour)
        assertEquals(emptyList(), events)
    }

    @Test
    fun anInvalidRecordIsNotRead() = runTest {
        val permanent = eps(id = 1L, psId = 10L, timestamp = t0 - day)
        val invalid = eps(id = 2L, psId = 11L, basal = 2.0, timestamp = t0 + hour).also { it.isValid = false }
        val events = PersistenceMlRegimeEventSource(persistence(listOf(permanent, invalid))).load(t0, t0 + 3 * hour)
        assertEquals(listOf(t0 - day), events.map { it.timestampMs })
    }

    @Test
    fun lookbackForTheReferenceIsThirtyDays() {
        assertEquals(30 * day, PROFILE_REFERENCE_LOOKBACK_MS)
    }
}
