package app.aaps.plugins.aps.openAPSAIMI.report

import app.aaps.core.interfaces.aps.ml.MlHistory
import app.aaps.core.interfaces.aps.ml.MlModelRecord
import app.aaps.core.interfaces.aps.ml.MlTrainingRun
import app.aaps.core.utils.glucosestats.GlucoseAccumulator
import app.aaps.plugins.aps.openAPSAIMI.effects.AimiTickEffect
import app.aaps.plugins.aps.openAPSAIMI.tpo.InMemoryAimiStorage
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The report journals: writing off the tick, reading back, and their use in a day and a report. Synthetic data only. */
class ReportJournalTest {

    private val paris = TimeZone.of("Europe/Paris")
    private val day = LocalDate(2026, 6, 10)
    private val start = DayAggregator.dayBounds(day, paris).startMs

    @Test
    fun mealModes_startOnce_atTheTimeOfTheNote() {
        assertEquals(listOf("lunch" to start - 3 * MIN), ReportRecords.startsNow(start, mapOf("lunch" to 3L), previous = emptyList()))
        // still active: no new start
        assertTrue(ReportRecords.startsNow(start + 5 * MIN, mapOf("lunch" to 8L), previous = listOf("lunch")).isEmpty())
        // a second mode, age unknown: placed at the tick
        assertEquals(listOf("snack" to start + 10 * MIN), ReportRecords.startsNow(start + 10 * MIN, mapOf("lunch" to 13L, "snack" to -1L), previous = listOf("lunch")))
        // lunch stopped on the tick before, then starts again
        assertEquals(listOf("lunch" to start + 20 * MIN), ReportRecords.startsNow(start + 20 * MIN, mapOf("lunch" to 0L), previous = emptyList()))
    }

    @Test
    fun records_holdTheLinesOfTheJournalFieldForField() {
        assertEquals(
            """{"t":${start + MIN},"owner":"LegacyMealModes","final":"GlobalAIMI","u":3.0}""",
            ReportRecords.bolusIntent(start + MIN, "LegacyMealModes", "GlobalAIMI", 3.0)!!.payload.toString(),
        )
        // no dose, or a dose that is no number: no record
        assertNull(ReportRecords.bolusIntent(start, "GlobalAIMI", "GlobalAIMI", 0.0))
        assertNull(ReportRecords.bolusIntent(start, "GlobalAIMI", "GlobalAIMI", Double.NaN))
        assertEquals(
            listOf("""{"t":$start,"kind":"lunch","seen":${start + MIN}}"""),
            ReportRecords.mealModeStarts(start + MIN, mapOf("lunch" to 1L), previous = emptyList()).map { it.payload.toString() },
        )
        val health = ReportRecords.health(ReportHealthKind.TICK, start, "Europe/Paris")
        assertEquals(ReportRecords.HEALTH, health.stream)
        assertEquals("""{"kind":"TICK","t":$start,"zone":"Europe/Paris"}""", health.payload.toString())
    }

    @Test
    fun journal_takesNoRecordOfAnotherStream() = runTest {
        val storage = InMemoryAimiStorage()
        val journal = ReportJournal(storage, backgroundScope, startedAtMs = start)
        assertFalse(journal.record("SomethingElse", ReportRecords.health(ReportHealthKind.TICK, start, "Europe/Paris").payload))
        runCurrent()
        assertTrue(ReportJournalReader(storage).healthByDay().entries.isEmpty())
    }

    /** Gives [records] to this journal, as the shell does after a tick. */
    private fun ReportJournal.take(records: List<AimiTickEffect.Record?>) {
        records.filterNotNull().forEach { assertTrue(record(it.stream, it.payload)) }
    }

    @Test
    fun journal_writesOffTheTick_andTheReaderReadsItBack() = runTest {
        val storage = InMemoryAimiStorage()
        val journal = ReportJournal(storage, backgroundScope, startedAtMs = start + MIN)
        journal.take(listOf(ReportRecords.bolusIntent(start + MIN, "LegacyMealModes", "GlobalAIMI", 3.0)))
        journal.take(listOf(ReportRecords.bolusIntent(start + 2 * MIN, "GlobalAIMI", "GlobalAIMI", 0.0))) // no dose: no record
        journal.take(ReportRecords.mealModeStarts(start + MIN, mapOf("lunch" to 1L), previous = emptyList()))
        runCurrent()

        val reader = ReportJournalReader(storage)
        val intents = reader.bolusIntents()
        assertEquals(listOf(BolusIntent(start + MIN, "LegacyMealModes", "GlobalAIMI", 3.0)), intents.entries)
        assertEquals(start + MIN, intents.installedAtMs)
        assertTrue(intents.covers(start + MIN))
        assertFalse(intents.covers(start))
        assertEquals(listOf(MealModeStart(start, "lunch")), reader.mealModeStarts().entries)
    }

    @Test
    fun journal_marksItsStart_beforeAnyLine() = runTest {
        val storage = InMemoryAimiStorage()
        ReportJournal(storage, backgroundScope, startedAtMs = start)
        runCurrent()
        val reader = ReportJournalReader(storage)
        // a quiet day after the start is known to be quiet, not unknown
        assertTrue(reader.bolusIntents().covers(start))
        assertTrue(reader.mealModeStarts().covers(start))
        assertTrue(reader.healthByDay().covers(start))
        assertTrue(reader.bolusIntents().entries.isEmpty())
    }

    @Test
    fun reader_withoutFiles_coversNothing() {
        val reader = ReportJournalReader(InMemoryAimiStorage())
        assertNull(reader.bolusIntents().installedAtMs)
        assertFalse(reader.mealModeStarts().covers(0L))
        assertTrue(reader.healthByDay().entries.isEmpty())
    }

    @Test
    fun mealModeSeenAgainAfterARestart_isKeptOnce() = runTest {
        val storage = InMemoryAimiStorage()
        // two app runs see the same lunch, one minute apart
        ReportJournal(storage, backgroundScope).take(ReportRecords.mealModeStarts(start + 5 * MIN, mapOf("lunch" to 5L), previous = emptyList()))
        ReportJournal(storage, backgroundScope).take(ReportRecords.mealModeStarts(start + 6 * MIN, mapOf("lunch" to 5L), previous = emptyList()))
        runCurrent()
        assertEquals(listOf(MealModeStart(start, "lunch")), ReportJournalReader(storage).mealModeStarts().entries)
    }

    @Test
    fun health_countsPerDay_growPerSession_andSessionsAddUp() = runTest {
        val storage = InMemoryAimiStorage()
        val first = ReportJournal(storage, backgroundScope, startedAtMs = 1L)
        repeat(3) { first.take(listOf(ReportRecords.health(ReportHealthKind.TICK, start + it * 60 * MIN, paris.id))) }
        first.take(listOf(ReportRecords.health(ReportHealthKind.UAM_MODEL_MISSING, start + 3 * 60 * MIN, paris.id)))
        // the app restarts: a new session counts from 0 again
        val second = ReportJournal(storage, backgroundScope, startedAtMs = 2L)
        repeat(2) { second.take(listOf(ReportRecords.health(ReportHealthKind.TICK, start + (4 + it) * 60 * MIN, paris.id))) }
        runCurrent()
        val health = ReportJournalReader(storage).healthByDay().entries.toMap()
        assertEquals(mapOf(ReportHealthKind.TICK to 5, ReportHealthKind.UAM_MODEL_MISSING to 1), health.getValue(day.toString()))
    }

    @Test
    fun intent_isMatchedToTheNearestBolus() {
        val intents = listOf(
            BolusIntent(start, "GlobalAIMI", "GlobalAIMI", 0.3),
            BolusIntent(start + 5 * MIN, "LegacyMealModes", "LegacyMealModes", 3.0)
        )
        assertEquals("LegacyMealModes", intentFor(start + 5 * MIN + 20_000L, intents)?.originOwner)
        assertEquals("GlobalAIMI", intentFor(start + 40_000L, intents)?.originOwner)
        assertNull(intentFor(start + 20 * MIN, intents))
    }

    @Test
    fun day_prebolusIsAPartOfTheSmb_andUnknownWithoutJournal() {
        val boluses = listOf(
            ReportBolus(start + 60 * MIN, 3.0, ReportBolus.Kind.SMB, prebolus = true),
            ReportBolus(start + 70 * MIN, 0.4, ReportBolus.Kind.SMB)
        )
        val known = aggregate(boluses, DayJournal(intentKnown = true, mealModeStarts = 1, health = mapOf(ReportHealthKind.TICK to 288)))
        assertEquals(3.4, known.insulin.smbUnits, 1e-9)
        assertEquals(3.0, known.insulin.prebolusUnits!!, 1e-9)
        assertEquals(1, known.insulin.prebolusCount)
        assertEquals(1, known.mealModeStarts)
        val unknown = aggregate(boluses, DayJournal.NONE)
        assertNull(unknown.insulin.prebolusUnits)
        assertNull(unknown.mealModeStarts)
        assertNull(unknown.health)
        // the new fields survive the cache
        val back = DayAggregateJson.decode(DayAggregateJson.encode(known))!!
        assertEquals(known.insulin, back.insulin)
        assertEquals(known.health, back.health)
        assertEquals(known.mealModeStarts, back.mealModeStarts)
    }

    @Test
    fun engine_prebolusOnlyWhenEveryDayIsKnown_andHealthIsSummed() {
        val dates = ReportPeriod.WEEK_1.dates(LocalDate(2026, 6, 15))
        val healthy = mapOf(ReportHealthKind.TICK to 288)
        val broken = mapOf(ReportHealthKind.TICK to 288, ReportHealthKind.UAM_MODEL_MISSING to 288)
        val days = dates.mapIndexed { i, date ->
            val journal = DayJournal(intentKnown = true, mealModeStarts = 0, health = if (i >= 5) broken else healthy)
            aggregate(listOf(ReportBolus(dayStart(date) + 60 * MIN, 2.0, ReportBolus.Kind.SMB, prebolus = true)), journal, date)
        }
        val report = ReportEngine.build(ReportPeriod.WEEK_1, dates, days, emptyList())
        assertEquals(2.0, report.insulin!!.prebolusPerDay!!, 1e-9)
        val health = report.health!!
        assertEquals(7, health.days)
        assertEquals(7 * 288, health.ticks)
        assertEquals(listOf(HealthProblem(ReportHealthKind.UAM_MODEL_MISSING, 576, 2, dates[5], dates[6])), health.problems)

        val oneUnknown = days.mapIndexed { i, d -> if (i == 0) aggregate(emptyList(), DayJournal.NONE, dates[0]) else d }
        val partial = ReportEngine.build(ReportPeriod.WEEK_1, dates, oneUnknown, emptyList())
        assertNull(partial.insulin!!.prebolusPerDay)
        assertEquals(6, partial.health!!.days)
    }

    @Test
    fun ml_onlyWhenThePluginWasUsed_andCountedInThePeriod() {
        assertNull(ReportEngine.mlOf(MlHistory.EMPTY, 0L, 100L))
        val history = MlHistory(
            runs = listOf(
                MlTrainingRun("AIMI", 10L, "MODEL_ADDED", true, null, "m1", 900),
                MlTrainingRun("AIMI", 20L, "NOT_ENOUGH_DATA", false, "ROWS", null, 50),
                MlTrainingRun("AIMI", 30L, "NOT_ENOUGH_DATA", false, "ROWS", null, 60),
                MlTrainingRun("AIMI", 500L, "MODEL_ADDED", true, null, "m2", 1000)
            ),
            models = listOf(
                MlModelRecord("AIMI", "m1", "ACTIVE", "PROMOTED", 10L, 40L, 50L, null),
                MlModelRecord("AIMI", "m2", "SHADOW", "PROMOTED", 500L, null, null, null)
            ),
            runsKnownFromMs = 10L
        )
        val ml = ReportEngine.mlOf(history, 0L, 100L)!!
        assertEquals(3, ml.runs)
        assertEquals(mapOf("ROWS" to 2), ml.runsWithoutModel)
        assertEquals(0, ml.errorRuns)
        assertEquals(1, ml.modelsAdded)
        assertEquals(listOf(ActiveMlModel("AIMI", "m1", 50L)), ml.activeModels)
        assertEquals(10L, ml.runsKnownFromMs)
    }

    private fun dayStart(date: LocalDate) = DayAggregator.dayBounds(date, paris).startMs

    private fun aggregate(boluses: List<ReportBolus>, journal: DayJournal, date: LocalDate = day): DayAggregate {
        val s = dayStart(date)
        return DayAggregator.aggregate(
            date = date,
            zone = paris,
            glucose = List(288) { ReportGlucose(s + it * 5 * MIN, 120.0) },
            boluses = boluses,
            steps = List(288) { ReportInsulinStep(s + it * 5 * MIN, 0.8, 0.8) },
            carbs = emptyList(),
            announcements = emptyList(),
            announcementsComplete = false,
            journal = journal,
            nowMs = Long.MAX_VALUE / 2
        ).also { assertTrue(GlucoseAccumulator.restore(it.glucose).minutes > 0.0) }
    }

    private companion object {

        const val MIN = 60_000L
    }
}
