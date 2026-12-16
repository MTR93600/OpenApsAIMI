package app.aaps.plugins.source

import app.aaps.plugins.libre3.Libre3GlucoseSample
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * A reading of a sensor that was just replaced must not raise the mark of the sensor that took
 * its place. Runs on the JVM host and on the iOS simulator. No test name may contain a comma.
 */
class Libre3IngestEpochTest {

    private val epoch = Libre3IngestEpoch()
    private val first = Any()
    private val second = Any()

    @AfterTest
    fun clearIngest() {
        Libre3Ingest.reset()
    }

    @Test
    fun aReadingOfTheRetiredSensorDoesNotRaiseTheNewMark() {
        epoch.adopt(first)
        assertEquals(Libre3IngestEpoch.Decision.ACCEPTED, epoch.decide(first, sample(lifeCount = 40, at = 1_000_000L)))
        assertEquals(40, Libre3Ingest.lastAcceptedLifeCount())

        var diskClears = 0
        val retired = epoch.rotate(second) { diskClears += 1 }
        assertSame(first, retired)
        assertEquals(1, diskClears)
        assertEquals(-1, Libre3Ingest.lastAcceptedLifeCount())

        assertEquals(Libre3IngestEpoch.Decision.RETIRED, epoch.decide(first, sample(lifeCount = 41, at = 2_000_000L)))
        assertEquals(-1, Libre3Ingest.lastAcceptedLifeCount())

        assertEquals(Libre3IngestEpoch.Decision.ACCEPTED, epoch.decide(second, sample(lifeCount = 1, at = 3_000_000L)))
        assertEquals(1, Libre3Ingest.lastAcceptedLifeCount())
        assertTrue(epoch.stillCurrent(second))
        assertFalse(epoch.stillCurrent(first))
    }

    @Test
    fun aRepeatedReadingOfTheSensorInUseIsNotRetired() {
        epoch.adopt(first)
        assertEquals(Libre3IngestEpoch.Decision.ACCEPTED, epoch.decide(first, sample(lifeCount = 8, at = 1_000_000L)))
        assertEquals(Libre3IngestEpoch.Decision.REPEATED, epoch.decide(first, sample(lifeCount = 8, at = 1_500_000L)))
        assertTrue(epoch.stillCurrent(first))
    }

    @Test
    fun theDiskMarkIsWrittenOnlyWhileThatSensorIsStillCurrent() {
        epoch.adopt(first)
        var writes = 0
        epoch.ifCurrent(first) { writes += 1 }
        epoch.rotate(second) { }
        epoch.ifCurrent(first) { writes += 1 }
        epoch.ifCurrent(second) { writes += 1 }
        assertEquals(2, writes)
    }

    private fun sample(lifeCount: Int, at: Long) =
        Libre3GlucoseSample(mgdl = 110.0, timestampMs = at, lifeCount = lifeCount)
}
