package app.aaps.plugins.aps.openAPSAIMI.parity

import app.aaps.core.data.iob.InMemoryGlucoseValue
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.interfaces.aps.GlucoseStatusAIMI
import app.aaps.plugins.aps.openAPSAIMI.AimiBgFeatures
import app.aaps.plugins.aps.openAPSAIMI.GlucoseStatusCalculatorAimi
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
 * The glucose reads a capture can hold: the table read through the IOB calculator of the engine,
 * the shape of the glucose calculator reads of an old capture, and the rule that writes a repeated
 * read only once. A tick of today makes none of these reads: the rows are its `glucose` argument.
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

    /**
     * The three transfer types below are written by no code any more. They are the shape of the
     * reads an old capture file holds under the seam `glucoseStatusCalculatorAimi`, from the time
     * when the tick asked its glucose calculator. The tests keep that shape readable.
     */
    @Test
    fun theListsOfAnOldCaptureStillDecode() {
        val recent = listOf(sum.toFloat(), 105f, 100f)
        val windowed = listOf(TimestampedBgSample(900_000L, sum), TimestampedBgSample(600_000L, 105.0))

        val recentText = aimiReplayJson.encodeToString(ListSerializer(Float.serializer()), recent)
        val windowedText = aimiReplayJson.encodeToString(ListSerializer(AimiTimedGlucoseDto.serializer()), windowed.map { it.toReplayDto() })

        assertEquals(recent, aimiReplayJson.decodeFromString(ListSerializer(Float.serializer()), recentText))
        assertEquals(windowed, aimiReplayJson.decodeFromString(ListSerializer(AimiTimedGlucoseDto.serializer()), windowedText).map { it.toModel() })
    }

    @Test
    fun anEmptyResultOfAnOldCaptureStillDecodes() {
        val text = aimiReplayJson.encodeToString(AimiGlucosePackDto.serializer(), GlucoseStatusCalculatorAimi.Result(null, null).toReplayDto())

        assertEquals(AimiGlucosePackDto(gs = null, features = null), aimiReplayJson.decodeFromString(AimiGlucosePackDto.serializer(), text))
        assertEquals(GlucoseStatusCalculatorAimi.Result(null, null), aimiReplayJson.decodeFromString(AimiGlucosePackDto.serializer(), text).toModel())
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
