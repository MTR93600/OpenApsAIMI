package app.aaps.plugins.aps.openAPSAIMI

import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.data.model.TE
import app.aaps.core.interfaces.db.PersistenceLayer
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [Therapy] is a pure computation: the modes and run times come only from the notes and the time
 * that are passed in. And [AimiTherapyNotesReader] is the one read, made by the shell before the tick.
 *
 * The time of the tests is a fixed number far from today, so a hidden read of the real clock
 * would show: every note would be a year in the future or the past.
 *
 * Runs on the JVM and on the iOS simulator. Test names are camelCase, with no comma.
 */
class TherapyFromNotesTest {

    private val now = 1_700_000_000_000L
    private val minute = 60_000L

    private fun note(text: String?, ageMin: Long, durationMin: Long, type: TE.Type = TE.Type.NOTE) =
        AimiTherapyNote(timestamp = now - ageMin * minute, duration = durationMin * minute, type = type, note = text)

    private fun therapy(vararg notes: AimiTherapyNote, at: Long = now): Therapy =
        Therapy(AimiTherapyNotes(events = notes.toList(), readAtMs = at, readFailed = false), at)

    private fun flags(therapy: Therapy): List<Boolean> = listOf(
        therapy.sleepTime, therapy.sportTime, therapy.snackTime, therapy.lowCarbTime, therapy.highCarbTime, therapy.mealTime,
        therapy.anticipTime, therapy.fclTime, therapy.bfastTime, therapy.lunchTime, therapy.dinnerTime, therapy.fastingTime,
        therapy.stopTime, therapy.calibrationTime, therapy.deleteTime,
    )

    @Test
    fun noNotesMeansEveryModeIsOffAndNoRunTime() {
        val therapy = therapy()

        assertTrue(flags(therapy).none { it })
        assertNull(therapy.deleteNote)
        for (keyword in listOf("meal", "bfast", "lunch", "dinner", "highcarb", "snack", "anticip", "fcl")) {
            assertEquals(-1L, therapy.getTimeElapsedSinceLastEvent(keyword))
        }
        assertNull(therapy.lastDeclaredMeal(now))
        assertNull(therapy.activeCoffee(now))
        assertFalse(therapy.readFailed)
    }

    @Test
    fun eachKeyWordSwitchesItsOwnModeOn() {
        assertTrue(therapy(note("Sleep", 5, 60)).sleepTime)
        assertTrue(therapy(note("sport", 5, 60)).sportTime)
        assertTrue(therapy(note("snack", 5, 60)).snackTime)
        assertTrue(therapy(note("lowcarb", 5, 60)).lowCarbTime)
        assertTrue(therapy(note("highcarb", 5, 60)).highCarbTime)
        assertTrue(therapy(note("High Carb", 5, 60)).highCarbTime)
        assertTrue(therapy(note("meal", 5, 60)).mealTime)
        assertTrue(therapy(note("bfast", 5, 60)).bfastTime)
        assertTrue(therapy(note("Breakfast", 5, 60)).bfastTime)
        assertTrue(therapy(note("lunch", 5, 60)).lunchTime)
        assertTrue(therapy(note("dinner", 5, 60)).dinnerTime)
        assertTrue(therapy(note("fasting", 5, 60)).fastingTime)
        assertTrue(therapy(note("stop", 5, 60)).stopTime)
    }

    @Test
    fun aWalkIsNotTheSportMode() {
        assertFalse(therapy(note("sport marche", 5, 60)).sportTime)
        assertFalse(therapy(note("Sport walk", 5, 60)).sportTime)
    }

    @Test
    fun aNoteWithNoTextSwitchesNothing() {
        assertTrue(flags(therapy(note(null, 5, 60))).none { it })
    }

    @Test
    fun aNoteIsOnUntilTheLastMillisecondOfItsDuration() {
        val lunch = note("lunch", ageMin = 60, durationMin = 60)

        assertTrue(therapy(lunch, at = now).lunchTime)
        assertFalse(therapy(lunch, at = now + 1).lunchTime)
    }

    @Test
    fun theRunTimeIsCountedFromTheTimeOfTheTickInWholeMinutes() {
        val lunch = note("lunch", ageMin = 12, durationMin = 60)

        assertEquals(12L, therapy(lunch).getTimeElapsedSinceLastEvent("lunch"))
        assertEquals(12L, therapy(lunch, at = now + minute - 1).getTimeElapsedSinceLastEvent("lunch"))
        assertEquals(13L, therapy(lunch, at = now + minute).getTimeElapsedSinceLastEvent("lunch"))
    }

    @Test
    fun aNoteExactlyAtTheStartOfTheRunTimeWindowStillCounts() {
        val atTheEdge = note("dinner", ageMin = 60, durationMin = 120)

        assertEquals(60L, therapy(atTheEdge).getTimeElapsedSinceLastEvent("dinner"))
        assertEquals(-1L, therapy(atTheEdge, at = now + 1).getTimeElapsedSinceLastEvent("dinner"))
        // The mode itself follows the duration of the note, not the 60 minute window.
        assertTrue(therapy(atTheEdge, at = now + 1).dinnerTime)
    }

    @Test
    fun theNewestNoteOfAKeyWordGivesTheRunTime() {
        val therapy = therapy(note("lunch", 50, 60), note("lunch again", 10, 60))

        assertEquals(10L, therapy.getTimeElapsedSinceLastEvent("lunch"))
    }

    @Test
    fun twoModesCanBeOnAtTheSameTime() {
        val therapy = therapy(note("lunch", 20, 60), note("sport", 5, 60))

        assertTrue(therapy.lunchTime)
        assertTrue(therapy.sportTime)
        assertFalse(therapy.dinnerTime)
        assertEquals(20L, therapy.getTimeElapsedSinceLastEvent("lunch"))
    }

    @Test
    fun oneNoteWithTwoKeyWordsSwitchesBothModesOn() {
        val therapy = therapy(note("dinner highcarb", 5, 60))

        assertTrue(therapy.dinnerTime)
        assertTrue(therapy.highCarbTime)
    }

    @Test
    fun aStopNoteAfterAModeSwitchesEveryModeOffButKeepsTheRunTimes() {
        val therapy = therapy(
            note("dinner", 20, 60),
            note("sport", 15, 60),
            note("coffee", 10, 60),
            note("delete", 8, 60),
            note(null, 5, 30, type = TE.Type.FINGER_STICK_BG_VALUE),
            note("stop", 2, 30),
        )

        assertTrue(therapy.stopTime)
        assertFalse(therapy.dinnerTime)
        assertFalse(therapy.sportTime)
        assertFalse(therapy.calibrationTime)
        assertNull(therapy.deleteNote)
        assertNull(therapy.activeCoffee(now))
        // As before this step: the run time and the declared meal still see the dinner note.
        assertEquals(20L, therapy.getTimeElapsedSinceLastEvent("dinner"))
        assertEquals("dinner", therapy.lastDeclaredMeal(now)?.keyword)
    }

    @Test
    fun aStopNoteThatIsOverGivesTheModesBack() {
        val therapy = therapy(note("dinner", 50, 120), note("stop", 40, 30))

        assertFalse(therapy.stopTime)
        assertTrue(therapy.dinnerTime)
    }

    @Test
    fun aFingerStickOfTheLast15MinutesInsideItsDurationIsACalibration() {
        assertTrue(therapy(note(null, 10, 30, type = TE.Type.FINGER_STICK_BG_VALUE)).calibrationTime)
        assertFalse(therapy(note(null, 16, 30, type = TE.Type.FINGER_STICK_BG_VALUE)).calibrationTime)
        assertFalse(therapy(note(null, 10, 5, type = TE.Type.FINGER_STICK_BG_VALUE)).calibrationTime)
        // A finger stick is not a note: its text switches no mode.
        assertFalse(therapy(note("lunch", 10, 30, type = TE.Type.FINGER_STICK_BG_VALUE)).lunchTime)
    }

    @Test
    fun aCoffeeNoteIsLiveInsideItsWindow() {
        val coffee = therapy(note("coffee", 10, 60)).activeCoffee(now)

        assertEquals(10L, assertNotNull(coffee).ageMin)
        assertNull(therapy(note("coffee", 61, 60)).activeCoffee(now))
    }

    @Test
    fun theSameNotesAndTimeAlwaysGiveTheSameAnswer() {
        val notes = arrayOf(note("lunch", 20, 60), note("sport", 5, 60))

        assertEquals(flags(therapy(*notes)), flags(therapy(*notes)))
        assertEquals(therapy(*notes).getTimeElapsedSinceLastEvent("lunch"), therapy(*notes).getTimeElapsedSinceLastEvent("lunch"))
    }

    // ---- the read of the shell ----

    private fun event(text: String, ageMin: Long, durationMin: Long) = TE(
        timestamp = now - ageMin * minute,
        duration = durationMin * minute,
        type = TE.Type.NOTE,
        note = text,
        glucoseUnit = GlucoseUnit.MGDL,
        enteredBy = "somebody",
    )

    /** A database that notes how the therapy events were asked for, and can be made to fail. */
    private class WatchedDatabase(
        var events: List<TE>,
        private val inner: PersistenceLayer = TherapyNotePersistence(emptyList()),
    ) : PersistenceLayer by inner {

        var fails = false
        val askedFrom = mutableListOf<Long>()
        val askedAscending = mutableListOf<Boolean>()
        val deletes = mutableListOf<String>()

        override suspend fun getTherapyEventDataFromTime(timestamp: Long, ascending: Boolean): List<TE> {
            askedFrom += timestamp
            askedAscending += ascending
            if (fails) error("database is closed")
            return events
        }

        override suspend fun deleteLastEventMatchingKeyword(noteKeyword: String) {
            deletes += noteKeyword
        }
    }

    @Test
    fun theReadAsksForOneDayOldestFirstAndKeepsOnlyWhatTheTickReads() {
        val database = WatchedDatabase(listOf(event("lunch", 20, 60)))

        val notes = runBlocking { AimiTherapyNotesReader { database }.read(now) }

        assertEquals(listOf(now - 24 * 60 * minute), database.askedFrom)
        assertEquals(listOf(true), database.askedAscending)
        assertEquals(
            AimiTherapyNotes(
                events = listOf(AimiTherapyNote(timestamp = now - 20 * minute, duration = 60 * minute, type = TE.Type.NOTE, note = "lunch")),
                readAtMs = now,
                readFailed = false,
            ),
            notes,
        )
    }

    @Test
    fun theReadWritesNothingEvenWithAStopNote() {
        val database = WatchedDatabase(listOf(event("lunch", 20, 60), event("stop", 5, 30)))

        val notes = runBlocking { AimiTherapyNotesReader { database }.read(now) }

        assertTrue(Therapy(notes, now).stopTime)
        assertTrue(database.deletes.isEmpty())
    }

    @Test
    fun theReadLeavesOutTheAimiContextNotes() {
        val database = WatchedDatabase(listOf(event("""AIMI_CONTEXT:abc:{"type":"SlowCarbMeal"}""", 5, 300), event("snack", 3, 30)))

        val notes = runBlocking { AimiTherapyNotesReader { database }.read(now) }

        assertEquals(listOf("snack"), notes.events.map { it.note })
    }

    @Test
    fun aFailedFirstReadGivesNoNotesAndIsMarkedAsFailed() {
        val database = WatchedDatabase(listOf(event("lunch", 20, 60))).also { it.fails = true }

        val notes = runBlocking { AimiTherapyNotesReader { database }.read(now) }

        assertEquals(AimiTherapyNotes.failed(now), notes)
        assertTrue(notes.readFailed)
        val therapy = Therapy(notes, now)
        assertTrue(flags(therapy).none { it })
        assertEquals(-1L, therapy.getTimeElapsedSinceLastEvent("lunch"))
        assertTrue(therapy.readFailed)
    }

    @Test
    fun aFailedReadAfterAGoodOneGivesTheLastGoodNotesMarkedAsFailed() {
        val database = WatchedDatabase(listOf(event("lunch", 20, 60)))
        val reader = AimiTherapyNotesReader { database }
        val good = runBlocking { reader.read(now) }

        database.fails = true
        val later = now + 5 * minute
        val afterFailure = runBlocking { reader.read(later) }

        assertEquals(good.copy(readFailed = true), afterFailure)
        // The modes are worked out for the time of the new tick, from the old notes.
        val therapy = Therapy(afterFailure, later)
        assertTrue(therapy.lunchTime)
        assertEquals(25L, therapy.getTimeElapsedSinceLastEvent("lunch"))
        assertFalse(Therapy(afterFailure, now + 41 * minute).lunchTime)
    }

    @Test
    fun aDatabaseThatIsNotThereYetIsAFailedRead() {
        val reader = AimiTherapyNotesReader { error("not set up") }

        assertEquals(AimiTherapyNotes.failed(now), runBlocking { reader.read(now) })
    }

    @Test
    fun twoReadersDoNotShareTheirLastGoodRead() {
        val full = WatchedDatabase(listOf(event("lunch", 20, 60)))
        val broken = WatchedDatabase(emptyList()).also { it.fails = true }
        runBlocking { AimiTherapyNotesReader { full }.read(now) }

        assertEquals(AimiTherapyNotes.failed(now), runBlocking { AimiTherapyNotesReader { broken }.read(now) })
    }

    @Test
    fun latestGivesTheLastGoodReadAndStartsNoNewReadWhileItIsYoung() {
        val database = WatchedDatabase(listOf(event("lunch", 20, 60)))
        val reader = AimiTherapyNotesReader { database }
        val good = runBlocking { reader.read(now) }

        // Younger than 30 s: the value is given as it is and no new read starts.
        assertEquals(good, reader.latest(now + 1_000L))
        assertEquals(1, database.askedFrom.size)
    }
}
