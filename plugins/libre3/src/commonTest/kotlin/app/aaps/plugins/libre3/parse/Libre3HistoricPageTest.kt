package app.aaps.plugins.libre3.parse

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One page of the sensor's own stored readings.
 *
 * The two full pages below are published vectors, captured from a real sensor and used as known
 * answers by `RoundWhiteDiscKit`. They are what proves the byte order and the offsets: a page read
 * one byte out would not fail, it would insert plausible glucose that never happened.
 */
class Libre3HistoricPageTest {

    private val activatedAtMs = 1_700_000_000_000L
    private val minute = 60_000L

    private fun bytes(hex: String) =
        ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    @Test
    fun aPublishedPageGivesItsSixReadingsFiveMinutesApart() {
        // start 910, then 105 107 109 107 105 110
        val page = bytes("8E03690 06B006D006B0069006E00".replace(" ", ""))

        val samples = Libre3HistoricPage.samples(page, activatedAtMs, warmupMinutes = 60)

        assertEquals(listOf(910, 915, 920, 925, 930, 935), samples.map { it.lifeCount })
        assertEquals(listOf(105.0, 107.0, 109.0, 107.0, 105.0, 110.0), samples.map { it.mgdl })
        assertEquals(activatedAtMs + 910 * minute, samples.first().timestampMs)
        assertEquals(activatedAtMs + 935 * minute, samples.last().timestampMs)
    }

    @Test
    fun theSecondPublishedPageFollowsOnFromTheFirst() {
        val page = bytes("98036D006B0069006E006A00650 0".replace(" ", ""))

        val samples = Libre3HistoricPage.samples(page, activatedAtMs, warmupMinutes = 60)

        assertEquals(920, samples.first().lifeCount)
        assertEquals(listOf(109.0, 107.0, 105.0, 110.0, 106.0, 101.0), samples.map { it.mgdl })
    }

    @Test
    fun aBandMarkerIsDroppedRatherThanTurnedIntoTheNumberAtTheEdge() {
        // start 100, then: 12 (below the range), 600 (above it), 0 (nothing), 120, 1000, 130.
        // A sensor saying "under 39" has not measured 39. Inventing that number would feed the
        // loop a reading that was never taken.
        val page = bytes("64000C0058020000780 0E803820 0".replace(" ", ""))

        val samples = Libre3HistoricPage.samples(page, activatedAtMs, warmupMinutes = 60)

        assertEquals(listOf(120.0, 130.0), samples.map { it.mgdl })
        assertEquals(listOf(115, 125), samples.map { it.lifeCount })
    }

    @Test
    fun readingsFromTheWarmUpAreDropped() {
        // A stored page carries no flag saying the sensor was still warming, so the life count is
        // the only thing that can say it. start 40: 40, 45, 50, 55 are inside a 60 minute warm-up.
        val page = bytes("2800780078007800780078007800")

        val samples = Libre3HistoricPage.samples(page, activatedAtMs, warmupMinutes = 60)

        assertEquals(listOf(60, 65), samples.map { it.lifeCount })
    }

    @Test
    fun whatIsNotAPageGivesNothing() {
        assertTrue(Libre3HistoricPage.samples(ByteArray(0), activatedAtMs, 60).isEmpty())
        assertTrue(Libre3HistoricPage.samples(ByteArray(13), activatedAtMs, 60).isEmpty())
        assertTrue(Libre3HistoricPage.samples(ByteArray(15), activatedAtMs, 60).isEmpty())
        // An empty buffer reads as a page of zeroes. It is not one.
        assertTrue(Libre3HistoricPage.samples(ByteArray(14), activatedAtMs, 60).isEmpty())
        assertEquals(-1, Libre3HistoricPage.startLifeCount(ByteArray(13)))
    }

    @Test
    fun theBandsAreReadTheWayTheSensorMeansThem() {
        assertEquals(Libre3HistoricPage.Reading.Unavailable, Libre3HistoricPage.reading(0))
        assertEquals(Libre3HistoricPage.Reading.BelowRange, Libre3HistoricPage.reading(38))
        assertEquals(Libre3HistoricPage.Reading.Valid(39), Libre3HistoricPage.reading(39))
        assertEquals(Libre3HistoricPage.Reading.Valid(501), Libre3HistoricPage.reading(501))
        assertEquals(Libre3HistoricPage.Reading.AboveRange, Libre3HistoricPage.reading(502))
        assertEquals(Libre3HistoricPage.Reading.Unavailable, Libre3HistoricPage.reading(1000))
    }
}
