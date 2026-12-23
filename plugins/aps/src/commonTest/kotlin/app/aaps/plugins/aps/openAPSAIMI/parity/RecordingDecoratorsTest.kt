package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.stats.TIR
import app.aaps.core.interfaces.stats.TddCalculator
import app.aaps.core.interfaces.stats.TirCalculator
import app.aaps.plugins.aps.openAPSAIMI.TherapyNotePersistence
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The recording decorators must pass every call on unchanged, and must write what the tick read.
 */
class RecordingDecoratorsTest {

    private val sum = 0.1 + 0.2

    private fun bolus(timestamp: Long, amount: Double) = BS(
        timestamp = timestamp,
        utcOffset = 0L,
        amount = amount,
        type = BS.Type.SMB,
        iCfg = ICfg(insulinLabel = "label", insulinEndTime = 21_600_000L, insulinPeakTime = 2_700_000L, concentration = 1.0),
    )

    private fun note(timestamp: Long, text: String) = TE(
        timestamp = timestamp,
        utcOffset = 0L,
        type = TE.Type.NOTE,
        note = text,
        glucoseUnit = GlucoseUnit.MGDL,
    )

    /**
     * [TherapyNotePersistence] with three more answers. Every call it does not answer throws, which
     * is used below to check that an exception goes through the decorator.
     */
    private class FakePersistence(
        base: PersistenceLayer,
        private val boluses: List<BS>,
        private val futureCob: Double,
    ) : PersistenceLayer by base {

        var bolusCalls = 0

        override suspend fun getBolusesFromTime(startTime: Long, ascending: Boolean): List<BS> {
            bolusCalls++
            return boluses
        }

        override suspend fun getNewestBolusOfType(type: BS.Type): BS? = null
        override suspend fun getFutureCob(): Double = futureCob
    }

    private fun persistence(
        events: List<TE> = emptyList(),
        boluses: List<BS> = emptyList(),
        futureCob: Double = 0.0,
    ) = FakePersistence(TherapyNotePersistence(events), boluses, futureCob)

    @Test
    fun nothingIsRecordedWhenNoTickIsOpen() = runTest {
        val log = AimiReadLog()
        val boluses = listOf(bolus(timestamp = 1L, amount = 1.0))
        val recording = RecordingPersistenceLayer(persistence(boluses = boluses), log)

        assertSame(boluses, recording.getBolusesFromTime(0L, true))
        assertFalse(log.isOpen)
        assertTrue(log.end().isEmpty())
    }

    @Test
    fun aListReadIsPassedOnAndRecorded() = runTest {
        val log = AimiReadLog()
        val boluses = listOf(bolus(timestamp = 10L, amount = sum), bolus(timestamp = 20L, amount = Double.NaN))
        val fake = persistence(boluses = boluses)
        val recording = RecordingPersistenceLayer(fake, log)

        log.begin()
        val result = recording.getBolusesFromTime(5L, false)
        val reads = log.end()

        assertSame(boluses, result)
        assertEquals(1, fake.bolusCalls)
        assertEquals(1, reads.size)
        val read = reads.single()
        assertEquals(AIMI_SEAM_PERSISTENCE_LAYER, read.seam)
        assertEquals("getBolusesFromTime", read.method)
        assertEquals(listOf("5", "false"), read.arguments)

        val decoded = aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiBolusDto.serializer()), read.result)
        assertEquals(2, decoded.size)
        assertEquals(boluses[0].toReplayDto(), decoded[0])
        assertEquals(sum.toRawBits(), decoded[0].amount.toRawBits())
        assertEquals(Double.NaN.toRawBits(), decoded[1].amount.toRawBits())
        assertEquals(20L, decoded[1].toModel().timestamp)
    }

    @Test
    fun aRecordedReadWithNanGoesThroughJsonText() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(futureCob = Double.NaN), log)

        log.begin()
        assertTrue(recording.getFutureCob().isNaN())
        val read = log.end().single()

        val text = aimiReplayJson.encodeToString(AimiRecordedRead.serializer(), read)
        val back = aimiReplayJson.decodeFromString(AimiRecordedRead.serializer(), text)
        assertEquals(read, back)
        assertTrue(aimiReplayJson.decodeFromJsonElement(Double.serializer(), back.result).isNaN())
    }

    @Test
    fun aNullResultIsRecordedAsJsonNull() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(), log)

        log.begin()
        assertNull(recording.getNewestBolusOfType(BS.Type.SMB))
        val read = log.end().single()

        assertEquals("getNewestBolusOfType", read.method)
        assertEquals(listOf("SMB"), read.arguments)
        assertEquals(JsonNull, read.result)
    }

    @Test
    fun theTwoTherapyEventOverloadsDifferByArgumentCount() = runTest {
        val log = AimiReadLog()
        val events = listOf(note(timestamp = 100L, text = "sport"))
        val recording = RecordingPersistenceLayer(persistence(events = events), log)

        log.begin()
        assertSame(events, recording.getTherapyEventDataFromTime(50L, true))
        val read = log.end().single()

        assertEquals("getTherapyEventDataFromTime", read.method)
        assertEquals(listOf("50", "true"), read.arguments)
        val decoded = aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiTherapyEventDto.serializer()), read.result)
        assertEquals(events.map { it.toReplayDto() }, decoded)
    }

    @Test
    fun anExceptionOfTheRealCallIsThrownOnAndRecorded() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(), log)

        log.begin()
        val thrown = assertFailsWith<IllegalStateException> { recording.getUserEntryDataFromTime(1L) }
        val read = log.end().single()

        assertEquals("getUserEntryDataFromTime", read.method)
        assertEquals(listOf("1"), read.arguments)
        val result = read.result as JsonObject
        val text = result[AIMI_READ_THROWN_KEY] as JsonPrimitive
        assertTrue(text.content.contains(thrown.message.orEmpty()))
    }

    @Test
    fun anExceptionIsThrownOnWhenNoTickIsOpen() = runTest {
        val recording = RecordingPersistenceLayer(persistence(), AimiReadLog())
        assertFailsWith<IllegalStateException> { recording.getUserEntryDataFromTime(1L) }
    }

    @Test
    fun aWriteIsPassedOnAndRecordedAsAnEffect() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(), log)

        log.begin()
        recording.deleteLastEventMatchingKeyword("sport")
        val tick = log.endTick()

        assertTrue(tick.reads.isEmpty())
        assertEquals(
            listOf(AimiRecordedEffect(AIMI_SEAM_PERSISTENCE_LAYER, "deleteLastEventMatchingKeyword", listOf("sport"))),
            tick.effects,
        )
    }

    @Test
    fun aWriteThatThrowsIsStillRecordedAndThrownOn() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(), log)
        val event = note(timestamp = 7L, text = "sport")

        log.begin()
        assertFailsWith<IllegalStateException> { recording.insertOrUpdateTherapyEvent(event) }
        val effect = log.endTick().effects.single()

        assertEquals("insertOrUpdateTherapyEvent", effect.method)
        val recorded = aimiReplayJson.decodeFromString(AimiTherapyEventDto.serializer(), effect.arguments.single())
        assertEquals(event.toReplayDto(), recorded)
    }

    @Test
    fun aWriteIsNotRecordedWhenNoTickIsOpen() = runTest {
        val log = AimiReadLog()
        val recording = RecordingPersistenceLayer(persistence(), log)

        recording.deleteLastEventMatchingKeyword("sport")

        assertTrue(log.endTick().effects.isEmpty())
    }

    @Test
    fun aReadThatComesBackAfterTheTickIsCountedAsLate() {
        val log = AimiReadLog()
        val read = AimiRecordedRead("seam", "late", emptyList(), JsonNull)

        log.begin()
        log.add(read)
        assertEquals(0, log.lateReads)
        log.end()
        log.add(read)

        assertEquals(1, log.lateReads)
        log.begin()
        assertTrue(log.end().isEmpty())
    }

    @Test
    fun aFailingEncoderDoesNotChangeTheResult() {
        val log = AimiReadLog()
        log.begin()
        val value = log.recordRead<Int>(
            seam = "test",
            method = "broken",
            arguments = { error("no arguments") },
            encode = { error("no encoder") },
        ) { 42 }
        val read = log.end().single()

        assertEquals(42, value)
        assertEquals(1, read.arguments.size)
        assertTrue(read.arguments.single().startsWith(AIMI_READ_NOT_ENCODED_KEY))
        val result = read.result as JsonObject
        assertTrue(result.containsKey(AIMI_READ_NOT_ENCODED_KEY))
    }

    @Test
    fun theLogKeepsOrderAndIsEmptiedByEnd() {
        val log = AimiReadLog()
        val first = AimiRecordedRead("seam", "first", emptyList(), JsonNull)
        val second = AimiRecordedRead("seam", "second", listOf("1"), JsonPrimitive(1))

        log.add(first)
        log.begin()
        assertTrue(log.isOpen)
        log.add(first)
        log.add(second)
        assertEquals(listOf(first, second), log.end())
        assertFalse(log.isOpen)

        log.add(second)
        log.begin()
        assertTrue(log.end().isEmpty())
    }

    private fun tdd(timestamp: Long, total: Double) = TDD(timestamp = timestamp, utcOffset = 0L, totalAmount = total)

    /** Answers the functions that are recorded. The others must not be reached. */
    private class FakeTddCalculator(
        private val days: LongSparseArray<TDD>?,
        private val daily: TDD?,
        private val interval: TDD? = null,
    ) : TddCalculator {

        private fun unused(): Nothing = error("FakeTddCalculator: unused function")

        override suspend fun calculate(timestamp: Long, days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = unused()
        override suspend fun calculate(days: Long, allowMissingDays: Boolean): LongSparseArray<TDD>? = this.days
        override suspend fun calculateToday(): TDD? = null
        override suspend fun calculateDaily(startHours: Long, endHours: Long): TDD? = daily
        override suspend fun calculateDaily(timestamp: Long, startHours: Long, endHours: Long): TDD? = unused()
        override suspend fun calculateInterval(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? = interval
        override suspend fun calculateIntervalWithCachedDays(startTime: Long, endTime: Long, allowMissingData: Boolean): TDD? = unused()
        override fun averageTDD(tdds: LongSparseArray<TDD>?): AverageTDD? =
            if (tdds == null || tdds.size() == 0) null else AverageTDD(data = tdds.valueAt(0), allDaysHaveCarbs = false)
    }

    @Test
    fun tddCalculatorReadsAreRecorded() = runTest {
        val days = LongSparseArray<TDD>()
        days.put(1_000L, tdd(timestamp = 1_000L, total = sum))
        days.put(2_000L, tdd(timestamp = 2_000L, total = Double.NaN))
        val daily = tdd(timestamp = 3_000L, total = 42.0)
        val log = AimiReadLog()
        val recording = RecordingTddCalculator(FakeTddCalculator(days, daily), log)

        log.begin()
        val calculated = recording.calculate(2L, false)
        val average = recording.averageTDD(calculated)
        val lastDay = recording.calculateDaily(-24L, 0L)
        val today = recording.calculateToday()
        val noAverage = recording.averageTDD(null)
        val reads = log.end()

        assertSame(days, calculated)
        assertSame(daily, lastDay)
        assertNull(today)
        assertNull(noAverage)
        assertSame(days.valueAt(0), average?.data)
        assertEquals(listOf("calculate", "averageTDD", "calculateDaily", "calculateToday", "averageTDD"), reads.map { it.method })
        assertTrue(reads.all { it.seam == AIMI_SEAM_TDD_CALCULATOR })

        assertEquals(listOf("2", "false"), reads[0].arguments)
        val entries = aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiTddEntryDto.serializer()), reads[0].result)
        assertEquals(listOf(1_000L, 2_000L), entries.map { it.key })
        assertEquals(sum.toRawBits(), entries[0].value.totalAmount.toRawBits())
        assertTrue(entries[1].value.totalAmount.isNaN())

        assertEquals(listOf(reads[0].result.toString()), reads[1].arguments)
        val averageDto = aimiReplayJson.decodeFromJsonElement(AimiAverageTddDto.serializer(), reads[1].result)
        assertEquals(sum.toRawBits(), averageDto.data.totalAmount.toRawBits())

        assertEquals(listOf("-24", "0"), reads[2].arguments)
        assertEquals(daily.toReplayDto(), aimiReplayJson.decodeFromJsonElement(AimiTotalDailyDoseDto.serializer(), reads[2].result))
        assertEquals(JsonNull, reads[3].result)
        assertEquals(listOf("null"), reads[4].arguments)
        assertEquals(JsonNull, reads[4].result)
    }

    @Test
    fun anUnrecordedTddFunctionStillReachesTheRealCalculator() = runTest {
        val log = AimiReadLog()
        val recording = RecordingTddCalculator(FakeTddCalculator(null, null), log)

        log.begin()
        // `calculateIntervalWithCachedDays`, not `calculateInterval`: the tick started reading the
        // latter, so it is recorded now and no longer an example of a function that passes through.
        assertFailsWith<IllegalStateException> { recording.calculateIntervalWithCachedDays(0L, 1L, true) }
        assertTrue(log.end().isEmpty())
    }

    /**
     * The tick reads this for `adjustments.delivered_since_last_tick`, so it has to be recorded: a
     * read a tick makes and a capture does not hold cannot be replayed.
     */
    @Test
    fun calculateIntervalIsRecorded() = runTest {
        val interval = tdd(timestamp = 5_000L, total = 1.25)
        val log = AimiReadLog()
        val recording = RecordingTddCalculator(FakeTddCalculator(null, null, interval), log)

        log.begin()
        val answer = recording.calculateInterval(1_000L, 2_000L, true)
        val reads = log.end()

        assertSame(interval, answer)
        assertEquals(listOf("calculateInterval"), reads.map { it.method })
        assertEquals(listOf("1000", "2000", "true"), reads[0].arguments)
        assertEquals(interval.toReplayDto(), aimiReplayJson.decodeFromJsonElement(AimiTotalDailyDoseDto.serializer(), reads[0].result))
    }

    /** Gives one fixed array for every window, and sums like the real calculator does. */
    private class FakeTirCalculator(private val array: LongSparseArray<TIR>) : TirCalculator {

        override suspend fun calculate(days: Long, lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = array
        override fun calculateHour(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = array
        override fun calculateDaily(lowMgdl: Double, highMgdl: Double): LongSparseArray<TIR> = array
        override fun averageTIR(tirs: LongSparseArray<TIR>): TIR {
            val total = AimiReplayTir(date = 7L, lowThreshold = 70.0, highThreshold = 180.0)
            for (index in 0 until tirs.size()) {
                val tir = tirs.valueAt(index)
                total.below += tir.below
                total.inRange += tir.inRange
                total.above += tir.above
                total.error += tir.error
                total.count += tir.count
            }
            return total
        }
    }

    @Test
    fun tirCalculatorReadsAreRecorded() = runTest {
        val array = LongSparseArray<TIR>()
        array.put(1_000L, AimiReplayTir(date = 1_000L, lowThreshold = 65.0, highThreshold = 180.0).also { it.inRange(); it.inRange(); it.above() })
        array.put(2_000L, AimiReplayTir(date = 2_000L, lowThreshold = 65.0, highThreshold = 180.0).also { it.below() })
        val log = AimiReadLog()
        val recording = RecordingTirCalculator(FakeTirCalculator(array), log)

        log.begin()
        val days = recording.calculate(1L, 65.0, 180.0)
        val hour = recording.calculateHour(65.0, 180.0)
        val daily = recording.calculateDaily(65.0, 180.0)
        val average = recording.averageTIR(days)
        val reads = log.end()

        assertSame(array, days)
        assertSame(array, hour)
        assertSame(array, daily)
        assertEquals(4, average.count)
        assertEquals(listOf("calculate", "calculateHour", "calculateDaily", "averageTIR"), reads.map { it.method })
        assertTrue(reads.all { it.seam == AIMI_SEAM_TIR_CALCULATOR })

        assertEquals(listOf("1", "65.0", "180.0"), reads[0].arguments)
        assertEquals(listOf("65.0", "180.0"), reads[1].arguments)
        val entries = aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiTirEntryDto.serializer()), reads[0].result)
        assertEquals(array.toTirEntryDtos(), entries)
        assertEquals(reads[0].result, reads[1].result)
        assertEquals(reads[0].result, reads[2].result)

        assertEquals(listOf(reads[0].result.toString()), reads[3].arguments)
        val averageDto = aimiReplayJson.decodeFromJsonElement(AimiTirDto.serializer(), reads[3].result)
        assertEquals(average.toReplayDto(), averageDto)
        assertEquals(AimiTirDto(date = 7L, lowThreshold = 70.0, highThreshold = 180.0, below = 1, inRange = 2, above = 1, error = 0, count = 4), averageDto)
    }
}
