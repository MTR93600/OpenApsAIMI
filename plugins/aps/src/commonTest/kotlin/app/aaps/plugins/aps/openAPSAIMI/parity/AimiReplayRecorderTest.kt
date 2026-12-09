package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TDD
import app.aaps.core.interfaces.aps.AutosensResult
import app.aaps.core.interfaces.aps.CurrentTemp
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.core.interfaces.aps.IobTotal
import app.aaps.core.interfaces.aps.MealData
import app.aaps.core.interfaces.aps.OapsProfileAimi
import app.aaps.core.interfaces.aps.RT
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.keys.BooleanKey
import app.aaps.core.keys.DoubleKey
import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.NonPreferenceKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.aps.openAPSAIMI.AimiClockSource
import app.aaps.plugins.aps.openAPSAIMI.AimiGlucoseInput
import app.aaps.plugins.aps.openAPSAIMI.AimiMealAdvisorInput
import app.aaps.plugins.aps.openAPSAIMI.AimiTherapyNotes
import app.aaps.plugins.aps.openAPSAIMI.AimiTickTime
import app.aaps.plugins.aps.openAPSAIMI.AsyncDataState
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalInvocationCaches
import app.aaps.plugins.aps.openAPSAIMI.DetermineBasalaimiSMB2
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.aimiWallClockMs
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiSingleFlightCache
import app.aaps.plugins.aps.openAPSAIMI.learning.AimiReactivityInput
import app.aaps.plugins.aps.openAPSAIMI.physio.AimiPhysioInput
import app.aaps.plugins.aps.openAPSAIMI.pkpd.ActivityStage
import app.aaps.plugins.aps.openAPSAIMI.pkpd.zeroedAimiProfile
import app.aaps.plugins.aps.openAPSAIMI.trajectory.PhaseSpaceState
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The session recorder of step C1.d. With the preference off it must touch nothing. With it on it
 * must give back one capture per tick and take every observer away again, also when the tick or
 * the recorder itself fails.
 */
class AimiReplayRecorderTest {

    /** [MapPreferences] with a list of keys, a count of how often the list was asked for, and a switch read that can fail. */
    private class CapturePreferences(private val base: MapPreferences) : Preferences by base {

        var keyListReads = 0
        var switchReadFails = false

        override fun getAllKeys(): List<NonPreferenceKey> {
            keyListReads++
            return listOf(BooleanKey.AimiParityCaptureEnable, DoubleKey.OApsAIMIMaxSMB)
        }

        override fun get(key: BooleanPreferenceKey): Boolean =
            if (switchReadFails) error("the switch cannot be read") else base.get(key)
    }

    /**
     * Answers null to everything. A cache that is not seeded starts a loader on a background
     * thread, and that loader must not throw there.
     */
    private class EmptyTddCalculator : TddCalculator {

        override suspend fun calculate(timestamp: Long, days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = null
        override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = null
        override suspend fun calculateToday(): TDD? = null
        override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? = null
        override suspend fun calculateDaily(timestamp: Long, startHours: Long, endHours: Long): TDD? = null
        override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? = null
        override suspend fun calculateIntervalWithCachedDays(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? = null
        override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? = null
    }

    /** A value with no transfer type, whose text cannot be made either. */
    private class NoText {

        override fun toString(): String = error("no text")
    }

    private data class NoDto(val steps: Int)

    private val bolus = BS(
        timestamp = 10L,
        utcOffset = 0L,
        amount = 0.3,
        type = BS.Type.SMB,
        iCfg = ICfg(insulinLabel = "label", insulinEndTime = 21_600_000L, insulinPeakTime = 2_700_000L, concentration = 1.0),
    )

    private val map = MapPreferences()
    private val preferences = CapturePreferences(map)

    /** The date the tests give to the recorder as the local date of the tick. */
    private val tickDate = LocalDate(2026, 3, 10)
    private val readLog = AimiReadLog()
    private val pumpAgeCache = AimiSingleFlightCache(1.5f, name = "pumpAgeDaysCache")
    private val bolusCache = AimiSingleFlightCache(listOf(bolus), name = "bolusCache")
    private val invocationCaches = DetermineBasalInvocationCaches()
    private val tddCalculator = EmptyTddCalculator()
    private var seamRequests = 0

    private fun seams(): AimiReplaySeams {
        seamRequests++
        return AimiReplaySeams(
            readLog = readLog,
            caches = listOf(pumpAgeCache, bolusCache),
            invocationCaches = invocationCaches,
            ticksSinceEngineCreated = 5,
        )
    }

    private fun recorder(maxTicks: Int = AimiParityCaptureBuilder.DEFAULT_MAX_TICKS) =
        AimiReplayRecorder(seams = ::seams, maxTicks = maxTicks, sessionId = "session")

    private val rt = RT(runningDynamicIsf = false)

    /** The copy of the arguments a caller makes before the tick. */
    private fun arguments(
        profile: OapsProfileAimi = zeroedAimiProfile(),
        mealData: MealData = MealData(),
        currentTemp: CurrentTemp = CurrentTemp(duration = 30, rate = 0.5, minutesrunning = null),
        iobArray: Array<IobTotal> = arrayOf(IobTotal(time = 1_000L)),
        autosensResult: AutosensResult = AutosensResult(),
    ): AimiReplayArguments = AimiReplayArguments.copyOf(
        glucoseStatusAimi = GlucoseStatusAIMI(glucose = 140.0, delta = 2.0),
        currentTemp = currentTemp,
        iobArray = iobArray,
        pkpdIobDataArray = null,
        profile = profile,
        autosensResult = autosensResult,
        mealData = mealData,
        microBolusAllowed = true,
        tickTime = AimiTickTime.of(1_000L, TimeZone.UTC),
        flatBGsDetected = false,
        dynIsfMode = false,
        effectiveDiaHours = 5.0,
        effectivePeakMinutes = 60.0,
        therapyNotes = AimiTherapyNotes.none(readAtMs = 1_000L),
        // This test has no learner: the recorder only stores the value.
        reactivity = AimiReactivityInput.neutral(),
        // This test has no physiology adapter: the recorder only stores the value.
        physio = AimiPhysioInput.noData(),
        // This test has no glucose table: the recorder only stores the value.
        glucose = AimiGlucoseInput.of(null),
        mealAdvisor = AimiMealAdvisorInput.none(),
        uamModelPresent = true,
        uamConfidence = 0.0,
        profileStaticIsfMgdl = null,
    )

    private fun end(recorder: AimiReplayRecorder): AimiReplayCapture? =
        recorder.endTick(preferences = preferences, kineticsView = null, extraDebug = "debug text", rt = rt, tickEffects = emptyList())

    private fun switchOn() {
        map.booleans[BooleanKey.AimiParityCaptureEnable] = true
    }

    /** Nothing of the recorder may still be attached: no clock source, no open log, no observer. */
    private fun assertNothingAttached() {
        assertNull(AimiClockSource.overrideSource)
        assertFalse(readLog.isOpen)
        val lateBefore = readLog.lateReads
        pumpAgeCache.get()
        bolusCache.get()
        invocationCaches.getTdd24hTotalAmountState(tddCalculator)
        // An observer that was left behind would hand its value to the closed log, which counts it.
        assertEquals(lateBefore, readLog.lateReads)
    }

    @AfterTest
    fun stopClockRecording() {
        AimiClockSource.endRecording()
    }

    private fun seedInvocationCaches() {
        invocationCaches.seed(tdd24h = listOf(AsyncDataState.Fresh(41.5, 1200L)), tdd1Day = emptyList(), tir1Day = emptyList())
    }

    @Test
    fun `with the preference off nothing is touched`() {
        seedInvocationCaches()
        val recorder = recorder()

        val result = recorder.recordTick(preferences, tickDate, { arguments() }) {
            assertNull(AimiClockSource.overrideSource)
            assertFalse(readLog.isOpen)
            pumpAgeCache.get()
            "tick result"
        }

        assertEquals("tick result", result)
        assertNull(end(recorder))
        assertEquals(0, seamRequests)
        assertEquals(0, preferences.keyListReads)
        assertEquals(0, recorder.recordedTicks)
        assertEquals(0, recorder.failedTicks)
        assertNothingAttached()
    }

    @Test
    fun `with the preference on the capture holds what the tick read and wrote`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()
        val directRead = AimiRecordedRead(AIMI_SEAM_PERSISTENCE_LAYER, "getFutureCob", emptyList(), JsonPrimitive(0.0))
        val write = AimiRecordedEffect(AIMI_SEAM_PERSISTENCE_LAYER, "deleteLastEventMatchingKeyword", listOf("sport"))
        var firstClock = 0L
        var secondClock = 0L

        recorder.recordTick(preferences, tickDate, { arguments() }) {
            firstClock = aimiWallClockMs()
            assertEquals(1.5f, pumpAgeCache.get())
            readLog.add(directRead)
            assertEquals(listOf(bolus), bolusCache.get())
            invocationCaches.getTdd24hTotalAmountState(tddCalculator)
            readLog.addEffect(write)
            preferences.put(DoubleKey.OApsAIMIMaxSMB, 3.0)
            secondClock = aimiWallClockMs()
        }
        val capture = assertNotNull(end(recorder))

        assertEquals(AIMI_REPLAY_SCHEMA_VERSION, capture.schemaVersion)
        assertEquals("session", capture.sessionId)
        assertEquals(0, capture.tickIndex)
        assertEquals(5, capture.ticksSinceEngineCreated)
        assertTrue(capture.zoneId.isNotEmpty())
        assertEquals(1_000L, capture.arguments.input.meta.wallClockEpochMs)
        assertSame(rt, capture.result)

        assertEquals(DoubleKey.OApsAIMIMaxSMB.defaultValue, capture.preferencesBefore.doubles[DoubleKey.OApsAIMIMaxSMB.key])
        assertEquals(3.0, capture.preferencesAfter.doubles[DoubleKey.OApsAIMIMaxSMB.key])
        assertEquals(true, capture.preferencesBefore.booleans[BooleanKey.AimiParityCaptureEnable.key])

        assertEquals(listOf(firstClock, secondClock), capture.clockReads)
        assertEquals(listOf(write), capture.effects)
        assertEquals(
            listOf(
                AimiRecordedRead(AIMI_SEAM_ARGUMENT, "extraDebug", emptyList(), JsonPrimitive("debug text")),
                AimiRecordedRead(AIMI_SEAM_ARGUMENT, "kinetics_view", emptyList(), JsonNull),
                AimiRecordedRead(AIMI_SEAM_CACHE, "pumpAgeDaysCache", emptyList(), JsonPrimitive(1.5f)),
                directRead,
                AimiRecordedRead(
                    AIMI_SEAM_CACHE,
                    "bolusCache",
                    emptyList(),
                    replayJsonElement(ListSerializer(AimiBolusDto.serializer()), listOf(bolus.toReplayDto())),
                ),
                AimiRecordedRead(
                    AIMI_SEAM_INVOCATION_CACHE,
                    DetermineBasalInvocationCaches.NAME_TDD_24H,
                    emptyList(),
                    JsonObject(mapOf("state" to JsonPrimitive("Fresh"), "ageMs" to JsonPrimitive(1200L), "value" to JsonPrimitive(41.5))),
                ),
            ),
            capture.reads,
        )

        assertEquals(1, seamRequests)
        assertEquals(1, recorder.recordedTicks)
        assertEquals(0, recorder.failedTicks)
        assertNothingAttached()
    }

    @Test
    fun `a capture goes through JSON text`() {
        switchOn()
        val recorder = recorder()

        recorder.recordTick(preferences, tickDate, { arguments() }) { pumpAgeCache.get() }
        val capture = assertNotNull(end(recorder))
        val decoded = AimiReplayCapture.decodeFromString(capture.encodeToString())

        assertEquals(capture.reads, decoded.reads)
        assertEquals(capture.clockReads, decoded.clockReads)
        assertEquals(capture.preferencesBefore, decoded.preferencesBefore)
        assertEquals(capture.sessionId, decoded.sessionId)
    }

    @Test
    fun `ticks are numbered in order and the session stops at its limit`() {
        switchOn()
        val recorder = recorder(maxTicks = 2)

        val indexes = (0 until 3).map {
            recorder.recordTick(preferences, tickDate, { arguments() }) { pumpAgeCache.get() }
            end(recorder)?.tickIndex
        }

        assertEquals(listOf(0, 1, null), indexes)
        assertEquals(2, seamRequests)
        assertEquals(2, recorder.recordedTicks)
        assertEquals(0, recorder.failedTicks)
        assertNothingAttached()
    }

    @Test
    fun `a tick that throws is thrown on and leaves nothing attached`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()

        val thrown = assertFailsWith<IllegalStateException> {
            recorder.recordTick(preferences, tickDate, { arguments() }) {
                pumpAgeCache.get()
                error("the tick failed")
            }
        }

        assertEquals("the tick failed", thrown.message)
        assertNull(end(recorder))
        assertEquals(0, recorder.recordedTicks)
        assertEquals(0, recorder.failedTicks)
        assertNothingAttached()

        // The next tick is recorded as the first one of the session, without the reads of the failed one.
        recorder.recordTick(preferences, tickDate, { arguments() }) { bolusCache.get() }
        val capture = assertNotNull(end(recorder))
        assertEquals(0, capture.tickIndex)
        assertEquals(listOf("extraDebug", "kinetics_view", "bolusCache"), capture.reads.map { it.method })
    }

    @Test
    fun `a failure inside the recorder does not reach the tick`() {
        switchOn()
        seedInvocationCaches()
        val recorder = AimiReplayRecorder(seams = { error("no seams") }, sessionId = "session")

        val result = recorder.recordTick(preferences, tickDate, { arguments() }) { "tick result" }

        assertEquals("tick result", result)
        assertNull(end(recorder))
        assertEquals(1, recorder.failedTicks)
        assertEquals(0, recorder.recordedTicks)
        assertNothingAttached()
    }

    @Test
    fun `a preference that cannot be read does not reach the tick`() {
        seedInvocationCaches()
        preferences.switchReadFails = true
        val recorder = recorder()

        val result = recorder.recordTick(preferences, tickDate, { arguments() }) { "tick result" }

        assertEquals("tick result", result)
        assertNull(end(recorder))
        assertEquals(1, recorder.failedTicks)
        assertEquals(0, seamRequests)
        assertNothingAttached()
    }

    @Test
    fun `a tick that was never ended is dropped when the next one begins`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()

        recorder.beginTick(preferences, tickDate)
        pumpAgeCache.get()
        recorder.recordTick(preferences, tickDate, { arguments() }) { bolusCache.get() }
        val capture = assertNotNull(end(recorder))

        assertEquals(1, recorder.failedTicks)
        assertEquals(0, capture.tickIndex)
        assertEquals(listOf("extraDebug", "kinetics_view", "bolusCache"), capture.reads.map { it.method })
        assertNothingAttached()
    }

    @Test
    fun `a value that cannot be written is marked and the cache still gives it`() {
        switchOn()
        val value = NoText()
        val cache = AimiSingleFlightCache<Any>(value, name = "noTextCache")
        val recorder = AimiReplayRecorder(
            seams = { AimiReplaySeams(readLog, listOf(cache), invocationCaches, ticksSinceEngineCreated = 0) },
            sessionId = "session",
        )

        recorder.recordTick(preferences, tickDate, { arguments() }) { assertSame(value, cache.get()) }
        val capture = assertNotNull(end(recorder))

        val result = capture.reads.single { it.method == "noTextCache" }.result as JsonObject
        assertTrue(result.containsKey(AIMI_READ_NOT_ENCODED_KEY))
        assertEquals(0, recorder.failedTicks)
    }

    @Test
    fun `the copy block runs only for a recorded tick`() {
        seedInvocationCaches()
        val recorder = recorder()
        var copies = 0

        val copy = {
            copies++
            arguments()
        }

        recorder.recordTick(preferences, tickDate, copy) { assertFalse(recorder.isRecording) }
        assertEquals(0, copies)

        switchOn()
        recorder.recordTick(preferences, tickDate, copy) { assertTrue(recorder.isRecording) }
        assertEquals(1, copies)
        assertNotNull(end(recorder))
        assertFalse(recorder.isRecording)
    }

    @Test
    fun `the capture holds the arguments as they were before the tick`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()
        val profile = zeroedAimiProfile().also { it.current_basal = 1.0 }
        val mealData = MealData(mealCOB = 0.0)
        val currentTemp = CurrentTemp(duration = 30, rate = 0.5, minutesrunning = 7)
        val innerIob = IobTotal(time = 1_000L, iob = 0.4)
        val iobArray = arrayOf(IobTotal(time = 1_000L, iob = 0.5, iobWithZeroTemp = innerIob))
        val autosens = AutosensResult(ratio = 1.1)

        recorder.recordTick(preferences, tickDate, { arguments(profile, mealData, currentTemp, iobArray, autosens) }) {
            // The tick changes its arguments in place, as `determine_basal` does.
            profile.current_basal = 2.0
            mealData.mealCOB = 30.0
            currentTemp.rate = 9.0
            iobArray[0].iob = 9.0
            innerIob.iob = 9.0
            autosens.ratio = 9.0
        }
        val capture = assertNotNull(end(recorder))

        assertEquals(1.0, capture.arguments.input.profile.profile.current_basal)
        assertEquals(0.0, capture.arguments.input.meal.cobG.valueOrNull)
        val full = assertNotNull(capture.fullArguments)
        assertEquals(1.0, full.profile.current_basal)
        assertEquals(0.0, full.mealData.mealCOB)
        assertEquals(CurrentTemp(duration = 30, rate = 0.5, minutesrunning = 7), full.currentTemp)
        assertEquals(0.5, full.iobArray.single().iob)
        assertEquals(0.4, full.iobArray.single().iobWithZeroTemp?.iob)
        assertEquals(1.1, full.autosens.ratio)
        assertTrue(full.microBolusAllowed)
    }

    @Test
    fun `the version 1 part says that an SMB is allowed when the tick was allowed one`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()

        recorder.recordTick(preferences, tickDate, { arguments() }) { pumpAgeCache.get() }
        val input = assertNotNull(end(recorder)).arguments.input

        assertTrue(input.pump.pumpCanSmb)
        assertTrue(input.config.values.apsUseSmb)
        assertTrue(input.capabilities.closedLoopAllowed)
    }

    @Test
    fun `the capture holds the DateUtil values of the tick thread`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()

        recorder.recordTick(preferences, tickDate, { arguments() }) {
            readLog.addDateUtilNow(5L)
            readLog.addDateUtilNow(7L)
        }
        val capture = assertNotNull(end(recorder))

        assertEquals(listOf(5L, 7L), capture.dateUtilReads)
    }

    @Test
    fun `a repeated glucose read is written as a reference in the capture`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()
        val table = JsonArray(listOf(JsonPrimitive(100.0), JsonPrimitive(101.0)))
        val read = AimiRecordedRead(AIMI_SEAM_GLUCOSE_TABLE, "getBucketedDataTableCopy", emptyList(), table)

        recorder.recordTick(preferences, tickDate, { arguments() }) {
            readLog.add(read)
            readLog.add(read)
        }
        val capture = assertNotNull(end(recorder))

        // The two argument reads come first, so the first table read is at position 2.
        assertEquals(table, capture.reads[2].result)
        assertEquals(JsonObject(mapOf(AIMI_READ_SAME_AS_KEY to JsonPrimitive(2))), capture.reads[3].result)
        assertEquals(listOf(table, table), expandRepeatedReads(capture.reads).drop(2).map { it.result })
    }

    @Test
    fun `a copy block that throws drops the capture and the tick still runs`() {
        switchOn()
        seedInvocationCaches()
        val recorder = recorder()

        val result = recorder.recordTick(preferences, tickDate, { error("no copy") }) { "tick result" }

        assertEquals("tick result", result)
        assertNull(end(recorder))
        assertEquals(1, recorder.failedTicks)
        assertNothingAttached()
    }

    @Test
    fun `the cache snapshots of the engine go through their transfer types`() {
        val tir = DetermineBasalaimiSMB2.TirWarmupSnapshot(tir1DayInRange = 71.5, tir1DayReadings = 288, lastHourTirAbove = null, tirBasal3Below = 2.25)
        val carbs = DetermineBasalaimiSMB2.CarbContextSnapshot(
            lastCarbTimestamp = 5L,
            lastCarbAgeMin = 12,
            futureCarbs = 1.5f,
            effectiveCob = 20f,
            recentNotes = emptyList(),
        )
        val point = PhaseSpaceState(
            timestamp = 9L,
            bg = 140.0,
            bgDelta = 2.0,
            bgAccel = -0.5,
            insulinActivity = 0.4,
            iob = 1.2,
            pkpdStage = ActivityStage.PEAK,
            timeSinceLastBolus = 35,
        )

        assertEquals(tir, aimiReplayJson.decodeFromJsonElement(AimiTirWarmupDto.serializer(), replayValueElement(tir)).toModel())
        assertEquals(carbs, aimiReplayJson.decodeFromJsonElement(AimiCarbContextDto.serializer(), replayValueElement(carbs)).toModel())
        assertEquals(
            listOf(point),
            aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiPhaseSpaceStateDto.serializer()), replayValueElement(listOf(point))).map { it.toModel() },
        )
    }

    @Test
    fun `a value with no transfer type is written as its text`() {
        assertEquals(JsonPrimitive("NoDto(steps=7)"), replayValueElement(NoDto(steps = 7)))
        assertEquals(JsonNull, replayValueElement(null))
        assertEquals(JsonPrimitive(12L), replayValueElement(12L))
    }

    @Test
    fun `a sparse array is written as key and value pairs`() {
        val array = LongSparseArray<TDD>()
        array.put(3L, TDD(timestamp = 1L, utcOffset = 0L, totalAmount = 2.0))

        val entries = aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiTddEntryDto.serializer()), replayValueElement(array))

        assertEquals(array.toTddEntryDtos(), entries)
    }

    @Test
    fun `a missing state is written with its reason`() {
        assertEquals(
            JsonObject(mapOf("state" to JsonPrimitive("Missing"), "reason" to JsonPrimitive("tdd24h_missing"))),
            replayStateElement(AsyncDataState.Missing("tdd24h_missing")),
        )
    }

    @Test
    fun `two session ids differ and have sixteen hex digits`() {
        val first = newReplaySessionId()
        val second = newReplaySessionId()

        assertEquals(16, first.length)
        assertTrue(first.all { it in '0'..'9' || it in 'a'..'f' })
        assertFalse(first == second)
    }
}
