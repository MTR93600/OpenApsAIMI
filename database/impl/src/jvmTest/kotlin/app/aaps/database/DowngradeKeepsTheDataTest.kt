package app.aaps.database

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.aaps.database.di.JvmAppDatabaseBuilder
import app.aaps.database.di.versionsWithoutMigrationPath
import kotlinx.coroutines.test.runTest
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * What an older build does with a database a newer build wrote.
 *
 * Until 2026-12-27 every platform called `fallbackToDestructiveMigration`, so this case **opened the
 * file, said nothing, and left no rows**. A user who installed a version that bumps
 * [DATABASE_VERSION] and then went back lost their history without a message. The builders now pass
 * [versionsWithoutMigrationPath] instead, which keeps the wipe only where nothing else is possible.
 */
class DowngradeKeepsTheDataTest {

    @Test
    fun a_database_from_a_newer_build_is_refused_and_keeps_its_rows() = runTest {
        val dir = createTempDirectory("downgrade").toFile()
        try {
            val path = dir.resolve("newer.db").absolutePath
            seedOneCarbRow(path, userVersion = DATABASE_VERSION + 1)

            val refusal = runCatching { openWithRoom(path) }.exceptionOrNull()

            assertTrue(refusal is IllegalStateException, "a newer database must be refused, not recreated: $refusal")
            assertEquals(1, carbRows(path), "the rows must still be there after the refusal")
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * The net that is kept on purpose: a database older than the first migration cannot be carried
     * forward, so recreating it is the only way to open the app at all.
     */
    @Test
    fun a_database_older_than_every_migration_is_still_recreated() = runTest {
        val dir = createTempDirectory("legacy").toFile()
        try {
            val oldest = versionsWithoutMigrationPath.max()
            val path = dir.resolve("legacy.db").absolutePath
            seedOneCarbRow(path, userVersion = oldest)

            openWithRoom(path)

            assertEquals(0, carbRows(path), "a version with no migration path is recreated, as before")
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Writes a database at the current version, puts one row in it, then stamps [userVersion]. */
    private suspend fun seedOneCarbRow(path: String, userVersion: Int) {
        JvmAppDatabaseBuilder().provideAppDatabase(path).also {
            it.aimiMlSampleDao.countForAlgorithm("PROBE")
            it.close()
        }
        BundledSQLiteDriver().open(path).let { c ->
            // The column list is read from the table, so this cannot be wrong about its shape.
            val columns = mutableListOf<Pair<String, String>>()
            c.prepare("PRAGMA table_info(`carbs`)").use { s ->
                while (s.step()) if (s.getLong(3) == 1L && s.getText(1) != "id") columns += s.getText(1) to s.getText(2)
            }
            val names = columns.joinToString(", ") { "`${it.first}`" }
            val values = columns.joinToString(", ") { if (it.second.uppercase().startsWith("TEXT")) "''" else "0" }
            c.execSQL("INSERT INTO `carbs` ($names) VALUES ($values)")
            c.execSQL("PRAGMA user_version = $userVersion")
            c.close()
        }
    }

    private suspend fun openWithRoom(path: String) {
        JvmAppDatabaseBuilder().provideAppDatabase(path).also {
            it.aimiMlSampleDao.countForAlgorithm("PROBE")
            it.close()
        }
    }

    private fun carbRows(path: String): Int =
        BundledSQLiteDriver().open(path).let { c ->
            val n = c.prepare("SELECT count(*) FROM `carbs`").use { s -> s.step(); s.getLong(0).toInt() }
            c.close()
            n
        }
}
