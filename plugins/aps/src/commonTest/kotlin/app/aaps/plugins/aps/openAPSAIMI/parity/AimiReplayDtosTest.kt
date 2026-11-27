package app.aaps.plugins.aps.openAPSAIMI.parity

import androidx.collection.LongSparseArray
import app.aaps.core.data.aps.AverageTDD
import app.aaps.core.data.model.BS
import app.aaps.core.data.model.CA
import app.aaps.core.data.model.GV
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.HR
import app.aaps.core.data.model.ICfg
import app.aaps.core.data.model.IDs
import app.aaps.core.data.model.SC
import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TB
import app.aaps.core.data.model.TDD
import app.aaps.core.data.model.TE
import app.aaps.core.data.model.TrendArrow
import app.aaps.core.data.model.UE
import app.aaps.core.data.ue.Action
import app.aaps.core.data.ue.Sources
import app.aaps.core.data.ue.ValueWithUnit
import app.aaps.core.interfaces.stats.TIR
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The replay DTOs must give back what they were made from.
 *
 * Three doubles are used on purpose: NaN, `-0.0` and `0.1 + 0.2`. The last one is not `0.3`, so a
 * codec that rounds, or that prints fewer digits, fails on it.
 */
class AimiReplayDtosTest {

    private val sum = 0.1 + 0.2
    private val negativeZero = -0.0

    /** Ids like these must never reach a capture. */
    private val ids = IDs(nightscoutId = "ns-id-must-not-leak", pumpSerial = "serial-must-not-leak", pumpId = 77L)

    private fun bolus(amount: Double) = BS(
        id = 11L,
        version = 2,
        dateCreated = 1_700_000_000_000L,
        isValid = true,
        referenceId = 9L,
        ids = ids,
        timestamp = 1_700_000_100_000L,
        utcOffset = 3_600_000L,
        amount = amount,
        type = BS.Type.SMB,
        notes = "note",
        isBasalInsulin = false,
        iCfg = ICfg(insulinLabel = "label", insulinEndTime = 21_600_000L, insulinPeakTime = 2_700_000L, concentration = sum),
    )

    private fun <T> jsonRoundTrip(serializer: KSerializer<T>, value: T): T =
        aimiReplayJson.decodeFromString(serializer, aimiReplayJson.encodeToString(serializer, value))

    private fun <T> assertSameJson(serializer: KSerializer<T>, expected: T, actual: T) {
        assertEquals(aimiReplayJson.encodeToString(serializer, expected), aimiReplayJson.encodeToString(serializer, actual))
    }

    private fun assertSameBits(expected: Double, actual: Double) {
        assertEquals(expected.toRawBits(), actual.toRawBits())
    }

    @Test
    fun bolusKeepsItsFieldsAndTheExactBits() {
        val dto = bolus(amount = sum).toReplayDto()
        val back = dto.toModel().toReplayDto()
        assertEquals(dto, back)
        assertSameBits(sum, back.amount)
        assertSameBits(sum, back.iCfg.concentration)

        val overJson = jsonRoundTrip(AimiBolusDto.serializer(), dto)
        assertEquals(dto, overJson)
        assertSameBits(sum, overJson.amount)
        assertSameBits(sum, overJson.iCfg.concentration)
    }

    @Test
    fun bolusKeepsNanAndNegativeZero() {
        val nan = bolus(amount = Double.NaN).toReplayDto()
        assertSameBits(Double.NaN, nan.toModel().toReplayDto().amount)
        assertSameBits(Double.NaN, jsonRoundTrip(AimiBolusDto.serializer(), nan).amount)
        assertSameJson(AimiBolusDto.serializer(), nan, nan.toModel().toReplayDto())

        val zero = bolus(amount = negativeZero).toReplayDto()
        assertSameBits(negativeZero, zero.toModel().toReplayDto().amount)
        assertSameBits(negativeZero, jsonRoundTrip(AimiBolusDto.serializer(), zero).amount)
    }

    @Test
    fun infinitiesGoThroughJson() {
        val up = jsonRoundTrip(AimiBolusDto.serializer(), bolus(amount = Double.POSITIVE_INFINITY).toReplayDto())
        val down = jsonRoundTrip(AimiBolusDto.serializer(), bolus(amount = Double.NEGATIVE_INFINITY).toReplayDto())
        assertSameBits(Double.POSITIVE_INFINITY, up.amount)
        assertSameBits(Double.NEGATIVE_INFINITY, down.amount)
    }

    @Test
    fun idsAreNotInTheDtoAndComeBackEmpty() {
        val model = bolus(amount = 1.0)
        val json = aimiReplayJson.encodeToString(AimiBolusDto.serializer(), model.toReplayDto())
        assertFalse(json.contains("must-not-leak"))
        assertFalse(json.contains("pumpSerial"))
        assertFalse(json.contains("nightscoutId"))
        assertEquals(IDs(), model.toReplayDto().toModel().ids)
    }

    @Test
    fun aRecordWithEmptyIdsComesBackEqual() {
        val model = bolus(amount = sum).copy(ids = IDs())
        assertEquals(model, model.toReplayDto().toModel())
    }

    @Test
    fun temporaryBasalRoundTrip() {
        val model = TB(
            id = 3L,
            version = 1,
            dateCreated = 5L,
            isValid = false,
            referenceId = null,
            ids = ids,
            timestamp = 1_700_000_000_000L,
            utcOffset = -7_200_000L,
            type = TB.Type.EMULATED_PUMP_SUSPEND,
            isAbsolute = true,
            rate = negativeZero,
            duration = 1_800_000L,
        )
        val dto = model.toReplayDto()
        val back = dto.toModel().toReplayDto()
        assertEquals(dto, back)
        assertSameBits(negativeZero, back.rate)
        assertSameBits(negativeZero, jsonRoundTrip(AimiTemporaryBasalDto.serializer(), dto).rate)

        val nan = dto.copy(rate = Double.NaN)
        assertSameBits(Double.NaN, nan.toModel().toReplayDto().rate)
        assertSameJson(AimiTemporaryBasalDto.serializer(), nan, jsonRoundTrip(AimiTemporaryBasalDto.serializer(), nan))
    }

    @Test
    fun carbsRoundTrip() {
        val model = CA(
            id = 4L,
            version = 0,
            dateCreated = -1L,
            isValid = true,
            referenceId = 2L,
            ids = ids,
            timestamp = 1_700_000_000_000L,
            utcOffset = 0L,
            duration = 600_000L,
            amount = sum,
            notes = null,
        )
        val dto = model.toReplayDto()
        assertEquals(dto, dto.toModel().toReplayDto())
        val overJson = jsonRoundTrip(AimiCarbsDto.serializer(), dto)
        assertEquals(dto, overJson)
        assertSameBits(sum, overJson.amount)
        assertNull(overJson.notes)
    }

    @Test
    fun therapyEventRoundTripLeavesOutEnteredBy() {
        val model = TE(
            id = 5L,
            version = 1,
            dateCreated = 6L,
            isValid = true,
            referenceId = null,
            ids = ids,
            timestamp = 1_700_000_000_000L,
            utcOffset = 3_600_000L,
            duration = 0L,
            type = TE.Type.NOTE,
            note = "${TE.AIMI_CONTEXT_NOTE_PREFIX}sport",
            enteredBy = "name-must-not-leak",
            glucose = Double.NaN,
            glucoseType = TE.MeterType.FINGER,
            glucoseUnit = GlucoseUnit.MMOL,
            location = TE.Location.SIDE_LEFT_UPPER_ARM,
            arrow = TE.Arrow.UP,
        )
        val dto = model.toReplayDto()
        val json = aimiReplayJson.encodeToString(AimiTherapyEventDto.serializer(), dto)
        assertFalse(json.contains("must-not-leak"))
        assertNull(dto.toModel().enteredBy)

        val back = dto.toModel().toReplayDto()
        assertSameJson(AimiTherapyEventDto.serializer(), dto, back)
        assertSameBits(Double.NaN, back.glucose!!)
        val overJson = jsonRoundTrip(AimiTherapyEventDto.serializer(), dto)
        assertSameJson(AimiTherapyEventDto.serializer(), dto, overJson)
        assertSameBits(Double.NaN, overJson.glucose!!)
        assertTrue(dto.toModel().isAimiContextNote())
    }

    @Test
    fun userEntryRoundTripLeavesOutValues() {
        val model = UE(
            id = 6L,
            timestamp = 1_700_000_000_000L,
            utcOffset = 3_600_000L,
            action = Action.BOLUS,
            source = Sources.MDI,
            note = "lunch",
            values = listOf(ValueWithUnit.Insulin(1.5)),
        )
        val dto = model.toReplayDto()
        assertEquals(dto, dto.toModel().toReplayDto())
        assertEquals(dto, jsonRoundTrip(AimiUserEntryDto.serializer(), dto))
        assertTrue(dto.toModel().values.isEmpty())
        assertEquals("lunch", dto.toModel().note)
    }

    @Test
    fun heartRateRoundTrip() {
        val model = HR(
            id = 7L,
            duration = 60_000L,
            timestamp = 1_700_000_000_000L,
            beatsPerMinute = sum,
            device = "watch",
            utcOffset = 0L,
            version = 3,
            dateCreated = 8L,
            isValid = true,
            referenceId = 1L,
            ids = ids,
        )
        val dto = model.toReplayDto()
        assertEquals(dto, dto.toModel().toReplayDto())
        val overJson = jsonRoundTrip(AimiHeartRateDto.serializer(), dto)
        assertEquals(dto, overJson)
        assertSameBits(sum, overJson.beatsPerMinute)

        val nan = dto.copy(beatsPerMinute = Double.NaN)
        assertSameBits(Double.NaN, nan.toModel().toReplayDto().beatsPerMinute)
        assertSameBits(Double.NaN, jsonRoundTrip(AimiHeartRateDto.serializer(), nan).beatsPerMinute)
    }

    @Test
    fun stepsCountRoundTrip() {
        val model = SC(
            id = 8L,
            duration = 300_000L,
            timestamp = 1_700_000_000_000L,
            steps5min = 1,
            steps10min = 2,
            steps15min = 3,
            steps30min = 4,
            steps60min = 5,
            steps180min = 6,
            device = "phone",
            utcOffset = 0L,
            version = 1,
            dateCreated = 9L,
            isValid = true,
            referenceId = null,
            ids = ids,
        )
        val dto = model.toReplayDto()
        assertEquals(dto, dto.toModel().toReplayDto())
        assertEquals(dto, jsonRoundTrip(AimiStepsCountDto.serializer(), dto))
        assertEquals(model.copy(ids = IDs()), dto.toModel())
    }

    @Test
    fun glucoseValueRoundTrip() {
        val model = GV(
            id = 9L,
            version = 1,
            dateCreated = 10L,
            isValid = true,
            referenceId = null,
            ids = ids,
            timestamp = 1_700_000_000_000L,
            utcOffset = 0L,
            raw = null,
            value = sum,
            trendArrow = TrendArrow.FLAT,
            noise = negativeZero,
            sourceSensor = SourceSensor.entries.first(),
        )
        val dto = model.toReplayDto()
        assertEquals(dto, dto.toModel().toReplayDto())
        val overJson = jsonRoundTrip(AimiGlucoseValueDto.serializer(), dto)
        assertEquals(dto, overJson)
        assertSameBits(sum, overJson.value)
        assertSameBits(negativeZero, overJson.noise!!)
        assertNull(overJson.raw)
    }

    private fun tdd(timestamp: Long, total: Double) = TDD(
        id = 10L,
        version = 1,
        dateCreated = 11L,
        isValid = true,
        referenceId = null,
        ids = ids,
        timestamp = timestamp,
        utcOffset = 3_600_000L,
        basalAmount = sum,
        bolusAmount = negativeZero,
        totalAmount = total,
        carbs = 120.0,
        carbInsulin = 12.5,
    )

    @Test
    fun totalDailyDoseAndAverageRoundTrip() {
        val dto = tdd(timestamp = 1_700_000_000_000L, total = sum).toReplayDto()
        val back = dto.toModel().toReplayDto()
        assertEquals(dto, back)
        assertSameBits(sum, back.basalAmount)
        assertSameBits(negativeZero, back.bolusAmount)

        val nan = tdd(timestamp = 1_700_000_000_000L, total = Double.NaN).toReplayDto()
        assertSameBits(Double.NaN, nan.toModel().toReplayDto().totalAmount)
        assertSameBits(Double.NaN, jsonRoundTrip(AimiTotalDailyDoseDto.serializer(), nan).totalAmount)

        val average = AverageTDD(data = tdd(timestamp = 1L, total = sum), allDaysHaveCarbs = true).toReplayDto()
        assertEquals(average, average.toModel().toReplayDto())
        assertEquals(average, jsonRoundTrip(AimiAverageTddDto.serializer(), average))
    }

    @Test
    fun tddSparseArrayKeepsKeysAndOrder() {
        val array = LongSparseArray<TDD>()
        array.put(300L, tdd(timestamp = 300L, total = 3.0))
        array.put(100L, tdd(timestamp = 100L, total = sum))
        array.put(200L, tdd(timestamp = 200L, total = negativeZero))

        val dtos = array.toTddEntryDtos()
        assertEquals(listOf(100L, 200L, 300L), dtos.map { it.key })

        val overJson = jsonRoundTrip(ListSerializer(AimiTddEntryDto.serializer()), dtos)
        assertEquals(dtos, overJson)

        val back = overJson.toTddSparseArray()
        assertEquals(3, back.size())
        assertEquals(dtos, back.toTddEntryDtos())
        assertSameBits(sum, back.valueAt(0).totalAmount)
        assertSameBits(negativeZero, back.valueAt(1).totalAmount)
    }

    @Test
    fun tirRoundTripKeepsCountersAndPercents() {
        val model = AimiReplayTir(date = 1_700_000_000_000L, lowThreshold = 65.0, highThreshold = 180.0)
        repeat(3) { model.below() }
        repeat(20) { model.inRange() }
        repeat(7) { model.above() }
        model.error()

        val dto = model.toReplayDto()
        assertEquals(AimiTirDto(1_700_000_000_000L, 65.0, 180.0, below = 3, inRange = 20, above = 7, error = 1, count = 30), dto)
        assertEquals(dto, jsonRoundTrip(AimiTirDto.serializer(), dto))

        val back: TIR = dto.toModel()
        assertEquals(dto, back.toReplayDto())
        assertSameBits(3.0 / 30 * 100.0, back.belowPct())
        assertSameBits(7.0 / 30 * 100.0, back.abovePct())
        assertSameBits(100 - 3.0 / 30 * 100.0 - 7.0 / 30 * 100.0, back.inRangePct())
    }

    @Test
    fun anEmptyTirGivesZeroPercents() {
        val empty = AimiTirDto(date = 0L, lowThreshold = 70.0, highThreshold = 180.0, below = 0, inRange = 0, above = 0, error = 0, count = 0).toModel()
        assertSameBits(0.0, empty.belowPct())
        assertSameBits(0.0, empty.inRangePct())
        assertSameBits(0.0, empty.abovePct())
    }

    @Test
    fun tirSparseArrayKeepsKeysAndOrder() {
        val array = LongSparseArray<TIR>()
        array.put(20L, AimiReplayTir(date = 20L, lowThreshold = 65.0, highThreshold = 180.0).also { it.above() })
        array.put(10L, AimiReplayTir(date = 10L, lowThreshold = 65.0, highThreshold = 180.0).also { it.inRange() })

        val dtos = array.toTirEntryDtos()
        assertEquals(listOf(10L, 20L), dtos.map { it.key })
        val back = jsonRoundTrip(ListSerializer(AimiTirEntryDto.serializer()), dtos).toTirSparseArray()
        assertEquals(dtos, back.toTirEntryDtos())
        assertEquals(1, back.valueAt(0).inRange)
        assertEquals(1, back.valueAt(1).above)
    }
}
