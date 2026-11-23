// Plugin ML AIMI - MTRDIAB
package app.aaps.database

import app.aaps.database.daos.AimiMlContextCounts
import app.aaps.database.daos.AimiMlSampleCounts
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.entities.AimiMlSample
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

/** The counters of the status screen of the ML plugin, run on the real SQLite. */
class AimiMlSampleCountsQueryTest {

    private val directory = createTempDirectory("aaps-aimi-ml-counts-test")

    @AfterTest
    fun tearDown() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `an empty table gives zero counts and no times`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            assertThat(database.aimiMlSampleDao.countsForAlgorithm(HOST, 0L)).isEqualTo(AimiMlSampleCounts(0, 0, 0, 0, 0, null, null))
            assertThat(database.aimiMlSampleDao.contextCountsForAlgorithm(HOST)).isEmpty()
        } finally {
            database.close()
        }
    }

    @Test
    fun `counters follow the corpus flag the delivered SMB and the context`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            dao.insertAll(
                listOf(
                    // Day 0: usable, dosed, during a declared meal.
                    sample(T0 + 1 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.MEAL_ANNOUNCED),
                    // Day 0: usable, dosed, outside a meal.
                    sample(T0 + 6 * MIN, usable = true, delivered = 0.2, context = AimiMlSample.ContextCode.HYPER_CORRECTION),
                    // Day 1: usable, dosed, but no context: never counted as outside a meal.
                    sample(T0 + DAY + 1 * MIN, usable = true, delivered = 0.1, context = null),
                    // Day 1: usable, no dose.
                    sample(T0 + DAY + 6 * MIN, usable = true, delivered = 0.0, context = AimiMlSample.ContextCode.NIGHT),
                    // Day 2: not usable, dosed: does not count as dosed.
                    sample(T0 + 2 * DAY + 1 * MIN, usable = false, delivered = 0.4, context = AimiMlSample.ContextCode.OTHER),
                    // Day 2: delivered unknown.
                    sample(T0 + 2 * DAY + 6 * MIN, usable = true, delivered = null, context = AimiMlSample.ContextCode.OTHER),
                    // Other host and imported rows are never counted.
                    sample(T0 + 2 * DAY + 11 * MIN, usable = true, delivered = 0.5, context = AimiMlSample.ContextCode.OTHER, host = "AIMI"),
                    sample(T0 + 2 * DAY + 16 * MIN, usable = true, delivered = 0.5, context = AimiMlSample.ContextCode.OTHER, provenance = AimiMlSample.Provenance.RECONSTRUCTED_BDD),
                )
            )

            assertThat(dao.countsForAlgorithm(HOST, 0L)).isEqualTo(
                AimiMlSampleCounts(
                    samples = 6,
                    usableSamples = 5,
                    usableDosedSamples = 3,
                    usableDosedOutsideMealSamples = 1,
                    collectionDays = 3,
                    firstSampleMs = T0 + 1 * MIN,
                    lastSampleMs = T0 + 2 * DAY + 6 * MIN
                )
            )
            // From day 1 on.
            assertThat(dao.countsForAlgorithm(HOST, T0 + DAY)).isEqualTo(
                AimiMlSampleCounts(
                    samples = 4,
                    usableSamples = 3,
                    usableDosedSamples = 1,
                    usableDosedOutsideMealSamples = 0,
                    collectionDays = 2,
                    firstSampleMs = T0 + DAY + 1 * MIN,
                    lastSampleMs = T0 + 2 * DAY + 6 * MIN
                )
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun `outside a meal uses the meal signal age when it is known, else the old context rule`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            dao.insertAll(
                listOf(
                    // Known signal age 120: no meal signal in the window, outside a meal, whatever the context says.
                    sample(T0 + 1 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.MEAL_ANNOUNCED, mealSignalAgeMin = 120),
                    // Known signal 40 minutes old: inside a meal, even with a context that is not a meal.
                    sample(T0 + 6 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.UNANNOUNCED_RISE, mealSignalAgeMin = 40, mealSignal = AimiMlSample.MealSignal.UAM_DETECTED),
                    // Known signal 119 minutes old: still inside the window.
                    sample(T0 + 11 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.OTHER, mealSignalAgeMin = 119, mealSignal = AimiMlSample.MealSignal.CARBS),
                    // Known "no signal" and no context at all: outside a meal.
                    sample(T0 + 16 * MIN, usable = true, delivered = 0.3, context = null, mealSignalAgeMin = 120),
                    // Unknown signal (row from before version 38): old rule, a known context that is not a meal.
                    sample(T0 + 21 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.NIGHT),
                    // Unknown signal and no context: never outside a meal.
                    sample(T0 + 26 * MIN, usable = true, delivered = 0.3, context = null),
                    // Unknown signal and a declared meal: inside.
                    sample(T0 + 31 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.MEAL_ANNOUNCED),
                    // Outside a meal but no dose: not counted.
                    sample(T0 + 36 * MIN, usable = true, delivered = 0.0, context = null, mealSignalAgeMin = 120),
                )
            )

            val counts = dao.countsForAlgorithm(HOST, 0L)
            assertThat(counts.usableDosedSamples).isEqualTo(7)
            assertThat(counts.usableDosedOutsideMealSamples).isEqualTo(3)
        } finally {
            database.close()
        }
    }

    @Test
    fun `a day is the local calendar day`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            // 23:30 UTC and 00:30 UTC the next day are two UTC days, but one local day at UTC-2.
            val minusTwoHours = -2 * 60 * MIN
            dao.insertAll(
                listOf(
                    sample(T0 + DAY - 30 * MIN, usable = false, delivered = null, context = null, utcOffset = minusTwoHours),
                    sample(T0 + DAY + 30 * MIN, usable = false, delivered = null, context = null, utcOffset = minusTwoHours),
                )
            )

            assertThat(dao.countsForAlgorithm(HOST, 0L).collectionDays).isEqualTo(1)
        } finally {
            database.close()
        }
    }

    @Test
    fun `coverage counts per context use the corpus flag and the label`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            dao.insertAll(
                listOf(
                    sample(T0 + 1 * MIN, usable = true, delivered = 0.0, label = 0.2, context = AimiMlSample.ContextCode.NIGHT),
                    sample(T0 + 6 * MIN, usable = true, delivered = 0.0, label = 0.0, context = AimiMlSample.ContextCode.NIGHT),
                    sample(T0 + 11 * MIN, usable = false, delivered = 0.0, label = 0.3, context = AimiMlSample.ContextCode.NIGHT),
                    sample(T0 + 16 * MIN, usable = true, delivered = 0.0, label = 0.1, context = AimiMlSample.ContextCode.POST_HYPO),
                    sample(T0 + 21 * MIN, usable = true, delivered = 0.0, label = 0.1, context = null),
                )
            )

            assertThat(dao.contextCountsForAlgorithm(HOST)).containsExactly(
                AimiMlContextCounts("NIGHT", samples = 3, usableSamples = 2, usableLabelNonZero = 1),
                AimiMlContextCounts("POST_HYPO", samples = 1, usableSamples = 1, usableLabelNonZero = 1),
            )
        } finally {
            database.close()
        }
    }

    @Test
    fun `training reads page by timestamp then id and the regime rows see every host`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            val bdd = AimiMlSample.Provenance.RECONSTRUCTED_BDD
            dao.insertAll(
                listOf(
                    sample(T0 + 1 * MIN, usable = true, delivered = 0.1, context = null),
                    sample(T0 + 2 * MIN, usable = true, delivered = 0.1, context = null, host = "AIMI"),
                    sample(T0 + 2 * MIN, usable = true, delivered = 0.1, context = null, provenance = bdd),
                    // Two rows of the host at the same time: the row id decides the order.
                    sample(T0 + 3 * MIN, usable = true, delivered = 0.1, context = null),
                    sample(T0 + 3 * MIN, usable = true, delivered = 0.1, context = null, provenance = bdd),
                    sample(T0 + 4 * MIN, usable = true, delivered = 0.1, context = null),
                    // After the end of the window.
                    sample(T0 + 9 * MIN, usable = true, delivered = 0.1, context = null),
                )
            )
            val to = T0 + 5 * MIN

            val regimeRows = dao.regimeRowsBetween(T0 + 1 * MIN, to)
            assertThat(regimeRows.map { it.timestamp to it.algorithm }).containsExactly(
                T0 + 1 * MIN to HOST, T0 + 2 * MIN to "AIMI", T0 + 2 * MIN to HOST, T0 + 3 * MIN to HOST, T0 + 3 * MIN to HOST, T0 + 4 * MIN to HOST,
            ).inOrder()
            assertThat(regimeRows[2].provenance).isEqualTo(bdd.name)

            val first = dao.hostSamplesAfter(HOST, T0 + 1 * MIN, Long.MIN_VALUE, to, 3)
            assertThat(first.map { it.timestamp to it.provenance }).containsExactly(
                T0 + 1 * MIN to AimiMlSample.Provenance.NATIVE, T0 + 2 * MIN to bdd, T0 + 3 * MIN to AimiMlSample.Provenance.NATIVE,
            ).inOrder()
            val second = dao.hostSamplesAfter(HOST, first.last().timestamp, first.last().id, to, 3)
            assertThat(second.map { it.timestamp to it.provenance }).containsExactly(
                T0 + 3 * MIN to bdd, T0 + 4 * MIN to AimiMlSample.Provenance.NATIVE,
            ).inOrder()
        } finally {
            database.close()
        }
    }

    @Test
    fun pending_rows_are_out_of_the_counters_and_are_completed_once() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            val ids = dao.insertAll(
                listOf(
                    sample(T0 + 1 * MIN, usable = true, delivered = 0.2, context = AimiMlSample.ContextCode.OTHER),
                    // Pending: usable and dosed by its columns, but not resolved yet.
                    sample(T0 + 6 * MIN, usable = true, delivered = 0.3, context = AimiMlSample.ContextCode.OTHER, resolved = false),
                    sample(T0 + 11 * MIN, usable = false, delivered = null, context = null, resolved = false),
                    // An imported row is never pending for the capture.
                    sample(T0 + 16 * MIN, usable = true, delivered = 0.1, context = null, provenance = AimiMlSample.Provenance.RECONSTRUCTED_BDD, resolved = false),
                )
            )

            assertThat(dao.countsForAlgorithm(HOST, 0L).samples).isEqualTo(1)
            assertThat(dao.contextCountsForAlgorithm(HOST)).containsExactly(AimiMlContextCounts("OTHER", 1, 1, 1))
            assertThat(dao.countPendingForAlgorithm(HOST)).isEqualTo(2)
            assertThat(dao.oldestPendingForAlgorithm(HOST)).isEqualTo(T0 + 6 * MIN)
            assertThat(dao.oldestPendingForAlgorithm("AIMI")).isNull()
            // The regime timeline sees pending rows: they are real ticks of the host.
            assertThat(dao.regimeRowsBetween(T0, T0 + DAY)).hasSize(4)

            val firstPage = dao.pendingAfter(Long.MIN_VALUE, Long.MIN_VALUE, 1)
            assertThat(firstPage.map { it.timestamp }).containsExactly(T0 + 6 * MIN)
            val secondPage = dao.pendingAfter(firstPage.last().timestamp, firstPage.last().id, 10)
            assertThat(secondPage.map { it.timestamp }).containsExactly(T0 + 11 * MIN)

            // A null delivered SMB keeps the stored one.
            val pendingId = ids[1]
            val done = dao.complete(
                id = pendingId, resolvedAtMs = T0 + DAY, deliveredSmbU = null, outcomeBg30Mgdl = 140.0, outcomeTimestampMs = T0 + 36 * MIN,
                labelSmbU = 0.3, tdd7dPerHour = 1.0, tdd2dPerHour = 1.0, tddDailyPerHour = 1.0, tdd24hPerHour = 1.0, lastCarbAgeMin = 90,
                contextCode = "NIGHT", regimeFlags = 0, exclusionFlags = 0, inResidualCorpus = 1,
            )
            assertThat(done).isEqualTo(1)
            // A second completion of the same row changes nothing.
            val again = dao.complete(
                id = pendingId, resolvedAtMs = T0 + 2 * DAY, deliveredSmbU = 9.0, outcomeBg30Mgdl = 40.0, outcomeTimestampMs = null,
                labelSmbU = null, tdd7dPerHour = null, tdd2dPerHour = null, tddDailyPerHour = null, tdd24hPerHour = null, lastCarbAgeMin = null,
                contextCode = null, regimeFlags = 0, exclusionFlags = 2, inResidualCorpus = 0,
            )
            assertThat(again).isEqualTo(0)

            val row = dao.hostSamplesAfter(HOST, T0 + 6 * MIN, Long.MIN_VALUE, T0 + 6 * MIN, 10).single()
            assertThat(row.resolvedAtMs).isEqualTo(T0 + DAY)
            assertThat(row.deliveredSmbU).isEqualTo(0.3)
            assertThat(row.outcomeBg30Mgdl).isEqualTo(140.0)
            assertThat(row.contextCode).isEqualTo(AimiMlSample.ContextCode.NIGHT)
            assertThat(dao.countsForAlgorithm(HOST, 0L).samples).isEqualTo(2)
            assertThat(dao.countPendingForAlgorithm(HOST)).isEqualTo(1)
        } finally {
            database.close()
        }
    }

    private fun sample(
        timestamp: Long,
        usable: Boolean,
        delivered: Double?,
        context: AimiMlSample.ContextCode?,
        label: Double? = delivered,
        host: String = HOST,
        provenance: AimiMlSample.Provenance = AimiMlSample.Provenance.NATIVE,
        utcOffset: Long = 0L,
        mealSignalAgeMin: Int? = null,
        mealSignal: AimiMlSample.MealSignal? = null,
        resolved: Boolean = true,
    ) = AimiMlSample(
        timestamp = timestamp,
        utcOffset = utcOffset,
        algorithm = host,
        provenance = provenance,
        phase = AimiMlSample.Phase.BASELINE,
        decisionOrigin = AimiMlSample.DecisionOrigin.BASELINE,
        contextCode = context,
        createdAtMs = timestamp,
        resolvedAtMs = if (resolved) timestamp else null,
        bgMgdl = 120.0,
        hourOfDay = 12,
        isWeekend = 0,
        labelSmbU = label,
        labelKind = AimiMlSample.LabelKind.PRE_CAP,
        deliveredSmbU = delivered,
        inResidualCorpus = if (usable) 1 else 0,
        mealSignalKind = mealSignal,
        mealSignalAgeMin = mealSignalAgeMin,
    )

    private companion object {

        const val HOST = "OPENAPS_SMB"
        const val MIN = 60_000L
        const val DAY = 24 * 60 * MIN

        // 2026-11-21 00:00 UTC.
        const val T0 = 1_795_219_200_000L
    }
}
