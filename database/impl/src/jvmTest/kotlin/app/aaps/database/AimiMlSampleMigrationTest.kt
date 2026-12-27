// Plugin ML AIMI - MTRDIAB
package app.aaps.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.DATABASE_VERSION
import app.aaps.database.di.MIGRATION_37_TO_38_COLUMNS
import app.aaps.database.di.MIGRATION_38_TO_39_COLUMNS
import app.aaps.database.di.databaseMigrations
import app.aaps.database.entities.AimiMlSample
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * The migrations of the AIMI ML sample table must give exactly the table Room expects for
 * [AimiMlSample]. Room checks the table when it opens a migrated database and refuses to start on
 * any difference, so a mismatch here would stop the app at the first launch after the update.
 */
class AimiMlSampleMigrationTest {

    private val directory = createTempDirectory("aaps-aimi-ml-migration-test")
    private val driver = BundledSQLiteDriver()

    @AfterTest
    fun tearDown() {
        directory.toFile().deleteRecursively()
    }

    @Test
    fun `migration 36 to 37 creates the table and indices Room expects`() {
        val migrated = driver.open("$directory/migrated.db")
        val expected = driver.open("$directory/expected.db")
        try {
            migration(36, 37).migrate(migrated)
            sampleTableStatements(SCHEMA_37).forEach { expected.execSQL(it) }

            // Both go through SQLite, so the stored SQL is normalised the same way on both sides.
            assertThat(schemaOf(migrated)).isEqualTo(schemaOf(expected))
            assertThat(schemaOf(migrated)).hasSize(4)
        } finally {
            migrated.close()
            expected.close()
        }
    }

    @Test
    fun `migration 37 to 38 gives the columns and indices of schema 38`() {
        val migrated = driver.open("$directory/migrated.db")
        val expected = driver.open("$directory/expected.db")
        try {
            migration(36, 37).migrate(migrated)
            migration(37, 38).migrate(migrated)
            sampleTableStatements(SCHEMA_38).forEach { expected.execSQL(it) }

            // What Room compares when it opens the database: name, type, not null, primary key.
            assertThat(columnsOf(migrated)).isEqualTo(columnsOf(expected))
            assertThat(columnsOf(migrated)).hasSize(54 + MIGRATION_37_TO_38_COLUMNS.size)
            assertThat(indexSqlOf(migrated)).isEqualTo(indexSqlOf(expected))
            // The stored table SQL differs only by the DEFAULT clauses that ALTER TABLE needs for
            // the two NOT NULL columns. Room's schema has no default there (same as `carbInsulin`
            // of migration 31 to 32), and Room does not compare a default the entity does not declare.
            val migratedTableSql = tableSqlOf(migrated).replace(" DEFAULT 'RESIDUAL'", "").replace(" DEFAULT 0", "")
            assertThat(migratedTableSql).isEqualTo(tableSqlOf(expected))
        } finally {
            migrated.close()
            expected.close()
        }
    }

    /**
     * The trap this closes: real databases carry indices Room does not expect - `index_carbs_end` and
     * its four siblings, created by older versions. Room only checks the schema when a migration
     * runs, so an index added long ago is silent until the NEXT version bump, and then it fails the
     * upgrade with a message about a table the new migration never touched. Every migration ends
     * with `dropCustomIndexes` for that reason; the one written on 2026-12-27 did not, and the
     * failure landed in an iOS engine test about heart rate windows.
     */
    @Test
    fun `the last migration drops the indices Room does not expect`() {
        val migrated = driver.open("$directory/customIndexes.db")
        try {
            migration(36, 37).migrate(migrated)
            migration(37, 38).migrate(migrated)
            // A database that reached 38 and had the index put back, as the real ones have. Only
            // the index matters here, so the table is the smallest one that can carry it.
            migrated.execSQL("CREATE TABLE IF NOT EXISTS `carbs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL)")
            migrated.execSQL("CREATE INDEX IF NOT EXISTS `index_carbs_end` ON `carbs` (`timestamp`)")

            migration(38, DATABASE_VERSION).migrate(migrated)

            val left = buildSet {
                migrated.prepare("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE '%_end'").use {
                    while (it.step()) add(it.getText(0))
                }
            }
            assertThat(left).isEmpty()
        } finally {
            migrated.close()
        }
    }

    @Test
    fun `migration 38 to 39 gives the columns and indices of schema 39`() {
        val migrated = driver.open("$directory/migrated39.db")
        val expected = driver.open("$directory/expected39.db")
        try {
            migration(36, 37).migrate(migrated)
            migration(37, 38).migrate(migrated)
            migration(38, 39).migrate(migrated)
            sampleTableStatements(SCHEMA_39).forEach { expected.execSQL(it) }

            assertThat(columnsOf(migrated)).isEqualTo(columnsOf(expected))
            assertThat(columnsOf(migrated)).hasSize(54 + MIGRATION_37_TO_38_COLUMNS.size + MIGRATION_38_TO_39_COLUMNS.size)
            assertThat(indexSqlOf(migrated)).isEqualTo(indexSqlOf(expected))
            val migratedTableSql = tableSqlOf(migrated).replace(" DEFAULT 'RESIDUAL'", "").replace(" DEFAULT 0", "")
            assertThat(migratedTableSql).isEqualTo(tableSqlOf(expected))
        } finally {
            migrated.close()
            expected.close()
        }
    }

    @Test
    fun `Room opens a version 37 database, migrates it to the current version and keeps the old rows`() = runTest {
        val path = "$directory/aaps.db"
        val old = driver.open(path)
        try {
            fullSchemaStatements(SCHEMA_37).forEach { old.execSQL(it) }
            old.execSQL(
                "INSERT INTO `$TABLE_AIMI_ML_SAMPLES` (`timestamp`, `utcOffset`, `algorithm`, `schemaVersion`, `provenance`, `phase`, " +
                    "`decisionOrigin`, `contextCode`, `createdAtMs`, `resolvedAtMs`, `bgMgdl`, `hourOfDay`, `isWeekend`, `baselineFormulaVersion`, " +
                    "`labelKind`, `deliveredSmbU`, `regimeFlags`, `exclusionFlags`, `inResidualCorpus`) " +
                    // A resolved row, as every version before the pending rows wrote it.
                    "VALUES (1000, 0, '$HOST', 1, 'NATIVE', 'BASELINE', 'BASELINE', 'HYPER_CORRECTION', 1000, 1000, 180.0, 12, 0, 1, " +
                    "'PRE_CAP', 0.3, 0, 0, 1)"
            )
            old.execSQL("PRAGMA user_version = 37")
        } finally {
            old.close()
        }

        val database = JvmAppDatabaseBuilder().provideAppDatabase(path)
        try {
            // The first query opens the database: Room runs 37 -> current, then checks every table
            // against the entities and throws on any difference.
            assertThat(database.aimiMlSampleDao.countForAlgorithm(HOST)).isEqualTo(1)
            // The old row has no meal signal data, so the old rule counts it: a known context that
            // is not a declared meal.
            assertThat(database.aimiMlSampleDao.countsForAlgorithm(HOST, 0L).usableDosedOutsideMealSamples).isEqualTo(1)
        } finally {
            database.close()
        }

        val migrated = driver.open(path)
        try {
            migrated.prepare(
                "SELECT `headMode`, `stepsAvailable`, `pluginValueU`, `steps5m`, `steps180m`, `mealSignalKind`, `mealSignalTag`, " +
                    "`mealSignalAgeMin` FROM `$TABLE_AIMI_ML_SAMPLES`"
            ).use { statement ->
                assertThat(statement.step()).isTrue()
                assertThat(statement.getText(0)).isEqualTo("RESIDUAL")
                assertThat(statement.getLong(1)).isEqualTo(0L)
                // Steps and meal signal of an old row are unknown: null, never 0 or "no meal".
                (2..7).forEach { assertThat(statement.isNull(it)).isTrue() }
                assertThat(statement.step()).isFalse()
            }
            migrated.prepare("PRAGMA user_version").use { statement ->
                assertThat(statement.step()).isTrue()
                // The current version, not a literal: this checks that Room ran every migration,
                // and it does not have to be edited again at the next one.
                assertThat(statement.getLong(0)).isEqualTo(DATABASE_VERSION.toLong())
            }
        } finally {
            migrated.close()
        }
    }

    /**
     * A build at version 36 opened over a version 38 database drops only the tables it knows. The
     * sample table stays, with all its version 38 columns and rows, while the version is 36. The newer
     * build must open that database again instead of failing on "duplicate column name".
     */
    @Test
    fun `a version 36 database that kept the version 38 sample table opens again`() = runTest {
        val path = "$directory/aaps.db"
        val old = driver.open(path)
        try {
            fullSchemaStatements(SCHEMA_36).forEach { old.execSQL(it) }
            sampleTableStatements(SCHEMA_38).forEach { old.execSQL(it) }
            old.execSQL(
                "INSERT INTO `$TABLE_AIMI_ML_SAMPLES` (`timestamp`, `utcOffset`, `algorithm`, `schemaVersion`, `provenance`, `phase`, " +
                    "`decisionOrigin`, `createdAtMs`, `bgMgdl`, `hourOfDay`, `isWeekend`, `baselineFormulaVersion`, `labelKind`, " +
                    "`regimeFlags`, `exclusionFlags`, `inResidualCorpus`, `headMode`, `stepsAvailable`, `steps5m`) " +
                    "VALUES (1000, 0, '$HOST', 1, 'NATIVE', 'BASELINE', 'BASELINE', 1000, 180.0, 12, 0, 1, 'PRE_CAP', 0, 0, 1, 'VALUE', 1, 42)"
            )
            old.execSQL("PRAGMA user_version = 36")
        } finally {
            old.close()
        }

        val database = JvmAppDatabaseBuilder().provideAppDatabase(path)
        try {
            // Room runs 36 -> current and checks every table against the entities.
            assertThat(database.aimiMlSampleDao.countForAlgorithm(HOST)).isEqualTo(1)
        } finally {
            database.close()
        }

        val migrated = driver.open(path)
        try {
            // The kept row keeps its version 38 values.
            migrated.prepare("SELECT `headMode`, `stepsAvailable`, `steps5m` FROM `$TABLE_AIMI_ML_SAMPLES`").use { statement ->
                assertThat(statement.step()).isTrue()
                assertThat(statement.getText(0)).isEqualTo("VALUE")
                assertThat(statement.getLong(1)).isEqualTo(1L)
                assertThat(statement.getLong(2)).isEqualTo(42L)
            }
            assertThat(columnsOf(migrated)).hasSize(54 + MIGRATION_37_TO_38_COLUMNS.size + MIGRATION_38_TO_39_COLUMNS.size)
        } finally {
            migrated.close()
        }
    }

    /**
     * 38.json was first written by hand, with a placeholder identity hash, because the hash is
     * computed by the Room compiler. The build exports the real file (room.schemaLocation). If this
     * test fails, delete 38.json, build the module again and commit the file Room writes.
     */
    @Test
    fun `schema 38 carries the identity hash written by Room`() {
        val database = schema(SCHEMA_38)["database"]!!.jsonObject
        assertThat(database["version"]!!.jsonPrimitive.content).isEqualTo("38")
        assertThat(database["identityHash"]!!.jsonPrimitive.content).matches("[0-9a-f]{32}")
    }

    @Test
    fun `a sample is written once per timestamp and provenance`() = runTest {
        val database = JvmAppDatabaseBuilder().provideAppDatabase("$directory/aaps.db")
        try {
            val dao = database.aimiMlSampleDao
            val first = dao.insertAll(listOf(sample(timestamp = 1_000L), sample(timestamp = 2_000L)))
            val again = dao.insertAll(listOf(sample(timestamp = 1_000L)))

            assertThat(first.all { it > 0 }).isTrue()
            assertThat(again).containsExactly(-1L)
            assertThat(dao.countForAlgorithm(HOST)).isEqualTo(2)
            assertThat(dao.countForAlgorithm("AIMI")).isEqualTo(0)
        } finally {
            database.close()
        }
    }

    private fun migration(from: Int, to: Int) = databaseMigrations.single { it.startVersion == from && it.endVersion == to }

    private fun sample(timestamp: Long) = AimiMlSample(
        timestamp = timestamp,
        algorithm = HOST,
        provenance = AimiMlSample.Provenance.NATIVE,
        phase = AimiMlSample.Phase.BASELINE,
        decisionOrigin = AimiMlSample.DecisionOrigin.BASELINE,
        createdAtMs = timestamp,
        bgMgdl = 120.0,
        hourOfDay = 12,
        isWeekend = 0,
        predCurve = AimiMlSample.PredCurve.IOB,
        labelKind = AimiMlSample.LabelKind.PRE_CAP,
    )

    private fun schema(file: String): JsonObject = Json.parseToJsonElement(File(file).readText()).jsonObject

    private fun entities(file: String): List<JsonObject> =
        schema(file)["database"]!!.jsonObject["entities"]!!.jsonArray.map { it.jsonObject }

    /** The table and indices of one entity, as Room would create them. */
    private fun entityStatements(entity: JsonObject): List<String> {
        val table = entity["tableName"]!!.jsonPrimitive.content
        val indices = entity["indices"]?.jsonArray?.map { it.jsonObject["createSql"]!!.jsonPrimitive.content }.orEmpty()
        return (listOf(entity["createSql"]!!.jsonPrimitive.content) + indices).map { it.replace("\${TABLE_NAME}", table) }
    }

    private fun sampleTableStatements(file: String): List<String> =
        entityStatements(entities(file).single { it["tableName"]!!.jsonPrimitive.content == TABLE_AIMI_ML_SAMPLES })

    /** The whole database of [file], as a fresh install of that version would have it. */
    private fun fullSchemaStatements(file: String): List<String> {
        val setupQueries = schema(file)["database"]!!.jsonObject["setupQueries"]!!.jsonArray.map { it.jsonPrimitive.content }
        return entities(file).flatMap { entityStatements(it) } + setupQueries
    }

    private fun schemaOf(connection: SQLiteConnection): List<String> =
        connection.prepare("SELECT sql FROM sqlite_master WHERE tbl_name = ? AND sql IS NOT NULL ORDER BY name").use { statement ->
            statement.bindText(1, TABLE_AIMI_ML_SAMPLES)
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    private fun tableSqlOf(connection: SQLiteConnection): String =
        connection.prepare("SELECT sql FROM sqlite_master WHERE type = 'table' AND name = ?").use { statement ->
            statement.bindText(1, TABLE_AIMI_ML_SAMPLES)
            check(statement.step())
            statement.getText(0)
        }

    private fun indexSqlOf(connection: SQLiteConnection): List<String> =
        connection.prepare("SELECT sql FROM sqlite_master WHERE type = 'index' AND tbl_name = ? AND sql IS NOT NULL ORDER BY name").use { statement ->
            statement.bindText(1, TABLE_AIMI_ML_SAMPLES)
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    /** One line per column: name, type, not null, primary key position. The default value is left out. */
    private fun columnsOf(connection: SQLiteConnection): List<String> =
        connection.prepare("PRAGMA table_info(`$TABLE_AIMI_ML_SAMPLES`)").use { statement ->
            buildList {
                while (statement.step()) add("${statement.getText(1)} ${statement.getText(2)} ${statement.getLong(3)} ${statement.getLong(5)}")
            }
        }

    private companion object {

        const val HOST = "OPENAPS_SMB"
        const val SCHEMA_36 = "src/androidDeviceTest/assets/app.aaps.database.AppDatabase/36.json"
        const val SCHEMA_37 ="src/androidDeviceTest/assets/app.aaps.database.AppDatabase/37.json"
        const val SCHEMA_38 = "src/androidDeviceTest/assets/app.aaps.database.AppDatabase/38.json"
        const val SCHEMA_39 = "src/androidDeviceTest/assets/app.aaps.database.AppDatabase/39.json"
    }
}
