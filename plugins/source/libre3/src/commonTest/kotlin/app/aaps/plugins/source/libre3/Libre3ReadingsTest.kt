package app.aaps.plugins.source.libre3

import app.aaps.core.data.model.SourceSensor
import app.aaps.core.data.model.TrendArrow
import app.aaps.plugins.source.libre3.identity.Libre3SensorIdentity
import app.aaps.plugins.source.libre3.parse.Libre3GlucoseReading
import app.aaps.plugins.source.libre3.parse.Libre3SensorCondition
import app.aaps.plugins.source.libre3.parse.Libre3Trend
import app.aaps.plugins.source.libre3.parse.MAX_FUTURE_MS
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** What of a reading reaches the database (`_docs/CGM_DRIVER_ACCEPTANCE.md`, section B). */
class Libre3ReadingsTest {

    private companion object {

        const val MINUTE = 60_000L
        const val START = 1_777_216_508_000L
        const val WEAR = 15 * 24 * 60

        val IDENTITY = Libre3SensorIdentity(
            serialNumber = "0RRC989AQ", bleAddress = "CC:22:DF:B8:F9:58", blePin = byteArrayOf(1, 2, 3, 4), receiverId = 42,
            generation = 1, warmupMinutes = 60, wearDurationMinutes = WEAR, activatedAtMs = START,
        )

        /** Long after each reading of these tests, so none of them is in the future. */
        const val NOW = START + 30L * 24 * 60 * MINUTE
    }

    private fun reading(
        lifeCount: Int = 120,
        mgdl: Int? = 142,
        quality: Boolean = true,
        condition: Libre3SensorCondition = Libre3SensorCondition.OK,
    ) = Libre3GlucoseReading(
        lifeCount = lifeCount, glucoseMgdl = mgdl, uncappedGlucoseMgdl = mgdl ?: 700, rateOfChangeMgdlPerMinute = 0.5,
        trend = Libre3Trend.RISING, sensorCondition = condition, dataQualityGood = quality, actionable = true, trendAndStatusByte = 0x0C,
    )

    private fun valueOf(reading: Libre3GlucoseReading, identity: Libre3SensorIdentity = IDENTITY, now: Long = NOW, lastLifeCount: Int = -1) =
        Libre3Readings.glucoseValueOf(reading, identity, identity.wearDurationMinutes, now, lastLifeCount)

    @Test
    fun aGoodReadingIsStoredAsLibre3WithTheSensorTime() {
        val value = assertNotNull(valueOf(reading(lifeCount = 120, mgdl = 142)))

        assertEquals(142.0, value.value)
        // B3: the time the sensor gives it, start + life counter, not the time it arrived.
        assertEquals(START + 120 * MINUTE, value.timestamp)
        assertEquals(SourceSensor.LIBRE_3, value.sourceSensor)
        assertEquals(TrendArrow.SINGLE_UP, value.trendArrow)
        assertNull(value.raw)
    }

    /** B2: a "low" or a "high" has no number, and is never stored as 39 or 501. */
    @Test
    fun aLowOrAHighIsNotStored() {
        assertNull(valueOf(reading(mgdl = null)))
    }

    @Test
    fun theEdgesOfTheRangeAreStored() {
        assertEquals(40.0, valueOf(reading(mgdl = 40))?.value)
        assertEquals(500.0, valueOf(reading(mgdl = 500))?.value)
    }

    @Test
    fun aReadingTheSensorMarkedBadIsNotStored() {
        assertNull(valueOf(reading(quality = false)))
        assertNull(valueOf(reading(condition = Libre3SensorCondition.INVALID)))
    }

    @Test
    fun aReadingInTheWarmupIsNotStored() {
        assertNull(valueOf(reading(lifeCount = 59)))
        assertNotNull(valueOf(reading(lifeCount = 60)))
    }

    @Test
    fun aReadingAfterTheEndOfLifeIsNotStored() {
        assertNull(valueOf(reading(lifeCount = WEAR)))
    }

    /** Without a start each time would count from 1970, and the loop would see no recent glucose. */
    @Test
    fun aReadingOfASensorWithAnUnknownStartIsNotStored() {
        assertNull(valueOf(reading(), identity = IDENTITY.copy(activatedAtMs = 0)))
    }

    /** B1. */
    @Test
    fun aReadingMoreThanTwoMinutesAheadOfThePhoneIsNotStored() {
        val readingTime = START + 120 * MINUTE
        assertNotNull(valueOf(reading(lifeCount = 120), now = readingTime - MAX_FUTURE_MS))
        assertNull(valueOf(reading(lifeCount = 120), now = readingTime - MAX_FUTURE_MS - 1))
    }

    /** B4: the same reading again, also after an app restart, is stored once. */
    @Test
    fun aReadingThatIsNotNewerThanTheLastStoredIsNotStoredAgain() {
        assertNull(valueOf(reading(lifeCount = 120), lastLifeCount = 120))
        assertNull(valueOf(reading(lifeCount = 119), lastLifeCount = 120))
        assertNotNull(valueOf(reading(lifeCount = 121), lastLifeCount = 120))
    }

    /** B5: the sensor change is at the start of the sensor; a start of 0 or in the future records nothing. */
    @Test
    fun theSensorChangeIsAtTheStartOfTheSensor() {
        assertEquals(START, Libre3Readings.sensorInsertionTime(IDENTITY, NOW))
        assertNull(Libre3Readings.sensorInsertionTime(IDENTITY.copy(activatedAtMs = 0), NOW))
        assertNull(Libre3Readings.sensorInsertionTime(IDENTITY, START - 1))
    }
}
