package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.plugins.aps.openAPS.DeltaCalculator
import app.aaps.plugins.aps.openAPSAIMI.AimiBgFeatures
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
import app.aaps.plugins.aps.openAPSAIMI.MapPreferences
import app.aaps.plugins.aps.openAPSAIMI.NoOpAapsLogger
import app.aaps.plugins.aps.openAPSAIMI.TimestampedBgSample
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * The glucose reads of the tick: the table the engine reads itself, what it gets from its glucose
 * calculator, and the rule that writes a repeated read only once.
 */
class RecordingGlucoseTest {

    /** A glucose value that is the sum of three numbers, so its last bits matter. */
    private val sum = 110.0 + 0.1 + 0.2

    private fun row(timestamp: Long, value: Double, smoothed: Double? = null) = InMemoryGlucoseValue(
        timestamp = timestamp,
        value = value,
        trendArrow = TrendArrow.FLAT,
        smoothed = smoothed,
        calibrated = null,
        filledGap = false,
        sourceSensor = SourceSensor.DEXCOM_G6_NATIVE,
    )

    /** Three rows, newest first, 5 minutes apart. */
    private fun table(): MutableList<InMemoryGlucoseValue> =
        mutableListOf(row(900_000L, 110.0, smoothed = sum), row(600_000L, 105.0), row(300_000L, 100.0))

    private fun decodeTable(read: AimiRecordedRead): List<InMemoryGlucoseValue> =
        aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiBucketedGlucoseDto.serializer()), read.result).map { it.toModel() }

    private fun calculator(store: TableOnlyStore, clock: SteppingDateUtil = SteppingDateUtil(1_000_000L)) = GlucoseStatusCalculatorAimi(
        log = NoOpAapsLogger,
        iobCobCalculator = StoreOnlyIobCobCalculator(store),
        dateUtil = clock,
        fmt = PlainDecimalFormatter,
        deltaCalculator = DeltaCalculator(NoOpAapsLogger),
        preferences = MapPreferences(),
    )

    @Test
    fun withNoOpenTickTheStoreIsHandedOutWithNoWrapper() {
        val log = AimiReadLog()
        val store = TableOnlyStore(table())
        val recording = RecordingIobCobCalculator(StoreOnlyIobCobCalculator(store), log)

        assertSame(store, recording.ads)
        assertSame(store.table, recording.ads.getBucketedDataTableCopy())
        assertEquals(1, store.tableReads)
        assertTrue(log.end().isEmpty())
    }

    @Test
    fun aTableReadIsPassedOnAndRecordedWithEveryField() {
        val log = AimiReadLog()
        val store = TableOnlyStore(table())
        val recording = RecordingIobCobCalculator(StoreOnlyIobCobCalculator(store), log)

        log.begin()
        val result = recording.ads.getBucketedDataTableCopy()
        val read = log.end().single()

        assertSame(store.table, result)
        assertEquals(1, store.tableReads)
        assertEquals(AIMI_SEAM_GLUCOSE_TABLE, read.seam)
        assertEquals("getBucketedDataTableCopy", read.method)
        assertEquals(emptyList(), read.arguments)
        val decoded = decodeTable(read)
        assertEquals(table(), decoded)
        assertEquals(sum.toRawBits(), assertNotNull(decoded[0].smoothed).toRawBits())
        assertEquals(sum, decoded[0].recalculated)
    }

    @Test
    fun aMissingTableIsRecordedAsNull() {
        val log = AimiReadLog()
        val recording = RecordingIobCobCalculator(StoreOnlyIobCobCalculator(TableOnlyStore(null)), log)

        log.begin()
        assertNull(recording.ads.getBucketedDataTableCopy())

        assertEquals(JsonNull, log.end().single().result)
    }

    @Test
    fun theStoreIsSetOnTheRealCalculator() {
        val inner = StoreOnlyIobCobCalculator(TableOnlyStore(null))
        val recording = RecordingIobCobCalculator(inner, AimiReadLog())
        val other = TableOnlyStore(table())

        recording.ads = other

        assertSame(other, inner.ads)
    }

    @Test
    fun aRowGoesThroughJsonTextWithNanAndNegativeZero() {
        val row = InMemoryGlucoseValue(
            timestamp = 5L,
            value = -0.0,
            trendArrow = TrendArrow.FORTY_FIVE_UP,
            smoothed = Double.NaN,
            calibrated = sum,
            filledGap = true,
            sourceSensor = SourceSensor.LIBRE_3,
        )

        val text = aimiReplayJson.encodeToString(AimiBucketedGlucoseDto.serializer(), row.toReplayDto())
        val back = aimiReplayJson.decodeFromString(AimiBucketedGlucoseDto.serializer(), text).toModel()

        assertEquals((-0.0).toRawBits(), back.value.toRawBits())
        assertTrue(assertNotNull(back.smoothed).isNaN())
        assertEquals(sum.toRawBits(), assertNotNull(back.calibrated).toRawBits())
        assertEquals(row.copy(smoothed = null), back.copy(smoothed = null))
    }

    @Test
    fun withNoRecorderCallTheCalculatorResultsAreNotRecorded() {
        val log = AimiReadLog()
        val store = TableOnlyStore(table())
        val real = calculator(store)
        val recording = RecordingGlucoseCalculator({ real }, log)

        assertEquals(listOf(sum.toFloat(), 105f, 100f), recording.getRecentGlucose())
        assertTrue(log.end().isEmpty())
    }

    @Test
    fun theListsOfTheCalculatorArePassedOnAndRecorded() {
        val log = AimiReadLog()
        val real = calculator(TableOnlyStore(table()))
        val recording = RecordingGlucoseCalculator({ real }, log)

        log.begin()
        val recent = recording.getRecentGlucose()
        val windowed = recording.getBucketedGlucoseSinceMinutes(5)
        val reads = log.end()

        assertEquals(listOf(sum.toFloat(), 105f, 100f), recent)
        assertEquals(listOf(TimestampedBgSample(900_000L, sum), TimestampedBgSample(600_000L, 105.0)), windowed)
        assertEquals(listOf("getRecentGlucose", "getBucketedGlucoseSinceMinutes"), reads.map { it.method })
        assertEquals(listOf(AIMI_SEAM_GLUCOSE_CALCULATOR, AIMI_SEAM_GLUCOSE_CALCULATOR), reads.map { it.seam })
        assertEquals(listOf(emptyList(), listOf("5")), reads.map { it.arguments })
        assertEquals(recent, aimiReplayJson.decodeFromJsonElement(ListSerializer(Float.serializer()), reads[0].result))
        assertEquals(
            windowed,
            aimiReplayJson.decodeFromJsonElement(ListSerializer(AimiTimedGlucoseDto.serializer()), reads[1].result).map { it.toModel() },
        )
    }

    @Test
    fun theResultOfComputeIsPassedOnAndRecorded() {
        val log = AimiReadLog()
        val rows = (0 until 8).map { index -> row(timestamp = 3_000_000L - index * 300_000L, value = 150.0 - index * index) }.toMutableList()
        val real = calculator(TableOnlyStore(rows), SteppingDateUtil(3_000_000L))
        val recording = RecordingGlucoseCalculator({ real }, log)

        log.begin()
        val pack = recording.compute(true)
        val features = recording.getAimiFeatures(true)
        val reads = log.end()

        val status = assertNotNull(pack.gs)
        assertEquals(150.0, status.glucose)
        assertEquals(SourceSensor.DEXCOM_G6_NATIVE, status.sourceSensor)
        assertEquals(listOf("compute", "getAimiFeatures"), reads.map { it.method })
        assertEquals(listOf(listOf("true"), listOf("true")), reads.map { it.arguments })
        assertEquals(pack, aimiReplayJson.decodeFromJsonElement(AimiGlucosePackDto.serializer(), reads[0].result).toModel())
        assertEquals(features, aimiReplayJson.decodeFromJsonElement(AimiBgFeaturesDto.serializer(), reads[1].result).toModel())
    }

    @Test
    fun aCalculatorWithNoDataIsRecordedAsAnEmptyResult() {
        val log = AimiReadLog()
        val real = calculator(TableOnlyStore(null))
        val recording = RecordingGlucoseCalculator({ real }, log)

        log.begin()
        val pack = recording.compute(true)
        val features = recording.getAimiFeatures(true)
        val reads = log.end()

        assertEquals(GlucoseStatusCalculatorAimi.Result(null, null), pack)
        assertNull(features)
        assertEquals(AimiGlucosePackDto(gs = null, features = null), aimiReplayJson.decodeFromJsonElement(AimiGlucosePackDto.serializer(), reads[0].result))
        assertEquals(JsonNull, reads[1].result)
    }

    @Test
    fun theResultOfComputeGoesThroughJsonTextWithNanAndNegativeZero() {
        val pack = GlucoseStatusCalculatorAimi.Result(
            gs = GlucoseStatusAIMI(glucose = sum, delta = -0.0, duraISFminutes = 35.0, sourceSensor = SourceSensor.LIBRE_3),
            features = AimiBgFeatures(
                accel = -0.0,
                delta5Prev = sum,
                delta5Next = Double.NaN,
                corrR2 = 0.9,
                parabolaMinutes = 25.0,
                a0 = 1.0,
                a1 = 2.0,
                a2 = 3.0,
                stable5pctMinutes = 35.0,
                stable5pctAverage = 101.5,
                combinedDelta = 1.5,
                isNightGrowthCandidate = true,
            ),
        )

        val text = aimiReplayJson.encodeToString(AimiGlucosePackDto.serializer(), pack.toReplayDto())
        val back = aimiReplayJson.decodeFromString(AimiGlucosePackDto.serializer(), text).toModel()

        assertEquals(pack.gs, back.gs)
        assertEquals((-0.0).toRawBits(), assertNotNull(back.gs).delta.toRawBits())
        val features = assertNotNull(back.features)
        assertEquals((-0.0).toRawBits(), features.accel.toRawBits())
        assertEquals(sum.toRawBits(), features.delta5Prev.toRawBits())
        assertTrue(features.delta5Next.isNaN())
        assertEquals(pack.features?.copy(delta5Next = 0.0), features.copy(delta5Next = 0.0))
    }

    private fun tableRead(vararg values: Double) = AimiRecordedRead(
        AIMI_SEAM_GLUCOSE_TABLE,
        "getBucketedDataTableCopy",
        emptyList(),
        JsonArray(values.map { JsonPrimitive(it) }),
    )

    private fun reference(position: Int) = JsonObject(mapOf(AIMI_READ_SAME_AS_KEY to JsonPrimitive(position)))

    @Test
    fun aRepeatedGlucoseReadKeepsOnlyAReferenceToTheFirst() {
        val first = tableRead(100.0, 101.0)
        val changed = tableRead(100.0, 101.0, 102.0)
        val recent = AimiRecordedRead(AIMI_SEAM_GLUCOSE_CALCULATOR, "getRecentGlucose", emptyList(), JsonArray(listOf(JsonPrimitive(100.0), JsonPrimitive(101.0))))
        val other = AimiRecordedRead(AIMI_SEAM_PERSISTENCE_LAYER, "getFutureCob", emptyList(), JsonPrimitive(0.0))
        // The same content, made again: the reads are compared by content and not by identity.
        val reads = listOf(other, first, tableRead(100.0, 101.0), recent, changed, tableRead(100.0, 101.0), recent.copy(), changed.copy())

        val shortened = shortenRepeatedReads(reads)

        assertEquals(
            listOf(other.result, first.result, reference(1), recent.result, changed.result, reference(1), reference(3), reference(4)),
            shortened.map { it.result },
        )
        assertEquals(reads.map { Triple(it.seam, it.method, it.arguments) }, shortened.map { Triple(it.seam, it.method, it.arguments) })
        assertEquals(reads, expandRepeatedReads(shortened))
    }

    @Test
    fun aReadWithOtherArgumentsOrOfAnotherSeamIsNotAReference() {
        val samples = JsonArray(listOf(JsonPrimitive(1.0)))
        val reads = listOf(
            AimiRecordedRead(AIMI_SEAM_GLUCOSE_CALCULATOR, "getBucketedGlucoseSinceMinutes", listOf("60"), samples),
            AimiRecordedRead(AIMI_SEAM_GLUCOSE_CALCULATOR, "getBucketedGlucoseSinceMinutes", listOf("120"), samples),
            AimiRecordedRead(AIMI_SEAM_CACHE, "bolusCache", emptyList(), samples),
            AimiRecordedRead(AIMI_SEAM_CACHE, "bolusCache", emptyList(), samples),
            AimiRecordedRead(AIMI_SEAM_GLUCOSE_TABLE, "getBucketedDataTableCopy", emptyList(), JsonNull),
            AimiRecordedRead(AIMI_SEAM_GLUCOSE_TABLE, "getBucketedDataTableCopy", emptyList(), JsonNull),
        )

        assertEquals(reads, shortenRepeatedReads(reads))
        assertEquals(reads, expandRepeatedReads(reads))
    }

    @Test
    fun aReferenceThatDoesNotPointBackIsAnError() {
        val forward = listOf(tableRead(1.0).copy(result = reference(1)), tableRead(1.0))
        val chained = listOf(tableRead(1.0), tableRead(1.0).copy(result = reference(0)), tableRead(1.0).copy(result = reference(1)))

        assertFailsWith<IllegalArgumentException> { expandRepeatedReads(forward) }
        assertFailsWith<IllegalArgumentException> { expandRepeatedReads(chained) }
    }
}
