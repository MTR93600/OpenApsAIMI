// Plugin ML AIMI - MTRDIAB
package app.aaps.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.di.databaseMigrations
import app.aaps.database.entities.AimiMlSample
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test

/**
 * The 36 to 37 migration must create exactly the table Room expects for [AimiMlSample].
 * Room checks the table when it opens a migrated database and refuses to start on any difference,
 * so a mismatch here would stop the app at the first launch after the update.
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
            databaseMigrations.single { it.startVersion == 36 && it.endVersion == 37 }.migrate(migrated)
            roomSchemaStatements().forEach { expected.execSQL(it) }

            // Both go through SQLite, so the stored SQL is normalised the same way on both sides.
            assertThat(schemaOf(migrated)).isEqualTo(schemaOf(expected))
            assertThat(schemaOf(migrated)).hasSize(4)
        } finally {
            migrated.close()
            expected.close()
        }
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

    private fun roomSchemaStatements(): List<String> {
        val schema = Json.parseToJsonElement(File(SCHEMA_37).readText()).jsonObject
        val entity = schema["database"]!!.jsonObject["entities"]!!.jsonArray
            .map { it.jsonObject }
            .single { it["tableName"]!!.jsonPrimitive.content == TABLE_AIMI_ML_SAMPLES }
        val indices = entity["indices"]!!.jsonArray.map { it.jsonObject["createSql"]!!.jsonPrimitive.content }
        return (listOf(entity["createSql"]!!.jsonPrimitive.content) + indices)
            .map { it.replace("\${TABLE_NAME}", TABLE_AIMI_ML_SAMPLES) }
    }

    private fun schemaOf(connection: SQLiteConnection): List<String> =
        connection.prepare("SELECT sql FROM sqlite_master WHERE tbl_name = ? AND sql IS NOT NULL ORDER BY name").use { statement ->
            statement.bindText(1, TABLE_AIMI_ML_SAMPLES)
            buildList { while (statement.step()) add(statement.getText(0)) }
        }

    private companion object {

        const val HOST = "OPENAPS_SMB"
        const val SCHEMA_37 = "src/androidDeviceTest/assets/app.aaps.database.AppDatabase/37.json"
    }
}
