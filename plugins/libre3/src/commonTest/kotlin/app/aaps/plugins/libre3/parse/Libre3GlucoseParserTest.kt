package app.aaps.plugins.libre3.parse

import app.aaps.plugins.libre3.warmup.Libre3WarmupClock
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The 29 byte reading, and the gate that decides what AAPS may dose on.
 *
 * Offsets follow LibreCRKit `DataPlane/RealtimeGlucoseReading.swift` at pin `a86b92f`.
 */
class Libre3GlucoseParserTest {

    /**
     * Builds a reading the way a sensor would.
     *
     * @param packedFlags bit 15 marks bad data, bits 13 and 14 carry the sensor state.
     */
    private fun reading(
        lifeCount: Int = 120,
        uncappedMgdl: Int = 100,
        packedFlags: Int = 0,
        rateHundredths: Int = 50,
        trendBits: Int = 3,
        actionable: Boolean = true,
        packedGlucose: Int = uncappedMgdl,
    ): ByteArray {
        val out = ByteArray(Libre3GlucoseParser.PLAINTEXT_SIZE)
        putU16(out, 0, lifeCount)
        putU16(out, 2, (packedGlucose and 0x1FFF) or packedFlags)
        putU16(out, 4, rateHundredths and 0xFFFF)
        out[14] = ((trendBits and 0x07) or (if (actionable) 0x08 else 0)).toByte()
        putU16(out, 15, uncappedMgdl)
        return out
    }

    private fun putU16(data: ByteArray, offset: Int, value: Int) {
        data[offset] = (value and 0xFF).toByte()
        data[offset + 1] = ((value shr 8) and 0xFF).toByte()
    }

    @Test
    fun `a normal reading is read completely`() {
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 1234, uncappedMgdl = 142, rateHundredths = 250))

        assertEquals(1234, parsed.lifeCount)
        assertEquals(142, parsed.glucoseMgdl)
        assertTrue(abs(parsed.rateOfChangeMgdlPerMinute!! - 2.5) <= 1e-9)
        assertEquals(Libre3Trend.STABLE, parsed.trend)
        assertEquals(Libre3SensorCondition.OK, parsed.sensorCondition)
        assertTrue(parsed.dataQualityGood)
        assertTrue(parsed.actionable)
    }

    @Test
    fun theShownNumberComesFromByte15NotFromThePackedWord() {
        // The two places hold different numbers here on purpose. The upstream parser reads byte 15
        // for the value and uses the packed word only for the state bits. A change back to the
        // packed word would pass every other test in this file, so this one pins it.
        val parsed = Libre3GlucoseParser.parse(reading(uncappedMgdl = 250, packedGlucose = 100))

        assertEquals(250, parsed.glucoseMgdl)
        assertEquals(250, parsed.uncappedGlucoseMgdl)
    }

    @Test
    fun aVeryHighReadingIsCutToTheTopOfTheShownRangeWhateverThePackedWordSays() {
        val parsed = Libre3GlucoseParser.parse(reading(uncappedMgdl = 700, packedGlucose = 120))

        assertEquals(501, parsed.glucoseMgdl)
        assertEquals(700, parsed.uncappedGlucoseMgdl)
    }

    @Test
    fun `byte 14 is kept exactly as the sensor sent it`() {
        val parsed = Libre3GlucoseParser.parse(reading(trendBits = 5, actionable = true))

        assertEquals(0x0D, parsed.trendAndStatusByte)
    }

    @Test
    fun `a falling rate of change is read as a negative number`() {
        val parsed = Libre3GlucoseParser.parse(reading(rateHundredths = -175))

        assertTrue(abs(parsed.rateOfChangeMgdlPerMinute!! - (-1.75)) <= 1e-9)
    }

    @Test
    fun aMissingRateOfChangeIsNullNotAHugeNegativeNumber() {
        val parsed = Libre3GlucoseParser.parse(reading(rateHundredths = Libre3GlucoseParser.RATE_OF_CHANGE_MISSING))

        assertNull(parsed.rateOfChangeMgdlPerMinute)
    }

    @Test
    fun `every direction the sensor can send is read`() {
        val expected = listOf(
            Libre3Trend.NOT_DETERMINED, Libre3Trend.FALLING_QUICKLY, Libre3Trend.FALLING,
            Libre3Trend.STABLE, Libre3Trend.RISING, Libre3Trend.RISING_QUICKLY,
            Libre3Trend.UNKNOWN, Libre3Trend.UNKNOWN,
        )
        for (bits in 0..7) {
            assertEquals(expected[bits], Libre3GlucoseParser.parse(reading(trendBits = bits)).trend)
        }
    }

    @Test
    fun `the shown range follows the sensor rules`() {
        assertNull(Libre3GlucoseParser.displayValue(0))
        assertEquals(39, Libre3GlucoseParser.displayValue(1))
        assertEquals(39, Libre3GlucoseParser.displayValue(38))
        assertEquals(39, Libre3GlucoseParser.displayValue(39))
        assertEquals(100, Libre3GlucoseParser.displayValue(100))
        assertEquals(501, Libre3GlucoseParser.displayValue(501))
        assertEquals(501, Libre3GlucoseParser.displayValue(502))
        assertEquals(501, Libre3GlucoseParser.displayValue(999))
        assertNull(Libre3GlucoseParser.displayValue(1000))
        assertNull(Libre3GlucoseParser.displayValue(65535))
    }

    @Test
    fun `a sensor state other than good is read`() {
        assertEquals(
            Libre3SensorCondition.INVALID,
            Libre3GlucoseParser.parse(reading(packedFlags = 1 shl 13)).sensorCondition
        )
        assertEquals(
            Libre3SensorCondition.ESA,
            Libre3GlucoseParser.parse(reading(packedFlags = 2 shl 13)).sensorCondition
        )
    }

    @Test
    fun `the sensor own bad data mark is read`() {
        val parsed = Libre3GlucoseParser.parse(reading(packedFlags = 0x8000))

        assertFalse(parsed.dataQualityGood)
    }

    @Test
    fun `a block of the wrong size is refused`() {
        assertFailsWith<Libre3ParseException> { Libre3GlucoseParser.parse(ByteArray(28)) }
        assertFailsWith<Libre3ParseException> { Libre3GlucoseParser.parse(ByteArray(30)) }
    }

    // ---- the gate that decides what may reach the loop ----

    private val activeClock = Libre3WarmupClock(lifeCountMinutes = 120, warmupMinutes = 60, wearMinutes = 21600)

    @Test
    fun `a good reading from an active sensor may be used`() {
        val parsed = Libre3GlucoseParser.parse(reading())

        assertTrue(parsed.isUsable(activeClock))
        assertTrue(parsed.qualityIssues(activeClock).isEmpty())
    }

    @Test
    fun `a reading during warm-up may never be used`() {
        val warmingUp = Libre3WarmupClock(lifeCountMinutes = 30, warmupMinutes = 60, wearMinutes = 21600)
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 30))

        assertFalse(parsed.isUsable(warmingUp))
        assertTrue(parsed.qualityIssues(warmingUp).contains(Libre3QualityIssue.SENSOR_WARMUP))
    }

    @Test
    fun `a reading from a sensor that is past its life may never be used`() {
        val expired = Libre3WarmupClock(lifeCountMinutes = 21700, warmupMinutes = 60, wearMinutes = 21600)
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 21700))

        assertFalse(parsed.isUsable(expired))
        assertTrue(parsed.qualityIssues(expired).contains(Libre3QualityIssue.SENSOR_EXPIRED))
    }

    @Test
    fun `a reading the sensor marked as bad may never be used`() {
        val parsed = Libre3GlucoseParser.parse(reading(packedFlags = 0x8000))

        assertFalse(parsed.isUsable(activeClock))
    }

    @Test
    fun `a reading made in a bad sensor state may never be used`() {
        val parsed = Libre3GlucoseParser.parse(reading(packedFlags = 1 shl 13))

        assertFalse(parsed.isUsable(activeClock))
    }

    @Test
    fun `a reading with no number at all may never be used`() {
        val parsed = Libre3GlucoseParser.parse(reading(uncappedMgdl = 0))

        assertNull(parsed.glucoseMgdl)
        assertFalse(parsed.isUsable(activeClock))
    }

    @Test
    fun `a reading the sensor says not to act on is still used when all else is good`() {
        // This is the upstream rule, and it is on purpose: the mark is advice, not a fault.
        val parsed = Libre3GlucoseParser.parse(reading(actionable = false))

        assertEquals(listOf(Libre3QualityIssue.NOT_ACTIONABLE), parsed.qualityIssues(activeClock).toList())
        assertTrue(parsed.isUsable(activeClock))
    }

    @Test
    fun `only the advice issue leaves a reading usable`() {
        for (issue in Libre3QualityIssue.entries) {
            assertEquals(issue != Libre3QualityIssue.NOT_ACTIONABLE, issue.blocksUse)
        }
    }

    // ---- the only way a reading may become something the loop can dose on ----

    @Test
    fun `a good reading becomes a sample timed from the sensor start`() {
        val activatedAt = 1_777_216_508_000L
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 120, uncappedMgdl = 142))

        val sample = parsed.toSampleOrNull(activatedAt, wearMinutes = 21600, warmupMinutes = 60)

        assertNotNull(sample)
        assertEquals(142.0, sample.mgdl)
        assertEquals(120, sample.lifeCount)
        assertEquals(activatedAt + 120 * 60_000L, sample.timestampMs)
        assertEquals("Flat", sample.trendArrowRaw)
    }

    @Test
    fun `a reading during warm-up never becomes a sample`() {
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 30))

        assertNull(parsed.toSampleOrNull(1_777_216_508_000L, wearMinutes = 21600, warmupMinutes = 60))
    }

    @Test
    fun `a reading from a finished sensor never becomes a sample`() {
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 21700))

        assertNull(parsed.toSampleOrNull(1_777_216_508_000L, wearMinutes = 21600, warmupMinutes = 60))
    }

    @Test
    fun `a reading the sensor marked as bad never becomes a sample`() {
        val parsed = Libre3GlucoseParser.parse(reading(packedFlags = 0x8000))

        assertNull(parsed.toSampleOrNull(1_777_216_508_000L, wearMinutes = 21600, warmupMinutes = 60))
    }

    @Test
    fun aSampleNeverCarriesTheRawNumberOnlyTheOneThatMayBeShown() {
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 120, uncappedMgdl = 700))

        val sample = parsed.toSampleOrNull(1_777_216_508_000L, wearMinutes = 21600, warmupMinutes = 60)

        assertEquals(501.0, sample!!.mgdl)
    }

    @Test
    fun theSensorLifeIsAlwaysCheckedEvenWhenTheCallerGivesNoWearTime() {
        // The clock is built from the reading itself, so warm-up can never be skipped by leaving
        // an argument out.
        val parsed = Libre3GlucoseParser.parse(reading(lifeCount = 10))

        assertNull(parsed.toSampleOrNull(1_777_216_508_000L, wearMinutes = null))
    }

    @Test
    fun `a reading is usable when the sensor life is not known yet`() {
        val parsed = Libre3GlucoseParser.parse(reading())

        assertTrue(parsed.isUsable(null))
    }
}
