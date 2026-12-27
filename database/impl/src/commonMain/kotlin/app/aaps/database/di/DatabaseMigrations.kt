package app.aaps.database.di

import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL
import app.aaps.database.entities.TABLE_AIMI_ML_SAMPLES
import app.aaps.database.entities.TABLE_APS_RESULTS
import app.aaps.database.entities.TABLE_BOLUSES
import app.aaps.database.entities.TABLE_CALIBRATION_ENTRIES
import app.aaps.database.entities.TABLE_EFFECTIVE_PROFILE_SWITCHES
import app.aaps.database.entities.TABLE_GLUCOSE_VALUES
import app.aaps.database.entities.TABLE_HEART_RATE
import app.aaps.database.entities.TABLE_PREFERENCE_CHANGES
import app.aaps.database.entities.TABLE_PROFILE_SWITCHES
import app.aaps.database.entities.TABLE_RUNNING_MODE
import app.aaps.database.entities.TABLE_STEPS_COUNT
import app.aaps.database.entities.TABLE_TEMPORARY_BASALS
import app.aaps.database.entities.TABLE_THERAPY_EVENTS
import app.aaps.database.entities.TABLE_TOTAL_DAILY_DOSES
import app.aaps.database.entities.TABLE_USER_ENTRY

/*
 * The database migrations, shared by every platform. The list itself is `databaseMigrations` at the
 * foot of this file, because a top level property can only read the ones declared above it.
 *
 * They used to live in the Android builder, and iOS passed none, because an iOS install could only
 * ever create a fresh database at the current version. That stops being true the moment an iOS build
 * reaches a user: from then on their database sits at the version that shipped, and the next schema
 * change needs a path for them like any other. Copying the list would be worse than sharing it,
 * because two histories drift, and a schema that differs by platform corrupts data instead of
 * failing loudly.
 *
 * So every migration belongs here, not in a platform source set. Room runs only the steps it needs,
 * so the older entries are harmless on a database that was created later.
 *
 * Each migration ends with `dropCustomIndexes`. Room checks the schema after an upgrade, and the
 * indexes in `createCustomIndexes` are not part of the schema it knows, so they have to go and are
 * then put back when the database is opened.
 */

/**
 * Indexes over an expression, which Room cannot declare, so both platforms add them by hand when the
 * database is opened.
 */
internal fun createCustomIndexes(connection: SQLiteConnection) {
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_temporaryBasals_end` ON `temporaryBasals` (`timestamp` + `duration`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_extendedBoluses_end` ON `extendedBoluses` (`timestamp` + `duration`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_temporaryTargets_end` ON `temporaryTargets` (`timestamp` + `duration`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_carbs_end` ON `carbs` (`timestamp` + `duration`)")
    connection.execSQL("CREATE INDEX IF NOT EXISTS `index_runningModes_end` ON `runningModes` (`timestamp` + `duration`)")
}

private fun dropCustomIndexes(connection: SQLiteConnection) {
    connection.execSQL("DROP INDEX IF EXISTS `index_temporaryBasals_end`")
    connection.execSQL("DROP INDEX IF EXISTS `index_extendedBoluses_end`")
    connection.execSQL("DROP INDEX IF EXISTS `index_temporaryTargets_end`")
    connection.execSQL("DROP INDEX IF EXISTS `index_carbs_end`")
    connection.execSQL("DROP INDEX IF EXISTS `index_runningModes_end`")
}

private val migration22to23 = object : Migration(22, 23) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE `deviceStatus` ADD COLUMN `isCharging` INTEGER")
        dropCustomIndexes(connection)
    }
}

private val migration23to24 = object : Migration(23, 24) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            """CREATE TABLE IF NOT EXISTS `$TABLE_HEART_RATE` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `duration` INTEGER NOT NULL,
                    `timestamp` INTEGER NOT NULL,
                    `beatsPerMinute` REAL NOT NULL,
                    `device` TEXT NOT NULL,
                    `utcOffset` INTEGER NOT NULL,
                    `version` INTEGER NOT NULL,
                    `dateCreated` INTEGER NOT NULL,
                    `isValid` INTEGER NOT NULL,
                    `referenceId` INTEGER,
                    `nightscoutSystemId` TEXT,
                    `nightscoutId` TEXT,
                    `pumpType` TEXT,
                    `pumpSerial` TEXT,
                    `temporaryId` INTEGER,
                    `pumpId` INTEGER, `startId` INTEGER,
                    `endId` INTEGER)""".trimIndent()
        )
        connection.execSQL("""CREATE INDEX IF NOT EXISTS `index_heartRate_id` ON `$TABLE_HEART_RATE` (`id`)""")
        connection.execSQL("""CREATE INDEX IF NOT EXISTS `index_heartRate_timestamp` ON `$TABLE_HEART_RATE` (`timestamp`)""")
        dropCustomIndexes(connection)
    }
}

private val migration24to25 = object : Migration(24, 25) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `${TABLE_STEPS_COUNT}` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `duration` INTEGER NOT NULL, `timestamp` INTEGER NOT NULL, `steps5min` INTEGER NOT NULL, `steps10min` INTEGER NOT NULL, `steps15min` INTEGER NOT NULL, `steps30min` INTEGER NOT NULL, `steps60min` INTEGER NOT NULL, `steps180min` INTEGER NOT NULL, `device` TEXT NOT NULL, `utcOffset` INTEGER NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER)"
        )
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_stepsCount_id` ON `${TABLE_STEPS_COUNT}` (`id`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_stepsCount_timestamp` ON `${TABLE_STEPS_COUNT}` (`timestamp`)")
        dropCustomIndexes(connection)
    }
}

private val migration25to26 = object : Migration(25, 26) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP TABLE IF EXISTS $TABLE_APS_RESULTS")
        connection.execSQL("CREATE TABLE IF NOT EXISTS `${TABLE_APS_RESULTS}` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `algorithm` TEXT NOT NULL, `glucoseStatusJson` TEXT NOT NULL, `currentTempJson` TEXT NOT NULL, `iobDataJson` TEXT NOT NULL, `profileJson` TEXT NOT NULL, `autosensDataJson` TEXT, `mealDataJson` TEXT NOT NULL, `resultJson` TEXT NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, FOREIGN KEY(`referenceId`) REFERENCES `apsResults`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_apsResults_referenceId` ON `${TABLE_APS_RESULTS}` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_apsResults_timestamp` ON `${TABLE_APS_RESULTS}` (`timestamp`)")
        connection.execSQL("DROP TABLE IF EXISTS apsResultLinks")
        connection.execSQL("DROP TABLE IF EXISTS multiwaveBolusLinks")
        dropCustomIndexes(connection)
    }
}

private val migration26to27 = object : Migration(26, 27) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP TABLE IF EXISTS $TABLE_APS_RESULTS")
        connection.execSQL("CREATE TABLE IF NOT EXISTS `${TABLE_APS_RESULTS}` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `algorithm` TEXT NOT NULL, `glucoseStatusJson` TEXT, `currentTempJson` TEXT, `iobDataJson` TEXT, `profileJson` TEXT, `autosensDataJson` TEXT, `mealDataJson` TEXT, `resultJson` TEXT NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, FOREIGN KEY(`referenceId`) REFERENCES `apsResults`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_apsResults_referenceId` ON `${TABLE_APS_RESULTS}` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_apsResults_timestamp` ON `${TABLE_APS_RESULTS}` (`timestamp`)")
        dropCustomIndexes(connection)
    }
}

private val migration27to28 = object : Migration(27, 28) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DELETE FROM $TABLE_APS_RESULTS")
        dropCustomIndexes(connection)
    }
}

private val migration28to29 = object : Migration(28, 29) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP TABLE IF EXISTS $TABLE_PREFERENCE_CHANGES")
        connection.execSQL("CREATE TABLE IF NOT EXISTS `$TABLE_PREFERENCE_CHANGES` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `key` TEXT NOT NULL, `value` TEXT NOT NULL)")
        connection.execSQL("DROP TABLE IF EXISTS $TABLE_USER_ENTRY")
        connection.execSQL("CREATE TABLE IF NOT EXISTS `$TABLE_USER_ENTRY` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `action` TEXT NOT NULL, `source` TEXT NOT NULL, `note` TEXT NOT NULL, `values` TEXT NOT NULL)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_userEntry_source` ON `$TABLE_USER_ENTRY` (`source`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_userEntry_timestamp` ON `$TABLE_USER_ENTRY` (`timestamp`)")
        dropCustomIndexes(connection)
    }
}

private val migration29to30 = object : Migration(29, 30) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP TABLE IF EXISTS `offlineEvents`")

        connection.execSQL("CREATE TABLE IF NOT EXISTS `$TABLE_RUNNING_MODE` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `mode` TEXT NOT NULL, `duration` INTEGER NOT NULL, `autoForced` INTEGER NOT NULL, `reasons` TEXT, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, FOREIGN KEY(`referenceId`) REFERENCES `runningModes`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_runningModes_id` ON `$TABLE_RUNNING_MODE` (`id`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_runningModes_nightscoutId` ON `$TABLE_RUNNING_MODE` (`nightscoutId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_runningModes_referenceId` ON `$TABLE_RUNNING_MODE` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_runningModes_timestamp` ON `$TABLE_RUNNING_MODE` (`timestamp`)")
        dropCustomIndexes(connection)
    }
}

private val migration30to31 = object : Migration(30, 31) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE `$TABLE_THERAPY_EVENTS` ADD COLUMN `location` TEXT")
        connection.execSQL("ALTER TABLE `$TABLE_THERAPY_EVENTS` ADD COLUMN `arrow` TEXT")
        dropCustomIndexes(connection)
    }
}

private val migration31to32 = object : Migration(31, 32) {
    override fun migrate(connection: SQLiteConnection) {
        // Add carbInsulin column to TDD table — cached data, old rows get default 0 and will be recalculated
        connection.execSQL("DELETE FROM $TABLE_TOTAL_DAILY_DOSES")
        connection.execSQL("ALTER TABLE `$TABLE_TOTAL_DAILY_DOSES` ADD COLUMN `carbInsulin` REAL NOT NULL DEFAULT 0")
        dropCustomIndexes(connection)
    }
}

/**
 * Insulin configuration columns: `peak` becomes `insulinPeakTime` and `concentration` is added.
 *
 * The three old columns are CARRIED ACROSS, not replaced by the sentinel. v3 already stored the insulin
 * on every profile switch record - `ProfileFunctionImpl.buildProfileSwitch` wrote the insulin plugin's
 * label and peak together with `insulinEndTime = pureProfile.dia * 3600 * 1000`, and `ProfileSealed.PS.dia`
 * read the DIA back out of it. So the row itself knows which insulin delivered it, per record. This used to
 * write `'', -1, -1, 1.0` over all three and leave `MainApp` to reconstruct ONE insulin from the dead
 * insulin-plugin preferences and stamp it over the whole history - which loses every other profile's DIA and,
 * when the reconstruction cannot find a DIA, substitutes the hard-limit maximum of 9 h. It is also one-way:
 * the sentinel is consumed, so a wrong value is never revisited.
 *
 * `carryInsulinColumns` keeps a usable value and writes the sentinel only where there is none, so
 * `MainApp` still stamps the rows that really have nothing. `concentration` is 1.0 by construction: these
 * records predate concentration entirely, and 1.0 is the identity that leaves historical doses unscaled.
 *
 * A row with a DIA but no peak keeps its DIA, and only the peak is marked missing with -1. That is how a 3.x
 * AAPSClient stored every profile switch it got from Nightscout: `ProfileSealed.Pure` built the insulin as
 * `ICfg("", dia, 0)`. The DIA is the one the master dosed with, and turning the row into the sentinel threw
 * it away, so the client was later stamped with a guess (#5625). `MainApp.dataMigrations` fills the peak
 * from the v3 insulin selection before anything reads these rows, and until then `ICfg.isUsable` rejects
 * them, so no IOB is computed from half a curve.
 *
 * `boluses` goes through the same expression and in practice always lands on the sentinel: `BS.icfg` is
 * null by default and no v3 code ever assigned it, so those three columns are NULL on every v3 bolus row.
 * The expression is shared anyway - one rule, and it picks a value up if one is ever there.
 */
private val migration32to33 = object : Migration(32, 33) {

    /**
     * `insulinLabel, insulinEndTime, insulinPeakTime, concentration` read out of the v32 columns.
     *
     * The label and the peak are taken only together with a DIA. A DIA is taken on its own too, with the peak
     * marked missing (-1), because the DIA is the part a peak cannot be rebuilt from: see the KDoc above. Such
     * a row is not an insulin yet, and `ICfg.isUsable` says so until `MainApp` fills the peak. A NULL compares
     * as neither `> 0`, so a NULL column falls to the sentinel on its own.
     *
     * One line on purpose. The statements below are `trimIndent()`ed after interpolation, so a value with
     * its own line breaks would decide their common indent.
     */
    private val carryInsulinColumns =
        "CASE WHEN insulinEndTime > 0 AND peak > 0 THEN insulinLabel ELSE '' END, " +
            "CASE WHEN insulinEndTime > 0 THEN insulinEndTime ELSE -1 END, " +
            "CASE WHEN insulinEndTime > 0 AND peak > 0 THEN peak ELSE -1 END, " +
            "1.0"

    override fun migrate(connection: SQLiteConnection) {
        // Migration of boluses table (v3 never stamped a bolus, so these always take the sentinel)
        connection.execSQL("CREATE TABLE IF NOT EXISTS new_boluses (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `amount` REAL NOT NULL, `type` TEXT NOT NULL, `notes` TEXT, `isBasalInsulin` INTEGER NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, `insulinLabel` TEXT NOT NULL, `insulinEndTime` INTEGER NOT NULL, `insulinPeakTime` INTEGER NOT NULL, `concentration` REAL NOT NULL, FOREIGN KEY(`referenceId`) REFERENCES `boluses`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL(
            """
                INSERT INTO new_boluses (id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, amount, type, notes, isBasalInsulin, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId, insulinLabel, insulinEndTime, insulinPeakTime, concentration)
                SELECT id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, amount, type, notes, isBasalInsulin, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId,
                $carryInsulinColumns
                FROM `$TABLE_BOLUSES`
                """.trimIndent()
        )
        connection.execSQL("DROP TABLE `$TABLE_BOLUSES`")
        connection.execSQL("ALTER TABLE new_boluses RENAME TO `$TABLE_BOLUSES`")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_boluses_id` ON `$TABLE_BOLUSES` (`id`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_boluses_pumpId` ON `$TABLE_BOLUSES` (`pumpId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_boluses_referenceId` ON `$TABLE_BOLUSES` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_boluses_timestamp` ON `$TABLE_BOLUSES` (`timestamp`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_boluses_nightscoutId` ON `$TABLE_BOLUSES` (`nightscoutId`)")

        // Migration of effectiveProfileSwitches table (the v3 insulin is carried across, see above)
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS new_effectiveProfileSwitches (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `basalBlocks` TEXT NOT NULL, `isfBlocks` TEXT NOT NULL, `icBlocks` TEXT NOT NULL, `targetBlocks` TEXT NOT NULL, `glucoseUnit` TEXT NOT NULL, `originalProfileName` TEXT NOT NULL, `originalCustomizedName` TEXT NOT NULL, `originalTimeshift` INTEGER NOT NULL, `originalPercentage` INTEGER NOT NULL, `originalDuration` INTEGER NOT NULL, `originalEnd` INTEGER NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, `insulinLabel` TEXT NOT NULL, `insulinEndTime` INTEGER NOT NULL, `insulinPeakTime` INTEGER NOT NULL, `concentration` REAL NOT NULL, FOREIGN KEY(`referenceId`) REFERENCES `effectiveProfileSwitches`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )"
        )
        connection.execSQL(
            """
                INSERT INTO new_effectiveProfileSwitches (id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, basalBlocks, isfBlocks, icBlocks, targetBlocks, glucoseUnit, originalProfileName, originalCustomizedName, originalTimeshift, originalPercentage, originalDuration, originalEnd, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId, insulinLabel, insulinEndTime, insulinPeakTime, concentration)
                SELECT id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, basalBlocks, isfBlocks, icBlocks, targetBlocks, glucoseUnit, originalProfileName, originalCustomizedName, originalTimeshift, originalPercentage, originalDuration, originalEnd, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId,
                $carryInsulinColumns
                FROM `$TABLE_EFFECTIVE_PROFILE_SWITCHES`
                """.trimIndent()
        )
        connection.execSQL("DROP TABLE `$TABLE_EFFECTIVE_PROFILE_SWITCHES`")
        connection.execSQL("ALTER TABLE new_effectiveProfileSwitches RENAME TO `$TABLE_EFFECTIVE_PROFILE_SWITCHES`")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_effectiveProfileSwitches_id` ON `$TABLE_EFFECTIVE_PROFILE_SWITCHES` (`id`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_effectiveProfileSwitches_referenceId` ON `$TABLE_EFFECTIVE_PROFILE_SWITCHES` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_effectiveProfileSwitches_timestamp` ON `$TABLE_EFFECTIVE_PROFILE_SWITCHES` (`timestamp`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_effectiveProfileSwitches_nightscoutId` ON `$TABLE_EFFECTIVE_PROFILE_SWITCHES` (`nightscoutId`)")

        // Migration of profileSwitches table (the v3 insulin is carried across, see above)
        connection.execSQL("CREATE TABLE IF NOT EXISTS new_profileSwitches (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `basalBlocks` TEXT NOT NULL, `isfBlocks` TEXT NOT NULL, `icBlocks` TEXT NOT NULL, `targetBlocks` TEXT NOT NULL, `glucoseUnit` TEXT NOT NULL, `profileName` TEXT NOT NULL, `timeshift` INTEGER NOT NULL, `percentage` INTEGER NOT NULL, `duration` INTEGER NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, `insulinLabel` TEXT NOT NULL, `insulinEndTime` INTEGER NOT NULL, `insulinPeakTime` INTEGER NOT NULL, `concentration` REAL NOT NULL, FOREIGN KEY(`referenceId`) REFERENCES `profileSwitches`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL(
            """
                INSERT INTO new_profileSwitches (id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, basalBlocks, isfBlocks, icBlocks, targetBlocks, glucoseUnit, profileName, timeshift, percentage, duration, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId, insulinLabel, insulinEndTime, insulinPeakTime, concentration)
                SELECT id, version, dateCreated, isValid, referenceId, timestamp, utcOffset, basalBlocks, isfBlocks, icBlocks, targetBlocks, glucoseUnit, profileName, timeshift, percentage, duration, nightscoutSystemId, nightscoutId, pumpType, pumpSerial, temporaryId, pumpId, startId, endId,
                $carryInsulinColumns
                FROM `$TABLE_PROFILE_SWITCHES`
                """.trimIndent()
        )
        connection.execSQL("DROP TABLE `$TABLE_PROFILE_SWITCHES`")
        connection.execSQL("ALTER TABLE new_profileSwitches RENAME TO `$TABLE_PROFILE_SWITCHES`")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_profileSwitches_id` ON `$TABLE_PROFILE_SWITCHES` (`id`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_profileSwitches_referenceId` ON `$TABLE_PROFILE_SWITCHES` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_profileSwitches_timestamp` ON `$TABLE_PROFILE_SWITCHES` (`timestamp`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_profileSwitches_nightscoutId` ON `$TABLE_PROFILE_SWITCHES` (`nightscoutId`)")

        dropCustomIndexes(connection)
    }
}

private val migration33to34 = object : Migration(33, 34) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("ALTER TABLE `$TABLE_EFFECTIVE_PROFILE_SWITCHES` ADD COLUMN `originalPsId` INTEGER DEFAULT NULL")
        // Remove redundant indexes on primary key columns
        connection.execSQL("DROP INDEX IF EXISTS `index_effectiveProfileSwitches_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_boluses_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_bolusCalculatorResults_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_bolusCalculatorResults_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_carbs_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_carbs_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_extendedBoluses_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_extendedBoluses_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_extendedBoluses_pumpSerial`")
        connection.execSQL("DROP INDEX IF EXISTS `index_extendedBoluses_pumpType`")
        connection.execSQL("DROP INDEX IF EXISTS `index_glucoseValues_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_glucoseValues_sourceSensor`")
        connection.execSQL("DROP INDEX IF EXISTS `index_profileSwitches_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryBasals_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryBasals_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryBasals_pumpType`")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryBasals_pumpSerial`")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_temporaryBasals_pumpId` ON `$TABLE_TEMPORARY_BASALS` (`pumpId`)")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryTargets_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_temporaryTargets_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_therapyEvents_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_therapyEvents_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_totalDailyDoses_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_totalDailyDoses_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_totalDailyDoses_pumpType`")
        connection.execSQL("DROP INDEX IF EXISTS `index_totalDailyDoses_pumpSerial`")
        connection.execSQL("DROP INDEX IF EXISTS `index_foods_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_foods_isValid`")
        connection.execSQL("DROP INDEX IF EXISTS `index_deviceStatus_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_runningModes_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_heartRate_id`")
        connection.execSQL("DROP INDEX IF EXISTS `index_stepsCount_id`")
        dropCustomIndexes(connection)
    }
}

private val migration34to35 = object : Migration(34, 35) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL("DROP TABLE IF EXISTS `$TABLE_CALIBRATION_ENTRIES`")
        connection.execSQL("CREATE TABLE IF NOT EXISTS `$TABLE_CALIBRATION_ENTRIES` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `version` INTEGER NOT NULL, `dateCreated` INTEGER NOT NULL, `isValid` INTEGER NOT NULL, `referenceId` INTEGER, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `fingerstickMgdl` REAL NOT NULL, `sensorMgdlAtPairing` REAL NOT NULL, `nightscoutSystemId` TEXT, `nightscoutId` TEXT, `pumpType` TEXT, `pumpSerial` TEXT, `temporaryId` INTEGER, `pumpId` INTEGER, `startId` INTEGER, `endId` INTEGER, FOREIGN KEY(`referenceId`) REFERENCES `$TABLE_CALIBRATION_ENTRIES`(`id`) ON UPDATE NO ACTION ON DELETE NO ACTION )")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_calibrationEntries_nightscoutId` ON `$TABLE_CALIBRATION_ENTRIES` (`nightscoutId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_calibrationEntries_referenceId` ON `$TABLE_CALIBRATION_ENTRIES` (`referenceId`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_calibrationEntries_timestamp` ON `$TABLE_CALIBRATION_ENTRIES` (`timestamp`)")
        dropCustomIndexes(connection)
    }
}


/**
 * `SourceSensor` used to hold one entry per app or bridge that delivered a reading, so one sensor had
 * several entries. They were merged into one entry per sensor, which renames the value stored in the
 * `sourceSensor` column.
 *
 * The column has to be rewritten, not just translated on read. Three queries compare the stored
 * value as text - `findByTimestampAndSensor`, which is how a re-delivered reading is recognised, and
 * the two pump id lookups - and a bound parameter carries the new name. Without this, every
 * re-delivered reading older than the upgrade would miss its own row and be inserted a second time,
 * losing the Nightscout id and the invalidated flag with it, so a reading the user had deleted would
 * come back.
 *
 * The pairs are written out here rather than read from `LEGACY_SOURCE_SENSOR_NAMES`, because a
 * migration has to keep doing the same thing forever while that map may grow. The map stays as the
 * safety net for a row this missed.
 */
/**
 * The names `migration35to36` rewrites, and what each one becomes.
 *
 * Spelled out here and deliberately not read from `LEGACY_SOURCE_SENSOR_NAMES`: a migration has to
 * keep doing the same thing forever, while that map grows whenever entries are merged again. A test
 * checks that the two still agree, so they cannot drift apart unnoticed.
 */
internal val MIGRATION_35_TO_36_PAIRS: Map<String, String> = mapOf(
    "DEXCOM_NATIVE_UNKNOWN" to "DEXCOM_UNKNOWN",
    // DEXCOM_G6_NATIVE and DEXCOM_G7_NATIVE are deliberately NOT rewritten here.
    //
    // Upstream merged those two entries away, so no query can bind their names any more and a row
    // that kept one would never match again - which is why it rewrites them. This fork still has
    // both entries, because AIMI reads them to decide a correction that applies to the native BYODA
    // feed and not to the same sensor read through a bridge. Queries still bind these names, so the
    // rows stay matchable, and rewriting them would throw that distinction away for every reading
    // already recorded.
    //
    // The `_XDRIP` names below are rewritten, because `SourceSensorExtension.fromDb` maps them to
    // the merged sensor anyway, so nothing is lost.
    "DEXCOM_G6_NATIVE_XDRIP" to "DEXCOM_G6",
    "DEXCOM_G7_NATIVE_XDRIP" to "DEXCOM_G7",
    "DEXCOM_G7_XDRIP" to "DEXCOM_G7",
    "LIBRE_1_OTHER" to "LIBRE_1",
    "LIBRE_1_NET" to "LIBRE_1",
    "LIBRE_1_BLUE" to "LIBRE_1",
    "LIBRE_1_PL" to "LIBRE_1",
    "LIBRE_1_BLUCON" to "LIBRE_1",
    "LIBRE_1_TOMATO" to "LIBRE_1",
    "LIBRE_1_RF" to "LIBRE_1",
    "LIBRE_1_LIMITTER" to "LIBRE_1",
    "LIBRE_1_BUBBLE" to "LIBRE_1",
    "LIBRE_1_ATOM" to "LIBRE_1",
    "LIBRE_1_GLIMP" to "LIBRE_1",
    "LIBRE_2_NATIVE" to "LIBRE_2",
    "SIBIONIC" to "SIBIONIC_UNKNOWN",
    "SINO" to "SINOCARE",
    "OTTAI" to "SYAI_TAG",
)

private val migration35to36 = object : Migration(35, 36) {
    override fun migrate(connection: SQLiteConnection) {
        val cases = MIGRATION_35_TO_36_PAIRS.entries.joinToString(separator = " ") { (old, new) -> "WHEN '$old' THEN '$new'" }
        connection.execSQL("UPDATE `$TABLE_GLUCOSE_VALUES` SET `sourceSensor` = CASE `sourceSensor` $cases ELSE `sourceSensor` END")
        dropCustomIndexes(connection)
    }
}

/**
 * Adds the sample table of the AIMI ML plugin (docs/aimi-ml-plugin, spec 1 section 2.7, amended by
 * spec 6 section 5.1). Purely additive: no existing table is touched. Must stay identical to the
 * table Room expects for `AimiMlSample` - `AimiMlSampleMigrationTest` compares it with 37.json.
 */
private val migration36to37 = object : Migration(36, 37) {
    override fun migrate(connection: SQLiteConnection) {
        connection.execSQL(
            "CREATE TABLE IF NOT EXISTS `$TABLE_AIMI_ML_SAMPLES` (" +
                "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `timestamp` INTEGER NOT NULL, `utcOffset` INTEGER NOT NULL, `apsResultId` INTEGER, `algorithm` TEXT, `schemaVersion` INTEGER NOT NULL, " +
                "`provenance` TEXT NOT NULL, `reconstructionVersion` INTEGER, `phase` TEXT NOT NULL, `decisionOrigin` TEXT NOT NULL, `contextCode` TEXT, `createdAtMs` INTEGER NOT NULL, " +
                "`resolvedAtMs` INTEGER, `bgMgdl` REAL NOT NULL, `deltaMgdl5m` REAL, `shortAvgDeltaMgdl5m` REAL, `longAvgDeltaMgdl5m` REAL, `iobU` REAL, " +
                "`cobG` REAL, `targetBgMgdl` REAL, `sensUsedMgdlPerU` REAL, `sensitivityRatio` REAL, `tdd7dPerHour` REAL, `tdd2dPerHour` REAL, " +
                "`tddDailyPerHour` REAL, `tdd24hPerHour` REAL, `hourOfDay` INTEGER NOT NULL, `isWeekend` INTEGER NOT NULL, `lastCarbAgeMin` INTEGER, `profileIsfMgdlPerU` REAL, " +
                "`profileIcGPerU` REAL, `profileBasalUPerH` REAL, `insulinEndHours` REAL, `eventualBgMgdl` REAL, `predBg30Mgdl` REAL, `predCurve` TEXT, " +
                "`baselineSmbU` REAL, `baselineFormulaVersion` INTEGER NOT NULL, `adjustmentCapU` REAL, `predictedActiveU` REAL, `activeModelId` TEXT, `predictedShadowU` REAL, " +
                "`shadowModelId` TEXT, `maxIobU` REAL, `maxSmbU` REAL, `smbIntervalMin` INTEGER, `labelSmbU` REAL, `labelKind` TEXT NOT NULL, " +
                "`deliveredSmbU` REAL, `outcomeBg30Mgdl` REAL, `outcomeTimestampMs` INTEGER, `regimeFlags` INTEGER NOT NULL, `exclusionFlags` INTEGER NOT NULL, `inResidualCorpus` INTEGER NOT NULL)"
        )
        connection.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS `index_aimiMlSamples_timestamp_provenance` ON `$TABLE_AIMI_ML_SAMPLES` (`timestamp`, `provenance`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_aimiMlSamples_inResidualCorpus_timestamp` ON `$TABLE_AIMI_ML_SAMPLES` (`inResidualCorpus`, `timestamp`)")
        connection.execSQL("CREATE INDEX IF NOT EXISTS `index_aimiMlSamples_phase_timestamp` ON `$TABLE_AIMI_ML_SAMPLES` (`phase`, `timestamp`)")
        dropCustomIndexes(connection)
    }
}

/**
 * The columns that version 38 adds to the AIMI ML sample table (docs/aimi-ml-plugin, spec 7 section 6),
 * in the order of `AimiMlSample`. Purely additive: no other table is touched, no row is rewritten.
 * Existing rows get `headMode` = RESIDUAL and `stepsAvailable` = 0 (the column defaults), and null for
 * everything else: their steps and meal signal are unknown, never "0 steps" or "no meal".
 * Each ALTER TABLE appends its column at the end, so the order here must stay the order of the entity.
 */
internal val MIGRATION_37_TO_38_COLUMNS: List<String> = listOf(
    "`headMode` TEXT NOT NULL DEFAULT 'RESIDUAL'",
    "`pluginValueU` REAL",
    "`steps5m` INTEGER",
    "`steps10m` INTEGER",
    "`steps15m` INTEGER",
    "`steps30m` INTEGER",
    "`steps60m` INTEGER",
    "`steps180m` INTEGER",
    "`stepsAvailable` INTEGER NOT NULL DEFAULT 0",
    "`mealSignalKind` TEXT",
    "`mealSignalTag` TEXT",
    "`mealSignalAgeMin` INTEGER",
)

/**
 * Adds only the columns that are not there yet.
 *
 * Normally none of them is there. But a build with an older database version (36) opened over a
 * version 38 database falls back to a destructive migration, and that drops only the tables the old
 * build knows. The sample table is not one of them, so it stays with all its version 38 columns while
 * the version goes back to 36. When the newer build comes back, 36 to 37 keeps that table
 * (`CREATE TABLE IF NOT EXISTS`) and a plain `ADD COLUMN` here failed with "duplicate column name",
 * so the app could not open its database any more.
 */
/** Version 39 adds the outcome code of the tick, the only field that tells a direct trial from an ACTIVE run. */
internal val MIGRATION_38_TO_39_COLUMNS: List<String> = listOf(
    "`tickOutcome` TEXT",
)

private val migration37to38 = object : Migration(37, 38) {
    override fun migrate(connection: SQLiteConnection) {
        val existing = columnNames(connection, TABLE_AIMI_ML_SAMPLES)
        MIGRATION_37_TO_38_COLUMNS
            .filter { column -> column.substringAfter('`').substringBefore('`') !in existing }
            .forEach { column -> connection.execSQL("ALTER TABLE `$TABLE_AIMI_ML_SAMPLES` ADD COLUMN $column") }
        dropCustomIndexes(connection)
    }
}

private val migration38to39 = object : Migration(38, 39) {
    override fun migrate(connection: SQLiteConnection) {
        val existing = columnNames(connection, TABLE_AIMI_ML_SAMPLES)
        MIGRATION_38_TO_39_COLUMNS
            .filter { column -> column.substringAfter('`').substringBefore('`') !in existing }
            .forEach { column -> connection.execSQL("ALTER TABLE `$TABLE_AIMI_ML_SAMPLES` ADD COLUMN $column") }
        // Every migration ends with this, and leaving it out breaks the upgrade rather than the new
        // column: the indexes it drops are still created by older versions, Room refuses an index it
        // does not expect, and it only checks when a migration runs - so the fault surfaces on the
        // NEXT version bump, far from whatever added them.
        dropCustomIndexes(connection)
    }
}

/** The column names of [table], or an empty set when the table does not exist. */
private fun columnNames(connection: SQLiteConnection, table: String): Set<String> =
    connection.prepare("PRAGMA table_info(`$table`)").use { statement ->
        buildSet { while (statement.step()) add(statement.getText(1)) }
    }

/** Every migration, in order. Passed to the Room builder by each platform. */
internal val databaseMigrations: Array<Migration> = arrayOf(
    migration22to23,
    migration23to24,
    migration24to25,
    migration25to26,
    migration26to27,
    migration27to28,
    migration28to29,
    migration29to30,
    migration30to31,
    migration31to32,
    migration32to33,
    migration33to34,
    migration34to35,
    migration35to36,
    migration36to37,
    migration37to38,
    migration38to39,
)

/**
 * The versions Room may still wipe, because no migration can carry them forward.
 *
 * Every platform builder used to call `fallbackToDestructiveMigration`, which lets Room recreate the
 * tables whenever it cannot migrate - INCLUDING when the file was written by a NEWER build. Measured
 * on 2026-12-27: an older build opened such a file, said nothing, and the rows were gone. A user who
 * installs a version that bumps [app.aaps.database.DATABASE_VERSION] and then goes back loses their
 * history silently.
 *
 * Passing these versions to `fallbackToDestructiveMigrationFrom` keeps the net exactly where it is
 * needed and nowhere else: a database older than the first migration still cannot be carried
 * forward, so wiping it is the only way to open the app at all; a database from the future now makes
 * Room refuse to open instead. Refusing is visible and reversible - reinstall the newer build - and
 * an empty history is neither.
 *
 * Derived from [databaseMigrations] rather than written down, so adding or removing the oldest
 * migration moves this with it.
 */
val versionsWithoutMigrationPath: IntArray =
    (1 until databaseMigrations.minOf { it.startVersion }).toList().toIntArray()
