package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.iob.InMemoryGlucoseValue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/**
 * What the tick reads from its glucose rows. Each reader does what the tick did before, when it
 * read the table of the IOB calculator itself. A value here is not a statement that it is right.
 */
class AimiGlucoseInputTest {

    private val headMs = 1_773_133_080_000L

    private fun row(minutesAgo: Int, value: Double, filledGap: Boolean = false, smoothed: Double? = null) =
        InMemoryGlucoseValue(timestamp = headMs - minutesAgo * 60_000L, value = value, filledGap = filledGap, smoothed = smoothed)

    /** Newest first: a smoothed row, a plain row, a filled gap, a row of 39, and two older rows. */
    private val input = AimiGlucoseInput.of(
        listOf(
            row(0, 120.0, smoothed = 118.5),
            row(5, 110.0),
            row(10, 60.0, filledGap = true),
            row(15, 39.0),
            row(20, 95.0),
            row(80, 70.0),
        )
    )

    private val noRows = AimiGlucoseInput.of(null)

    @Test
    fun recentGlucoseGivesEveryRowAlsoTheOnesThatAreNotValid() {
        assertEquals(listOf(118.5f, 110f, 60f, 39f, 95f, 70f), input.recentGlucose())
        assertEquals(emptyList(), noRows.recentGlucose())
    }

    @Test
    fun sinceMinutesLeavesOutFilledGapsAndValuesOf39AndCountsFromTheNewestRow() {
        assertEquals(
            listOf(TimestampedBgSample(headMs, 118.5), TimestampedBgSample(headMs - 300_000L, 110.0), TimestampedBgSample(headMs - 1_200_000L, 95.0)),
            input.sinceMinutes(20),
        )
        // The limit is part of the window.
        assertEquals(4, input.sinceMinutes(80).size)
        assertEquals(3, input.sinceMinutes(79).size)
        assertEquals(emptyList(), noRows.sinceMinutes(60))
    }

    @Test
    fun aSmoothedValueOf39OrBelowIsLeftOutOfSinceMinutesButNotOfTheMinimum() {
        // Pinned as it is: the two readers do not test the same thing.
        val rows = AimiGlucoseInput.of(listOf(row(0, 120.0), row(5, 100.0, smoothed = 30.0)))

        assertEquals(listOf(TimestampedBgSample(headMs, 120.0)), rows.sinceMinutes(30))
        assertEquals(30.0, rows.minInLastMinutesOrNull(30))
    }

    @Test
    fun theMinimumLeavesOutFilledGapsAndValuesOf39() {
        assertEquals(95.0, input.minInLastMinutesOrNull(75))
        assertEquals(70.0, input.minInLastMinutesOrNull(80))
        assertEquals(110.0, input.minInLastMinutesOrNull(5))
    }

    @Test
    fun theMinimumIsNullWithNoRowsOrNoValidRow() {
        assertNull(noRows.minInLastMinutesOrNull(75))
        assertNull(AimiGlucoseInput.of(listOf(row(0, 39.0), row(5, 100.0, filledGap = true))).minInLastMinutesOrNull(75))
    }

    @Test
    fun theCleanValuesStopAtTheFirstRowThatIsNotValidOrNotFiveMinutesApart() {
        assertEquals(listOf(118.5, 110.0), input.cleanNewestFirst(4))
        assertEquals(listOf(118.5), input.cleanNewestFirst(1))
        // 5 minutes give or take 90 seconds.
        val late = AimiGlucoseInput.of(listOf(row(0, 120.0), row(6, 115.0), row(13, 110.0)))
        assertEquals(listOf(120.0, 115.0), late.cleanNewestFirst(4))
        assertEquals(emptyList(), noRows.cleanNewestFirst(4))
        assertEquals(emptyList(), AimiGlucoseInput.of(listOf(row(0, 39.0), row(5, 100.0))).cleanNewestFirst(4))
    }
}
