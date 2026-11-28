package app.aaps.plugins.aps.openAPSAIMI.physio

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.keys.BooleanKey
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.TherapyNotePersistence
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineGateSettings
import app.aaps.plugins.aps.openAPSAIMI.physio.gate.CosineTrajectoryGate
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiHealthContext
import app.aaps.plugins.aps.openAPSAIMI.ports.AimiPhysioSource
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiPath
import app.aaps.plugins.aps.openAPSAIMI.utils.AimiStudyLocations
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The shell side of the physiology input: [AIMIInsulinDecisionAdapterMTR.inputForTick] refreshes
 * the health snapshot one time and copies what the tick needs, and
 * [AIMIInsulinDecisionAdapterMTR.getMultipliers] is the old refresh around the pure rules.
 *
 * Runs through the real adapter and the real context store, over a health source that counts its
 * refreshes.
 */
class AimiPhysioInputForTickTest {

    /** A health source that gives a new snapshot at each refresh, and counts the refreshes. */
    private class CountingHealth(private val awakeRestingBpm: Int? = null) : AimiHealthContext {

        var refreshes = 0
        var cachedReads = 0
        private var last = HealthContextSnapshot.EMPTY

        override fun fetchSnapshot(): HealthContextSnapshot {
            refreshes++
            last = HealthContextSnapshot(
                stepsLast5m = 200,
                stepsLast15m = 600 + refreshes,
                hrNow = 101,
                rhrResting = 58,
                timestamp = aimiWallClockMs(),
                confidence = 0.8,
                source = "refresh $refreshes",
                isValid = true,
            )
            return last
        }

        override fun fetchSnapshotForAutodriveGater(): HealthContextSnapshot {
            cachedReads++
            return last
        }

        override fun getLastSnapshot(): HealthContextSnapshot = last

        override fun awakeRestingHeartRateBpm(): Int? = awakeRestingBpm
    }

    private class FixedPhysioSource(private val steps: Int, private val heartRate: Int) : AimiPhysioSource {
        override suspend fun fetchLastHeartRate(): Int = heartRate
        override suspend fun fetchStepsData(daysBack: Int, ignoreUnifiedSourceMode: Boolean): Int = steps
    }

    private object NoStudyLocations : AimiStudyLocations {
        override fun studyDirectories(): List<AimiPath> = emptyList()
    }

    private fun note(text: String, type: TE.Type = TE.Type.NOTE): TE =
        TE(timestamp = aimiWallClockMs() - 10 * 60_000L, type = type, note = text, glucoseUnit = GlucoseUnit.MGDL)

    private val stressContext = PhysioContextMTR(
        state = PhysioStateMTR.STRESS_DETECTED,
        confidence = 0.7,
        poorSleepDetected = true,
        hrvDepressed = true,
        timestamp = aimiWallClockMs(),
        validUntil = aimiWallClockMs() + 20 * 60 * 60 * 1000L,
    )

    private class Rig(val adapter: AIMIInsulinDecisionAdapterMTR, val health: CountingHealth, val preferences: MapPreferences)

    private fun rig(
        notes: List<TE> = emptyList(),
        context: PhysioContextMTR? = null,
        preferences: MapPreferences = MapPreferences(),
        health: CountingHealth = CountingHealth(),
        source: AimiPhysioSource = FixedPhysioSource(steps = 0, heartRate = 0),
    ): Rig {
        val store = AIMIPhysioContextStoreMTR(NoOpAapsLogger, InMemoryAimiStorage(), NoStudyLocations)
        if (context != null) store.updateContext(context)
        val adapter = AIMIInsulinDecisionAdapterMTR(
            repo = health,
            persistenceLayer = TherapyNotePersistence(notes),
            dataRepository = source,
            contextStore = store,
            relevanceGate = CosineTrajectoryGate(preferences, NoOpAapsLogger),
            preferences = preferences,
            aapsLogger = NoOpAapsLogger,
        )
        return Rig(adapter, health, preferences)
    }

    /** Asks for the input until [ready] holds, to let a background read of the adapter land. */
    private fun inputWhen(adapter: AIMIInsulinDecisionAdapterMTR, ready: (AimiPhysioInput) -> Boolean): AimiPhysioInput = runBlocking {
        var input = adapter.inputForTick()
        var tries = 0
        while (!ready(input) && tries < 500) {
            delay(10)
            input = adapter.inputForTick()
            tries++
        }
        input
    }

    @Test
    fun theInputTakesOneRefreshAndTheSnapshotOfThatRefresh() {
        val rig = rig()

        val input = rig.adapter.inputForTick()

        assertEquals(1, rig.health.refreshes)
        assertEquals(0, rig.health.cachedReads)
        assertEquals("refresh 1", input.snapshot.source)
        assertEquals(601, input.snapshot.stepsLast15m)
        assertTrue(input.snapshot.isValid)

        val next = rig.adapter.inputForTick()

        assertEquals(2, rig.health.refreshes)
        assertEquals("refresh 2", next.snapshot.source)
        // The first input is a value: a later refresh does not change it.
        assertEquals("refresh 1", input.snapshot.source)
    }

    /** A health source whose last snapshot cannot be read. */
    private class BrokenHealth(private val refreshFails: Boolean, private val readFails: Boolean) : AimiHealthContext {
        override fun fetchSnapshot(): HealthContextSnapshot = if (refreshFails) error("refresh down") else HealthContextSnapshot.EMPTY
        override fun fetchSnapshotForAutodriveGater(): HealthContextSnapshot = HealthContextSnapshot.EMPTY
        override fun getLastSnapshot(): HealthContextSnapshot = if (readFails) error("store down") else HealthContextSnapshot.EMPTY
    }

    private fun adapterOver(health: AimiHealthContext): AIMIInsulinDecisionAdapterMTR {
        val preferences = MapPreferences()
        return AIMIInsulinDecisionAdapterMTR(
            repo = health,
            persistenceLayer = TherapyNotePersistence(emptyList()),
            dataRepository = FixedPhysioSource(steps = 0, heartRate = 0),
            contextStore = AIMIPhysioContextStoreMTR(NoOpAapsLogger, InMemoryAimiStorage(), NoStudyLocations),
            relevanceGate = CosineTrajectoryGate(preferences, NoOpAapsLogger),
            preferences = preferences,
            aapsLogger = NoOpAapsLogger,
        )
    }

    @Test
    fun aGoodInputIsNotMarkedAsFailed() {
        assertNull(rig().adapter.inputForTick().failure)
    }

    @Test
    fun aFailedPreparationDoesNotThrowAndGivesAnInputMarkedAsFailed() {
        val input = adapterOver(BrokenHealth(refreshFails = false, readFails = true)).inputForTick()

        val failure = assertNotNull(input.failure)
        assertTrue(failure.contains("store down"), failure)
        assertTrue(failure.startsWith("physiology input: IllegalStateException"), failure)
        // The rest of a failed input is the input with no health data. The tick never doses on it.
        assertEquals(AimiPhysioInput.noData(), input.copy(failure = null))
    }

    @Test
    fun aFailedRefreshAloneIsNotAFailedInputAsBefore() {
        // The refresh always swallowed its own failure: the tick then ran on the last snapshot.
        assertNull(adapterOver(BrokenHealth(refreshFails = true, readFails = false)).inputForTick().failure)
    }

    @Test
    fun withNoStoredContextTheContextIsNeutral() {
        val input = rig().adapter.inputForTick()

        assertEquals(PhysioStateMTR.UNKNOWN, input.context.state)
        assertEquals(0.0, input.context.confidence)
    }

    @Test
    fun theContextIsTheStoredOneWithTheDataSwitchesApplied() {
        val on = rig(context = stressContext).adapter.inputForTick()
        val sleepOff = rig(
            context = stressContext,
            preferences = MapPreferences().apply { booleans[BooleanKey.AimiPhysioSleepDataEnable] = false },
        ).adapter.inputForTick()

        assertEquals(PhysioStateMTR.STRESS_DETECTED, on.context.state)
        assertTrue(on.context.poorSleepDetected)
        assertTrue(on.context.hrvDepressed)
        assertFalse(sleepOff.context.poorSleepDetected)
        assertTrue(sleepOff.context.hrvDepressed)
    }

    @Test
    fun theAwakeRestingHeartRateIsCopiedAndNullStaysNull() {
        assertEquals(63, rig(health = CountingHealth(awakeRestingBpm = 63)).adapter.inputForTick().awakeRestingHeartRateBpm)
        assertNull(rig().adapter.inputForTick().awakeRestingHeartRateBpm)
    }

    @Test
    fun theStepsAndHeartRateComeFromTheBackgroundReadBefore() {
        val rig = rig(source = FixedPhysioSource(steps = 4_321, heartRate = 77))

        // The first call starts the background read and answers before it lands or after: both
        // are a read "before". Once it has landed the values stay.
        val landed = inputWhen(rig.adapter) { it.stepsToday == 4_321 }

        assertEquals(4_321, landed.stepsToday)
        assertEquals(77, landed.heartRateNow)
    }

    @Test
    fun aNoteWithTheWordHypoSetsTheFlagOnceItsReadHasLanded() {
        val rig = rig(notes = listOf(note("Hypo treated, 15 g")))

        val landed = inputWhen(rig.adapter) { it.recentHypoNote }

        assertTrue(landed.recentHypoNote)
    }

    @Test
    fun otherNotesAndOtherEventTypesDoNotSetTheFlag() {
        val rig = rig(notes = listOf(note("lunch"), note("hypo", type = TE.Type.FINGER_STICK_BG_VALUE)))

        // Give the background read the time to land, then ask again.
        rig.adapter.inputForTick()
        runBlocking { delay(200) }

        assertFalse(rig.adapter.inputForTick().recentHypoNote)
    }

    @Test
    fun theStatusTextIsMadeFromTheSnapshotOfTheInput() {
        val input = rig().adapter.inputForTick()

        assertTrue(input.detailLog.startsWith("🏥 Physio Status ("), input.detailLog)
        assertTrue(input.detailLog.contains("200 steps/5m | 601 steps/15m"), input.detailLog)
        assertTrue(input.detailLog.contains("HR 101 | RHR 58"), input.detailLog)
    }

    @Test
    fun theTraceOfTheInputIsTheOneOfTheLastMultiplierCall() {
        val rig = rig()

        assertNull(rig.adapter.inputForTick().trace)

        rig.adapter.getMultipliers(currentBG = 140.0, currentDelta = 1.0)
        val input = rig.adapter.inputForTick()

        assertSame(rig.adapter.getLastDecisionTrace(), input.trace)
        assertNull(assertNotNull(input.trace).finalLoopDecisionType)
    }

    @Test
    fun aStoredTraceIsWhatTheReadersOutsideTheTickSee() {
        val rig = rig()
        rig.adapter.getMultipliers(currentBG = 140.0, currentDelta = 1.0)
        val ofTick = assertNotNull(rig.adapter.inputForTick().trace).copy(finalLoopDecisionType = "smb", smbActionType = "smb")

        rig.adapter.storeDecisionTrace(ofTick)

        assertSame(ofTick, rig.adapter.getLastDecisionTrace())
    }

    @Test
    fun theShellMultipliersAreTheRulesOnTheRefreshedSnapshot() {
        val rig = rig(context = stressContext)

        val multipliers = rig.adapter.getMultipliers(currentBG = 150.0, currentDelta = -4.0, iob = 1.2, cob = 20.0)

        assertEquals(1, rig.health.refreshes)
        val expected = PhysioMultiplierRules.decide(
            currentBG = 150.0,
            currentDelta = -4.0,
            iob = 1.2,
            cob = 20.0,
            recentHypo = false,
            snapshot = rig.health.getLastSnapshot(),
            context = rig.adapter.getEffectiveContext(0.3),
            gate = CosineGateSettings.read(rig.preferences),
            nowMs = assertNotNull(rig.adapter.getLastDecisionTrace()).timestamp,
        )
        assertEquals(expected.multipliers, multipliers)
        assertEquals(expected.trace, rig.adapter.getLastDecisionTrace())
        assertFalse(multipliers.isNeutral())
        assertEquals(0.85, multipliers.basalFactor)
    }

    @Test
    fun aGlucoseUnderTheMinimumStartsNoRefresh() {
        val rig = rig(context = stressContext)

        val multipliers = rig.adapter.getMultipliers(currentBG = 72.0, currentDelta = -2.0)

        assertEquals(PhysioMultipliersMTR.NEUTRAL, multipliers)
        assertEquals(0, rig.health.refreshes)
        assertEquals("bg_below_min_threshold", assertNotNull(rig.adapter.getLastDecisionTrace()).vetoReason)
    }

    @Test
    fun aRecentHypoglycemiaGivenByTheCallerStartsNoRefresh() {
        val rig = rig(context = stressContext)

        val multipliers = rig.adapter.getMultipliers(currentBG = 150.0, currentDelta = 1.0, recentHypoTimestamp = aimiWallClockMs() - 30 * 60_000L)

        assertEquals(PhysioMultipliersMTR.NEUTRAL, multipliers)
        assertEquals(0, rig.health.refreshes)
        assertEquals("recent_hypoglycemia", assertNotNull(rig.adapter.getLastDecisionTrace()).vetoReason)
    }

    @Test
    fun aHypoNoteStopsTheShellMultipliersAndTheTickRulesAlike() {
        val rig = rig(notes = listOf(note("hypo")), context = stressContext)
        val input = inputWhen(rig.adapter) { it.recentHypoNote }

        val shell = rig.adapter.getMultipliers(currentBG = 150.0, currentDelta = 1.0)
        val tick = PhysioMultiplierRules.decide(
            currentBG = 150.0,
            currentDelta = 1.0,
            iob = 0.0,
            cob = 0.0,
            recentHypo = input.recentHypoNote,
            snapshot = input.snapshot,
            context = input.context,
            gate = CosineGateSettings.read(rig.preferences),
            nowMs = 0L,
        )

        assertEquals(PhysioMultipliersMTR.NEUTRAL, shell)
        assertEquals(PhysioMultipliersMTR.NEUTRAL, tick.multipliers)
        assertEquals("recent_hypoglycemia", tick.trace.vetoReason)
        assertEquals("recent_hypoglycemia", assertNotNull(rig.adapter.getLastDecisionTrace()).vetoReason)
    }
}
